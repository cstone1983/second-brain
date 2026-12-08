"""Set-up details: /discovery, /setup and what the network announcement carries."""
from homebrain_api import discovery
from homebrain_api.config import Settings


def _settings(monkeypatch, **env):
    for k, v in env.items():
        monkeypatch.setenv(k, v)
    return Settings()


def test_discovery_defaults_to_first_issuer_and_audience(monkeypatch):
    s = _settings(monkeypatch, HOMEBRAIN_PUBLIC_URL="https://brain.example.test/")
    info = discovery.info(s)
    assert info["server_url"] == "https://brain.example.test"
    assert info["issuer"] == "https://auth.example.test/application/o/homebrain/"
    assert info["client_id"] == "hb-app"
    assert discovery.problems(s) == []


def test_discovery_overrides_and_txt(monkeypatch):
    s = _settings(monkeypatch, HOMEBRAIN_PUBLIC_URL="https://brain.example.test", HOMEBRAIN_NAME="Our Brain",
                  HOMEBRAIN_APP_ISSUER="https://id.example.test/app/", HOMEBRAIN_APP_CLIENT_ID="phone")
    txt = discovery.txt_records(s)
    assert txt == {"v": "1", "name": "Our Brain", "url": "https://brain.example.test",
                   "issuer": "https://id.example.test/app/", "client_id": "phone"}
    assert all(len(k) + len(v) + 1 <= 255 for k, v in txt.items())
    assert discovery.setup_link(s) == "homebrain://setup?server=https%3A%2F%2Fbrain.example.test"


def test_discovery_reports_missing_address(monkeypatch):
    monkeypatch.delenv("HOMEBRAIN_PUBLIC_URL", raising=False)
    s = Settings()
    assert discovery.problems(s)
    assert "isn't set up" in discovery.setup_page(s)


def test_endpoints_need_no_sign_in(client, monkeypatch):
    from homebrain_api import discovery as d
    monkeypatch.setattr(d, "settings", _settings(monkeypatch, HOMEBRAIN_PUBLIC_URL="https://brain.example.test"))
    r = client.get("/discovery")
    assert r.status_code == 200, r.text
    assert r.json()["ok"] is True and r.json()["server_url"] == "https://brain.example.test"
    page = client.get("/setup")
    assert page.status_code == 200
    assert "homebrain://setup?server=https%3A%2F%2Fbrain.example.test" in page.text
    assert "<svg" in page.text


def test_discovery_without_address_is_503(client, monkeypatch):
    from homebrain_api import discovery as d
    monkeypatch.delenv("HOMEBRAIN_PUBLIC_URL", raising=False)
    monkeypatch.setattr(d, "settings", Settings())
    r = client.get("/discovery")
    assert r.status_code == 503 and r.json()["ok"] is False
