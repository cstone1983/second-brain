# Server setup

Done once, one step at a time, each with Chris's go-ahead. Real hostnames, addresses and secrets
stay out of this repo; they go in `server/.env` and `/etc/homebrain/*.env` on the VM.

## 1. The VM
Ubuntu server with Docker and Compose, 2 cores, 4 GB RAM, a system disk and a separate data disk
mounted at `/srv/homebrain`, start on boot, in the nightly PBS backup job. Proxmox firewall: drop
by default, SSH from trusted hosts, API port 8080 only from the hosts that need it (the tunnel /
Authentik host and n8n).

## 2. Code and settings
```sh
sudo git clone https://github.com/cstone1983/second-brain /opt/homebrain
cd /opt/homebrain/server
sudo cp .env.example .env && sudo chmod 600 .env    # fill in HB_DB_PASSWORD, HB_API_BIND, Authentik values
sudo mkdir -p /srv/homebrain/{postgres,files,backups}
```

## 3. Authentik
In Authentik (the auth server), create:
1. **Provider `homebrain-app`** (OAuth2/OpenID, *public* client, authorization code + PKCE),
   redirect URI `io.github.cstone1983.homebrain:/oauth2redirect`, signing key set (RS256), scopes
   `openid profile email offline_access`. Application **Home Brain**, bound to Chris only.
2. **Provider `homebrain-machines`** (OAuth2/OpenID, confidential), signing key set. Application
   **Home Brain (machines)**. Machine-to-machine: service accounts sign in with the
   `client_credentials` grant, their username and an app-password token.
3. **Service accounts** `hb-claude`, `hb-review`, `hb-n8n`, each with an app-password token,
   each bound to the machines application.
4. In `server/.env`: `HOMEBRAIN_OIDC_ISSUERS` lists both providers' issuer URLs and
   `HOMEBRAIN_OIDC_AUDIENCES` both client ids.

## 4. Start it
```sh
cd /opt/homebrain/server
sudo docker compose up -d --build
curl -s http://127.0.0.1:8080/health
```

## 5. The homebrain CLI for Claude
```sh
sudo /opt/homebrain/server/deploy/install-cli.sh
sudo nano /etc/homebrain/cli.env        # token URL, machines client id, hb-claude app password
sudo -u homebrain homebrain whoami
```
For the nightly review job, a second file `/etc/homebrain/review.env` with `hb-review`, used via
`HOMEBRAIN_CLI_ENV=/etc/homebrain/review.env`.

Server Agent Hub rule: allow `homebrain <action>` (the actions listed by `homebrain help`) run as
the `homebrain` user, nothing else.

## 6. Backups
```sh
sudo install -m 600 /dev/null /etc/homebrain/backup.pass && openssl rand -hex 32 | sudo tee /etc/homebrain/backup.pass >/dev/null
sudo cp /opt/homebrain/server/deploy/homebrain-backup.{service,timer} /etc/systemd/system/
sudo systemctl daemon-reload && sudo systemctl enable --now homebrain-backup.timer
sudo systemctl start homebrain-backup.service    # first run now
```
Keep a copy of the passphrase off the VM. Then test one restore into a scratch database.

## 7. Cloudflare tunnel
Add a public hostname on the existing tunnel pointing at `http://<VM address>:8080`. No Cloudflare
Access policy in front of the API (the app and n8n can't do a browser login); the API checks
Authentik tokens itself.

## 8. Seed data
Put the private seed file on the VM (not in this repo) and load it:
`sudo -u homebrain homebrain import < /var/lib/homebrain/seed.json`.
