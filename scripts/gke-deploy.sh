#!/usr/bin/env bash
# Builds all 8 service images, pushes them to Artifact Registry, and applies
# the full stack to a GKE cluster via k8s/overlays/gke (same manifests as
# the local kind rehearsal, replicas: 2, images from a real registry).
#
# Minimal by design: assumes the cluster, Artifact Registry repo, and
# kubectl context already exist (see docs/GKE.md for the exact gcloud
# commands) and that Secrets use the same dev-only values as the local
# stack (see SECURITY.md) -- this targets the $5/month spot-node demo
# cluster docs/GKE.md walks through, not a hardened production environment.
#
# Required env vars: GCP_PROJECT_ID
# Optional env vars: AR_REGION (default us-central1), AR_REPO (default
#   credit-card), TAG (default: current git short SHA)
#
# Prerequisites: gcloud (authenticated, kubectl context pointing at the
# target cluster -- `gcloud container clusters get-credentials`), docker,
# envsubst (gettext), a JDK (via ./gradlew).
#
# Usage: GCP_PROJECT_ID=my-project scripts/gke-deploy.sh
# Scale the cluster up/down for a demo: scripts/demo-up.sh / demo-down.sh

set -euo pipefail
IFS=$'\n\t'

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NAMESPACE="credit-card"
SERVICES=(transaction-service authorization-service fraud-detection-service notification-service settlement-service reporting-service booking-service api-gateway)

RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
BOLD='\033[1m'
NC='\033[0m'

info() { echo -e "${YELLOW}[INFO]${NC} $1"; }
pass() { echo -e "${GREEN}[OK]${NC} $1"; }
fail() { echo -e "${RED}[FAIL]${NC} $1"; exit 1; }

# ── Prerequisites ─────────────────────────────────────────────────────────────
for cmd in gcloud kubectl docker envsubst; do
  command -v "$cmd" &>/dev/null || fail "Missing prerequisite: $cmd"
done
: "${GCP_PROJECT_ID:?Set GCP_PROJECT_ID to your GCP project (see docs/GKE.md)}"
AR_REGION="${AR_REGION:-us-central1}"
AR_REPO="${AR_REPO:-credit-card}"
TAG="${TAG:-$(git -C "${REPO_ROOT}" rev-parse --short HEAD)}"
REGISTRY="${AR_REGION}-docker.pkg.dev/${GCP_PROJECT_ID}/${AR_REPO}"

info "Target: ${REGISTRY} (tag ${TAG}), namespace ${NAMESPACE}"

# ── Secrets (never committed, no fallbacks) ───────────────────────────────────
# scripts/k8s-secrets.sh builds every Secret from your local .env (and the Mastercard
# .p12, if configured) and stops loudly if something is missing.
"${REPO_ROOT}/scripts/k8s-secrets.sh"
pass "Secrets applied"

# ── Build jars (bootJar only, same as scripts/k8s-up.sh) ──────────────────────
info "Building service jars (./gradlew bootJar)"
cd "${REPO_ROOT}"
./gradlew bootJar --console=plain

# ── Build + push each image to Artifact Registry ──────────────────────────────
gcloud auth configure-docker "${AR_REGION}-docker.pkg.dev" --quiet
for svc in "${SERVICES[@]}"; do
  info "Building and pushing ${REGISTRY}/${svc}:${TAG}"
  docker build --platform linux/amd64 -q -f "services/${svc}/Dockerfile" -t "${REGISTRY}/${svc}:${TAG}" . >/dev/null
  docker push -q "${REGISTRY}/${svc}:${TAG}" >/dev/null
done
pass "All 8 images built and pushed"

# ── Namespace ──────────────────────────────────────────────────────────────────
kubectl apply -f "${REPO_ROOT}/k8s/namespace.yaml"


# ── Infra, then wait for it ────────────────────────────────────────────────────
info "Applying infra manifests"
kubectl apply -f "${REPO_ROOT}/k8s/infra/"
info "Waiting for infra pods to be Ready"
kubectl wait --for=condition=ready pod -l tier=infra -n "${NAMESPACE}" --timeout=240s
pass "Infra Ready"

# ── App services, via the gke overlay (replicas: 2, images from Artifact
#    Registry) ─────────────────────────────────────────────────────────────
info "Rendering k8s/overlays/gke/kustomization.yaml from its template"
GCP_PROJECT_ID="${GCP_PROJECT_ID}" AR_REGION="${AR_REGION}" AR_REPO="${AR_REPO}" TAG="${TAG}" \
  envsubst < "${REPO_ROOT}/k8s/overlays/gke/kustomization.yaml.tmpl" \
  > "${REPO_ROOT}/k8s/overlays/gke/kustomization.yaml"

info "Applying service manifests (k8s/overlays/gke)"
kubectl apply -k "${REPO_ROOT}/k8s/overlays/gke"

info "Waiting for every pod in namespace '${NAMESPACE}' to be Ready (this can take a few minutes)"
kubectl wait --for=condition=ready pod --all -n "${NAMESPACE}" --timeout=900s
pass "All pods Ready"

echo ""
echo -e "${BOLD}Stack is up on GKE.${NC} kubectl get pods -n ${NAMESPACE}"
echo ""
echo "Scale the node pool down between demos: ./scripts/demo-down.sh"
echo "Scale it back up: ./scripts/demo-up.sh"
