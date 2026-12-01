# Review bổ sung — BridgeNotiBank, phần 3 (đọc từ bản clone local)

- **Repo:** `ngoloc2k4/BridgeNotiBank` (private, Kotlin), nhánh `main`, commit `a831f7b`
- **Ngày review:** 30/11/2026
- **Phạm vi lượt này:** đọc bù các mục phần 2 §5 ghi "vẫn chưa kiểm chứng" — toàn bộ `MainActivity.kt` (3.357 dòng), các file chưa đọc, toàn bộ `res/layout`, 3 script, các file `values/` — và kiểm chứng lại bằng grep toàn cây các kết luận "không có nơi nào gọi X" của phần 2.
- **Phương pháp:** chỉ đọc text (`muse.read`, grep). Không chạy git trong clone, không gradle/npm/build/test, không thực thi file repo, không copy file repo ra ngoài. Bản clone vẫn nằm tại `/tmp/bridgenotibank` để parent xóa sau.
- **Quy mô đã đọc trong lượt 3:** 46 file Kotlin trong `app/src/main`, 18 file test, 15 layout XML, 69 file XML trong `res`, 3 script shell. `MainActivity.kt` đọc đủ 6 đoạn (3.357 dòng).

---

## 1. Những gì nay kiểm chứng được

### 1.1. Các kết luận "không có nơi nào gọi X" của phần 2 — grep toàn cây, tất cả đều đúng

| Kết luận phần 2 | Kết quả grep lượt 3 |
|---|---|
| `RuleEngine` / `ParsedRule` không được gọi ở production | Đúng. Chỉ xuất hiện trong `RuleEngine.kt`, `ParsedRule.kt` và test `RuleEngineTest.kt` (14 test). Không có caller nào trong `app/src/main`. |
| `OutboxRepository.enqueue()` không được gọi | Đúng. `OutboxRepository` chỉ được khởi tạo một lần ở `MainActivity.kt:423`; `enqueue()` có 0 lời gọi; chỉ `countByStatus` được dùng (`MainActivity.kt:2658-2659`) để hiển thị số liệu (luôn bằng 0 — xem §1.3). `dedupeKey` chỉ xuất hiện trong các file Outbox. |
| `ModeController` / `switchTo` không dùng ở production | Đúng. `ModeController` chỉ được khởi tạo trong test. `saveMode`/`loadMode` chỉ được gọi bên trong chính `ModeController` đã chết. Không có implementation production nào của `ModeRuntimeFactory`. |
| `"api/v1"` và `"Phase0"` không xuất hiện trong `MainActivity.kt` | Đúng — 0 kết quả trong `MainActivity.kt`. (Chuỗi `"Phase0"` chỉ xuất hiện trong các file Phase0 riêng: `Phase0MessagingService`, `Phase0WorkerClient`, `Phase0PayloadParser`, `Phase0SyncCoordinator`, `Phase0OverlayController`, `Phase0Models`, `Phase0AmountFormatter`.) |
| `setTingTingEnabled` / `setReceiverTtsEnabled` không được gọi | Đúng. Chỉ xuất hiện trong test và ở phía đọc (read) trong các coordinator; không có lời gọi ghi (write) nào trong production. |
| `AllowlistGate` không được nối vào luồng thật | Đúng. 0 tham chiếu production; listener gọi `dbHelper.isPackageAllowed()` trực tiếp (`BankNotificationListenerService.kt:74-77`, theo phần 1). |
| `OtpPairingGate` chỉ dùng trong test | Đúng. 0 tham chiếu production. |
| `Phase0OverlayController` chỉ dùng trong `Phase0MessagingService` | Đúng. |
| `PosOverlayController` dùng ở `NtfyReceiverService` và `MainActivity` | Đúng. |
| Không dùng WorkManager ngoài `OutboxWorker` | Đúng. |
| `Phase0AmountFormatter` dùng bởi `ReceiverCoordinator` và `PosOverlayController` | Đúng. |
| `NtfyReceiverService` được start từ `MainActivity` (1113, 1127, 3327); `NtfyPairingManager` dùng ở `MainActivity` (3177, 3306) | Đúng. |

### 1.2. Các file Kotlin đọc bù — đã đọc xong

Đã đọc: `ParsedRule.kt`, `Phase0Models.kt`, `Phase0AudioPlayer.kt`, `AppWebhookClient.kt`, `Phase0OverlayController.kt` (251 dòng), `OtpPairingGate.kt`, `OutboxEvent.kt`, `OutboxRepository.kt`, `OutboxWorker.kt`, `AllowlistGate.kt`, `RuleEngine.kt`, `BridgeDatabaseHelper.kt` (294 dòng), `AndroidModeComponentManager.kt`, `ModeContracts.kt`, `ModeController.kt`, `BridgeSchemaMigrations.kt`, `AppConfigStore.kt`, `InboxRepository.kt`, `QuietHoursScheduler.kt`, `QuietHoursInterval.kt`, cùng test `InboxRepositoryTest.kt` (7 test), `RuleEngineTest.kt` (14 test), `QuietHoursSchedulerTest.kt` (7 test).

Phát hiện đáng kể từ các file này:

- **OutboxWorker POST sai đường dẫn.** `sender/OutboxWorker.kt:81` gọi `URL("$workerUrl/event")`, chú thích ở `:56` còn ghi rõ "Gửi 1 event lên /event". Nhưng backend không có route `/event` — `backend/worker/src/worker.js` chỉ có `POST /api/v1/events` (`:77`). Nghĩa là dù có nối OutboxWorker vào listener thì mọi lần gửi cũng nhận 404 rồi retry vô hạn theo backoff (xem §2.3).
- **`BridgeDatabaseHelper` CÓ implement `ModeStateStore`** (`loadMode`/`saveMode`) — xem §2.2, đây là điểm phần 2 ghi sai.
- **Mặc định DB** (`BridgeDatabaseHelper`): `isTingTingEnabled` mặc định `"true"`; `isSenderTtsEnabled` / `isReceiverTtsEnabled` mặc định `"false"`; `isUseAlarmAudio` mặc định `"false"`. Tức Receiver TTS tắt theo mặc định, trong khi UI ghi "Sẵn sàng" (xem §1.4).
- **Bảng `device_auth` có 0 lượt dùng trong code main; bảng `rules` tồn tại trong migration nhưng không có accessor nào.** Hai bảng chết.
- **`InboxRepository`:** `getRecentEvents` không lọc theo người nhận (recipient); `pruneToHistoryLimit` nội suy trực tiếp `recipientId` vào chuỗi SQL (lỗi cần sửa — mức độ nghiêm trọng phụ thuộc nguồn của `recipientId`, chưa xác minh, xem §4); `clearAll` chỉ xóa bảng `inbox`, không xóa cursor hay raw notification; listener đặt `accountMasked` luôn là `"***"`; listener log amount/bank/txId ra logcat.
- **Regex mặc định của parser tồn tại như được tham chiếu.** `BankNotificationParser.kt:97-99`: `DEFAULT_AMOUNT_REGEX = "[+]?\\s*([0-9]{1,3}(?:[.,][0-9]{3})+)\\s*(?:VND|VNĐ|đ|d)?"`, `DEFAULT_MEMO_REGEX`, `DEFAULT_TXID_REGEX`; `testRegexOnSample` ở `:236`. Lưu ý: `DEFAULT_AMOUNT_REGEX` yêu cầu ít nhất một nhóm phân tách nghìn (`[.,][0-9]{3}`) và không có mẫu `"(+)"` tường minh — khớp với nhận xét phần 1.
- **Build** (`app/build.gradle.kts`, root `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`): `versionName "0.1.0-phase0"`, `versionCode 1`, `minSdk 24`, `targetSdk 34`, `compileSdk 34`, release bật minify + shrink; plugin `google-services` chỉ áp dụng khi `google-services.json` tồn tại; dependencies chỉ có `core-ktx`, `work-runtime-ktx`, `firebase-messaging 24.0.0` — không DI/Compose/Room; `appcompat` có trong version catalog nhưng không được dùng; `unitTests.isReturnDefaultValues = true`; AGP 8.4.1, Kotlin 1.9.24.

### 1.3. `MainActivity.kt` — đã đọc đủ 3.357 dòng

- **Mặc định `AppConfigStore`:** `hasSelectedMode` false, `activeMode` POS, `telegramEnabled` true, `tingtingEnabled` true, `ttsEnabled` true, `useAlarmAudio` false, `webhookEnabled` false, ntfy server `https://ntfy.sh`, `ntfyEnabled` true, deviceId dạng `pos-<model>-<uuid6>`. Khớp với layout: mode chooser chọn sẵn POS (`rbSelectPos` checked).
- **Toggle chỉ ghi `AppConfigStore`; mode chỉ lưu SharedPreferences, không bao giờ gọi `dbHelper.saveMode`.** Đây là bằng chứng trực tiếp cho "3 kho cấu hình lệch nhau" (phần 2).
- **Màn RECEIVER hiển thị màn POS.** (Đã nêu ở phần 2; nay xác nhận trong code chuyển màn.)
- **Quiet Hours:** giá trị mặc định theo ngày chỉ tồn tại trong bộ nhớ (T2 23:00→16:00, T3–T6 22:00→07:00, T7 23:00→11:00, CN 22:00→07:00; master bật khi DB rỗng) trong khi logic kiểm tra đọc từ DB. `saveQuietHoursToDb` xóa `currentMode` + POS + RECEIVER rồi chỉ thêm lại `currentMode` + POS — nên lưu ở chế độ SENDER sẽ xóa lịch RECEIVER, lưu ở chế độ POS sẽ ghi trùng 2 dòng POS.
- **Công tắc `swQuietHours` ở màn Receiver được bind nhưng nằm trong khối `visibility="gone"`** (xem §1.4). Editor thật nằm ở Settings.
- **`swVcb` / `swMb` / `swTcb` còn trong layout nhưng bị giấu (0dp, GONE, "Backward compatibility container") và không có listener; `swAppCake` / `swAppViettel` được khai báo trong code nhưng không bind và không có trong layout.**
- **Demo viết dữ liệu giả vào dữ liệu thật:** giao dịch demo ghi vào inbox thật và forward tiếp sang Telegram/webhook nếu đang bật; nút "tạo mẫu" chèn một thông báo thô giả vào bảng `raw_notifications` thật.
- **"Xuất CSV" thực chất là copy vào clipboard**, không tạo file.
- **Telemetry Sender hiển thị số outbox không bao giờ khác 0** (chỉ đọc `countByStatus` của Outbox mà không ai ghi).
- **Màn Settings hiển thị trạng thái TTS từ `AppConfigStore` trong khi Receiver đọc từ DB** — mâu thuẫn mà người dùng nhìn thấy được.
- **`refreshInfoScreen` hard-code "Phiên bản: 1.0.0 (Build 48) • Release Keystore Verified"** — số build trong UI không khớp `versionCode 1` / `versionName 0.1.0-phase0` trong Gradle.
- **Font scale bị ép về 1.0f; `getRelativeTimeSpan` trả "Hôm nay" cho mọi thứ ≥24h tuổi; `renderTransactionsList` inflate mỗi item 3 lần.**
- **Dialog ghép đôi nói một mã dùng cho nhiều máy cùng lúc; dialog thành công ghi "P2P không qua server trung gian" dù lưu lượng đi qua ntfy.sh.**

### 1.4. Toàn bộ `res/layout` (15 file) + `values/` + scripts — đã đọc xong

**`activity_main.xml` — 4.551 dòng, 6 màn + bottom nav:**
- Màn 0 Mode Chooser (`:135`), màn 1 POS (`:386`), màn 2 Sender (`:1049`), màn 3 Receiver (`:1452`), màn Info (`:1628`), màn 4 Settings (`:1909`), màn 5 Demo Lab (`:4169`); bottom nav 3 tab ở cuối file (`:4440`).
- Copy trong UI nhiều lần khẳng định đường Worker — dù đường đó không chạy cho event: card Sender "Tự động đẩy tin nhắn biến động vào Telegram và Cloudflare Worker"; card Receiver "Nhận dữ liệu biến động số dư từ xa qua Cloudflare Worker"; màn Info hard-code "Cloudflare Worker D1: Đang sẵn sàng" và "Telegram Bot: Đã kết nối" làm text mặc định trước khi kiểm tra; màn Receiver ghi "Âm thanh TingTing: Sẵn sàng • Giọng đọc TTS: Sẵn sàng" dù TTS Receiver mặc định tắt trong DB.
- Màn POS có nút bắn test 1 chạm ngay trên màn chính (+50k VCB / +200k MB / +1.5M TCB / ngẫu nhiên) và hộp "pipeline" App Bank → SENDER → Edge → POS đang bị ẩn (`visibility="gone"`).
- Màn Receiver: card giờ yên tĩnh bị ẩn (`visibility="gone"`, chú thích "Ẩn khỏi Lịch Sử để đồng bộ duy nhất về Cài Đặt"); editor thật ở Settings (mục 3) với chip T2–CN, chọn giờ bắt đầu/kết thúc từng ngày, nút "Áp dụng giờ này cho tất cả các ngày", nút "Lưu Toàn Bộ Lịch Im Lặng". Mặc định T2 là 23:00→16:00 — 17 tiếng im lặng, badge ghi "Kéo dài qua đêm đến 16:00 hôm sau (Thứ Ba)".
- Màn Info hard-code "Phiên bản: 1.0.0 (Build 48) • Release Keystore Verified", "Mạng kết nối: Trực tuyến (Online)" làm text mặc định.
- Màn Settings có 6 mục accordion: (1) App ngân hàng & Regex, (2) Âm thanh & TTS, (3) Lịch im lặng, (4) Đồng bộ & Ghép nối, (5) Telegram Bot, (6) Hệ thống/Quyền/Demo Lab. Mục 4 ghi "Ghép đôi 6 số AES-256 P2P, Cloudflare & Máy chủ ERP" — trộn cả 3 đường truyền trong một dòng. Có card cấu hình Worker (URL/token/deviceId, nút "Kiểm Tra Kết Nối Worker"), card Webhook (URL + secret dạng password, nút lưu/test), card Telegram (bot token, target user/group/topic, mẫu tin nhắn tùy chỉnh + xem trước trực tiếp).
- **Bottom nav thật chỉ có 3 tab (Thu Ngân / Lịch Sử / Cài Đặt);** 4 tab theo chế độ trong `strings.xml` (`tab_setup/tab_sender/tab_receiver/tab_pos`) là tàn dư — trong layout chúng là 7 nút ẩn GONE "Compatibility Views (kept hidden to preserve controller references…)".
- **Mẫu "view chết giữ lại vì test/controller" lặp đi lặp lại:** `btnHeaderDemo`/`btnHeaderSettings` 0dp GONE "to preserve controller references"; `btnSelectSender`/`btnSelectReceiver`/`btnSelectPos` + `txtRoleDesc` GONE "to preserve tests"; `swVcb`/`swMb`/`swTcb` GONE "Backward compatibility container".

**3 layout mồ côi — không được inflate ở bất cứ đâu (cả code main lẫn test):**
- `dialog_app_notification_history.xml`, `dialog_custom_regex_config.xml`, `dialog_settings_permissions.xml`. Hai hàm `showCustomRegexDialog` / `showAppNotificationHistoryDialog` đều chuyển hướng sang `dialog_bank_app_detail` thay vì dùng layout riêng của chúng. `dialog_settings_permissions` không có caller nào — UI quyền nằm inline trong `activity_main.xml`.

**Các dialog/item còn lại:**
- `dialog_bank_app_detail.xml`: có ScrollView lồng ScrollView (danh sách lịch sử cao 180dp bên trong); nút "Copy + Prompt AI" copy toàn bộ thông báo ngân hàng thô để dán vào Gemini/Claude/ChatGPT — bề mặt lộ dữ liệu do người dùng tự kích hoạt (xem §3).
- `dialog_sender_pairing.xml`: ghi rõ "1 mã kết nối được nhiều máy cùng lúc" — khớp code OTP dùng chung.
- `dialog_transaction_detail.xml`: hard-code dòng "Đã khớp tự động 100%" dù parser chỉ là heuristic.
- `layout_bank_app_item.xml`: hai nút `btnBankAppConfigRegex` / `btnBankAppHistoryAndAI` được giữ lại dạng 0dp GONE với chú thích "Kept for backward compatibility with existing tests/references".
- `layout_messenger_bubble.xml` / `layout_messenger_chat_window.xml`: chat-head POS (bong bóng 💬 + badge ₫, cửa sổ chat "Vietcombank Thu Ngân", trạng thái hard-code "Trực tuyến • Báo tiền tự động").
- `dialog_chat_popup_preview.xml`, `dialog_installed_apps_picker.xml`, `item_installed_app_picker.xml`, `item_raw_notification_history.xml`, `item_transaction.xml`: đã đọc; mọi id mà code tham chiếu đều tồn tại trong đúng layout của nó (đã đối chiếu; các id "thiếu" khi so với `activity_main.xml` đều thuộc về dialog/item được inflate riêng, không phải lỗi).

**Kiểm tra textSize và emoji trong layout:**
- 240 chỗ dùng cỡ chữ 10–12sp (116×11sp, 105×12sp, 19×10sp) so với chỉ 63×13sp — vi phạm diện rộng mức sàn trong DESIGN.md (phần 2 mới chỉ nêu 1 chỗ subtitle 12sp ở overlay).
- Emoji dùng khắp nơi làm icon (🏪📡📥💬🔔🚀📝🔖🏦🛑⚡🎲🌙☁️✈️…) dù DESIGN.md cấm emoji icon.

**`values/strings.xml` (143 dòng), `colors.xml`, `styles.xml`:**
- Không có secret hard-code trong `strings.xml` (chỉ có gợi ý định dạng mẫu như `712345678:AA...`).
- Nhãn giờ yên tĩnh của Receiver cố định "Giờ Yên Tĩnh Ban Đêm (23:00 - 07:00)" — mâu thuẫn với lịch theo ngày trong Settings.
- Số đếm "Đang bật: 13 app" hard-code trong `activity_main.xml` (`txtBankAppsCount`) — con số thứ tư không khớp với parser (20), DB seed (11), manifest queries (22).
- `colors.xml` ghi chú "High-contrast WCAG AAA" nhưng màu muted `#64748B` trên nền `#030712` chỉ đạt tương phản ~4.6:1 (mức AA, chưa tới AAA 7:1).
- `styles.xml`: theme `Theme.Material.NoActionBar`, nền tối; không có gì bất thường.

**3 script (`scripts/`):**
- `capture_pos_baseline_s01.sh`: thu thập baseline phần cứng/OS/GMS/RAM qua adb, ghi ra `.scratch/bridgenotibank-mvp/reports`.
- `install_phase0.sh`: `adb install -r -d -i "com.android.vending"` — gắn tag installer Play Store cho APK sideload (khiến app trông như cài từ Play; ảnh hưởng Play Protect / cập nhật — cần ý thức khi dùng).
- `run_phase0_matrix.sh`: driver kiểm thử Phase 0 — S04 ép Doze + bắn 5 event, S06 kill process + bắn 1 event, S10 burst 15 event, đọc `/phase0/report`; FCM token truyền bằng tay qua biến môi trường `FCM_TOKEN`. Đây là công cụ chạy test, không phải bằng chứng test đã pass; trong repo không có báo cáo kết quả nào.

### 1.5. Worker — client CÓ gọi, nhưng chỉ 2 việc, không phải event (bổ sung quan trọng, xem §2.1)

- `WorkerTelegramClient.kt` (nằm ở package gốc, không phải `sender/`):
  - `testWorkerConnection` → `GET $workerUrl/api/v1/health` (`:38`), gọi từ nút "Kiểm Tra Kết Nối Worker" (`MainActivity.kt:858`).
  - `saveTelegramConfigToWorker` → `POST $workerUrl/api/v1/telegram/config` (`:78-85`), gửi cả `botToken` trong JSON body; gọi từ nút "Lưu Lên Worker" (`MainActivity.kt:2484`). Nút này lưu local trước, chỉ gọi Worker khi đã cấu hình URL.
  - Gửi Telegram trực tiếp → `POST https://api.telegram.org/bot$token/sendMessage` (`:135`).
- Backend `backend/worker/src/worker.js` CÓ sẵn các route này: `GET /api/v1/health` (`:23`), `GET/POST /api/v1/telegram/config` (`:93`, `:97`), `POST /api/v1/events` (`:77`), `GET /api/v1/sync` (`:83`), `POST /api/v1/ack` (`:88`), cùng pairing/devices/archive. Phase0-worker có `/phase0/trigger`, `/phase0/sync`, `/phase0/ack`, `/phase0/report`.
- **FCM token không bao giờ được đăng ký với server nào:** `Phase0MessagingService.kt:30-36` — `onNewToken` chỉ lưu token vào SharedPreferences `bridgenotibank_phase0` (`"fcm_token"`). Không có code nào gửi token đó lên Worker. Logic Variant A/B (full event / `hintSequence` rồi pull) nằm ở `Phase0PayloadParser.kt` (`:10-39`), `Phase0SyncCoordinator.kt:36`, `Phase0WorkerClient.kt:18,24` — code thật nhưng chỉ chạm tới được qua phase0-worker test harness (script truyền token bằng tay).

---

## 2. Điểm cần sửa trong phần 1 / phần 2

### 2.1. Phần 2: "Worker + FCM không được nối" — cần tinh chỉnh, không sai hẳn

**Sửa thành:** Worker **có** được nối, nhưng chỉ cho 2 việc không liên quan luồng event: kiểm tra kết nối (`GET /api/v1/health`) và đồng bộ cấu hình Telegram (`POST /api/v1/telegram/config`). Backend có sẵn cả hai route. Phần **không** nối vẫn đúng như phần 2: không client nào gọi `POST /api/v1/events`, FCM token không đăng ký, `OutboxWorker` không được kích hoạt. Câu chính xác: *"Worker được nối cho health-check + cấu hình Telegram, nhưng luồng event chính không qua Worker."* Hệ quả thực tế không đổi: người dùng tưởng dữ liệu qua Worker/D1 (có lưu trữ, replay, xác thực thiết bị) nhưng event thật chạy bằng ntfy + Telegram trực tiếp, không có lớp nào trong số đó.

### 2.2. Phần 2: "không có implementation của ModeStateStore" — SAI, sửa lại

`BridgeDatabaseHelper` **CÓ** implement `ModeStateStore` (`loadMode`/`saveMode`). Điểm đúng còn lại: `saveMode`/`loadMode` chỉ được gọi bên trong `ModeController` đã chết, và không có implementation production nào của `ModeRuntimeFactory`. Sửa thành: *"có implementation ModeStateStore nhưng không ai gọi; ModeController vẫn là dead code."*

### 2.3. Phần 1: "OutboxWorker POST `$workerUrl/event`" — nay xác nhận thêm lỗi sai đường dẫn

Không chỉ "chưa nối": backend **không có route `/event`** (chỉ `/api/v1/events`), nên dù có nối `OutboxWorker` vào listener đúng như code hiện tại thì mọi POST cũng trả 404 và retry vô hạn theo backoff. Sửa URL thành `/api/v1/events` là điều kiện tiên quyết trước khi bàn chuyện nối Outbox.

### 2.4. Phần 2: "FCM token never registered" — giữ nguyên, bổ sung bằng chứng

`onNewToken` chỉ lưu local (`Phase0MessagingService.kt:30-36`); script `run_phase0_matrix.sh` phải truyền `FCM_TOKEN` bằng tay qua biến môi trường. Khẳng định này nay có dẫn chứng dòng code.

### 2.5. Phần 1/2 về Quiet Hours — bổ sung 3 chi tiết

- Card giờ yên tĩnh ở màn Receiver bị ẩn hoàn toàn (`visibility="gone"`), editor thật nằm ở Settings mục 3 với chip T2–CN.
- Mặc định T2 là 23:00→16:00 (17 tiếng im lặng, qua đêm tới 16:00 hôm sau) — dài bất thường so với nhãn "23:00 - 07:00" trong `strings.xml`.
- `saveQuietHoursToDb` xóa nhầm lịch RECEIVER khi lưu ở chế độ SENDER, ghi trùng POS khi lưu ở chế độ POS.

### 2.6. Phần 2 về vi phạm DESIGN.md (text nhỏ, emoji) — mức độ lớn hơn nhiều

Không chỉ 1 chỗ subtitle 12sp ở overlay: **240 chỗ 10–12sp trong toàn bộ layout** và emoji dùng làm icon ở khắp các màn/dialog. DESIGN.md (theo phần 2: cấm text < 12px, cấm emoji icon) bị vi phạm trên diện rộng, không phải trường hợp lẻ.

### 2.7. Phần 1: "export CSV" — nói rõ hơn

Nút "Sao Chép Báo Cáo CSV" (`btnExportHistoryCsv`) chỉ copy chuỗi CSV vào clipboard, không tạo file. Người dùng không có file để lưu/chia sẻ.

### 2.8. Phần 1/2: "3 kho cấu hình lệch nhau" — bổ sung bằng chứng phía UI

- Màn Info hard-code "Cloudflare Worker D1: Đang sẵn sàng", "Telegram Bot: Đã kết nối", "Mạng kết nối: Trực tuyến (Online)" làm text mặc định trước khi kiểm tra.
- Màn Receiver ghi "Âm thanh TingTing: Sẵn sàng • Giọng đọc TTS: Sẵn sàng" trong khi TTS Receiver mặc định tắt trong DB.
- Số lượng app bật hiển thị 3 con số khác nhau tùy chỗ đếm: parser 20, DB seed 11, manifest queries 22, UI hard-code "Đang bật: 13 app".

### 2.9. Phần 2: "Phase0-worker là test harness" — bổ sung

3 script shell là bộ driver kiểm thử Phase 0 đầy đủ (S01 baseline, S04 Doze, S06 kill, S10 burst 15), nhưng trong repo **không có báo cáo kết quả chạy nào**; bảng "PASS" trong `PARALLEL_CUTOVER_CHECKLIST` vẫn không có tick/ngày/bằng chứng như phần 2 đã lưu ý — nay khẳng định thêm: không có file report nào trong repo để đối chiếu.

---

## 3. Top 5 rủi ro — có thay đổi không

**Thứ tự không đổi, nhưng nội dung 4/5 mục nặng thêm; có 1 lỗi mới chen vào top 5.**

1. **Đường "chính thức" Worker + FCM không chạy cho event; hệ thống thật chạy bằng ntfy.sh + Telegram trực tiếp.** *(Giữ #1, tinh chỉnh.)* Worker chỉ được nối cho health-check và cấu hình Telegram; event không qua `/api/v1/events`, FCM token không đăng ký. Toàn bộ UI/docs quảng cáo Worker/D1 trong khi event thật không có lưu trữ, replay hay xác thực thiết bị nào của Worker. **Mới:** `OutboxWorker` còn sai đường dẫn (`/event` thay vì `/api/v1/events`) — nếu "nối Outbox" mà không sửa URL thì sẽ 404 + retry vô hạn.
2. **Ba kho cấu hình lệch nhau + `ModeController` chết; mode không được enforce.** *(Giữ #2, nặng thêm.)* Nay có bằng chứng UI trực tiếp: toggle Settings ghi `AppConfigStore`, Receiver đọc DB; mode chỉ lưu SharedPreferences, không qua `dbHelper.saveMode`; công tắc giờ yên tĩnh ở Receiver bị ẩn; `saveQuietHoursToDb` xóa nhầm lịch RECEIVER / ghi trùng POS; `BootRecoveryReceiver` rỗng nên Receiver/POS không tự hồi phục sau reboot (phần 2). Sửa một phần: `ModeStateStore` có implementation trong `BridgeDatabaseHelper` nhưng không ai gọi (xem §2.2).
3. **Sender fire-and-forget, bypass Outbox.** *(Giữ #3, nặng thêm.)* Không chỉ chưa nối: ngay cả khi nối, `OutboxWorker` sẽ 404 vì sai endpoint (§2.3). Cần sửa URL + nối `enqueue()` + dedupeKey thật + TTL/dead-letter trước khi Outbox có ý nghĩa.
4. **Secret plaintext + pairing yếu + lộ metadata.** *(Giữ #4, bổ sung 3 bề mặt mới.)* Ngoài các điểm phần 1/2: (a) nút "Lưu Lên Worker" gửi bot token Telegram lên Worker — đúng thiết kế (Worker cần token để gửi Telegram) nhưng nghĩa là token rời khỏi máy tới server thứ ba, cần được nêu rõ cho người dùng; (b) dialog chi tiết app khuyến khích copy thông báo ngân hàng thô (số tài khoản, số tiền, nội dung) sang Gemini/Claude/ChatGPT; (c) listener log amount/bank/txId ra logcat; (d) dữ liệu demo ghi lẫn vào inbox và raw notification thật, gây nhiễu dữ liệu thật.
5. **TTS/parser lệch docs và dễ đọc sai số tiền.** *(Giữ #5, bổ sung.)* Receiver TTS mặc định tắt nhưng UI ghi "Sẵn sàng"; nhãn "Đã khớp tự động 100%" trong dialog chi tiết gây hiểu lầm dù parser là heuristic; `DEFAULT_AMOUNT_REGEX` yêu cầu nhóm phân tách nghìn; **mới:** `pruneToHistoryLimit` nội suy `recipientId` trực tiếp vào SQL — cần tham số hóa (mức độ nghiêm trọng chưa kết luận vì chưa xác minh nguồn `recipientId`, xem §4).

**Ngoài top 5, đáng chú ý:** lượng lớn code/layout chết được giữ lại "vì test" (3 layout mồ côi, hàng chục view GONE 0dp, 2 bảng DB không dùng, `RuleEngine`/`ParsedRule`/`AllowlistGate`/`OtpPairingGate` không có caller production) — làm tăng diện tích bảo trì và nguy cơ hiểu nhầm khi dev mới đọc code; và `install_phase0.sh` gắn tag installer Play Store cho APK sideload.

---

## 4. Phần nào vẫn chưa kiểm chứng được

- **Không chạy build/test** (giới hạn của lượt review: cấm gradle/npm/build/test) nên chưa biết project có biên dịch và pass test ở commit `a831f7b` hay không. Lưu ý: `unitTests.isReturnDefaultValues = true` trong `app/build.gradle.kts` khiến test chạm Android framework trả về giá trị mặc định — kết quả test cần đọc kèm lưu ý này.
- **Chưa chạy app trên máy thật/emulator** nên mọi hành vi runtime (TTS đọc, overlay/chat-head, nhận tin ntfy, enforce giờ yên tĩnh, FCM nhận message) chỉ suy từ code, chưa quan sát thực tế.
- **Chưa đọc `res/drawable`, `res/mipmap`, `res/xml`** — chỉ biết tên file; chưa xác minh các drawable có vi phạm DESIGN.md (gradient text, nested card) hay không.
- **`AndroidManifest.xml` chưa đối chiếu đầy đủ trong lượt 3** (số lượng `queries` 22 lấy từ phần 2); chưa kiểm tra khai báo permission/service/receiver có khớp code hay không.
- **Backend chưa đọc logic sâu trong lượt 3** — chỉ đối chiếu routing `worker.js` (đủ để kết luận về endpoint); logic D1 trong `telegram.js` / `archive.js` và migration 0001/0002 chưa đọc lại.
- **Docs chưa đọc lại trong lượt 3** (`DESIGN.md`, `GLOSSARY.md`, ADRs, runbooks, `PARALLEL_CUTOVER_CHECKLIST`) — các trích dẫn về docs trong bản này lấy từ phần 1/2.
- **Chưa đọc hết nội dung từng test** — chỉ mở `InboxRepositoryTest` (7 test), `RuleEngineTest` (14 test), `QuietHoursSchedulerTest` (7 test); các test khác mới chỉ biết tên file.
- **Chưa xác minh nguồn của `recipientId`** trong `pruneToHistoryLimit` nên chưa kết luận mức độ nghiêm trọng của lỗi nội suy SQL (chỉ khẳng định mẫu code là sai và cần tham số hóa).
- **Chưa kiểm chứng số liệu RAM/POS trên phần cứng thật** — các ngưỡng trong docs (PSS < 35 MB / 72h) và script baseline S01 vẫn là kế hoạch, không có kết quả đo trong repo.

---

## Phụ lục — phạm vi đọc lượt 3 (để đối chiếu)

- `MainActivity.kt`: 3.357 dòng, đọc đủ.
- File Kotlin đọc bù: `ParsedRule.kt`, `Phase0Models.kt`, `Phase0AudioPlayer.kt`, `AppWebhookClient.kt`, `Phase0OverlayController.kt`, `OtpPairingGate.kt`, `OutboxEvent.kt`, `OutboxRepository.kt`, `OutboxWorker.kt`, `AllowlistGate.kt`, `RuleEngine.kt`, `BridgeDatabaseHelper.kt`, `AndroidModeComponentManager.kt`, `ModeContracts.kt`, `ModeController.kt`, `BridgeSchemaMigrations.kt`, `AppConfigStore.kt`, `InboxRepository.kt`, `QuietHoursScheduler.kt`, `QuietHoursInterval.kt`, `WorkerTelegramClient.kt`, `Phase0MessagingService.kt`, `Phase0PayloadParser.kt`, `Phase0SyncCoordinator.kt`, `Phase0WorkerClient.kt`, `BankNotificationParser.kt` (đối chiếu regex mặc định).
- Layout: toàn bộ 15 file trong `res/layout`, gồm `activity_main.xml` (4.551 dòng, đọc đủ 4 đoạn).
- Values: `strings.xml`, `colors.xml`, `styles.xml`.
- Script: `capture_pos_baseline_s01.sh`, `install_phase0.sh`, `run_phase0_matrix.sh`.
- Backend (chỉ routing): `backend/worker/src/worker.js`, `backend/phase0-worker/src/worker.js`.
- Build: `app/build.gradle.kts`, root `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml`.
