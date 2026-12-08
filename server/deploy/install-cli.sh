#!/usr/bin/env bash
# Installs the homebrain CLI for the Server Agent Hub: a dedicated `homebrain` system user (no
# shell, no Docker group), /usr/local/bin/homebrain, and /etc/homebrain/cli.env readable only by
# that user. Fill in cli.env afterwards (docs/setup.md). Run as root from the repo checkout.
set -euo pipefail
here=$(cd "$(dirname "$0")/.." && pwd)
id homebrain >/dev/null 2>&1 || useradd --system --create-home --home-dir /var/lib/homebrain --shell /usr/sbin/nologin homebrain
install -m 0755 "$here/cli/homebrain" /usr/local/bin/homebrain
install -d -m 0750 -o root -g homebrain /etc/homebrain
if [ ! -f /etc/homebrain/cli.env ]; then
  install -m 0640 -o root -g homebrain /dev/null /etc/homebrain/cli.env
  cat > /etc/homebrain/cli.env <<'ENV'
HOMEBRAIN_API_URL=http://127.0.0.1:8080
HOMEBRAIN_TOKEN_URL=
HOMEBRAIN_CLIENT_ID=
HOMEBRAIN_USERNAME=hb-claude
HOMEBRAIN_APP_PASSWORD=
ENV
fi
echo "installed; now fill in /etc/homebrain/cli.env"
