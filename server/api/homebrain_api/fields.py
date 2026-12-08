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

SPECS = {"entries": ENTRY, "people": PERSON, "assets": ASSET, "attachments": ATTACHMENT}

# Fields that never need a "who set it" record: the review job may always change these.
REVIEW_FIELDS = {"review_status", "review_question"}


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
