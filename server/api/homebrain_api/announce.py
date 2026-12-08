"""Announce Home Brain on the local network (mDNS / DNS-SD, service type _homebrain._tcp), so the
app can find it and set itself up. The TXT record carries the public address and the sign-in
details from /discovery; the app checks them against <url>/discovery before it uses them.

Runs as its own container on the host network (compose service "announce"). Settings:
  HOMEBRAIN_PUBLIC_URL      required; nothing is announced without it
  HOMEBRAIN_ANNOUNCE_IP     the LAN address to announce on (default: the address of the default route)
  HOMEBRAIN_ANNOUNCE_PORT   port in the SRV record (default 8080; the app uses the url, not this)
"""
import logging
import os
import re
import signal
import socket
import threading

from .config import settings
from .discovery import SERVICE_TYPE, problems, txt_records

log = logging.getLogger("homebrain.announce")


def lan_ip():
    ip = os.environ.get("HOMEBRAIN_ANNOUNCE_IP", "").strip()
    if ip:
        return ip
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("192.0.2.1", 9))  # no packet is sent; this only picks the outgoing interface
        return s.getsockname()[0]
    finally:
        s.close()


def instance_name(name):
    clean = re.sub(r"[^A-Za-z0-9 ._-]", "", name).strip() or "Home Brain"
    return clean[:60]


def build(ip):
    from zeroconf import ServiceInfo
    host = re.sub(r"[^a-z0-9-]", "-", socket.gethostname().lower()) or "homebrain"
    name = instance_name(settings.name)
    return ServiceInfo(SERVICE_TYPE, "%s.%s" % (name, SERVICE_TYPE), addresses=[socket.inet_aton(ip)],
                       port=int(os.environ.get("HOMEBRAIN_ANNOUNCE_PORT", "8080") or 8080),
                       properties=txt_records(), server="%s-homebrain.local." % host)


def main():
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    stop = threading.Event()
    for sig in (signal.SIGTERM, signal.SIGINT):
        signal.signal(sig, lambda *_: stop.set())
    bad = problems()
    if bad:
        # Exiting would make Docker restart us in a loop; wait quietly instead.
        log.warning("not announcing: %s", "; ".join(bad))
        stop.wait()
        return
    from zeroconf import IPVersion, Zeroconf
    ip = lan_ip()
    info = build(ip)
    zc = Zeroconf(interfaces=[ip], ip_version=IPVersion.V4Only)
    try:
        zc.register_service(info, allow_name_change=True)
        log.info("announcing %s on %s for %s", info.name, ip, settings.public_url)
        stop.wait()
    finally:
        try:
            zc.unregister_service(info)
        finally:
            zc.close()


if __name__ == "__main__":
    main()
