# Backend D1 + Worker

Worker routes live in `worker.mjs`; SQL migrations are append-only under `migrations/`. Cloudflare Worker owns no long-running state. D1 is authoritative. One scheduled trigger handles finite push retry, Telegram realtime (opt-in), and one bounded monthly archive step; partial failures keep persisted per-part state and retry safely.

## Create new resources

Use the Android UI `Quản trị → Tạo D1/Worker`. It creates a new D1 only, applies both migrations statement-by-statement with resumable `ALTER` checks, refuses a Worker name it did not create in this UI session, and deploys modules by bounded multipart HTTPS. Bind the newly created D1 as `DB`, a `*/5 * * * *` cron. Then install secrets from the app UI: `ADMIN_TOKEN`, `FCM_SERVICE_ACCOUNT`, optional `TELEGRAM_BOT_TOKEN`/`TELEGRAM_CHAT_ID`. The Firebase service account must permit FCM send; do not store it in Actions/repository. New-resource provisioning and secret changes require the account-level Worker/D1 permissions described in the UI. This cannot be used against existing Worker names.

For manual deployment, create a completely new Cloudflare account resource set, set `DB` from `wrangler.example.toml` and run `wrangler d1 migrations apply bridgenotibank-new --remote` using the two SQL files. Set the cron and secrets in dashboard. Never paste secrets into TOML or commit `.dev.vars`. Use a new Firebase project and package `vn.bridgenotibank`.

## Credentials and roles

Admin credential is owner-only and stored as a Worker secret. Sender and receiver credentials are random, individually scoped, stored in Android Keystore, and only their SHA-256 digest is in D1. Pair code is one-time/10-minute and redemption creates a disabled receiver awaiting owner approval. Revoke disables API access, clears FCM token and stops further push; already delivered data cannot be remotely recalled. Rate limit by device/minute and pairing source/minute is persisted in D1.

Sender endpoint only accepts normalized events; no raw notification or memo is part of schema. It rejects OTP/authentication markers. FCM is a hint; D1 replay/cursor is the source of truth. ACK means durable daily receipt ID, not that popup/audio was perceived. Mode generations and day boundaries prevent old callbacks from ACKing after mode switch/day expiry.

## Archive and restore

TEST-only events are excluded from financial archives and expire after one day. Production retry leases use bounded exponential backoff until ACK or the 24-hour device delivery window expires.

Event IDs are tombstoned for 60 days after cleanup, so late source retries cannot silently create a second notification; TEST-only events are excluded from archives and expire after one day.

The cron finds a closed Vietnam calendar month, captures its D1 sequence watermark, and handles one file per tick. It produces bounded JSON and CSV parts, totals by bank/currency/scale/direction, report and manifest. It sends each part to the configured Telegram group, saves Telegram message/file ID, downloads the bytes again, checks size and SHA-256, and advances `VERIFIED` only after every part. D1 cleanup is paginated and deletes only the verified month/watermark; unexpired recipient deliveries hold individual events. Event ID/fingerprint tombstones remain for 60 days to reject late retries without recreating transactions. Archive parts stay in Telegram long-term. Telegram cannot promise permanent retention or deduplicate a timeout after upload; duplicate files can occur, but unverified parts never permit deletion.

Admin UI “Chạy thêm một bước” advances one part manually. `/v1/admin/status` shows safe counts/status only. Restore requires an exact JSON part plus the manifest SHA; it writes events with `restored=1`, creates no deliveries/relay and performs no audio/display side effect. Test restore on a new empty D1 and compare all manifest counts/totals before relying on it.

Monthly archive is staged and requires real Telegram API/Cloudflare verification before deleting rows. It has not been exercised against live accounts in this repository session.

## Tests

CI runs Node 24 with real SQLite in memory: pair approval/one-use expiry, role/revoke isolation, event idempotency/conflict, paginated replay, ACK state, retry expiry, Telegram failure/hash mismatch, verified cleanup, tombstone conflict and restore without side effects. D1 network consistency, FCM/OAuth, Cron timing, Cloudflare quotas and Telegram Group permission require live-project acceptance tests.
