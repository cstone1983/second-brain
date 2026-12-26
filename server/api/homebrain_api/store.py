"""Reads and writes. Functions take an open cursor (db.tx / db.read) so a request is one
transaction, and every write has homebrain.actor set for the history trigger."""
import datetime as dt
import json

from psycopg import sql
from psycopg.types.json import Jsonb

from . import fields
from .fields import Invalid

HIDDEN = ("search_vec",)
LIST_LIMIT_MAX = 500


class NotFound(LookupError):
    pass


class Conflict(Exception):
    def __init__(self, message, detail=None):
        super().__init__(message)
        self.detail = detail if detail is not None else {}


def _row(r):
    if not r:
        return None
    return {k: v for k, v in dict(r).items() if k not in HIDDEN}


def _ident(table):
    if table not in fields.SPECS and table not in ("links",):
        raise Invalid("unknown table %s" % table)
    return sql.Identifier(table)


# --- generic -----------------------------------------------------------------------------------

def get(cur, table, row_id, include_deleted=False):
    q = sql.SQL("SELECT * FROM {} WHERE id = %s").format(_ident(table))
    if not include_deleted:
        q = q + sql.SQL(" AND deleted_at IS NULL")
    cur.execute(q, (row_id,))
    r = _row(cur.fetchone())
    if r is None:
        raise NotFound("%s %s not found" % (table, row_id))
    return r


def create(cur, table, data, actor, defaults=None):
    values = dict(defaults or {})
    values.update(fields.clean(table, data, partial=False))
    if values.get("warranty_alerts", True) is None:
        values.pop("warranty_alerts")  # null means "leave the default" (on)
    if table == "entries" and not (values.get("title") or values.get("body")):
        raise Invalid("an entry needs a title or a body")
    if values.get("date_from") and values.get("date_to") and values["date_from"] > values["date_to"]:
        raise Invalid("date_from is after date_to")
    if table == "entries":
        _check_alert_places(cur, values.get("alerts"))
    values["field_sources"] = Jsonb({k: actor for k in values if k not in fields.REVIEW_FIELDS and k != "id"})
    values = _wrap_json(values)
    cols = list(values)
    q = sql.SQL("INSERT INTO {} ({}) VALUES ({}) RETURNING *").format(
        _ident(table),
        sql.SQL(", ").join(sql.Identifier(c) for c in cols),
        sql.SQL(", ").join(sql.Placeholder() for _ in cols),
    )
    cur.execute(q, [values[c] for c in cols])
    return _row(cur.fetchone())


def update(cur, table, row_id, data, actor):
    """Partial update. claude-review may not change a field Chris set by hand: those fields are
    refused with a Conflict naming them, and nothing is written."""
    changes = fields.clean(table, data, partial=True)
    if "warranty_alerts" in changes and changes["warranty_alerts"] is None:
        changes.pop("warranty_alerts")
    q = sql.SQL("SELECT * FROM {} WHERE id = %s AND deleted_at IS NULL FOR UPDATE").format(_ident(table))
    cur.execute(q, (row_id,))
    current = _row(cur.fetchone())
    if current is None:
        raise NotFound("%s %s not found" % (table, row_id))
    sources = dict(current.get("field_sources") or {})
    real = {k: v for k, v in changes.items() if _differs(current.get(k), v)}
    if actor == "claude-review":
        blocked = sorted(k for k in real if k not in fields.REVIEW_FIELDS and sources.get(k) == "chris")
        if blocked:
            raise Conflict("Chris set %s by hand; ask him with a needs_chris question instead"
                           % ", ".join(blocked), {"fields": blocked})
    if table == "entries":
        merged = dict(current)
        merged.update(real)
        if merged.get("date_from") and merged.get("date_to") and merged["date_from"] > merged["date_to"]:
            raise Invalid("date_from is after date_to")
    if not real:
        return current
    if table == "entries" and "alerts" in real:
        _check_alert_places(cur, real.get("alerts"))
    for k in real:
        if k not in fields.REVIEW_FIELDS:
            sources[k] = actor
    real_cols = list(real)
    sets = [sql.SQL("{} = %s").format(sql.Identifier(c)) for c in real_cols]
    sets.append(sql.SQL("field_sources = %s"))
    q = sql.SQL("UPDATE {} SET {} WHERE id = %s RETURNING *").format(_ident(table), sql.SQL(", ").join(sets))
    real = _wrap_json(real)
    cur.execute(q, [real[c] for c in real_cols] + [Jsonb(sources), row_id])
    return _row(cur.fetchone())


def _check_alert_places(cur, rules):
    """Place alerts must point at a saved place that hasn't been deleted."""
    ids = sorted({a["place"] for a in (rules or []) if isinstance(a, dict) and a.get("place")})
    if not ids:
        return
    cur.execute("SELECT id::text AS id FROM places WHERE id = ANY(%s::uuid[]) AND deleted_at IS NULL", (ids,))
    found = {r["id"] for r in cur.fetchall()}
    missing = [i for i in ids if i not in found]
    if missing:
        raise Invalid("no saved place with id %s; add it in Settings > Places first" % ", ".join(missing))


def _wrap_json(values):
    return {k: (Jsonb(v) if k in fields.JSON_FIELDS and v is not None else v) for k, v in values.items()}


def _differs(old, new):
    if isinstance(old, (list, dict)) or isinstance(new, (list, dict)):
        return old != new
    if isinstance(old, (dt.date, dt.datetime)) and isinstance(new, (dt.date, dt.datetime)):
        return old != new
    if old is None or new is None:
        return old is not new and old != new
    return str(old) != str(new) if not isinstance(old, list) else list(old) != list(new)


def soft_delete(cur, table, row_id):
    q = sql.SQL("UPDATE {} SET deleted_at = now() WHERE id = %s AND deleted_at IS NULL RETURNING *").format(_ident(table))
    cur.execute(q, (row_id,))
    r = _row(cur.fetchone())
    if r is None:
        raise NotFound("%s %s not found or already deleted" % (table, row_id))
    return r


def restore(cur, table, row_id):
    q = sql.SQL("UPDATE {} SET deleted_at = NULL WHERE id = %s AND deleted_at IS NOT NULL RETURNING *").format(_ident(table))
    cur.execute(q, (row_id,))
    r = _row(cur.fetchone())
    if r is None:
        raise NotFound("%s %s not found or not deleted" % (table, row_id))
    return r


def tag(cur, table, row_id, add=None, remove=None, actor="system"):
    current = get(cur, table, row_id)
    tags = list(current.get("tags") or [])
    for t in fields.tags_of(add or []):
        if t not in tags:
            tags.append(t)
    drop = set(fields.tags_of(remove or []))
    tags = [t for t in tags if t not in drop]
    return update(cur, table, row_id, {"tags": tags}, actor)


# --- listing -----------------------------------------------------------------------------------

def list_entries(cur, f):
    """f: dict of filters with every key present (see routes.list_filters)."""
    where = [sql.SQL("TRUE")]
    args = []
    if not f.get("include_deleted"):
        where.append(sql.SQL("deleted_at IS NULL"))
    for col in ("area", "type", "status", "review_status", "property", "source"):
        v = f.get(col)
        if v:
            vals = [x.strip() for x in str(v).split(",") if x.strip()]
            where.append(sql.SQL("{} = ANY(%s)").format(sql.Identifier(col)))
            args.append(vals)
    if f.get("tag"):
        where.append(sql.SQL("tags @> %s"))
        args.append(fields.tags_of(f["tag"]))
    when = sql.SQL("COALESCE(date, next_due, date_from, date_to)")
    if f.get("date_from"):
        where.append(sql.SQL("{} >= %s").format(when))
        args.append(fields._date(f["date_from"], "from"))
    if f.get("date_to"):
        where.append(sql.SQL("{} <= %s").format(when))
        args.append(fields._date(f["date_to"], "to"))
    if f.get("updated_since"):
        where.append(sql.SQL("updated_at > %s"))
        args.append(fields._ts(f["updated_since"], "updated_since"))
    order = {
        "updated": sql.SQL("updated_at DESC"),
        "created": sql.SQL("created_at DESC"),
        "date": sql.SQL("{} ASC NULLS LAST, created_at DESC").format(when),
        "date_desc": sql.SQL("{} DESC NULLS LAST, created_at DESC").format(when),
    }.get(f.get("order") or "updated", sql.SQL("updated_at DESC"))
    limit = max(1, min(int(f.get("limit") or 100), LIST_LIMIT_MAX))
    offset = max(0, int(f.get("offset") or 0))
    q = sql.SQL("SELECT * FROM entries WHERE {} ORDER BY {} LIMIT %s OFFSET %s").format(
        sql.SQL(" AND ").join(where), order)
    cur.execute(q, args + [limit, offset])
    return [_row(r) for r in cur.fetchall()]


def list_simple(cur, table, include_deleted=False, limit=200, offset=0, q_text=None, review_status=None):
    where = [sql.SQL("TRUE")]
    args = []
    if not include_deleted:
        where.append(sql.SQL("deleted_at IS NULL"))
    if review_status:
        where.append(sql.SQL("review_status = ANY(%s)"))
        args.append([x.strip() for x in str(review_status).split(",") if x.strip()])
    if q_text:
        where.append(sql.SQL("name ILIKE %s"))
        args.append("%" + q_text + "%")
    order = sql.SQL("created_at DESC") if table == "attachments" else sql.SQL("name ASC")
    q = sql.SQL("SELECT * FROM {} WHERE {} ORDER BY {} LIMIT %s OFFSET %s").format(
        _ident(table), sql.SQL(" AND ").join(where), order)
    cur.execute(q, args + [max(1, min(int(limit or 200), LIST_LIMIT_MAX)), max(0, int(offset or 0))])
    return [_row(r) for r in cur.fetchall()]


def counts(cur):
    out = {"unreviewed": 0, "needs_chris": 0, "entries": 0, "people": 0, "assets": 0, "attachments": 0}
    cur.execute("""
      SELECT
        (SELECT count(*) FROM entries WHERE deleted_at IS NULL AND review_status = 'unreviewed')
          + (SELECT count(*) FROM attachments WHERE deleted_at IS NULL AND review_status = 'unreviewed') AS unreviewed,
        (SELECT count(*) FROM entries WHERE deleted_at IS NULL AND review_status = 'needs_chris')
          + (SELECT count(*) FROM attachments WHERE deleted_at IS NULL AND review_status = 'needs_chris')
          + (SELECT count(*) FROM assets WHERE deleted_at IS NULL AND review_status = 'needs_chris')
          + (SELECT count(*) FROM people WHERE deleted_at IS NULL AND review_status = 'needs_chris') AS needs_chris,
        (SELECT count(*) FROM entries WHERE deleted_at IS NULL) AS entries,
        (SELECT count(*) FROM people WHERE deleted_at IS NULL) AS people,
        (SELECT count(*) FROM assets WHERE deleted_at IS NULL) AS assets,
        (SELECT count(*) FROM attachments WHERE deleted_at IS NULL) AS attachments
    """)
    r = cur.fetchone() or {}
    for k in out:
        out[k] = int(r.get(k) or 0)
    return out


def spaces(cur):
    """What the Browse tab lists: each area and property with how many live entries it has and how
    many of those are open, plus people and assets by name."""
    out = {"areas": [], "properties": [], "people": [], "assets": []}
    cur.execute("""SELECT area, count(*) AS entries, count(*) FILTER (WHERE status = 'open') AS open
                     FROM entries WHERE deleted_at IS NULL AND area IS NOT NULL
                    GROUP BY area ORDER BY area""")
    out["areas"] = [{"area": r.get("area"), "entries": int(r.get("entries") or 0), "open": int(r.get("open") or 0)}
                    for r in cur.fetchall()]
    cur.execute("""SELECT property, count(*) AS entries FROM entries
                    WHERE deleted_at IS NULL AND coalesce(property, '') <> ''
                    GROUP BY property ORDER BY property""")
    out["properties"] = [{"property": r.get("property"), "entries": int(r.get("entries") or 0)} for r in cur.fetchall()]
    out["people"] = list_simple(cur, "people", limit=500)
    out["assets"] = list_simple(cur, "assets", limit=500)
    return out


# --- due and done ------------------------------------------------------------------------------

DUE_EXPR = """COALESCE(next_due, CASE WHEN type IN ('task','maintenance','agreement') THEN date END)"""


def due(cur, today, days):
    """Overdue, due soon (within `days`, or within the entry's own lead time) and upcoming events.
    Each row also has due_on and alert_from (= due_on - lead_days)."""
    out = {"today": today.isoformat(), "days": days, "overdue": [], "due_soon": [], "upcoming_events": []}
    cur.execute(f"""
      SELECT *, {DUE_EXPR} AS due_on, ({DUE_EXPR}) - lead_days AS alert_from
        FROM entries
       WHERE deleted_at IS NULL AND status = 'open' AND {DUE_EXPR} IS NOT NULL
         AND {DUE_EXPR} <= %s::date + GREATEST(%s, lead_days)
       ORDER BY {DUE_EXPR}, title
    """, (today, days))
    for r in cur.fetchall():
        r = _row(r)
        (out["overdue"] if r["due_on"] < today else out["due_soon"]).append(r)
    cur.execute("""
      SELECT * FROM entries
       WHERE deleted_at IS NULL AND status = 'open' AND type = 'event'
         AND COALESCE(date, date_from) IS NOT NULL
         AND COALESCE(date_to, date, date_from) >= %s
         AND COALESCE(date, date_from) <= %s::date + %s
       ORDER BY COALESCE(date, date_from), title
    """, (today, today, days))
    out["upcoming_events"] = [_row(r) for r in cur.fetchall()]
    return out


TASK_TYPES = ("task", "maintenance", "agreement")


# What a schedule-only account may see: the kids' entries, and anything marked for it with the
# "schedule" tag. Never these areas, whatever their tags say.
SCHEDULE_TYPES = ["event", "agreement", "task", "note"]
SCHEDULE_NEVER = ["divorce", "legal", "finance", "money", "health", "medical"]
SCHEDULE_NOT_TAGGED = ["finance", "money", "health", "medical"]
SCHEDULE_FIELDS = ("id", "title", "body", "type", "status", "area", "date", "date_from", "date_to", "date_status",
                   "next_due", "recurrence", "updated_at")


def schedule(cur, date_from, date_to, text="", undated=False, limit=200):
    """Entries for a schedule-only account, soonest first: those that touch the given days, plus
    undated ones (standing agreements) when asked. No people, assets, files, links or history,
    and for entries outside the kids' area no body either, so a search there looks at titles alone."""
    span_from = sql.SQL("COALESCE(date, date_from, next_due, date_to)")
    span_to = sql.SQL("COALESCE(date, date_to, date_from, next_due)")
    q = sql.SQL("""
      SELECT * FROM entries
       WHERE deleted_at IS NULL AND status <> 'cancelled' AND type = ANY(%s)
         AND NOT (lower(btrim(area)) = ANY(%s)) AND (area = 'kids' OR tags @> ARRAY['schedule'])
         AND NOT (tags && %s)
         AND (({a} <= %s AND {b} >= %s) OR (%s AND {a} IS NULL))
         AND (%s = '' OR title ILIKE %s OR (area = 'kids' AND search_vec @@ websearch_to_tsquery('english', %s)))
       ORDER BY {a} NULLS LAST, title LIMIT %s""").format(a=span_from, b=span_to)
    text = (text or "").strip()
    cur.execute(q, [SCHEDULE_TYPES, SCHEDULE_NEVER, SCHEDULE_NOT_TAGGED, date_to, date_from, bool(undated), text, "%" + text + "%", text,
                    max(1, min(int(limit or 200), LIST_LIMIT_MAX))])
    out = []
    for r in cur.fetchall():
        item = {k: r.get(k) for k in SCHEDULE_FIELDS}
        if item["area"] != "kids":
            item["body"] = ""
        out.append(item)
    return out


def tasks(cur, done_days=14, limit=500):
    """The Tasks tab: open to-dos by due date (no date last), and what was done lately. Each row
    has due_on, and place_rules naming the saved places its arrive/leave reminders use. A done
    occurrence of a recurring item carries occurrence_of, the item to reopen for an undo."""
    cur.execute("SELECT id, name FROM places WHERE deleted_at IS NULL")
    names = {str(r["id"]): r["name"] for r in cur.fetchall()}

    def places_of(row):
        out = []
        for rule in row.get("alerts") or []:
            if isinstance(rule, dict) and rule.get("when") in ("arrive", "leave"):
                n = names.get(str(rule.get("place")))
                if n:
                    out.append({"when": rule["when"], "kind": rule.get("kind"), "place": str(rule.get("place")), "name": n})
        return out

    cur.execute(f"""
      SELECT *, {DUE_EXPR} AS due_on FROM entries
       WHERE deleted_at IS NULL AND status = 'open' AND (type = ANY(%s) OR next_due IS NOT NULL)
       ORDER BY {DUE_EXPR} ASC NULLS LAST, created_at DESC LIMIT %s""", (list(TASK_TYPES), limit))
    open_rows = [_row(r) for r in cur.fetchall()]
    cur.execute("""
      SELECT e.*, (SELECT l.to_id FROM links l WHERE l.from_type = 'entry' AND l.from_id = e.id
                     AND l.kind = 'occurrence of' AND l.deleted_at IS NULL LIMIT 1) AS occurrence_of
        FROM entries e
       WHERE e.deleted_at IS NULL AND e.status = 'done' AND e.type = ANY(%s)
         AND e.done_at >= now() - make_interval(days => %s)
       ORDER BY e.done_at DESC LIMIT 50""", (list(TASK_TYPES), int(done_days)))
    done_rows = [_row(r) for r in cur.fetchall()]
    for r in open_rows + done_rows:
        r["place_rules"] = places_of(r)
    return {"open": open_rows, "done": done_rows}


def added_since(cur, since, limit=50):
    """Live entries created since `since` (a datetime), newest first."""
    cur.execute("""SELECT * FROM entries WHERE deleted_at IS NULL AND created_at >= %s
                    ORDER BY created_at DESC LIMIT %s""", (since, limit))
    return [_row(r) for r in cur.fetchall()]


def mark_done(cur, entry_id, actor, done_on, note=""):
    """Non-recurring: status done. Recurring: record the occurrence as its own done entry linked
    'occurrence of', then roll next_due forward from the done date."""
    e = get(cur, "entries", entry_id)
    if e.get("status") != "open":
        raise Conflict("entry is %s, not open" % e.get("status"))
    result = {"entry": None, "occurrence": None, "next_due": None}
    if e.get("recurrence"):
        occ = create(cur, "entries", {
            "title": e.get("title") or "",
            "body": note or "",
            "type": e.get("type") or "maintenance",
            "area": e.get("area") or "other",
            "property": e.get("property"),
            "date": done_on.isoformat(),
            "date_status": "exact",
            "status": "done",
            "source": "app" if actor == "chris" else ("n8n" if actor == "n8n" else "chat"),
            "review_status": "reviewed",
            "tags": e.get("tags") or [],
        }, actor)
        cur.execute("UPDATE entries SET done_at = now() WHERE id = %s RETURNING *", (occ["id"],))
        occ = _row(cur.fetchone())
        add_link(cur, "entry", occ["id"], "entry", e["id"], "occurrence of")
        nxt = fields.add_interval(done_on, e["recurrence"])
        result["entry"] = update(cur, "entries", e["id"], {"next_due": nxt.isoformat() if nxt else None}, actor)
        result["occurrence"] = occ
        result["next_due"] = nxt.isoformat() if nxt else None
    else:
        cur.execute("UPDATE entries SET status = 'done', done_at = now() WHERE id = %s RETURNING *", (e["id"],))
        result["entry"] = _row(cur.fetchone())
        if note:
            body = (result["entry"].get("body") or "")
            body = (body + "\n\n" if body else "") + "Done %s: %s" % (done_on.isoformat(), note)
            result["entry"] = update(cur, "entries", e["id"], {"body": body}, actor)
    return result


def undo_done(cur, entry_id, actor):
    """Takes back the last "mark done". Non-recurring: back to open, done_at cleared.
    Recurring: the newest live occurrence recorded for it is removed and next_due goes back to
    what it was before that done (read from history)."""
    e = get(cur, "entries", entry_id)
    if e.get("status") == "done":
        cur.execute("UPDATE entries SET status = 'open', done_at = NULL WHERE id = %s RETURNING *", (e["id"],))
        return {"entry": _row(cur.fetchone()), "occurrence": None}
    if not e.get("recurrence"):
        raise Conflict("entry is %s, not done" % e.get("status"))
    cur.execute("""
      SELECT o.id AS occ_id, l.id AS link_id FROM links l JOIN entries o ON o.id = l.from_id
       WHERE l.to_type = 'entry' AND l.to_id = %s AND l.from_type = 'entry' AND l.kind = 'occurrence of'
         AND l.deleted_at IS NULL AND o.deleted_at IS NULL
       ORDER BY o.created_at DESC LIMIT 1""", (e["id"],))
    occ = cur.fetchone()
    if not occ:
        raise Conflict("no done occurrence to take back")
    cur.execute("""
      SELECT old_value FROM history
       WHERE table_name = 'entries' AND row_id = %s AND action = 'update'
         AND (old_value->'next_due') IS DISTINCT FROM (new_value->'next_due')
       ORDER BY id DESC LIMIT 1""", (e["id"],))
    h = cur.fetchone()
    unlink(cur, occ["link_id"])
    soft_delete(cur, "entries", occ["occ_id"])
    entry = e
    if h and isinstance(h.get("old_value"), dict):
        entry = update(cur, "entries", e["id"], {"next_due": h["old_value"].get("next_due")}, actor)
    return {"entry": entry, "occurrence": str(occ["occ_id"])}


# --- links -------------------------------------------------------------------------------------

def _exists(cur, kind, row_id):
    table = fields.TABLE_OF.get(kind)
    if not table:
        raise Invalid("link type must be one of %s" % ", ".join(fields.LINK_TYPES))
    cur.execute(sql.SQL("SELECT 1 FROM {} WHERE id = %s AND deleted_at IS NULL").format(sql.Identifier(table)), (row_id,))
    if cur.fetchone() is None:
        raise NotFound("%s %s not found" % (kind, row_id))


def add_link(cur, from_type, from_id, to_type, to_id, kind="related"):
    from_id = fields._uuid(from_id, "from_id")
    to_id = fields._uuid(to_id, "to_id")
    kind = (fields._text(kind, "kind", 100) or "related").lower()
    _exists(cur, from_type, from_id)
    _exists(cur, to_type, to_id)
    if from_type == to_type and from_id == to_id:
        raise Invalid("can't link something to itself")
    cur.execute("""
      SELECT * FROM links WHERE from_type=%s AND from_id=%s AND to_type=%s AND to_id=%s AND kind=%s
        AND deleted_at IS NULL""", (from_type, from_id, to_type, to_id, kind))
    r = cur.fetchone()
    if r:
        return _row(r)
    cur.execute("""INSERT INTO links (from_type, from_id, to_type, to_id, kind)
                   VALUES (%s,%s,%s,%s,%s) RETURNING *""", (from_type, from_id, to_type, to_id, kind))
    return _row(cur.fetchone())


def links_of(cur, kind, row_id):
    """Every live link touching this item, each with a short label for the other end."""
    cur.execute("""
      SELECT l.*, CASE WHEN l.from_type = %s AND l.from_id = %s THEN 'out' ELSE 'in' END AS direction
        FROM links l
       WHERE l.deleted_at IS NULL AND ((l.from_type = %s AND l.from_id = %s) OR (l.to_type = %s AND l.to_id = %s))
       ORDER BY l.created_at""", (kind, row_id, kind, row_id, kind, row_id))
    out = []
    for r in cur.fetchall():
        r = _row(r)
        other_type = r["to_type"] if r["direction"] == "out" else r["from_type"]
        other_id = r["to_id"] if r["direction"] == "out" else r["from_id"]
        r["other"] = label(cur, other_type, other_id)
        out.append(r)
    return out


def label(cur, kind, row_id):
    out = {"type": kind, "id": str(row_id), "title": "N/A", "deleted": False}
    try:
        col = {"entry": "title", "person": "name", "asset": "name", "attachment": "original_name"}.get(kind)
        table = fields.TABLE_OF.get(kind)
        if not col or not table:
            return out
        cur.execute(sql.SQL("SELECT {} AS t, deleted_at FROM {} WHERE id = %s").format(
            sql.Identifier(col), sql.Identifier(table)), (row_id,))
        r = cur.fetchone()
        if r:
            out["title"] = r.get("t") or "(untitled)"
            out["deleted"] = r.get("deleted_at") is not None
    except Exception:
        pass
    return out


def unlink(cur, link_id):
    cur.execute("UPDATE links SET deleted_at = now() WHERE id = %s AND deleted_at IS NULL RETURNING *", (link_id,))
    r = _row(cur.fetchone())
    if r is None:
        raise NotFound("link %s not found" % link_id)
    return r


# --- search ------------------------------------------------------------------------------------

def search(cur, text, kinds=None, limit=50):
    text = (text or "").strip()
    if not text:
        return []
    kinds = kinds or ["entry", "person", "asset", "attachment"]
    parts = []
    args = []
    specs = {
        "entry": ("entries", "title", "body"),
        "person": ("people", "name", "notes"),
        "asset": ("assets", "name", "notes"),
        "attachment": ("attachments", "original_name", "extracted_text"),
    }
    for k in kinds:
        if k not in specs:
            continue
        table, title_col, body_col = specs[k]
        parts.append(sql.SQL("""
          SELECT %s AS kind, id, {title} AS title,
                 ts_headline('english', coalesce({body}, ''), q, 'MaxWords=25, MinWords=8, ShortWord=2') AS snippet,
                 ts_rank(search_vec, q) AS rank, updated_at
            FROM {table}, websearch_to_tsquery('english', %s) q
           WHERE deleted_at IS NULL AND (search_vec @@ q OR {title} ILIKE %s)
        """).format(title=sql.Identifier(title_col), body=sql.Identifier(body_col), table=sql.Identifier(table)))
        args += [k, text, "%" + text + "%"]
    if not parts:
        return []
    q = sql.SQL(" UNION ALL ").join(parts) + sql.SQL(" ORDER BY rank DESC, updated_at DESC LIMIT %s")
    cur.execute(q, args + [max(1, min(int(limit or 50), 200))])
    return [dict(r) for r in cur.fetchall()]


# --- history -----------------------------------------------------------------------------------

def history_for(cur, table, row_id, limit=100):
    cur.execute("""SELECT * FROM history WHERE table_name = %s AND row_id = %s ORDER BY id DESC LIMIT %s""",
                (table, row_id, max(1, min(int(limit or 100), 1000))))
    return [_summarize(dict(r)) for r in cur.fetchall()]


def history_recent(cur, since_id=0, actor=None, limit=200):
    args = [int(since_id or 0)]
    q = "SELECT * FROM history WHERE id > %s"
    if actor:
        q += " AND changed_by = %s"
        args.append(actor)
    q += " ORDER BY id DESC LIMIT %s"
    args.append(max(1, min(int(limit or 200), 1000)))
    cur.execute(q, args)
    return [_summarize(dict(r)) for r in cur.fetchall()]


def _summarize(h):
    """Adds `changed`: {field: [old, new]} for updates, skipping bookkeeping fields."""
    h["changed"] = {}
    old, new = h.get("old_value") or {}, h.get("new_value") or {}
    if h.get("action") != "insert":
        for k in sorted(set(old) | set(new)):
            if k in ("updated_at", "field_sources"):
                continue
            if old.get(k) != new.get(k):
                h["changed"][k] = [old.get(k), new.get(k)]
    return h


def revert(cur, history_id, actor):
    """Undo one recorded change. insert -> soft delete; soft_delete -> restore; restore -> soft
    delete; update -> put the writable fields back as they were before it. Refuses if the row has
    changed since in a field the revert would touch, so a later edit is never lost silently."""
    cur.execute("SELECT * FROM history WHERE id = %s", (history_id,))
    h = cur.fetchone()
    if not h:
        raise NotFound("history %s not found" % history_id)
    h = dict(h)
    table = h.get("table_name")
    row_id = h.get("row_id")
    if table == "links":
        if h["action"] in ("insert", "restore"):
            return {"reverted": history_id, "row": unlink(cur, row_id)}
        cur.execute("UPDATE links SET deleted_at = NULL WHERE id = %s RETURNING *", (row_id,))
        return {"reverted": history_id, "row": _row(cur.fetchone())}
    if table not in fields.SPECS:
        raise Invalid("can't revert changes to %s" % table)
    act = h.get("action")
    if act in ("insert", "restore"):
        return {"reverted": history_id, "row": soft_delete(cur, table, row_id)}
    if act == "soft_delete":
        return {"reverted": history_id, "row": restore(cur, table, row_id)}
    old, new = h.get("old_value") or {}, h.get("new_value") or {}
    spec = fields.SPECS[table]
    touched = [k for k in spec if old.get(k) != new.get(k)]
    if table == "entries":
        touched += [k for k in ("status", "done_at") if old.get(k) != new.get(k) and k not in touched]
    if not touched:
        return {"reverted": history_id, "row": get(cur, table, row_id, include_deleted=True)}
    current = get(cur, table, row_id, include_deleted=True)
    cur.execute(sql.SQL("SELECT to_jsonb(t) - 'search_vec' AS j FROM {} t WHERE id = %s").format(sql.Identifier(table)), (row_id,))
    now_json = (cur.fetchone() or {}).get("j") or {}
    moved = [k for k in touched if now_json.get(k) != new.get(k)]
    if moved:
        raise Conflict("changed again since; revert the later change first", {"fields": moved})
    restore_vals = {k: old.get(k) for k in touched if k in spec}
    row = update(cur, table, row_id, restore_vals, actor) if restore_vals else current
    if table == "entries" and ("status" in touched or "done_at" in touched):
        cur.execute("UPDATE entries SET status = %s, done_at = %s WHERE id = %s RETURNING *",
                    (old.get("status") or "open", old.get("done_at"), row_id))
        row = _row(cur.fetchone())
    return {"reverted": history_id, "row": row}


def sync(cur, since, limit=1000):
    """Rows of every table changed after `since` (deleted ones included, so the phone can drop
    them), plus the server time to pass as the next `since`."""
    cur.execute("SELECT now() AS t")
    server_time = (cur.fetchone() or {}).get("t")
    out = {"server_time": server_time, "entries": [], "people": [], "assets": [], "attachments": [], "links": [],
           "places": [], "more": False}
    since_ts = fields._ts(since, "since") if since else dt.datetime(1970, 1, 1, tzinfo=dt.timezone.utc)
    lim = max(1, min(int(limit or 1000), 5000))
    for table in ("entries", "people", "assets", "attachments", "links", "places"):
        cur.execute(sql.SQL("SELECT * FROM {} WHERE updated_at > %s AND updated_at <= %s ORDER BY updated_at LIMIT %s")
                    .format(sql.Identifier(table)), (since_ts, server_time, lim + 1))
        rows = [_row(r) for r in cur.fetchall()]
        if len(rows) > lim:
            out["more"] = True
            rows = rows[:lim]
            out["server_time"] = min(out["server_time"], rows[-1]["updated_at"])
        out[table] = rows
    return out


def dumps(obj):
    return json.dumps(obj, default=str)


# --- attachments -------------------------------------------------------------------------------

def add_attachment(cur, data, filename, meta, actor, source):
    """Stores one file. Duplicate bytes (same sha256 as a live attachment) are not stored twice:
    the existing attachment is returned with duplicate=True. With no entry/asset/person given, a
    capture entry is made for it (titled from the caption or file name) so it shows as
    unreviewed until sorted."""
    from . import files
    out = {"attachment": None, "duplicate": False, "entry": None}
    meta = dict(meta or {})
    caption = str(meta.pop("caption", "") or "").strip()
    clean = fields.clean("attachments", meta, partial=True)
    for k, t in (("entry_id", "entries"), ("asset_id", "assets"), ("person_id", "people")):
        if clean.get(k):
            get(cur, t, clean[k])  # 404 if it isn't there
    digest = files.checksum(data)
    cur.execute("SELECT * FROM attachments WHERE checksum = %s AND deleted_at IS NULL", (digest,))
    existing = _row(cur.fetchone())
    if existing:
        out["attachment"] = existing
        out["duplicate"] = True
        return out
    mime = files.sniff(data, filename)
    rel = files.write_file(data, mime)
    if not any(clean.get(k) for k in ("entry_id", "asset_id", "person_id")):
        title = caption.split("\n", 1)[0][:200] if caption else ("Photo" if mime.startswith("image/") else files.safe_name(filename))
        review = "reviewed" if actor in ("claude", "claude-review") else "unreviewed"
        entry = create(cur, "entries", {"title": title, "body": caption if "\n" in caption or len(caption) > 200 else "",
                                        "type": "capture", "source": source, "review_status": review}, actor)
        clean["entry_id"] = entry["id"]
        out["entry"] = entry
    taken = clean.pop("taken_at", None) or (files.photo_taken_at(data) if mime.startswith("image/") else None)
    values = {
        "file_path": rel, "original_name": files.safe_name(filename), "checksum": digest, "mime_type": mime,
        "size_bytes": len(data), "taken_at": taken, "source": source,
        "review_status": clean.pop("review_status", None) or ("reviewed" if actor in ("claude", "claude-review") else "unreviewed"),
        "description": clean.pop("description", None) or (caption if caption else ""),
        "extraction_status": "pending" if (mime.startswith("image/") or mime == "application/pdf") else "skipped",
        "field_sources": Jsonb({k: actor for k in clean}),
    }
    values.update({k: v for k, v in clean.items() if k not in values})
    cols = list(values)
    q = sql.SQL("INSERT INTO attachments ({}) VALUES ({}) RETURNING *").format(
        sql.SQL(", ").join(sql.Identifier(c) for c in cols), sql.SQL(", ").join(sql.Placeholder() for _ in cols))
    cur.execute(q, [values[c] for c in cols])
    att = _row(cur.fetchone())
    thumb = files.make_thumbnail(rel, mime)
    if thumb:
        cur.execute("UPDATE attachments SET thumbnail_path = %s WHERE id = %s RETURNING *", (thumb, att["id"]))
        att = _row(cur.fetchone())
    out["attachment"] = att
    return out
