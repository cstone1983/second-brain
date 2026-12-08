# Home Brain

A self-hosted second brain for one household: a Postgres database behind a small FastAPI service,
a `homebrain` command-line tool that Claude uses through the Server Agent Hub, n8n jobs for
reminders and capture, and an Android app.

- **docs/requirements.md** — what it has to do.
- **docs/design.md** — how it's built and the decisions since.
- **docs/setup.md** — server setup, one step at a time.
- **server/** — database, API, CLI, Docker Compose.
- **android/** — the app, shipped through Stone Apps.
- **n8n/** — workflow exports.
