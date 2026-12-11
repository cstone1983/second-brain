"""What clients may write, per table, and how each value is checked. Anything not listed here
(ids, timestamps, search vectors, field_sources, deleted_at) is never taken from a client."""
import datetime as dt
import re

TYPES = ("capture", "event", "task", "maintenance", "agreement", "note", "reference")
DATE_STATUS = ("exact", "approximate", "unknown")
STATUS = ("open", "done", "cancelled")
SOURCES = ("chat", "app", "telegram", "n8n", "folder", "import")
REVIEW = ("unreviewed", "reviewed", "needs_chris")
LINK_TYPES = ("entry", "person", "asset", "attachment")
TABLE_OF = {"entry": "entries", "person": "people", "asset": "assets", "attachment": "attachments"}
RECURRENCE_RE = re.compile(r"^[1-9][0-9]{0,2} (day|week|month|year)s?$")
AREA_RE = re.compile(r"^[a-z][a-z0-9_-]{0,39}$")


class Invalid(ValueError):
    pass


def _text(v, field, max_len=20000, allow_none=True):
    if v is None:
        if allow_none:
            return None
        raise Invalid("%s is required" % field)
    if not isinstance(v, (str, int, float)):
        raise Invalid("%s must be text" % field)
    s = str(v).strip() if field not in ("body", "notes") else str(v)
    if len(s) > max_len:
        raise Invalid("%s is longer than %d characters" % (field, max_len))
    return s


def _required_text(v, field):
    s = _text(v, field, max_len=500, allow_none=False)
    if not s:
        raise Invalid("%s can't be empty" % field)
    return s


def _date(v, field):
    if v is None or v == "":
        return None
    if isinstance(v, dt.date):
        return v
    try:
        return dt.date.fromisoformat(str(v)[:10])
    except ValueError:
        raise Invalid("%s must be a date like 2027-03-14" % field)


def _ts(v, field):
    if v is None or v == "":
        return None
    try:
        s = str(v).replace("Z", "+00:00")
        return dt.datetime.fromisoformat(s)
    except ValueError:
        raise Invalid("%s must be a timestamp like 2027-03-14T09:30:00Z" % field)


def _enum(choices):
    def check(v, field):
        if v is None:
            return None
        s = str(v).strip().lower()
        if s not in choices:
            raise Invalid("%s must be one of: %s" % (field, ", ".join(choices)))
        return s
    return check


def _area(v, field):
    if v is None:
        return None
    s = str(v).strip().lower()
    if not AREA_RE.match(s):
        raise Invalid("%s must be a short lower-case word like house or kids" % field)
    return s


def _int_range(lo, hi):
    def check(v, field):
        if v is None or v == "":
            return None
        try:
            n = int(v)
        except (TypeError, ValueError):
            raise Invalid("%s must be a whole number" % field)
        if n < lo or n > hi:
            raise Invalid("%s must be between %d and %d" % (field, lo, hi))
        return n
    return check


def _recurrence(v, field):
    if v is None or v == "":
        return None
    s = str(v).strip().lower()
    if not RECURRENCE_RE.match(s):
        raise Invalid('%s must look like "6 months", "3 years", "2 weeks" or "10 days"' % field)
    return s


ALERT_KINDS = ("notify", "alarm")
PLACE_WHEN = ("arrive", "leave")
TIME_RE = re.compile(r"^([01][0-9]|2[0-3]):[0-5][0-9]$")


def _alerts(v, field):
    """None = the default alerts; [] = none; else up to 10 rules. A rule is timed,
    {"kind": "notify"|"alarm", "days_before": 0..3650, "time": "HH:MM" or null (the default time)},
    on a set day whatever the item's date, {"kind": ..., "on": "YYYY-MM-DD", "time": "HH:MM" or null},
    or tied to a saved place, {"kind": "notify"|"alarm", "when": "arrive"|"leave", "place": place id}."""
    if v is None:
        return None
    if isinstance(v, str) and v.strip().lower() in ("off", "none"):
        return []
    if isinstance(v, str) and v.strip().lower() == "default":
        return None
    if not isinstance(v, (list, tuple)):
        raise Invalid('%s must be a list like [{"kind": "alarm", "days_before": 0, "time": "17:15"}] or '
                      '[{"kind": "notify", "when": "arrive", "place": "<place id>"}], [] for none, '
                      'or null for the default' % field)
    if len(v) > 10:
        raise Invalid("%s can have at most 10 alerts" % field)
    out = []
    for a in v:
        if not isinstance(a, dict):
            raise Invalid("each of %s must be an object" % field)
        extra = sorted(set(a) - {"kind", "days_before", "time", "when", "place", "on"})
        if extra:
            raise Invalid("unknown alert field(s): %s; allowed: kind, days_before, on, time, when, place" % ", ".join(extra))
        kind = str(a.get("kind") or "notify").strip().lower()
        if kind not in ALERT_KINDS:
            raise Invalid("alert kind must be notify or alarm")
        if "when" in a or "place" in a:
            when = str(a.get("when") or "").strip().lower()
            if when not in PLACE_WHEN:
                raise Invalid("a place alert's when must be arrive or leave")
            place = _uuid(a.get("place"), "place")
            if not place:
                raise Invalid("a place alert needs the place's id")
            if a.get("days_before") not in (None, 0, "") or a.get("time") not in (None, "") or a.get("on") not in (None, ""):
                raise Invalid("a place alert has no days_before, on or time")
            item = {"kind": kind, "when": when, "place": place}
        else:
            on = None
            if a.get("on") not in (None, ""):
                if a.get("days_before") not in (None, 0, ""):
                    raise Invalid("an alert has either on (a set day) or days_before, not both")
                try:
                    on = dt.date.fromisoformat(str(a.get("on")).strip()[:10]).isoformat()
                except ValueError:
                    raise Invalid('alert on must be a day like "2027-01-15"')
            days = 0 if on else (_int_range(0, 3650)(a.get("days_before", 0), "days_before") or 0)
            t = a.get("time")
            if t in (None, ""):
                t = None
            else:
                t = str(t).strip()
                if len(t) == 4 and t[1] == ":":
                    t = "0" + t
                if len(t) == 8 and t.endswith(":00"):
                    t = t[:5]
                if not TIME_RE.match(t):
                    raise Invalid('alert time must look like "07:30" or "17:15"')
            item = {"kind": kind, "on": on, "time": t} if on else {"kind": kind, "days_before": days, "time": t}
        if item not in out:
            out.append(item)
    return out


def _float_range(lo, hi):
    def check(v, field):
        if v is None or v == "":
            return None
        try:
            n = float(v)
        except (TypeError, ValueError):
            raise Invalid("%s must be a number" % field)
        if n != n or n < lo or n > hi:
            raise Invalid("%s must be between %s and %s" % (field, lo, hi))
        return n
    return check


def tags_of(v, field="tags"):
    if v is None:
        return []
    if isinstance(v, str):
        v = [t for t in v.split(",")]
    if not isinstance(v, (list, tuple)):
        raise Invalid("%s must be a list of words" % field)
    out = []
    for t in v:
        s = str(t).strip().lower()
        if not s:
            continue
        if len(s) > 60:
            raise Invalid("a tag is longer than 60 characters")
        if s not in out:
            out.append(s)
    return out


def _bool(v, field):
    if v is None or v == "":
        return None
    if isinstance(v, bool):
        return v
    s = str(v).strip().lower()
    if s in ("true", "yes", "on", "1"):
        return True
    if s in ("false", "no", "off", "0"):
        return False
    raise Invalid("%s must be true or false" % field)


def _uuid(v, field):
    if v is None or v == "":
        return None
    import uuid
    try:
        return str(uuid.UUID(str(v)))
    except ValueError:
        raise Invalid("%s must be an id" % field)


ENTRY = {
    "title": lambda v, f: _text(v, f, 500),
    "body": lambda v, f: _text(v, f, 100000),
    "type": _enum(TYPES),
    "area": _area,
    "property": lambda v, f: _text(v, f, 200),
    "date": _date,
    "date_from": _date,
    "date_to": _date,
    "date_status": _enum(DATE_STATUS),
    "next_due": _date,
    "lead_days": _int_range(0, 3650),
    "recurrence": _recurrence,
    "status": _enum(STATUS),
    "source": _enum(SOURCES),
    "review_status": _enum(REVIEW),
    "review_question": lambda v, f: _text(v, f, 2000),
    "tags": lambda v, f: tags_of(v, f),
    "alerts": _alerts,
}

PERSON = {
    "name": _required_text,
    "relationship": lambda v, f: _text(v, f, 200),
    "phone": lambda v, f: _text(v, f, 100),
    "email": lambda v, f: _text(v, f, 300),
    "notes": lambda v, f: _text(v, f, 100000),
    "review_status": _enum(REVIEW),
    "review_question": lambda v, f: _text(v, f, 2000),
    "tags": lambda v, f: tags_of(v, f),
}

ASSET = {
    "name": _required_text,
    "location": lambda v, f: _text(v, f, 200),
    "property": lambda v, f: _text(v, f, 200),
    "model": lambda v, f: _text(v, f, 200),
    "serial": lambda v, f: _text(v, f, 200),
    "install_date": _date,
    "warranty_end": _date,
    "warranty_alerts": _bool,
    "brand": lambda v, f: _text(v, f, 200),
    "category": lambda v, f: _text(v, f, 100),
    "purchase_date": _date,
    "purchase_price": _float_range(0, 9999999999),
    "bought_from": lambda v, f: _text(v, f, 200),
    "manual_attachment_id": _uuid,
    "notes": lambda v, f: _text(v, f, 100000),
    "review_status": _enum(REVIEW),
    "review_question": lambda v, f: _text(v, f, 2000),
    "tags": lambda v, f: tags_of(v, f),
}

ATTACHMENT = {
    "entry_id": _uuid,
    "asset_id": _uuid,
    "person_id": _uuid,
    "taken_at": _ts,
    "description": lambda v, f: _text(v, f, 5000),
    "extracted_text": lambda v, f: _text(v, f, 200000),
    "review_status": _enum(REVIEW),
    "review_question": lambda v, f: _text(v, f, 2000),
}

PLACE = {
    "name": _required_text,
    "address": lambda v, f: _text(v, f, 500),
    "latitude": _float_range(-90, 90),
    "longitude": _float_range(-180, 180),
    "radius_m": _int_range(100, 2000),
    "notes": lambda v, f: _text(v, f, 100000),
}

SPECS = {"entries": ENTRY, "people": PERSON, "assets": ASSET, "attachments": ATTACHMENT, "places": PLACE}

# Needed when a row is made, beyond the required text fields.
REQUIRED = {"places": ("latitude", "longitude")}

# Fields that never need a "who set it" record: the review job may always change these.
REVIEW_FIELDS = {"review_status", "review_question"}

# Stored as jsonb, so the store wraps them before writing.
JSON_FIELDS = {"alerts"}


def clean(table, data, partial):
    """Checks client data against the table's spec. Unknown keys are refused, so a typo is never
    silently dropped. Returns {field: value}."""
    spec = SPECS.get(table, {})
    if not isinstance(data, dict):
        raise Invalid("expected a JSON object")
    unknown = [k for k in data if k not in spec]
    if unknown:
        raise Invalid("unknown field(s): %s; allowed: %s" % (", ".join(sorted(unknown)), ", ".join(spec)))
    out = {}
    for k, v in data.items():
        out[k] = spec[k](v, k)
    if not partial:
        for k, check in spec.items():
            if check in (_required_text,) and k not in out:
                raise Invalid("%s is required" % k)
        for k in REQUIRED.get(table, ()):
            if out.get(k) is None:
                raise Invalid("%s is required" % k)
    return out


def add_interval(d, recurrence):
    """date + "3 years" / "6 months" / "2 weeks" / "10 days". Month ends clamp (Jan 31 + 1 month
    = Feb 28/29)."""
    if not d or not recurrence or not RECURRENCE_RE.match(recurrence):
        return None
    n_str, unit = recurrence.split(" ", 1)
    n = int(n_str)
    unit = unit.rstrip("s")
    if unit == "day":
        return d + dt.timedelta(days=n)
    if unit == "week":
        return d + dt.timedelta(weeks=n)
    months = n * (12 if unit == "year" else 1)
    y, m = divmod(d.month - 1 + months, 12)
    year, month = d.year + y, m + 1
    import calendar
    day = min(d.day, calendar.monthrange(year, month)[1])
    return dt.date(year, month, day)
