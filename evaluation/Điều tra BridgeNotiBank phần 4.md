# Review BridgeNotiBank — Phần 4: Điều tra sâu thêm (10 góc mới)

- **Repo:** `ngoloc2k4/BridgeNotiBank` (private, Kotlin), nhánh `main`, commit `a831f7b`
- **Ngày:** 01/12/2026
- **Phạm vi:** Chỉ tìm CÁI MỚI so với 3 phần trước (30/11/2026). Đã đọc trước cả 3 bản review để tránh lặp lại. Nội dung 3 phần trước chỉ được nhắc lại khi phần 4 bổ sung, đính chính hoặc kết luận thêm.
- **Phương pháp:** Đọc file text bằng `muse.read` + tìm kiếm text (grep/cat) trên bản clone local tại `/tmp/bridgenotibank` (193 file). **Chỉ đọc, không chạy.**
- **Giới hạn bắt buộc (đã tuân thủ):** Không chạy lệnh git nào trong clone, không chạy gradle/npm/build/test, không thực thi file nào trong repo, không copy file repo ra chỗ khác, không sửa gì trong clone, không xóa clone (parent xóa sau).

## Giới hạn của phần 4 (đọc kỹ trước khi dùng kết quả)

- Không build, không chạy test, không chạy app trên máy thật/emulator — nên **không biết project có compile/pass test ở `a831f7b` hay không**, và mọi hành vi runtime (TTS, overlay, ntfy, quiet hours, FCM) vẫn chỉ là suy luận từ code.
- `unitTests.isReturnDefaultValues = true` trong `app/build.gradle.kts` (đã biết phần 3): các test chạm Android framework có thể trả giá trị mặc định — kết quả test phải đọc với lưu ý này.
- Backend: đã đọc hết `backend/worker/src/worker.js` (836 dòng), `telegram.js`, `archive.js` và `backend/phase0-worker/src/worker.js` (397 dòng). Migration D1 `0001/0002` và `wrangler.toml` chi tiết chưa đọc lại sâu trong phần 4 (chỉ kiểm tra `database_id`).
- `res/drawable`, `res/mipmap` chỉ kiểm tra tên file + nội dung 5 file gradient; các drawable khác chưa soi từng cái. `res/xml` trống (không có file nào).
- Mọi số dòng trích dẫn đều lấy từ bản clone ở commit `a831f7b`; nếu code đã đổi sau đó thì số dòng có thể lệch.

## Tóm tắt điều hành

Phần 4 tìm thêm **41 điểm mới/đính chính** (chưa có trong 3 phần trước), gồm **9 nghiêm trọng, 15 nên sửa, 17 lưu ý/đính chính**. Nặng nhất là 3 lỗi chức năng có thể làm người dùng **tưởng app đang chạy nhưng thực tế không chạy**:

1. **Toggle ngân hàng hiển thị sai** — màn hình danh sách bank hiện TẤT CẢ toggle ở trạng thái BẬT (do biểu thức logic luôn đúng), trong khi NotificationListener chỉ nhận app có trong `allowed_packages`. Người dùng tưởng bank đang được giám sát nhưng thông báo bị bỏ qua trong im lặng.
2. **NtfyReceiverService kẹt cờ `isRunning`** — mở máy Receiver trước khi pairing xong thì service đánh dấu "đang chạy" nhưng không có luồng nghe nào; pairing xong vẫn không nghe cho tới khi restart service.
3. **Worker pairing có race condition thật** — 2 request cùng mã pairing ghi đè nhau (kẻ tấn công chiếm slot), 2 lần poll đồng thời đều nhận được one-time token; mã 6 số sinh bằng `Math.random()`, endpoint public, **không có rate limiting ở bất kỳ đâu trong backend**.

Ngoài ra còn: FCM Variant A hard-code `direction = "credit"` (event debit cũng bị đọc như tiền về); `onNotificationPosted` và `onMessageReceived` không có try/catch ngoài (1 lỗi DB làm mất event vĩnh viễn, FCM không gửi lại); webhook secret gửi 2 header và cho phép URL `http://`; 3 test tự kiểm tra chính mình thay vì kiểm tra code production; và kết luận thực tế về SQL injection ở `pruneToHistoryLimit` (không khai thác được từ xa, nhưng 1 ký tự `'` trong tên thiết bị làm hỏng toàn bộ pipeline nhận ntfy).

| Mức độ | Số điểm mới | Nội dung chính |
|---|---|---|
| 🔴 Nghiêm trọng | 9 | Toggle bank hiển thị sai (§1); ntfy service kẹt cờ (§2); Worker pairing race + brute-force (§3); watermark race khi ingest (§4); FCM Variant A hard-code credit (§5); listener không try/catch + bỏ qua kết quả persist (§6); FCM handler không try/catch, sync fail là mất event (§7); webhook secret 2 header + http (§8); SQL injection — kết luận thực tế (§9) |
| 🟡 Nên sửa | 15 | `audioPlayed` là cờ giả; parser chấp nhận amount 0; phase0 trigger cho caller chỉ định FCM token; cursor/limit không validate; ACK không giới hạn; revoke trả success ảo; archive races; Telegram/CSV; test tự kiểm tra mình; ntfy publish giữ cache; tên hàm `sendDirectTelegramTest` trong production; clipboard; log dữ liệu tài chính; manifest đối chiếu |
| 🔵 Lưu ý/đính chính | 17 | Không có secret hard-code thật; 0 TODO/FIXME; 0 @Ignore; gradient background không vi phạm DESIGN.md; `Phase0Models` không chết; workflow dọn keystore đúng; res/xml trống; topic lộ trên notification; publish không encode topic; sync tối đa 20 page; + các điểm lẻ khác |

---

## 🔴 NGHIÊM TRỌNG

### 1. (MỚI) Toggle ngân hàng hiển thị sai: mọi bank đều hiện BẬT dù chưa được phép — `MainActivity.kt:1880-1884`, `:1949-1953`, đối chiếu `:2155`, `:1960`

Đây là phát hiện nặng nhất của phần 4.

**Bằng chứng.** Hai chỗ trong `MainActivity.kt` dùng cùng một biểu thức sai:

```kotlin
// MainActivity.kt:1880-1884 — đếm số app "đang bật"
val isEnabled = if (dbHelper.isPackageUserDisabled(app.packageName)) {
    false
} else {
    app.packageName in allowedInDb || !dbHelper.isPackageUserDisabled(app.packageName)
}
```

Trong nhánh `else`, `isPackageUserDisabled` đã chắc chắn là `false`, nên `!isPackageUserDisabled` luôn là `true` — cả biểu thức **luôn đúng với mọi app**. Hệ quả:

- Số đếm "Đang bật: N app" (`updateBankAppsCount(enabledCount)`, `:1887`) luôn bằng tổng số bank app tìm thấy, bất kể allowlist.
- Toggle từng bank (`:1949-1953`, `swToggle.isChecked = isAllowed` với cùng công thức) luôn hiện BẬT cho mọi bank app đã cài, kể cả app chưa từng có trong `allowed_packages` (DB chỉ seed 11 app — đã biết phần 2; parser có 20 app).

Trong khi đó, đường production kiểm tra khác hẳn — `BankNotificationListenerService.kt:75`:

```kotlin
if (!dbHelper.isPackageAllowed(packageName)) return
```

**Mâu thuẫn nội bộ trong cùng một file.** Màn hình chi tiết bank (`MainActivity.kt:2155`) dùng logic ĐÚNG:

```kotlin
val isEnabled = !dbHelper.isPackageUserDisabled(app.packageName) && (app.packageName in dbHelper.getAllowedPackages())
```

Và ngay cả sau khi user bấm toggle, đoạn đếm lại (`:1960`) cũng dùng logic đúng (`&&`). Nghĩa là: ban đầu count hiện bằng tổng số bank app đã cài, user bấm 1 toggle bất kỳ, count tụt xuống con số thật — dù không thay đổi gì khác.

**Ảnh hưởng.** Người dùng cài thêm 1 bank app mới, mở app thấy toggle đang BẬT, yên tâm rằng tiền về sẽ được đọc — nhưng thực tế listener bỏ qua mọi thông báo của bank đó trong im lặng. Đây là lỗi "false sense of security" đối với đúng tính năng cốt lõi của app. **Sửa:** thay `||` bằng `&&` ở cả 2 chỗ (`:1883` và `:1952`), hoặc dùng chung 1 hàm `isBankEnabled(packageName)` cho cả 3 màn hình.

### 2. (MỚI) NtfyReceiverService kẹt cờ `isRunning`: chưa pairing mà mở service thì sau này không bao giờ nghe — `NtfyReceiverService.kt`, hàm `startListening()`

```kotlin
private fun startListening() {
    if (isRunning.compareAndSet(false, true)) {
        ...
        if (channelTopic.isBlank() || aesKeyBase64.isBlank()) {
            Log.w(TAG, "ntfyChannelTopic or ntfyAesKey is blank. Pairing required...")
            updateNotification("Chưa ghép nối: Vui lòng ghép đôi với máy chính.")
            return   // <-- return khi isRunning đã = true, không có luồng nghe nào được tạo
        }
```

`onStartCommand` chỉ gọi `startListening()` khi `!isRunning.get()`. Nên kịch bản sau là thật: user mở máy Receiver trước khi pairing → service chạy, cờ `true`, không nghe gì → user pairing xong → service vẫn không nghe (không có cơ chế retry) → phải force-stop/restart service mới nhận được tiền về. Không có log lỗi nào ngoài 1 dòng warning lúc mở service lần đầu, user không thấy.

**Sửa:** đặt lại `isRunning.set(false)` trước `return`, hoặc tách cờ "đang chạy" khỏi cờ "đã thử khởi động", hoặc retry khi pairing hoàn tất (MainActivity gọi lại `startListening` sau khi pairing thành công).

### 3. (MỚI) Worker pairing: race condition chiếm slot + brute-force mã 6 số, không rate limit — `backend/worker/src/worker.js:220-237`, `:238-280`, `:359-396`

Phần 2 đã nêu pairing code dùng `Math.random()` và endpoint public không rate limit. Phần 4 xác nhận thêm **race condition có thật** bằng cách đọc code:

**a) `handlePairingRequest` (`:238-280`) — 2 request cùng mã ghi đè nhau.** Code SELECT row, kiểm tra `status === "PENDING"` và chưa hết hạn, rồi UPDATE:

```sql
UPDATE pairing_codes SET status='REQUESTED',
  requested_device_id=?, requested_name=?, requested_role=?, requested_at=?
WHERE code=?   -- KHÔNG có AND status='PENDING'
```

Hai request đồng thời với cùng 1 mã đều qua được bước SELECT (cùng thấy PENDING), cả hai đều UPDATE — request sau ghi đè `requested_device_id` của request trước. Chủ máy approve thì `handlePairingApprove` khớp theo `(code, requested_device_id)` — thiết bị đầu tiên không poll được token nữa, thiết bị thứ hai (kẻ tấn công) nhận token. Cửa sổ race nhỏ nhưng với mã 6 số + không rate limit, kẻ tấn công có thể spam request để chiếm slot ngay khi chủ máy vừa sinh mã.

**b) `handlePairingPoll` (`:359-396`) — one-time token phát được 2 lần.** Poll SELECT row (thấy `APPROVED` + token), rồi mới UPDATE `SET status='USED', one_time_token=NULL WHERE code=?` (không có `AND status='APPROVED'`). Hai poll đồng thời đều đọc được token trước khi UPDATE nào chạy — cả hai response đều chứa `deviceToken`. Token "một lần" không còn một lần nữa.

**c) Không rate limiting ở bất kỳ đâu.** Grep toàn bộ `backend/` với `ratelimit|rate_limit|throttl` trả về 0 kết quả; cả 2 `wrangler.toml` cũng không có cấu hình rate limit. Mã 6 số = 1 triệu khả năng, TTL 10 phút, endpoint `/pairing/request` và `/pairing/poll` đều public không auth — brute-force là khả thi về mặt lý thuyết (phần 2 đã nêu; phần 4 xác nhận không có lớp bảo vệ nào khác).

**d) Mã sinh bằng `Math.random()`** (`worker.js:222`: `Math.floor(100000 + Math.random() * 900000)`) — không phải CSPRNG, mã + one-time token lưu plaintext trong D1.

**Sửa:** UPDATE có điều kiện (`WHERE code=? AND status='PENDING'` / `AND status='APPROVED'`, kiểm tra số row bị ảnh hưởng), dùng `crypto.getRandomValues`, thêm rate limit (Cloudflare Rate Limiting hoặc đếm trong D1), cân nhắc khóa mã sau N lần sai.

### 4. (MỚI) Race condition watermark khi ingest: 2 event đồng thời → 1 cái 500 — `backend/worker/src/worker.js:472-495`

`handleIngestEvent` đọc watermark **ngoài** batch rồi mới batch UPDATE + INSERT:

```js
const watermarkRow = await env.DB.prepare(
  "SELECT last_sequence FROM sequence_watermark WHERE name = 'events'").first();
const nextSeq = (watermarkRow ? Number(watermarkRow.last_sequence) : 0) + 1;
await env.DB.batch([
  env.DB.prepare("UPDATE sequence_watermark SET last_sequence = ? ...").bind(nextSeq, nowMs),
  env.DB.prepare("INSERT INTO events (..., server_sequence, ...) VALUES (..., ?, ...)").bind(..., nextSeq, ...)
]);
```

Hai ingest đồng thời đọc cùng `last_sequence`, cùng tính `nextSeq` — batch thứ hai fail UNIQUE constraint trên `server_sequence` → client nhận 500. Nhờ batch nguyên tử nên watermark cũng rollback theo (không bị hổng số), và retry với cùng `eventId` sẽ ingest lại thành công (event chưa được insert nên nhánh idempotency chưa áp dụng; nhánh đó chỉ có tác dụng khi request đầu thực sự đã thành công nhưng client không nhận được response) — nên đây là **lỗi giả dưới tải đồng thời**, không mất dữ liệu. Nhưng Sender hiện không có client nào gọi endpoint này (đã biết phần 2), nên lỗi chỉ bộc lộ khi wiring xong. Ngoài ra ingest `await` cả `dispatchFcmPush` và `dispatchTelegramPush` trước khi trả response (`:505-522`) mà không có timeout cho fetch đi — Telegram/FCM chậm thì ingest chậm theo, client retry, tạo thêm tải.

**Sửa:** cấp sequence bằng 1 câu atom (vd. `UPDATE ... SET last_sequence = last_sequence + 1 RETURNING`, hoặc dùng `AUTOINCREMENT`), hoặc retry trong Worker khi gặp UNIQUE, và đặt timeout cho outbound fetch.

### 5. (MỚI) FCM Variant A hard-code `direction = "credit"`: event debit cũng bị đọc như tiền về — `Phase0PayloadParser.kt:25`

```kotlin
Phase0Event(
    ...
    direction = "credit",   // hard-code, không đọc data["direction"]
    ...
)
```

`parseFcmData` không bao giờ đọc trường `direction` từ FCM data. Trong khi `parseSyncResponse` (cùng file) **có** lọc `direction != "credit"` thì bỏ qua. Không nhất quán: một event debit nếu bị đẩy qua FCM Variant A (do Worker gửi nhầm, hoặc test trigger) sẽ được persist, hiện popup, đọc TTS như một khoản tiền về. Production Worker ingest thì yêu cầu `direction === "credit"` (`worker.js:454`), nên lỗi này chỉ bộc lộ khi phía gửi sai — nhưng đúng ra client phải là lớp phòng thủ thứ hai, nhất là với dữ liệu tiền bạc.

**Sửa:** đọc `data["direction"]` và reject nếu khác `"credit"`, giống như `parseSyncResponse` đã làm.

### 6. (MỚI) `onNotificationPosted` không có try/catch ngoài + bỏ qua kết quả persist — `BankNotificationListenerService.kt:66-131`

**a) Kết quả persist bị bỏ qua (`:130`).**

```kotlin
inboxRepository.persistEvent(inboxEvent)   // trả Boolean, không ai kiểm tra
// ... vẫn chạy tiếp: TTS, Telegram, webhook, ntfy
```

Nếu `persistEvent` trả `false` (DB lỗi, insert trả -1), code vẫn gửi Telegram/ntfy/webhook và đọc TTS — remote có event, inbox local không có. Lịch sử trong app thiếu giao dịch mà Telegram đã báo. Ngược lại, nếu `persistEvent` **throw** `SQLiteException` (DB đầy/khóa), exception thoát khỏi `onNotificationPosted` — không có try/catch nào bao quanh hàm — toàn bộ xử lý dừng: không TTS, không Telegram, không ntfy, event mất hẳn, không retry (Android không gọi lại `onNotificationPosted` cho cùng 1 notification).

**b) Không có try/catch ngoài.** Cả hàm từ kiểm tra allowlist (`:75`), `OtpGate.evaluate`, `insertRawNotification` (chỉ được bọc `runCatching` riêng ở `:95-104` — lỗi insert raw bị nuốt im lặng), `getCustomRegex` (`:107`, `runCatching{...}.getOrNull()` — lỗi DB thì lặng lẽ fallback về regex mặc định), `parseNotification` cho tới các bước forward — không có lớp catch chung nào.

**c) Custom regex chạy trên main thread, nguy cơ ReDoS → ANR.** `onNotificationPosted` chạy trên main thread của service; `BankNotificationParser` biên dịch và chạy regex do user nhập (custom regex, `testRegexOnSample`) mỗi lần có thông báo — không timeout, không giới hạn. Một regex xấu (vd. `(a+)+$` trên memo dài) có thể treo main thread. Phần 1 đã nêu nguy cơ ReDoS chung; phần 4 bổ sung: nó nằm ngay trong đường xử lý notification trên main thread và không có try/catch/timeout nào đỡ.

**Sửa:** bọc toàn bộ `onNotificationPosted` trong try/catch (log + bỏ qua 1 notification lỗi thay vì chết cả chuỗi), kiểm tra kết quả `persistEvent` (persist fail thì vẫn forward nhưng ghi log cảnh báo, hoặc forward sau khi persist thành công), chạy parse regex custom trong background thread với timeout.

### 7. (MỚI) `onMessageReceived` không có try/catch: 1 lỗi sync là mất event vĩnh viễn — `Phase0MessagingService.kt:8-29`, `Phase0SyncCoordinator.kt:40-92`, `Phase0PayloadParser.kt:59-71`

```kotlin
// Phase0MessagingService.kt
override fun onMessageReceived(remoteMessage: RemoteMessage) {
    ...
    coordinator.handleFcmMessage(remoteMessage.data, fcmReceivedAt = fcmReceivedAt)  // không try/catch
}
```

`Phase0SyncCoordinator.handleFcmMessage` / `syncCatchUp` cũng không catch gì. Các điểm có thể throw:

- `transport.syncSince()` → `Phase0WorkerClient.request()` throw khi HTTP lỗi/timeout (chỉ `sendAck` có try/catch, `syncSince` ở `Phase0WorkerClient.kt:17-20` không có).
- `Phase0PayloadParser.parseSyncResponse` dùng `item.getLong("serverSequence")` / `getLong("observedAt")` **không bọc try/catch từng item** — 1 row lỗi trong response làm hỏng cả lần sync.
- `store.persistEvent()` throw `SQLiteException` (DB lỗi) — `Phase0DatabaseHelper.persistEvent` không catch (trả `rowId != -1L` nhưng throw thì thoát ra ngoài).

FCM data message không được gửi lại — exception thoát khỏi `onMessageReceived` nghĩa là event đó mất vĩnh viễn ở máy nhận, không có cơ chế catch-up nào khác chạy sau đó (sync chỉ chạy khi có FCM tới — đã biết phần 2). Đây là đường fail-open ngược với triết lý fail-closed của repo.

**Sửa:** try/catch trong `onMessageReceived` + `syncCatchUp` (log, và lên lịch retry bằng WorkManager hoặc lần FCM sau), bọc từng item trong `parseSyncResponse` bằng try/catch để 1 row hỏng không giết cả batch.

### 8. (MỚI) Webhook secret gửi trong 2 header + cho phép URL `http://` — `AppWebhookClient.kt:44-48`, `:61-62`

```kotlin
if (secret.isNotBlank()) {
    setRequestProperty("X-Webhook-Secret", secret.trim())
    setRequestProperty("Authorization", "Bearer ${secret.trim()}")
}
```

- Cùng 1 secret gửi 2 lần trong 2 header khác nhau. `Authorization: Bearer` mang ngữ nghĩa OAuth token trong khi đây là shared secret; nhiều server/proxy log header `Authorization` theo mặc định — secret xuất hiện 2 chỗ trong log thay vì 1. Chỉ nên gửi 1 header, và header nào thì document rõ cho phía nhận.
- URL chỉ cần bắt đầu bằng `http://` hoặc `https://` (`:44-48`). User nhập URL webhook `http://...` thì secret + toàn bộ dữ liệu giao dịch (bank, amount, memo, txId) đi qua cleartext. Repo không có `networkSecurityConfig` (đã biết phần 2) nên không có lớp chặn nào. **Sửa:** bắt buộc `https://` (trừ khi user bật tường minh "cho phép http nội bộ"), và chỉ gửi secret 1 header.

### 9. (MỚI, kết luận thực tế) SQL injection ở `pruneToHistoryLimit`: không khai thác được từ xa, nhưng 1 ký tự `'` trong tên thiết bị làm hỏng toàn bộ pipeline nhận ntfy

Phần 2 phát hiện `InboxRepository.pruneToHistoryLimit` nội suy `recipientId` trực tiếp vào SQL. Phần 4 truy vết xong `recipientId` và kết luận mức độ thực tế:

**Truy vết nguồn `recipientId`:**

| Nơi gọi | Giá trị `recipientId` | User kiểm soát được? |
|---|---|---|
| `NtfyReceiverService.kt:169` (`handleEncryptedMessage`) | `configStore.deviceId.ifBlank { "RECEIVER-DEVICE" }` | **Có** — deviceId sửa được trong Settings |
| `BankNotificationListenerService.kt:117` | `configStore.deviceId.ifBlank { "LOCAL-DEVICE" }` | **Có** — cùng 1 setting |
| `MainActivity.kt:2800` (demo) | `"POS-01"` | Không (hard-code) |
| `PosCoordinator.kt:54` (prune) | nhận từ event | Gián tiếp qua deviceId |

**Kết luận mức độ:**

- **Không khai thác được từ xa.** `recipientId` không đến từ payload ntfy (payload chỉ có `eventId/bank/amountMinor/memo/txId/sourcePackage` — `NtfyReceiverService.kt:160-166`) và không đến từ Worker/FCM. Kẻ tấn công ngoài mạng không điều khiển được giá trị này, nên không có SQLi từ xa.
- **Nhưng là bug robustness thật, tự kích hoạt được.** User (hoặc ai đó) đặt tên thiết bị chứa dấu nháy đơn, vd. `Máy POS 'của Lan` → câu SQL trong `pruneToHistoryLimit` vỡ → `SQLiteException` → `PosCoordinator.processEvent` gọi prune **không try/catch** → exception lan lên `handleEncryptedMessage`, bị catch chung ở cuối hàm và **log sai thành "Failed to decrypt incoming transaction"** (`NtfyReceiverService.kt:204-205`). Hậu quả dây chuyền: event đã persist nhưng không alert, cursor không advance, `ntfyLastSyncId` không lưu (`:190-191` nằm sau `processEvent`) — và vì log nói "decrypt fail" nên người debug sẽ đi sai hướng hoàn toàn. Mọi event sau đó đều fail ở cùng chỗ (prune chạy mỗi lần có event mới khi inbox > 50) — tức là 1 ký tự trong tên thiết bị có thể làm câm toàn bộ máy Receiver/POS.
- **Các chỗ khác đã sạch.** Mọi query trong `BridgeDatabaseHelper.kt` dùng bind parameter (vd. `isPackageAllowed`, `:112-120`, dùng `?`). `getEvents` tìm kiếm dùng `"%${query.trim()}%"` làm **bind argument** — an toàn khỏi injection, chỉ còn `%`/`_` trong từ khóa đóng vai trò wildcard LIKE (tìm ra nhiều hơn mong muốn, không rò rỉ thêm).
- **Sửa:** parameterise `pruneToHistoryLimit` (dùng `?` như mọi chỗ khác), và sửa log trong catch của `handleEncryptedMessage` để phân biệt lỗi decrypt với lỗi xử lý sau decrypt.

---

## 🟡 NÊN SỬA

### 10. (MỚI) `audioPlayed` là cờ giả: gán `true` mà không xem kết quả phát — `PosCoordinator.kt:73-81`, `ReceiverCoordinator.kt:72-79`

```kotlin
// PosCoordinator.kt:73-81
var audioPlayed = false
if (dbHelper.isTingTingEnabled(AppMode.POS)) {
    audioPlayer.playForMode(...)   // giá trị trả về bị bỏ qua
    audioPlayed = true             // luôn true nếu setting bật
}
```

Cờ này chỉ có nghĩa "đã thử phát", không phải "đã phát được". Test `PosCoordinatorTest` assert `alerted.audioPlayed == true` sẽ luôn pass dù `AudioTrack` khởi tạo thất bại, mất audio focus, hay thiết bị không có loa. Đối chiếu tốt: `ReceiverCoordinator.kt:82-93` thì `ttsSpoken = ttsPlayer.speakCredit(...)` — dùng đúng giá trị trả về. Sửa: cho `playForMode` trả Boolean (hoặc bắt exception) và gán cờ theo kết quả thật; nếu không, đổi tên cờ thành `audioAttempted` để khỏi gây hiểu lầm.

### 11. (MỚI) Parser Phase 0 chấp nhận amount `0` — `Phase0PayloadParser.kt:15`

`amountMinor` chỉ cần khớp `DIGITS_REGEX = ^\d+$` — `"0"` qua được. Event `+0 VND` sẽ được persist, hiện popup, đọc TTS. Production Worker ingest yêu cầu `amountMinor > 0` (`worker.js:454`), phase0-worker trigger cũng validate `> 0` — chỉ client parser là lỏng hơn. Sửa: yêu cầu số > 0 khi parse (giống 2 phía kia).

### 12. (MỚI) Phase0 trigger cho phép caller chỉ định FCM token bất kỳ — `backend/phase0-worker/src/worker.js:88`, `:132-133`, `:147-201`

```js
const fcmToken = typeof body.fcmToken === "string" ? body.fcmToken.trim() : "";
...
if (fcmToken) { fcmStatus = await dispatchFcm(env, fcmToken, eventRecord); }
```

Ai có `PHASE0_TEST_TOKEN` (1 secret chung cho mọi máy) đều có thể bắt Worker push FCM tới **bất kỳ device token nào** — Worker thành relay push tùy ý. Trong production worker thì token lấy từ DB (`paired_devices.fcm_token`, `worker.js:621`) nên an toàn hơn. Ngoài ra `dispatchFcm` throw (lỗi mạng) thì `handleTrigger` không catch — response 500 **sau khi event đã insert** (`:115` lấy `last_row_id` rồi mới dispatch) — client retry trigger sẽ tạo event trùng lặp với UUID mới. Đây là test harness, nhưng nếu endpoint này public thì cả 2 đều đáng sửa: chỉ cho phép token đã đăng ký trong DB, và bọc dispatch trong try/catch.

### 13. (MỚI) `/api/v1/sync` không validate cursor/limit — `backend/worker/src/worker.js:526-527`

```js
const cursor = Number(url.searchParams.get("cursor") || "0");
const limit = Math.min(Math.max(Number(url.searchParams.get("limit") || "50"), 1), 100);
```

- Cursor rác (`?cursor=abc`) → `NaN` → `WHERE server_sequence > NaN` trả 0 row, response `cursor: null` (vì `JSON.stringify(NaN)` thành `null`) — client nhận cursor null, lần sync sau có thể lặp lại từ đầu hoặc kẹt.
- Limit rác → `Math.max(NaN, 1)` = `NaN` → `Math.min(NaN, 100)` = `NaN` → `LIMIT NaN` → có thể gây lỗi D1 (500).

Đối chiếu tốt: **phase0-worker validate chặt hơn hẳn** — `handleSync` kiểm tra cursor/limit bằng regex `^\d+$`, `handleAck` giới hạn 1–50 item, validate `deviceId/eventId/ackSentAt` và trả 404 khi eventId không tồn tại. Production worker nên copy cách validate này sang.

### 14. (MỚI) `/api/v1/ack` không giới hạn số lượng, không kiểm tra eventId tồn tại — `backend/worker/src/worker.js:574-600`

```js
const acks = Array.isArray(body) ? body : [body];   // không giới hạn độ dài
...
INSERT OR REPLACE INTO device_acks (...) VALUES (...)  // không kiểm tra eventId có tồn tại
```

Một request có thể gửi mảng hàng nghìn ack (D1 batch có giới hạn, sẽ fail cả batch); device có thể ack eventId không tồn tại (làm bẩn bảng telemetry); `INSERT OR REPLACE` ghi đè ack cũ, mất timestamp lần ack đầu — ngược với phase0-worker dùng upsert `COALESCE` giữ timestamp đầu. Sửa: giới hạn 50 item như phase0, validate eventId tồn tại, dùng `COALESCE`.

### 15. (MỚI) `/api/v1/devices/revoke` trả success cho device không tồn tại; owner không tự revoke được — `backend/worker/src/worker.js:408-427`

Revoke 1 `deviceId` không có trong DB vẫn trả success — client tưởng đã revoke xong. Và endpoint chỉ chạm bảng `paired_devices`, owner không revoke chính mình qua đây được (owner nằm bảng khác). Sửa: trả 404 khi không tìm thấy device, document rõ owner revoke bằng cách nào.

### 16. (BỔ SUNG phần 2) Bootstrap secret so sánh `!==`, không giới hạn lần thử — `backend/worker/src/worker.js:173-181`

```js
if (!expectedSecret || candidateSecret !== expectedSecret) {
  return jsonResponse({ error: "Invalid or missing OWNER_ADMIN_SECRET" }, 401);
}
```

So sánh chuỗi thường (không constant-time) + không rate limit + không khóa sau N lần sai. Đây là secret mạnh nhất hệ thống (bootstrap ra owner token). Đã biết phần 2 về `!==`; phần 4 bổ sung: không có bất kỳ lớp chống brute-force nào quanh nó (grep rate limit = 0, xem §3c). Sửa: dùng `crypto.subtle.timingSafeEqual` (hoặc so sánh hash), thêm rate limit/khóa tạm.

### 17. (MỚI) Archive: 3 race/thiếu validate có thể mất dữ liệu — `backend/worker/src/archive.js`

- **Re-prepare reset VERIFIED không xóa `verified_at`** (`prepareArchive`, `:100-153`): tháng đã VERIFIED mà prepare lại thì quay về PREPARED nhưng `verified_at` còn nguyên — trạng thái và timestamp mâu thuẫn, khó biết tháng đó đã verify thật chưa.
- **Cleanup xóa cả event chưa từng được archive** (`cleanupArchive`, `:202-242`, DELETE ở `:227`): `DELETE FROM events WHERE accepted_at >= ? AND accepted_at < ?` — xóa **mọi** event trong khoảng tháng, kể cả event được chấp nhận **sau** lúc prepare nhưng chưa nằm trong file archive. Nếu có giao dịch mới trong lúc chờ 24h cooling thì bị xóa mất mà không có bản sao nào.
- **Restore không validate, không sửa watermark** (`restoreArchive`, `:243+`): nhận JSON bất kỳ (không kiểm tra direction/amount), insert lại event, nhưng không sửa `sequence_watermark` — sequence khôi phục cao hơn watermark thì mọi ingest sau fail 500 UNIQUE cho tới khi sửa tay. Điểm tốt duy nhất: `verifyArchive` hash raw bytes **trước** khi parse (`:154-201`) — đúng thứ tự.
- Sửa: cleanup chỉ xóa eventId đã có trong archive; restore validate + cập nhật watermark lên max(sequence); re-prepare phải clear `verified_at` hoặc chặn hẳn.

### 18. (MỚI) Telegram/CSV: 4 lỗi nhỏ cộng dồn — `backend/worker/src/telegram.js`

- `accountMasked` đặt trong backticks Markdown mà **không escape** (`:37`) — giá trị chứa `` ` `` hoặc `_` sẽ phá format hoặc đổi nghĩa Markdown.
- Nhãn `"Mã giao dịch: #${event.serverSequence}"` (`:38`) — `serverSequence` không phải mã giao dịch, user/đối soát sẽ hiểu nhầm (mã thật là `eventId`/`txId`).
- `sanitizeCsvCell` (`:7`) escape ký tự đầu công thức (`=`, `+`, `-`, `@`) chống formula injection — tốt — nhưng **CSV builder không quote field nào**: memo chứa dấu phẩy/ngoặc kép/xuống dòng làm vỡ cấu trúc CSV. Verify vẫn pass vì nó hash đúng những byte đã hỏng đó — tức là file archive CSV hỏng một cách "hợp lệ".
- `sendTelegramWithFallback` (`:53+`) nuốt im lặng response không-OK ở từng nấc fallback, và có thể **gửi trùng** nếu request timeout sau khi Telegram đã nhận (không có idempotency key).
- Sửa: escape Markdown cho mọi giá trị chèn vào; đổi nhãn thành "Số thứ tự"; quote đúng chuẩn CSV (RFC 4180); log rõ từng nấc fallback thất bại.

### 19. (MỚI) Nhiều test tự kiểm tra chính mình, không chạm code production — xem chi tiết dưới

Đây là nhóm phát hiện lớn nhất của góc 6. Đếm tổng: **114 `@Test` / 18 file, 0 `@Ignore`/`@Disabled`** (đã xác nhận bằng grep) — nhưng không phải test nào cũng có giá trị:

**a) `UiTransactionFilterTest` (5 test) — toàn bộ file không test production.** Mỗi test viết lại logic filter inline:

```kotlin
val filtered = sampleList.filter {
    it.bank.lowercase().contains(query) ||
    it.memo.lowercase().contains(query) ||
    it.amount.toString().contains(query)
}
```

Test pass dù production filter có bị xóa hay viết sai — vì nó chỉ test `String.contains` của Kotlin. `testVndDecimalFormat` thì test `java.text.DecimalFormat` của JDK. Chỉ có data class `UiTransaction` là của production. Nếu có 1 hàm filter production thật thì test phải gọi nó; nếu không có thì file này nên xóa hoặc viết lại thành test cho hàm thật.

**b) `BankNotificationParserTest.testCustomTelegramTemplateFormatting` + `testJsonPayloadExtractionAndParsing` — test bản copy, không test hàm thật.**

- Test template tự viết 1 template literal rồi `.replace("{amount}", ...)` inline — không gọi `AppConfigStore.formatTelegramMessage()` (template production ở `AppConfigStore.kt:196-203`). Template production đổi/bể thì test vẫn xanh.
- Test JSON extraction tự làm `indexOf('{')`/`lastIndexOf('}')` inline — không gọi `MainActivity.extractJsonPayload()` (`MainActivity.kt:2096-2112`, hàm này còn xử lý fence ```` ``` ```` trước — test không cover nhánh đó). Lưu ý: hàm production là `private` trong Activity nên test unit không gọi trực tiếp được — đó là lý do test phải tự viết lại, nhưng hệ quả là nó không bảo vệ được gì. Sửa: tách `extractJsonPayload` (và format template) ra 1 object/hàm pure để test được thật.
- Ngoài ra `extractJsonPayload` dùng `lastIndexOf('}')` — nếu AI trả lời có dấu `}` trong câu chữ sau JSON thì sẽ cắt thừa, `JSONObject` parse fail. Edge case nhỏ.

**c) `NtfyClientTest.testPairingProtocolCryptoRoundtrip` — mô phỏng handshake bằng tay, không gọi `NtfyPairingManager`.** Test tự dựng chuỗi `HELLO:nonce` / `GRANT:cipher` / `ACK:nonce` rồi gọi `CryptoHelper` trực tiếp. Handshake thật (host auto-grant bất kỳ nonce nào, watchdog 60s, retry 8 lần mỗi 1.2s — đã biết phần 2/3) có **0 test**. Test này cho cảm giác an toàn giả về pairing. Sửa: viết test gọi `NtfyPairingManager` thật (với fake transport), hoặc đổi tên test thành "crypto roundtrip" cho đúng bản chất.

**d) Test cho code đã chết.** `OtpPairingGateTest` (6 test), `AllowlistGateTest` (5 test, chỉ test `InMemoryAllowlistGate`), `ModeControllerTest` (13 test, toàn Fake: `FakeComponentManager`/`FakeSession`/`FakeRuntimeFactory`/`FakeStateStore` — đã biết phần 2) — đều test class **không có caller production nào**. Riêng `AllowlistGate`: production dùng `BridgeDatabaseHelper.isPackageAllowed()` (`BankNotificationListenerService.kt:75`) — method này **0 test** (grep `isPackageAllowed` trong `app/src/test/` = 0 kết quả; test chỉ cover `setPackageAllowed`/`getAllowedPackages`). Tức là đúng cái query gác cổng thì không được test, còn bản in-memory không ai dùng thì được test kỹ.

**e) Lỗ hổng coverage đã biết, xác nhận lại:** `VietnameseCurrencySpellerTest` chỉ test tới 15.650.000, không test ≥ 1 triệu tỷ (nơi speller truncate — đã biết phần 2); `OtpGateTest` không test mã trần 4–6 số (đã biết phần 1); `BankNotificationParserTest` không test "(+)150.000", số dư đứng trước số tiền, amount < 1.000 (đã biết phần 1). `NtfyPairingManager` handshake, `AppTtsPlayer`/`TingTingAudioPlayer`/`ReceiverTtsPlayer`, wiring mode trong `MainActivity` vẫn 0 test (đã biết phần 2).

### 20. (MỚI) Ntfy publish giữ cache trên server dù có sẵn cờ tắt — `NtfyClient.kt` + `BankNotificationListenerService.kt:262-271`

`NtfyClient.publish` hỗ trợ header `Cache: no` (không lưu message lên đĩa/cache server) — nhưng listener gọi với `noCache = false`:

```kotlin
val result = NtfyClient.publish(
    ...
    noCache = false,    // ciphertext + title plaintext được cache trên ntfy.sh
    firebase = false,   // tốt: không relay qua FCM
    ...
)
```

Nghĩa là mỗi giao dịch (ciphertext + title plaintext `"Vietcombank +150.000 VND"`) đều nằm trong cache của ntfy.sh cho tới khi hết hạn. `firebase = false` là đúng; `noCache` nên là `true` cho dữ liệu tài chính — chỉ đổi 1 tham số, giảm hẳn thời gian lưu trữ trên server thứ ba.

### 21. (MỚI) Tên hàm `sendDirectTelegramTest` nằm trong đường production — `WorkerTelegramClient.kt:119`, gọi tại `BankNotificationListenerService.kt:199`

Đường gửi Telegram thật (chạy mỗi khi có tiền về) gọi 1 hàm tên có chữ "Test". Rất có thể đây là hàm hook test bị đưa vào production mà chưa đổi tên (đã biết phần 1: Telegram gửi trực tiếp từ Sender). Chỉ là tên gọi, nhưng tên sai làm người đọc code tưởng đây là code test, dễ xóa nhầm hoặc không dám sửa. Đổi tên thành `sendDirectTelegram`.

### 22. (MỚI) Rò rỉ dữ liệu qua Clipboard — `MainActivity.kt`

| Dòng | Nội dung copy lên clipboard | Mức |
|---|---|---|
| `:3226-3227` | Mã OTP pairing 6 số + **Toast hiện luôn mã đó** | Nên sửa — OTP có hiệu lực 10 phút, clipboard trên Android cũ app khác đọc được |
| `:2213-2214` | 1 raw notification đầy đủ (title+text+bigText) | Nên sửa — nút "Copy + Prompt AI" (đã biết phần 3) đưa toàn bộ nội dung bank ra ngoài app |
| `:2259-2260` | Toàn bộ raw notifications (tối đa 30) | Nên sửa |
| `:2294-2295` | Prompt AI kèm tối đa 10 raw notification; fallback example chứa mẫu "TK 123456789" | Lưu ý — mẫu số TK trong code |
| `:892-893` | Topic ntfy + Toast hiện topic | Lưu ý |
| `:2971-2972` | File CSV lịch sử | Lưu ý — CSV chỉ copy clipboard, không tạo file (đã biết phần 3) |
| `~:935` | Paste OTP: đọc clipboard, lọc lấy 6 chữ số | Lưu ý — app đọc clipboard (Android 12+ hiện toast hệ thống khi app truy cập clipboard) |

Android 13+ tự xóa clipboard sau 1 giờ, OTP hết hạn sau 10 phút nên cửa sổ rò rỉ hẹp — nhưng copy OTP ra clipboard vẫn là thói quen xấu: nên dùng cơ chế điền tự động nội bộ thay vì clipboard, và không hiện mã trong Toast.

### 23. (MỚI) Log dữ liệu tài chính — tổng 26 lệnh `Log.*` trong `app/src/main`

Grep toàn cây: 26 lệnh `Log.d/i/e/w`. Không phát hiện chỗ nào log **raw notification text** hay **token** (tốt — OtpGate reject chỉ log package + reason, `BankNotificationListenerService.kt:90`). Nhưng có log dữ liệu tài chính trực tiếp:

- `BankNotificationListenerService.kt:110` — `Log.i "Matched transaction: +${amount} from ${bank} (${txId})"`.
- `NtfyReceiverService.kt:203` — `Log.i "Processed transaction: +$amountMinor from $bank (eventId=$eventId)"`.
- `NtfyReceiverService.kt` (luồng subscribe) — `Log.i "Subscribing to ntfy topic $channelTopic (since=$lastSyncId)..."` — topic là định danh kênh, lộ trong log.
- `NtfyPairingManager.kt:117`, `:132` — log nonce pairing (plaintext, đã biết).
- Foreground notification hiện topic: `NtfyReceiverService` `updateNotification("Đang lắng nghe: $channelTopic (Mã hóa AES-256)")` — topic hiện trên thanh trạng thái/màn hình khóa.

Logcat trên máy user đọc được qua adb hoặc app khác (máy root). Số tiền + bank + txId trong log là dữ liệu tài chính nhạy cảm. Sửa: hạ xuống `Log.d` và bỏ amount/txId khỏi log, hoặc chỉ log khi bật chế độ debug.

### 24. (MỚI) AndroidManifest đối chiếu đầy đủ — `AndroidManifest.xml`

Đọc toàn bộ file + đối chiếu code (bổ sung/xác nhận phần 2):

| Khai báo | Thực tế | Kết luận |
|---|---|---|
| `WAKE_LOCK` | Grep `newWakeLock` / `.acquire(` trong `app/src/main` = **0 kết quả**. `PowerManager` chỉ dùng cho `isIgnoringBatteryOptimizations` (`MainActivity.kt:1720`, `:2901`) | **Quyền thừa — xóa được** |
| `RECEIVE_BOOT_COMPLETED` + `BootRecoveryReceiver` | Receiver `android:enabled="false"`, `onReceive` rỗng | Khai báo chết (đã biết phần 2, xác nhận) |
| `QUERY_ALL_PACKAGES` (+ `tools:ignore`) | Dùng thật: `getInstalledPackages(0)` (`MainActivity.kt:1749`), `getInstalledApplications` (`:1994`) cho app picker | Dùng thật, nhưng làm `<queries>` liệt kê 22 package gần như thừa |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Dùng thật (`MainActivity.kt:1726`) | OK |
| `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `POST_NOTIFICATIONS`, `INTERNET`, `ACCESS_NETWORK_STATE` | Dùng đúng mục đích | OK |
| `allowBackup="false"` | Tắt backup | **Tốt** (xem §28) |
| `networkSecurityConfig` | **Không có** | Cleartext HTTP không bị chặn (liên quan §8, §30) |
| Custom `Application` class | **Không có** | Mọi khởi tạo rải rác trong `MainActivity.onCreate` / service `onCreate` |
| `MainActivity` exported + LAUNCHER | Đúng | OK |
| `Phase0MessagingService` exported=false | Đúng | OK |
| `BankNotificationListenerService` exported=true + `BIND_NOTIFICATION_LISTENER_SERVICE` | Đúng | OK |
| `NtfyReceiverService` exported=false, `foregroundServiceType="dataSync"` | Đúng | OK |
| `BootRecoveryReceiver` exported=false + filter `BOOT_COMPLETED` | Receiver tắt + rỗng | Chết |
| FileProvider / ContentProvider | **Không có** | Không có surface chia sẻ file qua provider (tốt cho §28) |

---

## 🔵 LƯU Ý (các góc còn lại)

### 25. (Góc 1) Secret và giá trị hard-code — kết quả rà soát toàn cây

**Không tìm thấy token/key/password thật nào hard-code trong code.** Các điểm còn lại:

- `CryptoHelper.kt:73` — hằng public `APP_SALT = "BridgeNotiBank_v1_SecretSalt"` (đã biết phần 2). Salt public làm giảm sức mạnh của `derivePairKey` (1 lần SHA-256 salt + OTP + nonce — brute-force 1M OTP offline là tầm thường sau khi nghe được HELLO/GRANT trên topic public, đã biết phần 2).
- Mật khẩu keystore dev `bridgenotibank_dev_123` chỉ nằm trong `.github/workflows/phase0-ci.yml` (đã biết phần 2). Phần 4 kiểm tra thêm: bước dọn dẹp **có** `if: always()` nên chạy cả khi build fail, và artifact upload chỉ gồm `artifacts/*` (2 APK + 2 file SHA-256) — `keystore.properties` không lọt vào artifact. Secrets CI truyền qua env var, không echo ra log. **Workflow đoạn này làm đúng.**
- Cả 2 `wrangler.toml` vẫn `database_id = "REPLACE_WITH_D1_DATABASE_ID"` (đã biết phần 2) — deploy Worker sẽ fail cho tới khi thay.
- FCM project mặc định `"bridgenotibank"` trong `worker.js:633` và `phase0-worker.js:174`.
- `env.now` là test seam trong production (`worker.js`) — giờ của Worker có thể inject được; nếu binding test lọt vào production thì timestamp bị điều khiển.
- `gradle.properties` sạch, không có secret.
- 2 file HTML ở root: `preview_magic_ui.html` (116 KB) và `preview_saas.html` (62 KB) — mockup "Magic UI / 21st.dev Commercial Suite", **0 tham chiếu từ code/docs/build**. File chết, 177 KB, gây nhiễu (trông như 1 sản phẩm thương mại khác trong repo app ngân hàng). Nên xóa hoặc chuyển sang thư mục `docs/`.

### 26. (Góc 3) TODO/FIXME/XXX/HACK — **không có**

Grep toàn cây `app/src/main` + `backend/` (`.kt`, `.js`): **0 kết quả**. Chỉ còn 1 comment đã biết từ phần 2: `BootRecoveryReceiver` ghi "Placeholder hook" nhưng hàm `onReceive` rỗng — tức là scenario reboot S08 không có code, không phải code tạm bợ mà là code chưa viết.

### 27. (Góc 8) Dead code — bổ sung + 2 đính chính quan trọng

**Đính chính 1: `Phase0Models.kt` KHÔNG chết.** Grep chuỗi `"Phase0Models"` ra 0 file vì không ai tham chiếu tới *tên file*; nhưng các symbol trong file (`Phase0Event`, `Phase0AckTelemetry`, `FcmVariant`, `SyncResponse`, `FcmProbeMessage`) được dùng ở `Phase0WorkerClient`, `Phase0SyncCoordinator`, `Phase0PayloadParser`, `Phase0OverlayController`, `Phase0MessagingService`, `Phase0DatabaseHelper`. Kết luận "0 file" ở bản nháp là sai phương pháp đếm — xin đính chính.

**Đính chính 2: 5 drawable gradient KHÔNG vi phạm DESIGN.md.** `bg_shimmer_btn.xml`, `bg_messenger_flyout.xml`, `bg_messenger_bubble.xml`, `bg_hero_pos.xml`, `bg_chat_popup.xml` có `<gradient>` — nhưng DESIGN.md (`:8`) chỉ cấm **"gradient chữ (gradient text)"**. Đây đều là background fill, không phải gradient text. Không vi phạm theo đúng chữ của rule (dù style tổng thể vẫn đáng bàn).

**Dead code mới xác nhận:**

- **Toàn bộ subsystem Outbox chết trong thực tế.** Không chỉ `enqueue()` không ai gọi (đã biết phần 1/3) — grep toàn `app/src/main` không có **bất kỳ** `WorkManager.getInstance` / `enqueueUniqueWork` nào. `OutboxWorker` không bao giờ được schedule. `work-runtime-ktx` trong dependencies chỉ phục vụ class chết này (ngoài 1 comment trong `OutboxRepository.kt:9`). `OutboxRepository` chỉ được init 1 lần để đếm (luôn 0 — đã biết phần 3).
- `appcompat` chỉ nằm trong `gradle/libs.versions.toml`, không import ở đâu, không có trong `build.gradle.kts` — dependency khai báo thừa (đã biết phần 3, xác nhận).
- `Phase0ConfigStore`: chỉ 2 file tham chiếu (chính nó + `Phase0MessagingService`) — sống nhưng chỉ phục vụ test harness.
- `CurrencyUtils`: 4 file tham chiếu — còn dùng, không chết.
- `res/xml`: **trống, không có file nào** — không có `network_security_config`, `backup_rules`, `file_paths`, `data_extraction_rules`. `res/mipmap`: chỉ icon launcher (chuẩn). `res/drawable`: 44 file, đã kiểm tra tên + 5 file gradient (xem trên).
- 3 layout orphan, 2 bảng DB chết (`device_auth`, `rules`), `RuleEngine`/`ParsedRule`/`AllowlistGate`/`OtpPairingGate` không caller — đã biết phần 3, xác nhận lại bằng grep toàn cây.

### 28. (Góc 9 + 10) Xử lý lỗi và rò rỉ dữ liệu — tổng hợp

**Catch rỗng: 8 chỗ** (grep chính xác `catch (_: Exception) {}`):

| File | Dòng | Ngữ cảnh |
|---|---|---|
| `NtfyReceiverService.kt` | `:215`, `:228` | `stopListening` interrupt + `onDestroy` dọn dẹp — lành tính |
| `NtfyPairingManager.kt` | `:64`, `:68`, `:192`, `:210`, `:232` | handshake — nuốt lỗi kết nối/publish, khó debug pairing fail |
| `NtfyClient.kt` | `:143` | `disconnect()` trong `finally` — lành tính |
| `MainActivity.kt` | `:1753` | chưa rõ ngữ cảnh (quanh khu vực lấy danh sách app) — cần xem lại |

**`runCatching`: 44 chỗ** trong `app/src/main` — phần lớn không log. Đáng chú ý nhất (ngoài §6, §9): `BridgeDatabaseHelper.kt:37` nuốt lỗi SQL migration (DB migrate fail mà app vẫn chạy với schema cũ — đã biết); `NtfyReceiverService` catch-all log sai "Failed to decrypt" (§9); `Phase0WorkerClient.sendAck` catch → `false` (đúng); `Phase0WorkerClient.syncSince` không catch (§7).

**Backup / chia sẻ file / ContentProvider:**

- `allowBackup="false"` trong Manifest — backup hệ thống đã tắt. Không có file backup rules (không cần vì đã tắt hẳn). **Tốt.**
- Không có `FileProvider`, không có `ContentProvider` nào khai báo — không có surface chia sẻ file qua provider.
- "Xuất CSV" chỉ copy vào clipboard, không tạo file (đã biết phần 3) — không rò qua file, nhưng rò qua clipboard (xem §22).
- Không có code chia sẻ file (`ACTION_SEND`, `ShareCompat`) nào tìm thấy trong `app/src/main` ngoài clipboard.

### 29. (MỚI, nhỏ) Các điểm lẻ khác

- **`NtfyClient.publish` không encode topic/baseUrl** (`NtfyClient.kt:43`: `"${baseUrl.trim().trimEnd('/')}/${topic.trim()}"`). Topic do app sinh (`bnb_<hex>`) thì an toàn, nhưng user nhập tay topic trong Settings (có ô nhập) chứa `/`, `?`, `#` sẽ phá URL hoặc trỏ sang endpoint khác. Validate/encode topic khi nhập.
- **Sync tối đa 20 page rồi dừng im lặng** (`Phase0SyncCoordinator.kt:66-79`): `while (pages < 20)` — hết 20 page mà `hasMore` vẫn true thì dừng, không log, không báo, trả về số event đã sync như thể xong. Với burst lớn, máy nhận tưởng đã đủ.
- **`notifyAndAck`: `showEventAlert` throw thì mất ACK** (`Phase0SyncCoordinator.kt:85-104`): popup throw → `markPopupShown` và `sendAck` đều không chạy → Worker report delivery rate thấp oan, và event đã persist nhưng không có telemetry.
- **Receiver không validate amount từ ntfy** (`NtfyReceiverService.kt:162`): `optLong("amountMinor", 0L)` — event amount 0 hoặc âm vẫn persist + alert. Sender (listener) thì yêu cầu ≥ 1.000 (đã biết phần 1). Kẻ có key kênh (hoặc lỗi phía gửi) có thể inject event 0đ/âm vào máy nhận. Thêm kiểm tra `amountMinor > 0` ở receiver.
- **Worker ingest không giới hạn trên amount, không validate eventId** (`worker.js:438-456`): `amountMinor` chỉ cần integer > 0 (1e21 vẫn qua `Number.isInteger`), `eventId` chỉ cần non-empty (không kiểm tra format/độ dài), `scale` có thể `NaN` (gây lỗi D1). Thêm giới hạn trên hợp lý và validate `eventId` (độ dài, ký tự).
- **`serverSequence = msg.time * 1000`** (`NtfyReceiverService.kt:171`): 2 message ntfy cùng 1 giây trùng sequence. Nhờ cursor dùng MAX nên không hỏng, nhưng đây là nghĩa thứ 4 của `serverSequence` trong hệ thống (D1 monotonic / wall-clock ms / `msg.time*1000` / phase0 AUTOINCREMENT — đã biết phần 2 có 3 nghĩa).
- **Tên thiết bị hiện trong notification tiền cảnh** (xem §23) và **topic hiện trong log subscribe** — mức thấp, gộp vào §23.

---

## Đã kiểm tra và KHÔNG phát hiện vấn đề (đính chính / xác nhận tốt)

Những mục này đã được kiểm tra kỹ trong phần 4 để khỏi báo sai:

1. **Workflow dọn keystore đúng** — `if: always()` + artifact chỉ gồm APK/checksum; secret CI không lộ qua log/artifact (§25).
2. **Gradient background không vi phạm DESIGN.md** — rule chỉ cấm gradient *chữ* (§27).
3. **`Phase0Models.kt` còn sống** — symbols được dùng nhiều nơi (§27).
4. **Mọi query trong `BridgeDatabaseHelper` dùng bind parameter**; `getEvents` LIKE dùng bind arg (§9).
5. **Crypto tốt** — AES-256-GCM, IV 12 byte SecureRandom, `generateRandomNonce`/`generateRandomKey32`/`generateRandomChannelTopic` đều SecureRandom (đã biết phần 2, xác nhận lại khi đọc `CryptoHelper.kt`).
6. **Ntfy subscribe có reconnect backoff 2s → 30s** (`NtfyReceiverService`, luồng `NtfyReceiverStreamThread`) — cơ chế reconnect làm đúng; lỗi chỉ là cờ `isRunning` ở §2.
7. **Phase0-worker validate tốt hơn production worker** — cursor/limit regex, ack 1–50 + 404, upsert `COALESCE` (§13, §14). Nên lấy làm mẫu sửa production worker.
8. **0 TODO/FIXME/XXX/HACK, 0 `@Ignore`/`@Disabled`** trong toàn bộ test (§26, §19).
9. **Không có secret thật hard-code** trong code (§25).
10. **Không log raw notification text hay token** trong 26 lệnh Log (§23).
11. **`allowBackup="false"`, không FileProvider/ContentProvider** (§28).

---

## Vẫn chưa kiểm chứng được

- Project có compile và test có pass ở `a831f7b` hay không (cấm build/test trong review này).
- Hành vi runtime thật: TTS có đọc đúng không, overlay/chat-head có hiện không, ntfy có nhận không, quiet hours có chặn đúng không, FCM có tới không.
- Migration D1 `0001/0002` chi tiết và schema đầy đủ của Worker (chỉ đọc routing + handler, chưa đọc migration).
- `Phase0DatabaseHelper` ngoài `persistEvent`/`advanceCursor`/`markPopupShown`/`markAckSent` chưa đọc hết từng hàm.
- Nội dung các drawable ngoài 5 file gradient (chỉ biết tên file).
- Test chưa chạy nên không biết 114 test pass/fail thực tế; với `unitTests.isReturnDefaultValues = true`, các test chạm Android framework (đặc biệt audio) có thể đang pass rỗng.
- Mức độ nghiêm trọng thực tế của ReDoS custom regex (§6c) chưa đo (cần benchmark với regex xấu trên máy thật).

---

## Câu hỏi thảo luận bổ sung (nối tiếp 8 câu của phần 2)

1. **Toggle bank hiển thị sai (§1):** sửa ngay 2 dòng `||` → `&&` (và viết test UI cho nó), hay viết lại màn hình danh sách bank cho đúng 1 nguồn sự thật (`isPackageAllowed`)?
2. **Worker pairing (§3):** sửa race + thêm rate limit + `crypto.getRandomValues`, hay bỏ hẳn Worker pairing và chỉ giữ ntfy pairing (vốn cũng đang yếu)?
3. **Đồng bộ chính thức:** sau 3 phần vẫn chưa chốt — ntfy (đang chạy) hay Worker + FCM (chưa wiring)? Phần 4 bổ sung: nếu giữ Worker thì phải sửa watermark race (§4), validate sync/ack (§13, §14), revoke (§15), archive (§17) trước khi wiring client.
4. **FCM Variant A (§5, §7, §11):** có coi FCM là đường production không? Nếu có thì cần: đọc `direction`, reject amount 0, try/catch + retry ở `onMessageReceived`.
5. **Webhook (§8):** chấp nhận chỉ cho `https://` và 1 header secret duy nhất?
6. **Test (§19):** có viết lại các test tự kiểm tra mình (đặc biệt `UiTransactionFilterTest`, `NtfyClientTest` pairing, `isPackageAllowed`) trước khi tin vào con số "114 test" không?
7. **Ntfy cache (§20):** bật `noCache = true` cho transaction có được không (đổi 1 tham số, giảm lưu trữ trên ntfy.sh)?
8. **Tên thiết bị (§9):** có validate `deviceId` khi nhập trong Settings (cấm `'`, `;`, ký tự đặc biệt) để tránh tự làm hỏng pipeline ntfy không?

---

## Đối chiếu nhanh với 3 phần trước

| Phần | Đã làm | Phần 4 thêm gì |
|---|---|---|
| Phần 1 | Kiến trúc, parser, OtpGate, Outbox bypass, TTS, top 5 rủi ro | Không lặp lại; chỉ bổ sung: persist bị bỏ qua (§6), ReDoS trên main thread (§6c), `audioPlayed` giả (§10) |
| Phần 2 | Worker/FCM không wiring, 3 config store, backend Worker/D1, CI, test | Đính chính/kết luận thêm: pairing race (§3), watermark race (§4), cursor/ack validate (§13, §14), archive (§17), `Phase0Models` không chết (§27) |
| Phần 3 | MainActivity, layout, dead code, OutboxWorker sai endpoint | Bổ sung: toggle hiển thị sai (§1), ntfy kẹt cờ (§2), webhook 2 header (§8), test tự kiểm tra mình (§19), clipboard (§22), manifest đầy đủ (§24) |

**Kết luận chung phần 4:** Codebase có nhiều lớp phòng thủ được viết đúng (crypto, fail-closed OTP gate, idempotency ingest, reconnect ntfy, `allowBackup=false`), nhưng các lỗi mới tìm thấy đều nằm ở **điểm nối giữa các lớp**: UI hiển thị khác với logic kiểm tra thật (§1), cờ trạng thái kẹt giữa 2 trạng thái (§2), race giữa SELECT và UPDATE (§3, §4), exception thoát khỏi boundary không ai catch (§6, §7), và test kiểm tra bản sao thay vì code thật (§19). Sửa các điểm nối này rẻ hơn nhiều so với viết thêm tính năng — và nên làm trước khi wiring Worker + FCM.
