"""Saved places and the arrive/leave alerts tied to them."""
import uuid

import pytest

from homebrain_api import alerts, fields


def test_place_rule_checking():
    pid = str(uuid.uuid4())
    assert fields._alerts([{"when": "ARRIVE", "place": pid}], "alerts") == [{"kind": "notify", "when": "arrive", "place": pid}]
    assert fields._alerts([{"kind": "alarm", "when": "leave", "place": pid},
                           {"kind": "notify", "days_before": 1}], "alerts") == [
        {"kind": "alarm", "when": "leave", "place": pid}, {"kind": "notify", "days_before": 1, "time": None}]
    for bad in ([{"when": "near", "place": pid}], [{"when": "arrive"}], [{"when": "arrive", "place": "x"}],
                [{"when": "arrive", "place": pid, "time": "08:00"}], [{"when": "arrive", "place": pid, "days_before": 2}]):
        with pytest.raises(fields.Invalid):
            fields._alerts(bad, "alerts")


def test_place_fields():
    ok = fields.clean("places", {"name": "Home", "latitude": "44.4", "longitude": -69.5, "radius_m": 150}, partial=False)
    assert ok["latitude"] == 44.4 and ok["radius_m"] == 150
    for bad in ({"name": "Home", "latitude": 44.4}, {"name": "Home", "latitude": 91, "longitude": 0},
                {"name": "Home", "latitude": 1, "longitude": 1, "radius_m": 50},
                {"name": "Home", "latitude": 1, "longitude": 1, "radius_m": 2500},
                {"name": "", "latitude": 1, "longitude": 1}, {"name": "Home", "latitude": "nan", "longitude": 1}):
        with pytest.raises(fields.Invalid):
            fields.clean("places", bad, partial=False)


def test_place_rules_and_timed_rules_stay_apart():
    import datetime as dt, zoneinfo
    home = {"id": "p1", "name": "Home", "latitude": 1.0, "longitude": 2.0, "radius_m": 200}
    gone = {"id": "p2", "name": "Old", "latitude": 1.0, "longitude": 2.0, "radius_m": 200, "deleted_at": "x"}
    rows = [
        {"id": "a", "title": "Gutter call", "type": "task", "status": "open",
         "alerts": [{"kind": "notify", "when": "arrive", "place": "p1"}]},
        {"id": "b", "title": "Filter", "type": "maintenance", "status": "open", "next_due": dt.date(2026, 12, 13),
         "alerts": [{"kind": "alarm", "when": "arrive", "place": "p1"}, {"kind": "notify", "days_before": 0, "time": "08:00"}]},
        {"id": "c", "title": "Gone place", "type": "task", "status": "open",
         "alerts": [{"kind": "notify", "when": "leave", "place": "p2"}]},
        {"id": "d", "title": "Done", "type": "task", "status": "done",
         "alerts": [{"kind": "notify", "when": "arrive", "place": "p1"}]},
    ]
    got = alerts.place_rules(rows, [home, gone])
    assert [(a["title"], a["kind"], a["when"], a["from"]) for a in got] == [
        ("Filter", "alarm", "arrive", "2026-12-13"), ("Gutter call", "notify", "arrive", None)]
    now = dt.datetime(2026, 12, 10, 7, 0, tzinfo=zoneinfo.ZoneInfo("America/New_York"))
    timed = alerts.upcoming(rows, now, 30)
    assert [(a["title"], a["at"][:16]) for a in timed] == [("Filter", "2026-12-13T08:00")]
    assert [p["name"] for p in alerts.place_list([home, gone])] == ["Home"]


def test_places_endpoints(chris, claude):
    r = chris.post("/places", {"name": "Home", "address": "1 Test Road", "latitude": 44.5, "longitude": -69.6})
    assert r.status_code in (200, 201), r.text
    place = r.json()
    assert place["radius_m"] == 150
    pid = place["id"]
    r = chris.patch("/places/" + pid, {"radius_m": 400})
    assert r.status_code == 200 and r.json()["radius_m"] == 400, r.text
    assert chris.patch("/places/" + pid, {"radius_m": 20}).status_code == 400
    assert chris.post("/places", {"name": "No spot"}).status_code == 400
    assert [p["id"] for p in chris.get("/places").json()["items"]].count(pid) == 1

    r = chris.post("/entries", {"title": "Grab the mail", "type": "task",
                                "alerts": [{"kind": "notify", "when": "arrive", "place": pid}]})
    assert r.status_code in (200, 201), r.text
    eid = r.json()["id"]
    assert chris.post("/entries", {"title": "Bad", "type": "task",
                                   "alerts": [{"when": "arrive", "place": str(uuid.uuid4())}]}).status_code == 400

    body = claude.get("/alerts").json()
    assert body["errors"] == []
    assert any(p["id"] == pid and p["radius_m"] == 400 for p in body["places"])
    mine = [a for a in body["place_alerts"] if a["entry_id"] == eid]
    assert [(a["when"], a["place_id"], a["place_name"], a["from"]) for a in mine] == [("arrive", pid, "Home", None)]
    assert not [a for a in body["alerts"] if a["entry_id"] == eid]

    hist = chris.get("/places/" + pid).json()["history"]
    assert [h["action"] for h in hist][:2] in (["update", "insert"], ["insert", "update"])

    assert chris.post("/places/%s/delete" % pid).status_code == 200
    body = claude.get("/alerts").json()
    assert not [p for p in body["places"] if p["id"] == pid]
    assert not [a for a in body["place_alerts"] if a["entry_id"] == eid]
    assert chris.post("/places/%s/restore" % pid).status_code == 200
    assert "places" in chris.get("/sync").json()
