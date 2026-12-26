"""Authentik tokens, checked by the API itself.

Every request carries `Authorization: Bearer <JWT>` issued by the Home Brain provider in
Authentik. We check the RS256 signature against the provider's JWKS, the issuer, the audience
(one of the allowed client ids) and expiry, then map the Authentik username to a Home Brain actor
(chris, claude, claude-review, n8n). Unknown users get 403 even with a valid token.
"""
import logging
import threading
import time

import jwt
from fastapi import Depends, HTTPException, Request

from .config import settings

log = logging.getLogger("homebrain.auth")

# What each actor may do. Nobody can hard-delete, run SQL or change the schema: the API has no
# route for any of those.
PERMISSIONS = {
    "chris":         {"read", "write", "capture", "attach", "done", "delete", "revert", "notify"},
    "claude":        {"read", "write", "capture", "attach", "done", "delete", "revert", "notify"},
    "claude-review": {"read", "write", "capture", "attach", "done", "notify"},
    "n8n":           {"read", "capture", "attach", "done", "notify"},
    # The home-climate app. It has no "read", so every other route refuses it; GET /schedule is
    # all it gets, and store.schedule decides what that may show.
    "autopilot":     {"schedule"},
}


class Principal:
    def __init__(self, actor="", username="", claims=None):
        self.actor = actor or ""
        self.username = username or ""
        self.claims = claims or {}

    def can(self, perm):
        return perm in PERMISSIONS.get(self.actor, set())


class _Keys:
    """One JWKS cache per allowed issuer (PyJWKClient refetches on an unknown key id)."""

    def __init__(self):
        self._lock = threading.Lock()
        self._clients = {}
        self.override = None  # tests set a callable(token) -> key

    def key_for(self, token, issuer):
        if self.override is not None:
            return self.override(token)
        url = issuer.rstrip("/") + "/jwks/"
        with self._lock:
            client = self._clients.get(url)
            if client is None:
                # Authentik sits behind Cloudflare, which refuses the default Python-urllib user agent.
                client = jwt.PyJWKClient(url, cache_keys=True, lifespan=3600, timeout=10,
                                         headers={"User-Agent": "homebrain-api/1"})
                self._clients[url] = client
        return client.get_signing_key_from_jwt(token).key


keys = _Keys()


def verify(token):
    """Returns a Principal or raises HTTPException(401/403)."""
    if not token:
        raise HTTPException(401, "missing bearer token")
    if not settings.oidc_issuers or not settings.oidc_audiences:
        raise HTTPException(503, "sign-in is not configured on the server")
    try:
        # Only the issuer is read before the signature check, to pick whose keys to use; it must
        # be one we trust, and jwt.decode then checks it again against the verified claims.
        iss = jwt.decode(token, options={"verify_signature": False}).get("iss") or ""
        if iss not in settings.oidc_issuers:
            raise jwt.InvalidIssuerError("issuer not trusted")
        key = keys.key_for(token, iss)
        claims = jwt.decode(
            token, key, algorithms=["RS256", "ES256"],
            audience=settings.oidc_audiences, issuer=iss, leeway=60,
            options={"require": ["exp", "iss", "aud"]},
        )
    except jwt.ExpiredSignatureError:
        raise HTTPException(401, "token expired")
    except jwt.PyJWKClientError as e:
        log.warning("jwks problem: %s", e)
        raise HTTPException(401, "token signed by an unknown key")
    except jwt.InvalidTokenError as e:
        raise HTTPException(401, "invalid token: %s" % e)
    except Exception as e:  # network trouble fetching JWKS and the like
        log.exception("token check failed")
        raise HTTPException(503, "could not check the token: %s" % type(e).__name__)
    username = claims.get("preferred_username") or claims.get("sub") or ""
    actor = settings.actors.get(username, "")
    if not actor or actor not in PERMISSIONS:
        raise HTTPException(403, "user %r is not allowed in Home Brain" % username)
    return Principal(actor=actor, username=username, claims=claims)


def principal(request: Request) -> Principal:
    header = request.headers.get("authorization", "") or ""
    token = header[7:].strip() if header.lower().startswith("bearer ") else ""
    return verify(token)


def need(perm):
    def dep(p: Principal = Depends(principal)) -> Principal:
        if not p.can(perm):
            raise HTTPException(403, "%s may not %s" % (p.actor, perm))
        return p
    return dep
