# Backend Phase 0

Worker module không dependency ở `worker.mjs`, D1 schema ở `migrations/0001_phase0.sql`. API chỉ chấp nhận ngân hàng giả có nhãn `TEST `; chưa có ingest ngân hàng thật, retry scheduler production, pairing hay archive tháng.

Tạo **Worker và D1 mới** trên Cloudflare, chạy SQL schema, bind D1 tên `DB`, upload module `worker.mjs`. Không trỏ tới resource của dự án cũ. Không điền secret vào file/config source.

Từ UI quản trị của APK, nhập account ID, tên Worker, Cloudflare API token giới hạn quyền chỉnh secret Worker đó, admin credential ngẫu nhiên ít nhất 32 ký tự và service-account JSON Firebase project mới. UI gửi secret qua Cloudflare HTTPS API; không dùng GitHub/code/cache để chứa credential cloud. Cần tạo Firebase Android app package `vn.bridgenotibank` và bật FCM HTTP v1 trước.

- `ADMIN_TOKEN`: quyền quản trị prototype, lưu Cloudflare secret.
- `FCM_SERVICE_ACCOUNT`: JSON có quyền gửi FCM, lưu Cloudflare secret; không cấp cho recipient/POS.
- Receiver UI chỉ cần URL Worker, credential recipient và Firebase app ID/API key/project/sender ID.

API admin tạo credential riêng cho từng máy và phát event giả A/B. API recipient đăng ký FCM token, fetch event, replay theo cursor và ACK. D1 commit trước push; push accepted không coi là recipient ACK. SQL row chỉ chứa dữ liệu đã chuẩn hóa. Endpoint health không lộ secret.

Test chạy trong GitHub Actions bằng Node 24 `node --test backend/test/*.test.mjs`; sqlite thật trong bộ nhớ kiểm schema/idempotency/ACK và cô lập đích, không cần deploy/secret. Chưa phải kiểm chứng D1 network/FCM/POS thật.
