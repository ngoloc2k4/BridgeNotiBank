# Review codebase repo `ngoloc2k4/BridgeNotiBank` — 30/11/2026

**Phạm vi và phương pháp.** Review tại commit mới nhất `a831f7b` (29/11/2026), branch `main`, repo private. Đọc qua GitHub MCP (`call-read-tool`): cây thư mục toàn repo đã map hết; đã đọc trực tiếp README, PROJECT_PLAN, PRODUCT, SECURITY, toàn bộ code sender (17/18 file), 5 file âm thanh/TTS, và một phần docs kiến trúc.

**Giới hạn quan trọng, cần nói trước:**
- GitHub MCP trả **HTTP 429 (rate limit)** giữa chừng, và theo quy tắc rate-limit thì đó là điểm dừng cứng nên lượt này **không thử lại**. Vì vậy các phần sau **chưa kiểm chứng được**: `DESIGN.md`, `GLOSSARY.md`, `docs/PHASE_0_PLAN.md`, cả 4 ADR (chỉ biết qua trích dẫn trong PROJECT_PLAN), 2 runbook, `.github/workflows/phase0-ci.yml`, `AndroidManifest.xml`, code Receiver/POS/FCM (`ReceiverCoordinator`, `PosCoordinator`, `Phase0MessagingService`), code backend Worker/D1, và phần lớn file test.
- `search_code` trả về 0 kết quả cho repo private này (có thể repo chưa được index), nên mọi tìm kiếm đều làm bằng cách đọc trực tiếp từng file.
- Một mảng (đồng bộ/bảo mật/lưu trữ sâu: `CryptoHelper`, `NtfyPairingManager`, `BridgeDatabaseHelper`, `ModeController` chi tiết) không có kết quả dùng được trong lượt này; mục 4 dưới đây chỉ dùng những gì đã được xác minh chéo từ các phần khác, còn lại ghi rõ chưa kiểm chứng.

## 1. Tổng quan kiến trúc

**Sản phẩm là gì.** BridgeNotiBank là app Android duy nhất (`com.bridgenotibank.app`, Kotlin + XML Views, `minSdk 24`, `targetSdk 34`), thay thế kiến trúc cũ TingTing v2.0.0 (giữ tại tag `v2.0.0` / nhánh `legacy/tingting-v2`). Nhiệm vụ: chuyển tiếp thông báo biến động số dư ngân hàng **một chiều, chỉ tiền vào (credit)**, theo nguyên tắc fail-closed / privacy-first — không truyền hay lưu OTP, mật khẩu, thông tin xác thực (`PRODUCT.md` §1, `PROJECT_PLAN.md` §1).

**Ba chế độ loại trừ lẫn nhau trên cùng 1 APK** (`PRODUCT.md` §1, `PROJECT_PLAN.md` §3.1), điều khiển bằng `ModeController` + `modeGeneration`, tối đa 1 mode tại một thời điểm; chuyển mode thì hủy coroutine/network/TTS/overlay của generation cũ và tắt component không dùng qua `PackageManager.setComponentEnabledSetting`:

- **Sender:** máy tại quầy, cài app ngân hàng (VCB, MB, TCB, ACB, BIDV…). Đọc thông báo qua `NotificationListenerService`, phát chuông TingTing + TTS tiếng Việt, chuyển tiếp tới Telegram và Cloudflare Worker. Quản lý máy thu ngân, tạo mã ghép nối 1 lần, thu hồi quyền, giám sát trạng thái máy trạm.
- **Receiver:** điện thoại chủ quán từ xa / tablet bếp-kho. Nhận tiền về thời gian thực, đọc TTS ("Nhận ba trăm năm mươi nghìn đồng từ Techcombank"), Inbox bền vững có tìm kiếm theo số tiền/memo/ngân hàng, Quiet Hours.
- **POS:** máy POS Android tại quầy (Sunmi V2, iMin, Pax, Android 7.0+, RAM 1–2 GB) hoặc điện thoại phụ. Số tiền khổ lớn kiểu Bento Grid, banner nổi không chiếm focus, **không có TTS** (tránh ồn ào), tra cứu 50 giao dịch gần nhất.

**Luồng dữ liệu tổng thể** (theo `README.md` và `PROJECT_PLAN.md` §2):

```
[App ngân hàng / ví: VCB, MB, TCB, MoMo, ACB…]
  → NotificationListenerService (chỉ ở Sender)
  → Allowlist package (không thuộc allowlist / SMS → bỏ qua)
  → OTP Gate fail-closed (OTP/auth/login/mơ hồ → từ chối: 0 log, 0 storage, 0 network)
  → Rule Engine: credit-only + Custom Regex + Custom Memo
  → Transaction Event chuẩn hóa → Outbox SQLite + TingTing/TTS tại Sender
  → HTTPS idempotent (eventId + auth) → Cloudflare Worker + D1 (serverSequence tăng đơn điệu)
      ├→ FCM Push / Replay Sync theo Cursor → Receiver & POS (Inbox duy nhất theo (recipientId, eventId), ACK riêng từng thiết bị)
      └→ Telegram Bot API (định tuyến theo targetUserId bắt buộc + Group/Topic fallback)
```

**Telegram ở đâu — có mâu thuẫn trong tài liệu.** Sơ đồ `README.md` vẽ Sender gửi trực tiếp tới Telegram Bot ("Direct / Custom Tpl") song song với nhánh Worker; còn `PROJECT_PLAN.md` §2 và §3.5 mô tả routing ở phía Worker (có `groupId` + `topicId` → gửi vào Topic; chỉ có `groupId` → luồng chính Group; không có cả hai → DM về `targetUserId`). Code sender đã đọc xác nhận **cả hai đường đều tồn tại trong code**: `BankNotificationListenerService` gửi Telegram trực tiếp, đồng thời có `WorkerTelegramClient` đẩy config Telegram lên Worker. Cần chốt đường nào là chính thức.

**Các ràng buộc đáng chú ý:** 100% Kotlin, XML Views, **zero Jetpack Compose, zero DI, zero Room** (SQLite thuần qua `SQLiteOpenHelper`); POS RAM PSS < 35 MB ổn định 72 giờ, CPU idle < 1%; số tiền dùng `amountMinor` (số nguyên 64-bit, VND `scale = 0`), không dùng Float/Double; event trễ > 5 phút khi replay chỉ ghi Inbox, không popup/chuông/TTS; POS overlay 2 tầng (banner tự tắt ~10s, chạm mở Detail Card không tự đóng) + System Notification fallback.

**Lộ trình Phase 0 → 6** (`PROJECT_PLAN.md` §5): quy tắc sắt là xong **Phase 0 (POS Go/No-Go)** — prototype FCM A vs B, Worker+D1 stub, overlay 2 tầng, đo p50/p95/RAM trên POS thật, ra biên bản Go/No-Go — rồi mới làm tiếp. Phase 1: ModeLifecycle; Phase 2: Sender/OTP/Rule Engine; Phase 3: Worker+D1 + pairing; Phase 4: Receiver/POS + hardening + soak test 24–72h; Phase 5: Telegram + Archive; Phase 6: Release + chạy song song TingTing v2.0.0.

**Lưu ý về thực tế code:** repo còn có thêm một đường đồng bộ thứ ba — **ntfy P2P** (relay pub/sub công khai, không cần server riêng) — và nhiều tính năng ngoài tài liệu (webhook, custom regex, quiet hours theo ngày, chat-head overlay, CSV export). Tài liệu mô tả kiến trúc mục tiêu; code thực tế đã đi xa hơn và có phần lệch khỏi tài liệu (xem mục 7).

## 2. NotificationListener và parser

**Ngân hàng hỗ trợ.** Nhận diện chính bằng package name. `sender/BankNotificationParser.kt:28-48` — `DEFAULT_BANK_APPS` có **20 app**: Vietcombank (`com.VCB`, `com.vcb`), MB Bank (`com.mbmobile`), Techcombank, VPBank NEO, ACB ONE, BIDV, Agribank, TPBank, VietinBank, MoMo, ZaloPay, Cake, Viettel Money, OCB, SeABank, Sacombank, VIB, HDBank, SHB. `BankNotificationParser.kt:88-113` — `resolveBankLabel()` fallback theo từ khóa trong title (chứa "vcb" → Vietcombank), không khớp thì trả `"Ngân Hàng"`.

**Bóc số tiền** (`BankNotificationParser.kt:55-61`, `AMOUNT_PATTERNS`):
- Pattern 1: `[+]?\s*([0-9]{1,3}(?:[.,][0-9]{3})+)\s*(?:VND|VNĐ|đ|d)?` — chấp nhận cả dấu phẩy (`+500,000 VND`) và dấu chấm (`+150.000đ`), hậu tố VND/đ/d tùy chọn.
- Pattern 2: đi sau từ `nhận/cộng/vào/credit` thì chấp nhận cả số không có dấu phân cách từ 4 chữ số trở lên.
- Dạng `(+)150.000`: **không có pattern tường minh cho ngoặc**, nhưng vì dùng `find()` nên nó khớp từ dấu `+` bên trong `(+)` — hoạt động nhờ may mắn, không nhờ thiết kế.
- Sau khi khớp, bỏ `.`/`,` rồi `toLongOrNull()`, chỉ nhận nếu `>= 1_000` (`BankNotificationParser.kt:196-205`).

**Người gửi / memo** (`BankNotificationParser.kt:63-67`): **không có trường "người gửi" riêng.** Memo lấy từ `ND:/Nội dung:/Lời nhắn:/Content:` hoặc từ `từ/from … đến/vào`. Không khớp thì memo mặc định `"Chuyển khoản thanh toán"`.

**Mã giao dịch** (`BankNotificationParser.kt:69-74`): regex `Mã GD|GD|FT|Ref|Trace` + chuỗi 6–24 ký tự, hoặc `FT…` / `MB…` đứng riêng. Không khớp thì **tự sinh** `TX + yyMMddHHmmssSSS` (`BankNotificationParser.kt:228-232`) — mã này không phải mã thật của ngân hàng.

**Số dư: không xử lý riêng.** Parser không có trường balance; số dư chỉ là một con số khác trong text và có thể bị nhận nhầm làm số tiền (xem rủi ro #5).

**Lọc tiền vào (+ only)** (`BankNotificationParser.kt:139-152`):
- Phải chứa ít nhất một "credit indicator" (`CREDIT_INDICATORS`, dòng 50-53): `+`, `cộng`, `nhận`, `tăng`, `ghi có`, `credit`, `received`, `vào tk` (cả có dấu/không dấu).
- Chặn nếu chứa `chuyển đi`, `số dư giảm`, hoặc `thanh toán thành công` kèm `tru`, hoặc chứa `-` mà không chứa `+`.
- Test xác nhận: VCB `-200,000 VND` bị loại; "thanh toán thành công 45.000 VND tại Highlands Coffee" bị loại vì thiếu credit indicator.
- Nhưng lọc này rất mỏng: chỉ cần text chứa một dấu `+` ở đâu đó (số dư, số điện thoại, "tặng +…") là qua cửa đầu; chặn tiền ra phụ thuộc vài cụm từ cố định, không phân tích hướng giao dịch theo từng ngân hàng.

**OtpGate fail-closed** (`sender/OtpGate.kt:14-31`): `OTP_PATTERNS` là 11 regex **từ khóa** (không có regex bắt mã số trần): `\botp\b`, `one-time-password`, `mã xác thực/xác minh/kích hoạt`, `verification/security/auth code`, `mã bảo mật`, `mã giao dịch otp`, `đăng nhập/login/logged in/sign in`, `thiết bị mới/new device`, `mật khẩu/password/passcode`, `mã pin`, `đổi/reset/quên mật khẩu|pin`, khóa tài khoản. `OtpGate.kt:47-57` (`evaluate`): text rỗng/null → `Rejected("EMPTY_OR_BLANK_TEXT")`; khớp bất kỳ pattern nào → `Rejected("OTP_OR_AUTH_DETECTED")`; còn lại `Allowed`. **Không kiểm tra độ dài mã số, không bắt dãy 4–6 chữ số đứng riêng.** Hành vi khi chặn (`BankNotificationListenerService.kt:84-89`): `return` ngay, log duy nhất `Log.w(TAG, "Notification from $packageName rejected by OtpGate: ${reason}")` — **không log raw text**, không lưu SQLite, không gửi mạng. Thứ tự đúng: OtpGate chạy trước `insertRawNotification()` (dòng 92-101). Lưu ý: thông báo hợp lệ sau đó vẫn bị lưu nguyên văn title/text/bigText vào bảng `raw_notifications`.

**Allowlist** (`sender/AllowlistGate.kt:10-33`): interface `AllowlistGate` + `DatabaseAllowlistGate` đọc `db.getAllowedPackages()`; **fail-closed: danh sách rỗng → không package nào được phép**. Có thêm `InMemoryAllowlistGate` chỉ dùng cho test. Điểm đáng chú ý: `BankNotificationListenerService.kt:74-77` **không dùng `AllowlistGate`** mà gọi trực tiếp `dbHelper.isPackageAllowed(packageName)` — interface gate dường như **không được nối vào luồng thật**. Thêm ngân hàng mới có 2 đường không đồng nhất: thêm package vào allowlist DB + (nếu cần) thêm vào `DEFAULT_BANK_APPS` để có label đẹp; custom regex theo từng app: `BankNotificationListenerService.kt:104` lấy `dbHelper.getCustomRegex(packageName)` rồi thử regex người dùng trước, lỗi thì rơi về heuristic mặc định (`BankNotificationParser.kt:155-193`); có hàm `testRegexOnSample()` để test regex trên mẫu ngay trong UI.

**RuleEngine** (`rule/RuleEngine.kt`, `ParsedRule.kt`): khớp rule theo `packageName` (khớp chính xác, rule disabled bị bỏ qua, lấy match đầu tiên), chuẩn hóa named group Python `(?P<name>)` → Java `(?<name>)`, lấy group `amount` theo index để tương thích API 24, `scale=0` cho VND, hỗ trợ `scale=2` cho ngoại tệ. **RuleEngine không kiểm tra hướng credit/debit.**

**Chống trùng và hết hạn — phần viết sẵn nhưng chưa nối vào luồng thật:**
- `sender/OutboxEvent.kt:7-24`: `eventId, senderId, sourcePackage, bankLabel, direction="credit", amountMinor, currency, scale, accountMasked, memo, observedAt, occurredAt, ruleVersion, dedupeKey, status (PENDING/SENT/FAILED), retryCount, nextAttemptAt, serverSequence, createdAt, sentAt`.
- `sender/OutboxRepository.kt:16-36`: `enqueue()` dùng `insertWithOnConflict(CONFLICT_IGNORE)` — trùng `dedupeKey` thì insert thất bại, trả `null`. Nhưng **trong các file đã đọc không có nơi nào sinh `dedupeKey`, không có nơi nào `ListenerService` tạo `OutboxEvent` hay gọi `enqueue()`** — `ListenerService` chỉ tạo `InboxEvent` với `eventId = "NT-" + UUID 12 ký tự` rồi gửi trực tiếp.
- **Không có TTL/hết hạn nào cho outbox event** trong các file đã đọc: không có trường expiry, không có cleanup. `getPending()` (`OutboxRepository.kt:76-85`) chỉ lấy PENDING hoặc FAILED đã tới `nextAttemptAt`, sắp xếp theo `created_at`.
- `sender/OutboxWorker.kt:30-56`: WorkManager, constraint `NetworkType.CONNECTED`, lấy tối đa 20 event/lần; backoff nội bộ 30s → 2 phút → 10 phút → 30 phút → 2 giờ (cap), cộng thêm WorkManager `BackoffPolicy.EXPONENTIAL` 30s (`OutboxWorker.kt:145-153`). Thất bại thì `markFailed()` tăng `retryCount` **không giới hạn, không có dead-letter**.
- Phía nhận (Phase0): `Phase0SyncCoordinator.kt:32` — event quá **5 phút** (`LATE_EVENT_CUTOFF_MS = 5*60_000`) thì vẫn lưu DB + ack nhưng không hiện popup; sync phân trang tối đa 20 trang, `limit=50`.

**Gửi đi đâu — luồng thật có 3 kênh song song, không qua Outbox/Worker** (`BankNotificationListenerService.kt`):
1. **Telegram trực tiếp** (dòng 169-197): `WorkerTelegramClient.sendDirectTelegramTest()` POST `https://api.telegram.org/bot<token>/sendMessage` với `chat_id`, `text`, `parse_mode=HTML`, `message_thread_id` nếu có topic. Template `AppConfigStore.kt:196-203`: số tiền, ngân hàng, nội dung, mã GD, thời gian; `formatTelegramMessage()` chỉ escape `& < >`.
2. **Custom webhook** (dòng 199-216): POST tới `webhookUrl` do người dùng cấu hình, payload `{bank, amount, memo, txId, timestamp}` + secret.
3. **ntfy P2P mã hóa** (dòng 218-258): payload JSON `{eventId, bank, amountMinor, memo, txId, timestamp, sourcePackage}` mã hóa AES rồi publish lên ntfy topic; **nhưng title của message ntfy để plaintext `"${bank} +${formattedAmount}"`** (dòng 240), priority 4.
- **Cloudflare Worker / FCM** chỉ xuất hiện ở các lớp riêng, không được `ListenerService` gọi: `OutboxWorker.kt:66-108` POST `$workerUrl/event`, header `Authorization: Bearer <token>`, body JSON 14 trường, thành công chỉ khi HTTP 200/201 và phải trả `serverSequence >= 0`; `WorkerTelegramClient.kt:35-75, 77-136` `GET $workerUrl/api/v1/health` và `POST $workerUrl/api/v1/telegram/config`; **FCM là phía nhận/Phase0**: `Phase0PayloadParser.kt:7-38` parse FCM data message Variant A (event đầy đủ) hoặc Variant B (chỉ `hintSequence` → kéo lại qua sync); `Phase0WorkerClient.kt:17-27` `GET $baseUrl/phase0/sync?cursor=&limit=50`, `POST /phase0/ack` (telemetry `deviceId, eventId, fcmReceivedAt, dbPersistedAt, popupShownAt, ackSentAt`); `triggerSynthetic()` tạo event giả TPBank 150.000đ để test.

**Config** (`AppConfigStore.kt`, SharedPreferences `bridgenotibank_app_config`): `workerUrl/workerToken`, `deviceId` (mặc định `pos-<model>-<uuid6>`), Telegram (token, target user/group/topic, `telegramEnabled` mặc định true, template), `tingtingEnabled/ttsEnabled` mặc định true, webhook (mặc định tắt), ntfy (`serverUrl` mặc định `https://ntfy.sh`, topic, AES key, mặc định bật; `ensureNtfyCredentials()` tự sinh topic + key 32 byte nếu trống). `Phase0ConfigStore.kt`: `workerUrl, testToken, deviceId, variant` (mặc định A), `useAlarmAudio`.

## 3. Âm thanh / TTS

**TingTing tổng hợp, không dùng file nhạc.** Âm "ting-ting" được tổng hợp thủ công thành PCM rồi phát bằng `AudioTrack`, trong cả hai file `audio/TingTingAudioPlayer.kt` và `Phase0AudioPlayer.kt` (hai bản sao gần như giống hệt nhau). `synthesizeTingTingChime()`: tổng dài **0,42 giây**, sample rate **22.050 Hz**, mono, PCM 16-bit, `AudioTrack.MODE_STATIC`, biên độ 0,65, bao hàm suy giảm `exp(-t * 14.0)`. **2 nốt:** 880 Hz (A5) trong 0,16 giây đầu; 1.174,66 Hz (D6) trong 0,26 giây còn lại. Mảng PCM được cache `by lazy`, chỉ tổng hợp một lần. Phát qua `SingleThreadExecutor`; track cũ bị `stop()` + `release()` trước khi phát, nên hai tiếng ting-ting liên tiếp sẽ cắt nhau chứ không chồng lên nhau. Chọn stream theo `useAlarmStream`: `USAGE_ALARM` nếu true, ngược lại `USAGE_NOTIFICATION`. `TingTingAudioPlayer.playForMode(mode, enabledForMode, useAlarmStream)` **không phát** nếu `mode == AppMode.STOPPED` hoặc `enabledForMode == false`; `Phase0AudioPlayer.playTingTing()` không có kiểm tra mode, không có `stopAll()`/`shutdown()` — bản cũ/thô hơn. Mọi lỗi trong `playRaw()`/`playTingTing()` đều bị `runCatching {}` nuốt im, không log.

**Đọc số thành chữ** (`audio/VietnameseCurrencySpeller.kt`): chia số `Long` thành **nhóm 3 chữ số** (`remaining % 1000`), gắn đơn vị theo mảng `UNITS = ["", "nghìn", "triệu", "tỷ", "nghìn tỷ"]`. Quy tắc tiếng Việt đầy đủ: `mốt` (21, 31…), `tư` (24, 34…), `lăm` (15, 25…), `mười`, `lẻ` (105 → "một trăm lẻ năm"). Số `<= 0` trả về `"không đồng"`. Ví dụ (theo docstring trong file): `150.000` → **"một trăm năm mươi nghìn đồng"**; câu đầy đủ trong `AppTtsPlayer.speakCreditPayment()` là `"Đã nhận một trăm năm mươi nghìn đồng từ <tên ngân hàng>"`. **Giới hạn:** vòng lặp dừng ở `unitIndex < UNITS.size` (tối đa 5 nhóm = tối đa 999.999.999.999.999). Số **≥ 1.000.000.000.000.000 (1 triệu tỷ)** sẽ bị **cắt bỏ phần vượt quá mà không báo lỗi** — ví dụ 10^15 đọc thành "không đồng". Không có `require`/exception/log nào. Với tiền VND thực tế thì không chạm ngưỡng, nhưng đây là lỗi *silent truncation*, không phải fail-closed.

**Giọng đọc** (`audio/AppTtsPlayer.kt`): **chỉ dùng `android.speech.tts.TextToSpeech` trên máy, không gọi FPT AI, Google Cloud TTS hay API TTS nào.** Locale: thử `Locale("vi", "VN")` trước, fallback `Locale("vi")`, cuối cùng `Locale.getDefault()` — khi đó câu tiền có thể bị đọc bằng giọng tiếng Anh/mặc định. **Tốc độ đọc hard-code `setSpeechRate(1.02f)`, pitch `1.0f`, volume `1.0f`** trong `onInit()` — **không có cấu hình cho người dùng chỉnh**. Audio attributes: `USAGE_ASSISTANCE_SONIFICATION` + `CONTENT_TYPE_SPEECH`. **Hàng đợi — điểm yếu lớn nhất:** `speakText()` dùng **`TextToSpeech.QUEUE_FLUSH`** — giao dịch mới **cắt ngang câu đang đọc dở**, không xếp hàng. Chỉ có **một slot chờ duy nhất** `pendingSpeech: String?` cho giai đoạn TTS chưa init xong — hai giao dịch đến trước khi engine sẵn sàng thì câu sau ghi đè câu trước. `utteranceId = "tts-${System.currentTimeMillis()}"` có thể trùng nếu hai lần gọi cùng mili-giây. Không đăng ký `UtteranceProgressListener` nên không biết câu nào đã đọc xong/thất bại. `speakCreditPayment(amount, bankLabel)` chỉ `trim()` tên ngân hàng rồi ghép chuỗi — tên ngân hàng đi thẳng vào câu TTS mà không sanitize.

**Định dạng hiển thị** (`Phase0AmountFormatter.kt`): `formatCredit(amountMinor: String, currency: String, scale: Int)` chèn dấu thập phân và **nhóm hàng nghìn bằng dấu phẩy** (`,`), trả về dạng `"+1,234.56 VND"`. Chuỗi không phải toàn chữ số → trả `"+0 <currency>"` (fail-soft, che giấu lỗi parse ở tầng trên).

**Receiver / POS / FCM — chưa kiểm chứng được trong lượt này** (bị chặn 429 trước khi đọc `receiver/ReceiverCoordinator.kt`, `ReceiverTtsPlayer.kt`, `QuietHoursScheduler.kt`, `PosCoordinator.kt`, `Phase0OverlayController.kt`, `Phase0MessagingService.kt`, `AndroidManifest.xml` và toàn bộ test liên quan). Do đó không kết luận được: payload FCM parse/validate ra sao, banner nổi hiển thị gì, chống trùng ở phía nhận, quiet hours theo ngày/qua đêm, overlay dùng quyền gì, FCM là data hay notification message, xử lý khi app bị kill/khóa màn hình/Doze ra sao. Tài liệu (`PRODUCT.md`, `PROJECT_PLAN.md`) mô tả Receiver đọc TTS + Inbox + Quiet Hours linh hoạt theo từng ngày Thứ 2 → Chủ nhật, POS overlay 2 tầng + System Notification fallback — nhưng đó là mô tả tài liệu, **chưa đối chiếu được với code**.

## 4. Đồng bộ và bảo mật

**Pairing — những gì đã xác minh được:**
- `OtpPairingGate` (theo code sender đã đọc): sinh OTP pairing 6 chữ số bằng `SecureRandom`, lưu **hash SHA-256** (`otp_hash`) + hạn (`otp_expires_at`), TTL **10 phút** (mặc định `ttlMs = 10*60*1000`), verify bằng `MessageDigest.isEqual` (constant-time), có `clearOtp()` thu hồi.
- Theo `PROJECT_PLAN.md` §3.3: Pairing Code 1 lần, thời hạn ngắn; Receiver/POS nhập mã + tên máy + role → `pending` → Sender duyệt → backend cấp credential theo scope thiết bị; có màn hình revoke tức thì. Bootstrap chủ sở hữu bằng `OWNER_ADMIN_SECRET` (Wrangler secret, không dùng TOFU); lần cài Sender đầu tiên đổi secret lấy Owner Device Credential lưu trong Android Keystore (theo tài liệu — **chưa đối chiếu được với code** vì `CryptoHelper`/`NtfyPairingManager` chưa đọc được trong lượt này).
- Đồng bộ chính trong code hiện tại đi qua **ntfy** (relay pub/sub công khai `https://ntfy.sh` mặc định, không cần server riêng): Sender POST bản mã lên topic, Receiver giữ stream dài để nhận. Payload giao dịch được mã hóa AES trước khi publish (theo code sender đã đọc); **nhưng title ntfy để plaintext ngân hàng + số tiền** (xem mục 2).

**Lưu trữ — những gì đã xác minh được:**
- SQLite thuần (`SQLiteOpenHelper`), **không dùng Room**; bảng `raw_notifications` lưu **nguyên văn** title/text/bigText của thông báo hợp lệ (chỉ thông báo bị OtpGate chặn mới không lưu). `outbox` có ràng buộc `direction='credit'`, `amount_minor > 0`, `dedupeKey UNIQUE`, trạng thái `PENDING/SENT/FAILED` + `retry_count`/`nextAttemptAt`. `deviceId` mặc định dạng `pos-<model>-<uuid6>`.
- **Token/secret lưu plaintext:** `AppConfigStore.kt` dùng SharedPreferences thường (`MODE_PRIVATE`), không `EncryptedSharedPreferences`: `telegramBotToken`, `workerToken`, `webhookSecret`, `ntfyAesKey` đều lưu trần. Bot token còn nằm trong URL Telegram (`WorkerTelegramClient.kt:156`).
- Chi tiết sâu hơn (nội dung `CryptoHelper.kt`, `NtfyPairingManager.kt`, `BridgeDatabaseHelper.kt`, `ModeController.kt`, `BootRecoveryReceiver.kt`, schema đầy đủ các bảng, telemetry) **chưa kiểm chứng được trong lượt này** — cần một lượt đọc riêng sau khi hết rate-limit, không đoán ở đây. Chỉ ghi nhận từ tài liệu: `ModeController` + `modeGeneration` đảm bảo exclusive mode; `SECURITY.md` ghi Zero OTP, credit-only, allowlist fail-closed, sanitized ingestion (parameterized binding, escape HTML cho Telegram, sanitize CSV chống formula injection); ngoài phạm vi MVP: không E2EE, không debit.

**Mâu thuẫn tài liệu đáng chú ý (từ phần docs đã đọc):**
- Telegram gửi từ Sender hay Worker? README vẽ Sender → Telegram trực tiếp; PROJECT_PLAN vẽ Worker → Telegram. Code xác nhận cả hai đường đều tồn tại.
- Đánh số FR của OTP Gate: `SECURITY.md` ghi FR-02, `PROJECT_PLAN.md` §3.1 gán FR-01/FR-02 cho vòng đời Mode, OTP Gate nằm trong FR-03 → FR-07. Một trong hai bên đánh số sai.
- Quiet Hours: `PRODUCT.md` nói cố định "không đọc TTS từ 23:00 đến 07:00"; `PROJECT_PLAN.md` §3.4 nói lịch linh hoạt nhiều khung giờ riêng cho từng ngày Thứ 2 → Chủ nhật trên Receiver & POS.
- Ngưỡng RAM POS: `PRODUCT.md` chốt cứng "PSS < 35 MB ổn định qua 72 giờ"; `PROJECT_PLAN.md` §4 lại để ngưỡng ở trạng thái `[TO VALIDATE]`.
- "Bảo mật tuyệt đối / chặn 100% OTP" trong README là ngôn ngữ marketing; `SECURITY.md` và PLAN mô tả thực tế khiêm tốn hơn (pattern matching + fail-closed).

## 5. Tests, lint, CI, release

**Test app đã xác nhận có** (theo cây thư mục + phần sender đã đọc):
- `Phase0AmountFormatterTest.kt`, `Phase0PayloadParserTest.kt`, `Phase0SyncCoordinatorTest.kt`, `UiTransactionFilterTest.kt` (gốc `app/src/test/java/com/bridgenotibank/app/`).
- `audio/VietnameseCurrencySpellerTest.kt`, `crypto/CryptoHelperTest.kt`, `inbox/InboxRepositoryTest.kt`, `mode/ModeControllerTest.kt`, `pos/PosCoordinatorTest.kt`, `receiver/QuietHoursSchedulerTest.kt`, `receiver/ReceiverCoordinatorTest.kt`, `rule/RuleEngineTest.kt`, `sender/AllowlistGateTest.kt`, `sender/BankNotificationParserTest.kt`, `sender/OtpGateTest.kt`, `sender/OtpPairingGateTest.kt`, `storage/BridgeDatabaseHelperTest.kt`, `sync/NtfyClientTest.kt`.
- Nội dung test sender đã đọc kỹ và **khá tốt**: `BankNotificationParserTest.kt` (VCB/MB/TCB/MoMo, chặn debit, custom regex); `OtpGateTest.kt` (rỗng, OTP Việt/Anh, login, đổi mật khẩu/PIN, cho qua 5 mẫu giao dịch thật); `OtpPairingGateTest.kt` (6 chữ số, đúng/sai, hết TTL 10 phút, `clearOtp`, chưa generate); `AllowlistGateTest.kt` (chỉ test `InMemoryAllowlistGate`, **không test `DatabaseAllowlistGate`** — tức không test đường chạy thật); `RuleEngineTest.kt` (TPBank dấu phẩy/chấm, VCB memo + Python named group, BIDV, sai package, rule disabled, thứ tự rule, `parseAmountMinor` scale 0/2/âm/0).
- **Chưa có test (theo các file đã đọc):** `BankNotificationListenerService` (toàn bộ pipeline: thứ tự allowlist → OtpGate → parse → 3 kênh gửi; duplicate notification); `OutboxRepository` (dedupe `CONFLICT_IGNORE`, `getPending`, `markFailed`); `OutboxWorker` (backoff 30s→2h, phân biệt 4xx/5xx); `Phase0*` (parse Variant A/B, sync phân trang, cutoff 5 phút, ack); `AppConfigStore/Phase0ConfigStore`; parser: số dư đứng trước số tiền, `(+)150.000`, số tiền `< 1.000`, `OtpGate` với mã số trần không từ khóa. Nội dung các file test khác (audio, crypto, receiver, POS, storage, sync) **chưa đọc được do 429**.

**CI / lint / release — chưa kiểm chứng file workflow.** File `.github/workflows/phase0-ci.yml` **chưa đọc được do 429**. Những gì chỉ biết qua README (chưa đối chiếu workflow): badge "Phase 0 CI & Release"; release tự động sau mỗi commit tại tag **`ci-latest`**; các lệnh tương ứng — `./gradlew :app:testDebugUnitTest` (JUnit + Robolectric), `./gradlew :app:lintDebug` (mục tiêu 0 lỗi), `./gradlew :app:assembleDebug :app:assembleRelease`, phía Worker `npm run check` + `npm test` (Node Test Runner); APK release cài qua `adb install -r -d -i "com.android.vending" bridgenotibank-phase0-release.apk`. **Cần đọc lại file workflow khi hết rate-limit để xác nhận.**

**Backend Worker/D1 — chưa kiểm chứng code.** Chỉ biết qua cây thư mục: `backend/worker/src/` có `worker.js`, `telegram.js`, `archive.js`; migrations `0001_initial_schema.sql`, `0002_telegram_and_archive.sql`; `backend/phase0-worker/` có `worker.js`, migration `0001_phase0.sql`, README riêng; mỗi bên có `package.json`, `wrangler.toml`, `test/` (`d1-adapter.js` + test). Theo tài liệu: Worker nhận HTTPS idempotent, D1 `serverSequence` tăng đơn điệu, archive tháng (state machine `PREPARED → UPLOADING → VERIFYING → VERIFIED → CLEANUP_PENDING → CLEANED`, verify hash/count/totals qua Telegram rồi sau grace period 24 giờ mới xóa), ADR-0003 `[PROPOSED → PHASE 3]` (D1 vs Durable Objects SQLite vẫn mở, chốt bằng benchmark ở Gate 3). **Code Worker/D1 chưa đọc được trong lượt này nên không xác nhận được auth, rate limit, hay race condition nào.**

## 6. So sánh với NotiTingting MVP spec v1.1 và starter code v3

Nhắc lại mốc so sánh: spec v1.1 (28/11/2026) khóa **chỉ Vietcombank, một luồng duy nhất** (tiền vào → bóc tách → đọc TTS máy chính → gửi qua FCM → đọc TTS máy phụ), **không Cloudflare, không server riêng, không domain**; relay là Máy A → Firebase Cloud Functions → FCM → Máy B (vì không được nhúng server key vào app); mẫu câu bắt buộc "Ting ting! Đã nhận một trăm năm mươi nghìn đồng."; tốc độ đọc mặc định 1.0 (nghe thử 0.9/1.0/1.1 rồi chốt); 4 nhóm quyền Android; chống trùng 24 giờ, hết hạn 10 phút; checklist 10 ca nghiệm thu 10/10. Starter code v3: parser nhận cả `"(+)150.000 VND"`, đọc số theo nhóm 3 chữ số (không crash từ 1.000 tỷ trở lên, đã kiểm chứng 34 số), Transport đổi FCM/Local bằng một dòng `AppConfig.kt`, google-services plugin tắt mặc định, Local HTTP server tự khởi động, có Gradle wrapper.

**Repo này đã hơn spec/starter ở đâu:**
- **Phạm vi ngân hàng:** 20 app (VCB, MB, TCB, MoMo, ACB, BIDV…) + custom regex theo từng app + RuleEngine, so với spec chỉ Vietcombank.
- **Kiến trúc 3 chế độ:** Sender/Receiver/POS exclusive trong 1 APK, kèm POS Bento Grid, overlay/bubble, quiet hours — spec chỉ có 2 máy A/B.
- **Đồng bộ đa đường:** Cloudflare Worker + D1 (sequence đơn điệu, replay theo cursor) + FCM + Telegram + ntfy P2P mã hóa + webhook — spec chỉ có 1 đường (FCM qua Cloud Functions, hoặc Local HTTP).
- **Bảo mật có cấu trúc:** OtpGate fail-closed + allowlist + RuleEngine + OTP pairing (hash SHA-256, TTL 10 phút) + `device_auth` — spec chỉ yêu cầu chặn OTP/tiền ra ở mức rule.
- **Vận hành:** Outbox/retry/backoff (dù chưa nối), Inbox + tìm kiếm, CSV export, daily report, CI + release `ci-latest` tự động, test unit cho parser/OTP/rule (spec chỉ có checklist tay 10 ca).
- **Âm thanh:** TingTing PCM tổng hợp 2 nốt A5→D6 (0,42s) + TTS — spec chỉ yêu cầu câu đọc + tốc độ.

**Repo này kém/hở hơn spec/starter ở đâu:**
- **FCM chưa được kiểm chứng (ADR-0002 `[TO VALIDATE]`):** payload A vs B chưa chốt, chưa đo trên POS thật. Spec v1.1 coi FCM là đường chính đã chốt.
- **Luồng gửi thật bỏ qua Outbox:** listener gửi trực tiếp 3 kênh, fire-and-forget; dedupe/retry/backoff chỉ tồn tại ở lớp `Outbox*` không được gọi. Theo checklist 10 ca của spec (trùng tin, mất mạng ở máy A, máy phụ offline, 2 giao dịch liên tiếp) thì repo **yếu hơn starter code v3 ở đúng các ca này** — starter có Transport + dedup + queue theo thiết kế, repo thì không nối vào luồng thật.
- **TTS mất câu khi dồn dập:** `QUEUE_FLUSH` + 1 slot `pendingSpeech` (mục 3) vi phạm yêu cầu "đọc đủ 2 câu theo đúng thứ tự, không gộp, không nuốt câu" của spec (ca test số 10). Starter code dùng hàng đợi.
- **Đọc số cắt lặng lẽ ≥ 1 triệu tỷ** (mục 3); starter v3 đọc đúng với mọi giá trị `Long`. Ngược lại, parser `(+)` của repo hoạt động nhờ `find()` may mắn, còn starter v3 có pattern tường minh cho `(+)` — rõ ràng hơn.
- **OtpGate yếu hơn yêu cầu spec:** chỉ bắt từ khóa, không bắt dãy 4–6 chữ số đứng riêng; spec yêu cầu chặn mọi OTP (ca test số 4: "không đọc bất kỳ chữ số nào của OTP").
- **Phức tạp hơn nhiều:** MainActivity 3.357 dòng, 3 đường gửi song song, 2 backend worker, Telegram + ntfy + FCM + webhook — diện tích lỗi và diện tích bảo mật lớn hơn hẳn MVP. Tài liệu và code lệch nhau ở nhiều chỗ (Telegram gửi từ đâu, Quiet Hours, ngưỡng RAM, FR numbering).

**Phần nào của starter code v3 còn hữu ích:**
- **Transport đổi FCM/Local bằng một dòng `AppConfig.kt`:** repo không có một interface Transport duy nhất — FCM, ntfy, Worker, Telegram, webhook là các đường riêng lẻ. Tư tưởng "một chỗ đổi đường truyền, parser/TTS/payload không đổi" vẫn đáng lấy để dọn lại luồng gửi của repo.
- **Hàm đọc số theo nhóm 3 chữ số không giới hạn:** sửa được lỗi cắt lặng lẽ ≥ 1 triệu tỷ của `VietnameseCurrencySpeller` (chỉ cần mở rộng mảng `UNITS` + bỏ điều kiện dừng, hoặc lấy logic v3).
- **Pattern `(+)` tường minh** cho parser và test cho số dư đứng trước số tiền, số tiền `< 1.000` — những ca test mà `BankNotificationParserTest` hiện chưa cover.
- **Hàng đợi TTS (QUEUE_ADD) + tốc độ đọc cấu hình được:** khắc phục đúng 2 điểm yếu ở mục 3; tốc độ 1.0/0.9/1.1 mà Gao06 đang nghe thử có thể đưa thẳng vào `AppTtsPlayer` (hiện hard-code 1.02f).
- **Nguyên tắc "sync được ngay khi chưa có google-services.json"** (plugin tắt mặc định) và Local server tự khởi động — hữu ích nếu repo vẫn muốn giữ chế độ Local/ntfy chạy được mà không cần Firebase.

**Phần nào của starter code v3 đã lỗi thời so với repo:**
- **FCM qua Firebase Cloud Functions:** repo dùng Cloudflare Worker + D1 + FCM (Phase0) và ntfy làm đường chính — không dùng Firebase Cloud Functions. Phần `functions/` của starter không còn khớp kiến trúc thật.
- **Vietcombank-only:** parser 20 ngân hàng + custom regex của repo đã vượt xa; giữ starter ở phạm vi 1 ngân hàng chỉ còn ý nghĩa làm bản rút gọn tham khảo.
- **Local HTTP server trong app:** repo đã có ntfy P2P mã hóa làm đường không-server; Local HTTP của starter chỉ còn giá trị khi hai máy cùng Wi-Fi và không muốn qua ntfy.sh.
- **Phạm vi MVP 1 luồng:** repo đã là sản phẩm nhiều tính năng (POS, webhook, quiet hours, archive); starter v3 chỉ còn dùng được như khung tham khảo, không phải nền để phát triển tiếp repo này.

## 7. Top 5 vấn đề / rủi ro quan trọng nhất

**1. Sender gửi trực tiếp, bỏ qua Outbox — mất tin và trùng tin (nghiêm trọng nhất).**
`BankNotificationListenerService.kt:116, :233` sinh `eventId` random mỗi lần; `:184-186, :210-212, :250-252` callback lỗi chỉ `Log.w`. Mất mạng lúc gửi là mất tin (không retry); Android re-post notification sẽ thành 2 giao dịch khác nhau (không dedupe ở tầng listener). `OutboxRepository`/`OutboxWorker` tồn tại nhưng không được gọi. Ảnh hưởng trực tiếp checklist 10 ca của spec (ca 5 trùng tin, ca 6 mất mạng, ca 7 máy phụ offline).

**2. TTS `QUEUE_FLUSH` làm mất câu đọc khi giao dịch dồn dập.**
`audio/AppTtsPlayer.kt` (`speakText()` dùng `QUEUE_FLUSH`, một slot `pendingSpeech` duy nhất, `utteranceId` theo mili-giây, không có `UtteranceProgressListener`). Hai giao dịch cách nhau 5 giây (ca test số 10 của spec) có thể chỉ nghe được câu sau. Với app thu ngân, đây là lỗi nghiệp vụ, không chỉ UX.

**3. OtpGate chỉ bắt từ khóa, không bắt mã số trần — vừa lọt OTP vừa chặn oan.**
`sender/OtpGate.kt:14-31, :47-57`. SMS OTP dạng "Mã của bạn là 482913" (không có chữ OTP/xác thực) sẽ lọt qua và bị lưu nguyên văn vào `raw_notifications`. Ngược lại memo chứa từ "mật khẩu" (vd. "thanh toán mật khẩu wifi") sẽ bị chặn oan. Thêm lỗi đánh máy ở `OtpGate.kt:29`: regex `m[oBatch] khóa` (character class vô nghĩa, gần như không bao giờ khớp ý định). Ca test số 4 của spec (OTP không được đọc bất kỳ chữ số nào) chưa được đảm bảo.

**4. Secrets và dữ liệu thô lưu plaintext; metadata lộ qua ntfy title.**
`AppConfigStore.kt` (SharedPreferences thường): `telegramBotToken`, `workerToken`, `webhookSecret`, `ntfyAesKey` lưu trần; bot token còn nằm trong URL Telegram (`WorkerTelegramClient.kt:156`). `raw_notifications` lưu nguyên văn title/text/bigText. Title message ntfy để plaintext `"${bank} +${formattedAmount}"` (`BankNotificationListenerService.kt:240`) trong khi body đã mã hóa — ngân hàng + số tiền vẫn lộ trên server ntfy. Đây là rủi ro lớn nhất về bảo mật dữ liệu tài chính.

**5. Parser lấy số đầu tiên khớp — nguy cơ đọc nhầm số dư thành số tiền; lọc credit dựa vào dấu `+` trần.**
`BankNotificationParser.kt:50-53` (`CREDIT_INDICATORS` chứa `"+"` trần) và `:189-205` (lấy số đầu tiên khớp). Text MB dạng `"GD: +1,250,000 … | So du: 15,200,000"` chỉ đúng vì số tiền đứng trước; ngân hàng nào đặt số dư trước số tiền (hoặc tiền vào không có dấu phân cách nghìn mà số dư có) sẽ đọc nhầm. Test MB hiện không cover trường hợp số dư đứng trước. (Các rủi ro khác đáng ghi nhận thêm: trùng lặp code âm thanh `TingTingAudioPlayer` vs `Phase0AudioPlayer`; `VietnameseCurrencySpeller` cắt lặng lẽ số ≥ 1 triệu tỷ; custom regex không giới hạn độ dài/timeout → nguy cơ ReDoS; retry vô hạn không dead-letter; `AllowlistGate` không được nối vào luồng thật; FCM Phase 0 chưa validate.)

## 8. Năm câu hỏi discuss dành cho Gao06

1. **Đường đồng bộ chính thức là gì — ntfy, Cloudflare Worker + FCM, hay cả hai?** Hiện tại sender gửi trực tiếp Telegram/webhook/ntfy, còn Worker/FCM chỉ nằm ở lớp riêng; ADR-0002 (FCM A vs B) vẫn `[TO VALIDATE]`. Chốt một đường chính thì mới nối Outbox vào được và mới biết cần test gì ở Phase 0.
2. **Có nối Outbox (dedupe + retry + backoff) vào `BankNotificationListenerService` không, hay chấp nhận fire-and-forget?** Đây là quyết định ảnh hưởng trực tiếp checklist 10 ca: trùng tin, mất mạng ở máy A, máy phụ offline quá hạn. Nếu nối, cần thêm TTL/dead-letter và sinh `dedupeKey` thật (hiện chưa có nơi nào sinh).
3. **TTS chốt thế nào: đổi `QUEUE_FLUSH` sang hàng đợi (QUEUE_ADD) và tốc độ đọc bao nhiêu?** `AppTtsPlayer` hiện hard-code 1.02f; Gao06 đang nghe thử 0.9/1.0/1.1. Chốt tốc độ + cơ chế hàng đợi thì ca test số 10 (2 giao dịch liên tiếp) mới đạt được.
4. **Bảo mật: có mã hóa SharedPreferences/Keystore và bỏ lưu `raw_notifications` nguyên văn không?** Hiện token/key lưu trần, dữ liệu thô lưu plaintext, title ntfy lộ metadata. Đây là việc nên làm trước khi đưa app cho người khác dùng, vì liên quan trực tiếp tiền và OTP.
5. **Phạm vi tiếp theo: giữ nguyên 3 mode + 20 ngân hàng + POS + Telegram + webhook, hay cắt về MVP Vietcombank-only theo spec v1.1 để ship trước?** Repo đã đi xa hơn spec rất nhiều nhưng nhiều phần chưa nối vào nhau (Outbox, AllowlistGate, ModeController, FCM Phase 0). Đồng thời: starter code v3 sẽ dùng vào việc gì — hợp nhất phần hay (parser `(+)`, đọc số không giới hạn, Transport một dòng, hàng đợi TTS) vào repo, hay giữ riêng làm bản tham khảo?

## Phụ lục: những gì chưa kiểm chứng — cần một lượt đọc bù sau khi hết rate-limit

- `DESIGN.md`, `GLOSSARY.md`, `docs/PHASE_0_PLAN.md`, 4 ADR, 2 runbook, `.github/workflows/phase0-ci.yml`.
- Code: `receiver/*`, `pos/*`, `Phase0MessagingService.kt`, `AndroidManifest.xml`, `MainActivity.kt` toàn văn, `CryptoHelper.kt`, `NtfyPairingManager.kt`, `NtfyClient.kt`, `BridgeDatabaseHelper.kt`, `ModeController.kt`, `BootRecoveryReceiver.kt`, toàn bộ `backend/worker/*` và `backend/phase0-worker/*`.
- Test: nội dung các file test ngoài nhóm sender (audio, crypto, receiver, POS, storage, sync) và test backend.
- Vì vậy các kết luận về Receiver/POS/FCM, backend Worker/D1, CI thực tế, và bảo mật sâu (pairing/crypto/DB) trong bản này chỉ ở mức tài liệu hoặc chưa kiểm chứng — **không nên dùng làm căn cứ chốt quyết định cho các mảng đó cho tới khi đọc bù xong**.

---
*Review tại commit `a831f7b` (29/11/2026), branch `main`. Đọc qua GitHub MCP; giữa chừng gặp HTTP 429 nên một phần chưa kiểm chứng được như ghi ở đầu bản này.*
