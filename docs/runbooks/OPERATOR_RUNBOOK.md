# BridgeNotiBank — Operator & Administrator Runbook
**Package:** `com.bridgenotibank.app`  
**Backend:** Cloudflare Worker + Cloudflare D1 Database  
**Target:** Production & Multi-Device Deployment  

---

## 1. Overview & Single-APK Architecture

BridgeNotiBank replaces the legacy two-app setup (TingTing `app-sender` + `app-pos`) with a single, hardened, battery-optimized Android APK (`minSdk 24`, Android 7.0+) operating in one of three mutually exclusive modes:
1. **SENDER Mode:** Runs `NotificationListenerService` with fail-closed allowlist, drops all OTPs/auth notifications, parses credit notifications with the local Rule Engine, and sends to Cloudflare D1 via an offline-capable Outbox.
2. **RECEIVER Mode:** Subscribes to incoming transactions, persists them in a local deduplicated SQLite Inbox, triggers optional TTS and Ting Ting chime, respects per-weekday Quiet Hours schedules, and sends per-device ACKs.
3. **POS Mode:** Optimized for low-RAM cashier POS terminals (Sunmi, iMin, Pax, Android 7+), strictly bounds local SQLite history to 50 items, runs a 2-tier floating banner (`FLAG_NOT_FOCUSABLE`), never initializes TTS, and respects the 5-minute freshness cutoff.

---

## 2. Hardware Terminal Installation & Permissions

### 2.1 ADB Installation (Play Store Installer Simulation)
Some Android POS devices and custom ROMs (ColorOS, MIUI, EMUI) aggressively restrict background services for apps installed without a store signature. Always install using the `-i "com.android.vending"` flag:

```bash
# Verify device connection
adb devices -l

# Install with Play Store installer identity
adb install -r -d -i "com.android.vending" app-release.apk
```

### 2.2 Permissions Setup via ADB (Automated Provisioning)
Run the following script to pre-grant all necessary permissions on POS/Sender devices without manual UI taps:

```bash
PKG="com.bridgenotibank.app"

# Grant notification posting (Android 13+)
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null || true

# Grant Notification Listener Service access (SENDER Mode)
adb shell cmd notification allow_listener $PKG/com.bridgenotibank.app.sender.BridgeNotificationListenerService

# Grant System Alert Window (Overlay Banner for POS Mode)
adb shell appops set $PKG SYSTEM_ALERT_WINDOW allow

# Disable battery optimizations (Whitelisting for 24/7 background operation)
adb shell dumpsys deviceidle whitelist +$PKG
```

---

## 3. Cloudflare Worker & D1 Setup

### 3.1 Initial Deployment
```bash
cd backend/worker

# Create D1 database
npx wrangler d1 create bridgenotibank

# Execute migration scripts
npx wrangler d1 execute bridgenotibank --file=./migrations/0001_initial_schema.sql
npx wrangler d1 execute bridgenotibank --file=./migrations/0002_telegram_and_archive.sql

# Set required secrets
npx wrangler secret put OWNER_ADMIN_SECRET
npx wrangler secret put FCM_ACCESS_TOKEN
```

### 3.2 `OWNER_ADMIN_SECRET` Setup & Rotation
- **Initial Setup:** Generate a high-entropy secret (>= 32 chars):
  ```bash
  openssl rand -hex 32
  ```
- **Device Bootstrap:** The Primary Sender exchanges `OWNER_ADMIN_SECRET` via `POST /api/v1/owner/bootstrap` to obtain a scoped, revocable `ownerToken`. The raw `OWNER_ADMIN_SECRET` is never stored on disk in the Android application.
- **Secret Rotation:**
  1. Update secret in Cloudflare: `npx wrangler secret put OWNER_ADMIN_SECRET`.
  2. The existing `ownerToken` remains valid in D1 until re-bootstrapped or revoked in `owner_devices`.
  3. Re-bootstrap Primary Sender by sending the new secret in the App Settings.

---

## 4. Device Pairing & Revocation Protocol

BridgeNotiBank enforces **zero-trust device pairing** (no open registration or shared passwords).

### 4.1 Onboarding a New POS or Receiver Device
1. **Primary Sender (Owner):**
   - Tap **"Tạo mã ghép nối"** in Settings.
   - App requests `POST /api/v1/pairing/generate` and displays a **6-digit pairing code** with a 10-minute expiry.
2. **New Device (POS or Receiver):**
   - Enter Worker URL and the 6-digit code.
   - App submits `POST /api/v1/pairing/request` and shows "Đang chờ chủ quán phê duyệt...".
3. **Primary Sender (Owner):**
   - App receives pending request notification or views list via `GET /api/v1/pairing/pending`.
   - Tap **"Phê duyệt"** (`POST /api/v1/pairing/approve`).
4. **New Device:**
   - Polls `GET /api/v1/pairing/poll`, downloads one-time scoped `deviceToken`, and securely saves it in SQLite `device_auth`. The pairing code is permanently burned (`status = 'USED'`).

### 4.2 Revoking a Compromised or Stolen Device
If a cashier POS terminal is lost or reassigned:
1. Open Owner App -> **"Quản lý thiết bị"** (`GET /api/v1/devices`).
2. Locate the terminal `deviceId` (e.g. `pos-term-7`).
3. Tap **"Thu hồi quyền"** (`POST /api/v1/devices/revoke`).
4. The Worker marks `revoked_at = now()` in D1. The revoked device immediately receives `401 Unauthorized` on its next Cursor Sync or ACK request.

---

## 5. Monthly Archive & Disaster Recovery Runbook

### 5.1 Automated Archive Cycle
Every month at `00:05 UTC+7` on day 1:
1. Worker triggers `prepareArchive` for the previous month (e.g. `2026-10`).
2. Computes SHA-256 for canonical JSON and formula-safe CSV.
3. Uploads archive files to configured Telegram Archive channel.
4. Downloads back and verifies SHA-256 and totals. Transitions to `VERIFIED`.
5. Exactly **24 hours later** (`CLEANUP_PENDING`), Worker runs `cleanupArchive` to purge old events from D1 `events` table, maintaining a lean, fast database.

### 5.2 Disaster Recovery & Emergency Restore Drill
In case of catastrophic data corruption or auditor request:
1. Download `archive-YYYY-MM.json` from the Telegram Archive channel.
2. Verify its SHA-256 hash matches the `monthly_archives` receipt:
   ```bash
   sha256sum archive-2026-10.json
   ```
3. Restore into D1 via the Restore API:
   ```bash
   curl -X POST "https://worker.your-domain.com/api/v1/archive/restore" \
     -H "Authorization: Bearer <OWNER_TOKEN>" \
     -H "Content-Type: application/json" \
     -d @archive-2026-10.json
   ```
4. Verify event count and sequence watermarks are restored with zero push/alert side-effects.

---

## 6. Health & Diagnostic Checks

- **Worker Health:** `GET https://worker.your-domain.com/health` (Returns `200 OK` + timestamp).
- **Cursor Sync Check:** `GET https://worker.your-domain.com/api/v1/sync?cursor=0&limit=1`
- **Telemetry ACK Inspection:** Query D1 `device_acks` table to monitor end-to-end delivery latency ($p50 < 300\text{ ms}$, $p99 < 1500\text{ ms}$).
