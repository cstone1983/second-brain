import datetime as dt

import psycopg
import pytest

from conftest import DB, KEY, token


def test_health(client):
    r = client.get("/health")
    assert r.status_code == 200, r.text
    import glob
    import os
    latest = sorted(glob.glob(os.path.join(os.path.dirname(__file__), "..", "db", "migrations", "*.sql")))[-1]
    assert r.json()["database"] == os.path.basename(latest)


def test_sign_in_rules(client):
    assert client.get("/me").status_code == 401
    bad = {"authorization": "Bearer " + token("chris", iss="https://evil.test/")}
    assert client.get("/me", headers=bad).status_code == 401
    wrong_aud = {"authorization": "Bearer " + token("chris", aud="someone-else")}
    assert client.get("/me", headers=wrong_aud).status_code == 401
    expired = {"authorization": "Bearer " + token("chris", exp_in=-600)}
    assert client.get("/me", headers=expired).status_code == 401
    stranger = {"authorization": "Bearer " + token("mallory")}
    assert client.get("/me", headers=stranger).status_code == 403
    from cryptography.hazmat.primitives.asymmetric import rsa
    other = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    forged = {"authorization": "Bearer " + token("chris", key=other)}
    assert client.get("/me", headers=forged).status_code == 401
    ok = {"authorization": "Bearer " + token("chris")}
    assert client.get("/me", headers=ok).json()["actor"] == "chris"


def test_create_update_history(chris, claude):
    r = chris.post("/entries", {"title": "Replace fridge filter", "type": "maintenance", "area": "house",
                                "next_due": "2027-01-10", "recurrence": "6 months", "tags": ["Kitchen", "filter"]})
    assert r.status_code == 200, r.text
    e = r.json()
    assert e["source"] == "app" and e["review_status"] == "unreviewed"
    assert e["tags"] == ["kitchen", "filter"]
    assert e["field_sources"]["title"] == "chris"
    r = claude.patch("/entries/%s" % e["id"], {"property": "home", "lead_days": 7})
    assert r.status_code == 200, r.text
    detail = chris.get("/entries/%s" % e["id"]).json()
    acts = [(h["action"], h["changed_by"]) for h in detail["history"]]
    assert acts == [("update", "claude"), ("insert", "chris")]
    assert detail["history"][0]["changed"]["lead_days"] == [0, 7]


def test_validation(chris):
    assert chris.post("/entries", {"title": "x", "type": "bogus"}).status_code == 400
    assert chris.post("/entries", {"title": "x", "recurrence": "every so often"}).status_code == 400
    assert chris.post("/entries", {"title": "x", "nope": 1}).status_code == 400
    assert chris.post("/entries", {"body": ""}).status_code == 400
    assert chris.post("/entries", {"title": "x", "date_from": "2027-05-01", "date_to": "2027-03-01"}).status_code == 400
    assert chris.post("/people", {"relationship": "plumber"}).status_code == 400


def test_review_cannot_overwrite_chris(chris, review):
    e = chris.post("/entries", {"title": "Pumpkin festival", "type": "event", "date_status": "approximate",
                                "date_from": "2027-10-10", "date_to": "2027-10-20"}).json()
    r = review.patch("/entries/%s" % e["id"], {"date_from": "2027-10-16", "area": "kids"})
    assert r.status_code == 409
    assert r.json()["detail"]["fields"] == ["date_from"]
    # nothing was written
    assert chris.get("/entries/%s" % e["id"]).json()["item"]["area"] == "other"
    r = review.patch("/entries/%s" % e["id"], {"area": "kids", "review_status": "needs_chris",
                                               "review_question": "Found Oct 16 2027 on the school site. Use it?"})
    assert r.status_code == 200, r.text
    assert r.json()["field_sources"]["area"] == "claude-review"
    # once review set it, review may change it again
    assert review.patch("/entries/%s" % e["id"], {"area": "house"}).status_code == 200


def test_permissions(n8n, review, chris):
    e = chris.post("/entries", {"title": "Thing"}).json()
    assert n8n.patch("/entries/%s" % e["id"], {"title": "changed"}).status_code == 403
    assert review.post("/entries/%s/delete" % e["id"]).status_code == 403
    r = n8n.post("/entries", {"title": "From a job", "type": "task"})
    assert r.status_code == 200 and r.json()["type"] == "capture" and r.json()["source"] == "n8n"
    assert n8n.get("/home").status_code == 200


def test_soft_delete_restore_and_no_hard_delete(chris, claude):
    e = chris.post("/entries", {"title": "Delete me"}).json()
    assert claude.post("/entries/%s/delete" % e["id"]).status_code == 200
    assert chris.get("/entries/%s" % e["id"]).status_code == 404
    assert chris.get("/entries/%s?include_deleted=true" % e["id"]).status_code == 200
    assert claude.post("/entries/%s/restore" % e["id"]).status_code == 200
    with psycopg.connect(DB) as c:
        with pytest.raises(psycopg.errors.RaiseException):
            c.execute("DELETE FROM entries WHERE id = %s", (e["id"],))
    with psycopg.connect(DB) as c:
        with pytest.raises(psycopg.errors.RaiseException):
            c.execute("UPDATE history SET changed_by = 'x'")


def test_done_recurring_and_plain(chris):
    e = chris.post("/entries", {"title": "Pump septic", "type": "maintenance", "next_due": "2027-06-01",
                                "recurrence": "3 years"}).json()
    r = chris.post("/entries/%s/done" % e["id"], {"done_on": "2027-05-20", "note": "Used the usual company"})
    assert r.status_code == 200, r.text
    out = r.json()
    assert out["next_due"] == "2030-05-20"
    assert out["occurrence"]["status"] == "done" and out["occurrence"]["date"] == "2027-05-20"
    links = chris.get("/entries/%s" % e["id"]).json()["links"]
    assert links[0]["kind"] == "occurrence of" and links[0]["direction"] == "in"
    t = chris.post("/entries", {"title": "Call the hall", "type": "task"}).json()
    out = chris.post("/entries/%s/done" % t["id"]).json()
    assert out["entry"]["status"] == "done"
    assert chris.post("/entries/%s/done" % t["id"]).status_code == 409


def test_due(chris):
    today = dt.date.today()
    over = chris.post("/entries", {"title": "Overdue thing", "type": "task", "next_due": (today - dt.timedelta(days=3)).isoformat()}).json()
    lead = chris.post("/entries", {"title": "Quotes ahead", "type": "maintenance", "lead_days": 30,
                                   "next_due": (today + dt.timedelta(days=25)).isoformat()}).json()
    far = chris.post("/entries", {"title": "Far away", "type": "task", "next_due": (today + dt.timedelta(days=90)).isoformat()}).json()
    ev = chris.post("/entries", {"title": "Fair", "type": "event", "date": (today + dt.timedelta(days=5)).isoformat()}).json()
    d = chris.get("/due?days=14").json()
    ids = lambda k: {x["id"] for x in d[k]}
    assert over["id"] in ids("overdue")
    assert lead["id"] in ids("due_soon")
    assert far["id"] not in ids("due_soon") | ids("overdue")
    assert ev["id"] in ids("upcoming_events")


def test_links_tags_search(chris, claude):
    p = chris.post("/people", {"name": "Dana Plumber", "relationship": "contractor"}).json()
    a = chris.post("/assets", {"name": "Water heater", "model": "XR-500", "serial": "SN12345"}).json()
    e = chris.post("/entries", {"title": "Water heater flush", "body": "Annual flush, anode check"}).json()
    r = claude.post("/links", {"from_type": "entry", "from_id": e["id"], "to_type": "asset", "to_id": a["id"], "kind": "about"})
    assert r.status_code == 200, r.text
    again = claude.post("/links", {"from_type": "entry", "from_id": e["id"], "to_type": "asset", "to_id": a["id"], "kind": "about"})
    assert again.json()["id"] == r.json()["id"]
    claude.post("/links", {"from_type": "entry", "from_id": e["id"], "to_type": "person", "to_id": p["id"], "kind": "done by"})
    links = chris.get("/assets/%s" % a["id"]).json()["links"]
    assert links[0]["other"]["title"] == "Water heater flush"
    r = claude.post("/entries/%s/tags" % e["id"], {"add": ["plumbing", "Yearly"]})
    assert r.json()["tags"] == ["plumbing", "yearly"]
    r = claude.post("/entries/%s/tags" % e["id"], {"remove": ["yearly"]})
    assert r.json()["tags"] == ["plumbing"]
    found = chris.get("/search", params={"q": "anode"}).json()["items"]
    assert any(x["id"] == e["id"] for x in found)
    found = chris.get("/search", params={"q": "SN12345"}).json()["items"]
    assert any(x["id"] == a["id"] for x in found)
    found = chris.get("/search", params={"q": "plumbing"}).json()["items"]
    assert any(x["id"] == e["id"] for x in found)


def test_revert(chris, claude):
    e = chris.post("/entries", {"title": "Original", "area": "house"}).json()
    claude.patch("/entries/%s" % e["id"], {"title": "Claude's title", "area": "kids"})
    hist = chris.get("/entries/%s" % e["id"]).json()["history"]
    upd = [h for h in hist if h["changed_by"] == "claude"][0]
    r = chris.post("/history/%s/revert" % upd["id"])
    assert r.status_code == 200, r.text
    assert r.json()["row"]["title"] == "Original" and r.json()["row"]["area"] == "house"
    # an insert reverts to a soft delete
    ins = [h for h in hist if h["action"] == "insert"][0]
    assert chris.post("/history/%s/revert" % ins["id"]).json()["row"]["deleted_at"] is not None


def test_revert_refuses_when_changed_again(chris, claude):
    e = chris.post("/entries", {"title": "A"}).json()
    claude.patch("/entries/%s" % e["id"], {"title": "B"})
    chris.patch("/entries/%s" % e["id"], {"title": "C"})
    hist = chris.get("/entries/%s" % e["id"]).json()["history"]
    b = [h for h in hist if h["changed_by"] == "claude"][0]
    assert chris.post("/history/%s/revert" % b["id"]).status_code == 409


def test_capture_home_and_sync(chris, n8n):
    r = n8n.post("/entries/capture", {"text": "Water filter model WF-22 needs ordering", "source": "telegram"})
    assert r.status_code == 200, r.text
    assert r.json()["source"] == "telegram" and r.json()["type"] == "capture"
    home = chris.get("/home").json()
    assert home["counts"]["unreviewed"] >= 1
    assert any(x["id"] == r.json()["id"] for x in home["unreviewed"])
    s = chris.get("/sync").json()
    assert s["server_time"] and any(x["id"] == r.json()["id"] for x in s["entries"])
    s2 = chris.get("/sync", params={"since": s["server_time"]}).json()
    assert s2["entries"] == []


def test_list_filters(chris):
    chris.post("/entries", {"title": "Kid thing", "area": "kids", "type": "event", "date": "2027-03-14"})
    items = chris.get("/entries", params={"area": "kids", "type": "event", "date_from": "2027-03-01", "date_to": "2027-03-31"}).json()["items"]
    assert [i["title"] for i in items] == ["Kid thing"]


def test_500_has_traceback(client, monkeypatch):
    from homebrain_api import store
    def boom(*a, **k):
        raise RuntimeError("kaboom")
    monkeypatch.setattr(store, "search", boom)
    r = client.get("/search?q=x", headers={"authorization": "Bearer " + token("chris")})
    assert r.status_code == 500
    assert "kaboom" in r.json()["traceback"]


def test_second_issuer_accepted(client):
    t = token("hb-n8n", aud="hb-machines", iss="https://auth.example.test/application/o/homebrain-machines/")
    r = client.get("/me", headers={"authorization": "Bearer " + t})
    assert r.status_code == 200 and r.json()["actor"] == "n8n"


def test_spaces_and_offline_capture_id(chris, n8n):
    import uuid
    def house():
        return next((a for a in chris.get("/spaces").json()["areas"] if a["area"] == "house"),
                    {"area": "house", "entries": 0, "open": 0})
    before = house()
    chris.post("/entries", {"title": "Septic pump", "type": "maintenance", "area": "house", "property": "spaces-test"})
    chris.post("/people", {"name": "Plumber Pat"})
    s = chris.get("/spaces").json()
    assert house() == {"area": "house", "entries": before["entries"] + 1, "open": before["open"] + 1}
    assert {"property": "spaces-test", "entries": 1} in s["properties"]
    assert "Plumber Pat" in [x["name"] for x in s["people"]]
    cid = str(uuid.uuid4())
    a = chris.post("/entries/capture", {"text": "buy salt", "id": cid, "source": "app"})
    b = chris.post("/entries/capture", {"text": "buy salt", "id": cid, "source": "app"})
    assert a.status_code == 200 and a.json()["id"] == cid and b.json()["id"] == cid
    assert "id" not in a.json()["field_sources"]
    assert [e["id"] for e in chris.get("/entries", params={"type": "capture", "limit": 500}).json()["items"]].count(cid) == 1
    assert chris.post("/entries/capture", {"text": "x", "id": "nope"}).status_code == 400
