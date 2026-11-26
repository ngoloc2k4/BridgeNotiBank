# BridgeNotiBank — Kế hoạch dự án mới

Ngày lập/cập nhật: 26/11/2026. Bản sửa sau review và quyết định local trong ngày / D1 theo tháng / Telegram dài hạn. Đây là dự án độc lập, chưa có mã ứng dụng hoặc kết quả đo trên thiết bị. Không kế thừa cấu hình, dữ liệu hay kiến trúc dự án khác.

**Ưu tiên tiếp theo là kiểm chứng POS ở Phase 0, chưa xây ứng dụng đầy đủ.** Yêu cầu sản phẩm, phương án kỹ thuật và các quyết định chờ benchmark được phân biệt trong file này.

## 1. Yêu cầu đã xác nhận

- Một ứng dụng, cài APK trực tiếp, Android 7.0+ (`minSdk = 24`).
- Đúng ba chế độ: **Gửi / Nhận / POS**, mỗi thiết bị chỉ hoạt động một chế độ.
- Đọc notification của app ngân hàng được chọn qua Notification Access; không Accessibility, không đọc SMS.
- Không lưu, chuyển tiếp, hiển thị hoặc đọc TTS nội dung OTP.
- Regex tùy chỉnh theo từng app; có preset TPBank/ShinhanBank khi đã kiểm tra mẫu thực tế.
- Gửi và Nhận có TTS bật/tắt riêng. **POS không TTS** theo xác nhận của người dùng, không coi là quyết định mở.
- **Bổ sung đã xác nhận sau review:** Gửi/Nhận/POS đều có Ting Ting bật/tắt riêng; backup Telegram Group theo tháng, export CSV/JSON và báo cáo tháng, kiểm tra backup trước khi dọn dữ liệu.
- **Đã chốt Cloudflare D1 là nơi lưu dữ liệu giao dịch trên cloud**, theo tháng; chuyển tháng export/kiểm chứng backup Telegram rồi dọn đúng tháng cũ. Không dùng Durable Objects SQLite làm event store song song.
- **Local không lưu lịch sử giao dịch.** Chỉ giữ hàng đợi/metadata kỹ thuật thật sự cần trong ngày; qua ngày mới dọn trước khi xử lý tiếp. Cấu hình, regex và credential ghép máy được giữ, không xóa hàng ngày.
- Telegram Group lưu archive dài hạn; dữ liệu tháng mới tiếp tục vào D1, không reset toàn bộ database/tài khoản.
- Credential bot/API/Firebase/Cloudflare được nhập thủ công qua UI, không nhúng mã nguồn hoặc APK; repo dự kiến public sau khi hoàn tất. UI phải tách thiết lập quản trị và credential máy nhận.
- Khóa ký dev chỉ giữ Base64 trong GitHub Actions Secrets đã mã hóa bởi GitHub; không commit/cache hoặc giữ keystore local. Base64 tự nó không phải mã hóa bảo mật.
- Máy Nhận hiển thị bản tin máy Gửi đã chuyển đi.
- POS hiện popup đè lên app khác bằng quyền hiển thị trên ứng dụng khác.
- POS: Android 7, RAM 1 GB, chỉ khoảng **75 MB RAM khả dụng thêm**, ROM 4 GB, có Google Play services, luôn sáng màn hình.

Mặc định đề xuất: một máy Gửi ghép được nhiều máy Nhận/POS; ghép bằng mã dùng một lần; rule xác định tiền vào/ra, không coi mọi thông báo là tiền vào.

## 2. Kiến trúc đề xuất

**Kotlin native + XML Views; Cloudflare Worker + D1; thử FCM cho Nhận/POS trước.** D1 là nguồn dữ liệu chuẩn theo tháng, Telegram là archive dài hạn. App không giữ bản sao lịch sử dài hạn; dữ liệu local cần cho vận hành chỉ có thời hạn trong ngày theo mục 6.

FCM là dịch vụ bổ sung của Firebase/Google, không phải chức năng Cloudflare. Nó dùng kết nối Google Play services có sẵn để giảm nhu cầu app POS giữ kết nối riêng. RAM thực tế của SDK vẫn phải đo trước khi chốt.

```mermaid
flowchart LR
    B[App ngân hàng được chọn] --> L[NotificationListenerService]
    L --> G[Lọc OTP và dữ liệu nhạy cảm]
    G --> R[Regex và kiểm tra giao dịch]
    R --> O[Hàng đợi Gửi trong ngày]
    R --> TS[TTS Gửi nếu bật]
    O -->|HTTPS| W[Cloudflare Worker]
    W --> D[D1: dữ liệu tháng hiện hành]
    D --> F[FCM]
    F --> N[Nhận: tiếp nhận và TTS tùy chọn]
    F --> P[POS: notification và popup]
    N -->|ACK| W
    P -->|ACK| W
    D --> T[Telegram realtime tùy chọn]
    D --> A[Backup Telegram theo tháng]
```

- Backend ghi bền vững trước khi xác nhận, có trạng thái nhận riêng từng thiết bị.
- Phase 0 kiểm tra callback FCM để app tiếp nhận/checkpoint kỹ thuật trong ngày và tạo popup lúc nằm nền; không chỉ thử thông điệp hiện khay rồi đợi bấm. Loại API/SDK cụ thể được chốt theo phiên bản hỗ trợ Android 7.
- Chọn API/SDK FCM còn hỗ trợ Android 7 lúc triển khai; ghim phiên bản, kiểm thử đúng callback/hành vi nền của phiên bản đó.
- Không cần phát hành Play Store để nhận FCM; phải kiểm tra Play services trên POS tương thích và đăng ký được.
- Phương án FCM ưu tiên không mở socket/polling riêng hay service giữ sống 24/7 trên POS; chỉ chốt sau Phase 0.
- Chưa tạo bot/tài khoản, triển khai cloud hay viết app trong bước lập kế hoạch.

### Payload FCM: phải so sánh hai biến thể

| Biến thể | Nội dung push | Lợi ích và chi phí phải đo |
|---|---|---|
| A — event tối giản | ID, phiên bản, sequence, ngân hàng, tiền, hướng, thời gian; chỉ dữ liệu đã lọc | Có thể tạo popup ngay sau tiếp nhận/checkpoint trong ngày; Google nhận các trường đó; vẫn cần API replay/ACK |
| B — tín hiệu | ID/cursor gợi ý, không số tiền/nội dung giao dịch | Giảm dữ liệu giao dịch qua Google; phải fetch API trước popup, tăng request/độ trễ và thêm khả năng fetch thất bại |

Không chọn B chỉ vì payload nhỏ hơn và không cho rằng nó tự làm ACK/replay tốt hơn; cả hai dùng chung giao thức bền vững. B phải có vòng đời xử lý hợp lệ nếu fetch vượt thời gian callback; không thả coroutine/request bất đồng bộ rồi trả callback và hy vọng process còn sống. Nếu cần bộ lập lịch công việc, đo cả dependency và thời gian khởi chạy. Không gửi notification mơ hồ liên tục chỉ để giữ mức ưu tiên push.

Dùng cùng dữ liệu giả/kịch bản để đo RAM, độ trễ, tỷ lệ app tiếp nhận và số request của A/B trên POS. Ghi rõ API, SDK, loại thông điệp và payload được dùng. Đây là phép so sánh kỹ thuật, không chạy đồng thời hai tuyến trên thiết bị production.

### Telegram và Cloudflare thuần

| Phương án | Phạm vi đề xuất |
|---|---|
| Cloudflare + FCM | Luồng chính app Nhận/POS, ACK, replay; phải đạt RAM/độ trễ trên POS thật |
| Telegram Bot API | Realtime là đầu ra tùy chọn; **backup tháng đã nằm trong phạm vi**, độc lập với realtime |
| Cloudflare + WebSocket | Thay thế nếu FCM không đạt; mỗi thiết bị chỉ bật một cách nhận |
| Telegram làm toàn bộ transport giữa các bản app | Thử nghiệm giao thức riêng trước khi cam kết |

Không coi `sendMessage` + nhiều máy cùng `getUpdates` là broadcast: `getUpdates` lấy cập nhật đến và xác nhận bằng offset, không có cursor độc lập cho từng POS cùng dùng một bot. Không giả định tin bot vừa gửi tự trở thành update đến của chính bot.

Nếu cần Telegram thuần, thử private channel và bot nhận riêng cho từng đích; xác minh tin do bot đăng có tạo `channel_post` đúng yêu cầu trên Bot API thực tế. Chỉ chốt sau khi chứng minh fan-out, replay, phân tách token và ACK. Bản đầu không cần cài Telegram hoặc tích hợp MTProto lên POS.

## 3. Ba chế độ và yêu cầu tắt hoàn toàn

| Thành phần | Gửi | Nhận | POS |
|---|---|---|---|
| Listener ngân hàng | Bật | Tắt | Tắt |
| Regex/preset | Bật | Không khởi tạo | Không khởi tạo |
| Hàng đợi giao dịch local trong ngày | Bật khi cần retry | Không lưu payload | Không lưu payload |
| Đăng ký FCM/kết nối nhận | Tắt | Bật | Bật |
| Lịch sử giao dịch trên máy | Không lưu; xem D1 khi có mạng | Không lưu; xem D1 khi có mạng | Không lưu; chỉ popup và trạng thái |
| TTS engine | Khi bật TTS | Khi bật TTS | Không khởi tạo |
| Ting Ting | Bật/tắt riêng | Bật/tắt riêng | Bật/tắt riêng, âm ngắn cục bộ |
| Overlay/service overlay | Tắt | Tắt ở bản đầu | Chỉ khi đang hiện popup |

Nhận/POS dùng chung bộ nhận nhưng chỉ khởi tạo bộ hiển thị của chế độ đang chọn. Không có ba service độc lập chạy chờ.

Triển khai ban đầu chỉ cần một `ModeController`, các hàm start/stop và generation counter. Các bước dưới đây là yêu cầu hành vi cần test, không yêu cầu framework lifecycle nhiều tầng, retry framework riêng hoặc process riêng từng mode.

Quy trình chuyển mode:

1. Khóa chuyển đồng thời, lưu trạng thái đang chuyển để phục hồi sau crash.
2. Tăng `modeGeneration`, ngừng nhận công việc mới của mode cũ.
3. Hủy callback/task/retry/kết nối cũ; dừng service, gỡ overlay, dừng/giải phóng âm Ting Ting; `stop()` và `shutdown()` TTS.
4. Rời Gửi: unbind và disable component listener; callback đến muộn phải kiểm tra mode/generation trước khi lấy nội dung.
5. Rời Nhận/POS: bỏ subscription backend, tắt auto-init FCM, xử lý hủy đăng ký theo SDK và disable component chỉ dành cho nhận khi phù hợp. Push đến muộn không được xử lý, ghi checkpoint, hiện, phát Ting Ting/TTS hoặc ACK cho event của mode đã tắt; ACK đã gửi đi trước khi đổi mode có thể hoàn tất phía server.
6. Lưu mode mới, chỉ khởi tạo tài nguyên mode đó; vào Gửi chỉ bind khi đã được cấp Notification Access.
7. Khởi tạo/quyền lỗi thì dừng vận hành và báo UI, không bật đồng thời hai mode. Dừng là trạng thái vận hành, không phải mode thứ tư.

Hàng đợi Gửi cũ chỉ tạm dừng **trong cùng ngày**; quay lại Gửi thì retry bằng ID cũ. Qua ngày mới phải dọn cả tin chưa lên D1, không giữ nhiều ngày để chờ đổi mode. Request đã lên mạng có thể hoàn tất phía server; đổi mode không thu hồi gói tin đã gửi.

Nhận ↔ POS là hai UX trên cùng quyền nhận: nếu credential/subscription còn hợp lệ thì không cần pair lại; đổi generation, dừng tác dụng phụ cũ rồi dùng giao diện mới. Chuyển sang Gửi phải có quyền gửi phù hợp, không tự nâng quyền credential nhận. POS có vị trí/thời lượng popup, Ting Ting bật/tắt và nút test; không có lịch sử 50 tin local.

Tắt mode là ngừng hoạt động **cấp app**. Không đòi kết nối chung Google Play services biến mất; token/SDK có thể còn trong hệ thống. Phải kiểm thử disable/re-enable và token đổi, không coi bộ nhớ dịch vụ chung là service ngân hàng còn chạy.

“Tắt hoàn toàn” nghiệm thu bằng không còn service, timer, kết nối, worker, TTS hoặc callback gây tác dụng phụ của mode tắt. Không hứa 0 byte RAM cho code đã nạp trong cùng process. Nếu tài nguyên vẫn bị giữ sau chuyển mode, đo và đánh giá khởi động lại process có kiểm soát; chưa tạo process riêng mỗi mode.

## 4. Notification, regex và loại OTP

Luồng xử lý:

```text
Mode/generation → package được chọn → bỏ summary/bản trùng
→ văn bản cần thiết trong bộ nhớ tạm → rào chắn OTP/xác thực
→ regex đúng package → kiểm tra số tiền/tiền tệ/hướng/trường cho phép
→ sự kiện tối giản → hàng đợi Gửi trong ngày nếu cần → gửi/Ting Ting/TTS
```

Notification Access là quyền của hệ điều hành, không phải quyền riêng từng ngân hàng. App tự bỏ package ngoài danh sách trước khi lấy nội dung. Android cũ không cho yêu cầu hệ điều hành tuyệt đối không giao notification OTP cho listener; raw content chỉ xử lý transient trong RAM và bị loại trước parser giao dịch, persistence, relay, hiển thị hoặc TTS khi nhận diện xác thực/OTP. Không ghi raw content vào DB, file, log, crash report hoặc mạng; không thu thập hay khai thác OTP. Không thể cam kết listener chưa từng nhận bytes OTP trong bộ nhớ.

Rule gồm tên, package, pattern, ánh xạ capture group, định dạng tiền và hướng giao dịch. Một package có nhiều rule theo ưu tiên, chỉ một kết quả hợp lệ cho một phiên bản notification. Có màn hình thử với mẫu đã che thông tin riêng, xem capture/lý do loại; import/export JSON có phiên bản, không kèm token.

Ưu tiên RE2/J để tránh backtracking làm treo máy Gửi; kiểm tra phiên bản chạy được Android 7, mức tăng APK/RAM, capture mapping và các pattern preset trước khi ghim dependency. Không hỗ trợ lookaround/backreference; bản đầu dùng chỉ số capture group. Giới hạn đầu vào/pattern/số rule/hàng đợi, chạy ngoài main thread. Không dùng timeout coroutine quanh Java Regex như bảo đảm dừng regex đang chạy; giảm dependency không được đánh đổi rào chắn với pattern do người dùng nhập.

Quy tắc an toàn dữ liệu:

- Rào chắn OTP, mã xác thực, đăng nhập, đặt lại mật khẩu, PIN độc lập với regex người dùng; rule không được tắt rào chắn.
- Chỉ chấp nhận kết quả giao dịch có cấu trúc. Không có rule chuyển nguyên văn khi không khớp.
- Nội dung trộn giao dịch/xác thực hoặc không phân loại chắc chắn: bỏ toàn bộ.
- Không log/lưu lịch sử/gửi Telegram/đưa crash report hay tự lưu fixture từ notification thô.
- Mặc định chỉ gửi tên ngân hàng, tiền, hướng, thời gian, tài khoản đã che. Không gửi/đọc memo tự do mặc định.
- Mã giao dịch chỉ thêm khi có validator riêng; không coi mọi chuỗi 4–8 chữ số là OTP vì có thể là số tiền.
- Cấu hình rõ dấu chấm/phẩy hàng nghìn/thập phân; không dùng `Float`/`Double` lưu tiền. VND dùng số nguyên đồng; tiền khác dùng số nguyên đơn vị nhỏ nhất và scale.
- Pattern lỗi, dữ liệu quá giới hạn, tiền mơ hồ: bỏ và tăng bộ đếm lý do, không fallback raw text.
- Bộ lọc không thể chứng minh nhận diện mọi OTP bằng regex; giữ nguyên tắc bỏ khi không chắc và kiểm thử mẫu thực.
- Nội dung bị Android che trước khi listener nhận không được tìm cách khôi phục.

Preset TPBank/ShinhanBank chỉ phát hành sau kiểm tra mẫu tiền vào, tiền ra, OTP và notification cập nhật. Không tự giả định format ngân hàng chưa quan sát.

### Một event hợp lệ cần gì

Chỉ tạo event để lưu/chuyển khi: đúng mode và package được chọn; một rule khớp rõ ràng; amount dương trong miền hợp lệ; currency/scale và direction xác định; timestamp có nguồn rõ; qua rào chắn OTP; có phiên bản rule và event ID. Currency/direction có thể được khai báo cố định trong rule, không tự suy diễn khi thiếu.

`observedAt` là lúc listener quan sát, không giả làm thời gian giao dịch của ngân hàng. Nếu có thời gian từ nội dung thì lưu riêng `occurredAt` và nguồn; server cấp `acceptedAt` khi ghi nhận. Đồng hồ máy lệch không được âm thầm đổi chiều giao dịch, tháng lưu hoặc làm mất event. Kết quả parse thiếu trường chỉ tăng bộ đếm lý do; không lưu raw text chờ xử lý.

## 5. Sự kiện, chống trùng và ACK

Ví dụ cấu trúc, không phải dữ liệu ngân hàng thực:

```json
{
  "schemaVersion": 1,
  "eventId": "uuid-created-on-sender",
  "senderId": "device-id",
  "sourcePackage": "selected.package",
  "bankLabel": "TPBank",
  "direction": "credit",
  "amountMinor": "150000",
  "currency": "VND",
  "scale": 0,
  "accountMasked": "***1234",
  "observedAt": "2026-11-26T10:30:00+07:00",
  "ruleVersion": 1
}
```

- Tạo ID ổn định trước lần gửi đầu; hàng đợi Gửi cần retry chỉ lưu sự kiện đã chuẩn hóa trong ngày. D1 xác thực sender từ credential, không tin ID tự khai.
- D1 ghi event + pending từng đích atomically trước khi trả thành công; có `serverSequence` cho cursor/replay, không suy thứ tự từ giờ điện thoại.

Hai lớp chống trùng độc lập:

- **Transport:** D1 unique `(senderId, eventId)`, payload khác cùng ID bị từ chối; ACK/state từng đích ở D1. App dùng receipt ID/metadata kỹ thuật trong ngày để chặn callback lặp, không lưu bản sao lịch sử payload ở Nhận/POS.
- **Nguồn notification:** theo vòng đời key/post/update/remove và trường giao dịch, ưu tiên mã giao dịch đã kiểm chứng. Update chỉ thêm số dư không mặc định thành event mới; cùng key có thể được tái dùng. Metadata dedup nguồn cũng chỉ giữ trong ngày.
- Hai giao dịch cùng tiền vẫn phải đủ hai event; không gộp chỉ theo amount/thời gian/fingerprint toàn văn. Nội dung hoàn toàn giống và thiếu chứng cứ phân biệt phải ghi rõ hạn chế preset.
- Bind lại, đổi rule, dọn ngày hoặc restart không được tự quét toàn bộ notification cũ rồi coi là tin mới. Dedup nguồn không thay thế idempotency của transport.

| Trạng thái | Điều đã được chứng minh |
|---|---|
| Chờ gửi trong ngày | Máy Gửi đang giữ event ở hàng đợi tạm, chưa chắc D1 có |
| D1 đã lưu | Event + pending đã commit trên cloud |
| Push đã nhận yêu cầu | FCM nhận yêu cầu, chưa chứng minh app đích nhận |
| Thiết bị đã tiếp nhận | App kiểm tra payload và ghi receipt kỹ thuật trong ngày rồi ACK; không ngụ ý lưu lịch sử giao dịch dài hạn |
| Đã tạo notification/popup | App tạo phần hiển thị, không khẳng định người đã nhìn thấy |
| Đã mở | Người dùng bấm mở tin; đóng popup không tính đã mở |
| TTS hoàn tất | Engine báo đọc xong, không khẳng định người đã nghe |
| Telegram đã chấp nhận | Bot API thành công, chưa đồng nghĩa backup đã được kiểm chứng |

ACK có ID/recipient/generation, retry được trong ngày; cloud giữ trạng thái bền vững. Không ghi trạng thái “đã lưu local giao dịch” ở Nhận/POS. Crash giữa tiếp nhận và popup/âm có thể làm thiếu hoặc lặp tác dụng phụ; không hứa exactly-once. Tin đã commit D1 vẫn còn cho truy vấn/replay trong kỳ lưu.

### Thứ tự và tác dụng phụ

Luồng thống nhất: **kiểm mode/ngày và event → receipt/checkpoint trong ngày → system notification → popup POS nếu có quyền**. Ting Ting chạy độc lập với kết quả tạo popup, không phát hai lần qua cả sound notification và bộ phát riêng. Nếu có TTS, tiếng ngắn đi trước câu đọc.

D1 cấp thứ tự lúc nhận, không phải thứ tự giao dịch thật tại ngân hàng. FIFO cho các event sẵn sàng; không nhảy cursor tới sequence lớn nhất từ push đảo thứ tự rồi bỏ qua khoảng thiếu. Cursor/checkpoint local chỉ thuộc ngày hiện hành; D1 giữ per-device ACK/cursor làm mốc đồng bộ lại.

Queue popup/âm có giới hạn trong RAM; đầy thì gộp tiếng hoặc số tin, không xóa event cloud. Payload hiển thị giải phóng khi đóng/xong; không tạo history DB trên POS. Xem lịch sử bằng API D1 khi có mạng, chỉ render RAM và không cache HTTP/disk. Tháng đã dọn xem file Telegram, không tải archive về app POS để giữ local.

## 6. Local trong ngày, offline và chính sách FCM

### Ranh giới lưu dữ liệu đã chốt

| Nơi lưu | Nội dung | Vòng đời |
|---|---|---|
| RAM Nhận/POS | Payload đang xử lý, card/queue hiển thị | Giải phóng sau xử lý/đóng, không lịch sử local |
| Local kỹ thuật Nhận/POS | Receipt ID, trạng thái tác dụng phụ/ACK chờ, cursor nếu cần | Chỉ ngày hiện hành; không lưu bank/amount/memo làm lịch sử |
| Local máy Gửi nếu cần | Outbox đã chuẩn hóa để retry, ID/dedup nguồn | Chỉ trong ngày; D1 xác nhận thì xóa payload khỏi outbox sớm |
| D1 | Event, sequence, pending, ACK từng đích | Theo tháng; backup kiểm chứng rồi dọn đúng tháng cũ |
| Telegram Group | CSV/JSON/report/manifest archive | Lưu dài hạn, không tự xóa theo vòng tháng D1 |
| Cấu hình/credential | Mode, regex, thiết lập âm/popup, ghép máy, secret bảo vệ bằng Keystore | Giữ qua ngày; không phải lịch sử giao dịch, chỉ xóa khi reset/revoke |

**“Một ngày” là ngày lịch 00:00–24:00 theo `Asia/Ho_Chi_Minh`, không phải rolling 24 giờ.** Ví dụ event 23:59 không được giữ local đến 23:59 hôm sau. Ngày hết hạn gắn lúc tạo event/checkpoint, retry hay đổi mode không gia hạn.

- Một daily store nhỏ chỉ khởi tạo nếu cần, giới hạn cả row/byte. Chặn tràn bằng báo lỗi/tạm ngừng tiếp nhận mới phù hợp; không âm thầm loại hàng đợi chưa gửi để nhường chỗ. Không thêm lịch sử 50 tin local.
- Trước mọi đọc/ghi/retry/callback/display và khi app start/resume/boot/đổi ngày, kiểm day key dưới cùng khóa với thao tác store; rollover tăng generation, hủy task/âm/popup cũ, dọn store cũ rồi mới nhận công việc ngày mới. Callback đến muộn không được ghi ngược ngày cũ.
- Khi app đang chạy thì dọn lúc qua ngày; đặt lịch cleanup phù hợp nhưng không service/wake lock/exact alarm chỉ để dọn. Nếu OS dừng app hoặc máy tắt, không hứa bytes được xóa đúng 00:00: lần chạy đầu sau đó phải dọn **trước truy cập dữ liệu**. Thay ngày/timezone và reboot phải được test, không kéo dài hạn do đổi múi giờ máy.
- Dọn payload cả file/DB/sidecar/cache do app quản lý và notification giao dịch cũ khi app có thể chạy; cấu hình/credential đặt riêng. Không coi xóa row là chứng minh mọi byte SQLite/WAL đã biến mất, không hứa xóa pháp chứng trên flash. Không sao lưu tự động daily store sang Android backup/device transfer.
- Cửa sổ notification hệ thống đã hiện có thể giữ nội dung phía OS; app dọn cùng rollover khi được chạy, không coi đây là lịch sử do app quản lý hoặc cam kết xóa cả dữ liệu của ngân hàng/Google.
- **Hệ quả của retention trong ngày:** event Gửi chưa commit D1 trước rollover sẽ bị bỏ cùng hàng đợi cũ. Không thể phục hồi nó từ cloud nếu cloud chưa từng nhận. Chỉ giữ bộ đếm không chứa dữ liệu riêng về số tin đã hết hạn, không hứa giữ offline nhiều ngày.
- Retry qua response timeout dùng ID cũ khi còn trong ngày. Request đã rời app trước rollover có thể commit D1 sau đó và thuộc tháng `acceptedAt`; callback không được tái lưu payload ngày cũ. D1 idempotency xử lý việc đã nhận nhưng app mất phản hồi.
- Hủy ACK chờ ngày cũ không xóa event D1. Ngày mới sync trạng thái đích từ D1; event lịch sử/replay không được tự phát lại âm/popup. Nếu API không truy cập được sau reset checkpoint thì giữ trạng thái cần sync, không mặc định mọi push lịch sử là tin mới.

### Offline và ưu tiên push

- Sender retry có backoff/jitter và giới hạn trong ngày. Nhận/POS không dùng daily store thay event store; D1 là nguồn chuẩn cho lịch sử và dữ liệu thiếu.
- Mỗi event giao dịch độc lập, không dùng chung collapse key làm ghi đè. TTL push là thời hạn tín hiệu, không phải thời hạn xóa event D1. Backend retry push có backoff/lần thử/hạn cuối; hết hạn vẫn có trạng thái và truy vấn D1 trong kỳ lưu.
- Thử ưu tiên phù hợp API/SDK đã chọn: tin mới cần thông báo người dùng nhìn thấy có thể dùng high/loại user-visible tương ứng; sync nền, receipt, báo cáo và replay tin cũ dùng normal/background phù hợp. Không mặc định mọi message high vô thời hạn; thử token, permission và hành vi bị giảm ưu tiên.
- A mang event tối giản vẫn chỉ là bản giao qua push; D1 mới là nguồn chuẩn. B chỉ ID phải fetch hợp lệ trước tiếp nhận/hiển thị. Cả hai có cursor/ACK, không phụ thuộc chỉ payload FCM.
- Khi mở app, token đổi, có tín hiệu sync hoặc nghi thiếu push: fetch phân trang theo trạng thái đích/cursor D1; chỉ tiến cursor sau khi xử lý đúng trang. Không polling liên tục trên POS; không hứa nhận ngay khi mạng/Play services lỗi.
- Ngưỡng coi tin cũ, TTL, giới hạn row/byte/retry chốt từ Phase 0 và test rollover; không tái dùng số 1 giờ/2 phút như quyết định đã duyệt. Không bỏ event cloud chỉ vì không còn đủ mới để phát âm.

## 7. Popup POS, Ting Ting và TTS

Popup POS:

- Xin `SYSTEM_ALERT_WINDOW` qua Settings, kiểm tra lại trước mỗi popup.
- Android 7 dùng window type trước API 26 phù hợp; Android 8+ dùng `TYPE_APPLICATION_OVERLAY`.
- Card nhỏ: ngân hàng, số tiền lớn, chiều giao dịch, thời gian, nhãn máy Gửi, nút đóng/xem.
- Không lấy focus nhập liệu, không phủ lớp toàn màn hình trong suốt chặn app bán hàng.
- Tùy chỉnh vị trí/thời lượng, mặc định 10 giây. Một card mỗi lúc; burst có queue giới hạn hoặc số tin mới.
- Checkpoint receipt trong ngày rồi tạo system notification; overlay là phần bổ sung. Không ghi payload thành lịch sử local. Đóng popup không có nghĩa event đã đọc; Ting Ting không phụ thuộc overlay thành công.
- Service sống theo popup, gỡ window/tự dừng khi xong; không wake lock dài hạn.
- Nhãn nguồn rõ ràng, không giả danh app ngân hàng. Mất quyền overlay vẫn tiếp nhận/notification nếu được phép; lịch sử giữ ở D1, ACK đúng phần thực hiện.
- App đích có thể chặn overlay; cửa sổ hệ thống/màn hình khóa/ROM hạn chế cũng có thể ngăn popup. Phải thử trên đúng app POS; không hứa nổi trên mọi cửa sổ.

Ting Ting cả ba mode:

- Bật/tắt độc lập trên từng máy và độc lập với TTS; dùng âm ngắn cục bộ, không tải file khi nhận tin. Chọn cách phát nhẹ sau đo POS, không khởi tạo TTS để tạo tiếng Ting Ting.
- Gửi: báo khi event hợp lệ đã vào hàng đợi trong ngày, không ngụ ý D1/đích đã nhận. Nhận/POS: báo khi event mới được tiếp nhận/checkpoint trong ngày. Retry/replay không phát lại; hết ngày dừng queue âm cũ.
- Nếu cùng bật Ting Ting và TTS thì tiếng báo ngắn đi trước câu đọc, tránh tự phát chồng; xử lý audio focus/âm lượng. Khi burst có thể gộp tiếng; lịch sử chuẩn ở D1, không thêm history local.
- Âm notification ngân hàng gốc vẫn do ngân hàng/hệ điều hành quản lý. Không can thiệp tắt âm gốc trong phạm vi hiện tại; người dùng có thể nghe cả âm gốc và Ting Ting nếu cùng bật.
- Thử khi app bán hàng đang phát âm; không làm mất focus nhập liệu hoặc giữ audio resource sau chuyển mode.

TTS Gửi/Nhận:

- Mặc định tắt, bật độc lập mỗi máy; POS không có TTS engine.
- Dùng Android `TextToSpeech`, kiểm tra tiếng Việt/voice offline có sẵn.
- Dựng câu từ trường chuẩn hóa, ví dụ “TPBank, nhận một trăm năm mươi nghìn đồng”; không đọc raw text/memo mặc định.
- Tốc độ, âm lượng, thử giọng bằng dữ liệu giả; queue giới hạn, chống lặp, audio focus/cuộc gọi/lỗi thiếu voice.
- Tắt TTS/đổi mode hủy câu, xóa queue, shutdown engine; đo cả process engine hệ thống trên máy Gửi/Nhận.

## 8. RAM và dung lượng POS

**Nghiệm thu theo tác động trên POS thật, chưa khóa một ngưỡng PSS từ ước đoán.** 75 MB trống không phải RAM được OS dành riêng cho app.

| Điều cần đạt | Cách đánh giá |
|---|---|
| App bán hàng tiếp tục hoạt động | So sánh trước/sau cài, trong burst/popup/Ting Ting; không xuất hiện kill, ANR hoặc giật tăng có thể tái hiện do app cầu nối |
| RAM không tăng dần | Đo nhiều chu kỳ nhận/đóng popup/chuyển mode, sau thu gom và idle; ghi xu hướng/PSS hệ thống, không chỉ một ảnh chụp |
| Nhận lúc process không còn resident | Gửi từ trạng thái nền/process đã bị thu hồi; OS được thu hồi app khi không dùng |
| Độ trễ dùng được | Đo từ gửi tới tiếp nhận/checkpoint, notification, popup, âm và ACK riêng; mục tiêu thử p95 khoảng 5 giây khi mạng ổn, chưa phải SLA |
| Dung lượng có trần | Không history payload/50 tin local; daily metadata có trần row/byte, dọn rollover; không cache file archive tháng |

Các số cũ idle 30–35 MB, popup khoảng 50 MB, peak dưới 60 MB chỉ là mốc tham khảo để so phương án, không phải điều kiện Go/No-Go. APK dưới 10 MB là mong muốn phụ. Ngưỡng tài nguyên chấp nhận được chốt từ baseline có app bán hàng/Play services đang chạy và số đo cold receive/burst thực tế; ghi cả CPU, storage và khả năng công cụ đo bỏ sót đỉnh ngắn.

Stack giữ nhẹ: Kotlin + XML/ViewBinding, một APK ba mode và một process mặc định; chỉ AndroidX cần thiết. SQLite framework chỉ khi cần daily outbox/receipt kỹ thuật; không database lịch sử payload trên Nhận/POS. SharedPreferences/Keystore cho cấu hình/credential giữ riêng qua ngày; chưa Room/Hilt. HTTPS qua API nền tảng/client nhỏ đã đo, JSON dùng `org.json`; chưa Retrofit/Gson chỉ cho một payload. Không Compose/Flutter/React Native/WebView ở bản đầu.

Lazy init theo mode; FCM auto-init tắt mặc định, chỉ đăng ký ở mode nhận. Kiểm tra merged manifest để loại provider/SDK tự khởi tạo không cần thiết. Không Analytics/Crashlytics/quảng cáo trong MVP; R8/resource shrinking; không QR scanner/camera trên POS, dùng mã ghép nhập tay.

Nếu FCM không đạt: đo Cloudflare WebSocket tối giản trên cùng máy, tính cả service duy trì; chỉ thay khi thật sự đạt RAM/độ trễ/độ ổn định, không mặc định nó nhẹ hơn.

## 9. Backend, quyền và giới hạn nền

- Worker xử lý API, push, Telegram và lịch; **D1 là database đã chọn** cho event/state/archive metadata. Kiểm thử cách triển khai idempotency/ACK/cursor/retry/snapshot và quota, không tiếp tục coi chọn database là việc đang mở.
- Database giữ event lõi bất biến, đích/ACK, pending delivery và archive manifest/state. Luồng realtime và archive tách trạng thái, dùng chung nguồn dữ liệu; archive lỗi không chặn nhận/gửi, quota/storage cạn phải báo rõ.
- D1 có batch transactional và Sessions API, nhưng không tự thành queue: event + pending phải ghi atomically; retry worker dùng claim có hạn/điều kiện SQL/unique constraint. Không giữ transaction qua request FCM/Telegram; nếu dùng replica thì bảo đảm read-after-write/cursor.
- Event/state chuẩn chỉ ở D1, không hàng đợi production chỉ trong RAM Worker; không thêm DO SQLite event store. WebSocket chỉ được xem lại nếu Phase 0 thất bại và phải chứng minh nhu cầu dịch vụ điều phối kết nối riêng.
- Credential theo máy/vai trò/phạm vi nhóm; POS chỉ đọc/ACK, không phát giao dịch. Mã ghép hết hạn, giới hạn thử, thu hồi từng máy.
- Token thiết bị bảo vệ dựa trên Android Keystore. Khóa FCM server/service account và token bot trong server secrets, không APK/export/log.
- HTTPS, dữ liệu tối thiểu và hạn lưu. Mặc định không tuyên bố E2EE; cloud thấy payload tối giản. E2EE cần thiết kế khóa riêng nếu bổ sung.
- Schema/giới hạn kích thước/tốc độ/idempotency; không API nhận notification thô; history/ACK phân trang/batch giới hạn.
- Lỗi rõ: xác thực, subscription cũ, quota cloud, push token, quá hạn, hết dung lượng. Không ghi database theo heartbeat.
- Cloudflare có hạn mức theo gói; vượt có thể thất bại. Đo request/read/write trước kết luận miễn phí đủ dùng.
- Nếu WebSocket cần DO để điều phối kết nối/Hibernation, đó là dịch vụ bổ sung phải đánh giá riêng, không tự chuyển nguồn dữ liệu khỏi D1. Hibernation phía server không giúp Android vượt Doze/process kill.

### Pairing tối thiểu

1. Chủ hệ thống khởi tạo máy Gửi/quyền quản lý nhóm bằng kênh bootstrap đã xác thực; không có API công khai cho tự xưng làm chủ nhóm.
2. Máy Gửi đã xác thực tạo mã ghép ngắn hạn, dùng một lần, gắn nhóm và vai trò được phép. Backend giới hạn lần thử; không đưa credential dùng lâu dài vào mã.
3. Nhận/POS nhập mã, gửi tên máy/vai trò và định danh cần thiết; chỉ tạo yêu cầu chờ, chưa được đọc sự kiện.
4. Máy Gửi xác nhận tên/vai trò; server mới cấp credential riêng, scope nhóm/thiết bị, và đánh dấu mã đã dùng. Hai người cùng dùng mã không cùng nhận quyền.
5. App lưu credential an toàn; đăng ký push token gắn thiết bị và generation hiện hành. Đổi FCM token không biến nó thành credential đăng nhập.
6. Có danh sách máy và thu hồi từng máy. Revoke chặn API, subscription và gửi mới; payload đang trên đường có thể đã rời server. Không tuyên bố thu hồi được dữ liệu đã gửi/lưu trước đó. Cài lại/đổi vai trò phải thực hiện cập nhật quyền phù hợp.

Backend lưu hash credential nếu dùng bearer token; mỗi request kiểm tra active/revoked và scope. Không dùng một shared token cho sender, phone receiver và POS. Pairing timeout/lỗi mạng không được để thiết bị có quyền một phần.

Quyền: Internet cả ba; Notification Access chỉ Gửi; overlay chỉ POS; notification runtime Android 13+ theo chức năng. FGS/type chỉ khi phù hợp công việc và phiên bản OS; tự hoạt động sau reboot bổ sung sau kiểm thử và sau mở khóa.

Không AccessibilityService, SMS, danh bạ, đọc màn hình, quyền thực hiện giao dịch. Máy low-RAM Android 10 trở xuống có thể không được cấp/bind NotificationListenerService: ảnh hưởng **máy Gửi**, không phải POS chỉ nhận. Không đọc được giao dịch không có notification, bị che hoặc đổi format chưa có rule.

APK ngoài Play Store vẫn chịu hạn chế OS mới: background start, FGS/type, notification, overlay. Không dùng `dataSync` vô hạn để giữ sống. Nhận lúc tắt màn hình cần test Doze/OEM; FGS/WebSocket không tự bảo đảm mạng trong Doze. Force-stop có thể cần mở lại app mới nhận; health screen hướng dẫn khôi phục.

## 10. Backup Telegram theo tháng — phạm vi đã xác nhận

Workflow D1 độc lập với realtime: **chốt tháng cũ → export CSV/JSON/report → upload Telegram Group → tải lại kiểm tra → xác nhận → dọn đúng tháng cũ**. Telegram là nơi lưu lâu dài; không xóa archive theo vòng làm mới D1.

“Làm mới sau một tháng” là theo **tháng lịch**, không TTL 30 ngày trượt: tháng mới bắt đầu ghi phân vùng logic/kỳ mới trong cùng D1; không drop/truncate database và không xóa cấu hình/thiết bị/receipt archive. Tháng cũ chỉ dọn sau kiểm chứng và các pending chưa hết hạn đã xử lý. Backup lỗi thì tháng cũ tạm còn trong D1, tháng mới vẫn nhận bình thường; không hứa D1 luôn chỉ có đúng một tháng khi archive lỗi.

Archive lỗi không ngừng push; retention local một ngày không phụ thuộc backup cloud và không được tự kéo dài để chờ Telegram.

### Ranh giới tháng và snapshot

- Đề xuất kỳ archive theo `acceptedAt` do server cấp, timezone `Asia/Ho_Chi_Minh`, khoảng `[đầu tháng, đầu tháng kế tiếp)`, quy đổi thành biên UTC. Đây là tháng hệ thống nhận event, không giả làm tháng hạch toán ngân hàng.
- Request đang trên mạng có thể commit D1 sang tháng mới và thuộc `acceptedAt`; vẫn giữ `observedAt`/`occurredAt` để nhận biết. Hàng đợi Gửi ngày cũ hết hạn phải dọn, không giả định app lưu offline tháng trước để gửi lại sau. Nếu cần báo cáo theo ngày ngân hàng, phải thiết kế chính sách đến muộn trước khi đổi cách chia kỳ.
- Chốt `archiveId` theo nhóm/tháng/phiên bản, biên kỳ và watermark; lõi event bất biến. Không đưa ACK đang thay đổi vào dữ liệu snapshot bất biến trừ khi lưu snapshot riêng của nó.
- Chạy bù được nhiều tháng thiếu; cron theo UTC chỉ kích hoạt kiểm tra/thực hiện từng phần có giới hạn. Không giả định cron đúng giờ hoặc chạy đúng một lần; lần sau đọc trạng thái để tiếp tục.

### Artifact và báo cáo

- JSON là bản dữ liệu chuẩn hóa dùng phục hồi; CSV để xem/xử lý; báo cáo tổng hợp số event và tổng tiền theo ngân hàng/hướng/currency/scale, không cộng các tiền tệ khác nhau. Đây là báo cáo từ notification đã thu nhận, không xác nhận sổ sách ngân hàng đầy đủ.
- Manifest ghi archive ID/schema, biên kỳ, watermark, số event, ID/sequence đầu-cuối, danh sách part, byte size, SHA-256 và tổng đối soát. Phân trang theo thứ tự ổn định; serialization/đóng gói xác định được để retry cùng part tạo lại đúng bytes.
- File lớn chia part dưới ngưỡng nhỏ hơn cả giới hạn upload/download Telegram và ngân sách Worker đã đo; không load cả tháng vào RAM. Không mặc định file upload được là bot tải lại kiểm được. Tài liệu Bot API hiện nêu sendDocument tới 50 MB nhưng getFile tải tới 20 MB; hạn part thực tế còn phải thấp hơn giới hạn runtime.
- Chặn CSV formula injection ở trường text; JSON giữ dữ liệu gốc đã chuẩn hóa. Không export OTP/raw notification, credential, FCM token hoặc secret bot.

### Upload, kiểm chứng và retry

- Trạng thái tối thiểu: `PREPARED → UPLOADING → VERIFYING → VERIFIED → CLEANUP_PENDING → CLEANED`; ghi tiến độ từng part và lỗi để lần sau tiếp tục. Partial failure không được chuyển `VERIFIED`.
- Gửi file vào Telegram Group riêng đã cấu hình quyền. Mỗi part lưu chat ID, message ID, file ID, kích thước và hash kỳ vọng. Không dùng `file_unique_id` làm địa chỉ tải.
- Tải lại qua Bot API, hash toàn bộ bytes và đối chiếu kích thước; kiểm số event/ID/tổng khớp snapshot, kiểm đủ JSON/CSV/report/manifest. Chỉ phản hồi thành công của `sendDocument` hoặc file name đúng chưa đủ điều kiện xóa DB.
- Sau khi có đủ file/manifest, lưu receipt hoàn tất có locator các file, upload/kiểm receipt; ghi trạng thái đã kiểm chứng trong DB. Giữ metadata/locator để tìm lại backup sau khi xóa event chi tiết.
- Timeout sau upload nhưng chưa có message ID là kết quả không rõ. Telegram không phải endpoint có idempotency key của dự án: retry có thể tạo file trùng. Chống bỏ sót bằng part ID/hash và manifest được xác nhận; không hứa tuyệt đối không có bản upload trùng.
- Telegram lỗi, mất quyền, thiếu file, hash lệch hoặc quota: giữ dữ liệu và báo chủ máy/nhóm; không âm thầm xóa để giải phóng chỗ. Telegram không có cam kết lưu vĩnh viễn; file/group bị xóa cần được phát hiện khi kiểm restore.

### Dọn dữ liệu và phục hồi

- Chỉ dọn event thuộc đúng snapshot/tháng đã `VERIFIED`, sau khoảng đệm được cấu hình; xóa batch có cursor. Không xóa “mọi dữ liệu cũ hơn hiện tại” bằng điều kiện thời gian rộng.
- Event còn pending delivery chưa hết hạn phải giữ; ghi lý do trì hoãn. ACK/state chỉ dọn theo phụ thuộc, không cascade xóa tin chưa giao.
- Giữ archive receipt/manifest và dấu chống gửi lặp trong cửa sổ retry/replay đã định nghĩa. Trước dọn phải chốt thời gian retry tối đa; event gửi lại sau cửa sổ đó không được âm thầm thành notification tiền mới.
- Crash lúc dọn phải chạy tiếp được; không chạm tháng mới/snapshot khác. Quyền backup không làm POS tự tải/lưu archive.
- Nghiệm thu restore JSON vào DB thử trống, đối chiếu count/ID/tổng/hash; restore không phát popup/Ting Ting/TTS hoặc gửi lại giao dịch. Backup tháng không thay thế bản sao cấu hình/credential cần cho phục hồi hệ thống; không đưa secret vào Telegram.

## 11. Màn hình và lộ trình

Màn hình MVP: chọn mode và bắt đầu/dừng; kiểm tra quyền; Gửi (app/rule/test/Ting Ting/TTS/đích/trạng thái D1, số tin đang chờ trong ngày); Nhận (ghép/danh sách từ D1 khi online/Ting Ting/TTS); POS (mã ghép/vị trí/thời lượng/Ting Ting/test, không history local); chẩn đoán quyền/kết nối/lần nhận cuối/mã lỗi. Lịch sử D1 render theo trang trong RAM; hết mạng báo cần kết nối, không tự tạo cache disk. UI nói rõ nguồn notification chuyển tiếp, không tự xác minh số dư hay tiền đã vào ngân hàng.

| Giai đoạn | Việc làm | Điều kiện qua |
|---|---|---|
| 0 — Go/No-Go POS | APK release; Worker/D1 thử → FCM A/B → tiếp nhận/checkpoint trong ngày → notification/popup/Ting Ting → ACK; [ma trận thử riêng](PHASE_0_POS.md) | Có số đo POS thật; không history local, rollover đúng, fallback hoạt động; transport chọn bằng bằng chứng |
| 1 — Core Android | Ba mode, một controller, daily outbox/receipt nếu cần, rollover, settings/quyền/import-export; dữ liệu giả | Sáu hướng chuyển sạch; không giữ event local qua ngày; config/pairing còn; chưa backend production |
| 2 — Sender/parser | Listener/allowlist/OTP/regex, fixture, normalize/dedup/outbox, Ting Ting/TTS | Fixture OTP/hỗn hợp không ra DB/payload/âm/TTS; hai giao dịch thật cùng tiền còn đủ |
| 3 — Realtime | D1/Worker API, pairing, upload, FCM, ACK/replay/retry nhiều đích, truy vấn lịch sử cloud | Restart giữ dữ liệu cloud, local chỉ ngày hiện hành; idempotency/cursor đúng; payload A/B theo Phase 0 |
| 4 — Ổn định Nhận/POS | UI Nhận từ D1/TTS, popup/Ting Ting/queue, nền/quyền/rollover, release và soak | Không ảnh hưởng app bán hàng; event đã commit D1 còn đủ; local đúng hạn, không rò tài nguyên |
| 5 — Telegram/archive | Realtime Telegram tùy chọn; backup Group tháng, CSV/JSON/report/manifest, cron/retry/verify/cleanup/restore | Hash/count khớp, partial failure giữ DB, không xóa tháng mới, restore không phát lại âm/popup |

Bàn giao APK ký release/checksum, backup khóa ký, hướng dẫn cài/ghép/khôi phục. Giữ khóa ký để cập nhật tại chỗ. Chưa ước lượng ngày hoàn thành trước kết quả giai đoạn 0 và số mẫu rule cần hỗ trợ.

## 12. Nghiệm thu

- Android 7 POS thật và máy Gửi/Nhận ở các mốc Android đổi quyền/nền, bản ổn định mới nhất lúc build.
- Ngoài allowlist, OTP/hỗn hợp, rỗng/bị che, summary, update cùng key, burst, hai giao dịch cùng tiền.
- Regex sai/không hỗ trợ/đầu vào dài, dấu tiền mơ hồ, import sai phiên bản.
- Gửi trùng/retry, push đảo thứ tự/TTL hết/token đổi, ACK mất, nhiều đích online/offline.
- Crash giữa daily outbox và upload, giữa receipt trong ngày và popup/ACK; không suy exactly-once. Tin chưa commit D1 hết ngày phải bị bỏ đúng policy, không báo đã gửi.
- Sáu hướng đổi mode, đổi khi TTS/popup/gửi, callback cũ/push đến muộn.
- Mất quyền, app chặn overlay, process kill, force-stop, reboot, cập nhật APK.
- Đo `adb shell dumpsys meminfo <package>` cùng RAM hệ thống; ghi OS/ROM/Play services/dependency version.
- Phase 0 thử burst 10–20 và ít nhất 100 event tổng, ghi tỷ lệ và từng thời gian nhận. Soak 24–72 giờ ở giai đoạn ổn định, không làm điều kiện để bắt đầu prototype. p95 khoảng 5 giây lúc mạng ổn/máy online là mục tiêu thử, chưa SLA.
- Daily rollover 23:59/00:00 khi online/offline, process kill, reboot, đổi giờ/timezone, callback/retry/ACK đang chạy; config/pairing còn, store/cache/notification do app quản lý được dọn khi chạy; không tự backup daily store.
- Backup qua tháng/UTC, request commit sang tháng mới, cron đồng thời, upload partial/timeout, hash lỗi, cleanup ngắt, event pending, restore và CSV formula injection; không xóa tháng mới hoặc secret/config D1.
- Kiểm tra merged manifest/APK không Accessibility/SMS/SDK ngoài phạm vi; DB/payload/log không raw notification/OTP từ fixture.

### Ma trận fixture parser phải có

Mẫu ngân hàng chỉ được đưa vào repo sau khi che dữ liệu riêng; có kỳ vọng parse/loại và kỳ vọng số event/tác dụng phụ. Mẫu tổng hợp không được dùng làm bằng chứng preset đã hỗ trợ ngân hàng thật.

| Fixture | Kỳ vọng |
|---|---|
| Nhận tiền / trừ tiền | Đúng amount, currency, direction |
| Số dư kèm giao dịch / nhiều số | Không lấy balance/tài khoản làm amount |
| OTP / xác thực đăng nhập / giao dịch trộn OTP | Không event/outbox/network/âm/TTS; không raw log |
| Summary / nội dung rỗng / bị che | Bỏ có lý do |
| Update cùng key chỉ thêm balance | Không tạo event/âm mới |
| Cùng key được tái dùng cho giao dịch khác | Không bỏ giao dịch thật |
| Hai giao dịch cùng amount / nội dung giống | Đủ hai khi có chứng cứ phân biệt; ghi rõ trường hợp chưa phân biệt được |
| Post lại / bind lại / callback lặp | Kiểm policy nguồn riêng, không nhầm transport dedup |
| Format lạ / rule không khớp / thiếu currency-direction | Bỏ, không suy diễn hoặc forward raw |
| Tiền khác VND / hàng nghìn-thập phân | Đúng scale/số nguyên, lỗi mơ hồ bị loại |
| Pattern xấu / nhiều rule / đầu vào dài | Không treo main thread, tuân thủ giới hạn |
| Rule đổi phiên bản | Không tự gửi lại toàn bộ lịch sử |

## Tiến độ mã nguồn

Các phase Android/backend đã được triển khai song song sau khi người dùng yêu cầu tiếp tục toàn bộ; CI release và Android 7 emulator là bằng chứng của mã tự động. Phase 0 POS thật vẫn chưa được nghiệm thu vì chưa có thiết bị/account cloud kết nối.

## 13. Trạng thái quyết định

| Chủ đề | Trạng thái / bằng chứng cần |
|---|---|
| Android 7+, ba mode, không Accessibility/OTP | Yêu cầu cứng |
| POS không TTS | Đã chốt; Ting Ting là âm riêng |
| Ting Ting ba mode / backup Telegram tháng | Phạm vi mới đã được người dùng xác nhận |
| Kotlin + XML | Ưu tiên; xác minh dependency/merged manifest và release trên Android 7 |
| FCM / payload A hoặc B / WebSocket thay thế | Chờ Phase 0, không chọn chỉ bằng ước tính |
| Worker + D1 | Đã chốt theo quyết định mới; chỉ kiểm chứng cách triển khai/quota, không thêm event store DO SQLite |
| Local / cloud / dài hạn | Không history local; kỹ thuật chỉ trong ngày, D1 theo tháng, Telegram dài hạn; mất hàng đợi chưa lên cloud lúc hết ngày là giới hạn đã nêu |
| RE2/J | Ưu tiên an toàn, chờ compatibility/cú pháp/chi phí dependency |
| RAM/APK | Baseline và tác động POS quyết định; số PSS cũ chỉ tham khảo, APK nhỏ là phụ |
| TTL / ngưỡng tin cũ / giới hạn queue | Tham số còn mở; local luôn hết ngày, D1 giữ state chống lặp phù hợp vòng archive |
| Tháng theo acceptedAt, thời gian chạy cron, khoảng đệm xóa | Đề xuất cụ thể ở mục 10, cần đối soát trên dữ liệu thử |
| E2EE / tích hợp trực tiếp app bán hàng | Ngoài MVP; popup không phải tích hợp giao dịch |

Các yêu cầu chưa cần framework: cleanup, generation, per-device ACK và retry/cursor; triển khai đơn giản vừa đủ và test hành vi. Chưa làm database thứ hai, process riêng hoặc pipeline production trước kết quả Phase 0.

## 14. Nguồn đã đối chiếu

Tài liệu chính thức đọc trong phiên lập kế hoạch 25–26/11/2026. Kiến trúc/hạn lưu/mục tiêu RAM là đề xuất dự án, không phải bảo đảm nhà cung cấp.

- [Android NotificationListenerService](https://developer.android.com/reference/android/service/notification/NotificationListenerService): lifecycle, low-RAM.
- [Android overlay](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#TYPE_APPLICATION_OVERLAY) và [chặn overlay](https://developer.android.com/reference/android/view/Window#setHideOverlayWindows(boolean)).
- [Android Doze](https://developer.android.com/training/monitoring-device-state/doze-standby), [FGS types](https://developer.android.com/develop/background-work/services/fgs/service-types), [OTP redaction](https://developer.android.com/about/versions/15/behavior-changes-all#otp-redaction).
- [FCM client](https://firebase.google.com/docs/cloud-messaging/android/client), [nhận thông điệp](https://firebase.google.com/docs/cloud-messaging/android/receive), [ưu tiên](https://firebase.google.com/docs/cloud-messaging/android/message-priority), [TTL/collapse](https://firebase.google.com/docs/cloud-messaging/customize-messages/setting-message-lifespan), [server authorization](https://firebase.google.com/docs/cloud-messaging/auth-server).
- [Telegram FAQ](https://core.telegram.org/bots/faq) và [Bot API](https://core.telegram.org/bots/api#getupdates).
- [Cloudflare WebSockets](https://developers.cloudflare.com/durable-objects/best-practices/websockets/), [Durable Objects pricing](https://developers.cloudflare.com/durable-objects/platform/pricing/).
- [Google RE2 syntax](https://github.com/google/re2/wiki/Syntax) và [RE2/J](https://github.com/google/re2j); kiểm tra phiên bản trên Android 7.
- [D1 Database API](https://developers.cloudflare.com/d1/worker-api/d1-database/): batch transaction/Sessions; [D1 read replication](https://developers.cloudflare.com/d1/best-practices/read-replication/): sequential consistency/read-after-write.
- [Workers Cron Triggers](https://developers.cloudflare.com/workers/configuration/cron-triggers/): UTC, không lấy lịch cron làm biên tháng.
- [Android alarm scheduling](https://developer.android.com/develop/background-work/services/alarms/schedule): giới hạn lịch nền; không hứa dọn bytes đúng 00:00 khi app không được chạy.
- [Telegram getFile](https://core.telegram.org/bots/api#getfile) và [sendDocument](https://core.telegram.org/bots/api#senddocument): đối chiếu giới hạn upload/download trước chia part và xác minh backup.
