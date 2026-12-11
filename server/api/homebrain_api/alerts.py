"""Phone alerts. Each entry carries its own alert rules (see fields._alerts); this turns them into
the dated notifications and alarms the phone schedules for itself, so they fire with no connection."""
import datetime as dt

DEFAULT_TYPES = ("task", "maintenance", "agreement", "event")


def target_date(e):
    """The day an entry's alerts count back from: its next due date, else its date."""
    for k in ("next_due", "date", "date_from"):
        v = e.get(k)
        if v:
            return v if isinstance(v, dt.date) else dt.date.fromisoformat(str(v)[:10])
    return None


def rules(e):
    """The entry's alert rules. No rules set: a notification at the lead time and one on the day,
    for tasks, maintenance, agreements and events."""
    r = e.get("alerts")
    if r is not None:
        return list(r)
    if e.get("type") not in DEFAULT_TYPES:
        return []
    lead = int(e.get("lead_days") or 0)
    out = [{"kind": "notify", "days_before": 0, "time": None}]
    if lead > 0:
        out.insert(0, {"kind": "notify", "days_before": lead, "time": None})
    return out


def _time(s, default):
    try:
        h, m = str(s or default).split(":")[:2]
        return dt.time(int(h), int(m))
    except (ValueError, TypeError):
        return dt.time(8, 0)


def upcoming(entries, now, days, default_time="08:00"):
    """Alerts due between `now` (an aware datetime in the home time zone) and `days` later, soonest
    first. Each has a stable key so the phone can tell a moved alert from a new one."""
    out = []
    end = now + dt.timedelta(days=days)
    for e in entries:
        if e.get("deleted_at") or e.get("status") != "open":
            continue
        target = target_date(e)
        for r in rules(e):
            if r.get("when"):
                continue  # place alerts: the phone fires these itself, see place_rules
            if r.get("on"):
                # a set day, whatever the item's date (or with no date at all)
                try:
                    day = dt.date.fromisoformat(str(r["on"])[:10])
                except ValueError:
                    continue
                key_day = "on " + day.isoformat()
            elif target is None:
                continue
            else:
                day = target - dt.timedelta(days=int(r.get("days_before") or 0))
                key_day = target
            at = dt.datetime.combine(day, _time(r.get("time"), default_time), tzinfo=now.tzinfo)
            if not (now <= at < end):
                continue
            out.append({
                "key": "%s|%s|%s|%s|%s" % (e["id"], r.get("kind"), r.get("days_before") or 0, r.get("time") or "", key_day),
                "entry_id": str(e["id"]),
                "title": e.get("title") or (e.get("body") or "")[:80] or "Home Brain item",
                "property": e.get("property"),
                "type": e.get("type"),
                "kind": r.get("kind") or "notify",
                "at": at.isoformat(),
                "target": (target or day).isoformat(),
                "days_before": 0 if r.get("on") else int(r.get("days_before") or 0),
                "on": day.isoformat() if r.get("on") else None,
            })
    out.sort(key=lambda a: (a["at"], a["title"]))
    return out


def place_rules(entries, places):
    """Arrive and leave alerts for the phone's geofences. Each fires the next time the phone gets
    to (or leaves) the place on or after the item's date ("from"), or any time when the item has
    no date. Rules for a deleted place are dropped."""
    live = {str(p["id"]): p for p in places if not p.get("deleted_at")}
    out = []
    for e in entries:
        if e.get("deleted_at") or e.get("status") != "open":
            continue
        target = target_date(e)
        for r in rules(e):
            if not r.get("when"):
                continue
            place = live.get(str(r.get("place")))
            if not place:
                continue
            out.append({
                "key": "%s|%s|%s|%s|%s" % (e["id"], r.get("kind"), r["when"], place["id"], target or ""),
                "entry_id": str(e["id"]),
                "title": e.get("title") or (e.get("body") or "")[:80] or "Home Brain item",
                "type": e.get("type"),
                "kind": r.get("kind") or "notify",
                "when": r["when"],
                "place_id": str(place["id"]),
                "place_name": place.get("name") or "",
                "from": target.isoformat() if target else None,
            })
    out.sort(key=lambda a: (a["place_name"], a["title"]))
    return out


def place_list(places):
    """The saved places the phone draws geofences around."""
    return [{"id": str(p["id"]), "name": p.get("name") or "", "address": p.get("address") or "",
             "latitude": p["latitude"], "longitude": p["longitude"], "radius_m": int(p.get("radius_m") or 150)}
            for p in places if not p.get("deleted_at")]


WARRANTY_DAYS = (90, 30)


def _long_date(d):
    return "%s %d, %d" % (d.strftime("%b"), d.day, d.year)


def warranty(assets, now, days, default_time="08:00"):
    """Notifications 90 and 30 days before each appliance's warranty ends, for assets with a
    warranty_end and warranty_alerts on. The phone opens the asset: entry_id is "asset:<id>"."""
    out = []
    end_of_window = now + dt.timedelta(days=days)
    for a in assets:
        if a.get("deleted_at") or a.get("warranty_alerts") is False:
            continue
        end = a.get("warranty_end")
        if not end:
            continue
        if not isinstance(end, dt.date):
            try:
                end = dt.date.fromisoformat(str(end)[:10])
            except ValueError:
                continue
        for before in WARRANTY_DAYS:
            day = end - dt.timedelta(days=before)
            at = dt.datetime.combine(day, _time(None, default_time), tzinfo=now.tzinfo)
            if not (now <= at < end_of_window):
                continue
            out.append({
                "key": "asset:%s|warranty|%d|%s" % (a["id"], before, end.isoformat()),
                "entry_id": "asset:%s" % a["id"],
                "item_kind": "assets",
                "item_id": str(a["id"]),
                "title": "%s warranty" % (a.get("name") or "Appliance"),
                "property": a.get("property"),
                "type": "warranty",
                "kind": "notify",
                "at": at.isoformat(),
                "target": end.isoformat(),
                "days_before": before,
                "on": None,
                "label": "Warranty ends in %d days, on %s" % (before, _long_date(end)),
            })
    return out
