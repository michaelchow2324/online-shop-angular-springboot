# Lovely Dearly — Online Shop

Canadian e-commerce shop: **Angular** storefront, **Spring Boot** API, **Stripe** checkout, and Docker on a VPS.

The UI started from a [ThemeForest Multikart](https://themeforest.net/item/multikart-responsive-angular-ecommerce-template/23621181) Angular theme. Catalog, checkout, payments, auth, admin fulfillment, email, and production deploy are original.

## Features

- Catalog, cart, guest and account checkout
- Stripe Checkout + signed webhooks; admin full refunds
- JWT auth (register, login, email verification); guest orders can be claimed after verify
- Account: profile, order history, address book
- Admin: products (add/edit/images/categories/enable), orders (ship, refund)
- Catalog CSV import/export; scheduled Postgres + MinIO dumps (`deploy/scripts/`)
- GST/HST by destination province; shipping zones (Ontario / rest of Canada / remote)
- Transactional email: verify, paid, shipped, refunded
- Angular SSR; i18n (English, French, Traditional Chinese)
- Abandoned unpaid checkouts auto-cancel after 24 hours

**Order flow:** `PENDING_PAYMENT` → `PAID` → `SHIPPED` / `REFUNDED`

## Architecture

```text
Browser
   │ HTTPS
   ▼
Caddy ──► Angular SSR (storefront)
   │
   └── /api/* ──► Spring Boot ──► PostgreSQL
                      │
                      ├── Stripe (Checkout, webhooks, refunds)
                      └── Cloudflare R2 (product images)
```

Locally, Postgres, MinIO, Mailhog, and Kafka run in Docker; the API and Angular app run on the host.

## Tech stack

| | |
|---|---|
| Frontend | Angular 21, SSR, NGXS, Bootstrap 5 |
| Backend | Java 21, Spring Boot 3.5, Spring Security, JPA, Mail |
| Payments | Stripe Checkout + Refunds |
| Data | PostgreSQL 15, Flyway |
| Events | Apache Kafka 3.9 (local lab), Spring Kafka |
| Storage | MinIO (local) / Cloudflare R2 (prod) |
| Infra | Docker Compose, Caddy, Hetzner VPS; kind + Kustomize lab |
| CI | GitHub Actions → tests, SHA-tagged GHCR images, manifest render |

## Layout

```text
├── frontend/my-website/       Angular storefront + SSR
├── backend/online-store-api/  Spring Boot API, Flyway, tests
├── deploy/                    Production Compose (Hetzner) + lab Compose
├── k8s/                       kind lab: base manifests + local/ci overlays
└── .github/workflows/ci.yml   PR verify + main image push + kind smoke
```

## Kubernetes reliability lab (work packages A–E)

Production remains **Caddy + Compose on Hetzner**. The `k8s/` tree is a **local kind lab** (namespace / cluster `lovely-dearly`) used to practice packaging, probes, StatefulSet Postgres, CI, and rollback — not a public cluster.

**Implemented**

| Package | What is in git |
|---|---|
| **A** | Multi-stage, pinned, non-root images (`online-store-api:lab`, `lovely-dearly-frontend:lab`); lab Compose with service DNS (`db`, `backend`, `frontend`) |
| **B** | kind cluster + Ingress; Deployments / Services / ConfigMap / Secret pattern; path routing `/` → frontend, `/api` + `/actuator` → backend |
| **C** | Actuator probe groups; startup / liveness / readiness on the backend; CPU/memory requests and limits |
| **D** | Postgres `StatefulSet` `db` + PVC; Flyway on API startup (safe with **2** backend replicas); `db-backup` CronJob + documented restore in [`k8s/README.md`](k8s/README.md) |
| **E** | CI: `./mvnw verify`, frontend `npm run build`, `kubectl kustomize` CI overlay with **commit SHA** tags (not `latest`); main pushes images to GHCR; optional kind smoke + `rollout undo` / pin-previous-SHA rollback practice |

**Not yet (F–H):** richer overlays for other environments, Prometheus/Grafana dashboards, recorded failure-demo transcripts in the README.

**Request path (kind)**

```text
Browser  http://localhost:8080
  → kind port map → Ingress (nginx) :80
       → Service/frontend → frontend pod :4000     /
       → Service/backend  → backend pod  :8080     /api, /actuator
              → Service/db    → db-0 (StatefulSet) :5432
              → Service/minio → minio (lab object storage only)
```

**How to run the lab:** full ordered commands are in [`k8s/README.md`](k8s/README.md) (build `:lab` images → `kind create` → load images → create Secret → `kubectl apply -k k8s/overlays/local`). Lab Compose: `deploy/docker-compose.lab.yml` (stop it before kind — both want host **8080**).

**CI honesty:** PR jobs prove tests + build + SHA-tagged manifests. The `images` job pushes GHCR tags on `main` only. Kind smoke loads local `:lab` images (`imagePullPolicy: Never`); pulling private GHCR tags into kind needs a pull secret (later overlay work). Rollback on kind: `kubectl rollout undo deployment/backend` (or reload `:lab`).

## Kafka order-events lab

Local lab for interview discussion of durable order events. Kafka runs as one broker in the backend Compose file. Production stays Caddy + Compose on the VPS, and that stack does not include Kafka.

Payment stays in Postgres and Stripe. After the paid transaction commits, the API publishes an `OrderPlaced` record. A consumer in the same API process decrements stock. Paid email still goes out through the existing in-process `AFTER_COMMIT` listener.

### Flow

```text
Stripe webhook
  → mark order PAID and COMMIT in Postgres
  → OrderPaidEvent
       ├─ OrderNotificationListener     paid email (Mailhog locally)
       └─ OrderPlacedKafkaPublisher     AFTER_COMMIT
              → topic order-events      key = orderId
                    → group inventory-service
                         → decrement product.stock_quantity
                         → insert processed_events (eventId)
```

| Piece | Value |
|---|---|
| Broker | `apache/kafka:3.9.1`, KRaft, host `localhost:9092` |
| Topic | `order-events`, 3 partitions, replication factor 1 |
| Dead letter | `order-events-dlq`, 1 partition |
| Key | `orderId` as a string, so one order’s records stay on one partition |
| Consumer group | `inventory-service` |
| Payload | JSON: `eventId`, `orderId`, line items, totals, `paidAt` |
| Offset commit | Manual ack after the handler finishes (`enable-auto-commit=false`) |

Code: `OrderPlacedKafkaPublisher`, `OrderPlacedConsumer`, `ProcessedEvent`, Flyway `V21__add_stock_and_processed_events.sql`.

### Delivery behaviour

Kafka delivery is at-least-once. Correctness for stock comes from the consumer:

- `eventId` is the dedupe key. If `processed_events` already has that id, the consumer logs `duplicate OrderPlaced … — skip` and acknowledges.
- A new event decrements stock only when `stock_quantity` is at least the line quantity, then inserts the `processed_events` row in the same transaction, then acknowledges.
- An event published while the API is stopped stays on the broker. After restart, `inventory-service` continues from the last committed offset and applies the event once.
- Invalid JSON, an invalid line, or insufficient stock is written to `order-events-dlq` and acknowledged, so the next record on that partition can still be processed.
- Producer `acks=all` and `enable.idempotence=true` cover producer retries to the broker. They do not make the database update exactly-once by themselves.

Publish runs after commit. A crash or Kafka outage between the paid commit and a successful send is logged, and the order stays `PAID`. The follow-up for that window is a transactional outbox, which is not in this lab.

Ordering is per order: the same `orderId` key maps to the same partition. There is no global order across the topic.

### How to run the lab

From `backend/online-store-api`, with Docker up:

```bash
docker compose up -d
docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --create --if-not-exists --topic order-events --partitions 3 --replication-factor 1
docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --create --if-not-exists --topic order-events-dlq --partitions 1 --replication-factor 1
```

Start the API with the `dev` profile so it uses `localhost:9092`. A paid checkout (Stripe webhook forwarded locally) publishes `OrderPlaced`. The API log shows `Published OrderPlaced …` and then `Processed OrderPlaced …`.

Useful checks:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group inventory-service
docker compose exec db psql -U store -d storedb -c "SELECT id, stock_quantity FROM product WHERE id = 89;"
docker compose exec db psql -U store -d storedb -c "SELECT event_id, order_id, processed_at FROM processed_events ORDER BY processed_at;"
```

Lag on `inventory-service` is how far that group is behind the end of each partition. If stock did not change, check lag, then `processed_events`, then whether the publish log line appeared.

### What this lab is for in an interview

A local event-driven checkout: `OrderPlaced` on Kafka, an idempotent inventory consumer, replay after the consumer is down, and a dead-letter path for poison messages.

| Question | Answer from this lab |
|---|---|
| Why Kafka, when Spring events already send email? | The in-process listener lives and dies with the API process. The Kafka record stays on the broker, so stock work can run later, including after a restart. |
| Why key by `orderId`? | The same key is hashed to the same partition, so that order’s records keep their order. |
| What do 3 partitions allow? | Members of one consumer group can split partitions and read in parallel. |
| Two groups vs two members of one group? | Separate groups each read the stream. Members of one group share the partitions. |
| When is the offset committed? | After stock decrement and the dedupe row, via manual acknowledgement. |
| What if the same `eventId` arrives twice? | The second delivery is skipped, and stock moves only on the first successful process. |
| What if Kafka is down when payment commits? | The order stays paid. The publish failure is logged. Without an outbox, that event is not stored for a later retry. |
| What stops a poison message from blocking later records? | The bad record goes to `order-events-dlq`, the offset is acknowledged, and the consumer continues. |

## Run locally

Prereqs: Java 21, Node 20+, Docker.

```bash
# 1. Postgres, MinIO, Mailhog, Kafka
cd backend/online-store-api
docker compose up -d

# 2. API — copy the template, fill DB / MinIO / Stripe test keys
cp src/main/resources/application-dev.properties.template src/main/resources/application-dev.properties
./mvnw spring-boot:run -Dspring-boot.run.profiles=dev

# 3. Storefront
cd frontend/my-website
npm install
npm start
```

| | URL |
|---|---|
| Shop | http://localhost:4200 |
| Admin | http://localhost:4200/admin |
| API health | http://localhost:8080/actuator/health |
| Mailhog | http://localhost:8025 |

Stripe webhooks: `stripe listen --forward-to localhost:8080/api/payments/stripe/webhook`

Kafka topics for the order-events lab are created once; see [Kafka order-events lab](#kafka-order-events-lab).

**Catalog data:** products live in Postgres (Docker volume); local images live in MinIO. Restarting the API does not wipe admin edits. Full restore: [`deploy/scripts/backup-all.sh`](deploy/scripts/backup-all.sh) / [`backup-all.ps1`](deploy/scripts/backup-all.ps1) (cron in [`deploy/scripts/crontab.example`](deploy/scripts/crontab.example)). To rebuild only the catalog, use Import on `/admin/products`. Details: [`deploy/scripts/README.md`](deploy/scripts/README.md).

```bash
cd backend/online-store-api && ./mvnw test
```
