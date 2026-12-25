#!/usr/bin/env bash
# Saves each running service's API description to contracts/openapi.
set -euo pipefail
cd "$(dirname "$0")/.."
for entry in identity-service:8081 people-service:8082 work-service:8083 updates-service:8084 media-service:8085 notification-service:8086 dashboard-service:8087 location-service:8088 calendar-service:8089; do
  curl -sf "http://localhost:${entry#*:}/v3/api-docs.yaml" -o "contracts/openapi/${entry%:*}.yaml"
  echo "Saved contracts/openapi/${entry%:*}.yaml"
done
