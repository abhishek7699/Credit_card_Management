#!/usr/bin/env bash
# Creates every Secret (and the auth-mock script ConfigMap) the stack needs in the
# CURRENT kubectl context's `credit-card` namespace. Used by scripts/k8s-up.sh (kind)
# and scripts/gke-deploy.sh (GKE); run it by hand to rotate a secret:
#
#   ./scripts/k8s-secrets.sh
#
# Values come from your local .env (git-ignored) and, for Mastercard, the .p12 that
# MASTERCARD_DEV_KEY_PATH points at (e.g. in ~/.mastercard). Nothing is committed, and
# there is NO fallback: .env.example is never read, and a missing or placeholder
# value stops the script before anything is applied.
#
# Required in .env:  DB_USERNAME, DB_PASSWORD (may be empty on the --insecure
#   CockroachDB, but must be set), VAULT_DEV_ROOT_TOKEN, DEMO_FRONT_DESK_PASSWORD,
#   DEMO_HOUSEKEEPING_PASSWORD, DEMO_MERCHANT_PASSWORD, DEMO_ADMIN_PASSWORD.
# Optional (all four together, or none): MASTERCARD_DEV_CONSUMER_KEY,
#   MASTERCARD_DEV_KEY_PATH, MASTERCARD_DEV_KEY_ALIAS, MASTERCARD_DEV_KEYSTORE_PASSWORD.
#   With none, mastercard-secrets is NOT created and real card validation stays off.

set -euo pipefail
IFS=$'\n\t'

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
NAMESPACE="credit-card"

# .env lives in the main checkout, not in git worktrees; ENV_FILE overrides the location.
ENV_FILE="${ENV_FILE:-${REPO_ROOT}/.env}"
[[ -f "${ENV_FILE}" ]] || { echo "[FAIL] ${ENV_FILE} not found. Create it (see .env.example for the variable names); .env.example is never used as a fallback." >&2; exit 1; }
set -a
# shellcheck disable=SC1090
source "${ENV_FILE}"
set +a

# ── Validate everything before touching the cluster ──────────────────────────
join() { local IFS=", "; echo "$*"; }
missing=()
for v in DB_USERNAME VAULT_DEV_ROOT_TOKEN \
         DEMO_FRONT_DESK_PASSWORD DEMO_HOUSEKEEPING_PASSWORD DEMO_MERCHANT_PASSWORD DEMO_ADMIN_PASSWORD; do
  [[ -n "${!v:-}" ]] || missing+=("$v")
done
# DB_PASSWORD is legitimately empty against the insecure CockroachDB; it just has to be declared.
[[ -n "${DB_PASSWORD+set}" ]] || missing+=("DB_PASSWORD (set it, even if empty)")
if [[ ${#missing[@]} -gt 0 ]]; then
  echo "[FAIL] Missing in ${ENV_FILE}: $(join "${missing[@]}")" >&2
  exit 1
fi
for v in DEMO_FRONT_DESK_PASSWORD DEMO_HOUSEKEEPING_PASSWORD DEMO_MERCHANT_PASSWORD DEMO_ADMIN_PASSWORD; do
  if [[ "${!v}" == change-me* ]]; then
    echo "[FAIL] ${v} is still the .env.example placeholder; pick a real value in ${ENV_FILE}." >&2
    exit 1
  fi
done

# Mastercard: all four or none. Partly set is a mistake, so fail rather than guess.
mc_vars=(MASTERCARD_DEV_CONSUMER_KEY MASTERCARD_DEV_KEY_PATH MASTERCARD_DEV_KEY_ALIAS MASTERCARD_DEV_KEYSTORE_PASSWORD)
mc_set=()
mc_unset=()
for v in "${mc_vars[@]}"; do
  if [[ -n "${!v:-}" ]]; then mc_set+=("$v"); else mc_unset+=("$v"); fi
done
if [[ ${#mc_set[@]} -gt 0 && ${#mc_unset[@]} -gt 0 ]]; then
  echo "[FAIL] Mastercard is partly configured. Set also: $(join "${mc_unset[@]}") (or unset: $(join "${mc_set[@]}"))." >&2
  exit 1
fi
if [[ ${#mc_set[@]} -gt 0 && ! -f "${MASTERCARD_DEV_KEY_PATH}" ]]; then
  echo "[FAIL] MASTERCARD_DEV_KEY_PATH does not point to a file." >&2
  exit 1
fi

command -v kubectl >/dev/null || { echo "[FAIL] Missing prerequisite: kubectl" >&2; exit 1; }
echo "[INFO] Creating Secrets in namespace '${NAMESPACE}', context: $(kubectl config current-context)"
kubectl apply -f "${REPO_ROOT}/k8s/namespace.yaml" >/dev/null

# apply() = create --dry-run | apply, so re-running updates in place.
apply() { kubectl create "$@" -n "${NAMESPACE}" --dry-run=client -o yaml | kubectl apply -f - >/dev/null; }

DB_URL="jdbc:postgresql://cockroachdb:26257/defaultdb?sslmode=disable&currentSchema="

apply secret generic vault-secrets \
  --from-literal=VAULT_DEV_ROOT_TOKEN="${VAULT_DEV_ROOT_TOKEN}"

apply secret generic transaction-service-secrets \
  --from-literal=datasource-url="${DB_URL}transaction_service" \
  --from-literal=datasource-username="${DB_USERNAME}" \
  --from-literal=datasource-password="${DB_PASSWORD}" \
  --from-literal=kafka-bootstrap-servers="kafka:9092" \
  --from-literal=vault-addr="http://vault:8200" \
  --from-literal=vault-host="vault" \
  --from-literal=vault-port="8200" \
  --from-literal=vault-scheme="http" \
  --from-literal=vault-token="${VAULT_DEV_ROOT_TOKEN}"

for svc in authorization-service fraud-detection-service notification-service settlement-service; do
  apply secret generic "${svc}-secrets" \
    --from-literal=SPRING_DATASOURCE_URL="${DB_URL}${svc//-/_}" \
    --from-literal=SPRING_DATASOURCE_USERNAME="${DB_USERNAME}" \
    --from-literal=SPRING_DATASOURCE_PASSWORD="${DB_PASSWORD}" \
    --from-literal=SPRING_KAFKA_BOOTSTRAP_SERVERS="kafka:9092"
done

# booking-service: its own schema; it checks the staff JWT itself against the auth mock's JWKS.
apply secret generic booking-service-secrets \
  --from-literal=SPRING_DATASOURCE_URL="${DB_URL}booking_service" \
  --from-literal=SPRING_DATASOURCE_USERNAME="${DB_USERNAME}" \
  --from-literal=SPRING_DATASOURCE_PASSWORD="${DB_PASSWORD}" \
  --from-literal=SPRING_KAFKA_BOOTSTRAP_SERVERS="kafka:9092"

# reporting-service reads settlement-service's schema (no Flyway of its own). Its admin dashboard reads
# booking tables through the read-only reporting_ro user that booking-service's V17 migration creates
# (SELECT on four tables, nothing else). The cluster is --insecure, so that user has no password.
apply secret generic reporting-service-secrets \
  --from-literal=SPRING_DATASOURCE_URL="${DB_URL}settlement_service" \
  --from-literal=SPRING_DATASOURCE_USERNAME="${DB_USERNAME}" \
  --from-literal=SPRING_DATASOURCE_PASSWORD="${DB_PASSWORD}" \
  --from-literal=REPORTING_BOOKING_DB_URL="${DB_URL}booking_service" \
  --from-literal=REPORTING_BOOKING_DB_USERNAME="reporting_ro"

apply secret generic api-gateway-secrets \
  --from-literal=REDIS_HOST="redis" \
  --from-literal=REDIS_PORT="6379" \
  --from-literal=AUTH_SERVICE_JWKS_URI="http://auth-mock:9000/.well-known/jwks.json" \
  --from-literal=TRANSACTION_SERVICE_GRPC_ADDRESS="static://transaction-service:9090" \
  --from-literal=REPORTING_SERVICE_URL="http://reporting-service:8086" \
  --from-literal=BOOKING_SERVICE_URL="http://booking-service:8080"

# Auth mock: the demo login passwords. k8s/infra/auth-mock.yaml has no defaults for these, and the
# mock itself refuses to start without them. The script it runs is the same scripts/dev-auth-mock.py
# docker-compose uses, mounted from a ConfigMap so there is one copy.
apply secret generic auth-mock-secrets \
  --from-literal=DEMO_FRONT_DESK_PASSWORD="${DEMO_FRONT_DESK_PASSWORD}" \
  --from-literal=DEMO_HOUSEKEEPING_PASSWORD="${DEMO_HOUSEKEEPING_PASSWORD}" \
  --from-literal=DEMO_MERCHANT_PASSWORD="${DEMO_MERCHANT_PASSWORD}" \
  --from-literal=DEMO_ADMIN_PASSWORD="${DEMO_ADMIN_PASSWORD}"
apply configmap auth-mock-script \
  --from-file=dev-auth-mock.py="${REPO_ROOT}/scripts/dev-auth-mock.py"

# Mastercard Account Validation (sandbox): the .p12 and its credentials, all in one Secret that
# transaction-service mounts read-only. The Secret's presence is the on/off switch: transaction-service
# reads `spring-profiles-active` from it, and without the Secret that variable is unset (switch off).
if [[ ${#mc_set[@]} -gt 0 ]]; then
  apply secret generic mastercard-secrets \
    --from-file=dev.p12="${MASTERCARD_DEV_KEY_PATH}" \
    --from-literal=consumer-key="${MASTERCARD_DEV_CONSUMER_KEY}" \
    --from-literal=key-alias="${MASTERCARD_DEV_KEY_ALIAS}" \
    --from-literal=keystore-password="${MASTERCARD_DEV_KEYSTORE_PASSWORD}" \
    --from-literal=spring-profiles-active="dev"
  echo "[OK] mastercard-secrets created: real Mastercard sandbox validation is ON for transaction-service."
else
  # Delete a stale one so "no Mastercard vars" really means off.
  kubectl delete secret mastercard-secrets -n "${NAMESPACE}" --ignore-not-found >/dev/null
  echo "[INFO] No MASTERCARD_DEV_* in ${ENV_FILE}: mastercard-secrets not created, Mastercard validation stays OFF."
fi

echo "[OK] Secrets applied."
