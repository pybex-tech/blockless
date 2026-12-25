#!/usr/bin/env bash
# Installs Argo CD in a new cluster and tells it what to install. Safe to run again, for example after "terraform apply".
# Usage: deploy/bootstrap.sh staging|production
#   GIT_REPOSITORY  the repository Argo CD reads. If not set, the address of this folder's "origin"
#   GIT_DEPLOY_KEY  a file with a read-only deploy key, if the repository is private. Needed only the first time
set -euo pipefail
cd "$(dirname "$0")"
environment="${1:?Say which environment: staging or production}"
argocd_chart=10.20.14

platform="$(terraform -chdir=terraform/environment output -json platform)"
value() { jq -er "$1" <<< "$platform"; }
if [ "$(value .environment)" != "$environment" ]; then
  echo "Terraform is set to $(value .environment). Run \"terraform init -reconfigure\" for $environment first (see README.md)" >&2
  exit 1
fi
repository="${GIT_REPOSITORY:-$(git remote get-url origin)}"

# A separate file, so this doesn't change which cluster your other tools use
KUBECONFIG="$(mktemp)"
export KUBECONFIG
trap 'rm -f "$KUBECONFIG"' EXIT
aws eks update-kubeconfig --region "$(value .aws.region)" --name "$(value .cluster)" > /dev/null
echo "Setting up $(value .cluster) from $repository"

helm upgrade --install argocd argo-cd --repo https://argoproj.github.io/argo-helm --version "$argocd_chart" \
  --set dex.enabled=false --set notifications.enabled=false --set applicationSet.replicas=0 \
  --namespace argocd --create-namespace --wait --timeout 10m > /dev/null

if [ -n "${GIT_DEPLOY_KEY:-}" ]; then
  kubectl create secret generic repository --namespace argocd --dry-run=client -o json \
    --from-literal=type=git --from-literal=url="$repository" --from-file=sshPrivateKey="$GIT_DEPLOY_KEY" |
    jq '.metadata.labels = {"argocd.argoproj.io/secret-type": "repository"}' | kubectl apply -f - > /dev/null
fi

jq -n --argjson platform "$platform" --arg repository "$repository" '{
  apiVersion: "argoproj.io/v1alpha1", kind: "Application",
  metadata: {name: "platform", namespace: "argocd"},
  spec: {
    project: "default",
    destination: {server: "https://kubernetes.default.svc", namespace: "argocd"},
    source: {
      repoURL: $repository, targetRevision: $platform.environment, path: "deploy/helm/platform",
      helm: {valuesObject: ($platform | del(.cluster) + {repository: $repository})}
    },
    syncPolicy: {automated: {prune: true, selfHeal: true}}
  }
}' | kubectl apply -f -
echo "Argo CD is now installing everything. README.md shows how to watch it."
