"""Settings from the environment. Every setting has a fallback, so a missing variable never
crashes start-up; the ones the API cannot work without are reported by /health instead."""
import os


def _env(name, default=""):
    try:
        return os.environ.get(name, default).strip()
    except Exception:
        return default


def _int(name, default):
    try:
        return int(_env(name, str(default)) or default)
    except (TypeError, ValueError):
        return default


def parse_actor_map(raw):
    """'chris=chris,hb-claude=claude' -> {'chris': 'chris', 'hb-claude': 'claude'}."""
    out = {}
    for part in (raw or "").split(","):
        if "=" not in part:
            continue
        user, _, actor = part.partition("=")
        user, actor = user.strip(), actor.strip()
        if user and actor:
            out[user] = actor
    return out


class Settings:
    def __init__(self):
        self.database_url = _env("HOMEBRAIN_DATABASE_URL", "")
        self.files_dir = _env("HOMEBRAIN_FILES_DIR", "/srv/homebrain/files")
        self.max_upload_mb = _int("HOMEBRAIN_MAX_UPLOAD_MB", 50)
        # Authentik providers: each issuer is "https://<authentik>/application/o/<slug>/". The app
        # and the machine accounts use separate providers, so more than one issuer is allowed
        # (comma-separated). Each issuer's keys are fetched from "<issuer>jwks/".
        self.oidc_issuers = [i.strip() for i in (_env("HOMEBRAIN_OIDC_ISSUERS", "") or _env("HOMEBRAIN_OIDC_ISSUER", "")).split(",") if i.strip()]
        self.oidc_issuer = self.oidc_issuers[0] if self.oidc_issuers else ""
        self.oidc_audiences = [a.strip() for a in _env("HOMEBRAIN_OIDC_AUDIENCES", "").split(",") if a.strip()]
        self.actors = parse_actor_map(_env("HOMEBRAIN_ACTORS", ""))
        self.notify_webhook = _env("HOMEBRAIN_NOTIFY_WEBHOOK", "")
        self.notify_secret = _env("HOMEBRAIN_NOTIFY_SECRET", "")
        self.alert_time = _env("HOMEBRAIN_ALERT_TIME", "") or "08:00"
        self.ollama_url = _env("HOMEBRAIN_OLLAMA_URL", "")
        self.ollama_model = _env("HOMEBRAIN_OLLAMA_MODEL", "")
        self.extract_interval_s = _int("HOMEBRAIN_EXTRACT_INTERVAL_S", 60)
        self.migrations_dir = _env("HOMEBRAIN_MIGRATIONS_DIR",
                                   os.path.join(os.path.dirname(__file__), "..", "..", "db", "migrations"))
        self.timezone = _env("HOMEBRAIN_TZ", "America/New_York")
        # What a phone needs to set itself up, given out by /discovery and announced on the local
        # network (mDNS, _homebrain._tcp). The public address is the tunnel's, so the phone uses
        # the same address at home and away. The app's issuer and client id default to the first
        # issuer and audience above.
        self.name = _env("HOMEBRAIN_NAME", "") or "Home Brain"
        self.public_url = _env("HOMEBRAIN_PUBLIC_URL", "").rstrip("/")
        self.app_issuer = _env("HOMEBRAIN_APP_ISSUER", "") or self.oidc_issuer
        self.app_client_id = _env("HOMEBRAIN_APP_CLIENT_ID", "") or (self.oidc_audiences[0] if self.oidc_audiences else "")

    def problems(self):
        out = []
        if not self.database_url:
            out.append("HOMEBRAIN_DATABASE_URL is not set")
        if not self.oidc_issuers:
            out.append("HOMEBRAIN_OIDC_ISSUERS is not set")
        if not self.oidc_audiences:
            out.append("HOMEBRAIN_OIDC_AUDIENCES is not set")
        if not self.actors:
            out.append("HOMEBRAIN_ACTORS is not set")
        return out


settings = Settings()
