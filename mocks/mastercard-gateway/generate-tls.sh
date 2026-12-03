#!/bin/sh
# LOCAL MOCK ONLY. Generates the TLS material for mastercard-gateway-mock, once, into the
# mastercard-mock-tls volume:
#   keystore.p12    the mock server's private key + self-signed cert (never leaves the volume)
#   truststore.p12  trusts ONLY that cert; authorization-service and settlement-service use it
#
# Why: MastercardGatewayClient requires https:// and verifies certificate and hostname (spec 014,
# Principle IX). The mock therefore serves real TLS, and the services are told to trust this one
# certificate. Nothing disables verification, and no key is committed to the repo.
#
# The password is a fixed, non-secret value: these files only ever protect a mock on localhost.
# The certificate is valid 825 days; `docker compose down -v` regenerates it.
set -eu

KS=/tls/keystore.p12
TS=/tls/truststore.p12
CRT=/tls/mock.crt
PW=changeit
ALIAS=mastercard-gateway-mock

if [ -s "$KS" ] && [ -s "$TS" ]; then
  echo "[mastercard-gateway-mock-tls] MOCK TLS material already present, nothing to do"
  exit 0
fi

rm -f "$KS" "$TS" "$CRT"

keytool -genkeypair -alias "$ALIAS" -keyalg RSA -keysize 2048 -validity 825 \
  -storetype PKCS12 -keystore "$KS" -storepass "$PW" \
  -dname "CN=mastercard-gateway-mock, OU=LOCAL MOCK - NOT MASTERCARD" \
  -ext "SAN=dns:mastercard-gateway-mock,dns:localhost,ip:127.0.0.1"

keytool -exportcert -rfc -alias "$ALIAS" -keystore "$KS" -storepass "$PW" -file "$CRT"

keytool -importcert -noprompt -alias "$ALIAS" -file "$CRT" \
  -keystore "$TS" -storetype PKCS12 -storepass "$PW"

# Services run as a non-root user and only read these.
chmod 644 "$KS" "$TS" "$CRT"
echo "[mastercard-gateway-mock-tls] generated MOCK TLS material (self-signed, mock only)"
