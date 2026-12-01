# Kubernetes lab (kind)

Local Kubernetes for **Lovely Dearly**: namespace `lovely-dearly`, cluster name `lovely-dearly`, Ingress on **host port 8080**.

Production stays Caddy + Compose on the VPS. This folder is the kind lab only.

**Status (work packages A–E):** hardened `:lab` images and lab Compose (A); base manifests + Ingress on kind (B); Actuator probes + resources (C); Postgres StatefulSet, PVC survival, backup/restore, 2 API replicas with Flyway lock (D); GitHub Actions verify + SHA-tagged GHCR push + kind smoke / rollback practice (E). Overlays beyond local/ci, observability, and recorded failure demos are F–H. Interviewer overview: root [`README.md`](../README.md) § *Kubernetes reliability lab*.

## Prerequisites

- Docker Desktop running (do **not** enable Docker Desktop’s built-in Kubernetes)
- `kind` and `kubectl` on `PATH`
- Lab images already built (package A):
  - `online-store-api:lab`
  - `lovely-dearly-frontend:lab` (built with `SITE_URL=http://localhost:8080`)
- Lab Compose down so host **8080** is free:

```powershell
cd deploy
docker compose -f docker-compose.lab.yml --env-file .env.lab down
```

## Layout

```text
k8s/
  kind/cluster.yaml          # kind: host 8080 → node 80 (Ingress)
  base/
    namespace.yaml
    configmap.yaml           # non-secrets (JDBC host is Service DNS `db`)
    secret.example.yaml      # key names only — do not apply; do not commit real values
    db-service.yaml          # headless Service `db`
    db-statefulset.yaml      # Postgres StatefulSet `db` → pod `db-0` + PVC
    db-backup-cronjob.yaml   # pg_dump CronJob + backup PVC
    db-backup-check-pod.yaml # one-off helper to copy a dump out (not in kustomization)
    minio.yaml               # lab object storage (not prod)
    backend.yaml             # API Deployment + Service
    frontend.yaml            # storefront Deployment + Service
    ingress.yaml             # /, /api, /actuator
    kustomization.yaml
  overlays/local/            # kind lab: :lab images, imagePullPolicy Never
  overlays/ci/               # GHCR names; newTag REPLACE_SHA (CI substitutes commit)
```

## Start the lab (in order)

Run from the repo root. Do not paste real secret values into this file — key names live in [`base/secret.example.yaml`](base/secret.example.yaml).

```powershell
# 1. Stop lab Compose first so host port 8080 is free.
kind create cluster --config k8s/kind/cluster.yaml

# 2. Ingress controller for kind (binds the node ports kind mapped)
kubectl apply -f https://raw.githubusercontent.com/kubernetes/ingress-nginx/main/deploy/static/provider/kind/deploy.yaml
kubectl -n ingress-nginx rollout status deployment/ingress-nginx-controller --timeout=180s

# 3. Copy local lab images into the kind node (required with imagePullPolicy: Never)
kind load docker-image online-store-api:lab --name lovely-dearly
kind load docker-image lovely-dearly-frontend:lab --name lovely-dearly

# 4. Namespace, then the live Secret (values stay out of git)
kubectl apply -f k8s/base/namespace.yaml
kubectl -n lovely-dearly create secret generic lovely-dearly-secrets `
  --from-literal=SPRING_DATASOURCE_PASSWORD=<db-password> `
  --from-literal=POSTGRES_PASSWORD=<db-password> `
  --from-literal=APP_JWT_SECRET=<at-least-32-chars> `
  --from-literal=STRIPE_SECRET_KEY=<sk_test_...> `
  --from-literal=STRIPE_WEBHOOK_SECRET=<whsec_...> `
  --from-literal=STORAGE_MINIO_ACCESS_KEY=<minio-user> `
  --from-literal=STORAGE_MINIO_SECRET_KEY=<minio-password>

# 5. Apply the shop (ConfigMap, StatefulSet, Deployments, Services, Ingress, MinIO)
kubectl apply -k k8s/overlays/local
```

`POSTGRES_PASSWORD` and `SPRING_DATASOURCE_PASSWORD` must match. Confirm keys exist without printing values:

```powershell
kubectl -n lovely-dearly get secret lovely-dearly-secrets -o jsonpath="{.data}" | ConvertFrom-Json | Get-Member -MemberType NoteProperty
```

Wait for ready pods, then smoke-test through Ingress:

```powershell
kubectl -n lovely-dearly get pods
kubectl -n lovely-dearly rollout status statefulset/db --timeout=180s
kubectl -n lovely-dearly rollout status deployment/backend --timeout=300s
kubectl -n lovely-dearly rollout status deployment/frontend --timeout=120s

curl.exe -sS http://localhost:8080/actuator/health
curl.exe -sS -o NUL -w "%{http_code}" http://localhost:8080/
curl.exe -sS -o NUL -w "%{http_code}" http://localhost:8080/api/products
```

Health JSON should contain `"status":"UP"`. Storefront and `/api/products` should return `200`. Health is `/actuator/health`, not `/api/actuator/health`.

## How a request reaches a pod

```text
Browser  http://localhost:8080
  → kind port map → Ingress (nginx) :80
       → Service/frontend → frontend pod :4000     /
       → Service/backend  → backend pod  :8080     /api and /actuator
              → Service/db    → db-0 (StatefulSet) :5432
              → Service/minio → minio pod          :9000   (lab only)
```

**Why this shape matters**

| Piece | Role in this lab |
|---|---|
| **kind** | Single-node cluster on Docker; `extraPortMappings` publish Ingress `:80` as host `:8080`. |
| **Namespace** | Isolates shop objects under `lovely-dearly`. |
| **ConfigMap** | Non-secret env (JDBC URL uses Service name `db`, not a pod IP). |
| **Secret** | Credentials created with `kubectl`; never committed. |
| **Service** | Stable DNS + endpoints. Frontend/backend/minio are ClusterIP; `db` is headless (`clusterIP: None`) for the StatefulSet. |
| **Deployment** | Stateless API and storefront. Pods can die and come back with new IPs; Services update endpoints. |
| **StatefulSet** | Postgres with stable identity `db-0` and a PVC so data survives pod restarts. |
| **Ingress** | Path routing: `/` → frontend, `/api` and `/actuator` → backend. |
| **Kustomize** | `overlays/local` applies everything in `base/` (except the live Secret). |
| **Probes** | Backend startup/readiness/liveness hit `/actuator/health` so a slow Flyway boot is not killed early. |

The master idea: apps find each other by **Service DNS**, not pod IP. Delete the backend pod and the endpoint list moves to the new IP; the browser still calls `localhost:8080`.

```powershell
kubectl -n lovely-dearly get endpoints backend
kubectl -n lovely-dearly delete pod -l app=backend
kubectl -n lovely-dearly get pods -l app=backend -o wide
kubectl -n lovely-dearly get endpoints backend
curl.exe -sS http://localhost:8080/actuator/health
```

## Useful commands

```powershell
kubectl -n lovely-dearly get all,ingress,pvc
kubectl -n lovely-dearly logs deploy/backend --tail=100
kubectl -n lovely-dearly describe pod -l app=backend
kubectl -n lovely-dearly rollout restart deployment/backend

# Config change without rebuilding the image
kubectl -n lovely-dearly edit configmap lovely-dearly-config
kubectl -n lovely-dearly rollout restart deployment/backend
```

## Backup (lab)

CronJob `db-backup` runs `pg_dump` into PVC `db-backup` (gzip at `/backup/storedb.sql.gz`). Run one Job now instead of waiting for the schedule:

```powershell
kubectl -n lovely-dearly create job db-backup-now --from=cronjob/db-backup
kubectl -n lovely-dearly wait --for=condition=complete job/db-backup-now --timeout=120s
```

Copy the dump to the Windows host via a helper pod that mounts the same PVC (PowerShell often breaks `kubectl run --overrides`, so use the yaml):

```powershell
kubectl apply -f k8s/base/db-backup-check-pod.yaml
kubectl -n lovely-dearly wait --for=condition=Ready pod/db-backup-check --timeout=60s
kubectl -n lovely-dearly cp db-backup-check:/backup/storedb.sql.gz .\storedb-lab.sql.gz
kubectl -n lovely-dearly delete pod db-backup-check
```

Do not commit `storedb-lab.sql.gz`.

## Restore

A dump you have never restored is not a backup story. Restore into a second database so you do not overwrite live `storedb`.

```powershell
kubectl -n lovely-dearly exec db-0 -- psql -U store -d postgres -c "CREATE DATABASE storedb_restore;"
kubectl -n lovely-dearly cp .\storedb-lab.sql.gz db-0:/tmp/storedb.sql.gz
kubectl -n lovely-dearly exec db-0 -- sh -c "gunzip -c /tmp/storedb.sql.gz | psql -U store -d storedb_restore"
kubectl -n lovely-dearly exec db-0 -- psql -U store -d storedb_restore -c "\dt"
```

`\dt` should list shop tables (for example `shop_order`) and the Flyway history table. Drop the proof database when finished:

```powershell
kubectl -n lovely-dearly exec db-0 -- psql -U store -d postgres -c "DROP DATABASE storedb_restore;"
```

## Tear down

```powershell
kubectl delete -k k8s/overlays/local
kubectl -n lovely-dearly delete secret lovely-dearly-secrets
kind delete cluster --name lovely-dearly
```

## Locked names

| Thing | Name |
|---|---|
| Namespace / kind cluster | `lovely-dearly` |
| Database StatefulSet + Service | `db` (pod `db-0`) |
| JDBC | `jdbc:postgresql://db:5432/storedb` |
| API / storefront | `backend` / `frontend` |
| ConfigMap / Secret | `lovely-dearly-config` / `lovely-dearly-secrets` |
| Lab object storage | `minio` (lab only) |
