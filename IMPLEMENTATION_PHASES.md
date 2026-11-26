# BridgeNotiBank — Phase triển khai và trạng thái

Ngày: 26/11/2026. Tài liệu sản phẩm: [PROJECT_PLAN.md](PROJECT_PLAN.md).

## Quy tắc giao hàng

- Repo mới `ngoloc2k4/BridgeNotiBank`; không sửa repo/tài khoản dự án khác.
- Không chạy Gradle, Android build, APK signing hoặc emulator build ở local. Mọi APK/test Android/lint chạy GitHub Actions.
- Mỗi lát cắt: code → commit → push → mở run đúng SHA → xem CI đến kết luận → sửa nếu lỗi → code tiếp. Không lấy run SHA cũ làm bằng chứng bản mới.
- Một workflow CI trung tâm. `gradle/actions/setup-gradle` là chủ cache Gradle duy nhất; các push trên main và workflow_dispatch dùng chung cache repository/default branch. Không thêm cache Gradle trùng trong setup-java/actions-cache.
- Bật Gradle build cache, ghim wrapper/dependency và checksum. Cache không chứa keystore, Google credentials, token hoặc local.properties. Credential cloud/bot/Firebase do người dùng nhập UI; không nhúng code/Gradle/APK. PR không tin cậy chỉ đọc cache, không nhận secret ký/deploy.
- APK release tối ưu có artifact/checksum theo SHA. Khóa ký dev được lưu Base64 trong GitHub Actions Secrets (GitHub mã hóa khi lưu), không trong cache hoặc repo; bản tạm local đã xóa. Runner dựng file tạm chỉ lúc ký rồi xóa bằng bước always. Không gọi Base64 là mã hóa bảo mật.
- CI xanh chứng minh build/test tự động, không chứng minh RAM/overlay/FCM trên POS thật. Theo yêu cầu mới, code các phase tiếp tục mà không chờ POS; P0c vẫn chặn tuyên bố Go/nghiệm thu vận hành.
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
- [x] Notification fallback → tối đa năm popup overlay không lấy focus đang xếp; tray giữ đến 50 event hiện hành; tự đóng; Ting Ting độc lập và không sound trùng.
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

Trạng thái mã: **đã triển khai, CI/unit và Android 7 emulator xanh**; phần đo trên POS thật còn pending.

- [x] Một ModeController/start-stop/generation, một process; không DI/framework nhiều tầng.
- [x] Quyền tối thiểu theo mode, disable listener/receive khi không dùng; callback cũ không side effect/ACK.
- [x] Nhận ↔ POS giữ pairing còn hợp lệ; chuyển Gửi kiểm scope riêng.
- [x] Daily sender outbox/receiver receipt có trần row/byte và expiry cùng ngày, không HTTP disk cache/history.
- [x] Settings/rule/profile import-export không secret, config không bị rollover.
- [x] Test sáu hướng đổi mode và stale epoch; daily rollover/Keystore chạy trên emulator Android 7.
- [ ] POS thật: concurrent callback, force-stop/reboot/permissions và giải phóng resource ở app bán hàng.

Code và Android 7 emulator tests đã xanh; qua nghiệm thu thiết bị khi retention/mode cleanup được kiểm trên POS thật.

## P2 — Máy Gửi và parser

Trạng thái mã: **đã triển khai với rules do người dùng nhập; fixture ngân hàng thật/preset còn pending**.

- [x] NotificationListenerService, app allowlist trước đọc content; raw chỉ RAM transient.
- [x] Rào chắn OTP/xác thực fail-closed trước parser/persistence/relay/audio.
- [x] RE2/J tương thích API 24, giới hạn pattern/input/rule, mapping capture và tiền nguyên/scale.
- [x] Fixture tiền vào/ra/balance/OTP/hỗn hợp/summary/update/reused key/two same amount/multiple currency.
- [ ] TPBank/ShinhanBank preset chỉ khi có mẫu đã che thông tin riêng và kiểm chứng; hiện chưa có fixture ngân hàng thật.
- [x] Source dedup khác transport idempotency; daily outbox retry ID ổn định và hết ngày bỏ tin chưa lên D1 có bộ đếm.
- [x] Ting Ting + TTS Sender, âm ngân hàng gốc do OS/app ngân hàng quản lý.

Parser unit/CI đã cover OTP/auth/hỗn hợp và amount; bằng chứng ngân hàng thật/preset vẫn cần fixture đã che thông tin riêng.

## P3 — Realtime production và ghép máy

Trạng thái mã: **đã triển khai, test Worker/D1 giả lập bằng SQLite trong CI; chưa triển khai/tích hợp resource thật**.

- [x] Worker/D1 schema production: event+recipient pending atomic, unique ID, sequence/cursor và auth scope.
- [x] Pair code dùng một lần/hết hạn/rate limit, sender xác nhận, credential riêng từng máy, revoke.
- [x] Push token lifecycle/mode generation, retry có claim/backoff/hạn cuối, không FCM-only history.
- [x] UI cấu hình A/B và normal/high; D1 là nguồn chuẩn, ACK chỉ biểu thị tiếp nhận bền vững.
- [ ] Chọn cấu hình tối ưu từ số đo A/B trên POS; đo D1/FCM thật.
- [x] History D1 online render RAM; không tải archive lên POS để giữ local.
- [x] CI kiểm idempotency, duplicate payload mismatch, cursor, ACK nhiều đích và retry.
- [ ] Test concurrency/timeout/quota trên D1/FCM account thật.

Mã + test giả lập đã có; live D1/FCM concurrency, quota và trạng thái giao nhận còn pending.

## P4 — Ổn định Nhận/POS và vận hành

Trạng thái mã: **popup, Ting Ting, thông báo fallback, queue hữu hạn và recovery code đã có; soak/POS thật chưa chạy**.

- [x] UI Nhận/TTS, POS popup/Ting Ting/settings/test; queue RAM nhỏ, overflow không xóa event cloud.
- [x] Notification fallback, quyền tắt, force-stop/reboot recovery; không hứa chạy vượt OS.
- [ ] Soak 24–72 giờ bằng release đúng SHA trên POS thật và đo RAM/CPU/storage/latency.
- [x] Rollover task/ACK/popup đang chạy và đổi mode không lưu lại ngày cũ.
- [x] Phân phối APK update cùng signing key, checksum, hướng dẫn khôi phục/thu hồi.

Code fallback/recovery có; tác động POS và soak chưa kiểm chứng.

## P5 — Telegram và archive tháng

Trạng thái mã: **pipeline, trạng thái part, verify/hash, cleanup và restore đã có/test offline; Telegram Group/D1 thật chưa kết nối**.

- [x] Đầu ra Telegram realtime tùy chọn, retry/rate limit/trạng thái riêng.
- [x] Kỳ tháng theo acceptedAt/server, timezone VN, watermark/snapshot lõi bất biến.
- [x] Code chia JSON/CSV/report/manifest theo part, hash và tổng theo bank/currency/scale/direction; offline test kiểm đủ file.
- [ ] Đối soát cùng snapshot trên D1/Telegram thật.
- [x] Cron code tiếp tục theo part có lease/retry; duplicate upload sau timeout được xử lý bằng hash/manifest.
- [ ] Xác minh schedule/cron trigger và resume trên Cloudflare thật.
- [x] Offline tests ép download hash sai và xác minh D1 không bị xóa; upload/download code có kiểm byte/hash.
- [ ] Xác minh Bot API/Group quyền/file thật.
- [x] Cleanup chỉ watermark VERIFIED và giữ recipient pending chưa hết hạn; D1 metadata/config không bị reset.
- [ ] Kiểm chứng cleanup theo tháng thật trên D1 mới.
- [x] CI restore JSON part đã hash vào D1 trống; không tạo delivery/relay/audio side-effect.
- [ ] Thử restore đầy đủ từ Telegram Group production và đối soát manifest.

P5 code đã có; hoàn tất nghiệm thu chỉ sau khi D1, cron và Telegram mới chạy cùng nhau trên account thật.

## Cách cập nhật trạng thái

Mỗi mục chỉ tick khi có code/bằng chứng tương ứng. Ghi SHA, URL CI, artifact và kết quả thiết bị trong `docs/STATUS.md`; ca chưa có phần cứng/credential ghi “chưa kiểm chứng”, không “pass”. Tách trạng thái code/CI khỏi nghiệm thu thực tế; phần thiết bị/cloud chưa chạy luôn giữ chưa kiểm chứng.
