# Review BridgeNotiBank — Phần 2 (bổ sung)

Repo: `ngoloc2k4/BridgeNotiBank`, branch `main`, commit `a831f7b` (29/11/2026).
Bản phần 1: `review-bridgenotibank-2026-11-30.md` (đã lưu cùng thư mục).
Phần 2 chỉ đọc bù những gì phần 1 ghi "chưa kiểm chứng", đọc tuần tự qua GitHub MCP `call-read-tool`, không sửa gì trên repo, không gặp 429.

## 0. Những gì đã đọc trong phần 2

- Docs: `DESIGN.md`, `GLOSSARY.md`, `docs/PHASE_0_PLAN.md`, 4 ADR (`docs/adr/0001–0004`), 2 runbook (`OPERATOR_RUNBOOK.md`, `PARALLEL_CUTOVER_CHECKLIST.md`), `.github/workflows/phase0-ci.yml`.
- Code: `receiver/*` (ReceiverCoordinator, ReceiverTtsPlayer, QuietHoursScheduler), `pos/*` (PosCoordinator, PosOverlayController), `Phase0MessagingService.kt`, `Phase0SyncCoordinator.kt`, `Phase0WorkerClient.kt`, `Phase0PayloadParser.kt`, `Phase0AmountFormatter.kt`, `Phase0DatabaseHelper.kt`, `Phase0ConfigStore.kt`, `AndroidManifest.xml`, `MainActivity.kt` (grep toàn văn + các đoạn then chốt: onCreate, activateSavedMode, toggle âm thanh, Telegram/Worker, pairing UI), `CryptoHelper.kt`, `NtfyPairingManager.kt`, `NtfyClient.kt`, `NtfyReceiverService.kt`, `BridgeDatabaseHelper.kt`, `BridgeSchemaMigrations.kt`, `ModeController.kt`, `ModeContracts.kt`, `AndroidModeComponentManager.kt`, `BootRecoveryReceiver.kt`, `AppConfigStore.kt`, `WorkerTelegramClient.kt`, `BankNotificationListenerService.kt` (toàn văn 289 dòng), `BankNotificationParser.kt` (grep), `RuleEngine.kt`, `InboxRepository.kt`, `InboxEvent.kt` (qua sử dụng), `CurrencyUtils.kt`.
- Backend: toàn bộ `backend/worker/*` (worker.js toàn văn 28.519 ký tự, telegram.js, archive.js, migrations 0001 + 0002, wrangler.toml, package.json qua listing) và `backend/phase0-worker/*` (worker.js toàn văn, migration 0001, wrangler.toml, README qua listing).
- Test: ReceiverCoordinatorTest (4 test), PosCoordinatorTest (4), QuietHoursSchedulerTest (tồn tại, 10.756 byte — chưa đọc từng test), ModeControllerTest (13), CryptoHelperTest, NtfyClientTest (5), BridgeDatabaseHelperTest (18), VietnameseCurrencySpellerTest (4), Phase0SyncCoordinatorTest (2), Phase0PayloadParserTest, Phase0AmountFormatterTest, UiTransactionFilterTest, production-worker.test.js (7 slice), phase0-worker.test.js (5).

---

## 1. Kết luận cho các phần phần 1 ghi "chưa kiểm chứng"

### 1.1. Đường đồng bộ thực tế là ntfy P2P — Worker + FCM chưa được nối

**Sender gửi trực tiếp, fire-and-forget, không qua Outbox, không qua Worker** (`BankNotificationListenerService.kt`, dòng 108–154, 235–278). Sau khi parse xong, một giao dịch được gửi qua 3 kênh song song, mỗi kênh một lần, lỗi chỉ ghi log:

1. Telegram trực tiếp tới `api.telegram.org` qua `WorkerTelegramClient.sendDirectTelegramTest` (dòng 199) — tên hàm gây nhầm: đây là đường production, không phải "test", và không qua Worker. Chỉ gửi tới targetUserId (hoặc topic), không có fallback group → DM như phía Worker.
2. Webhook tùy chỉnh qua `AppWebhookClient.sendWebhookAsync` (dòng 222).
3. ntfy: mã hóa AES-256-GCM rồi `NtfyClient.publish(..., noCache = false, firebase = false, title = "<bank> +<amount>", priority = 4)` (dòng 260–268). `noCache = false` nghĩa là tin được cache trên server ntfy → cơ chế catch-up `since=ntfyLastSyncId` của Receiver hoạt động được (trong giới hạn retention của ntfy.sh). `firebase = false` nghĩa là không relay qua FCM — Receiver phải giữ long-poll sống bằng foreground service.

**Receiver chạy bằng ntfy, không phải FCM** (`NtfyReceiverService.kt` toàn văn): foreground service (`startForeground` trong `onCreate`, `START_STICKY`, channel `IMPORTANCE_LOW`), thread long-poll NDJSON `/<topic>/json` với `since=ntfyLastSyncId`, backoff 2s → 30s, giải mã AES-GCM rồi đưa vào `ReceiverCoordinator`/`PosCoordinator`. Đây là đường duy nhất chạy end-to-end ở commit này.

**Worker production (`backend/worker`, `/api/v1/*`) không có client.** Grep toàn văn `MainActivity.kt` (3.358 dòng): 0 lần xuất hiện `/api/v1`, 0 lần `phase0/`. App chỉ gọi đúng 2 endpoint của Worker, qua `WorkerTelegramClient.kt`:
- `GET $workerUrl/api/v1/health` (nút test kết nối),
- `POST $workerUrl/api/v1/telegram/config` (lưu cấu hình Telegram).

Không có code nào gọi `/api/v1/events` (ingest), `/api/v1/sync`, `/api/v1/ack`, `/api/v1/pairing/*`. Sender không POST event lên Worker.

**FCM production chết 2 lớp:**
- (a) `Phase0MessagingService.onNewToken` chỉ lưu token vào SharedPreferences `bridgenotibank_phase0`, **không bao giờ gửi lên Worker** → cột `paired_devices.fcm_token` (migration 0001) không bao giờ được điền → `dispatchFcmPush` trong Worker luôn thấy danh sách token rỗng.
- (b) Worker cần `env.FCM_ACCESS_TOKEN` — OAuth access token hết hạn sau ~1 giờ. Không có code nào mint/refresh token từ service-account key (không có ký JWT, không gọi `oauth2.googleapis.com/token`). `dispatchFcmPush` lặng lẽ `return` khi thiếu token. `wrangler.toml` còn để `database_id = "REPLACE_WITH_D1_DATABASE_ID"` (placeholder, chưa deploy được ngay) và ghi chú `FCM_ACCESS_TOKEN: <redacted>`.

**Phase 0 là harness test riêng, không phải production.** `Phase0WorkerClient` gọi `/phase0/sync`, `/phase0/ack`, `/phase0/trigger`, `/phase0/report` trên `backend/phase0-worker`. `Phase0MessagingService.onMessageReceived` chỉ chạy khi `Phase0ConfigStore` có `workerUrl` + `testToken`; `syncCatchUp` chỉ được kích hoạt khi có FCM đến (Variant B) hoặc kèm Variant A — **không có polling định kỳ** (không WorkManager, không timer; grep `MainActivity` 0 lần `Phase0`, `syncCatchUp`, `WorkManager`). Nếu FCM không đến thì không sync — vòng tròn phụ thuộc: fallback cursor-sync chỉ chạy khi có push mà nó được sinh ra để dự phòng.

**Hai hệ inbox song song:**
- Đường ntfy → `bridgenotibank.db` (bảng `inbox`, `cursor`) qua `InboxRepository`.
- Đường Phase 0 → `bridgenotibank_phase0.db` (bảng `phase0_inbox`, `phase0_cursor`) qua `Phase0DatabaseHelper`.

Event về qua FCM không hiện trong lịch sử chính của app (MainActivity đọc DB chính).

**`serverSequence` bị dùng với 3 nghĩa khác nhau:** sequence đơn điệu thật chỉ có ở Worker D1; local inbox của Sender dùng wall-clock ms (`serverSequence = now`, listener dòng 119); Receiver ntfy dùng `msg.time * 1000` (timestamp giây của ntfy). Trên đường ntfy, "cursor" thực chất là watermark thời gian — 2 event cùng 1 giây có cùng sequence.

### 1.2. Receiver / POS / FCM (phía client) — hoạt động đúng thiết kế, trừ TTS

`ReceiverCoordinator.kt` (106 dòng) và `PosCoordinator.kt` đã kiểm chứng: persist-first dedupe (`InboxRepository.persistEvent` dùng `CONFLICT_IGNORE`, trùng → `false`), cursor `MAX(last_sequence, ...)`, cutoff trễ 5 phút, quiet hours, POS prune đúng 50 entry. Test: `ReceiverCoordinatorTest` 4 test (fresh / duplicate / late / quiet-hours), `PosCoordinatorTest` 4 test (fresh / burst 70 → giữ đúng 50 / late / quiet-hours).

Nhưng có 2 điểm lệch:
- **Receiver TTS mặc định TẮT** theo DB (`isReceiverTtsEnabled()` đọc `BridgeDatabaseHelper`, default false) — xem §1.5.
- `ReceiverTtsPlayer` đọc câu `"Đã nhận $formattedAmount từ $bankLabel"`, trong đó `formattedAmount` là output của `Phase0AmountFormatter` — tức chuỗi `"+150,000 VND"` (dấu phẩy, dấu `+`, chữ VND), **không phải đọc bằng chữ tiếng Việt**. Xem §2.1.

`PosOverlayController.kt` (714 dòng, production): Tier 1 banner hot-replace + tự tắt sau 10s (`BANNER_TIMEOUT_MS`, theo doc comment dòng 34), Tier 2 detail card (tap banner → mở card), thêm **Messenger-style chat head** ("Bong bóng nổi": bong bóng tròn kéo thả được, snippet tự ẩn sau 6s, cửa sổ chat mở rộng có nút "Nghe lại chuông"), fallback notification. Khác `Phase0OverlayController`: fallback notification không phải lúc nào cũng post — do `PosCoordinator` quyết định (test PosCoordinator ghi "invokes fallback notification"). `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL | FLAG_LAYOUT_IN_SCREEN`, `TYPE_APPLICATION_OVERLAY` từ API 26+.

### 1.3. Backend Worker production (`backend/worker`) — code thật, tốt, nhưng chưa có client

`worker.js` toàn văn (28.519 ký tự). Routes: `/health` (public), `/api/v1/owner/bootstrap` (`OWNER_ADMIN_SECRET` qua header `X-Owner-Secret` hoặc Bearer), `/api/v1/pairing/request` + `/pairing/poll` (public), rồi các endpoint cần auth: `pairing/generate`, `pairing/pending`, `pairing/approve`, `/devices`, `/devices/revoke`, `/events` (Owner only), `/sync`, `/ack`, `/telegram/config`, `/archive/*` (prepare/verify/cleanup/restore/list).

- **Auth:** Bearer → SHA-256 → tra `owner_devices` rồi `paired_devices`, kiểm tra `revoked_at IS NULL`, cập nhật `last_seen_at`. Đúng thiết kế. Lưu ý: so sánh secret bootstrap bằng `!==` (không constant-time); **không giới hạn số lần thử** bootstrap/pairing; re-bootstrap cùng `deviceId` sẽ xoay token owner (upsert ghi đè `credential_hash`, xóa `revoked_at`) — ai có `OWNER_ADMIN_SECRET` là chiếm được owner.
- **Pairing:** mã 6 số sinh bằng `Math.random()` (**không phải CSPRNG**), TTL 10 phút, `PENDING → REQUESTED → APPROVED → USED`, one-time token bị tiêu thụ ngay khi poll (`status='USED'`, token set NULL). Nhưng mã + one-time token lưu **plaintext** trong D1 (`pairing_codes.code`, `one_time_token`); endpoint `/pairing/request` public, **không rate-limit** → brute-force 1 triệu mã trong 10 phút là khả thi bằng script; owner phải duyệt tay nên kẻ tấn công cần lừa owner approve (tên thiết bị do attacker tự đặt). Race nhỏ: 2 request cùng mã cùng lúc có thể cùng qua bước SELECT `status='PENDING'` trước khi UPDATE (không transaction).
- **Ingest (`/api/v1/events`):** validate credit-only, `amountMinor` int > 0; **idempotent theo `event_id`** (trả lại sequence cũ + `duplicate: true`); sequence đơn điệu qua bảng `sequence_watermark` (đọc rồi `UPDATE` + `INSERT` trong một `batch`). Migration 0001 có `server_sequence INTEGER NOT NULL UNIQUE` nên race concurrent ingest sẽ **lỗi constraint** thay vì trùng sequence — nhưng read-modify-write watermark không nằm trong một transaction nguyên tử thấy được trong code, nên 1 trong 2 request đồng thời sẽ fail 500 (retry cùng `eventId` thì thử lại được vì event chưa insert).
- **Sync:** cursor-based, `limit` kẹp 1–100, cập nhật `last_sync_seq` (chỉ cho Receiver/POS, không cho Owner). **ACK:** batch `INSERT OR REPLACE`, **không validate `eventId` tồn tại** (khác phase0-worker: trả 404 nếu event lạ).
- **Telegram Worker** (`telegram.js` toàn văn): fallback group+topic → group → DM; escape Markdown; CSV chống formula-injection (`sanitizeCsvCell`); format số `+150,000 VND`. `bot_token` lưu **plaintext** trong D1 (`telegram_config`); `GET /telegram/config` không trả token (tốt).
- **Archive** (`archive.js`, 292 dòng): state machine `PREPARED → UPLOADING → VERIFYING → VERIFIED → CLEANUP_PENDING → CLEANED`, cooling 24h bắt buộc trước cleanup, SHA-256 verify, month biên theo UTC+7, CSV an toàn. `prepareArchive` trả **toàn bộ JSON + CSV trong response** (operator tải về qua HTTP). Lưu ý: chạy lại prepare cho tháng đã `VERIFIED` sẽ reset về `PREPARED` (không có guard).
- **FCM dispatch trong Worker:** stub như §1.1 — chỉ chạy khi có `FCM_ACCESS_TOKEN` và `fcm_token`, cả hai đều không có nguồn điền.
- **Test backend:** `production-worker.test.js` 649 dòng, 7 slice test (health, bootstrap, pairing, ingest idempotent + sequence + sync, ACK, Telegram fallback, archive) với `d1-adapter.js` giả lập D1.

### 1.4. Phase0-worker — harness test tốt, không phải production

`backend/phase0-worker/src/worker.js` toàn văn (12.580 ký tự): auth **constant-time** với `PHASE0_TEST_TOKEN` (Bearer hoặc `X-Phase0-Token`); `/phase0/trigger` tạo 1–20 event synthetic (`crypto.randomUUID`, `server_sequence` = `AUTOINCREMENT last_row_id`), dispatch FCM Variant A (full data) / B (hint-only, chỉ `hintSequence`); `/phase0/sync` phân trang `limit+1`/`hasMore`/`nextCursor`/`latestSequence`; `/phase0/ack` validate `eventId` 404 + upsert `COALESCE` (giữ timestamp ghi đầu tiên, trừ `ack_sent_at`), tối đa 50 item; `/phase0/report` tính delivery rate + p50/p95/p99 cho `fcmReceived`/`dbPersisted`/`popupShown`/`endToEndAck`. FCM cũng phụ thuộc `FCM_ACCESS_TOKEN` tĩnh (trả 0 nếu thiếu). Migration `0001_phase0.sql`: `phase0_events.server_sequence INTEGER PRIMARY KEY AUTOINCREMENT`, `amount_minor TEXT`, `phase0_acks` có FK tới events (D1/SQLite mặc định không enforce FK — code tự check 404). `wrangler.toml` cũng để `database_id` placeholder. Test: `phase0-worker.test.js` 284 dòng, 5 test (auth fail-closed, trigger A/B, sync replay, ack, report).

### 1.5. Ba kho cấu hình lệch nhau + ModeController là dead code (phát hiện mới)

**Ba kho cấu hình, không đồng bộ:**
- `AppConfigStore` (SharedPreferences `bridgenotibank_app_config`): `tingtingEnabled`/`ttsEnabled` mặc định **true**; `activeMode` mặc định **POS**; `deviceId` tự sinh `pos-<model>-<6 ký tự>`.
- `BridgeDatabaseHelper` settings (SQLite): `sender_tts_enabled`/`receiver_tts_enabled` mặc định **false**; `tingting_enabled_<mode>`; `active_mode` mặc định **STOPPED** (test `BridgeDatabaseHelperTest`: "loadMode trả STOPPED khi DB rỗng").
- `Phase0ConfigStore` (SharedPreferences `bridgenotibank_phase0`): `workerUrl`/`testToken`/`deviceId`/`variant`/`useAlarmAudio` — `deviceId` tự sinh **riêng**, khác `AppConfigStore.deviceId` trên cùng một máy.

**Hệ quả trực tiếp:** toggle TTS/chuông trong `MainActivity` ghi vào `AppConfigStore` (dòng 831–838); Sender đọc `AppConfigStore` (listener dòng 158–159 — đúng); nhưng `ReceiverCoordinator` đọc `dbHelper.isTingTingEnabled(RECEIVER)` / `isReceiverTtsEnabled()` / `isUseAlarmAudio()` (dòng 73–83). **Bật TTS ở Settings không làm máy Receiver đọc** — DB vẫn giữ default false. Grep toàn văn `MainActivity`: 0 lần `setTingTingEnabled`/`setReceiverTtsEnabled`/`setSenderTtsEnabled`; 12 lần `dbHelper.set*` đều là allowlist bank (`setPackageAllowed`/`setPackageUserDisabled`), không phải audio.

**ModeController không được nối vào app:**
- Grep toàn văn `MainActivity.kt`: 0 lần `ModeController`, `switchTo`, `createSession`, `ModeSession`, `restoreSavedMode`. `modeComponentManager` được khởi tạo ở `onCreate` dòng 428 rồi **không bao giờ dùng** (chỉ xuất hiện 2 lần: khai báo + gán). Không có implementation của `ModeRuntimeFactory`/`ModeStateStore` trong repo (chỉ interface trong `ModeContracts.kt` + Fake trong test).
- `activateSavedMode` (dòng 1102–1139) chỉ đổi nhãn UI + start/stop `NtfyReceiverService` (chỉ khi đã có ntfy topic + key). Nhánh `else` (STOPPED/không rõ) vẫn hiển thị nhãn POS — gây nhầm.
- `AndroidManifest.xml` (đã đọc toàn văn): `BankNotificationListenerService` và `Phase0MessagingService` luôn enabled, không bị tắt theo mode; không có custom `Application` class; không có `networkSecurityConfig` → cleartext HTTP bị chặn mặc định từ API 28+ (ntfy server tự host bằng `http://` sẽ fail); `QUERY_ALL_PACKAGES` được khai báo (kèm `tools:ignore`) dù `<queries>` đã liệt kê 22 package.
- `BootRecoveryReceiver.kt` toàn văn: `onReceive` **rỗng** — "Placeholder hook for Receiver/POS boot recovery in Phase 4". `ModeController` có bật component này ở mode Receiver/POS, nhưng receiver không làm gì → scenario S08 (reboot → FCM/sync hoạt động không cần mở app) **không có code đỡ lưng**.
- Chi tiết nhỏ: `ModeController.cancelGenerationCallbacksLocked` chỉ hủy callback của generation ngay trước, không hủy các generation cũ hơn nếu còn sót.

**Secret plaintext ở khắp nơi** (bổ sung phần 1 §4): SharedPreferences — `telegramBotToken`, `workerToken`, `webhookSecret`, `ntfyAesKey`, `testToken` (phase0); D1 — `bot_token`, pairing code + one-time token. `allowBackup=false` trong manifest là điểm tốt duy nhất (không backup secret qua Google backup).

### 1.6. Bug mới: eventId ntfy khác eventId local

`BankNotificationListenerService.kt` dòng 113 sinh `eventId = "NT-" + UUID(12)` và persist vào inbox local; nhưng `forwardToNtfyIfEnabled` dòng 247 sinh **một eventId khác** (`"NT-" + UUID.randomUUID().take(12)` mới) cho payload ntfy. Cùng một giao dịch có 2 eventId khác nhau. Receiver dedupe theo eventId ntfy → không liên hệ được với bản ghi local của Sender; gửi lại = eventId mới = **trùng lặp ở Receiver**. `txId` có trong payload nhưng Receiver bỏ qua hoàn toàn (không lưu vào `InboxEvent`).

Các điểm khác đã kiểm chứng ở listener (toàn văn dòng 100–289):
- Comment dòng 115 "Persist to Inbox / Outbox" nhưng code chỉ gọi `inboxRepository.persistEvent` — **không enqueue Outbox** (xác nhận phần 1 §1).
- Telegram/webhook/ntfy đều single-attempt, lỗi chỉ log warning, không retry.
- TTS Sender: đọc sau chuông 450ms nếu chuông bật (`postDelayed 450L`, dòng 165–168).
- `serverSequence = now` cho inbox local (dòng 119) — lại là timestamp, xem §1.1.

### 1.7. InboxRepository, RuleEngine, CI, docs

- `InboxRepository.kt` toàn văn: `persistEvent` `CONFLICT_IGNORE` (trùng `(recipient_id, event_id)` → `false`); `advanceCursor` upsert `MAX(last_sequence, ...)`; `pruneToHistoryLimit` giữ đúng 50 cho POS. **Bug:** `pruneToHistoryLimit` nội suy `recipientId` trực tiếp vào SQL (`WHERE recipient_id = '$safeRecipient'`, chỉ `.trim()`) trong khi phần còn lại của file dùng bind đúng cách. `deviceId` sửa được trong Settings → dấu nháy đơn làm vỡ query (self-SQL-injection; DB local nên ảnh hưởng thấp nhưng là bug thật).
- `RuleEngine.kt` toàn văn: rule regex theo package, first-match-wins, tự chuẩn hóa `(?P<name>)` Python → Java, tương thích minSdk 24 bằng tra group theo index, parse số tiền có `scale`, từ chối số âm/0. **Nhưng không được nối:** `BankNotificationParser` (267 dòng) có 0 lần `RuleEngine`/`ParsedRule` — parser chỉ dùng pattern built-in + 1 custom regex/package (`getCustomRegex`). Bảng `rules` trong schema tồn tại nhưng không ai đọc. RuleEngine có thêm rủi ro ReDoS: regex do user nhập, compile mỗi lần match, không timeout.
- **CI** (`.github/workflows/phase0-ci.yml`, đã kiểm chứng): 2 job — `worker-tests` (Node 24, `npm run check` + `npm test` cho cả `backend/phase0-worker` và `backend/worker`) và `android-phase0` (JDK 17, Gradle 8.7, `testDebugUnitTest`, `lintDebug`, `assembleDebug` + `assembleRelease`, checksum SHA-256, artifact 30 ngày); `publish-release` cần cả hai, force-push tag `ci-latest`, tạo prerelease. **Không có bước deploy Worker.** Keystore fallback: không có secret thì CI tự tạo dev keystore với mật khẩu cứng `bridgenotibank_dev_123` → APK `ci-latest` ký bằng key tạm. `google-services.json` optional.
- **DESIGN.md / GLOSSARY.md / PHASE_0_PLAN.md / ADR / runbook** (đã đọc, tóm tắt kết luận): DESIGN.md — hệ "Operate", WCAG AAA, cấm gradient text / nested card / emoji icon / text < 12px; Phase0OverlayController subtitle 12sp dưới floor 13px (lệch nhỏ). GLOSSARY — OTP Gate định nghĩa "Avoid: Blacklist từ khóa" (xem §2.4). PHASE_0_PLAN — 13 scenario S01–S13, exit gate 100% delivery vào SQLite local, p95 ≈ 5s; fallback No-Go là Adaptive ETag Polling / WebSocket. ADR-0001 accepted (1 APK 3 mode, escape hatch flavor `:app-pos`); ADR-0002 proposed (FCM priority + cursor/replay); ADR-0003 proposed (D1, bootstrap `OWNER_ADMIN_SECRET`); ADR-0004 accepted (credit-only fail-closed + Custom Memo + Telegram routing). Runbook — ADB install `-i com.android.vending`, pre-grant quyền, migrations 0001/0002, pairing endpoints, archive 00:05 UTC+7 ngày 1, ACK p50 < 300ms / p99 < 1500ms. `PARALLEL_CUTOVER_CHECKLIST.md` — bảng Phase C ghi PASS (100% capture, 0 OTP leakage, ~22 MB PSS, 0 ANR) nhưng **checkbox chưa tick, không ngày giờ, không bằng chứng** → coi là mẫu/aspirational, không phải kết quả đo. Quiet Hours: implementation linh hoạt theo weekday (QuietHoursScheduler, xử lý overnight + `endMinute` tới 1440, `startMinute == endMinute` không bao giờ khớp, không có default schedule) thắng PRODUCT.md cố định 23:00–07:00.
- **Số lượng bank không nhất quán:** parser biết 20 bank, `seedDefaultBankAppsIfEmpty` chỉ seed **11**, manifest `<queries>` liệt kê **22** package.

### 1.8. Test — đã kiểm chứng

- Android: `ReceiverCoordinatorTest` 4 test, `PosCoordinatorTest` 4 test, `ModeControllerTest` 13 test (toàn Fake: `FakeComponentManager`/`FakeRuntimeFactory`/`FakeStateStore` — chính điều này chứng tỏ không có implementation thật trong repo), `CryptoHelperTest` (AES-GCM round-trip + tamper, `derivePairTopic`/`derivePairKey` determinism, random generators), `NtfyClientTest` 5 test (parse NDJSON message/open/keepalive/corrupted + pairing crypto roundtrip), `BridgeDatabaseHelperTest` 18 test (gồm `loadMode`/`saveMode`, settings, raw notifications, custom regex; **không test** default `isReceiverTtsEnabled`/`isSenderTtsEnabled`), `VietnameseCurrencySpellerTest` 4 test (tối đa 15.650.000 — **không test ≥ 1 triệu tỷ**, bug cắt cụt ở phần 1 chưa có test), `Phase0SyncCoordinatorTest` 2 test (Variant A idempotent + alert + ACK; Variant B hint → sync phân trang, bỏ alert event > 5 phút), `Phase0PayloadParserTest`, `Phase0AmountFormatterTest`, `UiTransactionFilterTest`, `QuietHoursSchedulerTest` (10.756 byte, chưa đọc từng test).
- Backend: `production-worker.test.js` 7 slice test, `phase0-worker.test.js` 5 test (xem §1.3, §1.4).
- **Thiếu test:** `NtfyPairingManager` handshake state machine (HELLO retry, watchdog, countdown, ACK) — chỉ có crypto roundtrip ở `NtfyClientTest`; `AppTtsPlayer` / `TingTingAudioPlayer` / `ReceiverTtsPlayer`; wiring mode trong `MainActivity`; OtpGate mã số trần (phần 1).

---

## 2. Điểm cần sửa trong bản phần 1

1. **§3 (TTS Receiver) — sửa:** `ReceiverTtsPlayer` KHÔNG đọc số bằng chữ. Nó đọc chuỗi đã format `"+150,000 VND"` trong câu `"Đã nhận +150,000 VND từ <bank>"`. Câu mẫu trong docs ("Nhận ba trăm năm mươi nghìn đồng từ Techcombank") sai so với code. Thêm: Receiver TTS mặc định TẮT theo DB, và `ReceiverTtsPlayer` cũng dùng `QUEUE_FLUSH`, không chỉnh tốc độ (mặc định 1.0), không có `UtteranceProgressListener`.
2. **§5 / kiến trúc "3 kênh đồng bộ" — sửa:** chỉ ntfy là đường chạy thật. Worker + FCM chưa được nối client; FCM dispatch là stub 2 lớp (thiếu đăng ký token + thiếu mint access token). ADR-0002 "FCM là priority transport" chưa thành hiện thực ở commit này.
3. **§1 (Outbox) — giữ + bổ sung bằng chứng:** comment "Persist to Inbox / Outbox" (listener dòng 115) nhưng code chỉ persist inbox; `OutboxRepository` khởi tạo ở `MainActivity:423` nhưng `enqueue` 0 lần trong MainActivity; thêm bug eventId ntfy ≠ eventId local (§1.6).
4. **Quiet Hours — giữ + bổ sung:** không có default schedule (rỗng = không quiet); mode STOPPED → not-quiet.
5. **Mode/Boot — sửa/bổ sung:** phần 1 mô tả ModeController/BootRecoveryReceiver như kiến trúc đang chạy; thực tế ModeController là dead code (test kỹ nhưng không được khởi tạo trong production), BootRecoveryReceiver là stub rỗng, mode "loại trừ lẫn nhau" chỉ là UI + SharedPreferences.
6. **GLOSSARY mâu thuẫn OTP Gate — bổ sung:** GLOSSARY định nghĩa OTP Gate "Avoid: Blacklist từ khóa", trong khi implementation là regex từ khóa (phần 1 §3).
7. **PARALLEL_CUTOVER_CHECKLIST "PASS" — bổ sung cảnh báo:** bảng Phase C ghi PASS nhưng không có tick, ngày giờ hay bằng chứng — không được coi là kết quả đo.
8. **CI — nay đã kiểm chứng** (xem §1.7), kể cả keystore dev fallback `bridgenotibank_dev_123`.
9. **"20 banks" — bổ sung:** parser 20, seed DB 11, manifest queries 22 — ba con số khác nhau.
10. **Phần 1 §4 (secret plaintext) — mở rộng:** thêm D1 (`bot_token`, pairing code, one-time token) và `testToken` phase0; thêm pairing ntfy yếu (salt public + nonce plaintext + `Math.random()`).

---

## 3. Top 5 rủi ro (cập nhật)

1. **(MỚI) Đường Worker + FCM — "official path" theo docs — chưa hoạt động.** Không client gọi `/api/v1/events`/`/sync`, FCM token không được đăng ký, `FCM_ACCESS_TOKEN` tĩnh hết hạn sau ~1h và không có code mint token. Hệ thống thực tế chạy hoàn toàn trên ntfy.sh (dịch vụ bên thứ ba, topic công khai, chỉ dựa vào AES key) + Telegram trực tiếp. Nếu ntfy.sh chậm/chặn hoặc key lộ, toàn bộ đồng bộ Receiver/POS dừng. Quyết định: hoặc nối Worker + FCM cho chạy thật (đăng ký token, mint OAuth, client `/api/v1`), hoặc chính thức chọn ntfy làm đường chính và sửa docs.
2. **(MỚI) Ba kho cấu hình lệch nhau + ModeController dead code.** Toggle TTS/chuông trên UI không điều khiển được Receiver/POS (đọc DB khác, mặc định TTS tắt); mode "loại trừ lẫn nhau" không được enforce (listener/FCM luôn enabled; BootRecoveryReceiver rỗng → sau reboot Receiver/POS không tự phục hồi). Người dùng sẽ thấy: bật TTS ở Settings nhưng máy phụ vẫn im lặng; đổi mode không tắt hẳn service cũ. Cần một nguồn sự thật duy nhất cho mode + settings, và nối ModeController hoặc xóa nó.
3. **(Phần 1 #1, nâng mức) Sender fire-and-forget, bỏ qua Outbox.** Mất mạng = mất tin (Telegram/webhook/ntfy đều single-attempt, chỉ log warning); trùng lặp do eventId ntfy sinh mới mỗi lần gửi (khác eventId local). Không có retry/backoff/dedupeKey. → Nối Outbox (enqueue + worker retry + dedupeKey = eventId dùng chung cho cả 3 kênh).
4. **(Phần 1 #3, mở rộng) Bí mật plaintext + pairing ntfy yếu.** SharedPreferences (4 token/key), D1 (`bot_token`, pairing code + one-time token plaintext), pairing code 6 số bằng `Math.random()` + endpoint public không rate-limit → brute-force khả thi; salt pairing public (`"BridgeNotiBank_v1_SecretSalt"`) + nonce plaintext → offline brute-force OTP; ntfy title lộ bank + amount. → Ưu tiên: EncryptedSharedPreferences/Keystore; pairing code bằng CSPRNG + rate-limit + giới hạn thử sai; cân nhắc bỏ ntfy title.
5. **(Phần 1 #2 + #5, gộp) TTS/parser lệch docs và dễ sai số tiền.** Receiver đọc chuỗi `"+150,000 VND"` thay vì đọc bằng chữ (trái docs + trái kỳ vọng "ting ting đọc số tiền"); Sender TTS `QUEUE_FLUSH` làm rơi câu đọc khi giao dịch dồn; parser lấy số đầu tiên (có thể đọc số dư); OtpGate chỉ khớp từ khóa (OTP dạng "Mã của bạn là 482913" lọt); `VietnameseCurrencySpeller` cắt cụt ≥ 1 triệu tỷ (chưa có test). → Khóa một câu đọc chuẩn dùng chung (đọc bằng chữ, `QUEUE_ADD`), sửa OtpGate nhận diện mã số trần, parser ưu tiên số tiền sau dấu `+`.

Rời khỏi top 5: CI keystore dev (xuống mục lưu ý vận hành), archive (đã kiểm chứng tốt).

**Lưu ý vận hành thêm:** APK `ci-latest` ký bằng key dev tạm nếu không cấu hình keystore secret; `wrangler.toml` cả 2 worker còn placeholder `database_id`; không có bước deploy Worker trong CI; `pruneToHistoryLimit` nội suy `recipientId` vào SQL; `RuleEngine`/`AllowlistGate`/`Outbox` là dead code — hoặc nối hoặc xóa để khỏi gây nhầm.

---

## 4. Câu hỏi discuss còn lại

1. Chọn đường đồng bộ chính thức: ntfy (đang chạy) hay Worker + FCM (phải nối thêm: đăng ký token, mint OAuth, client `/api/v1`)? Nếu giữ cả hai, ai là nguồn sự thật cho inbox/cursor (hiện 2 DB riêng)?
2. Nối Outbox hay chấp nhận fire-and-forget? (kèm dedupeKey chung cho Telegram/webhook/ntfy, sửa bug eventId ntfy ≠ eventId local.)
3. Gộp 3 kho cấu hình thành 1? Mode + TTS + deviceId dùng chung ở đâu? Nối ModeController hay xóa?
4. TTS: khóa câu đọc chuẩn (đọc bằng chữ, tốc độ?) + `QUEUE_ADD`; Receiver TTS mặc định bật hay tắt?
5. Bảo mật pairing + secret: mã hóa SharedPreferences/Keystore? Rate-limit pairing? Bỏ title ntfy?
6. Scope: giữ 3 mode / 20 bank / POS / Telegram / webhook hay cắt về MVP Vietcombank-only (v1.1)? Starter code v3 xử lý sao (merge vào repo hay giữ riêng)?
7. Phase 0 đã chạy trên máy POS thật chưa? (`PARALLEL_CUTOVER_CHECKLIST` ghi PASS nhưng chưa có bằng chứng; S08 reboot chưa có code đỡ lưng.)
8. OtpGate: sửa nhận diện mã số trần + typo regex `m[oBatch] khóa`?

---

## 5. Phần vẫn chưa kiểm chứng (ghi rõ)

- `MainActivity.kt`: đã đọc qua grep toàn văn + các đoạn then chốt (onCreate, activateSavedMode, toggle âm thanh, Telegram/Worker, pairing UI, `dbHelper.set*`); ~2.000 dòng UI còn lại (settings accordion, render danh sách bank, demo lab, history) chưa đọc từng dòng.
- Chưa đọc: `ParsedRule.kt`, `Phase0Models.kt`, `Phase0AudioPlayer.kt`, `AppWebhookClient.kt`, chi tiết `Phase0OverlayController.kt`, các file sender còn lại ngoài listener/parser, test `inbox/` và `rule/`, `build.gradle.kts`, `settings.gradle`, toàn bộ `res/layout`.
- Không chạy được test (không clone được repo private; chỉ đọc code tĩnh qua MCP). Kết quả CI "PASS" trong checklist chưa có bằng chứng.
- `search_code` trả 0 kết quả cho repo private, nên các kết luận "không có nơi nào gọi X" dựa trên: grep toàn văn các file đã đọc + MainActivity là Activity duy nhất + manifest chỉ khai báo các entry point đã liệt kê. Nếu có file chưa đọc gọi các hàm đó thì kết luận cần sửa lại.
