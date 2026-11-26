# BridgeNotiBank — Phase 0 Cloudflare Worker + D1 Setup

## 1. Local TDD Tests (Node 24, no Wrangler binary required)

```bash
cd backend/phase0-worker
npm run check
npm test
```

## 2. Provision Cloudflare D1 & Deploy Worker

Run from a machine with `wrangler` + `workerd` support and `wrangler login`:

```bash
cd backend/phase0-worker

# 1) Create D1 database and put returned database_id into wrangler.toml
npx wrangler d1 create bridgenotibank-phase0

# 2) Apply Phase 0 migration
npx wrangler d1 migrations apply bridgenotibank-phase0 --remote

# 3) Configure Phase 0 secrets
npx wrangler secret put PHASE0_TEST_TOKEN
npx wrangler secret put FCM_ACCESS_TOKEN

# Optional: set FCM_PROJECT_ID in wrangler.toml [vars] or via dashboard
# 4) Deploy Worker
npx wrangler deploy
```

## 3. Endpoints

- `GET /health` — Public health check
- `POST /phase0/trigger` — Create 1–20 synthetic `credit` events and send FCM (`variant: "A" | "B"`)
- `GET /phase0/sync?cursor=0&limit=50` — Cursor replay for Variant B and offline recovery
- `POST /phase0/ack` — Idempotent per-device latency telemetry (`fcmReceivedAt`, `dbPersistedAt`, `popupShownAt`, `ackSentAt`)
- `GET /phase0/report` — Delivery rate and `p50`/`p95`/`p99` breakdown across Variant A and Variant B
