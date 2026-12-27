# Home Brain — design and decisions

docs/requirements.md is the plan of record. This file records what changed since, and how the
pieces fit. Decisions are dated and in Chris's words where he gave them.

## Decisions since the requirements

| Topic | Decision | When |
|---|---|---|
| Claude's write path | The `homebrain` CLI calls Home Brain's own API on the VM's loopback, not `docker exec`. One write path, so validation and history live in one place, and the CLI needs no Docker access. | Dec 7 |
| Unknown-date search | Only the nightly Claude review does it. n8n sends plain due and overdue alerts. | Dec 7 |
| Claude review job | A scheduled routine in a Claude chat, using the `homebrain` CLI through the Server Agent Hub. No Claude API anywhere: "I'm not going to use the Claude API at all." | Dec 6, Dec 7 |
| API timing | The API core is in phase 1, because the CLI needs it. | Dec 7 |
| Backups | The VM goes in the existing Proxmox/PBS backups; the nightly encrypted `pg_dump` lands on the VM disk so PBS carries it. | Dec 7 |
| Outside access | "Outside access will be through a Cloudflare tunnel." | Dec 7 |
| Access control | "Access control will be through the auth server." The API checks Authentik-issued tokens itself (below). | Dec 7 |
| Inbox | No inbox table: captures are entries with `type = capture` and `review_status = unreviewed`. | Dec 6 |
| App home | Three layouts (Today, Timeline, Spaces), picked in Settings. Today is the default home; Spaces is the Browse tab. | Dec 6, Dec 7 |
| Distribution | The app ships through Stone Apps: app-builder builds it from `main`, the store watcher publishes it. | Dec 7 |
| Commits | "Every change as we go should be pushed to main branch." | Dec 7 |

## Pieces

```
 phone app ──► Cloudflare tunnel ──┐
 (Authentik OIDC, PKCE)            │
                                   ▼
 n8n ──────────────────────► FastAPI (homebrain-api) ──► Postgres (no published ports)
 (Authentik service account)       ▲            │
                                   │            └──► /srv/homebrain/files (photos, PDFs, thumbnails)
 homebrain CLI on the VM ──────────┘
 (Authentik service account, 127.0.0.1)
 ▲
 Server Agent Hub ◄── Claude chat (and the nightly review routine)
```

- **server/compose.yaml**: `db` (Postgres 16 + pgvector image), `api`, and an optional `cloudflared`
  service. Only the API publishes a port, and only on 127.0.0.1. Postgres sits on an internal
  network.
- **server/db/migrations**: plain SQL, applied in order by the API at start-up
  (`schema_migrations` table). The history trigger and soft deletes live here.
- **server/api**: the FastAPI app.
- **server/cli/homebrain**: one Python file, standard library only, JSON on stdin and stdout.
- **android/**: the app (Kotlin, Jetpack Compose).
- **n8n/**: workflow exports to import into n8n (alerts, Telegram capture, watched folder).

## Sign-in: Authentik tokens, checked by the API

The API never sits behind Authentik's login page, because the app, n8n and the CLI can't click
through a browser sign-in. Instead it validates Authentik's JWTs itself on every call:

- **Signature:** RS256 against the provider's JWKS (`<issuer>jwks/`), cached and refreshed on an
  unknown key id.
- **Claims:** `iss` must equal the configured issuer, `aud` must contain one of the allowed client
  ids, `exp`/`nbf` checked with 60 s leeway.
- **Who it is:** the `preferred_username` claim (falls back to `sub`) is looked up in
  `HOMEBRAIN_ACTORS`, e.g. `chris=chris,hb-claude=claude,hb-review=claude-review,hb-n8n=n8n`.
  A valid token whose user is not listed gets 403. The actor becomes `changed_by` in history.

| Client | How it gets a token |
|---|---|
| Android app | Authorization code + PKCE in a browser tab (AppAuth), public client, refresh token kept in encrypted storage. |
| n8n | Authentik service account `hb-n8n`, `client_credentials` grant with the account's app-password token. |
| `homebrain` CLI | Authentik service account `hb-claude` (and `hb-review` for the nightly job), `client_credentials` with a JWT signed by a private key that never leaves the VM (Authentik holds only the public key). |
| Autopilot (home climate) | Authentik service account `hb-autopilot`, the same way, with a key that never leaves its own VM. Its role may only call `GET /schedule`: the kids' entries, and titles and dates of entries tagged `schedule`. Never money, health or legal entries. |

Web pages (if any are added later) go behind the usual Authentik forward-auth page like his other
services; the API itself does not.

### What each actor may do

| Action | chris | claude | claude-review | n8n |
|---|---|---|---|---|
| Read everything | yes | yes | yes | yes |
| Add/update entries, people, assets, links, tags | yes | yes | yes | captures only |
| Attach files | yes | yes | yes | yes |
| Mark done | yes | yes | yes | yes |
| Soft-delete / restore | yes | yes | no | no |
| Revert a change from history | yes | yes | no | no |
| Hard delete, raw SQL, schema changes | nobody | nobody | nobody | nobody |

`claude-review` may not change a field that `chris` set by hand: the API refuses that field with a
409 that names it, and the job asks a `needs_chris` question instead (`field_sources` records who
last set each field).

## Data model as built

Requirements tables, plus the fields the design review added.

- **entries:** `id` (UUID, so the phone can create offline), `title`, `body`, `type`
  (capture, event, task, maintenance, agreement, note, reference), `area`, `property`, `date`,
  `date_from`, `date_to`, `date_status`, `next_due`, `lead_days`, `recurrence` (`"6 months"`,
  `"3 years"`), `status` (open, done, cancelled), `done_at`, `source`
  (chat, app, telegram, n8n, folder), `review_status`, `review_question`, `tags` (text[]),
  `field_sources` (JSONB), timestamps, `deleted_at`.
- **people, assets:** as in the requirements, plus `property` on assets, `tags`, review fields and
  `deleted_at`. Assets double as appliance records: `brand`, `model`, `serial`, `category`,
  `location`, `purchase_date`, `purchase_price`, `bought_from`, `install_date`, `warranty_end` and
  `warranty_alerts` (default true). A receipt is an attachment on the asset described "Receipt".
- **attachments:** as in the requirements, plus `original_name`, `source`, `extraction_status`,
  review fields; a duplicate checksum returns the existing attachment.
- **links:** `from_type/from_id → to_type/to_id`, `kind`.
- **history:** one row per insert, update, soft delete and restore, with old and new row as JSONB
  and `changed_by` from the API's `SET LOCAL homebrain.actor`.
- **Tags** are a `text[]` column rather than a separate table, so history records them with the row.
- **Search:** a trigger-maintained `tsvector` on entries (title, tags, body), people, assets and
  attachments (description, extracted text). pgvector later (phase 5).

### Recurring items
Marking a recurring entry done records the completed occurrence as its own entry (status done,
dated the day it was done, linked `occurrence of`), then moves the original's `next_due` forward by
`recurrence` from the done date. The maintenance log is the list of occurrences.
The app sets `recurrence` with a picker: doesn't repeat, every month, 3 months, 6 months, every year,
or a custom count of days, weeks, months or years.

### Maintenance plans
`GET /plans` lists ready-made packs (spring, fall, year-round), each item with its title, how often it
repeats, its first due date (spring items from mid April, fall from October, year-round from the 1st
of next month) and the id of the entry made from it, if any. `POST /plans/{pack}/add` with
`{items?: [keys], property?}` adds the picked items as repeating maintenance entries tagged `plan`
and `plan:<pack>` with a 7-day reminder lead, skipping ones already added. The app's Tasks tab opens
the packs with every item not yet added ticked.

### Warranty reminders
`GET /alerts` also lists a notification 90 days and 30 days before each live asset's `warranty_end`
(unless `warranty_alerts` is false), at the usual alert time. Their `entry_id` is `asset:<id>`; the
phone opens the appliance from them and offers no Mark done.

### Alerts on the phone
Each entry has an `alerts` list. Left empty (null) it gets the default: a notification `lead_days`
before the date and one on the day, for tasks, maintenance, agreements and events. `[]` turns them
off. Otherwise it holds up to 10 rules `{kind: notify|alarm, days_before, time}`; a rule without a
time uses `HOMEBRAIN_ALERT_TIME` (08:00). The date is `next_due`, else `date`, else `date_from`.
A rule can instead name a set day, `{kind, on: "YYYY-MM-DD", time}`, which fires that day whether or
not the item has a date. The app offers this for undated items: Tomorrow, In 2 days or a picked day,
at the usual time or a time picked on a clock.
`GET /alerts?days=30` lists what is coming. The app schedules them itself with Android's alarm
manager, so they fire without a connection: a notification, or for an alarm a ringing full-screen
alarm with Stop and Snooze. It refreshes every few hours, after edits and after a restart.

### Places and place reminders
`places` holds saved places: a name, an optional address, a spot (latitude, longitude) and a radius
from 100 m to 2 km. The app adds them by address (the phone's geocoder) or from where the phone is.
An alert rule can be `{kind: notify|alarm, when: arrive|leave, place: <place id>}` instead of a
time; it fires the next time the phone enters or leaves that place, on or after the item's date
(any time when it has none), once per date. `GET /alerts` also returns `places` and
`place_alerts` (open items only); the app sets a geofence per place in use through Play services,
which needs location "Allow all the time". The fired list lives on the phone.

### Tasks
`GET /tasks` lists open tasks, upkeep and agreements (and anything with a `next_due`) by due date,
each with `due_on` and the places its reminders use, plus what was done in the last 14 days.
`POST /entries/{id}/undone` takes back a mark done: it reopens a plain task, or for a recurring
item removes the newest occurrence and puts `next_due` back from history. The app's Tasks tab
uses both, with an Undo button after every tick.

### App ideas
Ideas for apps have their own section, apart from the other areas: a card on top of Browse opens
them grouped under each app's name with a count.
- An idea is an entry with `area = app_ideas` and one tag `app:<name>` for the app it's for, lower
  case with dashes (`app:recipe-box`, `app:hvac-app`). Whoever saves an idea, a chat included, sets
  both. Reuse the app's existing tag; a new tag makes a new group by itself.
- An idea with no `app:` tag is listed last, under "Not tied to an app yet".
- The app reads the names from the tags: dashes become spaces and known short forms are
  upper-cased ("HVAC app", "SSH Sync"). No server change was needed.
- Its `type` is `note` or `task`; the section treats both the same, with a tick for done. Ideas with
  no date and no reminder are left out of the Tasks tab. One with a date or reminder shows in both.
- Ideas added in the app are `type = note` and `unreviewed`, like anything else added there.

### Look
The app has two colour schemes, Sunrise (warm and light) and Lagoon (dark and bright). Settings
picks one, or follows the phone (Sunrise by day, Lagoon in dark mode). Settings also asks Android
to leave the app out of battery optimization, so alarms and geofences aren't held back.

## Phases (as revised)

1. Schema, history trigger, soft deletes, API core with Authentik tokens, `homebrain` CLI, compose
   file, backup script, private seed import. (Server setup waits for Chris.)
2. Attachments with thumbnails and text extraction, Telegram capture, watched folder.
3. Android app, Today first, wired for Stone Apps.
4. n8n reminders, recurrence, the November custody reminder, weekly digest.
5. Timeline and Spaces polish, semantic search.

## Finding the server on the network (planned, after the Authentik and tunnel steps)
So the app can set itself up at home, and works the same for anyone who installs it:
- **Server announces itself** over mDNS / DNS-SD (`_homebrain._tcp`). The TXT record carries the
  public (tunnel) address, the OIDC issuer and the app's client id. None of these are secret; no
  token or password is ever broadcast. Values come from the server's settings, never hard-coded.
- **App setup screen** gets "Find on my network", which fills in the server address, issuer and
  client id from the first server found (a list if several answer). Sign-in still goes through
  Authentik as before.
- **Fallbacks:** a QR code with the same three values on the server's setup page, and typing them in.
- **Network:** phones and servers on different VLANs need the router's mDNS relay turned on, and the
  VM's firewall must accept UDP 5353 from both. The app still talks to the API over https (the
  tunnel address), so no extra API port is needed for this.

## Still open
- Files on the VM disk (default here, `/srv/homebrain/files`) or on Fileshare.
- Photo reading model: optional. No local model is running yet (the n8n VM was too slow; the desktop GPU is only planned). Until one is set, photos stay unreviewed and pending, /health shows photo_reading off, and the nightly review describes them. PDF text works without a model.
