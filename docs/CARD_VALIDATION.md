# Guest card validation (pay-later bookings)

A guest booking from the public front office must include a card. booking-service asks transaction-service to
`ValidateCard` **before** confirming; transaction-service calls Mastercard Account Validation
(`libs/mastercard-developers`, OAuth 1.0a signed). Nothing is charged.

- Booking keeps only the verdict, Mastercard's `referenceId` and the last 4 digits
  (`bookings.card_validation_status / card_validation_reference_id / card_last4`).
- The card number and CVC exist only in memory for the call. Nothing stores or logs them
  (`CardDetails.toString()` is masked; `GuestCardValidationFlowIT` scans every table and every log line).
- Not matched: HTTP 422 with a message for the guest. Mastercard unreachable or erroring: HTTP 503, booking not
  confirmed (fail closed). Staff bookings are unchanged and take no card.

## Switch

`card-validation.enabled` on transaction-service. **Off by default** (CI, e2e, default compose): a well-formed
card always passes and no credentials are needed. The `dev` profile turns it on.

## Try it with the Mastercard sandbox

1. `.env` in this checkout has `MASTERCARD_DEV_CONSUMER_KEY`, `MASTERCARD_DEV_KEY_PATH` (a `.p12` outside the
   repo), `MASTERCARD_DEV_KEY_ALIAS`, `MASTERCARD_DEV_KEYSTORE_PASSWORD`.
2. `docker compose -f docker-compose.yml -f docker-compose.card-validation-dev.yml up -d --build`
3. Open the guest front office, search dates, pick a room, and use the sandbox test card:

   | Field | Value |
   |---|---|
   | Card number | `5102589999999913` |
   | Expiry | `10/50` |
   | CVV | `123` |
   | Name on card | `Jane Candy-Smith` |

   The booking confirms. The sandbox picks the scenario from the referenceId prefix, set by
   `CARD_VALIDATION_REFERENCE_PREFIX` (default `AVM_` = matched). To see a rejection, restart transaction-service
   with `CARD_VALIDATION_REFERENCE_PREFIX=AVNOM_` (CVC and name not matched). Other prefixes are in Mastercard's
   Account Validation sandbox testing guide.

## Every payment (POST /api/v1/transactions and the checkout charge)

The same check now runs for every payment that carries a **Mastercard** card, before the card is tokenized or
anything is stored. The staff checkout charge reaches transaction-service through the same call, so it is covered too.

- **Only Mastercard cards** (BIN 51 to 55, or 2221 to 2720). A Visa, Amex and so on skip it and go straight on, as before.
- **Not matched**: HTTP **402** `{"error":"Payment Required","message":"Card could not be verified with Mastercard. ..."}`.
  Nothing is stored. (The guest-booking path above answers 422; payments answer 402.)
- **Mastercard cannot answer** (timeout, 5xx, 401): HTTP **503** `Card validation is temporarily unavailable`. It never
  approves on an unknown result. transaction-service logs `Card validation unavailable referenceId=AVM_... mastercardCorrelationId=...`
  (the correlation id is empty for a timeout, because there was no response). This 503 does not count against the
  gateway's transaction-service circuit breaker.
- **Stored**: only our reference id (`AVM_` + 16 hex) in `transactions.card_validation_reference`. Never the card
  number, expiry or CVV. It is null for a card that was not checked.
- **Switch**: the same `card-validation.enabled` as above. Off by default, so CI and the e2e need no credentials and no
  card is checked. The `docker-compose.card-validation-dev.yml` overlay turns it on.
- A staff **checkout** that is rejected does not show the rejection on screen: booking-service leaves that payment attempt
  pending until its sweep expires it and puts the booking back to checked in (the same as any non-retryable rejection today).

### See it in Postman (needs the sandbox keys, started with the overlay as above)

1. `POST http://localhost:9000/dev/login`, body `{"role":"MERCHANT"}`. Copy `token`.
2. `POST http://localhost:8087/api/v1/transactions` with header `Authorization: Bearer <token>`, `Content-Type: application/json`:
   ```json
   {"cardNumber":"5102589999999913","cardExpiry":"10/50","cvv":"123","cardholderName":"Jane Candy-Smith","amount":"25.00","currencyCode":"USD"}
   ```
   Expect **201** `{"transactionId":"...","status":"PENDING"}`. Then:
   ```bash
   docker compose logs transaction-service | grep "Card validation MATCHED"      # referenceId=AVM_...
   docker compose exec -T cockroachdb cockroach sql --insecure -e "SELECT masked_card_number, card_validation_reference FROM transaction_service.transactions ORDER BY created_at DESC LIMIT 3"
   ```
3. Same request with the seeded Visa `4111111111111111`, expiry `12/30`, CVV `123`: **201**, no new `Card validation` log line,
   and `card_validation_reference` is empty. Mastercard was not called.
4. For **402**: restart transaction-service with `CARD_VALIDATION_REFERENCE_PREFIX=AVNOM_` and send the request from step 2 again.
