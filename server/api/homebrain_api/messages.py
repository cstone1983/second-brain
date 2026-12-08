"""Plain-text messages for n8n to send on Telegram: the daily reminder and the weekly digest.

The wording lives here, tested, so the n8n workflows stay thin: fetch, then send what comes back
(nothing when `send` is false). Plain text on purpose: no Markdown, so titles never need escaping.
"""
import datetime as dt

MAX_LINES = 25  # per section; Telegram caps a message at 4096 characters


def _d(v):
    if isinstance(v, dt.date):
        return v
    try:
        return dt.date.fromisoformat(str(v)[:10])
    except Exception:
        return None


def when_text(due_on, today):
    d = _d(due_on)
    if d is None:
        return "date unknown"
    n = (d - today).days
    if n < -1:
        return "%d days overdue" % -n
    if n == -1:
        return "1 day overdue"
    if n == 0:
        return "due today"
    if n == 1:
        return "due tomorrow"
    return "due %s (%d days)" % (d.strftime("%a %b %-d"), n)


def _line(e, extra):
    title = (e.get("title") or "Untitled").strip()
    where = e.get("property") or ""
    return "- %s%s: %s" % (title, " (%s)" % where if where else "", extra)


def _section(name, lines):
    if not lines:
        return []
    more = len(lines) - MAX_LINES
    out = [name] + lines[:MAX_LINES]
    if more > 0:
        out.append("- and %d more in the app" % more)
    return out + [""]


def alerting(due, today):
    """From store.due(): overdue items, and items whose own alert window has started
    (due date minus lead days), or that are due within a day."""
    out = {"overdue": list(due.get("overdue") or []), "due_soon": []}
    for e in due.get("due_soon") or []:
        due_on = _d(e.get("due_on"))
        alert_from = _d(e.get("alert_from")) or due_on
        if due_on is None:
            continue
        if (alert_from is not None and alert_from <= today) or (due_on - today).days <= 1:
            out["due_soon"].append(e)
    return out


def daily(due, today):
    """The morning reminder. send is false when there's nothing to say."""
    a = alerting(due, today)
    events = [e for e in (due.get("upcoming_events") or [])
              if (_d(e.get("date") or e.get("date_from")) or today) <= today + dt.timedelta(days=1)]
    out = {"send": False, "text": "", "counts": {"overdue": len(a["overdue"]), "due_soon": len(a["due_soon"]),
                                                  "events": len(events)}}
    if not (a["overdue"] or a["due_soon"] or events):
        return out
    lines = ["Home Brain, %s" % today.strftime("%A %B %-d"), ""]
    lines += _section("Overdue", [_line(e, when_text(e.get("due_on"), today)) for e in a["overdue"]])
    lines += _section("Coming up", [_line(e, when_text(e.get("due_on"), today)) for e in a["due_soon"]])
    lines += _section("Today and tomorrow", [_line(e, when_text(e.get("date") or e.get("date_from"), today).replace("due ", ""))
                                             for e in events])
    out["text"] = "\n".join(lines).strip()
    out["send"] = True
    return out


def weekly(due, added, counts, today):
    """The weekly digest: the next 7 days, what's overdue, what was added, the review queue.
    send is false only when every part is empty."""
    week = today + dt.timedelta(days=7)
    soon = [e for e in due.get("due_soon") or [] if (_d(e.get("due_on")) or week) <= week]
    events = due.get("upcoming_events") or []
    unreviewed = int((counts or {}).get("unreviewed") or 0)
    needs = int((counts or {}).get("needs_chris") or 0)
    out = {"send": False, "text": "", "counts": {"overdue": len(due.get("overdue") or []), "due_this_week": len(soon),
                                                  "events": len(events), "added": len(added or []),
                                                  "unreviewed": unreviewed, "needs_chris": needs}}
    if not (due.get("overdue") or soon or events or added or unreviewed or needs):
        return out
    lines = ["Home Brain week ahead, %s" % today.strftime("%B %-d"), ""]
    lines += _section("Overdue", [_line(e, when_text(e.get("due_on"), today)) for e in due.get("overdue") or []])
    lines += _section("Due this week", [_line(e, when_text(e.get("due_on"), today)) for e in soon])
    lines += _section("Events this week", [_line(e, when_text(e.get("date") or e.get("date_from"), today).replace("due ", ""))
                                           for e in events])
    lines += _section("Added this week", ["- " + ((e.get("title") or "Untitled").strip()) for e in added or []])
    queue = []
    if needs:
        queue.append("- %d waiting for your answer" % needs)
    if unreviewed:
        queue.append("- %d not reviewed yet" % unreviewed)
    lines += _section("Review queue", queue)
    out["text"] = "\n".join(lines).strip()
    out["send"] = True
    return out
