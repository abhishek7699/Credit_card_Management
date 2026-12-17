# Backlog

Scope deliberately deferred rather than built, per CLAUDE.md's Working approach
("if something isn't in the current layer's spec, log it here instead of building
it"). Not a roadmap of planned work with dates — a record of what was consciously
left out, and why, so it isn't quietly forgotten or quietly reinvented.

## Carried from the Roadmap (CLAUDE.md)

These were named up front as out of scope for every layer until explicitly started:

- **Security hardening**: a real auth server (the current JWT issuer is a
  throwaway e2e-test-only mock), Vault production mode (currently dev mode,
  in-memory, single unseal key), a real PIN-auth backend for front-desk login.
- **Kubernetes/GKE wiring for new services** (`booking-service` included): no
  `k8s/base` manifests, no kind/GKE overlay entries. `booking-service` today
  only runs via `docker-compose.yml`; `scripts/e2e-test.sh --target kind` skips
  booking steps 12-13 for this reason (see `step12_booking_confirmed`/
  `step13_booking_declined`'s kind-mode guards).
- **Refunds**: `POST /api/v1/transactions/{id}/refund` now refunds a settled
  payment in full (simulator only; see "Void, refund and fraud blocking"
  below). `booking-service` still has no refund flow: a late `AUTHORIZED`
  outcome arriving after a booking's hold already expired (FR-019) only logs
  a WARN for a human to action manually; nothing pages or alerts on it yet.
- **Pricing rules**: room rates are flat, Flyway-seeded, and static. No
  seasonal/dynamic pricing, taxes, fees, or discounts.
- **Multi-property**: room inventory assumes a single property; no property
  entity or scoping exists.

## Discovered while building `booking-service` (layer 2a)

- **Single currency, hardcoded**: `BookingService` hardcodes `currencyCode =
  "USD"` on every `InitiateTransaction` call. Not in the original spec's scope
  (Assumptions: "no multi-currency"), but worth naming explicitly now that it's
  a literal constant rather than an assumption, in case a later layer needs it.
- **No staff-facing booking list/search**: only `GET /api/v1/bookings/{id}`
  (by id) and `GET /api/v1/rooms` (availability) exist — there's no "list
  today's bookings" or "search bookings by date/guest/status" endpoint. Will
  likely be needed once the 2d frontend layer (staff floor-plan grid) needs to
  render more than a single booking at a time.
- **No staff override on a CONFIRMED booking**: the current spec intentionally
  has no cancellation endpoint at all (self-service or staff-initiated) — a
  CONFIRMED booking cannot be changed or cancelled through this API by anyone,
  staff included. Not addressed by any current or near-term layer; flagging so
  it isn't assumed to exist when 2b (room status)/2c (charges) start touching
  booking lifecycle again.
- **No pagination on `GET /api/v1/rooms`**: fine at the current 14-room seed
  size; would need it before room inventory grows meaningfully.

## Carried from the room-board (layer 2b) work

- **The other 7 services' integration tests still use a generic Postgres
  Testcontainer, not CockroachDB**: `booking-service`'s own integration tests were
  switched to a CockroachDB Testcontainer (`CockroachTestContainer`, a plain
  `GenericContainer` on the exact image docker-compose uses — no official
  `testcontainers-cockroachdb` module exists on this project's Testcontainers 2.x
  line) after a real CockroachDB-specific schema bug (a bare `INT` column defaulting
  to 8-byte `INT8`, which plain Postgres's 4-byte `INT` never would have surfaced)
  only showed up on a live docker-compose run, not in any test. The same class of
  bug is equally possible in any of the other 7 services, whose integration tests
  still run against generic Postgres containers. Not fixed here — flagging the
  pattern (and the new `booking-service`-local `CockroachTestContainer` helper as a
  starting point) for whoever picks this up for the rest of the platform.

## Discovered while building the room board (layer 2b)

- **`MAINTENANCE` doesn't check for future `CONFIRMED` bookings**: `PATCH
  /api/v1/rooms/{id}/status` allows a room to be set to `MAINTENANCE` even if it
  already has one or more `CONFIRMED` bookings for future dates. Nothing blocks the
  transition, warns the caller, or reassigns/cancels those bookings — they simply
  stay `CONFIRMED` against a room that is now out of service. Noted explicitly per
  this layer's own planning step; needs a real decision (block the transition?
  surface a warning? reassign automatically?) before it's safe to rely on in
  practice.

## Carried from the Frontend MVP (layer 2d) work

- **Replace dev login with real auth**: the `/staff` area's role-picker login
  (`LoginScreen`/`staffAuthApi.ts`) and the `auth-mock` service it calls
  (`scripts/dev-auth-mock.py`) are a deliberate dev-only stand-in — no password,
  PIN, or real identity check of any kind; anyone can request a token for either
  role. Both exist only in `docker-compose.yml` and CI, never in `k8s/` or any
  deployed environment (see SECURITY.md). Replacing this with the project's real
  auth server (already named as a "later pass" in CLAUDE.md's Roadmap) is required
  before this frontend could ever be exposed to anyone but a developer or CI.

## Carried from the charges / checkout-only-payment rework (layer 2c)

- **No refunds, split payments, taxes, discounts, or invoices/PDFs**: a charge
  is a flat amount of a fixed type; nothing in this layer computes tax, applies
  a discount, splits a balance across multiple cards, reverses a charge, or
  produces any printable/exportable document (spec.md Assumptions).
- **Booking confirmation: email only, and only for online (guest) bookings**: a guest who gives an email address gets
  one email with the estimated bill lines and total (booking-service -> `booking.confirmed` -> notification-service).
  Staff-made bookings and SMS do not send one.
- **Charges are add-only**: there is no way to edit or remove a charge once
  added, by design — a correction mechanism is out of scope for this layer.
- **`CancellationReason`'s four pre-rework values are dormant**:
  `PAYMENT_DECLINED`/`PAYMENT_FAILED`/`HOLD_EXPIRED`/`PAYMENT_AFTER_EXPIRY`
  can no longer be produced by anything in this layer (their only source, the
  booking-time payment saga, was removed) — kept, not deleted, because layer
  2f's planned staff-cancellation feature is expected to reuse the
  `CANCELLED` status and this enum rather than reintroducing them. If 2f ships
  without ever touching this enum, these four values should be revisited.

## Carried from 013 (transaction PENDING timeout)

- **booking-service startup check for timer rule 2**: at startup, booking-service must check
  `P + m + d <= S` (300 + 60 + 5 <= 600 with the current values) against its own
  `BOOKING_CHECKOUT_TIMEOUT_MINUTES`, and refuse to start if it fails. `TimerOrdering.checkBookingWindow`
  exists in transaction-service but is not wired into booking-service. Deferred from 013 phase 2 on
  owner instruction; the values in use satisfy the rule today (design.md, Timer rules).

## Spec 014 phase 2 deferrals

- **Unresolved VOID retry**: when a VOID and its status lookup are both unresolved, the hold stays and `RELEASE_REJECTED` (`VOID_UNKNOWN`) is recorded with no retry. Needs a retry path (deterministic VOID ID makes it safe to repeat).
- **The real Mastercard test environment is not wired into compose**: `docker-compose.yml` forwards none of `PAYMENT_PROCESSOR` or `MASTERCARD_*` to authorization-service or settlement-service. Only `docker-compose.mastercard-mock.yml` sets them (for the local mock). The spec quickstart's "export the variables, then `up`" recipe therefore does not reach the containers. Needs a second override that passes real credentials through from the shell, with no mock trust store.
- **The real environment also needs phase 3 (payment sessions)**: on main the processor sends the card's Vault token as the gateway "session" (see `MastercardGatewayProcessor`), and the gateway and transaction-service reject a `paymentSessionId` body. A Vault token is not a valid Hosted Session, so the real gateway would not approve anything yet. The local mock accepts any token, which is why the mock works today and the real environment does not.

## Gateway (from PR #21)

- **Validate Idempotency-Key at the gateway**: reject keys that are non-ASCII or longer than 255 characters, instead of forwarding them to transaction-service.

## Guest front office (layer 2d)

- **Client IP behind a proxy**: the public rate limit keys on the socket's remote address. Behind a load balancer (GKE) every guest then shares one bucket. Fixing it needs a trusted-proxy list for X-Forwarded-For; reading that header without one lets a client bypass the limit.
- **Guest booking lookup and cancellation**: the guest gets a reference but no way to view or cancel the booking. Both are out of scope for this layer.
- **Guest email confirmation**: no email is sent; the reference is shown on screen only.
- **Pay-now**: guests pay at checkout only. Taking payment at booking is not built.
- **Public rooms and dates are not cached**: every search hits booking-service. Fine at 18 rooms.
- **Arrival-date check uses the server's clock (UTC in compose)**: a guest far ahead of UTC can pick "today" that the server still sees as yesterday, and be refused. Needs the hotel's time zone as a setting.
- **Public booking rejects only the dates above**: no duplicate-guest check, no deposit, no minimum stay.

## Guest card guarantee (Mastercard Account Validation)

- **Sandbox only**: the check runs against the Mastercard Developers sandbox, which returns mock answers chosen by the referenceId prefix. Real use needs MTF then production: a real Partner-Id, acquirer credentials, payload encryption and production keys.
- **Card-testing risk on a public route**: any guest can ask us to check a card. The only abuse control is the per-IP public rate limit. Before this runs against real Mastercard, add a much stricter limit on this route and a bot check, or it becomes a card-testing oracle.
- **What counts as MATCHED is a choice**: issuer approved (00) AND CVC matched AND name not a mismatch. A partial name match passes; an issuer that cannot verify names also passes. Revisit with real issuers.
- **A validated card is not a charge guarantee**: it proves the card is real and the CVC matched, not that funds exist. It is also not kept, so the guest re-enters the card at checkout.
- **Staff bookings have no card guarantee**: unchanged on purpose.
- **Repeat submits repeat the check**: the public booking route has no Idempotency-Key, so a double click validates twice.
- **Currency is fixed to USD** in the validation request.
- **Booking rows keep only the verdict, referenceId and last 4**: staff screens do not show them yet.

## Distributed tracing

- **fraud.alert.raised does not use the shared event envelope yet**: its payload is published in its own shape, not the envelope the other topics use. Left as is so the event format does not change in the tracing work. Move it onto the envelope in a separate change with a consumer migration (notification-service reads it).

## Guest front office redesign

- **No guest reviews, ratings or "popular" badges**: they would need real data. The trust cues on the page only state what the system does (pay at checkout, card checked and never stored, instant confirmation).
- **Photos are illustrations**: three per room (room, bathroom, view), bundled in `frontend/public/rooms/`. Real photos need an image store or CDN and an upload path for staff.
- **No shareable room link or deep link to a room**: the detail view is a dialog over the results, using the data the search already returned. A `/rooms/:id` page would need a public route through the gateway.
- **Capacity is checked for guest bookings only**: a staff booking can still put more people in a room than it sleeps. Move the check into `BookingService` if front desk should be held to it too.
- **Filter values are free text on the API**: an unknown room type or view just returns no rooms. Fine for now; validate against the known set if it ever matters.
- **Rates were varied by hand in V13** (view, floor, bed type). There are still no pricing rules (weekends, seasons, length of stay).
- **Guests filter does not prefill the booking form**: the guest enters adults and children again on the form.


## Guest identity fields (first/last name, ID last 4, date of birth)

- **ID last 4 and date of birth are stored as plain columns**: not encrypted at rest and no retention or purge rule. Add both if this is kept long term.
- **Older bookings have a placeholder last name**: a one-word legacy name (for example "Cher") became first name "Cher", last name "-", and old rows have no ID or date of birth.
- **Staff cannot edit a booking's identity details after it is made**: there is no booking-edit API yet.
- **The role check reads the gateway's `X-User-Role` header**: booking-service trusts it, so it must stay reachable only through the gateway.

## Test environment

- **`BookingServiceConcurrencyTest` is flaky locally**: it failed twice when run on its own, on `origin/main` and on a feature branch alike, with `initializationError` from `ContainerLaunchException` / `HttpWaitStrategy` timeout (`SocketException`) while waiting for its CockroachDB Testcontainer to answer its health check, then passed in a full booking-service run. Not caused by a code change; looks like a local Docker/port timing problem. CI (`ci.yml`, `./gradlew build jacocoTestCoverageVerification`) does run it, as an ordinary booking-service test. Investigate why the container health check is slow or unreliable locally.

## Checkout bill: taxes and cost codes

- **Extras (minibar, room service, laundry) carry sales tax** (`TAX_SALES` is on room + service fee + extras); occupancy tax stays on the room only. Extras still have no cost-code configuration of their own (`EXTRA_<type>`).
- **Stays checked out before V16 have no stored bill**: `GET /bookings/{id}/bill` returns 404 for them, and they show no balance.
- **The room board's "balance due" flag still uses room + extras, without tax**: it only decides whether the flag is on, and the tax can only make a real balance larger. The checkout screen and the charge use the full bill.
- **Pre-rework "legacy" bookings (room paid at booking) now owe the service fee and taxes on that room at checkout**, since those were never charged.
- **Bill lines are read by reporting later** (`checkout_bills`, `checkout_bill_lines`, `is_tax`); nothing reads them yet.

## Admin dashboard

- **A sale is dated by the stay's planned check-out date**, not the minute the card was charged, so an early or late departure lands on its booked day. Using the payment time would need a stored "checked out at" time and a hotel time zone.
- **Guests are told apart by name, ID last 4 and date of birth together**, because there is no guest table. Two guests with the same details count once; older bookings without ID or date of birth are told apart by name only.
- **Processing fees are the settlement fees on settled transactions**, dated by settlement day (UTC), for all merchants. Fees only exist after settlement runs, so recent days can show none. The label is a placeholder ("Processing fees") until the real expenditure categories are defined.
- **Only stays checked out after the bill was stored (V16) have revenue**: earlier checkouts have no bill lines.
- **Kubernetes is not wired for this**: booking-service has no k8s manifests yet, so there the dashboard answers 503 ("Booking data is not configured"). Compose sets `REPORTING_BOOKING_DB_URL` and the `reporting_ro` database user comes from booking-service's V17 migration.
- **`reporting_ro` has no password** because the cluster runs `--insecure`; a secured cluster needs one (`REPORTING_BOOKING_DB_PASSWORD`).

## Booking estimate and confirmation email

- **`booking.confirmed` has no outbox**: booking-service sends the event after the booking commits and only logs a
  failure, so if Kafka is down at that moment the guest's email is never sent (the booking itself is fine).
  Add a transactional outbox, as transaction-service has, if the email must be reliable.
- **The estimate does not check availability**: `GET /api/v1/public/estimate` prices a room and dates only; the
  booking itself still refuses a taken room. It checks the same stay-length and date rules as a booking.
- **The estimate is for the room only**: extras are not known until the stay, so the bill at checkout can be higher.
- **The email is plain text, English only, with no unsubscribe or resend**.

## Void, refund and fraud blocking (payment core)

Built: void (AUTHORIZED, not settled), full refund (SETTLED), automatic void on a fraud alert, all API only,
simulator only. Left out on purpose:

- **Fraud alert before authorization.** fraud-detection runs on `transaction.initiated`, concurrently with
  authorization. An alert that arrives while the payment is still PENDING is not applied (only AUTHORIZED
  payments are voided), so a fast alert can miss. Fix when wanted: remember the alert and void on the
  PENDING to AUTHORIZED transition.
- **Void racing settlement.** transaction-service learns a payment settled from the `transaction.settled`
  event. A void in the window between the batch capturing a payment and that event being consumed succeeds
  in transaction-service while settlement has already captured it. Closing it needs settlement to confirm
  the void synchronously.
- **Partial refunds** (full amount only) and **Mastercard void/refund** for refunds: `refund` on the
  Mastercard processor answers `REFUND_REJECTED` and calls nothing.
- **Staff app screens** for void and refund (API only in this change).
- **Voided or refunded checkout payments** do not change the booking: booking-service does not read
  `transaction.voided` or `transaction.refunded`.
