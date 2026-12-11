"""Maintenance plan packs and appliance records with warranty alerts."""
import datetime as dt
import zoneinfo

from homebrain_api import alerts, plans

TZ = zoneinfo.ZoneInfo("America/New_York")


def test_pack_dates():
    today = dt.date(2026, 12, 10)
    spring = {i["key"]: i for i in plans._items(plans.pack("spring"), today)}
    assert spring["spring-gutters"]["first_due"] == "2027-04-15"
    assert spring["spring-faucets"]["first_due"] == "2027-04-30"
    assert all(i["recurrence"] == "1 year" for i in spring.values())
    fall = {i["key"]: i for i in plans._items(plans.pack("fall"), dt.date(2026, 9, 1))}
    assert fall["fall-heating"]["first_due"] == "2026-09-15"
    yr = {i["key"]: i for i in plans._items(plans.pack("year-round"), today)}
    assert yr["yr-hvac-filter"]["recurrence"] == "3 months"
    assert yr["yr-hvac-filter"]["first_due"] == "2027-01-01"
    keys = [i[0] for p in plans.PACKS for i in p["items"]]
    assert len(keys) == len(set(keys))


def test_add_pack_and_tick(chris):
    r = chris.post("/plans/year-round/add", {"items": ["yr-smoke-co", "yr-gfci"]})
    assert r.status_code == 200, r.text
    added = r.json()["added"]
    assert [e["title"] for e in added] == ["Test the smoke and CO alarms", "Test the GFCI outlets"]
    smoke = added[0]
    assert smoke["type"] == "maintenance" and smoke["recurrence"] == "6 months"
    assert "plan:yr-smoke-co" in smoke["tags"]
    # adding again skips what is there
    again = chris.post("/plans/year-round/add", {"items": ["yr-smoke-co"]}).json()
    assert again["added"] == [] and again["skipped"] == ["yr-smoke-co"]
    # the listing marks it as added
    packs = {p["key"]: p for p in chris.get("/plans").json()["packs"]}
    items = {i["key"]: i for i in packs["year-round"]["items"]}
    assert items["yr-smoke-co"]["added"] == smoke["id"]
    assert items["yr-fridge-coils"]["added"] is None
    # ticking it done rolls the next one forward from the day it was done
    out = chris.post("/entries/%s/done" % smoke["id"], {"done_on": "2027-01-20"}).json()
    assert out["next_due"] == "2027-07-20"
    assert chris.get("/plans").status_code == 200
    # unknown pack or item
    assert chris.post("/plans/winter/add").status_code == 404
    assert chris.post("/plans/spring/add", {"items": ["nope"]}).status_code == 400


def test_appliance_fields(chris):
    r = chris.post("/assets", {"name": "Dishwasher", "brand": "Bosch", "model": "SHX78", "serial": "FD1234",
                               "category": "Kitchen", "purchase_date": "2026-11-02", "purchase_price": "849.99",
                               "bought_from": "Appliance store", "warranty_end": "2027-11-02"})
    assert r.status_code in (200, 201), r.text
    a = r.json()
    assert a["brand"] == "Bosch" and float(a["purchase_price"]) == 849.99 and a["warranty_alerts"] is True
    r = chris.patch("/assets/" + a["id"], {"warranty_alerts": "off", "purchase_price": None})
    assert r.status_code == 200, r.text
    assert r.json()["warranty_alerts"] is False and r.json()["purchase_price"] is None
    assert chris.patch("/assets/" + a["id"], {"purchase_price": -3}).status_code == 400
    hits = chris.get("/search", params={"q": "Bosch"}).json()
    assert any(h.get("id") == a["id"] for h in hits.get("results", hits.get("items", [])))


def test_warranty_alerts():
    now = dt.datetime(2026, 12, 10, 9, 0, tzinfo=TZ)
    rows = [
        {"id": "a1", "name": "Fridge", "warranty_end": dt.date(2027, 3, 1), "warranty_alerts": True},
        {"id": "a2", "name": "Washer", "warranty_end": dt.date(2027, 1, 5), "warranty_alerts": True},
        {"id": "a3", "name": "Old TV", "warranty_end": dt.date(2027, 1, 5), "warranty_alerts": False},
        {"id": "a4", "name": "Mixer", "warranty_end": None, "warranty_alerts": True},
    ]
    got = alerts.warranty(rows, now, 120)
    # Fridge: 90 days before was Dec 1 (passed), 30 days before is Jan 30. Washer: both passed.
    assert [(a["entry_id"], a["days_before"], a["at"][:10]) for a in got] == [("asset:a1", 30, "2027-01-30")]
    assert got[0]["label"] == "Warranty ends in 30 days, on Mar 1, 2027"
    assert got[0]["title"] == "Fridge warranty"
    later = alerts.warranty(rows, dt.datetime(2026, 11, 1, 9, 0, tzinfo=TZ), 120)
    assert sorted((a["entry_id"], a["days_before"]) for a in later) == [("asset:a1", 30), ("asset:a1", 90), ("asset:a2", 30)]


def test_warranty_endpoint(chris, claude):
    end = (dt.date.today() + dt.timedelta(days=60)).isoformat()
    a = chris.post("/assets", {"name": "Water heater", "warranty_end": end}).json()
    mine = [x for x in claude.get("/alerts", params={"days": 45}).json()["alerts"] if x["entry_id"] == "asset:" + a["id"]]
    assert [x["days_before"] for x in mine] == [30]
    assert mine[0]["item_kind"] == "assets" and mine[0]["item_id"] == a["id"]
    chris.patch("/assets/" + a["id"], {"warranty_alerts": False})
    assert not [x for x in claude.get("/alerts", params={"days": 45}).json()["alerts"] if x["entry_id"] == "asset:" + a["id"]]
