#!/usr/bin/env bash
# Makes a sign-in key for a Home Brain service account on this VM and prints only its PUBLIC half
# as a JWK, ready for Authentik (an OAuth source's JWKS). The private key stays here, readable by
# root and the homebrain user only, and is never printed.
#   sudo server/deploy/machine-key.sh hb-claude
set -euo pipefail
name=${1:?usage: machine-key.sh <service-account name, e.g. hb-claude>}
case "$name" in *[!a-z0-9-]*) echo "name: lower-case letters, digits and - only" >&2; exit 2;; esac
key=/etc/homebrain/$name.key
if [ ! -s "$key" ]; then
  install -m 0640 -o root -g homebrain /dev/null "$key"
  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out "$key" 2>/dev/null
  chown root:homebrain "$key"; chmod 0640 "$key"
fi
mod=$(openssl rsa -in "$key" -noout -modulus 2>/dev/null | cut -d= -f2)
python3 - "$name" "$mod" <<'PY'
import base64, hashlib, json, sys
name, mod = sys.argv[1], sys.argv[2]
n = bytes.fromhex(mod)
b64 = lambda b: base64.urlsafe_b64encode(b).rstrip(b"=").decode()
kid = name + "-" + hashlib.sha256(n).hexdigest()[:16]
print(json.dumps({"kty": "RSA", "use": "sig", "alg": "RS256", "kid": kid, "n": b64(n), "e": "AQAB"}))
PY
