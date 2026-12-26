"""Home Brain API (FastAPI).

Errors: 400 bad input, 401/403 sign-in, 404 not found, 409 conflict (e.g. the review job trying
to change a field Chris set). Any other failure is a 500 whose body carries the formatted
traceback, per Chris's rule, so problems are visible without digging through logs.
"""
import datetime as dt
import logging
import os
import traceback
import uuid
import zoneinfo
from contextlib import asynccontextmanager

from fastapi import Body, Depends, FastAPI, HTTPException, Query, Request
from fastapi.encoders import jsonable_encoder
from fastapi.responses import HTMLResponse, JSONResponse

from . import __version__, alerts, db, discovery, messages, plans, store
from .auth import Principal, need, principal
from .config import settings
from .fields import Invalid, LINK_TYPES, TABLE_OF
from .store import Conflict, NotFound

log = logging.getLogger("homebrain.api")
logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")


@asynccontextmanager
async def lifespan(app):
    state = {"migrations": [], "error": ""}
    try:
        if settings.database_url:
            state["migrations"] = db.migrate()
    except Exception:
        state["error"] = traceback.format_exc()
        log.error("migration failed:\n%s", state["error"])
    app.state.startup = state
    try:
        from . import extract
        extract.start_worker()
    except Exception:
        log.exception("extraction worker did not start")
    yield
    db.close_pool()


app = FastAPI(title="Home Brain", version=__version__, lifespan=lifespan,
              docs_url=None, redoc_url=None, openapi_url="/openapi.json")


@app.exception_handler(Invalid)
async def _invalid(request: Request, exc: Invalid):
    return JSONResponse(status_code=400, content={"error": str(exc)})


@app.exception_handler(NotFound)
async def _notfound(request: Request, exc: NotFound):
    return JSONResponse(status_code=404, content={"error": str(exc)})


@app.exception_handler(Conflict)
async def _conflict(request: Request, exc: Conflict):
    return JSONResponse(status_code=409, content={"error": str(exc), "detail": exc.detail})


@app.exception_handler(HTTPException)
async def _http(request: Request, exc: HTTPException):
    return JSONResponse(status_code=exc.status_code, content={"error": exc.detail},
                        headers=getattr(exc, "headers", None))


@app.exception_handler(Exception)
async def _crash(request: Request, exc: Exception):
    tb = "".join(traceback.format_exception(type(exc), exc, exc.__traceback__))
    log.error("500 on %s %s\n%s", request.method, request.url.path, tb)
    return JSONResponse(status_code=500, content={"error": "server error", "traceback": tb})


def ok(data):
    return JSONResponse(content=jsonable_encoder(data))


def today():
    try:
        return dt.datetime.now(zoneinfo.ZoneInfo(settings.timezone)).date()
    except Exception:
        return dt.date.today()


def _table(kind):
    t = {"entries": "entries", "people": "people", "assets": "assets", "attachments": "attachments",
         "places": "places"}.get(kind)
    if not t:
        raise HTTPException(404, "unknown collection %s" % kind)
    return t


def _kind_of(table):
    return {v: k for k, v in TABLE_OF.items()}.get(table, "entry")


# --- health ------------------------------------------------------------------------------------

@app.get("/health")
def health():
    out = {"ok": False, "version": __version__, "database": "N/A", "problems": [], "migrations": [],
           "photo_reading": "off"}
    out["problems"] = settings.problems()
    out["photo_reading"] = "on" if (settings.ollama_url and settings.ollama_model) else "off"
    st = getattr(app.state, "startup", {}) or {}
    out["migrations"] = st.get("migrations", [])
    if st.get("error"):
        out["problems"].append("migration failed (see logs)")
    try:
        with db.read() as cur:
            cur.execute("SELECT max(name) AS m FROM schema_migrations")
            out["database"] = (cur.fetchone() or {}).get("m") or "N/A"
    except Exception as e:
        out["problems"].append("database unreachable: %s" % type(e).__name__)
    out["ok"] = not out["problems"]
    return JSONResponse(status_code=200 if out["ok"] else 503, content=out)


# --- set-up (no sign-in: everything here is public) ----------------------------------------

@app.get("/discovery")
def discovery_info():
    """What the app needs to set itself up. The app reads it after finding the server on the
    network, from a setup link, or from an address typed in."""
    out = discovery.info()
    out["problems"] = discovery.problems()
    out["ok"] = not out["problems"]
    return JSONResponse(status_code=200 if out["ok"] else 503, content=out,
                        headers={"cache-control": "no-store"})


@app.get("/setup", response_class=HTMLResponse)
def setup_page():
    """A page with a QR code that opens the app and sets it up."""
    return HTMLResponse(discovery.setup_page(), headers={"cache-control": "no-store"})


@app.get("/me")
def me(p: Principal = Depends(principal)):
    from .auth import PERMISSIONS
    return ok({"actor": p.actor, "username": p.username, "permissions": sorted(PERMISSIONS.get(p.actor, []))})


# --- home --------------------------------------------------------------------------------------

@app.get("/home")
def home(days: int = Query(14, ge=0, le=365), p: Principal = Depends(need("read"))):
    """Everything the Today screen needs in one call."""
    out = {"counts": {"unreviewed": 0, "needs_chris": 0, "entries": 0, "people": 0, "assets": 0, "attachments": 0},
           "due": {"today": today().isoformat(), "days": days, "overdue": [], "due_soon": [], "upcoming_events": []},
           "needs_chris": [], "unreviewed": [], "errors": []}
    base = {"include_deleted": False, "limit": 50, "order": "updated"}
    parts = (
        ("counts", lambda cur: store.counts(cur)),
        ("due", lambda cur: store.due(cur, today(), days)),
        ("needs_chris", lambda cur: store.list_entries(cur, dict(base, review_status="needs_chris"))),
        ("unreviewed", lambda cur: store.list_entries(cur, dict(base, review_status="unreviewed"))),
    )
    # Each part falls back to its empty default on failure, so one bad query never blanks the
    # whole home screen; the error is reported alongside.
    for key, fn in parts:
        try:
            with db.read() as cur:
                out[key] = fn(cur)
        except Exception:
            log.exception("home: %s failed", key)
            out["errors"].append({"part": key, "traceback": traceback.format_exc()})
    return ok(out)


@app.get("/spaces")
def spaces(p: Principal = Depends(need("read"))):
    out = {"areas": [], "properties": [], "people": [], "assets": []}
    with db.read() as cur:
        out.update(store.spaces(cur))
    return ok(out)


@app.get("/due")
def due(days: int = Query(14, ge=0, le=365), p: Principal = Depends(need("read"))):
    with db.read() as cur:
        return ok(store.due(cur, today(), days))


@app.get("/schedule")
def schedule(date_from: str = "", date_to: str = "", q: str = "", undated: bool = False,
             limit: int = Query(200, ge=1, le=500), p: Principal = Depends(need("schedule"))):
    """The one route of a schedule-only account: the kids' entries and ones tagged "schedule", for
    the given days (default: today and the two weeks after)."""
    from .fields import _date
    first = _date(date_from, "date_from") or today()
    last = _date(date_to, "date_to") or first + dt.timedelta(days=14)
    with db.read() as cur:
        return ok({"items": store.schedule(cur, first, last, q, undated, limit)})


# --- reminders (n8n fetches these and sends the text on Telegram) -------------------------------

@app.get("/tasks")
def tasks(done_days: int = Query(14, ge=0, le=365), p: Principal = Depends(need("read"))):
    with db.read() as cur:
        return ok(store.tasks(cur, done_days))


@app.get("/plans")
def plan_packs(p: Principal = Depends(need("read"))):
    """Ready-made maintenance packs (spring, fall, year-round), each item marked with the id of
    the entry made from it if it has been added."""
    with db.read() as cur:
        return ok(plans.listing(cur, today()))


@app.post("/plans/{pack}/add")
def plan_add(pack: str, data: dict = Body(default={}), p: Principal = Depends(need("write"))):
    """Adds a pack's items as repeating maintenance tasks, skipping ones already added.
    {items?: [item keys], property?}"""
    data = data or {}
    keys = data.get("items")
    if keys is not None and not (isinstance(keys, list) and all(isinstance(k, str) for k in keys)):
        raise Invalid("items must be a list of item keys")
    prop = data.get("property")
    with db.tx(p.actor) as cur:
        return ok(plans.add(cur, pack, p.actor, today(), keys, prop))


@app.get("/alerts")
def phone_alerts(days: int = Query(30, ge=1, le=120), p: Principal = Depends(need("read"))):
    """Notifications and alarms for the phone to schedule itself, soonest first, plus the saved
    places and the arrive/leave alerts tied to them (the phone watches those itself)."""
    out = {"default_time": settings.alert_time, "timezone": settings.timezone, "days": days,
           "alerts": [], "places": [], "place_alerts": [], "errors": []}
    try:
        try:
            tz = zoneinfo.ZoneInfo(settings.timezone)
        except Exception:
            tz = dt.timezone.utc
        now = dt.datetime.now(tz).replace(second=0, microsecond=0)
        with db.read() as cur:
            cur.execute("""SELECT * FROM entries WHERE deleted_at IS NULL AND status = 'open'
                            AND (COALESCE(next_due, date, date_from) >= %s::date
                                 OR jsonb_path_exists(COALESCE(alerts, '[]'::jsonb), '$[*] ? (exists(@.on))'))""",
                        (now.date(),))
            rows = [store._row(r) for r in cur.fetchall()]
        out["alerts"] = alerts.upcoming(rows, now, days, settings.alert_time)
    except Exception:
        log.exception("alerts failed")
        out["errors"].append(traceback.format_exc())
    try:
        with db.read() as cur:
            cur.execute("""SELECT * FROM assets WHERE deleted_at IS NULL AND warranty_alerts
                            AND warranty_end >= %s::date""", (now.date(),))
            assets = [store._row(r) for r in cur.fetchall()]
        out["alerts"] = sorted(out["alerts"] + alerts.warranty(assets, now, days, settings.alert_time),
                               key=lambda a: (a["at"], a["title"]))
    except Exception:
        log.exception("warranty alerts failed")
        out["errors"].append(traceback.format_exc())
    try:
        with db.read() as cur:
            cur.execute("SELECT * FROM places WHERE deleted_at IS NULL ORDER BY name")
            places = [store._row(r) for r in cur.fetchall()]
            cur.execute("""SELECT * FROM entries WHERE deleted_at IS NULL AND status = 'open'
                            AND (alerts @> '[{"when": "arrive"}]' OR alerts @> '[{"when": "leave"}]')""")
            rows = [store._row(r) for r in cur.fetchall()]
        out["places"] = alerts.place_list(places)
        out["place_alerts"] = alerts.place_rules(rows, places)
    except Exception:
        log.exception("place alerts failed")
        out["errors"].append(traceback.format_exc())
    return ok(out)


@app.get("/reminders/daily")
def reminders_daily(p: Principal = Depends(need("read"))):
    """The morning reminder: overdue, items whose lead time has started, events today and
    tomorrow. {"send": false} when there's nothing to say."""
    t = today()
    out = {"send": False, "text": "", "counts": {}, "errors": []}
    try:
        with db.read() as cur:
            d = store.due(cur, t, 1)
        out.update(messages.daily(d, t))
    except Exception:
        log.exception("daily reminder failed")
        out["errors"].append(traceback.format_exc())
    return ok(out)


@app.get("/reminders/weekly")
def reminders_weekly(p: Principal = Depends(need("read"))):
    """The weekly digest: overdue, due and events in the next 7 days, added in the last 7 days,
    and the review queue."""
    t = today()
    out = {"send": False, "text": "", "counts": {}, "errors": []}
    try:
        with db.read() as cur:
            d = store.due(cur, t, 7)
            added = store.added_since(cur, dt.datetime.now(dt.timezone.utc) - dt.timedelta(days=7))
            c = store.counts(cur)
        out.update(messages.weekly(d, added, c, t))
    except Exception:
        log.exception("weekly digest failed")
        out["errors"].append(traceback.format_exc())
    return ok(out)


# --- links, search, history, sync, notify -------------------------------------------------------

@app.post("/links")
def link(data: dict = Body(...), p: Principal = Depends(need("write"))):
    d = data or {}
    with db.tx(p.actor) as cur:
        return ok(store.add_link(cur, d.get("from_type"), d.get("from_id"), d.get("to_type"), d.get("to_id"),
                                 d.get("kind") or "related"))


@app.post("/links/{link_id}/delete")
def unlink(link_id: str, p: Principal = Depends(need("write"))):
    with db.tx(p.actor) as cur:
        return ok(store.unlink(cur, link_id))


@app.get("/search")
def search(q: str = "", kinds: str = "", limit: int = Query(50, ge=1, le=200), p: Principal = Depends(need("read"))):
    ks = [k.strip() for k in kinds.split(",") if k.strip() in LINK_TYPES] or None
    with db.read() as cur:
        return ok({"items": store.search(cur, q, ks, limit)})


@app.get("/history")
def history(since_id: int = 0, actor: str = "", limit: int = Query(200, ge=1, le=1000),
            p: Principal = Depends(need("read"))):
    with db.read() as cur:
        return ok({"items": store.history_recent(cur, since_id, actor or None, limit)})


@app.post("/history/{history_id}/revert")
def revert(history_id: int, p: Principal = Depends(need("revert"))):
    with db.tx(p.actor) as cur:
        return ok(store.revert(cur, history_id, p.actor))


@app.get("/sync")
def sync(since: str = "", limit: int = Query(1000, ge=1, le=5000), p: Principal = Depends(need("read"))):
    with db.read() as cur:
        return ok(store.sync(cur, since, limit))


@app.post("/notify")
def notify(data: dict = Body(...), p: Principal = Depends(need("notify"))):
    """Passes a short message to n8n (which sends it on Telegram). {"text": "..."}."""
    import json
    import urllib.request
    text = str((data or {}).get("text") or "").strip()
    if not text:
        raise Invalid("text is required")
    if not settings.notify_webhook:
        raise HTTPException(503, "HOMEBRAIN_NOTIFY_WEBHOOK is not set")
    body = json.dumps({"text": text[:4000], "from": p.actor}).encode()
    headers = {"content-type": "application/json", "user-agent": "homebrain-api"}
    if settings.notify_secret:
        headers["x-homebrain-secret"] = settings.notify_secret
    req = urllib.request.Request(settings.notify_webhook, data=body, headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=15) as r:
            return ok({"sent": True, "status": r.status})
    except Exception as e:
        raise HTTPException(502, "notify webhook failed: %s" % type(e).__name__)


# --- attachments -------------------------------------------------------------------------------

def _source_for(p, given=""):
    given = (given or "").strip().lower()
    if given in ("chat", "app", "telegram", "n8n", "folder", "import"):
        return given
    return {"chris": "app", "n8n": "n8n"}.get(p.actor, "chat")


def _check_size(n):
    if n > settings.max_upload_mb * 1024 * 1024:
        raise HTTPException(413, "file is larger than %d MB" % settings.max_upload_mb)
    if n == 0:
        raise Invalid("the file is empty")


@app.post("/attachments/upload")
async def upload(request: Request, p: Principal = Depends(need("attach"))):
    """multipart/form-data: file, plus optional entry_id, asset_id, person_id, description,
    caption, taken_at, source. A caption with no target makes a capture entry for it."""
    form = await request.form()
    f = form.get("file")
    if f is None or not hasattr(f, "read"):
        raise Invalid("a file field is required")
    data = await f.read()
    _check_size(len(data))
    meta = {k: form.get(k) for k in ("entry_id", "asset_id", "person_id", "description", "caption", "taken_at")
            if form.get(k) not in (None, "")}
    source = _source_for(p, form.get("source") or "")

    def work():
        with db.tx(p.actor) as cur:
            return store.add_attachment(cur, data, getattr(f, "filename", "") or "", meta, p.actor, source)
    from starlette.concurrency import run_in_threadpool
    return ok(await run_in_threadpool(work))


@app.post("/attachments/upload-json")
def upload_json(data: dict = Body(...), p: Principal = Depends(need("attach"))):
    """The CLI's way in: {data_base64, filename, entry_id?, asset_id?, person_id?, description?,
    caption?, taken_at?, source?}."""
    import base64
    d = dict(data or {})
    raw = d.pop("data_base64", None) or ""
    try:
        blob = base64.b64decode(raw, validate=True)
    except Exception:
        raise Invalid("data_base64 is not valid base64")
    _check_size(len(blob))
    filename = str(d.pop("filename", "") or "")
    source = _source_for(p, d.pop("source", ""))
    with db.tx(p.actor) as cur:
        return ok(store.add_attachment(cur, blob, filename, d, p.actor, source))


def _file_response(row_id, which):
    from fastapi.responses import FileResponse
    from . import files
    with db.read() as cur:
        a = store.get(cur, "attachments", row_id)
    rel = a.get("thumbnail_path") if which == "thumb" else a.get("file_path")
    path = files.full_path(rel or "")
    if not path or not os.path.exists(path):
        raise HTTPException(404, "no %s for this attachment" % ("thumbnail" if which == "thumb" else "file"))
    mime = "image/jpeg" if which == "thumb" else (a.get("mime_type") or "application/octet-stream")
    name = a.get("original_name") or "file"
    return FileResponse(path, media_type=mime, filename=None if which == "thumb" else name,
                        headers={"cache-control": "private, max-age=86400"})


@app.get("/attachments/{row_id}/file")
def attachment_file(row_id: str, p: Principal = Depends(need("read"))):
    return _file_response(row_id, "file")


@app.get("/attachments/{row_id}/thumb")
def attachment_thumb(row_id: str, p: Principal = Depends(need("read"))):
    return _file_response(row_id, "thumb")


@app.get("/attachments/{row_id}/preview")
def attachment_preview(row_id: str, size: int = Query(1024, ge=64, le=2048), p: Principal = Depends(need("read"))):
    """A resized JPEG of an image attachment, base64 in JSON, made on request from the original.
    Read-only. Not an image, or it can't be read: preview null and preview_error says why."""
    from . import files
    with db.read() as cur:
        a = store.get(cur, "attachments", row_id)
    out = {"id": row_id, "preview": None, "preview_error": ""}
    if not str(a.get("mime_type") or "").startswith("image/"):
        out["preview_error"] = "not an image"
        return ok(out)
    try:
        out["preview"] = files.make_preview(a.get("file_path") or "", size)
    except Exception as e:
        log.warning("preview failed for %s", row_id, exc_info=True)
        out["preview_error"] = "%s: %s" % (type(e).__name__, e)
    return ok(out)


# --- entries -----------------------------------------------------------------------------------

def list_filters(area, type, status, review_status, property, source, tag, date_from, date_to,
                 updated_since, include_deleted, order, limit, offset):
    return {"area": area, "type": type, "status": status, "review_status": review_status,
            "property": property, "source": source, "tag": tag, "date_from": date_from,
            "date_to": date_to, "updated_since": updated_since, "include_deleted": include_deleted,
            "order": order, "limit": limit, "offset": offset}


@app.get("/entries")
def list_entries(area: str = "", type: str = "", status: str = "", review_status: str = "", property: str = "",
                 source: str = "", tag: str = "", date_from: str = "", date_to: str = "", updated_since: str = "",
                 include_deleted: bool = False, order: str = "updated",
                 limit: int = Query(100, ge=1, le=500), offset: int = Query(0, ge=0),
                 p: Principal = Depends(need("read"))):
    f = list_filters(area, type, status, review_status, property, source, tag, date_from, date_to,
                     updated_since, include_deleted, order, limit, offset)
    with db.read() as cur:
        return ok({"items": store.list_entries(cur, f)})


def _defaults_for(table, p):
    """Where a new row comes from and whether it waits for review, by who made it."""
    if table != "entries" and table != "attachments":
        return {}
    source = {"chris": "app", "n8n": "n8n"}.get(p.actor, "chat")
    review = "reviewed" if p.actor in ("claude", "claude-review") else "unreviewed"
    return {"source": source, "review_status": review}


@app.post("/{kind}")
def create(kind: str, data: dict = Body(...), p: Principal = Depends(principal)):
    table = _table(kind)
    if table == "attachments":
        raise HTTPException(400, "upload files with POST /attachments/upload")
    if not (p.can("write") or (table == "entries" and p.can("capture"))):
        raise HTTPException(403, "%s may not add %s" % (p.actor, table))
    if not p.can("write"):
        # capture-only clients (n8n) may only file raw captures for review
        data = dict(data)
        data["type"] = "capture"
        data.pop("review_status", None)
    with db.tx(p.actor) as cur:
        return ok(store.create(cur, table, data, p.actor, defaults=_defaults_for(table, p)))


@app.post("/entries/capture")
def capture(data: dict = Body(...), p: Principal = Depends(need("capture"))):
    """One-line capture: {"text": "...", "source": "telegram"}; becomes an unreviewed capture."""
    text = str((data or {}).get("text") or "").strip()
    if not text:
        raise Invalid("text is required")
    title, _, rest = text.partition("\n")
    source = (data or {}).get("source") or _defaults_for("entries", p)["source"]
    # The phone makes the id itself so a capture queued offline and sent twice lands once.
    client_id = str((data or {}).get("id") or "").strip()
    defaults = {}
    if client_id:
        try:
            client_id = str(uuid.UUID(client_id))
        except ValueError:
            raise Invalid("id must be a UUID")
        defaults["id"] = client_id
    with db.tx(p.actor) as cur:
        if client_id:
            cur.execute("SELECT * FROM entries WHERE id = %s", (client_id,))
            existing = cur.fetchone()
            if existing:
                return ok(store._row(existing))
        return ok(store.create(cur, "entries", {"title": title[:200], "body": text if (rest or len(title) > 200) else "",
                                                "type": "capture", "source": source,
                                                "review_status": "unreviewed"}, p.actor, defaults=defaults))


@app.get("/{kind}/{row_id}")
def get_one(kind: str, row_id: str, include_deleted: bool = False, p: Principal = Depends(need("read"))):
    table = _table(kind)
    out = {"item": None, "links": [], "attachments": [], "history": []}
    with db.read() as cur:
        out["item"] = store.get(cur, table, row_id, include_deleted=include_deleted)
        out["links"] = store.links_of(cur, _kind_of(table), row_id)
        if table in ("entries", "assets", "people"):
            col = {"entries": "entry_id", "assets": "asset_id", "people": "person_id"}[table]
            cur.execute("SELECT * FROM attachments WHERE " + col + " = %s AND deleted_at IS NULL ORDER BY created_at", (row_id,))
            out["attachments"] = [store._row(r) for r in cur.fetchall()]
        out["history"] = store.history_for(cur, table, row_id, limit=50)
    return ok(out)


@app.patch("/{kind}/{row_id}")
def patch(kind: str, row_id: str, data: dict = Body(...), p: Principal = Depends(need("write"))):
    table = _table(kind)
    with db.tx(p.actor) as cur:
        return ok(store.update(cur, table, row_id, data, p.actor))


@app.post("/{kind}/{row_id}/delete")
def soft_delete(kind: str, row_id: str, p: Principal = Depends(need("delete"))):
    with db.tx(p.actor) as cur:
        return ok(store.soft_delete(cur, _table(kind), row_id))


@app.post("/{kind}/{row_id}/restore")
def restore(kind: str, row_id: str, p: Principal = Depends(need("delete"))):
    with db.tx(p.actor) as cur:
        return ok(store.restore(cur, _table(kind), row_id))


@app.post("/{kind}/{row_id}/tags")
def tags(kind: str, row_id: str, data: dict = Body(...), p: Principal = Depends(need("write"))):
    table = _table(kind)
    if table == "attachments":
        raise HTTPException(400, "attachments have no tags; tag the entry instead")
    with db.tx(p.actor) as cur:
        return ok(store.tag(cur, table, row_id, add=(data or {}).get("add"), remove=(data or {}).get("remove"),
                            actor=p.actor))


@app.post("/entries/{row_id}/done")
def done(row_id: str, data: dict = Body(default={}), p: Principal = Depends(need("done"))):
    data = data or {}
    from .fields import _date
    on = _date(data.get("done_on"), "done_on") or today()
    with db.tx(p.actor) as cur:
        return ok(store.mark_done(cur, row_id, p.actor, on, note=str(data.get("note") or "")))


@app.post("/entries/{row_id}/undone")
def undone(row_id: str, p: Principal = Depends(need("done"))):
    with db.tx(p.actor) as cur:
        return ok(store.undo_done(cur, row_id, p.actor))


@app.get("/{kind}")
def list_other(kind: str, q: str = "", review_status: str = "", include_deleted: bool = False,
               limit: int = Query(200, ge=1, le=500), offset: int = Query(0, ge=0),
               p: Principal = Depends(need("read"))):
    table = _table(kind)
    with db.read() as cur:
        return ok({"items": store.list_simple(cur, table, include_deleted, limit, offset, q or None,
                                              review_status or None)})
