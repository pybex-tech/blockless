#!/usr/bin/env bash
# Tells Debezium to publish each service's outbox, and waits until every connector runs. Safe to run again.
# Usage: register.sh <Kafka Connect URL> <folder with the connector files>
set -euo pipefail
connect="$1" folder="$2"

until curl -sf -o /dev/null "$connect/connectors"; do echo "Waiting for Kafka Connect"; sleep 3; done
for file in "$folder"/*.json; do
  name="$(basename "$file" .json)"
  curl -sS --fail-with-body --retry 10 --retry-all-errors --retry-delay 3 -o /dev/null \
    -X PUT -H 'Content-Type: application/json' --data "@$file" "$connect/connectors/$name/config"
  echo "Registered $name"
done

# A connector stops if the service hasn't created its Kafka topic yet, so start those again for up to 5 minutes
for _ in $(seq 60); do
  waiting=""
  for file in "$folder"/*.json; do
    name="$(basename "$file" .json)"
    status="$(curl -sf "$connect/connectors/$name/status" || true)"
    case "$status" in
      *'"state":"FAILED"'*)
        curl -s -o /dev/null -X POST "$connect/connectors/$name/restart?includeTasks=true&onlyFailed=true" || true
        waiting="$waiting $name" ;;
      *'"tasks":[{"id":0,"state":"RUNNING"'*) ;;
      *) waiting="$waiting $name" ;;
    esac
  done
  [ -z "$waiting" ] && echo "All connectors are running" && exit 0
  sleep 5
done
echo "Not running:$waiting" >&2
for name in $waiting; do curl -s "$connect/connectors/$name/status" >&2; echo >&2; done
exit 1
