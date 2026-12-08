#!/usr/bin/env bash
# Nightly encrypted dump of the Home Brain database onto the data disk, so the VM's PBS backup
# carries it off the box. Files under $HB_DATA_DIR/files are already on that disk.
#   Passphrase: /etc/homebrain/backup.pass (root only, chmod 600). Keep a copy off the VM.
#   Restore:    gpg -d homebrain-YYYYmmdd-HHMM.sql.gz.gpg | gunzip | docker compose exec -T db psql -U homebrain homebrain
set -euo pipefail
cd "$(dirname "$0")/.."
DATA_DIR=$(sed -n 's/^HB_DATA_DIR=//p' .env | tail -1); DATA_DIR=${DATA_DIR:-/srv/homebrain}
OUT="$DATA_DIR/backups"
PASS=/etc/homebrain/backup.pass
KEEP_DAYS=${KEEP_DAYS:-14}
[ -r "$PASS" ] || { echo "missing $PASS" >&2; exit 1; }
mkdir -p "$OUT"; chmod 700 "$OUT"
f="$OUT/homebrain-$(date +%Y%m%d-%H%M).sql.gz.gpg"
docker compose exec -T db pg_dump -U homebrain --clean --if-exists homebrain \
  | gzip -9 \
  | gpg --batch --yes --pinentry-mode loopback --passphrase-file "$PASS" --symmetric --cipher-algo AES256 -o "$f"
[ -s "$f" ] || { echo "backup is empty" >&2; exit 1; }
find "$OUT" -name 'homebrain-*.sql.gz.gpg' -mtime +"$KEEP_DAYS" -delete
echo "wrote $f ($(du -h "$f" | cut -f1))"
