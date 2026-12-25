#!/usr/bin/env bash
# Signs in on your own machine and prints the access token, which works for 10 minutes. Reads the code from the log.
# Usage: scripts/sign-in.sh [phone]     Without a phone number, signs in as the first admin
set -euo pipefail
cd "$(dirname "$0")/.."
api="${API_URL:-http://localhost:8080}" phone="${1:-+915550100001}" log=.run/identity-service.log
post() { curl -sS -X POST "$api$1" -H 'Content-Type: application/json' -d "$2"; }
field() { python3 -c 'import json, sys; print(json.load(sys.stdin).get(sys.argv[1]) or "")' "$1"; }

reply="$(post /v1/auth/otp "{\"phone\": \"$phone\"}")"
challenge="$(field challengeId <<< "$reply")"
[ -n "$challenge" ] || { echo "No code was sent: $reply" >&2; exit 1; }
sleep 1
code="$(grep -F -- "$phone: {code=" "$log" | tail -1 | sed 's/.*{code=\([0-9]*\)}.*/\1/')" || true
[ -n "$code" ] || { echo "No code in $log. Has $phone been added?" >&2; exit 1; }
reply="$(post /v1/auth/token "{\"challengeId\": \"$challenge\", \"code\": \"$code\", \"deviceName\": \"Test\"}")"
token="$(field accessToken <<< "$reply")"
[ -n "$token" ] || { echo "Could not sign in: $reply" >&2; exit 1; }
echo "$token"
