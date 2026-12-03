#!/bin/bash
# LOCAL MOCK ONLY. Tells mastercard-gateway-mock to DECLINE one documented test card.
#
# Why this is needed: with PAYMENT_PROCESSOR=mastercard the services send the gateway the card's Vault token
# (spec 014 phase 2), not a card number. Tokens are deterministic per card but depend on this Vault's key, so
# they cannot be written into a static mapping. This script asks Vault for the decline card's token, the same
# way dev-seed does for the seeded card, and registers one WireMock stub keyed to that token. The mock never
# receives or stores a card number, only the token the services already send.
#
# Every other AUTHORIZE is approved by the static mapping (so the seeded card 4111111111111111 is approved).
# Re-running replaces the same stub (fixed id), so it is safe to repeat. The stub lives in the mock's memory:
# after restarting only the mock, run this service again.
set -euo pipefail

DECLINE_PAN="${MOCK_DECLINE_PAN:-4000000000000002}"
MOCK="https://mastercard-gateway-mock:8443"
CA="/tls/mock.crt"
STUB_ID="5d8a2e1c-0c3b-4c75-9b3e-7a1f0d6c9e01"

echo "[mastercard-gateway-mock-seed] waiting for the MOCK admin API..."
for _ in $(seq 1 60); do
  curl -sf --cacert "$CA" "$MOCK/__admin/mappings" >/dev/null 2>&1 && break
  sleep 2
done
curl -sf --cacert "$CA" "$MOCK/__admin/mappings" >/dev/null || { echo "mock never became ready" >&2; exit 1; }

PAN_B64=$(printf '%s' "$DECLINE_PAN" | base64 | tr -d '\n')
CTX_B64=$(printf '%s' "credit-card-pan" | base64 | tr -d '\n')
RESPONSE=$(curl -sf -X POST \
  -H "X-Vault-Token: ${VAULT_DEV_ROOT_TOKEN}" \
  -d "{\"plaintext\":\"${PAN_B64}\",\"context\":\"${CTX_B64}\"}" \
  http://vault:8200/v1/transit/encrypt/card-pan-key)
TOKEN=$(printf '%s' "$RESPONSE" | sed -n 's/.*"ciphertext":"\([^"]*\)".*/\1/p')
if [ -z "$TOKEN" ]; then
  echo "[mastercard-gateway-mock-seed] could not obtain a card token from Vault" >&2
  exit 1
fi

# Replace-by-id: PUT only updates an existing stub (404 on the first run), so delete (a 404 is fine) then POST.
curl -s -o /dev/null --cacert "$CA" -X DELETE "$MOCK/__admin/mappings/${STUB_ID}" || true
curl -sf --cacert "$CA" -X POST "$MOCK/__admin/mappings" -H 'Content-Type: application/json' -d "{
  \"id\": \"${STUB_ID}\",
  \"name\": \"MOCK Mastercard Gateway: AUTHORIZE declined (the documented decline test card)\",
  \"priority\": 1,
  \"request\": {
    \"method\": \"PUT\",
    \"urlPathPattern\": \"/api/rest/version/[^/]+/merchant/[^/]+/order/[^/]+/transaction/[^/]+\",
    \"bodyPatterns\": [
      { \"matches\": \"(?s).*\\\"apiOperation\\\"\\\\s*:\\\\s*\\\"AUTHORIZE\\\".*\" },
      { \"contains\": \"\\\"id\\\":\\\"${TOKEN}\\\"\" }
    ]
  },
  \"response\": {
    \"status\": 200,
    \"headers\": { \"Content-Type\": \"application/json\", \"X-Mock\": \"mastercard-gateway-mock (local mock, not Mastercard)\" },
    \"body\": \"{\\\"result\\\":\\\"FAILURE\\\",\\\"response\\\":{\\\"gatewayCode\\\":\\\"DECLINED\\\"}}\"
  }
}" >/dev/null

echo "[mastercard-gateway-mock-seed] MOCK will decline the test card ${DECLINE_PAN:0:4}...${DECLINE_PAN: -4} (token ${TOKEN:0:20}...); everything else is approved"
