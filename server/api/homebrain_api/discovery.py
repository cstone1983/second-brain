"""What a phone needs to set itself up: the server's public address and the sign-in it uses.

All of it is public (the app is a public client that signs in with PKCE), so it is served without
sign-in by /discovery and /setup, and announced on the local network by announce.py.
"""
import html
import urllib.parse

from . import __version__
from .config import settings

SERVICE_TYPE = "_homebrain._tcp.local."


def info(s=None):
    s = s or settings
    return {"service": "homebrain", "v": 1, "name": s.name, "server_url": s.public_url,
            "issuer": s.app_issuer, "client_id": s.app_client_id, "version": __version__}


def problems(s=None):
    s = s or settings
    out = []
    if not s.public_url.startswith("https://"):
        out.append("HOMEBRAIN_PUBLIC_URL is not set to an https:// address")
    if not s.app_issuer.startswith("https://"):
        out.append("no app issuer (HOMEBRAIN_APP_ISSUER or HOMEBRAIN_OIDC_ISSUERS)")
    if not s.app_client_id:
        out.append("no app client id (HOMEBRAIN_APP_CLIENT_ID or HOMEBRAIN_OIDC_AUDIENCES)")
    return out


def setup_link(s=None):
    """The link the app opens: homebrain://setup?server=<public address>. The app then reads the
    rest from <server>/discovery, so a link or QR code never carries more than the address."""
    s = s or settings
    return "homebrain://setup?server=" + urllib.parse.quote(s.public_url, safe="")


def txt_records(s=None):
    s = s or settings
    return {"v": "1", "name": s.name, "url": s.public_url, "issuer": s.app_issuer, "client_id": s.app_client_id}


def qr_svg(text):
    try:
        import io
        import segno
        buf = io.BytesIO()
        segno.make(text, error="m").save(buf, kind="svg", scale=6, border=2, xmldecl=False, svgns=True)
        return buf.getvalue().decode()
    except Exception:
        return ""


def setup_page(s=None):
    s = s or settings
    e = html.escape
    if problems(s):
        body = "<p>This server isn't set up to give out its address yet: %s.</p>" % e("; ".join(problems(s)))
    else:
        link = setup_link(s)
        body = ("<p>Scan this with the phone's camera, or open this page on the phone and tap the button.</p>"
                "<div class=qr>%s</div><p><a class=btn href=\"%s\">Open in Home Brain</a></p>"
                "<p class=small>Or type this address into the app: <code>%s</code></p>") % (qr_svg(link), e(link), e(s.public_url))
    return ("<!doctype html><html><head><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">"
            "<title>Set up %s</title><style>body{font-family:system-ui,sans-serif;max-width:32rem;margin:2rem auto;padding:0 1rem;"
            "line-height:1.5}.qr svg{width:16rem;height:auto}.btn{display:inline-block;padding:.6rem 1rem;border-radius:.5rem;"
            "background:#2f6f5e;color:#fff;text-decoration:none}.small{color:#555;font-size:.9rem}</style></head>"
            "<body><h1>Set up %s</h1>%s</body></html>") % (e(s.name), e(s.name), body)
