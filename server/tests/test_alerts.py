"""Per-item phone alerts: the rules on an entry and the list the phone schedules."""
import datetime as dt
import zoneinfo

import pytest

from homebrain_api import alerts, fields

TZ = zoneinfo.ZoneInfo("America/New_York")
NOW = dt.datetime(2026, 12, 8, 9, 0, tzinfo=TZ)


def e(**kw):
    out = {"id": "e1", "title": "Thing", "type": "task", "status": "open", "lead_days": 0, "alerts": None}
    out.update(kw)
    return out


def test_rule_checking():
    assert fields._alerts(None, "alerts") is None
    assert fields._alerts("off", "alerts") == []
    assert fields._alerts([{"kind": "ALARM", "time": "7:30"}, {"days_before": 3}], "alerts") == [
        {"kind": "alarm", "days_before": 0, "time": "07:30"}, {"kind": "notify", "days_before": 3, "time": None}]
    for bad in ([{"kind": "siren"}], [{"time": "25:00"}], [{"days_before": -1}], [{"when": 1}], "soon", [1]):
        with pytest.raises(fields.Invalid):
            fields._alerts(bad, "alerts")


def test_default_rules():
    assert alerts.rules(e()) == [{"kind": "notify", "days_before": 0, "time": None}]
    assert [r["days_before"] for r in alerts.rules(e(lead_days=30))] == [30, 0]
    assert alerts.rules(e(type="note")) == []
    assert alerts.rules(e(alerts=[])) == []


def test_upcoming():
    rows = [
        e(id="a", title="Trash", next_due=dt.date(2026, 12, 9)),
        e(id="b", title="Custody swap", type="event", date=dt.date(2026, 12, 8),
          alerts=[{"kind": "alarm", "days_before": 0, "time": "17:15"}, {"kind": "notify", "days_before": 0, "time": "08:00"}]),
        e(id="c", title="Septic", next_due=dt.date(2027, 1, 2), lead_days=25),
        e(id="d", title="Done", next_due=dt.date(2026, 12, 9), status="done"),
        e(id="f", title="Off", next_due=dt.date(2026, 12, 9), alerts=[]),
    ]
    got = alerts.upcoming(rows, NOW, 30, "08:00")
    assert [(a["title"], a["kind"], a["at"]) for a in got] == [
        ("Custody swap", "alarm", "2026-12-08T17:15:00-05:00"),  # its 8 AM notice already passed
        ("Trash", "notify", "2026-12-09T08:00:00-05:00"),
        ("Septic", "notify", "2027-01-02T08:00:00-05:00"),       # lead notice was 8 AM today
    ]
    assert len({a["key"] for a in got}) == len(got)


def test_lead_alert_inside_window():
    got = alerts.upcoming([e(title="Septic", next_due=dt.date(2027, 1, 2), lead_days=20)], NOW, 30)
    assert [a["at"] for a in got] == ["2026-12-13T08:00:00-05:00", "2027-01-02T08:00:00-05:00"]


def test_endpoint(chris, claude):
    day = dt.date.today() + dt.timedelta(days=3)
    r = chris.post("/entries", {"title": "Alarm test", "type": "event", "date": day.isoformat(),
                                "alerts": [{"kind": "alarm", "days_before": 0, "time": "17:15"}]})
    assert r.status_code in (200, 201), r.text
    eid = r.json()["id"]
    assert r.json()["alerts"] == [{"kind": "alarm", "days_before": 0, "time": "17:15"}]
    body = claude.get("/alerts").json()
    assert body["errors"] == []
    mine = [a for a in body["alerts"] if a["entry_id"] == eid]
    assert [(a["kind"], a["at"][11:16], a["target"]) for a in mine] == [("alarm", "17:15", day.isoformat())]
    r = chris.patch("/entries/" + eid, {"alerts": "off"})
    assert r.status_code == 200, r.text
    assert r.json()["alerts"] == []
    assert not [a for a in claude.get("/alerts").json()["alerts"] if a["entry_id"] == eid]
    assert chris.patch("/entries/" + eid, {"alerts": [{"kind": "siren"}]}).status_code == 400
