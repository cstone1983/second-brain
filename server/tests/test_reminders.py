"""The daily reminder and weekly digest that n8n sends on Telegram."""
import datetime as dt

from homebrain_api import messages

T = dt.date(2026, 12, 8)


def e(title, due=None, lead=0, **kw):
    out = {"title": title, "property": None}
    if due is not None:
        d = T + dt.timedelta(days=due)
        out.update(due_on=d.isoformat(), alert_from=(d - dt.timedelta(days=lead)).isoformat())
    out.update(kw)
    return out


def test_when_text():
    assert messages.when_text(T, T) == "due today"
    assert messages.when_text(T + dt.timedelta(days=1), T) == "due tomorrow"
    assert messages.when_text(T - dt.timedelta(days=1), T) == "1 day overdue"
    assert messages.when_text(T - dt.timedelta(days=4), T) == "4 days overdue"
    assert messages.when_text(T + dt.timedelta(days=9), T) == "due Thu Dec 17 (9 days)"
    assert messages.when_text(None, T) == "date unknown"


def test_daily_only_alerts_inside_lead_time():
    due = {"overdue": [e("Furnace filter", -2)],
           "due_soon": [e("Septic quotes", 25, lead=30), e("Car registration", 9, lead=3), e("Trash", 1)],
           "upcoming_events": [e("Fair", date=(T + dt.timedelta(days=1)).isoformat()),
                               e("Later fair", date=(T + dt.timedelta(days=5)).isoformat())]}
    r = messages.daily(due, T)
    assert r["send"] is True
    assert "Furnace filter: 2 days overdue" in r["text"]
    assert "Septic quotes: due Sat Jan 2 (25 days)" in r["text"]
    assert "Trash: due tomorrow" in r["text"]
    assert "Car registration" not in r["text"]  # its 3-day lead hasn't started
    assert "- Fair: tomorrow" in r["text"] and "Later fair" not in r["text"]
    assert r["counts"] == {"overdue": 1, "due_soon": 2, "events": 1}


def test_daily_is_silent_when_nothing_is_due():
    r = messages.daily({"overdue": [], "due_soon": [e("Later", 9, lead=3)], "upcoming_events": []}, T)
    assert r == {"send": False, "text": "", "counts": {"overdue": 0, "due_soon": 0, "events": 0}}


def test_long_lists_are_cut():
    r = messages.daily({"overdue": [e("Item %d" % i, -1) for i in range(40)], "due_soon": [], "upcoming_events": []}, T)
    assert "and 15 more in the app" in r["text"]
    assert len(r["text"]) < 4096


def test_weekly_digest():
    due = {"overdue": [e("Furnace filter", -2)], "due_soon": [e("Trash", 3), e("Septic quotes", 25, lead=30)],
           "upcoming_events": [e("School concert", date=(T + dt.timedelta(days=4)).isoformat())]}
    r = messages.weekly(due, [{"title": "New fridge filter"}], {"unreviewed": 2, "needs_chris": 1}, T)
    assert r["send"] is True
    for part in ("Overdue", "Due this week", "Trash: due Fri Dec 11 (3 days)", "Events this week",
                 "School concert", "Added this week", "New fridge filter", "1 waiting for your answer", "2 not reviewed yet"):
        assert part in r["text"], part
    assert "Septic quotes" not in r["text"]  # due beyond the week
    assert messages.weekly({}, [], {}, T)["send"] is False


def test_endpoints(chris, n8n):
    from homebrain_api.main import today as home_today
    today = home_today()
    over = chris.post("/entries", {"title": "Reminder test overdue", "type": "task",
                                   "next_due": (today - dt.timedelta(days=3)).isoformat()}).json()
    r = n8n.get("/reminders/daily")
    assert r.status_code == 200, r.text
    body = r.json()
    assert body["send"] is True and body["errors"] == []
    assert "Reminder test overdue: 3 days overdue" in body["text"]
    w = n8n.get("/reminders/weekly").json()
    assert w["send"] is True and w["errors"] == []
    assert "Reminder test overdue" in w["text"]
    chris.post("/entries/%s/done" % over["id"])
    assert "Reminder test overdue" not in n8n.get("/reminders/daily").json()["text"]


def test_endpoints_need_sign_in(client):
    assert client.get("/reminders/daily").status_code == 401


def test_notify_sends_the_secret(claude, monkeypatch):
    import http.server
    import json
    import threading
    from homebrain_api import main
    got = {}

    class H(http.server.BaseHTTPRequestHandler):
        def do_POST(self):
            got["secret"] = self.headers.get("x-homebrain-secret")
            got["body"] = json.loads(self.rfile.read(int(self.headers["content-length"])))
            self.send_response(200)
            self.end_headers()

        def log_message(self, *a):
            pass

    srv = http.server.HTTPServer(("127.0.0.1", 0), H)
    threading.Thread(target=srv.handle_request, daemon=True).start()
    monkeypatch.setattr(main.settings, "notify_webhook", "http://127.0.0.1:%d/hook" % srv.server_port)
    monkeypatch.setattr(main.settings, "notify_secret", "s3cret")
    r = claude.post("/notify", {"text": "hello"})
    srv.server_close()
    assert r.status_code == 200, r.text
    assert got == {"secret": "s3cret", "body": {"text": "hello", "from": "claude"}}
