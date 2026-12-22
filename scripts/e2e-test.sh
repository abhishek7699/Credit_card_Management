#!/usr/bin/env bash
# End-to-end integration test for the Credit Card Payment Gateway.
# Prerequisites: docker, docker compose v2, grpcurl, curl, python3, openssl

set -euo pipefail
IFS=$'\n\t'

# ── Ports ─────────────────────────────────────────────────────────────────────
GW_PORT=8087
GW_MGMT=8088
TXN_GRPC=9090
TXN_MGMT=8081
AUTH_MGMT=8082
FRAUD_MGMT=8083
NOTIF_MGMT=8084
SETTLE_MGMT=8085
REPORT_PORT=8086
REPORT_MGMT=8091
BOOKING_MGMT=8092

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
COMPOSE_FILE="${REPO_ROOT}/docker-compose.yml"
PROTO_DIR="${REPO_ROOT}/proto"

# Load local dev env vars (same ones docker-compose.yml reads) if present —
# see .env.example. CI exports these directly as job env vars instead, so
# this is a no-op there.
if [[ -f "${REPO_ROOT}/.env" ]]; then
  set -a
  # shellcheck disable=SC1091
  source "${REPO_ROOT}/.env"
  set +a
fi

AUTH_CONTAINER="auth-service"
AUTH_MOCK_PORT=9000

# ── Target: docker compose (default) or a kind cluster brought up by
#    scripts/k8s-up.sh ─────────────────────────────────────────────────────────
TARGET="${E2E_TARGET:-compose}"
K8S_NAMESPACE="credit-card"
while [[ $# -gt 0 ]]; do
  case "$1" in
    --target)
      TARGET="$2"
      shift 2
      ;;
    --target=*)
      TARGET="${1#*=}"
      shift
      ;;
    *)
      shift
      ;;
  esac
done
if [[ "${TARGET}" != "compose" && "${TARGET}" != "kind" ]]; then
  echo "Unknown --target '${TARGET}' (expected 'compose' or 'kind')" >&2
  exit 1
fi

# kubectl port-forward PIDs (kind mode only) -- declared unconditionally so
# `set -u` doesn't choke on an empty array reference in compose mode.
PF_PIDS=()
AUTH_NETWORK="credit_card_default"   # adjust if compose project name differs

# ── Colour helpers ────────────────────────────────────────────────────────────
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
BOLD='\033[1m'
NC='\033[0m'

pass() { echo -e "${GREEN}[PASS]${NC} $1"; RESULTS+=("PASS  | $1"); }
fail() { echo -e "${RED}[FAIL]${NC} $1"; RESULTS+=("FAIL  | $1"); FAILED=1; }
info() { echo -e "${YELLOW}[INFO]${NC} $1"; }
skip() { echo -e "${YELLOW}[SKIP]${NC} $1"; RESULTS+=("SKIP  | $1"); }

RESULTS=()
FAILED=0

# ── Prerequisite check ────────────────────────────────────────────────────────
check_prereqs() {
  local missing=()
  for cmd in docker grpcurl curl python3 openssl; do
    command -v "$cmd" &>/dev/null || missing+=("$cmd")
  done
  if [[ ${#missing[@]} -gt 0 ]]; then
    echo -e "${RED}Missing prerequisites: ${missing[*]}${NC}"
    exit 1
  fi
  # grpcurl version sanity
  grpcurl -version 2>&1 | head -1 || true
}

# ── kubectl port-forward helpers (kind mode only) ─────────────────────────────
# Forwards the exact same host ports docker-compose already maps, so every
# later step that just curls localhost:<port> needs no further changes.
start_port_forward() {
  local svc=$1; shift
  kubectl port-forward -n "${K8S_NAMESPACE}" "svc/${svc}" "$@" >/dev/null 2>&1 &
  PF_PIDS+=($!)
  # disown: without this, bash's own job-control notifications (not the
  # port-forward process's redirected stdout/stderr -- this is the shell
  # itself reporting job state) print a "[1]+  Terminated: 15  kubectl
  # port-forward ..." line to the terminal every time one of these gets
  # killed below or in cleanup(), even though the kill is always expected.
  disown "$!" 2>/dev/null || true
}

start_port_forwards() {
  info "Starting kubectl port-forward for every service (--target kind)"
  start_port_forward api-gateway "${GW_PORT}:8080" "${GW_MGMT}:8090"
  start_port_forward transaction-service "${TXN_MGMT}:8081"
  start_port_forward authorization-service "${AUTH_MGMT}:8082"
  start_port_forward fraud-detection-service "${FRAUD_MGMT}:8083"
  start_port_forward notification-service "${NOTIF_MGMT}:8084"
  start_port_forward settlement-service "${SETTLE_MGMT}:8085"
  start_port_forward reporting-service "${REPORT_PORT}:8086" "${REPORT_MGMT}:8091"
  start_port_forward booking-service "${BOOKING_MGMT}:8092"
  start_port_forward auth-mock "${AUTH_MOCK_PORT}:9000"
  start_port_forward vault "8200:8200"
  sleep 3
}

# Runs a cockroach SQL statement against the cluster's cockroachdb pod (kind)
# or the compose service (compose) -- same callers, same output shape either way.
run_cockroach_sql() {
  local sql="$1"
  if [[ "${TARGET}" == "kind" ]]; then
    kubectl exec -n "${K8S_NAMESPACE}" deploy/cockroachdb -- \
      cockroach sql --insecure --database=defaultdb -e "${sql}"
  else
    docker compose -f "${COMPOSE_FILE}" exec -T cockroachdb \
      cockroach sql --insecure --database=defaultdb -e "${sql}"
  fi
}

# ── Step 1: Start services ─────────────────────────────────────────────────────
step1_start_services() {
  if [[ "${TARGET}" == "kind" ]]; then
    info "Step 1 — target=kind: assuming scripts/k8s-up.sh already brought the cluster up"
    start_port_forwards
    pass "Step 1 — kubectl port-forwards started"
    return
  fi
  info "Step 1 — Starting all services via Docker Compose"
  cd "${REPO_ROOT}"
  # Dockerfiles copy services/*/build/libs/*.jar, so the jars must be current before
  # the images are built. --build alone would reuse a stale jar left by an older gradle run.
  info "Step 1 — Assembling jars (./gradlew assemble) so the images package current code"
  if ! ./gradlew --console=plain assemble > /dev/null; then
    fail "Step 1 — ./gradlew assemble failed; not building images from stale jars"
    return 1
  fi
  docker compose -f "${COMPOSE_FILE}" up -d --build 2>&1 | tail -5
  pass "Step 1 — Docker Compose services started"
}

# ── Step 2: Wait for health ───────────────────────────────────────────────────
wait_http() {
  local name=$1 url=$2 max=${3:-120} interval=3 elapsed=0
  info "Waiting for ${name} at ${url}"
  while true; do
    local code
    code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 3 "${url}" 2>/dev/null || true)
    [[ "$code" =~ ^(200|204)$ ]] && return 0
    elapsed=$((elapsed + interval))
    [[ $elapsed -ge $max ]] && return 1
    sleep "$interval"
  done
}

step2_health_checks() {
  info "Step 2 — Waiting for all services to be healthy"
  local ok=1

  wait_http "api-gateway"             "http://localhost:${GW_MGMT}/actuator/health"     180 || { fail "Step 2 — api-gateway unhealthy";             ok=0; }
  wait_http "transaction-service"     "http://localhost:${TXN_MGMT}/actuator/health"    180 || { fail "Step 2 — transaction-service unhealthy";      ok=0; }
  wait_http "fraud-detection-service" "http://localhost:${FRAUD_MGMT}/actuator/health"  180 || { fail "Step 2 — fraud-detection-service unhealthy";  ok=0; }
  wait_http "notification-service"    "http://localhost:${NOTIF_MGMT}/actuator/health"  180 || { fail "Step 2 — notification-service unhealthy";     ok=0; }
  wait_http "reporting-service"       "http://localhost:${REPORT_MGMT}/actuator/health" 180 || { fail "Step 2 — reporting-service unhealthy";        ok=0; }
  wait_http "settlement-service"      "http://localhost:${SETTLE_MGMT}/actuator/health" 180 || { fail "Step 2 — settlement-service unhealthy";       ok=0; }

  wait_http "booking-service" "http://localhost:${BOOKING_MGMT}/actuator/health" 180 || { fail "Step 2 — booking-service unhealthy"; ok=0; }

  [[ $ok -eq 1 ]] && pass "Step 2 — All services healthy"
}

# ── Card-account seed ─────────────────────────────────────────────────────────
# authorization-service authorizes by looking up card_accounts by the Vault card
# token. The transit key is convergent+derived, so encrypting the test PAN with
# the same context that transaction-service uses yields the exact token that will
# be on the event — seed a matching ACTIVE row with ample credit.
CARD_PAN="4111111111111111"
CARD_CONTEXT="credit-card-pan"

seed_card_account() {
  info "Seeding authorization_service.card_accounts for the e2e test card"

  local pan_b64 ctx_b64 ciphertext
  pan_b64=$(printf '%s' "${CARD_PAN}" | base64 | tr -d '\n')
  ctx_b64=$(printf '%s' "${CARD_CONTEXT}" | base64 | tr -d '\n')

  ciphertext=$(curl -sf -X POST \
    -H "X-Vault-Token: ${VAULT_DEV_ROOT_TOKEN}" \
    -d "{\"plaintext\":\"${pan_b64}\",\"context\":\"${ctx_b64}\"}" \
    "http://localhost:8200/v1/transit/encrypt/card-pan-key" 2>/dev/null \
    | python3 -c "import sys,json; print(json.load(sys.stdin)['data']['ciphertext'])" 2>/dev/null || echo "")

  if [[ -z "$ciphertext" ]]; then
    fail "Card seed — could not obtain a deterministic card token from Vault"
    return 1
  fi

  run_cockroach_sql \
    "INSERT INTO authorization_service.card_accounts
       (card_token, status, credit_limit, available_credit, currency_code)
     VALUES ('${ciphertext}', 'ACTIVE', 100000.0000, 100000.0000, 'USD')
     ON CONFLICT (card_token) DO NOTHING;" >/dev/null

  # Exported so other seed steps (notification-service's cardholder_contacts) can
  # reuse the exact same token without re-deriving it from Vault.
  CARD_TOKEN="${ciphertext}"
  export CARD_TOKEN

  info "Card account seeded (token ${ciphertext:0:20}…)"
}

# ── Cardholder-contact seed ───────────────────────────────────────────────────
# notification-service looks up notification_service.cardholder_contacts by the
# same card token before it will write a notification_records row — with no
# matching contact it records the idempotency key and returns silently (by
# design, so a legitimately unregistered card never leaks a notification).
# Seed a contact for the e2e test card so the new Step 11 check has something
# to find.
seed_cardholder_contact() {
  info "Seeding notification_service.cardholder_contacts for the e2e test card"

  run_cockroach_sql \
    "INSERT INTO notification_service.cardholder_contacts
       (card_token, masked_card_number, email, phone_number, transaction_notifications_enabled)
     VALUES ('${CARD_TOKEN}', '****-****-****-1111', 'e2e-test@example.com', '+15555550123', true)
     ON CONFLICT (card_token) DO NOTHING;" >/dev/null

  info "Cardholder contact seeded"
}

# ── Auth-service mock ─────────────────────────────────────────────────────────
# Generates an RSA key pair, serves JWKS on port 9000, and issues JWTs.
# The api-gateway's application.yml must point jwk-set-uri to http://auth-service:9000/oauth2/jwks
# (which resolves inside the compose network to this container).

# kind mode: the mock already runs in-cluster (k8s/infra/auth-mock.yaml,
# applied once by scripts/k8s-up.sh and stable for the cluster's whole
# lifetime). It is scripts/dev-auth-mock.py, which keeps its signing key in
# memory, so there is no key to copy out: step 3 gets each token the way the
# staff UI does, POST /dev/login with the role's demo password from .env
# (the same DEMO_*_PASSWORD values scripts/k8s-secrets.sh put in the cluster).
# api-gateway caches the JWKS it fetches, and the key lives as long as the pod,
# so repeat e2e runs against a warm cluster keep validating.
# This only checks JWKS is reachable from *inside* the cluster -- the same path
# api-gateway and booking-service use, not just that the mock answers on localhost.
setup_auth_mock_kind() {
  kubectl wait --for=condition=ready pod -l app=auth-mock -n "${K8S_NAMESPACE}" --timeout=120s >/dev/null

  kubectl delete pod/auth-mock-check -n "${K8S_NAMESPACE}" --now >/dev/null 2>&1 || true
  kubectl run auth-mock-check -n "${K8S_NAMESPACE}" --image=busybox:1.36 --restart=Never \
    --command -- sh -c 'i=0; until wget -q -T 3 -O- http://auth-mock:9000/oauth2/jwks >/dev/null 2>&1; do i=$((i+1)); [ $i -ge 10 ] && exit 1; sleep 1; done' \
    >/dev/null

  local reachable=0
  if kubectl wait --for=jsonpath='{.status.phase}'=Succeeded pod/auth-mock-check -n "${K8S_NAMESPACE}" --timeout=30s >/dev/null 2>&1; then
    reachable=1
  fi
  kubectl delete pod/auth-mock-check -n "${K8S_NAMESPACE}" --now >/dev/null 2>&1 || true

  if [[ $reachable -ne 1 ]]; then
    fail "Auth mock JWKS not reachable from inside the cluster"
    return 1
  fi
  info "Auth mock JWKS reachable (in-cluster)"
}

# kind mode: a token from the standing mock's /dev/login. Fails loudly when the
# password is missing from .env or the mock rejects it.
dev_login() {
  local role=$1 password_var=$2 merchant_id=${3:-}
  local password=${!password_var:-}
  if [[ -z "$password" ]]; then
    echo "e2e: ${password_var} is not set (put it in .env; scripts/k8s-secrets.sh needs the same value)" >&2
    return 1
  fi
  python3 - "$role" "$password" "$merchant_id" "http://localhost:${AUTH_MOCK_PORT}/dev/login" <<'PYEOF'
import json, sys, urllib.request, urllib.error
role, password, merchant_id, url = sys.argv[1:5]
body = {"role": role, "password": password}
if merchant_id:
    body["merchantId"] = merchant_id
req = urllib.request.Request(url, data=json.dumps(body).encode(), headers={"Content-Type": "application/json"})
try:
    with urllib.request.urlopen(req, timeout=10) as r:
        print(json.load(r)["token"])
except urllib.error.HTTPError as e:
    sys.stderr.write(f"dev login for {role} failed: HTTP {e.code}\n")
    sys.exit(1)
PYEOF
}

setup_auth_mock() {
  info "Setting up auth-service mock (RSA JWKS + JWT issuer)"

  if [[ "${TARGET}" == "kind" ]]; then
    setup_auth_mock_kind
    return
  fi

  # Generate RSA key pair on the host
  local key_dir
  key_dir=$(mktemp -d)
  openssl genrsa -out "${key_dir}/private.pem" 2048 2>/dev/null
  openssl rsa -in "${key_dir}/private.pem" -pubout -out "${key_dir}/public.pem" 2>/dev/null

  # Build a minimal JWKS from the RSA key. The `cryptography` package is not
  # present on the host (nor on the CI runner), so run the generation inside a
  # throwaway Python container with `cryptography` pip-installed. This keeps the
  # harness hermetic — no host pip state — and behaves identically on developer
  # machines (incl. PEP-668 macOS) and CI. `cryptography` ships manylinux
  # wheels, so the install is download-only (~5-10 s), no toolchain required.
  cat > "${key_dir}/gen_jwks.py" <<'PYEOF'
import sys, json, base64
from cryptography.hazmat.primitives.serialization import load_pem_private_key

pem_path = sys.argv[1]
out_dir  = sys.argv[2]

with open(pem_path, "rb") as f:
    priv = load_pem_private_key(f.read(), password=None)

pub_nums = priv.public_key().public_numbers()

def to_b64(n):
    raw = n.to_bytes((n.bit_length() + 7) // 8, "big")
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode()

jwk = {
    "kty": "RSA",
    "kid": "e2e-key-1",
    "use": "sig",
    "alg": "RS256",
    "n": to_b64(pub_nums.n),
    "e": to_b64(pub_nums.e),
}

with open(f"{out_dir}/jwks.json", "w") as f:
    json.dump({"keys": [jwk]}, f)
print("JWKS written")
PYEOF

  docker run --rm -v "${key_dir}:/data" python:3.11-slim \
    sh -c 'pip install --quiet --disable-pip-version-check --root-user-action=ignore cryptography \
           && python3 /data/gen_jwks.py /data/private.pem /data'

  if [[ ! -f "${key_dir}/jwks.json" ]]; then
    fail "Auth-service mock — JWKS generation failed"
    return 1
  fi

  # Store key path for JWT generation later
  E2E_KEY_DIR="${key_dir}"
  export E2E_KEY_DIR

  # Root-cause fix (layer 2c): a container named auth-service may already be
  # running here -- docker-compose.yml's own standing "auth-mock" service (for
  # the staff frontend's dev login, layer 2d) uses this exact name on purpose,
  # to match the hostname api-gateway already expects. Record whether that's
  # the case *before* replacing it, so cleanup() can restore it afterward
  # instead of just leaving nothing behind (the bug that forced a manual
  # "Restart auth-mock" step in CI after layer 2d -- fixed here instead).
  if docker inspect "${AUTH_CONTAINER}" >/dev/null 2>&1; then
    PREEXISTING_AUTH_MOCK=1
  else
    PREEXISTING_AUTH_MOCK=0
  fi
  export PREEXISTING_AUTH_MOCK

  # Stop any existing mock
  docker rm -f "${AUTH_CONTAINER}" 2>/dev/null || true

  # Only reached in compose mode (kind mode returns via setup_auth_mock_kind
  # above) -- api-gateway reaches this mock as "auth-service" over the
  # compose network.
  local docker_run_args=(-d --name "${AUTH_CONTAINER}" --network "${AUTH_NETWORK}")
  docker_run_args+=(-p "${AUTH_MOCK_PORT}:9000" -v "${key_dir}:/data:ro" python:3.11-slim)

  # Start a Python HTTP server container serving the JWKS
  docker run "${docker_run_args[@]}" \
    python3 -c "
import http.server, json, pathlib, os

class H(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        jwks = pathlib.Path('/data/jwks.json').read_text()
        if self.path in ('/oauth2/jwks', '/.well-known/jwks.json'):
            body = jwks.encode()
        elif self.path == '/.well-known/openid-configuration':
            body = json.dumps({'issuer':'http://auth-service:9000','jwks_uri':'http://auth-service:9000/oauth2/jwks'}).encode()
        else:
            self.send_response(404); self.end_headers(); return
        self.send_response(200)
        self.send_header('Content-Type','application/json')
        self.end_headers()
        self.wfile.write(body)
    def log_message(self, *a): pass

http.server.HTTPServer(('0.0.0.0', 9000), H).serve_forever()
" 2>/dev/null

  sleep 2

  # Verify JWKS is reachable
  local jwks
  jwks=$(curl -sf "http://localhost:${AUTH_MOCK_PORT}/oauth2/jwks" 2>/dev/null || echo "")
  if [[ -z "$jwks" ]]; then
    fail "Auth-service mock JWKS not reachable"
    return 1
  fi
  info "Auth mock JWKS reachable"
}

# ── Step 3: Obtain JWT ────────────────────────────────────────────────────────
make_jwt() {
  local sub=$1 role=$2 merchant_id=${3:-}
  python3 - "${E2E_KEY_DIR}/private.pem" "$sub" "$role" "$merchant_id" <<'PYEOF'
import sys, json, base64, time, hashlib, subprocess

key_file    = sys.argv[1]
sub         = sys.argv[2]
role        = sys.argv[3]
merchant_id = sys.argv[4]

def b64url(data):
    if isinstance(data, str):
        data = data.encode()
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()

header = {"alg":"RS256","typ":"JWT","kid":"e2e-key-1"}
now = int(time.time())
payload = {
    "sub": sub,
    "iss": "http://auth-service:9000",
    "iat": now,
    "exp": now + 3600,
    "authorities": [role],
}
if merchant_id:
    payload["merchantId"] = merchant_id

h = b64url(json.dumps(header, separators=(",",":")))
p = b64url(json.dumps(payload, separators=(",",":")))
msg = f"{h}.{p}"

# Sign with openssl dgst
import tempfile, os
with tempfile.NamedTemporaryFile(delete=False, suffix=".txt") as tf:
    tf.write(msg.encode())
    tf_path = tf.name

sig_bytes = subprocess.check_output(
    ["openssl", "dgst", "-sha256", "-sign", key_file, tf_path],
    stderr=subprocess.DEVNULL
)
os.unlink(tf_path)
sig = base64.urlsafe_b64encode(sig_bytes).rstrip(b"=").decode()
print(f"{h}.{p}.{sig}")
PYEOF
}

step3_obtain_jwt() {
  info "Step 3 — Obtaining JWT from auth-service mock"
  if [[ "${TARGET}" == "kind" ]]; then
    MERCHANT_JWT=$(dev_login MERCHANT DEMO_MERCHANT_PASSWORD "merchant-e2e-001") || MERCHANT_JWT=""
    ADMIN_JWT=$(dev_login ADMIN DEMO_ADMIN_PASSWORD) || ADMIN_JWT=""
    FRONT_DESK_JWT=$(dev_login FRONT_DESK DEMO_FRONT_DESK_PASSWORD) || FRONT_DESK_JWT=""
    HOUSEKEEPING_JWT=$(dev_login HOUSEKEEPING DEMO_HOUSEKEEPING_PASSWORD) || HOUSEKEEPING_JWT=""
  else
    MERCHANT_JWT=$(make_jwt "merchant-e2e-001" "ROLE_MERCHANT" "merchant-e2e-001")
    ADMIN_JWT=$(make_jwt "admin-e2e-001" "ROLE_ADMIN" "")
    FRONT_DESK_JWT=$(make_jwt "staff-e2e-001" "ROLE_FRONT_DESK" "")
    HOUSEKEEPING_JWT=$(make_jwt "housekeeping-e2e-001" "ROLE_HOUSEKEEPING" "")
  fi

  if [[ -z "$MERCHANT_JWT" || -z "$ADMIN_JWT" || -z "$FRONT_DESK_JWT" || -z "$HOUSEKEEPING_JWT" ]]; then
    fail "Step 3 — JWT generation failed"
    return 1
  fi
  export MERCHANT_JWT ADMIN_JWT FRONT_DESK_JWT HOUSEKEEPING_JWT
  pass "Step 3 — JWT tokens obtained"
}

# ── Step 4: Submit payment ────────────────────────────────────────────────────
step4_submit_payment() {
  info "Step 4 — Submitting payment request to api-gateway"

  local resp http_code body
  resp=$(curl -s -w '\n%{http_code}' \
    -X POST "http://localhost:${GW_PORT}/api/v1/transactions" \
    -H "Authorization: Bearer ${MERCHANT_JWT}" \
    -H "Content-Type: application/json" \
    -d '{"cardNumber":"4111111111111111","cardExpiry":"12/50","cvv":"123","cardholderName":"E2E Test","amount":"99.99","currencyCode":"USD"}' \
    2>/dev/null)

  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')

  if [[ "$http_code" != "201" ]]; then
    fail "Step 4 — Expected 201, got ${http_code}. Body: ${body}"
    echo ""
    info "── Diagnostic logs (api-gateway + transaction-service, last 150 lines) ──"
    docker compose -f "${COMPOSE_FILE}" logs api-gateway transaction-service --tail=150
    return 1
  fi

  TXN_ID=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('transactionId',''))" 2>/dev/null || echo "")
  if [[ -z "$TXN_ID" ]]; then
    fail "Step 4 — No transactionId in response: ${body}"
    return 1
  fi

  export TXN_ID
  pass "Step 4 — Payment submitted (transactionId=${TXN_ID})"
}

# ── Step 5: Poll status ───────────────────────────────────────────────────────
step5_poll_status() {
  info "Step 5 — Polling transaction status (${TXN_ID})"
  local max=60 elapsed=0 interval=3 status=""

  while [[ $elapsed -lt $max ]]; do
    local resp http_code body
    resp=$(curl -s -w '\n%{http_code}' \
      "http://localhost:${GW_PORT}/api/v1/transactions/${TXN_ID}" \
      -H "Authorization: Bearer ${MERCHANT_JWT}" 2>/dev/null)
    http_code=$(echo "$resp" | tail -1)
    body=$(echo "$resp" | sed '$d')

    if [[ "$http_code" == "200" ]]; then
      status=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('status',''))" 2>/dev/null || echo "")
      if [[ "$status" =~ ^(AUTHORIZED|DECLINED)$ ]]; then
        pass "Step 5 — Transaction status: ${status}"
        return 0
      fi
    fi

    elapsed=$((elapsed + interval))
    sleep "$interval"
  done

  fail "Step 5 — Transaction did not reach terminal status within ${max}s (last status=${status})"
}

# ── Step 5b: Idempotent replay through the gateway ───────────────────────────
# Regression guard for the api-gateway dropping the Idempotency-Key header. The same
# POST sent twice with one key must return the same transactionId and create exactly
# one transaction. Goes through api-gateway, never directly to transaction-service.
step5b_idempotent_replay() {
  info "Step 5b — Replaying POST /api/v1/transactions with the same Idempotency-Key"

  local key holder body resp1 resp2 code1 code2 id1 id2 count
  key="e2e-idem-$(date +%s)-${RANDOM}"
  holder="E2E Idem ${key}"
  body="{\"cardNumber\":\"4111111111111111\",\"cardExpiry\":\"12/50\",\"cvv\":\"123\",\"cardholderName\":\"${holder}\",\"amount\":\"12.34\",\"currencyCode\":\"USD\"}"

  post_once() {
    curl -s -w '\n%{http_code}' \
      -X POST "http://localhost:${GW_PORT}/api/v1/transactions" \
      -H "Authorization: Bearer ${MERCHANT_JWT}" \
      -H "Content-Type: application/json" \
      -H "Idempotency-Key: ${key}" \
      -d "${body}" 2>/dev/null
  }

  resp1=$(post_once)
  resp2=$(post_once)
  code1=$(echo "$resp1" | tail -1)
  code2=$(echo "$resp2" | tail -1)
  id1=$(echo "$resp1" | sed '$d' | python3 -c "import sys,json; print(json.load(sys.stdin).get('transactionId',''))" 2>/dev/null || echo "")
  id2=$(echo "$resp2" | sed '$d' | python3 -c "import sys,json; print(json.load(sys.stdin).get('transactionId',''))" 2>/dev/null || echo "")

  if [[ "$code1" != "201" || -z "$id1" ]]; then
    fail "Step 5b — First request expected 201 with a transactionId, got ${code1}: $(echo "$resp1" | sed '$d')"
    return 1
  fi
  if [[ "$code2" != "200" && "$code2" != "201" ]]; then
    fail "Step 5b — Replay expected 200 or 201, got ${code2}"
    return 1
  fi
  if [[ "$id1" != "$id2" ]]; then
    fail "Step 5b — Replay returned a different transactionId (${id1} vs ${id2}); key was not forwarded to transaction-service"
    return 1
  fi

  count=$(run_cockroach_sql \
    "SELECT count(*) FROM transaction_service.transactions WHERE cardholder_name = '${holder}';" \
    2>/dev/null | tail -1 | tr -d '[:space:]')
  if [[ "${count:-x}" != "1" ]]; then
    fail "Step 5b — Expected exactly 1 transaction for key ${key}, found ${count:-none}"
    return 1
  fi

  pass "Step 5b — Replay returned the same transactionId (${id1}) and created one transaction"
}

# ── Step 6: PAN scan ──────────────────────────────────────────────────────────
step6_pan_scan() {
  info "Step 6 — Scanning all service logs for raw PAN"
  local raw_pan="4111111111111111"
  local found=0

  # Fetch logs for each service defined in compose
  for svc in api-gateway transaction-service authorization-service fraud-detection-service notification-service settlement-service reporting-service; do
    local logs
    if [[ "${TARGET}" == "kind" ]]; then
      logs=$(kubectl logs -n "${K8S_NAMESPACE}" -l "app=${svc}" --all-containers --tail=-1 2>/dev/null || true)
    else
      logs=$(docker compose -f "${COMPOSE_FILE}" logs --no-color "${svc}" 2>/dev/null || true)
    fi
    if echo "$logs" | grep -qF "$raw_pan"; then
      fail "Step 6 — Raw PAN found in logs for ${svc}"
      found=1
    fi
  done

  [[ $found -eq 0 ]] && pass "Step 6 — No raw PAN found in any service logs"
}

# ── Step 7: Rate limit test ───────────────────────────────────────────────────
step7_rate_limit() {
  info "Step 7 — Rate limit test (burst-capacity=20, sending 100 requests)"

  local -a pids=() codes=()
  local tmp_dir
  tmp_dir=$(mktemp -d)

  # Send 100 concurrent requests. Burst capacity is only 20, but the
  # RedisRateLimiter is a continuously-refilling token bucket (replenish
  # rate 10/sec), so on a slow/shared CI runner the server-side processing
  # of a small burst can spread out enough for replenishment to cover a
  # thin (1-request) deficit and let everything through with no 429s.
  # Sending far more than the burst capacity keeps the test robust to that
  # timing variance without touching the actual rate limiter config.
  for i in $(seq 1 100); do
    {
      code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 5 \
        "http://localhost:${GW_PORT}/api/v1/transactions/${TXN_ID}" \
        -H "Authorization: Bearer ${MERCHANT_JWT}" 2>/dev/null || echo "000")
      echo "$code" > "${tmp_dir}/${i}.code"
    } &
    pids+=($!)
  done
  for pid in "${pids[@]}"; do wait "$pid" 2>/dev/null || true; done

  local count_429=0
  for f in "${tmp_dir}"/*.code; do
    code=$(cat "$f")
    [[ "$code" == "429" ]] && count_429=$((count_429 + 1))
  done
  rm -rf "${tmp_dir}"

  if [[ $count_429 -ge 1 ]]; then
    pass "Step 7 — Rate limiting triggered (${count_429} × 429 responses)"
  else
    fail "Step 7 — No 429 responses received (burst-capacity=20, sent 100 requests)"
  fi
}

# ── Step 8: Circuit breaker ───────────────────────────────────────────────────
# Polls api-gateway's actuator until the named circuit breaker reports
# CLOSED, driving real read-only traffic through it on every poll.
# Resilience4j never resolves HALF_OPEN on a timer alone -- it only
# transitions once permittedNumberOfCallsInHalfOpenState real calls have
# actually been attempted and recorded, so a passive health check that
# never calls the gateway can poll forever without the breaker ever
# moving. Confirmed directly: tripping the breaker and restarting
# transaction-service left it in HALF_OPEN indefinitely until real traffic
# was sent -- and if that first trial call happens to hit a backend that's
# still warming up, it can re-open the breaker immediately. Works
# identically in both modes: GW_MGMT/GW_PORT are the same forwarded/mapped
# host ports either way.
wait_circuit_breaker_closed() {
  local cb_name=$1 max=${2:-60} interval=2 elapsed=0 state=""
  while [[ $elapsed -lt $max ]]; do
    state=$(curl -s --max-time 3 "http://localhost:${GW_MGMT}/actuator/health" 2>/dev/null \
      | python3 -c "import sys,json; d=json.load(sys.stdin); print(d['components']['circuitBreakers']['details']['${cb_name}']['details']['state'])" 2>/dev/null || echo "")
    [[ "$state" == "CLOSED" ]] && return 0

    # Read-only trial call -- lets a HALF_OPEN breaker actually evaluate
    # and close; a bare health poll alone cannot do this.
    curl -s -o /dev/null --max-time 5 \
      "http://localhost:${GW_PORT}/api/v1/transactions/${TXN_ID}" \
      -H "Authorization: Bearer ${MERCHANT_JWT}" 2>/dev/null || true

    elapsed=$((elapsed + interval))
    sleep "$interval"
  done
  return 1
}

step8_circuit_breaker() {
  info "Step 8 — Circuit breaker test (stopping transaction-service)"

  local original_replicas
  if [[ "${TARGET}" == "kind" ]]; then
    # Read the deployment's actual configured replica count rather than
    # hardcoding it -- k8s/overlays/kind runs 1 per service (k8s/overlays/gke
    # runs the base's 2), and scaling back up to a hardcoded wrong number
    # would drift from the deployment's real spec until the next apply.
    original_replicas=$(kubectl get deployment/transaction-service -n "${K8S_NAMESPACE}" \
      -o jsonpath='{.spec.replicas}')
    kubectl scale deployment/transaction-service -n "${K8S_NAMESPACE}" --replicas=0
  else
    docker compose -f "${COMPOSE_FILE}" stop transaction-service 2>/dev/null
  fi

  local tripped=0
  for i in $(seq 1 15); do
    local resp http_code body
    resp=$(curl -s -w '\n%{http_code}' --max-time 5 \
      -X POST "http://localhost:${GW_PORT}/api/v1/transactions" \
      -H "Authorization: Bearer ${MERCHANT_JWT}" \
      -H "Content-Type: application/json" \
      -d '{"cardNumber":"4111111111111111","cardExpiry":"12/50","cvv":"123","cardholderName":"CB Test","amount":"1.00","currencyCode":"USD"}' \
      2>/dev/null)
    http_code=$(echo "$resp" | tail -1)
    body=$(echo "$resp" | sed '$d')

    if [[ "$http_code" == "503" ]]; then
      # Verify fallback body
      local err_field
      err_field=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('error',''))" 2>/dev/null || echo "")
      if [[ "$err_field" == "Service Unavailable" ]]; then
        tripped=1
        break
      fi
    fi
    sleep 2
  done

  # Restart transaction-service for subsequent steps
  if [[ "${TARGET}" == "kind" ]]; then
    kubectl scale deployment/transaction-service -n "${K8S_NAMESPACE}" --replicas="${original_replicas}"
    # Best-effort: wait_http right below is the real health gate for this
    # step, so a slow-but-successful scale-up isn't a failure here -- just
    # don't let kubectl's raw per-pod "timed out waiting..." lines spam the
    # output on a slow settle. A genuine problem still surfaces normally,
    # as a wait_http/fail below.
    kubectl wait --for=condition=ready pod -l app=transaction-service -n "${K8S_NAMESPACE}" --timeout=90s \
      >/dev/null 2>&1 || info "transaction-service pods still settling after scale-up (continuing -- the health check below is the real gate)"
    # The old port-forward was tunneling to a specific pod that no longer
    # exists after the scale-down/up cycle -- kubectl port-forward doesn't
    # re-resolve mid-session, so every forward needs restarting fresh.
    for pid in "${PF_PIDS[@]:-}"; do kill "$pid" 2>/dev/null || true; done
    PF_PIDS=()
    start_port_forwards
  else
    docker compose -f "${COMPOSE_FILE}" start transaction-service 2>/dev/null
  fi
  wait_http "transaction-service" "http://localhost:${TXN_MGMT}/actuator/health" 90 || true

  if [[ $tripped -eq 1 ]]; then
    pass "Step 8 — Circuit breaker opened; fallback 503 received"
  else
    fail "Step 8 — No 503 fallback received after stopping transaction-service"
  fi

  # Clean up after ourselves: transaction-service being healthy again isn't
  # the same as the breaker being CLOSED again (see function comment above).
  # Leaving it in HALF_OPEN -- or re-tripped OPEN, if the first incidental
  # trial call hit a still-cold backend -- silently breaks whatever runs
  # next against this same long-lived gateway. Fail loudly instead.
  if wait_circuit_breaker_closed "transaction-service-cb" 60; then
    pass "Step 8 — transaction-service-cb back to CLOSED"
  else
    fail "Step 8 — transaction-service-cb did not return to CLOSED within 60s"
  fi
}

# ── Step 9: Reporting query ───────────────────────────────────────────────────
step9_reporting_query() {
  info "Step 9 — Querying reporting-service for transaction ${TXN_ID}"

  local resp http_code body
  resp=$(curl -s -w '\n%{http_code}' \
    "http://localhost:${REPORT_PORT}/internal/reporting/transactions/${TXN_ID}" \
    -H "Authorization: Bearer ${ADMIN_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')

  if [[ "$http_code" == "200" ]]; then
    # Verify masked card number (no raw PAN)
    local masked
    masked=$(echo "$body" | python3 -c "import sys,json; d=json.load(sys.stdin); print(d.get('maskedCardNumber',''))" 2>/dev/null || echo "")
    if echo "$masked" | grep -qF "4111111111111111"; then
      fail "Step 9 — Raw PAN present in reporting response"
    else
      pass "Step 9 — Reporting query OK (maskedCardNumber=${masked})"
    fi
  else
    fail "Step 9 — Reporting query returned ${http_code}. Body: ${body}"
  fi
}

# ── Step 10: Settlement trigger ───────────────────────────────────────────────
step10_settlement() {
  info "Step 10 — Triggering settlement batch and verifying SETTLED status"

  # settlement-service internal endpoint; accessed via exec to avoid a host port conflict
  local trigger_resp
  if [[ "${TARGET}" == "kind" ]]; then
    trigger_resp=$(kubectl exec -n "${K8S_NAMESPACE}" deploy/settlement-service -- \
      curl -s -o /dev/null -w '%{http_code}' --max-time 10 \
      -X POST "http://localhost:8080/internal/settlement/trigger" 2>/dev/null || echo "000")
  else
    trigger_resp=$(docker compose -f "${COMPOSE_FILE}" exec -T settlement-service \
      curl -s -o /dev/null -w '%{http_code}' --max-time 10 \
      -X POST "http://localhost:8080/internal/settlement/trigger" 2>/dev/null || echo "000")
  fi

  if [[ ! "$trigger_resp" =~ ^(200|204|202)$ ]]; then
    fail "Step 10 — Settlement trigger returned ${trigger_resp}"
    return 1
  fi

  # Poll reporting-service for SETTLED status
  local max=90 elapsed=0 interval=5 final_status=""
  while [[ $elapsed -lt $max ]]; do
    local resp http_code body
    resp=$(curl -s -w '\n%{http_code}' \
      "http://localhost:${REPORT_PORT}/internal/reporting/transactions/${TXN_ID}" \
      -H "Authorization: Bearer ${ADMIN_JWT}" 2>/dev/null)
    http_code=$(echo "$resp" | tail -1)
    body=$(echo "$resp" | sed '$d')

    if [[ "$http_code" == "200" ]]; then
      final_status=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('status',''))" 2>/dev/null || echo "")
      [[ "$final_status" == "SETTLED" ]] && { pass "Step 10 — Transaction SETTLED"; return 0; }
    fi
    elapsed=$((elapsed + interval))
    sleep "$interval"
  done

  fail "Step 10 — Transaction did not reach SETTLED within ${max}s (last status=${final_status})"
}

# ── Step 11: Fraud evaluation + notification records ─────────────────────────
# Regression guard for the fraud-detection-service / notification-service Kafka
# envelope migration: both services used to bind every field of the incoming
# envelope event to null and silently discard it, so neither ever wrote a
# record for a real payment. This queries CockroachDB directly (there is no
# REST endpoint for either record type) so that bug can never come back
# unnoticed.
step11_fraud_and_notification_records() {
  info "Step 11 — Verifying fraud evaluation and notification records for transaction ${TXN_ID}"

  local max=30 interval=2 elapsed=0
  local fraud_count=0 notif_count=0

  while [[ $elapsed -lt $max ]]; do
    fraud_count=$(run_cockroach_sql \
      "SELECT count(*) FROM fraud_detection_service.transaction_records WHERE transaction_id = '${TXN_ID}';" \
      2>/dev/null | tail -1 | tr -d '[:space:]')
    notif_count=$(run_cockroach_sql \
      "SELECT count(*) FROM notification_service.notification_records WHERE content LIKE '%${TXN_ID}%';" \
      2>/dev/null | tail -1 | tr -d '[:space:]')

    if [[ "${fraud_count:-0}" =~ ^[0-9]+$ && "${notif_count:-0}" =~ ^[0-9]+$ \
          && "${fraud_count}" -ge 1 && "${notif_count}" -ge 1 ]]; then
      break
    fi

    elapsed=$((elapsed + interval))
    sleep "$interval"
  done

  if [[ "${fraud_count:-0}" =~ ^[0-9]+$ && "${fraud_count}" -ge 1 ]]; then
    pass "Step 11 — Fraud evaluation record found (fraud_detection_service.transaction_records, transaction_id=${TXN_ID})"
  else
    fail "Step 11 — No fraud evaluation record found for transaction ${TXN_ID}"
  fi

  if [[ "${notif_count:-0}" =~ ^[0-9]+$ && "${notif_count}" -ge 1 ]]; then
    pass "Step 11 — Notification record found (notification_service.notification_records, references ${TXN_ID})"
  else
    fail "Step 11 — No notification record found referencing transaction ${TXN_ID}"
  fi
}

# ── Step 12: Booking — staff books a room, confirmed immediately, no card ───
# Layer 2c rework: booking creation no longer takes a card or waits on the
# payment core at all — the 201 response already IS the confirmed booking
# (FR-017/FR-020), carrying the full guest record and a balance due that
# already equals the room's cost for the stay (FR-021). No polling.
step12_booking_confirmed() {
  info "Step 12 — Staff books a room with no card; it's confirmed immediately"

  local check_in="2030-01-10" check_out="2030-01-12"
  local resp http_code body room_id

  resp=$(curl -s -w '\n%{http_code}' \
    "http://localhost:${GW_PORT}/api/v1/rooms?checkIn=${check_in}&checkOut=${check_out}" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')

  if [[ "$http_code" != "200" ]]; then
    fail "Step 12 — Room search failed: expected 200, got ${http_code}. Body: ${body}"
    return 1
  fi

  room_id=$(echo "$body" | python3 -c "import sys,json; rooms=json.load(sys.stdin); print(rooms[0]['roomId'] if rooms else '')" 2>/dev/null || echo "")
  if [[ -z "$room_id" ]]; then
    fail "Step 12 — No available room returned for ${check_in} to ${check_out}"
    return 1
  fi

  resp=$(curl -s -w '\n%{http_code}' \
    -X POST "http://localhost:${GW_PORT}/api/v1/bookings" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" \
    -H "Content-Type: application/json" \
    -d "{\"roomId\":\"${room_id}\",\"checkIn\":\"${check_in}\",\"checkOut\":\"${check_out}\",\"firstName\":\"E2E\",\"lastName\":\"Guest\",\"govIdLast4\":\"1234\",\"dateOfBirth\":\"1990-05-17\",\"guestPhone\":\"+15555550100\",\"guestEmail\":\"e2e-guest@example.com\",\"adults\":2,\"children\":1}" \
    2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')

  if [[ "$http_code" != "201" ]]; then
    fail "Step 12 — Booking submission failed: expected 201, got ${http_code}. Body: ${body}"
    return 1
  fi

  local booking_id status balance_due
  booking_id=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('bookingId',''))" 2>/dev/null || echo "")
  status=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('status',''))" 2>/dev/null || echo "")
  balance_due=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('balanceDue',''))" 2>/dev/null || echo "")

  if [[ -z "$booking_id" ]]; then
    fail "Step 12 — No bookingId in response: ${body}"
    return 1
  fi
  if [[ "$status" != "CONFIRMED" ]]; then
    fail "Step 12 — Expected status CONFIRMED directly in the 201 response, got ${status}. Body: ${body}"
    return 1
  fi
  if [[ -z "$balance_due" || "$balance_due" == "0" || "$balance_due" == "0.0" ]]; then
    fail "Step 12 — Expected a non-zero balanceDue (room cost) already present at confirmation, got ${balance_due}"
    return 1
  fi
  pass "Step 12 — Booking ${booking_id} confirmed immediately (room ${room_id}, balanceDue=${balance_due}), no card, no polling"
}

# ── Step 13: Checkout — declined card leaves the guest checked in, same balance ──
# Layer 2c rework: there's no more booking-time payment to decline, so this step
# is repurposed from "declined booking" to "declined checkout" (quickstart.md
# Story 4, acceptance scenario 3) — a decline at checkout must never cancel the
# booking or free the room; it only leaves the guest checked in, balance
# unchanged, able to retry (FR-011).
step13_checkout_declined() {
  info "Step 13 — A declined checkout leaves the guest CHECKED_IN with the same balance"

  local check_in="2030-02-10" check_out="2030-02-12"
  local resp http_code body room_id

  # Same rule as Step 14: check-in needs a VACANT_CLEAN room right now, and the
  # availability search does not look at housekeeping status. A room left DIRTY
  # by an earlier run would be picked by the search and rejected at check-in
  # (409), so this step reads the live board and takes a VACANT_CLEAN room.
  resp=$(curl -s -w '\n%{http_code}' "http://localhost:${GW_PORT}/api/v1/rooms/board" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')

  if [[ "$http_code" != "200" ]]; then
    fail "Step 13 — Board fetch failed: expected 200, got ${http_code}. Body: ${body}"
    return 1
  fi

  room_id=$(echo "$body" | python3 -c "
import sys, json
board = json.load(sys.stdin)
for floor in board:
    for room in floor.get('rooms', []):
        if room.get('status') == 'VACANT_CLEAN':
            print(room['roomId'])
            sys.exit(0)
print('')
" 2>/dev/null || echo "")
  if [[ -z "$room_id" ]]; then
    fail "Step 13 — No VACANT_CLEAN room on the board for ${check_in} to ${check_out}"
    return 1
  fi

  resp=$(curl -s -w '\n%{http_code}' \
    -X POST "http://localhost:${GW_PORT}/api/v1/bookings" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" \
    -H "Content-Type: application/json" \
    -d "{\"roomId\":\"${room_id}\",\"checkIn\":\"${check_in}\",\"checkOut\":\"${check_out}\",\"firstName\":\"E2E\",\"lastName\":\"Declined Guest\",\"govIdLast4\":\"1234\",\"dateOfBirth\":\"1990-05-17\",\"guestPhone\":\"+15555550101\"}" \
    2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')

  if [[ "$http_code" != "201" ]]; then
    fail "Step 13 — Booking submission failed: expected 201, got ${http_code}. Body: ${body}"
    return 1
  fi

  local booking_id balance_due
  booking_id=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('bookingId',''))" 2>/dev/null || echo "")
  balance_due=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('balanceDue',''))" 2>/dev/null || echo "")
  if [[ -z "$booking_id" ]]; then
    fail "Step 13 — No bookingId in response: ${body}"
    return 1
  fi

  resp=$(curl -s -w '\n%{http_code}' \
    -X POST "http://localhost:${GW_PORT}/api/v1/bookings/${booking_id}/check-in" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  if [[ "$http_code" != "200" ]]; then
    fail "Step 13 — check-in failed: expected 200, got ${http_code}"
    return 1
  fi

  # A card with no seeded authorization_service.card_accounts row is declined
  # deterministically as INVALID_CARD (AuthorizationService#authorize) — no
  # extra seeding needed, unlike the always-authorized CARD_PAN.
  resp=$(curl -s -w '\n%{http_code}' \
    -X POST "http://localhost:${GW_PORT}/api/v1/bookings/${booking_id}/check-out" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" \
    -H "Content-Type: application/json" \
    -d "{\"card\":{\"cardNumber\":\"4000000000000002\",\"expiry\":\"12/50\",\"cvv\":\"123\",\"cardholderName\":\"E2E Declined Guest\"}}" \
    2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "200" ]]; then
    fail "Step 13 — Checkout submission failed: expected 200, got ${http_code}. Body: ${body}"
    return 1
  fi

  local status=""
  status=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('status',''))" 2>/dev/null || echo "")
  if [[ "$status" != "CHECKOUT_PENDING" ]]; then
    fail "Step 13 — Expected CHECKOUT_PENDING immediately after submitting the checkout charge, got ${status}"
    return 1
  fi

  local max=60 elapsed=0 interval=3
  while [[ $elapsed -lt $max ]]; do
    resp=$(curl -s -w '\n%{http_code}' "http://localhost:${GW_PORT}/api/v1/bookings/${booking_id}" \
      -H "Authorization: Bearer ${FRONT_DESK_JWT}" 2>/dev/null)
    http_code=$(echo "$resp" | tail -1)
    body=$(echo "$resp" | sed '$d')
    if [[ "$http_code" == "200" ]]; then
      status=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('status',''))" 2>/dev/null || echo "")
      [[ "$status" == "CHECKED_IN" ]] && break
    fi
    elapsed=$((elapsed + interval))
    sleep "$interval"
  done

  if [[ "$status" != "CHECKED_IN" ]]; then
    fail "Step 13 — Booking ${booking_id} did not revert to CHECKED_IN within ${max}s after the decline (last status=${status})"
    return 1
  fi

  local balance_after
  balance_after=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('balanceDue',''))" 2>/dev/null || echo "")
  if [[ "$balance_after" != "$balance_due" ]]; then
    fail "Step 13 — Expected balance unchanged by the decline (was ${balance_due}, now ${balance_after})"
    return 1
  fi
  pass "Step 13 — Booking ${booking_id} stayed CHECKED_IN after the decline, balance unchanged (${balance_after}) — retryable"

  resp=$(curl -s -w '\n%{http_code}' "http://localhost:${GW_PORT}/api/v1/rooms/board" \
    -H "Authorization: Bearer ${HOUSEKEEPING_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" == "200" ]] && echo "$body" | python3 -c "
import sys, json
board = json.load(sys.stdin)
for floor in board:
    for room in floor.get('rooms', []):
        if room.get('roomId') == '${room_id}':
            sys.exit(0 if room.get('status') == 'OCCUPIED' else 1)
sys.exit(1)
" 2>/dev/null; then
    pass "Step 13 — Room ${room_id} remains OCCUPIED after the decline"
  else
    fail "Step 13 — Room ${room_id} was not OCCUPIED on the board after the decline"
  fi
}

# ── Step 14: Room board lifecycle (layer 2b) ─────────────────────────────────
# book -> confirm -> check-in -> board shows OCCUPIED -> check-out -> DIRTY ->
# housekeeping cleans -> VACANT_CLEAN (spec.md Story 1-4, quickstart.md's own
# end-to-end scenario).
board_room_entry() {
  # $1 = JSON board response, $2 = roomId -> prints that room's JSON object, or "" if absent.
  echo "$1" | python3 -c "
import sys, json
board = json.load(sys.stdin)
room_id = sys.argv[1]
for floor in board:
    for room in floor.get('rooms', []):
        if room.get('roomId') == room_id:
            print(json.dumps(room))
            sys.exit(0)
print('')
" "$2" 2>/dev/null
}

step14_room_board_lifecycle() {
  info "Step 14 — Room board lifecycle: check-in -> board -> check-out -> housekeeping clean"

  local check_in="2030-03-10" check_out="2030-03-12"
  local resp http_code body room_id

  # Room search (FR-002) only excludes a calendar conflict or MAINTENANCE — it
  # deliberately does NOT exclude a currently OCCUPIED/DIRTY room from a *future*
  # date range, since that's a separate concern from today's housekeeping state.
  # Check-in's own precondition is stricter (room must be VACANT_CLEAN right now),
  # so this step picks its room from the board by actual current status, not from
  # the availability search.
  resp=$(curl -s -w '\n%{http_code}' "http://localhost:${GW_PORT}/api/v1/rooms/board" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "200" ]]; then
    fail "Step 14 — Board fetch failed: expected 200, got ${http_code}. Body: ${body}"
    return 1
  fi

  room_id=$(echo "$body" | python3 -c "
import sys, json
board = json.load(sys.stdin)
for floor in board:
    for room in floor.get('rooms', []):
        if room.get('status') == 'VACANT_CLEAN':
            print(room['roomId'])
            sys.exit(0)
print('')
" 2>/dev/null || echo "")
  if [[ -z "$room_id" ]]; then
    fail "Step 14 — No VACANT_CLEAN room found on the board"
    return 1
  fi

  resp=$(curl -s -w '\n%{http_code}' \
    -X POST "http://localhost:${GW_PORT}/api/v1/bookings" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" \
    -H "Content-Type: application/json" \
    -d "{\"roomId\":\"${room_id}\",\"checkIn\":\"${check_in}\",\"checkOut\":\"${check_out}\",\"firstName\":\"E2E\",\"lastName\":\"Lifecycle Guest\",\"govIdLast4\":\"1234\",\"dateOfBirth\":\"1990-05-17\",\"guestPhone\":\"+15555550102\"}" \
    2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "201" ]]; then
    fail "Step 14 — Booking submission failed: expected 201, got ${http_code}. Body: ${body}"
    return 1
  fi

  # No card, no polling -- the 201 response already IS CONFIRMED (FR-020).
  local booking_id status
  booking_id=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('bookingId',''))" 2>/dev/null || echo "")
  status=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('status',''))" 2>/dev/null || echo "")
  if [[ -z "$booking_id" ]]; then
    fail "Step 14 — No bookingId in response: ${body}"
    return 1
  fi
  if [[ "$status" != "CONFIRMED" ]]; then
    fail "Step 14 — Expected status CONFIRMED directly in the 201 response, got ${status}"
    return 1
  fi

  # check-in (FRONT_DESK)
  resp=$(curl -s -w '\n%{http_code}' \
    -X POST "http://localhost:${GW_PORT}/api/v1/bookings/${booking_id}/check-in" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "200" ]]; then
    fail "Step 14 — check-in failed: expected 200, got ${http_code}. Body: ${body}"
    return 1
  fi
  pass "Step 14 — Booking ${booking_id} checked in (room ${room_id})"

  # board (HOUSEKEEPING) shows OCCUPIED with the guest's name
  resp=$(curl -s -w '\n%{http_code}' "http://localhost:${GW_PORT}/api/v1/rooms/board" \
    -H "Authorization: Bearer ${HOUSEKEEPING_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "200" ]]; then
    fail "Step 14 — Board fetch failed after check-in: expected 200, got ${http_code}. Body: ${body}"
    return 1
  fi
  local entry
  entry=$(board_room_entry "$body" "$room_id")
  if ! echo "$entry" | python3 -c "
import sys, json
e = json.load(sys.stdin)
sys.exit(0 if e.get('status') == 'OCCUPIED' and e.get('guestName') == 'E2E Lifecycle Guest' and e.get('hasBalanceDue') is True else 1)
" 2>/dev/null; then
    fail "Step 14 — Board did not show room ${room_id} as OCCUPIED with hasBalanceDue=true (room cost alone, no charges yet): ${entry}"
    return 1
  fi
  pass "Step 14 — Board shows room ${room_id} OCCUPIED with guest E2E Lifecycle Guest, hasBalanceDue=true"

  # check-out (FRONT_DESK) -- room cost alone now creates a balance, so this
  # needs a card and goes through CHECKOUT_PENDING, unlike the direct
  # zero-balance checkout this step used before the 2026-10-31 rework.
  resp=$(curl -s -w '\n%{http_code}' \
    -X POST "http://localhost:${GW_PORT}/api/v1/bookings/${booking_id}/check-out" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" \
    -H "Content-Type: application/json" \
    -d "{\"card\":{\"cardNumber\":\"${CARD_PAN}\",\"expiry\":\"12/50\",\"cvv\":\"123\",\"cardholderName\":\"E2E Lifecycle Guest\"}}" \
    2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "200" ]]; then
    fail "Step 14 — Checkout submission failed: expected 200, got ${http_code}. Body: ${body}"
    return 1
  fi
  status=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('status',''))" 2>/dev/null || echo "")
  if [[ "$status" != "CHECKOUT_PENDING" ]]; then
    fail "Step 14 — Expected CHECKOUT_PENDING immediately after submitting the checkout charge, got ${status}"
    return 1
  fi

  local max=60 elapsed=0 interval=3
  while [[ $elapsed -lt $max ]]; do
    resp=$(curl -s -w '\n%{http_code}' "http://localhost:${GW_PORT}/api/v1/bookings/${booking_id}" \
      -H "Authorization: Bearer ${FRONT_DESK_JWT}" 2>/dev/null)
    http_code=$(echo "$resp" | tail -1)
    body=$(echo "$resp" | sed '$d')
    if [[ "$http_code" == "200" ]]; then
      status=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('status',''))" 2>/dev/null || echo "")
      [[ "$status" == "CHECKED_OUT" ]] && break
    fi
    elapsed=$((elapsed + interval))
    sleep "$interval"
  done
  if [[ "$status" != "CHECKED_OUT" ]]; then
    fail "Step 14 — Booking ${booking_id} did not reach CHECKED_OUT within ${max}s (last status=${status})"
    return 1
  fi
  pass "Step 14 — Booking ${booking_id} checked out (room cost authorized)"

  # board shows DIRTY
  resp=$(curl -s -w '\n%{http_code}' "http://localhost:${GW_PORT}/api/v1/rooms/board" \
    -H "Authorization: Bearer ${HOUSEKEEPING_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  entry=$(board_room_entry "$body" "$room_id")
  if ! echo "$entry" | python3 -c "
import sys, json
e = json.load(sys.stdin)
sys.exit(0 if e.get('status') == 'DIRTY' else 1)
" 2>/dev/null; then
    fail "Step 14 — Board did not show room ${room_id} as DIRTY after check-out: ${entry}"
    return 1
  fi
  pass "Step 14 — Board shows room ${room_id} DIRTY after check-out"

  # housekeeping cleans the room (HOUSEKEEPING)
  resp=$(curl -s -w '\n%{http_code}' \
    -X PATCH "http://localhost:${GW_PORT}/api/v1/rooms/${room_id}/status" \
    -H "Authorization: Bearer ${HOUSEKEEPING_JWT}" \
    -H "Content-Type: application/json" \
    -d '{"status":"VACANT_CLEAN"}' \
    2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "200" ]]; then
    fail "Step 14 — Housekeeping status update failed: expected 200, got ${http_code}. Body: ${body}"
    return 1
  fi

  # board shows VACANT_CLEAN again, no guest details
  resp=$(curl -s -w '\n%{http_code}' "http://localhost:${GW_PORT}/api/v1/rooms/board" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  entry=$(board_room_entry "$body" "$room_id")
  if echo "$entry" | python3 -c "
import sys, json
e = json.load(sys.stdin)
sys.exit(0 if e.get('status') == 'VACANT_CLEAN' and e.get('guestName') is None else 1)
" 2>/dev/null; then
    pass "Step 14 — Housekeeping cleaned room ${room_id}; board shows VACANT_CLEAN again"
  else
    fail "Step 14 — Board did not show room ${room_id} as VACANT_CLEAN with no guest after cleaning: ${entry}"
  fi
}

# ── Step 15: Full stay — book, charge, checkout for the combined balance ────
# quickstart.md's own end-to-end scenario: book (no card) -> confirmed -> check
# in -> add a room-service charge -> check out with a card covering room cost
# + charge -> CHECKED_OUT, room DIRTY.
step15_checkout_with_charge() {
  info "Step 15 — Full stay: book -> check in -> add charge -> checkout for room cost + charge"

  local check_in="2030-04-10" check_out="2030-04-12"
  local resp http_code body room_id

  # This step checks in the room it books, so it needs one that's actually
  # VACANT_CLEAN *right now* — not just free of a date conflict for these
  # dates. A plain availability search (as steps 12/13 use) can return a room
  # that's currently stuck CHECKED_IN from an unrelated date range (step 13's
  # own room, left checked in on purpose by that step's decline scenario) —
  # same reasoning as step 14's own room selection.
  resp=$(curl -s -w '\n%{http_code}' "http://localhost:${GW_PORT}/api/v1/rooms/board" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "200" ]]; then
    fail "Step 15 — Board fetch failed: expected 200, got ${http_code}. Body: ${body}"
    return 1
  fi

  room_id=$(echo "$body" | python3 -c "
import sys, json
board = json.load(sys.stdin)
for floor in board:
    for room in floor.get('rooms', []):
        if room.get('status') == 'VACANT_CLEAN':
            print(room['roomId'])
            sys.exit(0)
print('')
" 2>/dev/null || echo "")
  if [[ -z "$room_id" ]]; then
    fail "Step 15 — No VACANT_CLEAN room found on the board"
    return 1
  fi

  resp=$(curl -s -w '\n%{http_code}' \
    -X POST "http://localhost:${GW_PORT}/api/v1/bookings" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" \
    -H "Content-Type: application/json" \
    -d "{\"roomId\":\"${room_id}\",\"checkIn\":\"${check_in}\",\"checkOut\":\"${check_out}\",\"firstName\":\"E2E\",\"lastName\":\"Full Stay Guest\",\"govIdLast4\":\"1234\",\"dateOfBirth\":\"1990-05-17\",\"guestPhone\":\"+15555550103\"}" \
    2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "201" ]]; then
    fail "Step 15 — Booking submission failed: expected 201, got ${http_code}. Body: ${body}"
    return 1
  fi

  local booking_id room_balance
  booking_id=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('bookingId',''))" 2>/dev/null || echo "")
  room_balance=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('balanceDue',''))" 2>/dev/null || echo "")
  if [[ -z "$booking_id" ]]; then
    fail "Step 15 — No bookingId in response: ${body}"
    return 1
  fi

  resp=$(curl -s -w '\n%{http_code}' \
    -X POST "http://localhost:${GW_PORT}/api/v1/bookings/${booking_id}/check-in" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  if [[ "$http_code" != "200" ]]; then
    fail "Step 15 — check-in failed: expected 200, got ${http_code}"
    return 1
  fi

  resp=$(curl -s -w '\n%{http_code}' \
    -X POST "http://localhost:${GW_PORT}/api/v1/bookings/${booking_id}/charges" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" \
    -H "Content-Type: application/json" \
    -d '{"type":"ROOM_SERVICE","description":"E2E club sandwich","amount":18.50}' \
    2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "201" ]]; then
    fail "Step 15 — Add charge failed: expected 201, got ${http_code}. Body: ${body}"
    return 1
  fi

  resp=$(curl -s -w '\n%{http_code}' "http://localhost:${GW_PORT}/api/v1/bookings/${booking_id}" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" 2>/dev/null)
  body=$(echo "$resp" | sed '$d')
  # The 18.50 extra carries 6% sales tax (1.11), so it adds 19.61 to the balance.
  local expected_balance
  expected_balance=$(python3 -c "print(round(float('${room_balance}') + 19.61, 2))" 2>/dev/null || echo "")
  local actual_balance
  actual_balance=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('balanceDue',''))" 2>/dev/null || echo "")
  if [[ "$actual_balance" != "$expected_balance" ]]; then
    fail "Step 15 — Expected combined balance ${expected_balance} (room cost + charge), got ${actual_balance}"
    return 1
  fi
  pass "Step 15 — Booking ${booking_id} balance after charge: ${actual_balance} (room cost + charge)"

  # The itemized bill: cost-coded lines, taxes, and a grand total that is exactly the balance to be charged.
  resp=$(curl -s -w '\n%{http_code}' "http://localhost:${GW_PORT}/api/v1/bookings/${booking_id}/bill" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "200" ]]; then
    fail "Step 15 — GET bill failed: expected 200, got ${http_code}. Body: ${body}"
    return 1
  fi
  if ! echo "$body" | python3 -c "
import sys, json
from decimal import Decimal
b = json.load(sys.stdin, parse_float=Decimal)
codes = [l['costCode'] for l in b['lines']]
ok = codes == ['ROOM', 'SVC', 'EXTRA_ROOM_SERVICE', 'TAX_SALES', 'TAX_OCC']
ok = ok and b['grandTotal'] == Decimal('${actual_balance}')
ok = ok and sum(l['amount'] for l in b['lines']) == b['grandTotal']
ok = ok and sum(l['amount'] for l in b['lines'] if l['tax']) == b['totalTax']
sys.exit(0 if ok else 1)
" 2>/dev/null; then
    fail "Step 15 — Bill does not match the balance (${actual_balance}) or its own lines: ${body}"
    return 1
  fi
  pass "Step 15 — GET bill: ROOM, SVC, extra, TAX_SALES, TAX_OCC; grand total ${actual_balance} equals the balance to charge"

  resp=$(curl -s -w '\n%{http_code}' \
    -X POST "http://localhost:${GW_PORT}/api/v1/bookings/${booking_id}/check-out" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" \
    -H "Content-Type: application/json" \
    -d "{\"card\":{\"cardNumber\":\"${CARD_PAN}\",\"expiry\":\"12/50\",\"cvv\":\"123\",\"cardholderName\":\"E2E Full Stay Guest\"}}" \
    2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "200" ]]; then
    fail "Step 15 — Checkout submission failed: expected 200, got ${http_code}. Body: ${body}"
    return 1
  fi

  local status=""
  local max=60 elapsed=0 interval=3
  while [[ $elapsed -lt $max ]]; do
    resp=$(curl -s -w '\n%{http_code}' "http://localhost:${GW_PORT}/api/v1/bookings/${booking_id}" \
      -H "Authorization: Bearer ${FRONT_DESK_JWT}" 2>/dev/null)
    http_code=$(echo "$resp" | tail -1)
    body=$(echo "$resp" | sed '$d')
    if [[ "$http_code" == "200" ]]; then
      status=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('status',''))" 2>/dev/null || echo "")
      [[ "$status" == "CHECKED_OUT" ]] && break
    fi
    elapsed=$((elapsed + interval))
    sleep "$interval"
  done
  if [[ "$status" != "CHECKED_OUT" ]]; then
    fail "Step 15 — Booking ${booking_id} did not reach CHECKED_OUT within ${max}s (last status=${status})"
    return 1
  fi
  pass "Step 15 — Booking ${booking_id} checked out for the combined balance (room cost + charge)"

  resp=$(curl -s -w '\n%{http_code}' "http://localhost:${GW_PORT}/api/v1/rooms/board" \
    -H "Authorization: Bearer ${HOUSEKEEPING_JWT}" 2>/dev/null)
  body=$(echo "$resp" | sed '$d')
  local entry
  entry=$(board_room_entry "$body" "$room_id")
  if echo "$entry" | python3 -c "
import sys, json
e = json.load(sys.stdin)
sys.exit(0 if e.get('status') == 'DIRTY' else 1)
" 2>/dev/null; then
    pass "Step 15 — Room ${room_id} is DIRTY after the full-stay checkout"
  else
    fail "Step 15 — Room ${room_id} was not DIRTY after the full-stay checkout: ${entry}"
  fi

  # Admin dashboard: ADMIN only, built from the stored bill through reporting-service's read-only booking connection.
  resp=$(curl -s -w '\n%{http_code}' \
    "http://localhost:${GW_PORT}/api/v1/reports/dashboard?from=${check_in}&to=${check_out}" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  if [[ "$http_code" != "403" ]]; then
    fail "Step 15 — Dashboard as FRONT_DESK: expected 403, got ${http_code}"
    return 1
  fi
  # Sales and revenue are dated by when the payment was charged (today, UTC), not by the stay's planned
  # dates, so they are read over a 3-day window around today. Guests are counted by stay dates, so
  # guestCount is read over the stay itself.
  local win_from win_to
  win_from=$(python3 -c "import datetime as d; print(d.datetime.now(d.timezone.utc).date() - d.timedelta(days=1))")
  win_to=$(python3 -c "import datetime as d; print(d.datetime.now(d.timezone.utc).date() + d.timedelta(days=1))")
  resp=$(curl -s -w '\n%{http_code}' \
    "http://localhost:${GW_PORT}/api/v1/reports/dashboard?from=${win_from}&to=${win_to}" \
    -H "Authorization: Bearer ${ADMIN_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "200" ]]; then
    fail "Step 15 — Dashboard as ADMIN: expected 200, got ${http_code}. Body: ${body}"
    return 1
  fi
  if echo "$body" | python3 -c "
import sys, json
from decimal import Decimal
d = json.load(sys.stdin, parse_float=Decimal)
ok = d['salesCount'] >= 1
ok = ok and d['revenueInclTax'] >= Decimal('${actual_balance}')           # this stay's bill is in there
ok = ok and d['revenueInclTax'] == d['revenueExclTax'] + d['taxCollected']
ok = ok and d['netSales'] == d['revenueExclTax'] - d['expenditure']
ok = ok and d['taxCollected'] > 0 and len(d['daily']) == 3
sys.exit(0 if ok else 1)
" 2>/dev/null; then
    pass "Step 15 — Dashboard: ADMIN 200 with this stay's bill in the totals on the day it was charged; FRONT_DESK 403"
  else
    fail "Step 15 — Dashboard sales figures are wrong: ${body}"
    return 1
  fi
  resp=$(curl -s -w '\n%{http_code}' \
    "http://localhost:${GW_PORT}/api/v1/reports/dashboard?from=${check_in}&to=${check_out}" \
    -H "Authorization: Bearer ${ADMIN_JWT}" 2>/dev/null)
  body=$(echo "$resp" | sed '$d')
  if echo "$body" | python3 -c "
import sys, json
d = json.load(sys.stdin)
sys.exit(0 if d['guestCount'] >= 1 else 1)
" 2>/dev/null; then
    pass "Step 15 — Dashboard: the stay's dates count at least one guest"
  else
    fail "Step 15 — Dashboard guest count is wrong for the stay dates: ${body}"
  fi
}

# ── Cleanup ───────────────────────────────────────────────────────────────────
cleanup() {
  # kind mode never created that container (the mock runs in the cluster), so it must not remove a
  # docker-compose auth-service that happens to be running on the same machine.
  if [[ "${TARGET}" != "kind" ]]; then
    info "Cleaning up auth-service mock container"
    docker rm -f "${AUTH_CONTAINER}" 2>/dev/null || true
  fi
  [[ -n "${E2E_KEY_DIR:-}" ]] && rm -rf "${E2E_KEY_DIR}"
  # Root-cause fix (layer 2c): only restore what this script itself preempted --
  # if docker-compose.yml's standing auth-mock service was already running
  # before setup_auth_mock replaced it, bring it back; if nothing was there
  # (e.g. a bare docker-compose stack with no frontend layer, or already torn
  # down), there's nothing to restore and this is a no-op either way.
  if [[ "${PREEXISTING_AUTH_MOCK:-0}" == "1" ]]; then
    info "Restoring the pre-existing auth-mock container this run replaced"
    docker compose -f "${COMPOSE_FILE}" up -d auth-mock 2>/dev/null || true
  fi
  if [[ "${TARGET}" == "kind" ]]; then
    info "Stopping kubectl port-forwards"
    for pid in "${PF_PIDS[@]:-}"; do
      kill "$pid" 2>/dev/null || true
    done
  fi
}
trap cleanup EXIT

# ── Step 16: Front office (layer 2d) — a guest books with no token; staff board shows ONLINE ──
# Guest route needs no JWT and the board badges it ONLINE. Staff route with no JWT is 401.
# Check-in is today (UTC, matching booking-service's LocalDate.now() in its container),
# so the booking shows as arriving on the board.
step16_online_booking_and_staff_guard() {
  info "Step 16 — Guest books with no token; board shows ONLINE; staff route without token is 401"

  local check_in check_out resp http_code body room_id
  check_in=$(date -u +%F)
  check_out=$(python3 -c "import datetime;print(datetime.datetime.utcnow().date()+datetime.timedelta(days=1))")

  resp=$(curl -s -w '\n%{http_code}' \
    "http://localhost:${GW_PORT}/api/v1/public/availability?checkIn=${check_in}&checkOut=${check_out}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "200" ]]; then
    fail "Step 16 — Public availability failed without a token: expected 200, got ${http_code}. Body: ${body}"
    return 1
  fi
  room_id=$(echo "$body" | python3 -c "import sys,json; rooms=json.load(sys.stdin)['rooms']; print(rooms[0]['roomId'] if rooms else '')" 2>/dev/null || echo "")
  if [[ -z "$room_id" ]]; then
    fail "Step 16 — No room free for today to ${check_out} (public availability)"
    return 1
  fi

  # A guest booking must carry a card (checked, never charged). Without one: 400, nothing created.
  resp=$(curl -s -w '\n%{http_code}' \
    -X POST "http://localhost:${GW_PORT}/api/v1/public/bookings" \
    -H "Content-Type: application/json" \
    -d "{\"roomId\":\"${room_id}\",\"checkIn\":\"${check_in}\",\"checkOut\":\"${check_out}\",\"firstName\":\"E2E\",\"lastName\":\"Online Guest\",\"govIdLast4\":\"1234\",\"dateOfBirth\":\"1990-05-17\",\"guestPhone\":\"+15555550199\"}" \
    2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  if [[ "$http_code" != "400" ]]; then
    fail "Step 16 — Guest booking without a card: expected 400, got ${http_code}"
    return 1
  fi

  # No Authorization header at all: the guest route is public. The card check is switched off in
  # CI (card-validation.enabled=false), so a well-formed card passes without Mastercard credentials.
  resp=$(curl -s -w '\n%{http_code}' \
    -X POST "http://localhost:${GW_PORT}/api/v1/public/bookings" \
    -H "Content-Type: application/json" \
    -d "{\"roomId\":\"${room_id}\",\"checkIn\":\"${check_in}\",\"checkOut\":\"${check_out}\",\"firstName\":\"E2E\",\"lastName\":\"Online Guest\",\"govIdLast4\":\"1234\",\"dateOfBirth\":\"1990-05-17\",\"guestPhone\":\"+15555550199\",\"guestEmail\":\"e2e-online@example.com\",\"adults\":1,\"children\":0,\"card\":{\"cardNumber\":\"4111111111111111\",\"expiry\":\"12/30\",\"cvv\":\"123\",\"cardholderName\":\"E2E Online Guest\"}}" \
    2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "201" ]]; then
    fail "Step 16 — Guest booking without a token: expected 201, got ${http_code}. Body: ${body}"
    return 1
  fi
  local booking_id payable
  booking_id=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('bookingId',''))" 2>/dev/null || echo "")
  payable=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin).get('payAtCheckout',''))" 2>/dev/null || echo "")
  if [[ -z "$booking_id" || "$payable" != "True" ]]; then
    fail "Step 16 — Expected a bookingId and payAtCheckout=true, got: ${body}"
    return 1
  fi

  # The itemized estimate: the public estimate route (no token), the booking's own response and the checkout
  # bill all come from the one calculation, so they agree. A guest's stay of 1 night here has no extras.
  local booked_total booked_codes est_total est_codes
  booked_total=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin)['estimate']['estimatedTotal'])" 2>/dev/null || echo "")
  booked_codes=$(echo "$body" | python3 -c "import sys,json; print(','.join(l['costCode'] for l in json.load(sys.stdin)['estimate']['lines']))" 2>/dev/null || echo "")
  resp=$(curl -s -w '\n%{http_code}' \
    "http://localhost:${GW_PORT}/api/v1/public/estimate?roomId=${room_id}&checkIn=${check_in}&checkOut=${check_out}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "200" ]]; then
    fail "Step 16 — Public estimate without a token: expected 200, got ${http_code}. Body: ${body}"
    return 1
  fi
  est_total=$(echo "$body" | python3 -c "import sys,json; print(json.load(sys.stdin)['estimate']['estimatedTotal'])" 2>/dev/null || echo "")
  est_codes=$(echo "$body" | python3 -c "import sys,json; print(','.join(l['costCode'] for l in json.load(sys.stdin)['estimate']['lines']))" 2>/dev/null || echo "")
  if [[ -n "$est_total" && "$est_total" == "$booked_total" && "$est_codes" == "ROOM,SVC,TAX_SALES,TAX_OCC" && "$est_codes" == "$booked_codes" ]]; then
    pass "Step 16 — Estimate (no token) lists ${est_codes} and matches the booking response: total ${est_total}"
  else
    fail "Step 16 — Estimate mismatch: estimate route ${est_codes} ${est_total}, booking response ${booked_codes} ${booked_total}"
    return 1
  fi

  # The confirmation email (notification-service, via booking.confirmed) lists the same lines and total.
  local max=30 interval=2 elapsed=0 mail_count=0
  while [[ $elapsed -lt $max ]]; do
    mail_count=$(run_cockroach_sql \
      "SELECT count(*) FROM notification_service.notification_records WHERE event_type = 'BookingConfirmed' AND content LIKE '%${booking_id}%' AND content LIKE '%TAX_SALES%' AND content LIKE '%Estimated total: ${est_total}%';" \
      2>/dev/null | tail -1 | tr -d '[:space:]')
    if [[ "${mail_count:-0}" =~ ^[0-9]+$ && "${mail_count}" -ge 1 ]]; then
      break
    fi
    sleep "$interval"
    elapsed=$((elapsed + interval))
  done
  if [[ "${mail_count:-0}" =~ ^[0-9]+$ && "${mail_count}" -ge 1 ]]; then
    pass "Step 16 — Confirmation email recorded (notification_service.notification_records) with the estimated lines and total ${est_total}"
  else
    fail "Step 16 — No BookingConfirmed email record for booking ${booking_id} with total ${est_total} after ${max}s"
    return 1
  fi

  # The board, read by staff, shows the booking as ONLINE on that room.
  resp=$(curl -s -w '\n%{http_code}' "http://localhost:${GW_PORT}/api/v1/rooms/board" \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" 2>/dev/null)
  http_code=$(echo "$resp" | tail -1)
  body=$(echo "$resp" | sed '$d')
  if [[ "$http_code" != "200" ]]; then
    fail "Step 16 — Board fetch failed: expected 200, got ${http_code}. Body: ${body}"
    return 1
  fi
  local entry
  entry=$(board_room_entry "$body" "$room_id")
  if echo "$entry" | python3 -c "
import sys, json
e = json.load(sys.stdin)
sys.exit(0 if e.get('arrivingBookingSource') == 'ONLINE' else 1)
" 2>/dev/null; then
    pass "Step 16 — Guest booking ${booking_id} made with no token; staff board shows it as ONLINE"
  else
    fail "Step 16 — Board entry for room ${room_id} does not show arrivingBookingSource=ONLINE: ${entry}"
  fi

  # A staff route with no token is still rejected.
  http_code=$(curl -s -o /dev/null -w '%{http_code}' "http://localhost:${GW_PORT}/api/v1/rooms/board" 2>/dev/null)
  if [[ "$http_code" == "401" ]]; then
    pass "Step 16 — Staff board with no token returns 401"
  else
    fail "Step 16 — Staff board with no token: expected 401, got ${http_code}"
  fi
}

# ── Step 17: booking-service checks the JWT itself (bypassing the gateway) ─────
# booking-service is published on :8093 in compose. A caller that skips api-gateway must still be
# stopped: no token, a role header with no token, or a token signed by some other key is 401; a valid
# token with the wrong role is 403 (and a role header cannot upgrade it); the right role gets through.
step17_booking_service_verifies_jwt() {
  local base="http://localhost:8093" http_code forged_dir forged_jwt
  forged_dir=$(mktemp -d)
  openssl genrsa -out "${forged_dir}/private.pem" 2048 >/dev/null 2>&1
  forged_jwt=$(E2E_KEY_DIR="${forged_dir}" make_jwt "attacker" "ROLE_ADMIN" "")
  rm -rf "${forged_dir}"

  check_status() {
    local label=$1 expected=$2
    shift 2
    http_code=$(curl -s -o /dev/null -w '%{http_code}' "$@" 2>/dev/null)
    if [[ "$http_code" == "$expected" ]]; then
      pass "Step 17 — booking-service direct: ${label} returns ${expected}"
    else
      fail "Step 17 — booking-service direct: ${label}: expected ${expected}, got ${http_code}"
    fi
  }

  check_status "no token" 401 "${base}/api/v1/rooms/board"
  check_status "X-User-Role: ADMIN header, no token" 401 -H "X-User-Role: ADMIN" "${base}/api/v1/rooms/board"
  check_status "token signed by another key (claims ADMIN)" 401 \
    -H "Authorization: Bearer ${forged_jwt}" "${base}/api/v1/rooms/board"
  check_status "housekeeping token on POST /bookings (header claims ADMIN)" 403 \
    -X POST -H "Authorization: Bearer ${HOUSEKEEPING_JWT}" -H "X-User-Role: ADMIN" \
    -H "Content-Type: application/json" -d '{}' "${base}/api/v1/bookings"
  check_status "front desk token on the board" 200 \
    -H "Authorization: Bearer ${FRONT_DESK_JWT}" "${base}/api/v1/rooms/board"
}

# ── Step 18: Void a payment (merchant API) ────────────────────────────────────
# A merchant submits a payment, it is AUTHORIZED, then voids it through the gateway: 200 VOIDED, a second void
# changes nothing (still 200 VOIDED), a refund is 409 (it never settled), a front desk user is 403, the card's
# credit comes back, and settlement records it as VOIDED so it will never be captured.
step18_void_payment() {
  info "Step 18 — Voiding an authorized payment"

  local base="http://localhost:${GW_PORT}/api/v1/transactions" resp body code id status credit_before credit_held credit_after settle
  resp=$(curl -s -w '\n%{http_code}' -X POST "${base}" \
    -H "Authorization: Bearer ${MERCHANT_JWT}" -H "Content-Type: application/json" \
    -d '{"cardNumber":"4111111111111111","cardExpiry":"12/50","cvv":"123","cardholderName":"E2E Void","amount":"10.00","currencyCode":"USD"}' 2>/dev/null)
  code=$(echo "$resp" | tail -1)
  id=$(echo "$resp" | sed '$d' | python3 -c "import sys,json; print(json.load(sys.stdin).get('transactionId',''))" 2>/dev/null || echo "")
  if [[ "$code" != "201" || -z "$id" ]]; then
    fail "Step 18 — Payment submission: expected 201 with a transactionId, got ${code}"
    return 1
  fi

  local elapsed=0
  while [[ $elapsed -lt 60 ]]; do
    status=$(curl -s "${base}/${id}" -H "Authorization: Bearer ${MERCHANT_JWT}" 2>/dev/null \
      | python3 -c "import sys,json; print(json.load(sys.stdin).get('status',''))" 2>/dev/null || echo "")
    [[ "$status" == "AUTHORIZED" ]] && break
    elapsed=$((elapsed + 3)); sleep 3
  done
  if [[ "$status" != "AUTHORIZED" ]]; then
    fail "Step 18 — Payment ${id} did not reach AUTHORIZED (status=${status})"
    return 1
  fi

  card_credit() {
    run_cockroach_sql "SELECT c.available_credit FROM authorization_service.card_accounts c JOIN transaction_service.transactions t ON t.card_token = c.card_token WHERE t.id = '${id}';" \
      2>/dev/null | tail -1 | tr -d '[:space:]'
  }
  credit_held=$(card_credit)

  call() { curl -s -w '\n%{http_code}' -X POST "${base}/${id}/$1" -H "Authorization: Bearer $2" 2>/dev/null; }
  status_of() { echo "$1" | sed '$d' | python3 -c "import sys,json; print(json.load(sys.stdin).get('status',''))" 2>/dev/null || echo ""; }

  resp=$(call void "${MERCHANT_JWT}")
  if [[ "$(echo "$resp" | tail -1)" == "200" && "$(status_of "$resp")" == "VOIDED" ]]; then
    pass "Step 18 — Void returned 200 VOIDED"
  else
    fail "Step 18 — Void: expected 200 VOIDED, got $(echo "$resp" | tail -1) $(echo "$resp" | sed '$d')"
  fi

  resp=$(call void "${MERCHANT_JWT}")
  if [[ "$(echo "$resp" | tail -1)" == "200" && "$(status_of "$resp")" == "VOIDED" ]]; then
    pass "Step 18 — A second void changed nothing (200 VOIDED)"
  else
    fail "Step 18 — Second void: expected 200 VOIDED, got $(echo "$resp" | tail -1)"
  fi

  resp=$(call refund "${MERCHANT_JWT}")
  if [[ "$(echo "$resp" | tail -1)" == "409" ]]; then
    pass "Step 18 — Refund of a voided payment returned 409"
  else
    fail "Step 18 — Refund of a voided payment: expected 409, got $(echo "$resp" | tail -1)"
  fi

  resp=$(call void "${FRONT_DESK_JWT}")
  if [[ "$(echo "$resp" | tail -1)" == "403" ]]; then
    pass "Step 18 — Front desk cannot void (403)"
  else
    fail "Step 18 — Front desk void: expected 403, got $(echo "$resp" | tail -1)"
  fi

  elapsed=0; credit_after=""
  while [[ $elapsed -lt 45 ]]; do
    credit_after=$(card_credit)
    python3 -c "import sys; sys.exit(0 if abs(float('${credit_after:-0}') - float('${credit_held:-0}') - 10.0) < 0.001 else 1)" 2>/dev/null && break
    elapsed=$((elapsed + 3)); sleep 3
  done
  if python3 -c "import sys; sys.exit(0 if abs(float('${credit_after:-0}') - float('${credit_held:-0}') - 10.0) < 0.001 else 1)" 2>/dev/null; then
    pass "Step 18 — The hold was released: available credit went ${credit_held} to ${credit_after}"
  else
    fail "Step 18 — Available credit did not come back (held ${credit_held}, now ${credit_after})"
  fi

  elapsed=0; settle=""
  while [[ $elapsed -lt 45 ]]; do
    settle=$(run_cockroach_sql "SELECT status FROM settlement_service.settlement_transactions WHERE transaction_id = '${id}';" \
      2>/dev/null | tail -1 | tr -d '[:space:]')
    [[ "$settle" == "VOIDED" ]] && break
    elapsed=$((elapsed + 3)); sleep 3
  done
  if [[ "$settle" == "VOIDED" ]]; then
    pass "Step 18 — Settlement recorded the payment as VOIDED (it will not be captured)"
  else
    fail "Step 18 — Settlement status for ${id}: expected VOIDED, got ${settle:-none}"
  fi
}

# ── Step 19: A bad amount is refused with 400 and nothing is stored ───────────
# A negative amount must never reach authorization (it would add credit). The gateway answers 400 with the
# fixed message, no transaction row exists for it, and the same goes for zero, 3 decimals and an unknown currency.
step19_bad_amount_is_400() {
  info "Step 19 — Bad amounts are refused with 400"

  local holder="E2E BadAmount $(date +%s)-${RANDOM}" body code count
  local cases=("-1000.00|USD|greater than 0" "0|USD|greater than 0" "10.123|USD|at most 2 decimal places" "10.00|EUR|not supported")
  local c amount currency expect
  for c in "${cases[@]}"; do
    IFS='|' read -r amount currency expect <<< "$c"
    local resp
    resp=$(curl -s -w '\n%{http_code}' -X POST "http://localhost:${GW_PORT}/api/v1/transactions" \
      -H "Authorization: Bearer ${MERCHANT_JWT}" -H "Content-Type: application/json" \
      -d "{\"cardNumber\":\"4111111111111111\",\"cardExpiry\":\"12/50\",\"cvv\":\"123\",\"cardholderName\":\"${holder}\",\"amount\":\"${amount}\",\"currencyCode\":\"${currency}\"}" 2>/dev/null)
    code=$(echo "$resp" | tail -1)
    body=$(echo "$resp" | sed '$d')
    if [[ "$code" == "400" && "$body" == *"${expect}"* ]]; then
      pass "Step 19 — amount ${amount} ${currency} returns 400 (${expect})"
    else
      fail "Step 19 — amount ${amount} ${currency}: expected 400 with '${expect}', got ${code}: ${body}"
    fi
  done

  count=$(run_cockroach_sql \
    "SELECT count(*) FROM transaction_service.transactions WHERE cardholder_name = '${holder}';" \
    2>/dev/null | tail -1 | tr -d '[:space:]')
  if [[ "${count:-x}" == "0" ]]; then
    pass "Step 19 — Nothing was stored for any of the refused amounts"
  else
    fail "Step 19 — Expected no transaction for ${holder}, found ${count:-unknown}"
  fi
}

# ── Summary ───────────────────────────────────────────────────────────────────
print_summary() {
  echo ""
  echo -e "${BOLD}═══════════════════════════════════════════════════${NC}"
  echo -e "${BOLD}  End-to-End Test Summary${NC}"
  echo -e "${BOLD}═══════════════════════════════════════════════════${NC}"
  for r in "${RESULTS[@]}"; do
    if [[ "$r" == PASS* ]]; then
      echo -e "  ${GREEN}${r}${NC}"
    else
      echo -e "  ${RED}${r}${NC}"
    fi
  done
  echo -e "${BOLD}═══════════════════════════════════════════════════${NC}"
  if [[ $FAILED -eq 0 ]]; then
    echo -e "  ${GREEN}${BOLD}Overall: PASS${NC}"
  else
    echo -e "  ${RED}${BOLD}Overall: FAIL${NC}"
  fi
  echo -e "${BOLD}═══════════════════════════════════════════════════${NC}"
  return $FAILED
}

# ── Main ──────────────────────────────────────────────────────────────────────
main() {
  echo -e "${BOLD}Credit Card Payment Gateway — E2E Integration Tests${NC}"
  echo "Date: $(date -u +"%Y-%m-%dT%H:%M:%SZ")"
  echo ""

  check_prereqs

  step1_start_services
  step2_health_checks

  # Allow 15 s for the transaction-service circuit breaker to recover.
  # grpc-spring-boot-starter probes the gRPC channel during startup; those
  # UNAVAILABLE errors accumulate as CB failures while transaction-service is
  # initialising. With waitDurationInOpenState=10s the CB moves to HALF_OPEN
  # automatically, so by the time Step 4 fires the first probe request
  # succeeds and the CB closes immediately.
  info "Waiting 15s for circuit breaker cooldown after service startup"
  sleep 15

  seed_card_account
  seed_cardholder_contact
  setup_auth_mock

  step3_obtain_jwt
  step4_submit_payment
  step5_poll_status
  step5b_idempotent_replay
  step6_pan_scan
  step7_rate_limit
  step8_circuit_breaker
  step9_reporting_query
  step10_settlement
  step11_fraud_and_notification_records
  step12_booking_confirmed
  step13_checkout_declined
  step14_room_board_lifecycle
  step15_checkout_with_charge
  step16_online_booking_and_staff_guard
  step17_booking_service_verifies_jwt
  step18_void_payment
  step19_bad_amount_is_400

  print_summary
}

main "$@"
