# Local demo

One guest booking, followed through the whole system. Needs Docker, Java 17, Node 20. Takes ~10 minutes.

## 1. Start
```bash
cp .env.example .env     # then set the 4 DEMO_*_PASSWORD values (dev login), and add the 4 MASTERCARD_DEV_* values (sandbox keys, .p12 outside the repo): docs/CARD_VALIDATION.md
./gradlew assemble -x test
docker compose -f docker-compose.yml -f docker-compose.card-validation-dev.yml --profile dev up -d --build
until curl -sf localhost:8088/actuator/health >/dev/null && curl -sf localhost:8092/actuator/health >/dev/null; do sleep 3; done
cd frontend && npm install && npm run dev      # leave running, new terminal for the rest
```
`--profile dev` adds Zipkin and seeds the test card `4111111111111111` the payment core will approve. Then let the
payment email find a recipient (one-off):
```bash
docker compose exec -T cockroachdb cockroach sql --insecure -e "INSERT INTO notification_service.cardholder_contacts (card_token, masked_card_number, email, phone_number, transaction_notifications_enabled) SELECT card_token, '****-****-****-1111', 'guest@example.com', '+15555550123', true FROM authorization_service.card_accounts ON CONFLICT (card_token) DO NOTHING;"
```

## 2. Guest books (no sign-in)
Open http://localhost:5173. Pick check-in **today**, check-out tomorrow, Search (today's search lists only clean rooms). Try the filters, **View details** on a room, then **Book room N**, fill name and phone, then the
Mastercard sandbox card: `5102589999999913`, `10/50`, CVV `123`, name `Jane Candy-Smith`. Confirm booking.
The card is checked with Mastercard Account Validation and **not charged**; only the verdict, reference and last 4 are kept.
```bash
docker compose logs transaction-service | grep "Card validation"   # MATCHED referenceId=AVM_...
```

## 3. Staff handles the stay
Open http://localhost:5173/staff, choose **Front Desk**, enter `DEMO_FRONT_DESK_PASSWORD` from your `.env`, Sign in. The room shows an **ONLINE** badge.
1. Click the room, **Check In**.
2. **Add Charge**: e.g. Minibar, 42.50.
3. **Charge and Check Out** with the seeded card `4111111111111111`, `12/30`, CVV `123`, any name. The room turns Dirty.
   (The guest's sandbox card is only for the check; payment here goes through the built-in simulator.)

## 4. Email and trace
- Mailpit http://localhost:8025: a **Payment Approved** email to guest@example.com (a few seconds).
- Zipkin http://localhost:9411: Service `booking-service`, span `http post /api/v1/bookings/{id}/check-out`, Run Query, open
  the newest trace: gRPC to transaction-service, the outbox, Kafka, authorization-service, and the outcome back.

## 5. Settlement and reporting
```bash
docker compose exec -T settlement-service curl -s -X POST localhost:8080/internal/settlement/trigger   # prints a batchId
set -a; source .env; set +a   # the dev login below needs DEMO_ADMIN_PASSWORD
TOKEN=$(curl -s -X POST localhost:9000/dev/login -H 'Content-Type: application/json' -d "{\"role\":\"ADMIN\",\"password\":\"$DEMO_ADMIN_PASSWORD\"}" | python3 -c 'import sys,json;print(json.load(sys.stdin)["token"])')
curl -s localhost:8087/api/v1/reporting/settlements/<batchId> -H "Authorization: Bearer $TOKEN"
```
Wait a few seconds after the trigger. The batch shows `COMPLETED`, the totals, and `"acquirerName":"Chase"`.
(Chase is a display label set by `SETTLEMENT_ACQUIRER_NAME`; there is no bank connection.)

## 6. Housekeeping
At http://localhost:5173/staff, Sign out, choose **Housekeeping**, Sign in, click the Dirty room, **Mark Clean**. It is Vacant again.

## Stop
`docker compose -f docker-compose.yml -f docker-compose.card-validation-dev.yml --profile dev down` (add `-v` to wipe data).
Without Mastercard keys, skip the override file: the card check is then off and any well-formed card passes.

## Payment processor: simulator, local mock, real test environment
authorization-service and settlement-service use one processor, chosen by `PAYMENT_PROCESSOR`. Sections 1 to 6 above use the
default.

| Mode | `PAYMENT_PROCESSOR` | Who answers | Status |
|---|---|---|---|
| Simulator (default) | unset (`simulated`) | the built-in `card_accounts` logic | works, nothing to do |
| Local mock of Mastercard Gateway | `mastercard` | `mastercard-gateway-mock` (WireMock, **not Mastercard**) | works, below |
| Real Mastercard test environment | `mastercard` | Mastercard's test gateway | **not wired yet**, see the end |

### Local mock (no credentials)
```bash
./gradlew assemble -x test
docker compose -f docker-compose.yml -f docker-compose.mastercard-mock.yml --profile dev --profile mastercard-mock up -d --build
```
Both the override file and `--profile mastercard-mock` are needed; with only the file, compose stops with "depends on undefined
service". The profile starts three things: `mastercard-gateway-mock-tls` (makes a self-signed certificate once),
`mastercard-gateway-mock` (the mock, HTTPS on `mastercard-gateway-mock:8443`, also `127.0.0.1:8443`) and
`mastercard-gateway-mock-seed` (registers the decline rule). The override points the two services at the mock and tells their JVM
to trust that one certificate. Certificate and hostname checks stay on.

What the mock answers:
- AUTHORIZE for the seeded test card `4111111111111111`: **approved**.
- AUTHORIZE for the documented decline card `4000000000000002`: **declined**. Any other card is approved.
- VOID and CAPTURE: accepted. A status lookup is not stubbed (404), which the client treats as unknown.

The mock never sees a card number. The services send it the card's Vault token, and the decline rule is keyed to the token of
`4000000000000002`, which the seed asks Vault for. If you restart only the mock, run
`docker compose -f docker-compose.yml -f docker-compose.mastercard-mock.yml --profile mastercard-mock up mastercard-gateway-mock-seed`.
To decline a different card, set `MOCK_DECLINE_PAN` before `up`.

Try both paths through the API (the gateway API is port 8087; 8088 is its management port):
```bash
TOKEN=$(curl -s -X POST localhost:9000/dev/login -H 'Content-Type: application/json' -d "{\"role\":\"MERCHANT\",\"password\":\"$DEMO_MERCHANT_PASSWORD\"}" | python3 -c 'import sys,json;print(json.load(sys.stdin)["token"])')
for PAN in 4111111111111111 4000000000000002; do
  curl -s -X POST localhost:8087/api/v1/transactions -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
    -d "{\"cardNumber\":\"$PAN\",\"cardExpiry\":\"12/30\",\"cvv\":\"123\",\"cardholderName\":\"Mock Demo\",\"amount\":\"10.00\",\"currencyCode\":\"USD\"}"; echo
done
curl -s localhost:8087/api/v1/transactions/<transactionId> -H "Authorization: Bearer $TOKEN"   # AUTHORIZED, and DECLINED for the second
docker compose logs authorization-service | grep "Mastercard AUTHORIZE"   # outcome=APPROVED, then outcome=DECLINED
docker compose exec -T settlement-service curl -s -X POST localhost:8080/internal/settlement/trigger
docker compose logs settlement-service | grep "Mastercard CAPTURE"         # the approved one is captured at the mock
```
The staff check-out screens in sections 1 to 6 were not run in this mode; this check goes through the API.

### Back to the simulator
Recreate the two services without the override file, then remove the mock containers:
```bash
docker compose -f docker-compose.yml --profile dev up -d --force-recreate authorization-service settlement-service
docker compose -f docker-compose.yml -f docker-compose.mastercard-mock.yml --profile mastercard-mock rm -sf mastercard-gateway-mock mastercard-gateway-mock-seed mastercard-gateway-mock-tls
```

### Real Mastercard test environment (not wired yet)
Two things stand in the way, both logged in [BACKLOG.md](BACKLOG.md) under "Spec 014 phase 2 deferrals":
1. `docker-compose.yml` does not forward `PAYMENT_PROCESSOR` or `MASTERCARD_*` to the two services, so a real switch needs its
   own override that passes credentials in from your shell. Never put them in `.env` or a committed file.
2. Today the processor sends the card's Vault token as the gateway "session", and a Vault token is not a valid Hosted Session. The
   real gateway will not approve anything until the payment-session path (spec 014 phase 3) exists. The mock accepts any token,
   which is why it works now.

When both are done, the real switch is the mock's switch with real values: same `PAYMENT_PROCESSOR=mastercard`, a real
`MASTERCARD_BASE_URL`, `MASTERCARD_MERCHANT_ID` and `MASTERCARD_API_PASSWORD`, and **without** the mock override, whose trust store
trusts only the mock's certificate and would break real HTTPS. See `specs/014-mastercard-mtf-processor/quickstart.md`.
