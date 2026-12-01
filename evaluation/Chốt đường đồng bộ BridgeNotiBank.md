# Chốt đường đồng bộ BridgeNotiBank — ntfy hay Worker + FCM?

Chuẩn bị ngày 01/12/2026, từ review phần 1–4 tại commit `a831f7b`. Câu hỏi này đã mở từ 30/11 và được hỏi lại sau mỗi phần review; bản này gom toàn bộ bằng chứng đã kiểm chứng thành phạm vi công việc cụ thể cho từng lựa chọn, để chốt được trong một lần đọc.

## Thực trạng — đường nào đang chạy thật?

- **ntfy P2P là đường duy nhất chạy end-to-end.** Sender gửi qua 3 kênh song song, đều single-attempt: Telegram trực tiếp, webhook tùy chỉnh, và ntfy (body mã hóa AES-GCM, title plaintext `"ngân hàng +số tiền"`, priority 4, `noCache = false`). Receiver giữ long-poll bằng `NtfyReceiverService` (foreground service).
- **Worker + FCM chưa được nối.** Backend Worker có code tốt (auth Bearer → SHA-256, ingest idempotent theo `event_id`, sequence đơn điệu qua D1), nhưng app chỉ gọi đúng 2 endpoint: `GET /api/v1/health` (nút kiểm tra kết nối) và `POST /api/v1/telegram/config` (lưu cấu hình Telegram, gửi cả bot token trong body). Không có code nào gọi `/api/v1/events`, `/sync`, `/ack`, `/pairing/*`.
- **FCM chết 2 lớp.** `onNewToken` chỉ lưu token vào SharedPreferences, không gửi lên Worker nên cột `paired_devices.fcm_token` không bao giờ được điền. Worker cần `env.FCM_ACCESS_TOKEN` (OAuth token hết hạn sau ~1 giờ) và không có code nào mint/refresh token từ service-account key. `wrangler.toml` cả 2 worker còn để `database_id` placeholder. CI không có bước deploy Worker.
- **Hai DB inbox riêng:** đường ntfy → `bridgenotibank.db`, đường Phase 0 → `bridgenotibank_phase0.db`. Event về qua FCM không hiện trong lịch sử chính của app. `serverSequence` đang mang 3 nghĩa khác nhau: sequence thật chỉ có ở Worker D1; inbox local dùng wall-clock ms; đường ntfy dùng `msg.time * 1000` (watermark thời gian, 2 event cùng 1 giây trùng sequence).

## Lựa chọn A — Giữ ntfy làm đường chính

**Cần sửa (nhỏ → vừa):**
- Patch sáng 01/12 đã có: reset cờ `isRunning` khi `NtfyReceiverService` chưa pairing (mở Receiver trước khi pairing xong thì service kẹt cờ "đang chạy" nhưng không có luồng nghe nào).
- Thống nhất `eventId`: hiện Sender sinh 1 `eventId` local và 1 `eventId` khác cho payload ntfy → gửi lại là trùng lặp ở Receiver. Dùng chung 1 `eventId` cho cả 2.
- Bỏ hoặc mã hóa title ntfy: hiện title lộ ngân hàng + số tiền trên server ntfy trong khi body đã mã hóa.
- Cân nhắc bật `Cache: no` khi publish: hiện `noCache = false` nên tin nhắn được cache trên ntfy.sh — đó là thứ làm cơ chế catch-up `since=` hoạt động; bật `noCache` thì mất catch-up, phải tự làm lại.
- Dọn dẹp: Phase 0 giữ lại làm harness test, hoặc bỏ hẳn Worker/FCM khỏi docs (ADR-0002 ghi FCM là priority transport — sửa cho khớp thực tế nếu chọn ntfy).

**Được:** chạy ngay hôm nay, không cần server riêng, không cần Firebase, không cần deploy gì thêm.
**Mất:** phụ thuộc ntfy.sh (dịch vụ bên thứ ba, topic công khai, an toàn chỉ dựa vào AES key); không có sequence đơn điệu thật nên không có replay theo cursor chuẩn; giới hạn scale khi nhiều máy.

## Lựa chọn B — Nối Worker + FCM cho chạy thật

**Cần làm (vừa → lớn):**
- Đăng ký FCM token: `onNewToken` gửi token lên Worker để điền `paired_devices.fcm_token`.
- Mint/refresh `FCM_ACCESS_TOKEN`: ký JWT từ service-account key, gọi `oauth2.googleapis.com/token`, tự refresh trước khi hết hạn — hoặc chuyển Worker sang Firebase Admin SDK.
- Client `/api/v1/events` + `/sync` + `/ack`: Sender POST event, Receiver/POS sync theo cursor và ACK. (Endpoint OutboxWorker đã được sửa trong patch sáng 01/12: `$workerUrl/event` → `/api/v1/events`.)
- Nối Outbox vào listener (`enqueue` + retry + `dedupeKey` = `eventId` dùng chung cho cả 3 kênh) — hiện Outbox là dead code hoàn toàn.
- Điền `database_id` thật vào `wrangler.toml` cả 2 worker, thêm bước deploy Worker vào CI.
- **Sửa trước khi làm đường chính:** pairing race (UPDATE không có `WHERE status='PENDING'` → 2 request cùng mã ghi đè nhau; 2 poll đồng thời đều nhận được one-time token), mã 6 số sinh bằng `Math.random()` → CSPRNG, thêm rate limiting (grep toàn backend: hiện không có ở đâu).
- Gộp 2 DB inbox về 1 (khóa `(recipientId, eventId)`).

**Được:** đúng kiến trúc trong tài liệu (ADR-0002), sequence đơn điệu thật, replay theo cursor, không phụ thuộc ntfy.sh, auth theo thiết bị + thu hồi được.
**Mất:** nhiều việc nhất; cần service-account key, deploy Worker, cấu hình FCM; phải kiểm chứng end-to-end trên máy thật (Phase 0 Go/No-Go vẫn chưa chạy).

## Dù chọn đường nào cũng phải làm

- Nối Outbox (dedupe + retry + backoff) hoặc chấp nhận fire-and-forget — quyết định này đi kèm đường sync.
- TTS: đổi `QUEUE_FLUSH` sang hàng đợi (`QUEUE_ADD`), chốt tốc độ (đang nghe thử 0.9 / 1.0 / 1.1), Receiver đọc số bằng chữ thay vì chuỗi `"+150,000 VND"`.
- OtpGate: nhận diện mã số trần, không chỉ từ khóa.
- Mã hóa secret (EncryptedSharedPreferences / Keystore), bỏ lưu `raw_notifications` nguyên văn.
- Toggle ngân hàng `||` → `&&` (đã có trong patch sáng 01/12).

## Khuyến nghị của mình

- **Ngắn hạn: giữ ntfy chạy** — nó là đường duy nhất đang chạy. Áp patch sáng 01/12, sửa `eventId` thống nhất và title ntfy.
- **Worker + FCM làm giai đoạn 2**, sau khi sửa xong pairing (race, CSPRNG, rate limit) và có bước deploy. Đừng tuyên bố Worker + FCM là đường chính cho tới khi nó chạy end-to-end trên máy thật.
- Nếu muốn một đường duy nhất ngay từ bây giờ: chọn ntfy và sửa docs (ADR-0002) cho khớp thực tế — còn hơn để 2 đường nửa vời chạy song song.

---
*Căn cứ: review phần 1 (30/11), phần 2 (30/11), phần 3 (30/11, clone read-only), phần 4 (01/12, clone read-only), commit `a831f7b`.*
