"""The schedule-only account (Autopilot): it sees the kids' entries, and nothing else, anywhere."""
import re

import pytest


@pytest.fixture(scope="module")
def made(chris):
    def add(**kw):
        r = chris.post("/entries", kw)
        assert r.status_code == 200, r.text
        return r.json()["id"]
    return {
        "split": add(title="Winter split zebra", type="agreement", area="kids", date_from="2031-12-24", date_to="2032-01-04", body="Here on the 24th.", tags=["divorce", "custody"]),
        "pickup": add(title="Pick up zebra", type="task", area="kids", date="2031-12-30"),
        "standing": add(title="Standing zebra agreement", type="agreement", area="kids", body="Two nights, then two."),
        "trip": add(title="Trip zebra", type="event", area="other", date="2031-12-28", tags=["schedule"], body="Hotel booking 123"),
        "plain": add(title="Dentist zebra", type="event", area="other", date="2031-12-28"),
        "court": add(title="Court zebra", type="event", area="divorce", date="2031-12-28", tags=["schedule", "kids"]),
        "money": add(title="Balance zebra", type="note", area="finance", date="2031-12-28", tags=["schedule"]),
        "clinic": add(title="Clinic zebra", type="event", area="kids", date="2031-12-28", tags=["medical"]),
        "school": add(title="School zebra", type="reference", area="kids", date="2031-12-28"),
    }


def titles(who, **params):
    r = who.get("/schedule", params={"date_from": "2031-12-20", "date_to": "2032-01-10", **params})
    assert r.status_code == 200, r.text
    return [i["title"] for i in r.json()["items"]]


def test_sees_the_kids_and_what_is_tagged_for_it(autopilot, made):
    assert titles(autopilot) == ["Winter split zebra", "Trip zebra", "Pick up zebra"]
    assert "Standing zebra agreement" in titles(autopilot, undated="true")
    assert titles(autopilot, date_from="2032-01-03") == ["Winter split zebra"]


def test_search_never_leaves_the_schedule(autopilot, made):
    assert titles(autopilot, q="split") == ["Winter split zebra"]
    for word in ("court", "balance", "dentist", "clinic", "hotel booking", "school", "finance"):
        assert titles(autopilot, q=word, undated="true") == [], word


def test_only_the_needed_fields(autopilot, made):
    items = autopilot.get("/schedule", params={"date_from": "2031-12-20", "date_to": "2032-01-10"}).json()["items"]
    assert set(items[0]) == {"id", "title", "body", "type", "status", "area", "date", "date_from", "date_to", "date_status", "next_due", "recurrence", "updated_at"}
    assert {i["title"]: i["body"] for i in items}["Trip zebra"] == ""


def test_every_other_route_refuses_it(app, client, autopilot, made):
    """Walks every route the API has, so a new one is covered the day it is added."""
    open_to_all = {"/health", "/discovery", "/setup", "/openapi.json", "/me", "/schedule"}
    seen = 0
    for route in app.routes:
        if route.path in open_to_all:
            continue
        path = route.path.replace("{row_id}", made["split"]).replace("{link_id}", made["split"]).replace("{history_id}", "1").replace("{pack}", "spring")
        for kind in ("entries", "people", "assets", "attachments", "places") if "{kind}" in path else ("",):
            for method in route.methods - {"HEAD", "OPTIONS"}:
                r = client.request(method, re.sub(r"\{kind\}", kind, path), headers=autopilot.h, json={} if method != "GET" else None)
                if (method, route.path, kind) == ("POST", "/{kind}", "attachments"):
                    assert r.status_code == 400  # nobody adds files this way
                    continue
                assert r.status_code == 403, (method, path, kind, r.status_code)
                seen += 1
    assert seen > 40


def test_it_cannot_write_through_its_own_route(client, autopilot, made):
    r = client.post("/schedule", headers=autopilot.h, json={"title": "x"})
    assert r.status_code in (403, 404, 405)


def test_the_others_are_as_before(chris, claude, n8n):
    for who in (chris, claude, n8n):
        assert who.get("/home").status_code == 200
        assert who.get("/schedule").status_code == 403
