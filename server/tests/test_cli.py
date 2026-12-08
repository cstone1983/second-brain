"""Runs the real homebrain CLI against the API served on a local port."""
import json
import os
import socket
import subprocess
import sys
import threading
import time

import pytest
import uvicorn

from conftest import token

CLI = os.path.join(os.path.dirname(__file__), "..", "cli", "homebrain")


@pytest.fixture(scope="module")
def api_url(app):
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    server = uvicorn.Server(uvicorn.Config(app, host="127.0.0.1", port=port, log_level="warning", lifespan="off"))
    t = threading.Thread(target=server.run, daemon=True)
    t.start()
    for _ in range(100):
        if server.started:
            break
        time.sleep(0.05)
    yield "http://127.0.0.1:%d" % port
    server.should_exit = True


def hb(api_url, action, data=None, user="hb-claude"):
    env = dict(os.environ, HOMEBRAIN_API_URL=api_url, HOMEBRAIN_TOKEN=token(user, aud="hb-machines"),
               HOMEBRAIN_CLI_ENV="/nonexistent")
    p = subprocess.run([sys.executable, CLI, action], input=json.dumps(data) if data is not None else "",
                       capture_output=True, text=True, env=env, timeout=30)
    return p.returncode, json.loads(p.stdout)


def test_cli_round_trip(api_url):
    code, out = hb(api_url, "whoami")
    assert code == 0 and out["result"]["actor"] == "claude"
    code, out = hb(api_url, "add", {"title": "Call the union hall", "type": "task", "area": "other"})
    assert code == 0, out
    eid = out["result"]["id"]
    assert out["result"]["review_status"] == "reviewed" and out["result"]["source"] == "chat"
    code, out = hb(api_url, "update", {"id": eid, "next_due": "2027-01-15"})
    assert code == 0 and out["result"]["next_due"] == "2027-01-15"
    code, out = hb(api_url, "search", {"q": "union hall"})
    assert any(x["id"] == eid for x in out["result"]["items"])
    code, out = hb(api_url, "history", {"id": eid})
    assert [h["action"] for h in out["result"]["items"]] == ["update", "insert"]
    code, out = hb(api_url, "revert", {"history_id": out["result"]["items"][0]["id"]})
    assert code == 0 and out["result"]["row"]["next_due"] is None
    code, out = hb(api_url, "add", {"kind": "person", "name": "Pat Example", "relationship": "teacher"})
    assert code == 0 and out["result"]["name"] == "Pat Example"


def test_cli_errors(api_url):
    code, out = hb(api_url, "add", {"title": "x", "type": "nonsense"})
    assert code == 1 and out["status"] == 400
    code, out = hb(api_url, "frobnicate", {})
    assert code == 2
    code, out = hb(api_url, "add", None)
    assert code == 2 and "needs JSON" in out["error"]
    code, out = hb(api_url, "soft-delete", {"id": "00000000-0000-0000-0000-000000000000"}, user="hb-review")
    assert code == 1 and out["status"] == 403


def test_cli_import(api_url):
    code, out = hb(api_url, "import", {
        "items": [
            {"ref": "tank", "kind": "asset", "name": "Septic tank", "property": "home"},
            {"ref": "pump", "title": "Pump the septic", "type": "maintenance", "date_status": "approximate",
             "date_from": "2027-04-01", "date_to": "2027-08-31", "recurrence": "3 years", "lead_days": 30},
            {"ref": "bad", "title": "x", "type": "nope"},
        ],
        "links": [{"from": "pump", "to": "tank", "kind": "about"}, {"from": "pump", "to": "missing"}],
    })
    assert code == 0, out
    r = out["result"]
    assert len(r["created"]) == 2 and len(r["errors"]) == 2
