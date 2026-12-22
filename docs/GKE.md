# Running this on GKE

A minimal, cost-conscious path to a real GKE deployment of the same stack
`scripts/k8s-up.sh` runs locally on kind: a zonal cluster with a single
spot node pool (cheap, preemptible), one Artifact Registry repo for the 8
service images, and a $5 budget alert so a forgotten demo cluster can't
run away on cost. Not hardened for production — same dev-only secrets
posture as the rest of this repo (see [SECURITY.md](../SECURITY.md)).

## One-time setup

Replace `my-project` with your actual GCP project ID throughout.

```bash
# Set once per shell session
export GCP_PROJECT_ID=my-project
export GKE_ZONE=us-central1-a
export AR_REGION=us-central1
gcloud config set project "${GCP_PROJECT_ID}"

# Enable the APIs this needs
gcloud services enable container.googleapis.com artifactregistry.googleapis.com

# Artifact Registry repo for the 8 service images. The name doesn't have
# to be "credit-card" -- gke-deploy.sh's AR_REPO env var (default
# credit-card) just needs to match whatever you create here.
gcloud artifacts repositories create credit-card \
  --repository-format=docker \
  --location="${AR_REGION}" \
  --description="Credit Card Payment Gateway service images"

# Zonal cluster, no default node pool (--num-nodes 0), so the only nodes
# that ever run are the spot pool created below
gcloud container clusters create credit-card-demo \
  --zone "${GKE_ZONE}" \
  --num-nodes 0

# Spot node pool: 2 x e2-standard-4. At replicas: 2 the 8 services request
# ~4 CPU and ~6Gi, plus ~1 CPU and ~2Gi for infra, which does not fit on
# e2-medium (2 vCPU each). Services request 250m CPU (limit 2) because a
# Spring Boot JVM needs a CPU burst to start; a tight limit throttles it.
gcloud container node-pools create spot-pool \
  --cluster credit-card-demo \
  --zone "${GKE_ZONE}" \
  --spot \
  --machine-type e2-standard-4 \
  --num-nodes 2

# Point kubectl at it
gcloud container clusters get-credentials credit-card-demo --zone "${GKE_ZONE}"

# $5 budget alert -- replace BILLING_ACCOUNT_ID with your own
# (gcloud billing accounts list)
gcloud billing budgets create \
  --billing-account=BILLING_ACCOUNT_ID \
  --display-name="credit-card-demo" \
  --budget-amount=5 \
  --threshold-rule=percent=0.5 \
  --threshold-rule=percent=1.0
```

## Secrets

No Secret is committed, and nothing falls back to `.env.example`. One script
creates all of them in whichever cluster your kubectl context points at, from
your local `.env` (git-ignored):

```bash
./scripts/k8s-secrets.sh
```

`scripts/gke-deploy.sh` (and `scripts/k8s-up.sh` for kind) run it for you
before building anything, so a missing value stops the deploy up front. It
refuses to run if one is missing, and it rejects the `change-me-*` placeholder
passwords from `.env.example`.

| In `.env` | Required | Used for |
|---|---|---|
| `DB_USERNAME`, `DB_PASSWORD` (may be empty, must be declared), `VAULT_DEV_ROOT_TOKEN` | yes | every service's DB and Vault access |
| `DEMO_FRONT_DESK_PASSWORD`, `DEMO_HOUSEKEEPING_PASSWORD`, `DEMO_MERCHANT_PASSWORD`, `DEMO_ADMIN_PASSWORD` | yes | `auth-mock-secrets`: the in-cluster dev login (`k8s/infra/auth-mock.yaml`) has no default passwords and will not start without them |
| `MASTERCARD_DEV_CONSUMER_KEY`, `MASTERCARD_DEV_KEY_PATH` (the `.p12`, e.g. in `~/.mastercard`), `MASTERCARD_DEV_KEY_ALIAS`, `MASTERCARD_DEV_KEYSTORE_PASSWORD` | all four or none | `mastercard-secrets` |

**Mastercard is off unless that Secret exists.** With none of the four set, the
script creates no `mastercard-secrets` (and deletes a stale one), and
transaction-service skips real card validation: a well-formed card passes. With
all four set, the Secret holds the `.p12` and its credentials;
transaction-service mounts the `.p12` read-only at `/run/mastercard/dev.p12`,
reads the rest as environment variables, and switches on the `dev` profile
from the Secret. The key never goes into a ConfigMap or an image. Partly set
is an error, not a guess.

Other services that need the cluster's pieces:

- **booking-service** has the same shape as the others (Deployment, Service,
  ConfigMap `booking-service-config` for non-secret settings, Secret
  `booking-service-secrets`). api-gateway reaches it through
  `BOOKING_SERVICE_URL`.
- **reporting-service** reads booking tables through the read-only
  `reporting_ro` DB user (created by booking-service's V17 migration; no
  password on the `--insecure` CockroachDB). Its Secret carries
  `REPORTING_BOOKING_DB_URL` and `REPORTING_BOOKING_DB_USERNAME`, and it waits
  for booking-service to be up so that user exists.

## Startup

Spring Boot plus Flyway migrations on a cold, shared node can take many
minutes, and a pod killed mid-migration just starts over. Rather than a
separate migration Job, every service keeps its Flyway-on-start behaviour and
has a **startup probe that allows 15 minutes** (`periodSeconds: 10` x
`failureThreshold: 90`); the liveness probe only takes over after the pod
has been ready once. CPU is `requests: 250m`, `limits: 2` (a 500m limit
throttled the JVM during startup).

## Deploy

```bash
GCP_PROJECT_ID=my-project AR_REPO=credit-card ./scripts/gke-deploy.sh
```

(`AR_REPO` only needs to be set if your repo isn't named `credit-card`
— pass whatever you actually created above.)

Builds all 8 service jars, builds and pushes their images to Artifact
Registry, then applies the full stack via `k8s/overlays/gke` (the same
manifests as kind, at the base's `replicas: 2`, with images rewritten to
the registry path instead of a local-only one). See
[k8s/overlays/gke/kustomization.yaml.tmpl](../k8s/overlays/gke/kustomization.yaml.tmpl)
for exactly what it changes from the base.

**Building on Apple Silicon (M-series Mac):** `docker build` there
produces an arm64 image by default, but GKE's standard node pools (and
the `e2-*`/`n2-*` machine types in this doc) are amd64 — the pods will
sit in `CrashLoopBackOff`/`exec format error` otherwise. Add
`--platform linux/amd64` to the `docker build` line in
`scripts/gke-deploy.sh` if you're on Apple Silicon; it's not the
default in the script because it slows down the (far more common)
local kind workflow for no benefit there.

**Running the e2e suite against this cluster**, once it's up:

```bash
./scripts/e2e-test.sh --target kind
```

Despite the flag's name, nothing in `--target kind` is actually
kind-specific — it just drives everything through `kubectl`
port-forwards and `kubectl exec`/`kubectl scale`, which work identically
against whatever cluster your current kubectl context points at. There
is no separate `--target gke`; point your context at the GKE cluster
(`gcloud container clusters get-credentials ...`) and use `--target
kind` as-is.

## Between demos

The spot node pool is the main cost while idle (the first zonal cluster
per billing account skips GKE's cluster management fee; Artifact
Registry storage at this scale is a few cents). Scale it to 0 when
you're not using it, back to 2 when you are — nothing else needs to be
re-applied; Kubernetes reschedules every existing Deployment once nodes
are Ready again.

```bash
GCP_PROJECT_ID=my-project ./scripts/demo-down.sh   # 0 nodes
GCP_PROJECT_ID=my-project ./scripts/demo-up.sh     # back to 2
```

## Known difference from kind: ext4's `lost+found`

GKE's persistent-disk-backed PVCs are ext4-formatted, and every ext4
filesystem has a `lost+found` directory at its root (for orphaned-inode
recovery after an unclean shutdown) — kind's storage is a plain
bind-mounted directory on the node container, so it never has one.
Kafka's log-dir scanner treats every entry under `KAFKA_LOG_DIRS` as a
`<topic>-<partition>` directory and refuses to start otherwise
(`Found directory ... not in the form of topic-partition`), which only
surfaces on a real cluster like this one. Already fixed in
`k8s/infra/kafka.yaml` by pointing `KAFKA_LOG_DIRS` at a subdirectory of
the PVC mount rather than its root, so `lost+found` (which stays at the
mount's top level) is never something Kafka looks at, on either target
— nothing you need to do, just worth knowing if a future infra change
touches that file. CockroachDB and Zookeeper's PVCs have the same
`lost+found` directory but aren't affected: CockroachDB's Pebble engine
doesn't scan for unrecognized entries, and Zookeeper's own data/log
dirs were already subdirectories of its mount, not the mount root.

## Tear down entirely

```bash
gcloud container clusters delete credit-card-demo --zone "${GKE_ZONE}"
gcloud artifacts repositories delete credit-card --location="${AR_REGION}"
```
