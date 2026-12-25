#!/usr/bin/env bash
# Connects the outbox of each service to Kafka. Safe to run again.
# Start the services once first, because they create the Kafka topics.
set -euo pipefail
cd "$(dirname "$0")/../deploy/helm/daily-updates"
scripts/register.sh "${CONNECT_URL:-http://localhost:18083}" connectors
