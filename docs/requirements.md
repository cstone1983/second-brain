# Home Brain — Requirements (v1 draft, 2026-12-06)

Chris's requirements as written, plus his review-queue section. Where later decisions change
something here, docs/design.md says so. Personal seed details are left out because this repo is
public.

## Purpose and scope
Home Brain is a self-hosted second brain for one household: one database that Claude reads and writes for Chris, plus an Android app to view and add to it.
- Owner and main user: Chris. Single user for v1.
- Writers: Chris (app, Telegram), Claude (via Server Agent Hub), n8n (scheduled jobs).
- Holds: house maintenance, kids and custody arrangements, events and trips, notes/ideas, reference info, people, assets, and their photos/files.
- Out of scope for v1: multi-user sharing, public internet access, replacing his other apps (finance, solar, HVAC).
- Replaces the Google Drive "Second Brain" doc and House Maintenance Log sheets.

## Architecture and hosting
1. Dedicated Proxmox VM for Home Brain (own storage, backups, blast radius). Not on the n8n box, which has public 80/443.
2. Postgres in Docker on an internal-only network. No published ports.
3. File storage on the VM disk (or Fileshare). Postgres holds metadata and paths, not file contents.
4. Backend API (FastAPI) on the same internal network; serves the Android app and n8n. Coding rules: initialize dicts/objects with all expected keys; try/except on every DB query returning empty list/0/'N/A'; web routes return formatted traceback.format_exc() on 500s; never assume a DB column or variable exists.
5. CLI tool `homebrain` on the VM for Claude, called through the Server Agent Hub; talks to Postgres via `docker exec`.
6. Android app talks only to the API over LAN or Tailscale.
7. n8n reaches the API for reminders and background jobs.
No new port forwards on the Dream Machine. Anything reachable is LAN/Tailscale only, behind Traefik with auth.

## Data model
- entries: notes, tasks, events, maintenance, agreements, reference. Fields: id, title, body (markdown), type, area, property, date, date_status, next_due, recurrence, status, source, created_at, updated_at, deleted_at.
- people: family, contractors, teachers, contacts. Fields: id, name, relationship, phone, email, notes.
- assets: septic, furnace, heat pumps, water filter, inverter, etc. Fields: id, name, location, model, serial, install_date, warranty_end, manual (attachment).
- attachments: photos, PDFs, receipts, manuals. Fields: id, entry/asset id, file path, checksum, mime type, size, taken_at, thumbnail path, extracted text, description.
- links: entry-to-entry and entry-to-person/asset relationships (from, to, kind e.g. "receipt for", "done by").
- tags: freeform tags on any entry.
- history: append-only log of every change (table, row id, old value, new value, changed_by = chris/claude/n8n, changed_at).
- inbox: unsorted captures (raw text, attachments, source, received_at).
Field rules:
- type: event, task, maintenance, agreement, note, reference.
- area: house, kids, finance, solar, homelab, app_ideas, other (extensible).
- app ideas: area `app_ideas` plus one tag `app:<name>` per app (e.g. `app:recipe-box`); shown in their own section, grouped per app.
- date_status: exact, approximate, unknown (unknown/approximate feed the date watcher).
- source: chat, app, telegram, n8n.
- deleted_at = soft delete; nothing is removed outright.
- Postgres full-text search on title, body, extracted text and tags from day one. pgvector semantic search later.

## Claude access
- Command: `homebrain <action>` on the VM, allowlisted in the hub so it runs without approval prompts.
- JSON on stdin, JSON on stdout (no shell-quoting problems).
- Actions: add, update, get, search, list (by area/type/date range), due (upcoming + overdue), link, tag, attach (base64 file in), soft-delete, restore, history.
- DB role owns only the Home Brain database; no superuser.
- Every call is in the hub audit log; every change is in history with changed_by = claude. Any Claude change can be undone from history.
- Not allowed: raw SQL, hard deletes, schema changes.
- Later option: dedicated MCP endpoint (needs public exposure + OAuth), not in v1.

## Capture and input
- Android app: one-line capture to inbox, camera button, "mark done" on any item.
- Chat with Claude: anything that needs sorting, linking or research.
- Telegram bot via n8n: photo + caption goes to inbox.
- Watched folder on Fileshare: bulk drops (scans, manuals, receipts) picked up by n8n.
For every path: photos/PDFs get a thumbnail and extracted text (description + visible text like part numbers, receipt totals); source and time recorded; duplicates caught by checksum; inbox items stay visible until sorted.

## Reminders and the date watcher
- Due-soon and overdue alerts via Telegram (n8n), with lead time per entry (e.g. septic: call for quotes 30 days ahead).
- Marking a recurring item done auto-schedules the next one (e.g. septic +3 years, fridge filter +6 months).
- Unknown-date watcher: n8n periodically searches for exact dates of entries with date_status unknown/approximate (e.g. a yearly local event whose 2027 date is not out yet). Findings are flagged for Chris to confirm, never written over the entry automatically.
- Annual reminder in early November to work out the holiday custody split.
- Optional weekly digest: what's due, what was added, inbox count.

## Viewing (Android app)
- Home screen: due soon, overdue, inbox count.
- Timeline of all entries (past and upcoming).
- Per-area views (house, kids, etc.) and per-person / per-asset pages showing linked entries.
- Entry detail with photos, attachments, links and change history.
- Search across everything, including text extracted from photos.
- Distribution via his self-hosted update manager (Obtainium-style, releases from his own server, one shared release signing key), not wireless-debugging installs.

## Security, backups, recovery
- Data includes custody arrangements and finances: no public exposure, auth on the API (token minimum), LAN/Tailscale only.
- Nightly encrypted pg_dump plus file backup to /mnt/pve-backups or Fileshare; test a restore once.
- Soft deletes and the history table make any change recoverable.
- Separate DB roles: Claude (read/write, no delete), n8n (scoped to what its jobs need), API.

## Phases
1. VM, Postgres, schema, history trigger, soft deletes, backups, `homebrain` CLI + hub allowlist.
2. Attachments + Telegram capture + watched folder.
3. API + Android app.
4. Reminders and the date watcher in n8n.
5. Semantic search (pgvector + local embeddings).

## Seed data (load in phase 1)
The seed list (septic history, upcoming family events, custody dates, school details, open tasks,
and the import of the old Google Drive "Second Brain" doc and House Maintenance Log sheets) is
personal and is **not kept in this public repo**. It lives in a private file on the Home Brain VM
and is loaded with `homebrain import` (see docs/setup.md).

## Open questions
- Exact VM specs and disk size for photo storage.
- Files on the VM disk or on Fileshare?
- Which local model for photo text extraction and embeddings (Windows desktop GPU vs. CPU on the VM)?
- How much should the Telegram bot do on its own vs. leaving items in the inbox for Claude to sort?

## Review queue and scheduled review job

### Review status (replaces the separate inbox table)
- Every entry and attachment gets review_status: unreviewed, reviewed, needs_chris.
- Anything Chris adds through the app, Telegram or the watched folder starts as unreviewed.
- Entries Claude files directly from a chat conversation start as reviewed.
- The app shows an "Unreviewed" section with a count on the home screen, plus a "Needs Chris" section for items the review job couldn't settle.

### Scheduled review job (Claude)
Runs on a schedule (nightly to start), and on demand when Chris asks. For each unreviewed item:
1. Organize: set type, area, property, tags; clean up the title; turn a raw note into a proper entry.
2. Dates: pull out any dates; set date, next_due, recurrence and date_status; run the unknown-date search for unknown/approximate ones.
3. Link: connect it to existing people, assets and related entries (e.g. a receipt photo to the septic entry and the septic company).
4. Inventory: when an item describes a physical thing (a filter label, an appliance plate, a manual), create or update the asset record: model, serial, install date, warranty.
5. Duplicates: flag likely duplicates and link them; never merge or delete without Chris's OK.
6. Decide: mark reviewed when confident; mark needs_chris with a specific question when not. Never guess on custody, money or dates someone else set.
7. Log: every change goes in history with changed_by = claude-review.

After each run, send one Telegram summary: items reviewed, assets added or updated, dates found, and the questions waiting in "Needs Chris". Send nothing when the queue was empty.

### Rules
- The job only uses the `homebrain` CLI actions; no raw SQL, no hard deletes.
- It never overwrites a field Chris set by hand; it proposes the change as a needs_chris question instead.
- Every change it makes can be undone from history.
