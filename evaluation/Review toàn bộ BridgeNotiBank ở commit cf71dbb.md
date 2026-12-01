# Review toàn bộ codebase BridgeNotiBank — commit cf71dbb (01/12/2026 15:32)

- **Repo:** `ngoloc2k4/BridgeNotiBank` (private, Kotlin, minSdk 24, targetSdk 34)
- **Commit review:** `cf71dbb` (`cf71dbbaaa1823e7510402c9d7915b1a904e7b00`), 01/12/2026 15:32
- **Phạm vi:** toàn bộ cây repo ở commit này — 193 file theo brief, trong đó **64 file Kotlin** (46 file main + 18 file test, đã đếm), backend Cloudflare Worker production (`backend/worker/`) + Phase 0 worker (`backend/phase0-worker/`), CI, manifest, layout, `DESIGN.md`, `README.md`.
- **Phương pháp:** đọc file trực tiếp từ bản clone read-only tại `/tmp/bridgenotibank` (chỉ `muse.read` + `grep`); **không** chạy lệnh git trong clone, không build/test, không thực thi file repo. Mọi kết luận "không có nơi nào gọi X" đều kiểm chứng bằng grep toàn cây. Mọi kết luận đều đối chiếu lại code hiện tại, không copy kết luận cũ.
- **Nền đối chiếu:** 5 bản review trước — phần 1 (a831f7b), phần 2, phần 3, phần 4 (01/12), và bản xác minh 3 commit mới ở cf71dbb. Bản này làm mới từ đầu ở cf71dbb và đối chiếu từng điểm cũ ở mục 7.
- **Ngày review:** 01/12/2026 (tối).

## Kết luận nhanh (đọc 2 phút)

**3 commit chiều 01/12 đã sửa thật nhiều thứ quan trọng** — endpoint Outbox (`/api/v1/events`), OtpGate mã trần, TTS `QUEUE_ADD`, Keystore cho secret, pairing Worker (mã an toàn + chống race), toggle ngân hàng, `isRunning`, dedupe ntfy theo cùng `eventId`. Những lỗi nặng nhất của phần 1–4 phần lớn đã hết.

**Nhưng 3 commit đó cũng sinh ra 1 lỗi mới nghiêm trọng, và để lại 2 lỗ hổng lớn chưa sửa:**

1. **[MỚI, NGHIÊM TRỌNG NHẤT] Outbox "DEAD" không tồn tại trong schema → crash-loop.** `OutboxRepository.markFailed` gán `status='DEAD'` khi hết 5 lần retry, nhưng CHECK constraint của bảng `outbox` chỉ cho `PENDING/SENT/FAILED` và `CURRENT_VERSION = 1`, `onUpgrade` là no-op. Lệnh UPDATE ném `SQLiteConstraintException`, không có try/catch → `OutboxWorker.doWork` crash giữa chừng: event hết retry **không bao giờ chết, bị retry vô hạn**, và **chặn đầu hàng (head-of-line blocking)** các event xếp sau nó trong cùng batch.
2. **[MỚI, NGHIÊM TRỌNG] Payload FCM của Worker production thiếu `variant` và `observedAt`** → `Phase0PayloadParser` trả về null → mọi push FCM từ Worker production sẽ **bị client drop im lặng**, kể cả khi token đã đăng ký và access token đã mint. (Worker Phase 0 thì gửi đúng `variant` — chỉ Worker production sai.)
3. **[CÒN NGUYÊN, NGHIÊM TRỌNG] Không có rate limiting ở bất kỳ đâu trong backend.** Đính chính bản xác minh 3 commit: grep toàn backend không tìm thấy bất kỳ hàm/cấu hình rate-limit nào ("có hàm rate-limit" là **sai**). Endpoint `/pairing/request` public + mã 6 số → brute-force được trong thời gian hiệu lực 10 phút.

**Đường đồng bộ thực tế ở cf71dbb: ntfy P2P vẫn là đường duy nhất chạy end-to-end.** Worker production giờ đã nhận được event (Outbox đã nối), nhưng không có client nào đọc lại qua `/api/v1/sync` hay `/api/v1/ack`, FCM token không được đăng ký, và payload FCM sai — nên Worker+FCM là đường **một chiều, cụt ở đầu ra**. Chi tiết ở mục 1.

---

## 1. Kiến trúc và luồng thật hiện tại

### 1.1 Sơ đồ luồng đã kiểm chứng ở cf71dbb

```
[Bank app notification]
  → BankNotificationListenerService.onNotificationPosted
      ├─ OtpGate.evaluate → chặn OTP/auth (fail-closed)
      ├─ isPackageAllowed (allowlist DB) → chặn app ngoài danh sách
      ├─ insertRawNotification (lưu raw)
      ├─ parseNotification (+ custom regex theo từng app, lấy từ DB)
      ├─ persistEvent → inbox (dedupe theo eventId)
      ├─ announceTransaction (chuông + TTS tại Sender)
      ├─ OutboxRepository.enqueue (dedupeKey = eventId) → OutboxWorker → POST /api/v1/events (Worker)  [MỚI NỐI]
      ├─ forwardToTelegramIfEnabled → Telegram trực tiếp (sendDirectTelegramTest)
      ├─ forwardToWebhookIfEnabled → webhook trực tiếp
      └─ forwardToNtfy → AES-256-GCM → ntfy.sh (title = null) → NtfyReceiverService

[Worker production] nhận /api/v1/events → lưu D1 (idempotent theo eventId)
      ├─ dispatchFcmPush → FCM v1 (payload THIẾU variant → client drop, xem §2.2)
      └─ dispatchTelegramPush → Telegram (gửi LẠI lần nữa → trùng tin, xem §2.5)

[NtfyReceiverService] subscribe ntfy → decrypt → ReceiverCoordinator.processEvent
      ├─ persistEvent trước (dedupe DB) → trùng thì dừng, không báo lại
      ├─ cắt event quá 5 phút, kiểm tra Quiet Hours
      └─ chuông + TTS bằng chữ tiếng Việt (VND) / overlay POS
```

### 1.2 Đường đồng bộ nào đang chạy — kết luận đã kiểm chứng

| Đường | Trạng thái ở cf71dbb | Bằng chứng |
|---|---|---|
| **ntfy P2P** | **Chạy end-to-end, là đường duy nhất** | Listener `forwardToNtfy` mã hoá AES-256-GCM, `title = null`, cùng `eventId`; `NtfyReceiverService` subscribe + decrypt + dedupe theo `eventId` |
| **Worker ingest (client → Worker)** | **Đã nối (mới ở 3 commit)** | Listener enqueue Outbox (`dedupeKey = eventId`) khi có workerUrl+token; `OutboxWorker` POST `$cleanBase/api/v1/events`, `MAX_RETRIES = 5`, backoff 30s→2h, `enqueueUniqueWork` KEEP |
| **Worker read-back (Worker → Receiver)** | **Không nối** | Grep toàn `app/src/main`: client chỉ gọi `/api/v1/health` và `/api/v1/telegram/config` (`WorkerTelegramClient.kt:38,78`) và `/api/v1/events` (OutboxWorker). **Không có code nào gọi `/api/v1/sync` hay `/api/v1/ack`** |
| **FCM (Worker → Receiver)** | **Hỏng 3 lớp** | (a) `onNewToken` chỉ lưu local, không nơi nào đọc/gửi (§2.8); (b) payload Worker thiếu `variant`/`observedAt` nên parser drop (§2.2); (c) `FCM_ACCESS_TOKEN` là secret tĩnh, không có code mint OAuth, token hết hạn ~1 giờ |
| **Telegram trực tiếp** | Chạy | `WorkerTelegramClient.sendDirectTelegramTest` (tên "Test" nhưng dùng production) |
| **Telegram qua Worker** | Chạy (gây trùng) | `handleIngestEvent` gọi `dispatchTelegramPush` sau khi lưu event |
| **Webhook trực tiếp** | Chạy | Listener `forwardToWebhookIfEnabled`, đã chặn http trừ LAN, 1 header `X-Webhook-Secret` |

**Hệ quả:** event đi vào Worker rồi "chết" ở đó về mặt đồng bộ — không có thiết bị nào đọc lại từ Worker. Receiver chỉ nhận qua ntfy. Worker hiện chỉ có tác dụng phụ là **lưu trữ + gửi Telegram trùng**.

### 1.3 Những gì vẫn chết (0 caller, grep toàn cây)

- `ModeController` (`mode/ModeController.kt`) — 0 caller. `BootRecoveryReceiver` không dùng nó mà tự kiểm tra `config.activeMode` rồi restart `NtfyReceiverService`.
- `RuleEngine` (`rule/RuleEngine.kt`) — 0 caller. Lưu ý: nó `Pattern.compile` regex do người dùng nhập **mỗi lần match**, không cache, không timeout — nếu nối vào sẽ có nguy cơ ReDoS + chậm.
- `AllowlistGate` — 0 caller. Listener gọi `isPackageAllowed` (phương thức khác), không qua class này.
- `OtpPairingGate` (`sender/OtpPairingGate.kt`) — 0 caller, dù tự nó viết tốt (SecureRandom, lưu hash SHA-256, so sánh constant-time, TTL 10 phút).
- `Phase0ConfigStore.testToken` — lưu plaintext trong SharedPreferences (xem §4.3).

### 1.4 Ghi chú: `evaluation/` trong repo

Repo ở cf71dbb có thêm thư mục `evaluation/` chứa 5 file — bản copy các review trước (phần 1, 2, 3, 4) và bản "Chốt đường đồng bộ BridgeNotiBank.md". Đây là tài liệu review được commit vào repo, không phải code. Không phải lỗi, chỉ ghi nhận: review đang nằm chung cây source với app.

---

## 2. Phát hiện nghiêm trọng (đã kiểm chứng, nặng nhất trước)

### S1. [MỚI — do 3 commit 01/12 gây ra] `status='DEAD'` vi phạm CHECK constraint → Outbox crash-loop + chặn đầu hàng

**Mức độ: nghiêm trọng. Lỗi hồi quy (regression) của đợt sửa 01/12.**

- `OutboxRepository.kt:56-68` — `markFailed` chạy:
  ```sql
  UPDATE outbox SET retry_count = retry_count + 1,
      status = CASE WHEN retry_count + 1 >= ? THEN 'DEAD' ELSE 'FAILED' END,
      next_attempt_at = ? WHERE event_id = ?
  ```
  bằng `execSQL`, **không try/catch**.
- `BridgeSchemaMigrations.kt` (bảng `outbox`) — CHECK constraint: `status IN ('PENDING', 'SENT', 'FAILED')`. **Không có `'DEAD'`.**
- `OutboxStatus` enum (`OutboxEvent.kt:30`) thì **có** `DEAD`: `enum class OutboxStatus { PENDING, SENT, FAILED, DEAD }` — code và schema lệch nhau.
- `BridgeSchemaMigrations.CURRENT_VERSION = 1`, `BridgeDatabaseHelper.onUpgrade` là `Unit` (no-op), `onCreate`/`onOpen` chỉ chạy lại `V1_STATEMENTS`. **Không có migration nào thêm `'DEAD'` vào CHECK**, nên không một DB nào trên thực tế chứa được dòng DEAD.
- Caller duy nhất `OutboxWorker.kt:49` gọi `repo.markFailed(...)` trong vòng lặp `doWork`, cũng **không try/catch**.

**Chuỗi hậu quả đã suy ra từ code (không cần chạy mới kết luận được):**
1. Event gửi Worker thất bại đủ 5 lần → `markFailed` lần thứ 5 tính ra `'DEAD'` → SQLite ném `SQLiteConstraintException` → toàn bộ UPDATE thất bại nguyên tử (retry_count **không tăng**).
2. Exception thoát khỏi `doWork` → WorkManager coi work thất bại → retry toàn bộ work theo backoff. Event đó vẫn ở `FAILED`, `retry_count = 4`, `next_attempt_at` đã qua → `getPending` trả nó về mãi → **retry vô hạn, không bao giờ vào trạng thái DEAD, không bao giờ bị `pruneExpired` dọn** (prune chỉ xoá `SENT/DEAD` quá 7 ngày — mà dòng DEAD không thể tồn tại).
3. **Chặn đầu hàng:** exception abort vòng lặp giữa chừng — các event xếp **sau** event hỏng trong cùng batch (tối đa 20 event/lần) không được xử lý trong lượt chạy đó. Một event chết vĩnh viễn (ví dụ Worker trả 400 do event không hợp lệ) sẽ chặn cả hàng đợi phía sau nó ở mỗi lần chạy.
4. `countByStatus(DEAD)` và `toOutboxEvents` dùng `OutboxStatus.valueOf(...)` — nếu một ngày schema được sửa cho có DEAD mà không sửa gì khác thì mới chạy được; hiện tại nhánh DEAD là code chết.

**Sửa gợi ý (chưa có patch kèm theo bản review này):** chọn 1 trong 2, không làm cả 2 nửa vời — (a) migration DB lên version 2, sửa CHECK thành `('PENDING','SENT','FAILED','DEAD')`; hoặc (b) bỏ DEAD, giữ FAILED + dùng `retry_count >= MAX_RETRIES` làm điều kiện dừng trong `getPending`. Và bọc `markFailed`/`doWork` bằng try/catch để 1 event hỏng không abort cả batch.

### S2. [MỚI] Payload FCM của Worker production thiếu `variant` → client drop toàn bộ push

**Mức độ: nghiêm trọng — đường Worker→Receiver qua FCM hỏng hoàn toàn ở tầng payload, độc lập với việc token đã đăng ký hay chưa.**

- `backend/worker/src/worker.js`, `dispatchFcmPush` (khoảng dòng 672): data gửi đi chỉ có `{eventId, bankLabel, amountMinor, currency, serverSequence}` — **không có `variant`, không có `observedAt`, không có `direction`, `scale`, `accountMasked`, `serverAcceptedAt`**.
- `Phase0PayloadParser.kt:10`: `val variant = data["variant"]?.uppercase() ?: return null` — **thiếu variant là null ngay**.
- Variant A còn yêu cầu `eventId`, `bankLabel`, `amountMinor`, `observedAt`, `serverSequence` (`Phase0PayloadParser.kt:15-22`) — payload Worker thiếu `observedAt` nên dù có thêm `variant: "A"` vẫn bị drop.
- Đối chứng: Worker **Phase 0** (`backend/phase0-worker/src/worker.js`, `dispatchFcm`) gửi **đúng** — Variant A đủ 10 trường, Variant B có `variant + hintSequence`. Chỉ Worker production sai. Đây là lệch contract giữa 2 worker: client viết theo Phase 0, production không theo.
- Ngoài ra `dispatchFcmPush` nuốt mọi lỗi per-token bằng try/catch rỗng, không log/metric — push hỏng sẽ không ai biết.
- Kết hợp S2 với §2.8 (token không đăng ký) và `FCM_ACCESS_TOKEN` tĩnh (§4.4): đường FCM production hiện hỏng ở **3 lớp độc lập** — sửa 1 lớp không làm nó chạy.

### S3. [CÒN NGUYÊN] Không có rate limiting ở bất kỳ đâu trong backend — đính chính bản xác minh 3 commit

**Mức độ: nghiêm trọng. Bản xác minh 3 commit viết "Worker pairing — đã sửa một phần… có hàm rate-limit" là SAI.**

- Grep toàn `backend/` cho `ratelimit|rate_limit|rate-limit|throttl|429|too many` (loại trừ chữ "generate" chứa "rate"): **0 kết quả**. Không có hàm, middleware, KV counter hay cấu hình nào về rate limit.
- Những gì 3 commit **đã sửa thật** ở pairing (đã kiểm chứng): mã 6 số dùng `crypto.getRandomValues` thay `Math.random()`; UPDATE `WHERE code = ? AND status = 'PENDING' AND expires_at > ?` + kiểm tra `meta.changes` (chống race); poll tiêu thụ token nguyên tử với guard `status = 'APPROVED'`; bootstrap so sánh timing-safe (`timingSafeEqualStrings`); revoke trả 404 khi không tìm thấy.
- Những gì **chưa sửa**: `/pairing/request` là endpoint **public, không auth, không giới hạn số lần thử**. Mã 6 số = 900.000 khả năng, hiệu lực 10 phút. Kẻ tấn công biết `deviceId` của owner (hoặc đoán) có thể thử hàng nghìn mã/phút; không có lockout, không có delay, không có CAPTCHA. Với ~1.667 req/s trong 10 phút là quét hết không gian mã — hoàn toàn trong tầm một script phân tán. Tương tự `/bootstrap` (đoán `OWNER_ADMIN_SECRET`, dù timing-safe nhưng thử không giới hạn) và `/api/v1/events` (thử token).
- `pairing_codes.code` là PRIMARY KEY: nếu `crypto.getRandomValues` sinh trùng mã đang PENDING (xác suất thấp, ~1.100 mã mới đạt 50% va chạm), INSERT ném lỗi constraint → `handlePairingGenerate` trả 500, không retry. Rủi ro thấp nhưng không được xử lý.

### S4. [MỚI] Parser: 2 lỗi logic chưa ai phát hiện — số điện thoại `+84…` và dấu `-` giết thông báo tiền về

**Mức độ: nghiêm trọng (S4a đọc sai số tiền; S4b làm mất thông báo). Cả 2 đều nằm trong `BankNotificationParser.kt`, hàm `parseNotification`.**

**S4a — Số điện thoại `+84…` bị đọc thành số tiền.** Pattern ưu tiên số 1 là:
```
(?:\(\+\)|\+)\s*([0-9]{1,3}(?:[.,][0-9]{3})+|[0-9]{4,})
```
Nhánh `[0-9]{4,}` khớp **bất kỳ dãy 4+ chữ số nào sau dấu `+`**, không loại trừ số điện thoại. Ví dụ MoMo/ZaloPay: `"Bạn vừa nhận 150.000đ từ +84912345678"` → pattern 1 khớp `+84912345678` **trước** (vì `find` lấy match đầu tiên) → amount = **84.912.345.678** (gần 85 tỷ) thay vì 150.000. Số tiền sai này sẽ được đọc to bằng TTS, forward qua ntfy/Telegram/Worker và lưu DB. Các test hiện tại không cover trường hợp có số điện thoại trong text.

**S4b — Dấu `-` trong text giết thông báo tiền về không có dấu `+`.** Khối chặn debit:
```kotlin
lowerContent.contains("-") && !lowerContent.contains("+") // → return null
```
(Toán tử `&&` bind chặt hơn `||`, nên điều kiện này đứng độc lập.) Bất kỳ thông báo **tiền về nào không có dấu `+`** mà chứa dấu `-` đều bị loại: ngày gạch nối (`"nhan 150,000 VND ngay 26-11-2026"`), memo có gạch nối (`"ND: CHUYEN TIEN - AN TRUA"`), số tài khoản dạng `1234-5678`. Đây là false-negative **im lặng** — tiền về thật nhưng app không báo, không lưu, không forward. Ngược lại, debit dạng `"Tru -500,000 VND. So du +4,500,000 VND"` (có cả `-` và `+`) thì **không** bị điều kiện này chặn — chỉ còn trông chờ vào các từ khoá `"chuyển đi"/"so du giam"`.

**Phần đã sửa đúng ở parser (ghi nhận):** pattern `(+)150.000` được ưu tiên trước số dư; OtpGate đã chặn mã trần; test VCB/MB/TCB/MoMo đều parse đúng trong `BankNotificationParserTest`.

### S5. [MỚI] Telegram bị gửi trùng khi Worker được cấu hình

**Mức độ: vừa–nghiêm trọng (trùng tin, không mất dữ liệu).**

- Sender gửi Telegram **trực tiếp** trong listener (`forwardToTelegramIfEnabled` → `WorkerTelegramClient.sendDirectTelegramTest`).
- Cùng event đó được enqueue vào Outbox → Worker nhận `/api/v1/events` → `handleIngestEvent` gọi `dispatchTelegramPush` → `sendTelegramWithFallback` gửi **lần nữa** với cùng bot token (cấu hình Telegram được `saveTelegramConfigToWorker` đồng bộ lên Worker).
- Kết quả: mỗi giao dịch về **2 tin Telegram giống nhau** (1 trực tiếp + 1 qua Worker) khi cả 2 đường đều bật. Chưa có cơ chế "chỉ 1 nơi gửi" hay dedupe theo eventId ở tầng Telegram.

### S6. [MỚI] Pairing ntfy: toàn bộ bảo mật dựa vào OTP 6 số vì salt là hằng public

**Mức độ: vừa.**

- `CryptoHelper.kt`: `APP_SALT = "BridgeNotiBank_v1_SecretSalt"` là hằng string trong code (ai cũng đọc được từ APK).
- Topic pairing = `sha256("$APP_SALT:TOPIC:$otp6")` lấy 20 ký tự hex; key pairing = `sha256("$APP_SALT:KEY:$otp6:$nonce")`. Nonce được trao đổi công khai trên topic (HELLO).
- Nghĩa là: ai quan sát được phiên HELLO/GRANT trên topic (topic suy ra được từ OTP — không gian chỉ 1 triệu mã) đều có thể **brute-force offline 1 triệu OTP trong vài giây** để lấy key và giải mã GRANT chứa topic + AES key kênh chính. OTP 6 số hiển thị trên màn hình để người dùng nhập — lộ mã (nhìn trộm, chụp màn hình) là lộ toàn bộ kênh.
- Giảm nhẹ thực tế: kẻ tấn công phải quan sát đúng phiên pairing đang diễn ra (phải subscribe đúng topic trong 10 phút hiệu lực) — không dễ quét 1 triệu topic cùng lúc. Nhưng thiết kế này đặt **toàn bộ** an toàn kênh vào 6 chữ số, không có lớp nào khác. Khuyến nghị: tăng OTP lên 8+ ký tự chữ-số, hoặc thêm 1 bước xác nhận out-of-band.
- Phần mã hoá sau pairing thì làm đúng: AES-256-GCM, IV 12 byte ngẫu nhiên, tag 128 bit, key kênh 32 byte ngẫu nhiên (`CryptoHelper.encrypt/decrypt`, `generateRandomChannelTopic`, `generateRandomKey32`).

### S7. [MỚI] Quiet Hours của mode SENDER: DB chặn, insert thất bại im lặng, UI vẫn báo "Đã lưu thành công"

**Mức độ: vừa (hành vi sai im lặng + thông báo sai).**

- `BridgeSchemaMigrations.kt` (bảng `quiet_hours_schedule`): `CHECK (mode IN ('RECEIVER', 'POS'))` — **SENDER không được phép có dòng nào**.
- `MainActivity.kt:1530-1555` `saveQuietHoursToDb`: `targetModes = {currentMode, POS, RECEIVER}` rồi `clearSchedule` + `addInterval` cho cả 3 mode. Khi `currentMode == SENDER`, nó cố insert dòng mode SENDER.
- `QuietHoursScheduler.kt:17-30` `addInterval` dùng `insert()` thường (không throw), trả về **-1 khi vi phạm CHECK** — và `saveQuietHoursToDb` **không kiểm tra giá trị trả về**.
- Kết quả: lịch im lặng của SENDER **không bao giờ được lưu**, nhưng Toast vẫn hiện `"Đã lưu lịch thời gian im lặng thành công!"`. (Đính chính phần 3: việc ghi chung lịch cho POS+RECEIVER là **cố ý**, không phải "xoá nhầm lịch RECEIVER" — phần 3 sai ở điểm này. Lỗi thật chỉ là SENDER bị CHECK chặn trong im lặng.)
- Nặng hơn: listener của Sender **không hề kiểm tra Quiet Hours** — không có code nào gọi `isQuietNow(SENDER)`. Nên dù có sửa được CHECK thì SENDER vẫn không im lặng. Quiet Hours hiện chỉ có tác dụng với RECEIVER/POS.

### S8. [CÒN NGUYÊN] FCM token chỉ được lưu local, không nơi nào đọc hay gửi

**Mức độ: nghiêm trọng cho đường Worker+FCM.**

- `Phase0MessagingService.kt:35-41` `onNewToken`: chỉ `putString("fcm_token", token)` vào SharedPreferences `"bridgenotibank_phase0"`.
- Grep toàn `app/src/main` cho `"fcm_token"`: **không có code nào đọc key này**. Token là write-only — không có hàm nào gửi token lên Worker (Worker cũng **không có endpoint** nhận token: không có `/api/v1/devices/:id/fcm-token` hay tương tự; `dispatchFcmPush` chỉ đọc `fcm_token` từ bảng `paired_devices`, cột này không bao giờ được ghi bởi code nào trong repo).
- Hệ quả: `dispatchFcmPush` luôn thấy `tokens` rỗng → return sớm → **FCM không bao giờ được gửi**, kể cả khi mọi thứ khác đã đúng.

---

## 3. TTS / âm thanh hiện tại

- **QUEUE_ADD: ĐÃ SỬA.** `AppTtsPlayer` dùng `QUEUE_ADD`, có hàng đợi chờ pre-init (`pending queue`) và `UtteranceProgressListener`. Không còn `QUEUE_FLUSH` làm rớt câu đọc dồn.
- **Tốc độ cấu hình được nhưng KHÔNG có UI: còn nguyên.** `AppTtsPlayer.setSpeechRate` cho 0.8–1.3, mặc định **1.0f**. Grep toàn cây: **không có caller nào ngoài nội bộ `AppTtsPlayer`** — không slider, không setting, không nút nào trong `MainActivity` gọi nó. Người dùng không đổi được tốc độ đọc dù code đã hỗ trợ. (Tốc độ mẫu 0.9/1.0/1.1 đã gửi Gao06 vẫn chưa được chọn — quyết định này vẫn mở.)
- **Receiver đọc bằng chữ, không còn đọc chuỗi `"+150,000 VND"`: ĐÃ SỬA (với VND).** `ReceiverCoordinator.processEvent` (khoảng dòng 82-85): nếu `currency == "VND" && scale == 0` thì dùng `VietnameseCurrencySpeller.toSpokenWords(amountMinor)`; các currency/scale khác vẫn dùng `Phase0AmountFormatter` (đọc chuỗi định dạng). `VietnameseCurrencySpeller.UNITS` giờ có 7 bậc (tới "tỷ tỷ"), phủ hết miền Long — không còn cắt cụt ở 10^15 như phần 2.
- **Sender đọc tại chỗ:** `BankNotificationListenerService:168` gọi `announceTransaction` (chuông + TTS) ngay khi parse xong — Sender vẫn báo âm độc lập, không chờ sync.
- **`forceAnnounce` — đính chính phần 2:** `MainActivity.kt:850` `announceTransaction(250_000L, "MB Bank", forceAnnounce = true)` là nút **"Test audio & TTS"** (`btnTestAudioAndTts`) — bypass toggle là **cố ý** cho nút test, không phải bug. Nút demo ở `:2829` gọi không có `forceAnnounce` nên tôn trọng toggle.
- **Demo Lab viết giao dịch giả vào inbox thật:** demo tạo `eventId = "TX-" + UUID`, `senderId = "DEMO-STATION"`, `sourcePackage = "com.bank.demo"`, `persistEvent` vào `inboxRepository` thật + báo chuông + overlay. Demo **không** forward qua ntfy/Worker (đã grep khối demo `:2770-2900`: không có ntfy/outbox) — nhưng event giả nằm chung lịch sử/CSV export với event thật, chỉ phân biệt được qua `senderId`. Nên gắn cờ `is_demo` hoặc tách bảng demo.

## 4. Đồng bộ / bảo mật (chi tiết)

### 4.1 Secret — ĐÃ SỬA phần lớn, còn 1 fallback

- `AppConfigStore`: `workerToken`, `telegramBotToken`, `webhookSecret`, `ntfyAesKey` qua **AndroidKeyStore AES-256-GCM**, prefix `enc:v1:`, tự migrate secret plaintext cũ khi đọc (`getSecret`). Đã kiểm chứng code `encryptWithKeystore`/`decryptWithKeystore` (IV 12 byte, GCM 128 bit).
- **Còn:** `putSecret` fallback **lưu plaintext** nếu Keystore lỗi (`val stored = if (encrypted != null) "$ENC_PREFIX$encrypted" else value`) — im lặng, không log, không báo UI. Trên máy Keystore hỏng (ít gặp nhưng có), secret quay về plaintext mà người dùng không biết.
- `getSecret` trả `""` khi decrypt lỗi — tính năng liên quan tắt im lặng thay vì báo lỗi.
- `Phase0ConfigStore` (`bridgenotibank_phase0` prefs): `testToken` lưu **plaintext** — chấp nhận được cho token test, nhưng đừng dùng chung store này cho secret production.
- Không còn secret hard-code thật trong code (đã grep token/key/password; chỉ còn hằng salt public ở §2.6 và template).

### 4.2 ntfy — ĐÃ SỬA title, còn vài lưu ý

- **Title: ĐÃ SỬA.** `forwardToNtfy` gửi `title = null`; `NtfyClient.publish` chỉ set header `Title` khi non-blank. Không còn lộ bank+amount ở title.
- Payload JSON (`eventId`, `bank`, `amountMinor`, `memo`, `txId`, `timestamp`, `sourcePackage`) được mã hoá AES-256-GCM trước khi POST. Tốt.
- `noCache = false`: payload mã hoá **được lưu cache trên ntfy.sh** (mặc định). Nhờ mã hoá nên nội dung không lộ, nhưng message vẫn nằm trên server public tới khi hết hạn. Cân nhắc `noCache = true` cho giao dịch.
- Mặc định server là `https://ntfy.sh` (public). Không có auth ntfy (không header `Authorization`) — ai biết topic đều subscribe/publish được; bảo mật hoàn toàn dựa vào AES key. Topic là `bnb_` + 16 byte ngẫu nhiên (`generateRandomChannelTopic`) — đủ dài.
- Receiver dùng `ntfyLastSyncId` (msg id) làm `since` để resume stream; dedupe nhờ `PRIMARY KEY (recipient_id, event_id)` ở bảng `inbox` + `persistEvent` dùng `CONFLICT_IGNORE` — **đã kiểm chứng**: `ReceiverCoordinator.processEvent` persist **trước**, trùng thì return `Duplicate` **trước khi** báo chuông/TTS. Lỗi duplicate ở phần 2 **đã sửa dứt điểm**.
- Lưu ý nhỏ: Receiver gán `serverSequence = msg.time * 1000` (giờ ntfy) — là số thứ tự giả, không phải sequence thật của server; cursor local sắp xếp theo giờ ntfy chứ không theo thứ tự sự kiện thật.

### 4.3 Ba kho cấu hình — ĐÃ SỬA (gộp bằng sync)

- `syncRuntimeConfigToDb` tồn tại và được gọi từ: toggle âm thanh/TTS ở `MainActivity`, `activateSavedMode`, `NtfyReceiverService.onCreate` và **mỗi message ntfy tới**. Nó ghi cùng giá trị tingting/tts/alarm cho cả 3 mode SENDER/RECEIVER/POS và `activeMode`. Lỗi "toggle Settings không ảnh hưởng Receiver" ở phần 2 **đã sửa**.
- Lưu ý: `syncRuntimeConfigToDb` không đồng bộ `telegramEnabled`/`webhookEnabled`/`ntfyEnabled` — 3 cờ này chỉ nằm ở SharedPreferences, không có bản sao theo mode. Hiện không gây lệch vì không có code nào đọc chúng theo mode — chỉ ghi nhận để khỏi tưởng là thiếu.

### 4.4 Backend Worker production (`backend/worker/src/worker.js`, 891 dòng) — đã đọc hết

**Đã sửa (kiểm chứng):**
- Pairing: mã `crypto.getRandomValues`, UPDATE có `WHERE status='PENDING'` + check `changes`, poll tiêu thụ nguyên tử, bootstrap timing-safe, revoke 404.
- `/api/v1/sync`: cursor/limit validate bằng regex `^\d+$`, limit kẹp 1–100.
- `/api/v1/ack`: batch tối đa 50.
- Ingest `/api/v1/events`: validate chặt (credit-only, `amountMinor` số nguyên dương ≤ MAX_SAFE_INTEGER, `scale` nguyên ≥ 0, `eventId` ≤ 128 ký tự), idempotent theo `eventId` (trả lại `serverSequence` cũ khi trùng).
- Archive (`archive.js`, đã đọc hết): re-prepare archive VERIFIED/CLEANED bị chặn; cleanup yêu cầu VERIFIED + đủ 24h cooling; DELETE giới hạn `accepted_at <= prepared_at` (không xoá event về sau). Phần 4 #17 coi như **đã sửa**, trừ 2 nốt nhỏ: `restoredCount` đếm số statement chứ không đếm số dòng insert thật (`INSERT OR IGNORE` có thể bỏ qua trùng); `verifyArchive` cho verify từ bất kỳ trạng thái nào.
- `pruneToHistoryLimit` dùng bound parameter — SQL injection **đã sửa** (đã kiểm chứng `InboxRepository.kt:168-180`).
- Không còn `Math.random` ở backend (grep 0 kết quả).

**Còn nguyên / mới:**
- **Không rate limiting** (§2.3).
- **Watermark race còn, nhưng đã giảm nhẹ:** ingest đọc `last_sequence` rồi `batch([UPDATE watermark, INSERT event])` — D1 `batch()` không đảm bảo nguyên tử đa-statement; 2 ingest đồng thời có thể đọc cùng watermark → 1 bên lỗi UNIQUE(`server_sequence`) → 500. Nhờ check idempotency trước + Outbox retry, client retry sẽ thành công ở lần sau (nhận seq mới). Không mất dữ liệu, chỉ trả 500 + retry. Ghi chú trong code nói "gap-free" là **sai** — UPDATE watermark có thể thành công trong khi INSERT thất bại, để lại lỗ hổng sequence (không ảnh hưởng đúng đắn, chỉ sai chữ).
- **`/api/v1/ack` không validate eventId tồn tại** (trái với Phase 0 worker: ack event lạ trả 404). Ack cho event không tồn tại vẫn được ghi nhận 200.
- **FCM payload sai** (§2.2) + **Telegram trùng** (§2.5).
- **`FCM_ACCESS_TOKEN` là secret tĩnh phải set tay** (`wrangler.toml:13`), không có code mint OAuth access token từ service account. Access token Google hết hạn ~1 giờ → FCM chết sau 1 giờ nếu không có cron bên ngoài refresh. **Chưa có bằng chứng Worker này từng deploy chạy thật:** cả 2 `wrangler.toml` còn `database_id = "REPLACE_WITH_D1_DATABASE_ID"`, và CI không có bước deploy Worker.
- Owner bootstrap upsert **xoay token mỗi lần chạy lại** (upsert ghi đè token owner) — chạy bootstrap 2 lần sẽ làm token cũ mất hiệu lực mà không báo.
- Owner **không tự revoke được thiết bị của mình**: `/revoke` chỉ xoá `paired_devices`; owner nằm ở `owner_devices` nên revoke owner trả 404.

### 4.5 Phase 0 worker (`backend/phase0-worker/src/worker.js`, 397 dòng) — đã đọc hết

- Làm đúng: auth timing-safe (so sánh từng byte sau khi check độ dài), trigger validate variant/count/amount, FCM payload có đủ `variant`, sync validate cursor/limit, ack kiểm tra eventId tồn tại (404 nếu lạ), report tính percentile.
- **Còn:** `/phase0/trigger` cho phép caller truyền `fcmToken` tuỳ ý (phần 4 #12 còn nguyên) — ai có test token đều có thể bắn push tới **bất kỳ** FCM token nào. Đây là harness test có token dùng chung nên rủi ro giới hạn ở môi trường test, nhưng không nên dùng token này ở production.
- `handleSync` dùng `LIMIT ?` với `limit + 1` để tính `hasMore` — đúng.

## 5. MainActivity sau refactor + UI

- **Toggle ngân hàng: ĐÃ SỬA.** Helper chung `isBankEnabled` (`MainActivity.kt:1810-1813`): `!isPackageUserDisabled && packageName in allowedInDb` — dùng chung cho cả **đếm** (`renderBankAppList:1899-1903`) và **toggle** (`:1921` và dialog chi tiết `:2168`). Lỗi `||` ở phần 4 đã hết. Toggle click ghi cả `setPackageAllowed` + `setPackageUserDisabled(!isChecked)` nhất quán.
- **Trạng thái UI vẫn nói quá — CÒN (một phần):**
  - `activity_main.xml:1877` vẫn hard-code text mặc định `"Cloudflare Worker D1: Đang sẵn sàng"` trong layout.
  - `MainActivity.kt:1623`: `if (workerUrl.isNotBlank()) "Cloudflare Worker D1: Đang kết nối ($workerUrl)"` — có URL ≠ đã kết nối; không có lần gọi `/health` nào trước khi hiển thị chữ này.
  - `MainActivity.kt:1625`: `"Telegram Bot: Đã kết nối (Target: ...)"` khi chỉ mới **có target ID** — chưa hề test gửi.
  - "13 app" hard-code đã hết (grep 0 kết quả).
- **DESIGN.md vi phạm còn nguyên:** đếm `android:textSize="10|11|12sp"` trong `res/layout/` = **212 chỗ** (phần 3 đếm 240 "điểm text nhỏ" — cùng độ lớn). Emoji làm icon vẫn dùng khắp nơi (ví dụ `activateSavedMode` gán `"🏪 THU NGÂN (POS)"`, `"📡 MÁY ĐỌC (SENDER)"`).
- **3 layout orphan còn nguyên:** `dialog_app_notification_history`, `dialog_custom_regex_config`, `dialog_settings_permissions` — grep toàn cây = **0 tham chiếu**. Lưu ý: custom regex **không** chết theo layout — `MainActivity.kt:2423` có `saveCustomRegex`, listener có `getCustomRegex` (`:110`) — tính năng đã nối, chỉ file layout cũ là thừa.
- **Custom regex đã nối (đính chính):** listener load `dbHelper.getCustomRegex(packageName)` rồi truyền vào `parseNotification` — không còn là tính năng chết như từng nghi ngờ.
- `activateSavedMode` (`:1118`): SENDER dừng `NtfyReceiverService`; RECEIVER/POS start service khi đã pairing; nhánh `else` rơi về nhãn POS — mode lạ sẽ hiển thị thành POS (hiếm gặp, ghi nhận).
- **Version:** `app/build.gradle.kts` vẫn `versionCode = 1`, `versionName = "0.1.0-phase0"` dù đã nhiều commit sửa lớn — chưa bump version.
- **Manifest:** sạch — `QUERY_ALL_PACKAGES` có `tools:ignore` (rủi ro policy Play Store khi publish, vì app query app ngân hàng đã cài); `allowBackup=false` tốt; các service/receiver khai báo đúng `exported`.
- **Log:** 33 lệnh `Log.*` — đã rà: chỉ log eventId/txId/package/reason, **không log số tiền, tài khoản, memo hay secret**. Tốt.

## 6. CI / build

- `.github/workflows/`: 2 job — `worker-tests` (Node 24, `npm run check` + `npm test` cho cả 2 worker) và `android-phase0` (JDK 17, Gradle 8.7, test/lint/assemble, ký release bằng secret). Cả 2 worker đều có test Node (`backend/*/test/*.test.js` + `d1-adapter.js`).
- **Không có bước deploy Worker** (phần 2 còn nguyên) — khớp với `wrangler.toml` còn placeholder `REPLACE_WITH_D1_DATABASE_ID`.
- `settings.gradle.kts` dùng `FAIL_ON_PROJECT_REPOS`, repo google/mavenCentral — sạch.
- **Không build/test trong bản review này** theo giới hạn đã giao — trạng thái CI pass/fail thực tế **chưa kiểm chứng**.

---

## 7. Đối chiếu từng điểm phần 1–4 (đã sửa / còn nguyên / nặng thêm / đính chính)

### Phần 1 (a831f7b)

| # | Điểm phần 1 | Ở cf71dbb |
|---|---|---|
| 1 | Sender gửi trực tiếp, bypass Outbox | **Đã sửa một nửa:** listener giờ enqueue Outbox **song song** với gửi trực tiếp Telegram/webhook/ntfy. Outbox đã nối nhưng các đường trực tiếp vẫn chạy — không còn "mất message" nhờ Outbox, nhưng vẫn trùng lặp (xem S5) |
| 2 | TTS `QUEUE_FLUSH` làm rớt câu đọc | **Đã sửa:** `QUEUE_ADD` + pending queue + listener |
| 3 | OtpGate chỉ khớp từ khoá, không chặn mã trần | **Đã sửa:** regex `^\s*\d{4,8}\s*$` + pattern OTP số theo ngữ cảnh; typo `m[oBatch]` đã hết; test có mẫu `"482913"` |
| 4 | Secret plaintext + ntfy title lộ bank+amount | **Đã sửa:** Keystore AES-256-GCM (`enc:v1:`) + `title = null` (còn fallback plaintext khi Keystore lỗi, §4.1) |
| 5 | Parser lấy số đầu tiên, có thể đọc số dư thành số tiền | **Đã giảm nhẹ, chưa hết:** pattern `(+)` được ưu tiên; nhưng còn S4a (số điện thoại +84) và S4b (dấu `-`) |

### Phần 2

| # | Điểm phần 2 | Ở cf71dbb |
|---|---|---|
| 1 | Đường sync thật là ntfy; Worker+FCM không nối | **Một nửa:** Outbox→Worker đã nối; Worker→Receiver (sync/ack/FCM) vẫn không nối; ntfy vẫn là đường duy nhất chạy đủ |
| 2 | ModeController chết | **Còn nguyên** (0 caller) |
| 3 | 3 kho cấu hình lệch nhau | **Đã sửa:** `syncRuntimeConfigToDb` |
| 4 | Receiver đọc chuỗi `"+150,000 VND"` | **Đã sửa** với VND scale 0 (đọc bằng chữ); currency khác vẫn đọc chuỗi định dạng |
| 5 | ntfy eventId khác local eventId → trùng | **Đã sửa:** cùng `eventId` cả 2 đầu + dedupe DB `PRIMARY KEY (recipient_id, event_id)` + persist-trước-báo-sau |
| 6 | CI Node 24 + JDK 17, không deploy Worker | **Còn nguyên** |
| 7 | `forceAnnounce` bypass toggle | **Đính chính:** đó là nút test (`btnTestAudioAndTts`), cố ý — không phải bug |

### Phần 3

| # | Điểm phần 3 | Ở cf71dbb |
|---|---|---|
| 1 | Worker chỉ nối health-check + Telegram config | **Một nửa:** giờ thêm `/api/v1/events` (Outbox); vẫn không có client cho `/sync`/`/ack` |
| 2 | OutboxWorker POST sai endpoint `$workerUrl/event` → 404 | **Đã sửa:** `$cleanBase/api/v1/events` |
| 3 | RuleEngine/Outbox/ModeController/AllowlistGate "0 caller" | **Đã kiểm chứng lại bằng grep toàn cây: vẫn đúng** (trừ Outbox — giờ đã nối qua listener; RuleEngine/ModeController/AllowlistGate vẫn chết) |
| 4 | 3 layout orphan | **Còn nguyên** (0 tham chiếu) |
| 5 | Vi phạm DESIGN.md (240 điểm text nhỏ, emoji icon) | **Còn nguyên** (đếm lại: 212 chỗ textSize 10–12sp) |
| 6 | UI hard-code trạng thái sai ("Worker D1 ready", "Telegram connected", "TTS ready") | **Còn một phần:** `"Cloudflare Worker D1: Đang sẵn sàng"` còn trong `activity_main.xml:1877`; `"Đang kết nối"`/`"Đã kết nối"` ở `MainActivity.kt:1623,1625` vẫn khẳng định khi chưa kiểm tra thật |
| 7 | `saveQuietHoursToDb` xoá nhầm lịch RECEIVER | **Đính chính: sai.** Code hiện tại cố ý ghi chung lịch cho POS+RECEIVER. Lỗi thật là SENDER bị CHECK chặn trong im lặng (§2.7) |

### Phần 4 (01/12, 41 điểm)

| # | Điểm phần 4 | Ở cf71dbb |
|---|---|---|
| 1 | Toggle ngân hàng luôn ON (`\|\|` thay `&&`) | **Đã sửa:** helper `isBankEnabled` dùng `&&`, chung cho đếm + toggle |
| 2 | `NtfyReceiverService.isRunning` kẹt khi mở Receiver trước pairing | **Đã sửa:** `AtomicBoolean` + `compareAndSet` + reset `false` khi chưa pairing/key lỗi |
| 3 | Pairing race + `Math.random()` + không rate limit | **Đã sửa 2/3:** mã `crypto.getRandomValues`, UPDATE có guard `status='PENDING'` + check changes. **Rate limit: CHƯA SỬA — không có ở đâu cả** (§2.3). Bản xác minh 3 commit nói "có hàm rate-limit" là sai |
| 4 | SQL injection `pruneToHistoryLimit` (không khai thác từ xa được) | **Đã sửa:** bound parameter (`InboxRepository.kt:168-180`) |
| 5 | Test tự test chính nó (`UiTransactionFilterTest`, 2 case `BankNotificationParserTest`) | **Còn nguyên** (xem §8) |
| 6 | `isPackageAllowed` 0 test | **Còn nguyên** (grep `app/src/test`: 0 kết quả) |
| 7 | Watermark race khi ingest đồng thời | **Còn, đã giảm nhẹ:** vẫn read-then-batch không transaction; idempotency + Outbox retry cứu được, chỉ còn 500 + retry |
| 8 | `/sync` không validate cursor/limit | **Đã sửa:** regex + kẹp 1–100 |
| 9 | `/ack` không giới hạn batch, không validate eventId | **Đã sửa một nửa:** batch ≤ 50; **không validate eventId tồn tại** (Phase 0 worker thì có) |
| 10 | Revoke không trả 404 | **Đã sửa** (404 khi không tìm thấy); owner vẫn không tự revoke được (chỉ xoá `paired_devices`) |
| 11 | Bootstrap so sánh string thường | **Đã sửa:** timing-safe |
| 12 | Phase 0 trigger cho caller truyền FCM token | **Còn nguyên** (harness test) |
| 13 | Archive 3 race (re-prepare, cleanup, restore) | **Đã sửa** phần lớn (chặn re-prepare VERIFIED/CLEANED, cleanup cần VERIFIED + 24h cooling); còn nốt nhỏ `restoredCount` và verify mọi trạng thái |
| 14 | Không secret hard-code thật, 0 TODO/FIXME, 0 `@Ignore` | **Còn đúng** (grep lại: 0 TODO/FIXME thật) |

### Điểm mới ở cf71dbb (không có trong phần 1–4)

- **S1** Outbox DEAD vs CHECK — hồi quy do 3 commit 01/12 (nghiêm trọng nhất).
- **S2** Payload FCM Worker production thiếu `variant` — Phase 0 thì đúng, production sai.
- **S4a/S4b** Parser: số điện thoại `+84…`, dấu `-` giết thông báo tiền về.
- **S5** Telegram trùng (trực tiếp + qua Worker).
- **S6** Pairing ntfy dựa hoàn toàn vào OTP 6 số (salt public).
- **S7** Quiet Hours SENDER bị CHECK chặn im lặng.
- **S8** FCM token write-only.
- Bản patch sáng 01/12 (3 fix ở a831f7b): **không còn áp dụng được nguyên vẹn** — cả 3 điểm nó sửa (toggle `||`, endpoint Outbox, `isRunning`) đều đã được sửa bằng refactor ở 3 commit mới; đừng apply patch cũ lên cf71dbb.

---

## 8. Test

- **18 file test** (đã đếm): 9 file test logic nghiệp vụ chính + 9 file test Phase 0/crypto/inbox/mode/pos/receiver/rule/sender/storage/sync.
- **Đã có test tốt mới:** `OtpGateTest` có mẫu mã trần `"482913"`; `BankNotificationParserTest` có 7/9 test gọi production thật (VCB/MB/TCB/MoMo, chặn debit, custom regex).
- **Còn nguyên — test tự test chính nó:**
  - `BankNotificationParserTest.testCustomTelegramTemplateFormatting`: chỉ `String.replace` trên template viết tay, không gọi code production.
  - `BankNotificationParserTest.testJsonPayloadExtractionAndParsing`: tự cắt chuỗi JSON rồi assert `JSONObject` — không gọi hàm nào của app.
  - `UiTransactionFilterTest` (toàn file): filter viết **inline trong test** (`sampleList.filter { ... }`) thay vì gọi hàm filter production — test pass cũng không chứng minh code production đúng. Chưa tìm thấy hàm filter production tương ứng để đối chiếu.
- **Còn nguyên — `isPackageAllowed` 0 test**, dù đây là hàm listener gọi thật để quyết định app nào được nghe.
- **Thiếu test cho các lỗi mới S4a/S4b/S1:** không test nào có số điện thoại `+84…` trong text, không test nào có ngày gạch nối không dấu `+`, không test nào cho `markFailed` khi hết retry (DEAD).
- **Dead code lại có test:** `ModeControllerTest`, `RuleEngineTest`, `AllowlistGateTest` tồn tại trong khi code chúng test không có caller — test cho code chết, code sống (`isPackageAllowed`) thì không có test.
- Backend có test Node cho cả 2 worker (`test/*.test.js`), CI chạy `npm test` — **chưa kiểm chứng pass/fail** vì không chạy test trong bản review này.

## 9. Chưa kiểm chứng được (không đoán)

- **Không build, không chạy test, không chạy app** (theo giới hạn đã giao) — nên mọi kết luận chỉ ở mức đọc code tĩnh. Trạng thái CI pass/fail thực tế, lỗi biên dịch, crash runtime đều chưa biết.
- Hành vi thật khi chạy: FCM thật, ntfy.sh thật, Worker deploy thật (wrangler còn placeholder nên chưa có bằng chứng deploy), D1 migration thật.
- Các thông báo ngân hàng thật ngoài 4 mẫu test — parser có thể còn case chưa cover (đặc biệt các bank ngoài 20 app, SMS banking, thông báo gộp).
- Hiệu năng: `RuleEngine` compile regex mỗi lần match, `renderBankAppList` query DB trên UI thread — chỉ là nghi ngờ từ code, chưa đo.
- Giả định trong bản này (ghi rõ là giả định): D1 `batch()` không nguyên tử đa-statement (theo tài liệu Cloudflare công khai); access token FCM hết hạn ~1 giờ (theo tài liệu Google công khai); `insert()` SQLite trả -1 khi vi phạm CHECK (theo tài liệu Android).

## 10. Câu hỏi discuss (cho Gao06)

1. **Đường đồng bộ chính thức là gì?** Đây vẫn là quyết định mở từ 30/11. Bằng chứng ở cf71dbb: ntfy là đường duy nhất chạy đủ; Worker đã nhận event nhưng không ai đọc lại, FCM hỏng 3 lớp. Lựa chọn:
   - **(A) Chốt ntfy làm đường chính, Worker chỉ làm lưu trữ/audit** — thì tắt `dispatchTelegramPush` ở Worker (hết trùng tin, S5) và tắt `dispatchFcmPush` cho tới khi cần, hoặc
   - **(B) Làm Worker+FCM thành đường chính** — thì phải làm cả chuỗi: endpoint đăng ký FCM token + client gửi token khi `onNewToken` + sửa payload Worker cho đủ `variant`/`observedAt` (S2) + mint OAuth access token (cron refresh) + client đọc `/api/v1/sync` + deploy Worker với `database_id` thật. Đây là 1 phase làm việc, không phải 1 fix nhỏ.
2. **S1 có sửa ngay không?** Outbox DEAD crash-loop là lỗi hồi quy do chính đợt sửa 01/12 — nên sửa trước khi release bản nào dùng Worker: migration CHECK thêm `'DEAD'` (v2) hay bỏ DEAD? Và bọc try/catch quanh `markFailed` để 1 event hỏng không abort batch?
3. **Rate limiting cho pairing (S3):** có chấp nhận rủi ro brute-force mã 6 số trong 10 phút không, hay thêm giới hạn (ví dụ: tối đa 5 lần thử sai/mã, khoá mã 60s, hoặc tăng OTP lên 8 ký tự)?
4. **Parser S4:** chấp nhận rủi ro đọc sai số điện thoại `+84…` thành số tiền (85 tỷ) và làm mất thông báo có dấu `-` không? Hay sửa pattern 1 loại trừ `+84`/`+` đứng trước 9–11 chữ số liên tiếp, và sửa điều kiện `-` chỉ chặn khi có từ khoá debit?
5. **Telegram trùng (S5):** giữ gửi trực tiếp + bỏ gửi qua Worker, hay ngược lại? (Gợi ý: giữ trực tiếp, bỏ ở Worker — vì Worker hiện không phải đường chính.)
6. **TTS tốc độ:** code đã hỗ trợ 0.8–1.3, mặc định 1.0, nhưng không có UI. Có thêm slider tốc độ đọc vào Settings không, hay giữ 1.0? (3 mẫu 0.9/1.0/1.1 đã gửi, chưa có quyết định.)
7. **Quiet Hours SENDER (S7):** có cần im lặng ở Sender không, hay chỉ giữ RECEIVER/POS (và sửa CHECK/toast cho đúng)?
8. **Dọn dead code?** `ModeController`, `RuleEngine`, `AllowlistGate`, `OtpPairingGate` (4 class + 3 test file + 3 layout orphan + 212 điểm text nhỏ) — xoá hay giữ lại làm "dự phòng"? Giữ thì nên ghi rõ trong README là chưa dùng, để khỏi ai tưởng chúng đang chạy.
9. **Version:** có bump `versionCode`/`versionName` khỏi `1` / `"0.1.0-phase0"` không, trước khi build APK tiếp theo?
10. **Demo Lab:** event giả lẫn vào inbox thật — có tách riêng (cờ `is_demo` / bảng riêng) không?

---

*Hết bản review. File này chỉ đọc code tĩnh ở cf71dbb, không build/test, không kèm patch.*
