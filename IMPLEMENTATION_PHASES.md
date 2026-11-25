# BridgeNotiBank — Phase triển khai và trạng thái

Ngày: 26/11/2026. Tài liệu sản phẩm: [PROJECT_PLAN.md](PROJECT_PLAN.md).

## Quy tắc giao hàng

- Repo mới `ngoloc2k4/BridgeNotiBank`; không sửa repo/tài khoản dự án khác.
- Không chạy Gradle, Android build, APK signing hoặc emulator build ở local. Mọi APK/test Android/lint chạy GitHub Actions.
- Mỗi lát cắt: code → commit → push → mở run đúng SHA → xem CI đến kết luận → sửa nếu lỗi → code tiếp. Không lấy run SHA cũ làm bằng chứng bản mới.
- Một workflow CI trung tâm. `gradle/actions/setup-gradle` là chủ cache Gradle duy nhất; các push trên main và workflow_dispatch dùng chung cache repository/default branch. Không thêm cache Gradle trùng trong setup-java/actions-cache.
- Bật Gradle build cache, ghim wrapper/dependency và checksum. Cache không chứa keystore, Google credentials, token hoặc local.properties. Credential cloud/bot/Firebase do người dùng nhập UI; không nhúng code/Gradle/APK. PR không tin cậy chỉ đọc cache, không nhận secret ký/deploy.
- APK release tối ưu có artifact/checksum theo SHA. Khóa ký dev được lưu Base64 trong GitHub Actions Secrets (GitHub mã hóa khi lưu), không trong cache hoặc repo; bản tạm local đã xóa. Runner dựng file tạm chỉ lúc ký rồi xóa bằng bước always. Không gọi Base64 là mã hóa bảo mật.
- CI xanh chứng minh build/test tự động, không chứng minh RAM/overlay/FCM trên POS thật. Không bỏ cửa Phase 0.
- Chưa có cloud/device thì tạo mã và hướng dẫn cấu hình trong repo; không dùng credential cũ, không tự deploy vào project khác.

## P0a — Repo, quy trình CI và đặc tả

- [x] Chốt sản phẩm: ba mode, POS không TTS, Ting Ting, D1 tháng/Telegram dài hạn, local chỉ trong ngày.
- [x] Khởi tạo repo private mới, push tài liệu, CI `6a9bae5` xanh.
- [x] Scaffold Kotlin/XML, minSdk 24, wrapper/dependency ghim; CI build `6e28517` xanh.
- [x] Actions test/lint/release APK có ký và checksum; cache repo được restore ở run tiếp theo.

Qua khi repo riêng, CI đúng SHA xanh và tải được APK release thử; không build local.

## P0b — Prototype POS tối thiểu

- [x] Nhận payload giả có schema/ID/amount/currency/direction, không có ngân hàng thật/OTP.
- [x] Daily receipt metadata, rollover giờ VN trước truy cập, không local history payload; settings/credential riêng không bị dọn.
- [x] Notification → một card overlay không lấy focus → tự đóng; Ting Ting độc lập và không sound trùng.
- [x] Firebase runtime config cho project mới; FCM token/callback, payload A và B fetch D1; request mạng có lifecycle hữu hạn.
- [x] Worker + D1 thử: bootstrap thử có auth, đăng ký thiết bị, ingest idempotent, FCM, fetch/replay, ACK từng đích.
- [x] Màn hình test bằng dữ liệu giả, chẩn đoán quyền/token/daily store, không raw notification logs.
- [x] Test tự động validation/receipt rollover/dedup/API idempotency; tất cả build/test Android qua Actions.

Mã prototype và CI cho lát cắt này đã có; deploy cloud/FCM thật chưa chạy vì chưa có resource/cấu hình mới. Tick phía trên xác nhận mã và kiểm tra tự động, không xác nhận luồng Internet hoặc phần cứng. Không qua P0c bằng CI.

## P0c — Go/No-Go trên POS thật (cửa bắt buộc)

- [ ] Có ADB/POS Android 7 và Firebase/Cloudflare project mới được cấu hình.
- [ ] Chạy [PHASE_0_POS.md](PHASE_0_POS.md) bằng APK release đúng SHA.
- [ ] So sánh A event tối giản và B ID/fetch; normal/high đúng mục đích.
- [ ] Burst 10–20, ít nhất 100 event tổng; retry/ACK lỗi/mạng lỗi/OS kill/quyền/token/reboot/rollover.
- [ ] Đo baseline app bán hàng, PSS/cold/burst/CPU/storage/latency và ảnh hưởng focus/lag/kill.
- [ ] Ghi biên bản kết quả thật, chọn transport/payload; nếu FCM trượt thì thử phương án thay thế có số đo.

**Cập nhật theo yêu cầu tiếp tục toàn bộ của người dùng:** triển khai code P1–P5 ngay; P0c vẫn là cửa nghiệm thu thiết bị trước khi tuyên bố vận hành đạt. CI xanh không thay thế số đo POS.

## P1 — Core Android ba mode

- [ ] Một ModeController/start-stop/generation, một process; không DI/framework nhiều tầng.
- [ ] Quyền tối thiểu theo mode, disable listener/receive khi không dùng; callback cũ không side effect/ACK.
- [ ] Nhận ↔ POS giữ pairing còn hợp lệ; chuyển Gửi kiểm scope riêng.
- [ ] Daily sender outbox/receiver receipt có trần row/byte và expiry cùng ngày, không HTTP disk cache/history.
- [ ] Settings/rule/profile import-export không secret, config không bị rollover.
- [ ] Test sáu hướng đổi mode, concurrent callback, restart/rollover, giải phóng sound/TTS/window/network.

Qua khi hành vi mode/retention đã được test CI và trên thiết bị; không giữ queue nhiều ngày.

## P2 — Máy Gửi và parser

- [ ] NotificationListenerService, app allowlist trước đọc content; raw chỉ RAM transient.
- [ ] Rào chắn OTP/xác thực fail-closed trước parser/persistence/relay/audio.
- [ ] RE2/J tương thích API 24, giới hạn pattern/input/rule, mapping capture và tiền nguyên/scale.
- [ ] Fixture tiền vào/ra/balance/OTP/hỗn hợp/summary/update/reused key/two same amount/multiple currency.
- [ ] TPBank/ShinhanBank preset chỉ khi có mẫu đã che thông tin riêng và kiểm chứng.
- [ ] Source dedup khác transport idempotency; daily outbox retry ID ổn định và hết ngày bỏ tin chưa lên D1 có bộ đếm.
- [ ] Ting Ting + TTS Sender, âm ngân hàng gốc do OS/app ngân hàng quản lý.

Qua khi OTP không tới DB/network/âm/TTS và không gộp hai giao dịch thật chỉ vì cùng tiền.

## P3 — Realtime production và ghép máy

- [ ] Worker/D1 schema production: event+recipient pending atomic, unique ID, sequence/cursor và auth scope.
- [ ] Pair code dùng một lần/hết hạn/rate limit, sender xác nhận, credential riêng từng máy, revoke.
- [ ] Push token lifecycle/mode generation, retry có claim/backoff/hạn cuối, không FCM-only history.
- [ ] Payload/priority đã được chọn ở P0c, ACK tiếp nhận khác popup/đã mở/TTS.
- [ ] History D1 online render RAM; không tải archive lên POS để giữ local.
- [ ] Test concurrency, response timeout, duplicate payload mismatch, cursor gap, nhiều đích offline/online và quota.

Qua khi không mất event đã commit D1, trạng thái đúng và quyền không vượt scope.

## P4 — Ổn định Nhận/POS và vận hành

- [ ] UI Nhận/TTS, POS popup/Ting Ting/settings/test; queue RAM nhỏ, overflow không xóa event cloud.
- [ ] Notification fallback, quyền tắt, force-stop/reboot recovery; không hứa chạy vượt OS.
- [ ] Soak 24–72 giờ release đúng SHA, đo lại trên APK đầy đủ, không dùng số prototype thay số đo.
- [ ] Rollover task/ACK/popup đang chạy và đổi mode không lưu lại ngày cũ.
- [ ] Phân phối APK update cùng signing key, checksum, hướng dẫn khôi phục/thu hồi.

Qua khi POS không ảnh hưởng app bán hàng, không tăng RAM/disk không kiểm soát, lịch sử cloud/retention đúng.

## P5 — Telegram và archive tháng

- [ ] Đầu ra Telegram realtime tùy chọn, retry/rate limit/trạng thái riêng.
- [ ] Kỳ tháng theo acceptedAt/server, timezone VN, watermark/snapshot lõi bất biến.
- [ ] CSV/JSON/report/manifest chia part giới hạn Worker và upload/download Telegram, hash/đối soát count/ID/tổng từng tiền tệ.
- [ ] Cron UTC chạy bù/retry được, progress mỗi part; upload timeout không hứa không duplicate.
- [ ] Download lại xác minh toàn bytes/file và receipt; partial/hash lỗi giữ D1.
- [ ] Cleanup batch chỉ snapshot VERIFIED, pending chưa hết hạn giữ; không reset database/config/tháng mới.
- [ ] Restore vào DB trống, đối soát, không phát âm/popup/relay; Telegram archive không bị dọn hàng tháng.

Qua khi archive/restore thật đã kiểm, chạy lại an toàn và không xóa dữ liệu chưa backup.

## Cách cập nhật trạng thái

Mỗi mục chỉ tick khi có code/bằng chứng tương ứng. Ghi SHA, URL CI, artifact và kết quả thiết bị trong `docs/STATUS.md`; ca chưa có phần cứng/credential ghi “chưa kiểm chứng”, không “pass”. Tách trạng thái code/CI khỏi nghiệm thu thực tế; phần thiết bị/cloud chưa chạy luôn giữ chưa kiểm chứng.
