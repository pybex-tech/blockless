#!/usr/bin/env bash
# Stops only the processes that run-local.sh started.
cd "$(dirname "$0")/.."
for file in .run/*.pid; do
  [ -f "$file" ] || continue
  pid="$(cat "$file")"
  if ps -p "$pid" -o command= | grep -q -- '-SNAPSHOT.jar'; then kill "$pid"; fi
  rm "$file"
done
