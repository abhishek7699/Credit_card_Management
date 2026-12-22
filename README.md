# Hotel Booking and Card Payment System

A hotel booking system on top of a card-payment core, built as eight Spring Boot microservices behind an
API gateway. Guests search rooms, book, and have their card checked (not charged) with Mastercard Account
Validation. Staff run the room board, check guests in and out, add charges and take payment at checkout;
admins get a revenue dashboard. Payments are tokenized with Vault, authorized, fraud-checked and settled
asynchronously over Kafka, with void, refund and automatic fraud blocking. CI enforces a 90% coverage
gate and runs a live end-to-end test. **It runs locally with Docker Compose** (see [Running locally](#running-locally)).

| Guest front office | Staff room board |
|---|---|
| ![Guest search and results](docs/screenshots/guest/02-desktop-results.png) | ![Room board](docs/screenshots/after/02-room-board.png) |

*The staff screenshots predate the room-status roles change; the guest ones are current.*

## Tech stack

| Area | Technology |
|---|---|
| Services | Java 17, Spring Boot 3.2, Spring Data JPA, Spring Cloud Gateway (WebFlux), Spring Batch |
| Messaging and RPC | Kafka (async), gRPC (synchronous), REST |
| Data | CockroachDB (Postgres protocol), Flyway migrations, one schema per service |
| Secrets and cards | HashiCorp Vault Transit (card tokenization) |
| Resilience | Resilience4j circuit breakers, Redis rate limiting |
| Frontend | React, TypeScript, Redux Toolkit Query, Vite |
| Observability | Micrometer, Prometheus, Grafana, Zipkin |
| Testing | JUnit 5, Testcontainers, `@EmbeddedKafka`, WireMock, JaCoCo, Vitest, Playwright |
| Deployment | Docker Compose (current), `kind` and GKE manifests for all 8 services (frontends run with Compose only, see [Limitations](#known-limitations)) |

## Architecture

Eight services. Browsers and clients only ever talk to `api-gateway`; it uses **gRPC** for
`transaction-service` and plain HTTP for `booking-service` and `reporting-service`. Everything between the
other services is **Kafka** events. Each service owns its own database schema.

| Service | Role |
|---|---|
| `api-gateway` | The single entry point: JWT auth, per-route roles, rate limiting, circuit breaking. Three guest routes are open without a token |
| `transaction-service` | Tokenizes cards through Vault, owns the transaction status, publishes outcomes through an outbox, void and refund, Mastercard Account Validation |
| `authorization-service` | Approves or declines through a payment processor (a built-in simulator by default) and holds or releases credit |
| `fraud-detection-service` | Evaluates each transaction (velocity, amount, blacklist) and raises alerts |
| `settlement-service` | Settles authorized payments in Spring Batch runs and records fees |
| `notification-service` | Payment, fraud and booking emails (Mailpit locally) |
| `reporting-service` | Read-only reports and the admin dashboard |
| `booking-service` | Rooms, availability, bookings, the room board, charges, billing, and the checkout payment saga |

```mermaid
flowchart LR
    Guest[Guest app] -->|3 public routes| GW[api-gateway]
    Staff[Staff app] -->|JWT| GW
    GW -->|gRPC| Txn[transaction-service]
    GW -->|HTTP| Booking[booking-service]
    GW -->|HTTP| Report[reporting-service]
    Booking -->|gRPC| Txn
    Txn -->|tokenize card| Vault[(Vault)]
    Txn -->|Account Validation| MC[Mastercard sandbox]
    Txn -->|outbox events| Kafka[(Kafka)]
    Kafka --> Auth[authorization-service]
    Kafka --> Fraud[fraud-detection-service]
    Kafka --> Settle[settlement-service]
    Kafka --> Notify[notification-service]
    Kafka --> Booking
    Auth -->|result| Kafka
    Fraud -->|alerts| Kafka
    Txn & Auth & Fraud & Settle & Notify & Booking --> DB[(CockroachDB)]
    Report -->|read-only| DB
```

**A payment**, in short: `booking-service` (or a merchant) asks `transaction-service` to charge. It tokenizes the
card, saves a PENDING transaction and publishes `transaction.initiated`. `authorization-service` decides while
`fraud-detection-service` checks in parallel. `transaction-service` records the final status and publishes it,
and booking, settlement and notification react. A settlement run (nightly at 23:59, or
`POST /internal/settlement/trigger`) settles it.

## Features

- **Guest booking** (`/`, no sign-in): search by dates with filters (room type, view, guests, price), room
  photos and details, a **tax estimate** before booking (the same itemized calculation as the final bill), and
  guest details (name, phone, ID last 4, date of birth, minimum age enforced by the backend). The card is
  checked with **Mastercard Account Validation** and **not charged**; only the verdict, Mastercard's
  reference and the last 4 digits are kept. A confirmation email follows.
- **Staff app** (`/staff`): a room board coloured by status, check-in, charges (minibar, room service...),
  and check-out that charges the balance through the payment core. Bookings made online carry an ONLINE badge.
- **Itemized bills with cost codes**: `ROOM`, `SVC` (service fee, 2%), `EXTRA_<type>`, `TAX_SALES` (6%, on room,
  fee and extras) and `TAX_OCC` (6%, on the room only). Rates are configurable; every amount is worked out by
  the backend.
- **Admin dashboard** (ADMIN only): revenue excluding and including tax, tax collected, processing fees,
  refunds, net sales and guest counts, by day.
- **Roles**: `FRONT_DESK`, `HOUSEKEEPING` (room status), `ADMIN`, and `MERCHANT` (payment API). Enforced at the
  gateway, and `booking-service` verifies the JWT itself, so calling it directly gains nothing.
- **Void, refund and fraud blocking** (API only, simulator only): a merchant or admin can void an `AUTHORIZED`
  unsettled payment and refund a `SETTLED` one in full (`POST /api/v1/transactions/{id}/void|refund`); other
  states are `409` and repeating a call changes nothing. A fraud alert voids an `AUTHORIZED` or still-`PENDING`
  payment automatically and emails the cardholder. Voided payments are left out of reports and refunds show
  as negative revenue.

## Reliability and security

- **Transactional outbox**: `transaction-service` writes every event, including `transaction.initiated`, in the
  same database transaction as the state change. It is published right after commit and a relay retries
  anything not sent, so an event is never lost, never sent for a transaction that did not commit, and
  carries a deterministic event id so a duplicate publish is dropped by consumers.
- **Idempotency**: `Idempotency-Key` on payment and booking creation; every Kafka consumer records processed
  event ids, so redelivery is harmless; void and refund are safe to repeat.
- **300 s PENDING sweep**: a payment still PENDING after 300 seconds is failed with reason `TIMEOUT`, its credit
  hold is released, and it is never settled.
- **Checkout saga**: the attempt is saved before the payment call and its id is the idempotency key, so a crash
  or lost reply cannot double-charge; a sweep only looks up, never charges.
- **Card data**: card numbers are tokenized by Vault Transit before reaching any database; the e2e test scans
  every service's logs for the raw number on every run. CVC and card numbers are never stored.
- **Input checks before anything is stored**: a payment's amount must be greater than 0, have at most 2 decimal
  places and be at most 50,000.00, and its currency must be 3 uppercase letters and allowed (USD by default; both
  limits are configurable). A bad value is a `400` with a fixed message; nothing is stored or published.
  authorization-service also declines a missing, zero or negative amount, so it can never add credit.
- **Fail closed**: if the card check cannot complete, the guest booking is not confirmed.
- **Quality gates**: 90% instruction and branch coverage per service in CI, plus a live end-to-end test.
  Traces (Zipkin) follow one request across gRPC, Kafka and the outbox.

## Running locally

Needs Docker, Java 17 and Node 20.

```bash
cp .env.example .env          # then set the four DEMO_*_PASSWORD values; never commit .env
./gradlew assemble -x test    # the Dockerfiles copy the built jars
docker compose --profile dev up -d --build    # --profile dev adds Zipkin and a seeded test card
cd frontend && npm install && npm run dev     # guest app on :5173, staff app on :5173/staff
./scripts/e2e-test.sh         # the 19-step end-to-end test (optional)
```

| What | Where |
|---|---|
| Guest app, staff app | http://localhost:5173, http://localhost:5173/staff |
| API gateway | http://localhost:8087 (management 8088) |
| Dev login (auth mock) | http://localhost:9000 |
| Mailpit (emails) | http://localhost:8025 |
| Zipkin | http://localhost:9411 |
| booking-service (direct) | http://localhost:8093 |
| CockroachDB console | http://localhost:8080 |

**Logging in.** Open `/staff`, choose a role and enter that role's password from your `.env`
(`DEMO_FRONT_DESK_PASSWORD`, `DEMO_HOUSEKEEPING_PASSWORD`, `DEMO_ADMIN_PASSWORD`; `DEMO_MERCHANT_PASSWORD` for
the payment API). For the API: `POST localhost:9000/dev/login` with `{"role":"ADMIN","password":"..."}` returns a
token to send as `Authorization: Bearer <token>`.

**Test cards** (test numbers only):

| Card | Use |
|---|---|
| `4111111111111111`, `12/30`, CVV `123` | Seeded in the simulator: approved at checkout. Any card that is not seeded is declined |
| `5102589999999913`, `10/50`, CVV `123`, name `Jane Candy-Smith` | Mastercard sandbox card for guest card validation |

Guest card validation is off by default (CI and the e2e need no credentials). To turn it on, add
`-f docker-compose.yml -f docker-compose.card-validation-dev.yml` and set the `MASTERCARD_DEV_*` values in
`.env`: [docs/CARD_VALIDATION.md](docs/CARD_VALIDATION.md). A full walkthrough from booking to settlement is in
[docs/DEMO.md](docs/DEMO.md).

**Tests.** `./gradlew build` (unit and integration, with the coverage gate; Testcontainers needs Docker),
`cd frontend && npm test`, `npm run e2e:mocked` (Playwright, no Docker) and `npm run e2e` (live, needs the stack
and `DEMO_FRONT_DESK_PASSWORD`). `./scripts/k8s-up.sh` then `./scripts/e2e-test.sh --target kind` runs the
full backend on a local `kind` cluster (needs the `DEMO_*_PASSWORD` values in `.env`; see [docs/GKE.md](docs/GKE.md#secrets)).

## Design notes

**Deterministic card tokens.** Vault Transit encrypts a card number with a fixed derivation context
(`convergent_encryption`), so the same card always gets the same token. That is deliberate: fraud-detection's
velocity rule counts transactions per card, and authorization finds the card account by token, and neither can
do that with a different token each time. The trade-off is linkability: anyone who can read the database can
tell that two transactions used the same card (though not which card). Mitigation today: database access is
restricted and the token is never shown through the API (only the masked number). A production system could
keep random tokens and give services a separate keyed fingerprint (an HMAC of the card number) for matching,
so a leaked token alone would not link anything.

**Void and refund idempotency is state-based.** Calling void or refund twice is safe because the status
change is a conditional update (`AUTHORIZED` to `VOIDED`, `SETTLED` to `REFUNDED`): the second call finds the
payment already in the target state, returns it, and writes no second event. That works because a refund is
always the full amount. **Partial refunds would need their own idempotency keys** (one per refund request),
because "already refunded" would no longer say whether this particular refund was applied.

## Known limitations

- **The issuer is simulated.** Authorization is decided from a local `card_accounts` table. There is no bank
  connection, and the acquirer name ("Chase") on a settlement batch is a display label.
- **Mastercard Gateway is built but off.** The processor (approve, capture, void) exists but `PAYMENT_PROCESSOR`
  stays `simulated` until a Mastercard merchant account is available; refunds through it are not supported.
  Account Validation runs against Mastercard's sandbox, which returns mock answers, and a validated card is not
  kept, so the guest re-enters it at checkout.
- **Vault runs in dev mode**: in-memory, one well-known root token, no TLS, destroyed on restart. CockroachDB
  runs `--insecure`. See [SECURITY.md](SECURITY.md); do not reuse this configuration for real data.
- **Personal data is not encrypted at rest.** Guest names, phone, email, date of birth and ID last 4 are stored
  as plain columns (card numbers are not stored; they are tokenized).
- **Login is a dev mock** (`auth-mock`): one demo user per role, with passwords from `.env`. A real identity
  provider is on the backlog.
- **Card testing.** The public booking route is only limited per IP; before real use it needs a stricter limit
  and a bot check.
- **Void racing settlement**: a void landing just as the batch captures a payment can succeed after the capture.
- **GKE** manifests cover the eight backend services but the frontends run with Compose only ([docs/GKE.md](docs/GKE.md)).
  The GKE path has been rehearsed on `kind` only, not deployed.
- No staff screens for void and refund yet (API only); partial refunds are not supported.

More deferred work is in [docs/BACKLOG.md](docs/BACKLOG.md).

## Project layout

```
services/<name>/        the eight Spring Boot services
libs/                   mastercard-gateway (payments), mastercard-developers (Account Validation)
frontend/               React + TypeScript: guest app (/) and staff app (/staff)
proto/v1/               the gRPC contract
k8s/                    base manifests (payment core), kind and GKE overlays
scripts/                e2e-test, k8s-up/down, gke-deploy, dev auth mock
docs/                   DEMO, CARD_VALIDATION, GKE, BACKLOG, screenshots
SECURITY.md             what is dev-only and must not ship as-is
```
