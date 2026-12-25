#!/usr/bin/env bash
# Checks the files under deploy/ without touching any cloud account. Needs helm, terraform and Docker.
set -euo pipefail
cd "$(dirname "$0")/.."

echo "Scripts"
bash -n scripts/*.sh deploy/*.sh deploy/helm/*/scripts/*.sh

echo "Dockerfiles"
for file in Dockerfile deploy/connect/Dockerfile; do
  docker run --rm -i hadolint/hadolint:v2.14.0-alpine hadolint - < "$file"
done

echo "Helm charts"
made="$(mktemp -d)"
trap 'rm -rf "$made"' EXIT
for environment in staging production; do
  helm template platform deploy/helm/platform --set environment="$environment",repository=git@github.com:o/r.git,apiHost=api.example.com \
    --set aws.region=ap-south-1,aws.registry=registry,aws.certificateArn=arn,aws.alertTopicArn=arn,aws.secretsPrefix=daily-updates/test \
    > "$made/platform-$environment.yaml"
  helm template daily-updates deploy/helm/daily-updates -f "deploy/environments/$environment.yaml" \
    --set image.registry=registry,image.tag=test,ingress.host=api.example.com,secrets.aws.prefix=daily-updates/test \
    > "$made/daily-updates-$environment.yaml"
done
# Kinds that Kubernetes itself doesn't have, such as ExternalSecret, are skipped
cat "$made"/*.yaml | docker run --rm -i ghcr.io/yannh/kubeconform:v0.8.0 -strict -summary -ignore-missing-schemas -kubernetes-version 1.36.0

echo "Alerts"
tar -C deploy/helm/daily-updates -cf - alerts.yaml alerts_test.yaml |
  docker run --rm -i --entrypoint sh prom/prometheus:v3.17.0 -c 'cd /tmp && tar -xf - && promtool test rules alerts_test.yaml'

echo "Terraform"
terraform fmt -check -recursive deploy/terraform
for folder in shared environment; do
  terraform -chdir="deploy/terraform/$folder" init -backend=false -input=false > /dev/null
  terraform -chdir="deploy/terraform/$folder" validate
done
terraform -chdir=deploy/terraform/environment test
echo "All good"
