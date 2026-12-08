# Home Brain — notes for Claude

Read docs/requirements.md (the plan of record) and docs/design.md (decisions since) before
changing anything.

## Rules from Chris
- Commit and push every change straight to `main` (his instruction, Dec 7 2026). No PR branches.
- Design mode: when he says we're designing, write no code until he asks.
- Troubleshooting: verify with logs and diagnosis before concluding, even when it looks obvious.
- When walking him through setup, give one step at a time and wait for him to say it's done.
- Nothing on his servers (VM, Authentik, Cloudflare tunnel, DNS, n8n, hub rules) without his yes.

## Python / FastAPI coding rules (his)
- Initialize dicts/objects with all expected keys.
- try/except on every DB query; on failure return an empty list, 0 or 'N/A' as fits.
- Web routes return a formatted `traceback.format_exc()` on 500s.
- Never assume a DB column or variable exists; always provide fallbacks (`row.get(...)`, defaults).

## Project rules
- No raw SQL from clients, no hard deletes, no schema changes outside `server/db/migrations`.
- Every write goes through the API, which sets `homebrain.actor` so history records who did it.
- No Claude API calls anywhere. Claude reaches Home Brain only through the `homebrain` CLI.
- This repo is public: no personal data, seed data, hostnames, tokens or secrets in it.
  Real values go in `.env` / `/etc/homebrain/*.env` on the VM.

## Layout
- `server/db/migrations/*.sql` — schema, applied in order at API start-up.
- `server/api/homebrain_api/` — FastAPI app. Tests in `server/tests/` (`pytest`, needs a local
  Postgres; see server/tests/conftest.py).
- `server/cli/homebrain` — the CLI (stdlib only).
- `android/` — the app. Built by cstone1983/app-builder (`apps.json` id `homebrain`) and published
  to Stone Apps by the store watcher. versionName must stay plain dotted numbers (e.g. `0.1.0`);
  the builder appends its run number and sets versionCode.
- `n8n/` — workflow exports.
