import datetime as dt


def test_undo_done_plain_task(chris):
    t = chris.post("/entries", {"title": "Return library books", "type": "task"}).json()
    assert chris.post("/entries/%s/done" % t["id"]).status_code == 200
    r = chris.post("/entries/%s/undone" % t["id"])
    assert r.status_code == 200, r.text
    e = r.json()["entry"]
    assert e["status"] == "open" and e["done_at"] is None
    # an open, non-recurring item has nothing to take back
    assert chris.post("/entries/%s/undone" % t["id"]).status_code == 409


def test_undo_done_recurring(chris):
    e = chris.post("/entries", {"title": "Change furnace filter", "type": "maintenance",
                                "next_due": "2027-02-01", "recurrence": "3 months"}).json()
    out = chris.post("/entries/%s/done" % e["id"], {"done_on": "2027-01-30"}).json()
    occ = out["occurrence"]["id"]
    assert out["next_due"] == "2027-04-30"
    r = chris.post("/entries/%s/undone" % e["id"])
    assert r.status_code == 200, r.text
    assert r.json()["entry"]["next_due"] == "2027-02-01"
    assert r.json()["occurrence"] == occ
    assert chris.get("/entries/%s" % occ).status_code == 404
    assert not [l for l in chris.get("/entries/%s" % e["id"]).json()["links"] if l["kind"] == "occurrence of"]
    # nothing left to take back
    assert chris.post("/entries/%s/undone" % e["id"]).status_code == 409


def test_tasks_list(chris):
    today = dt.date.today()
    later = chris.post("/entries", {"title": "Book chimney sweep", "type": "task",
                                    "next_due": (today + dt.timedelta(days=9)).isoformat()}).json()
    soon = chris.post("/entries", {"title": "Pay water bill", "type": "task",
                                   "next_due": today.isoformat()}).json()
    nodate = chris.post("/entries", {"title": "Sort the garage", "type": "task"}).json()
    note = chris.post("/entries", {"title": "Paint colour is Sea Salt", "type": "note"}).json()
    home = chris.post("/places", {"name": "Home", "latitude": 44.1, "longitude": -70.2, "radius_m": 200}).json()
    milk = chris.post("/entries", {"title": "Bring in the bins", "type": "task", "alerts": [
        {"kind": "notify", "when": "arrive", "place": home["id"]}]}).json()
    rec = chris.post("/entries", {"title": "Test smoke alarms", "type": "maintenance",
                                  "next_due": (today - dt.timedelta(days=2)).isoformat(), "recurrence": "6 months"}).json()
    chris.post("/entries/%s/done" % rec["id"])
    done = chris.post("/entries", {"title": "Mail the form", "type": "task"}).json()
    chris.post("/entries/%s/done" % done["id"])

    r = chris.get("/tasks")
    assert r.status_code == 200, r.text
    d = r.json()
    ids = [x["id"] for x in d["open"]]
    assert note["id"] not in ids
    assert ids.index(soon["id"]) < ids.index(later["id"]) < ids.index(nodate["id"])
    assert rec["id"] in ids  # rolled forward, still open
    bins = next(x for x in d["open"] if x["id"] == milk["id"])
    assert bins["place_rules"] == [{"when": "arrive", "kind": "notify", "place": home["id"], "name": "Home"}]
    assert next(x for x in d["open"] if x["id"] == soon["id"])["due_on"] == today.isoformat()
    done_ids = {x["id"]: x for x in d["done"]}
    assert done["id"] in done_ids and done_ids[done["id"]]["occurrence_of"] is None
    occ = [x for x in d["done"] if x.get("occurrence_of") == rec["id"]]
    assert len(occ) == 1
    # a deleted place drops out of the rules shown
    chris.post("/places/%s/delete" % home["id"])
    bins = next(x for x in chris.get("/tasks").json()["open"] if x["id"] == milk["id"])
    assert bins["place_rules"] == []
