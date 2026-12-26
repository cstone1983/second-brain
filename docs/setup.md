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
1. **Provider `homebrain-app`** (OAuth2/OpenID, *public* client, grant types authorization code
   and refresh token, PKCE), redirect URI `io.github.cstone1983.homebrain:/oauth2redirect`,
   signing key set (RS256), scopes `openid profile email offline_access`. Application
   **Home Brain**, bound to Chris only.
2. **Provider `homebrain-machines`** (OAuth2/OpenID, confidential, grant type client credentials
   only), signing key set, scopes `openid profile`. Application **Home Brain (machines)**, with an
   expression policy that lets in only the Home Brain service accounts.
3. **Claude's accounts `hb-claude` and `hb-review` use keys, not passwords.** On the VM,
   `sudo server/deploy/machine-key.sh hb-claude` (and again for `hb-review`) makes a private key in
   `/etc/homebrain/` and prints only the public half. Each public key goes into its own OAuth
   source (no login URLs, just the JWKS) whose user mapping names that one account, and both
   sources are listed under the machines provider's federated sources. The private keys never
   leave the VM, so no secret is copied anywhere.
   Autopilot's account `hb-autopilot` is set up the same way, with its key made on Autopilot's own VM.
4. **n8n's account `hb-n8n`** is a service account with an app-password token, made in Authentik.
   Copy the token from Authentik's admin pages straight into n8n's credential.
5. In `server/.env`: `HOMEBRAIN_OIDC_ISSUERS` lists both providers' issuer URLs and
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
sudo nano /etc/homebrain/cli.env        # token URL, machines client id, HOMEBRAIN_KEY_FILE and HOMEBRAIN_KEY_ID
sudo -u homebrain homebrain whoami
```
For the nightly review job, a second file `/etc/homebrain/review.env` with `hb-review` and its key, used via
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
Authentik tokens itself. Clients must send their own User-Agent: Cloudflare's browser check refuses
Python's default one (error 1010). The CLI and the app do.

## 7a. Let phones find it
Set `HOMEBRAIN_PUBLIC_URL` in `.env` to the tunnel address, then `docker compose up -d`. The
`announce` service then tells phones on the local network where Home Brain is (mDNS service
`_homebrain._tcp`), and the app's **Find on my network** sets itself up from it. For that:
- allow UDP 5353 in on the VM's firewall;
- if the phones are on another VLAN than the VM, turn on the router's mDNS relay between them
  (UniFi: Settings > Networks > Multicast DNS, for both networks).

Without the network (away from home, or a router that won't relay), open
`https://<public address>/setup` on a computer and scan its QR code with the phone, or type the
public address into the app. The app reads the rest from `/discovery`.

## 8. Seed data
Put the private seed file on the VM (not in this repo) and load it:
`sudo -u homebrain homebrain import < /var/lib/homebrain/seed.json`.

## 9. n8n reminders and notify
Import the workflows in `n8n/` and follow `n8n/README.md`: fill in each Settings node, make the
"Home Brain hb-n8n" Custom Auth credential with the account's token, run each once by hand, then
switch them on. For `homebrain notify`, set `HOMEBRAIN_NOTIFY_SECRET` and `HOMEBRAIN_NOTIFY_WEBHOOK`
in `server/.env`.
