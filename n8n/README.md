# n8n workflows

Three exports to import into n8n (Workflows, Import from File). They arrive switched off, with
placeholder addresses and no credentials, so nothing runs until you fill them in.

| File | What it does |
|---|---|
| `daily-reminders.json` | Every morning at 8, asks `GET /reminders/daily` and sends the text on Telegram. Silent on days with nothing overdue, nothing inside its lead time and no event today or tomorrow. |
| `weekly-digest.json` | Sunday at 6 PM, asks `GET /reminders/weekly`: overdue, due and on this week, added this week, review queue. |
| `notify.json` | A webhook that takes Home Brain's `POST /notify` (and `homebrain notify`) and passes the text to Telegram. |

The messages are written by the API (`server/api/homebrain_api/messages.py`), so changing what a
reminder says is a code change with tests, not a workflow edit. If the API hits an error while
building a message, it still answers, with `errors` filled in, and the workflow sends a short
"could not build this message" line rather than staying quiet.

## Before switching them on

1. **Settings node** in each workflow: the Home Brain address, Authentik's token URL
   (`https://<authentik>/application/o/token/`), the machines provider's client id and the Telegram
   chat id. These stay in your n8n, never in this repo.
2. **Credential "Home Brain hb-n8n"** (type Custom Auth), used by the sign-in step:
   ```json
   { "body": { "username": "hb-n8n", "password": "<hb-n8n app-password token>" } }
   ```
   Paste the token straight from Authentik's admin pages. It never goes in a workflow or a file.
3. **Telegram credential**: your existing bot.
4. Run each workflow once by hand and check the message arrives. The first run is also the check
   that n8n sends the Custom Auth fields in the sign-in form; if Authentik answers
   `invalid_grant`, that is the step to look at.
5. Switch them on.

## Notify webhook

1. Make a secret on the Home Brain VM (`openssl rand -hex 32`) and put it in `server/.env` as
   `HOMEBRAIN_NOTIFY_SECRET`.
2. In n8n, a **Header Auth** credential named "Home Brain notify secret": name
   `x-homebrain-secret`, value the same secret.
3. Activate `notify.json` and put its production webhook URL in `server/.env` as
   `HOMEBRAIN_NOTIFY_WEBHOOK`, then `docker compose up -d api`.
4. Test from the VM: `homebrain notify '{"text": "Test from Home Brain"}'`.

## Reminders are data, not workflows

A reminder is an entry with a due date, so adding one never needs n8n. The daily workflow picks up
anything with `next_due` once today reaches `next_due - lead_days`, and `recurrence` moves the date
on when it is marked done. The yearly November custody reminder, for example, is one entry:

```sh
echo '{"title": "Work out the holiday custody split", "type": "task", "area": "kids",
       "next_due": "2027-11-01", "lead_days": 7, "recurrence": "1 year"}' | homebrain add
```

It shows from October 25, stays on the daily message until it is marked done, and marking it done
sets the next date a year after the day it was done (recurrence counts from the done date, as for
maintenance). If it should always land on November 1, set `next_due` back when it drifts.
