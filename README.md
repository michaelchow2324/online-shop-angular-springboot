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

Locally, Postgres, MinIO, and Mailhog run in Docker; the API and Angular app run on the host.

## Tech stack

| | |
|---|---|
| Frontend | Angular 21, SSR, NGXS, Bootstrap 5 |
| Backend | Java 21, Spring Boot 3.5, Spring Security, JPA, Mail |
| Payments | Stripe Checkout + Refunds |
| Data | PostgreSQL 15, Flyway |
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

## Run locally

Prereqs: Java 21, Node 20+, Docker.

```bash
# 1. Postgres, MinIO, Mailhog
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

**Catalog data:** products live in Postgres (Docker volume); local images live in MinIO. Restarting the API does not wipe admin edits. Full restore: [`deploy/scripts/backup-all.sh`](deploy/scripts/backup-all.sh) / [`backup-all.ps1`](deploy/scripts/backup-all.ps1) (cron in [`deploy/scripts/crontab.example`](deploy/scripts/crontab.example)). To rebuild only the catalog, use Import on `/admin/products`. Details: [`deploy/scripts/README.md`](deploy/scripts/README.md).

```bash
cd backend/online-store-api && ./mvnw test
```
