#!/usr/bin/env bash
# Builds and starts all the services on this machine. Logs go to .run/. Stop them with scripts/stop-local.sh
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .run
[ -x scripts/stop-local.sh ] && scripts/stop-local.sh
[ "${SKIP_BUILD:-}" ] || ./mvnw -q -T1C -DskipTests package
for service in identity-service people-service work-service updates-service media-service notification-service dashboard-service location-service calendar-service api-gateway; do
  java -Xmx256m -jar "services/$service/target/$service-0.1.0-SNAPSHOT.jar" --spring.profiles.active=local > ".run/$service.log" 2>&1 &
  echo $! > ".run/$service.pid"
done
for entry in identity-service:8081 people-service:8082 work-service:8083 updates-service:8084 media-service:8085 notification-service:8086 dashboard-service:8087 location-service:8088 calendar-service:8089 api-gateway:8080; do
  service="${entry%:*}" port="${entry#*:}"
  for _ in $(seq 120); do
    curl -sf "http://localhost:$port/actuator/health/readiness" > /dev/null && continue 2
    kill -0 "$(cat ".run/$service.pid")" 2> /dev/null || break # it has stopped, so don't keep waiting
    sleep 0.5
  done
  echo "$service did not start. The end of its log:" >&2
  tail -20 ".run/$service.log" >&2
  exit 1
done
echo "Ready at http://localhost:8080. The first admin's phone number is +915550100001"
