# Phase 0 — Kiểm chứng POS trước khi phát triển đầy đủ

Trạng thái: **mã thử và APK release đã có; chưa chạy trên POS thật, chưa có benchmark**. Đã đồng bộ quyết định D1 theo tháng, Telegram dài hạn, local kỹ thuật chỉ trong ngày; không history payload trên POS. Đây là kế hoạch nghiệm thu trên đúng POS của người dùng, không phải kết quả kiểm chứng. Phase này không chặn việc tiếp tục code các phase khác. Tham chiếu: [PROJECT_PLAN.md](PROJECT_PLAN.md).

## Mục tiêu và phạm vi

Trả lời ba câu hỏi trước khi xây app đầy đủ:

1. POS Android 7 có nhận sự kiện qua FCM, tiếp nhận/checkpoint trong ngày, tạo notification/popup/Ting Ting và ACK trong điều kiện vận hành thực không?
2. Luồng đó có làm app bán hàng giật, ANR, mất focus hoặc bị hệ thống đóng do thiếu RAM không?
3. Dùng event tối giản trong push hay push ID rồi fetch phù hợp hơn; nếu FCM không đáp ứng thì WebSocket có cải thiện được trên cùng máy không?

Điều kiện chính đã chốt: Android 7, RAM 1 GB, khoảng 75 MB RAM trống thêm, ROM 4 GB, Google Play services, màn hình luôn sáng, app bán hàng foreground. **Tắt màn hình là thử độ bền bổ sung cho POS**, không tự đổi yêu cầu vận hành thành POS phải luôn chạy màn hình tắt. Máy Nhận dùng màn hình tắt sẽ cần nghiệm thu riêng ở giai đoạn sau.

Bài thử POS chỉ dùng dữ liệu giả, không cần thông báo ngân hàng thật. APK phát triển hiện có listener/parser, TTS Gửi/Nhận, archive và pairing để nghiệm thu các luồng sản phẩm; không đưa dữ liệu thật vào test. POS vẫn không khởi tạo TTS, Ting Ting là âm ngắn riêng.

## Prototype nhỏ nhất

- APK **release ký trong GitHub Actions** bật tối ưu release và log không chứa payload/secret: màn hình quyền/trạng thái, FCM, receipt ID/checkpoint kỹ thuật trong ngày, notification/card overlay/âm/ACK. Không SQLite history payload, không danh sách 50 tin local. Nếu dùng build gần release thì ghi rõ khác biệt và phải đo lại release trước kết luận.
- Một Worker + **D1 thử**: nhận event giả có xác thực, lưu event/state, gửi FCM, API fetch cho B và replay, nhận ACK. D1 là nguồn dữ liệu chuẩn đã chọn; schema/test không tự trở thành backend production. D1 giữ payload, POS không giữ bản sao lịch sử.
- Credential gửi FCM chỉ ở backend; thiết bị có token thử riêng, không công khai endpoint test không xác thực. Không ghi secret vào biên bản.
- Popup nhỏ, không focusable, có nút đóng và tự biến mất; một window mỗi lúc. Notification hệ thống là fallback khi overlay lỗi nếu quyền/channel cho phép.
- Ghi receipt kỹ thuật trong ngày trước tác dụng phụ; ACK là **đã tiếp nhận**, không “đã lưu lịch sử trên máy”. Payload chỉ sống trong RAM cho hiển thị/xử lý. Notification trước popup, Ting Ting độc lập với popup, không phát sound hai lần; các trạng thái ghi riêng.
- Khi overlay/âm lỗi event vẫn ở D1. Re-delivery cùng ID trong ngày dùng receipt chống âm/popup lặp; ngày mới lấy trạng thái đích/replay từ D1, không mặc định event cũ là tin mới. Queue RAM đầy có thể gộp số tin/âm, không xóa event cloud.
- Phần xử lý kéo dài phải có vòng đời hợp lệ. Nếu B cần công việc được lập lịch để fetch/ACK thì ghi rõ cách làm, dependency và tác động; không coi request thả ngoài callback là đáng tin.

Hai biến thể chạy tuần tự trên cùng máy/đường mạng:

| Biến thể | Push | Việc trước popup |
|---|---|---|
| A | Sự kiện giao dịch giả tối giản và event ID | Checkpoint receipt trong ngày → notification/popup/âm; không lưu payload disk |
| B | ID hoặc tín hiệu cursor | Fetch API → checkpoint receipt trong ngày → notification/popup/âm; không cache disk |

Cả A/B đều ACK và lấy lại tin thiếu qua API D1. Replay có nhãn lịch sử, không tự lặp âm/popup; không chọn transport bằng cách bỏ chống trùng cho một biến thể. Thử normal và high/loại user-visible phù hợp API đã chọn, ghi cấu hình: high chỉ dành cho event mới cần notification nhìn thấy, không cho mọi sync/ACK/replay. Event độc lập không dùng chung collapse key; TTL push không xóa event D1.

**Daily store:** chỉ metadata cần thiết, trần row/byte; 00:00 `Asia/Ho_Chi_Minh` đổi ngày thì hủy tác dụng phụ/receipt/ACK chờ cũ, dọn trước truy cập rồi mới xử lý tiếp. Nếu process dừng, lần chạy đầu phải dọn trước đọc/ghi; không hứa dọn đúng giờ khi OS không cho chạy. Không xóa config/credential ghép máy, không Android backup/HTTP disk cache của daily store/payload. Tiền/ngân hàng/memo không được tồn tại trong receipt DB. Không phát lại âm chỉ vì reset receipt.

Giới hạn mất tin Gửi chưa lên D1 lúc hết ngày được thử sau khi có Sender ở Phase 2. Phase 0 không cần thêm Sender/outbox thật để thử POS; dùng event giả đã ở D1 và mô phỏng trạng thái ngày.

## Baseline và cách ghi số liệu

Ghi model/ROM, Android API/build, Google Play services, trạng thái nguồn/màn hình, app bán hàng/phiên bản, mạng, dung lượng trống, APK/SDK/dependency version và cấu hình quyền. Không nâng cấp Play services hoặc thay cấu hình máy âm thầm giữa A/B.

Đo trước khi cài app, sau cài và khi app bán hàng hoạt động như thường. Mỗi lần thử có `runId`, danh sách event ID giả và thứ tự gửi. Ghi riêng:

- D1 đã commit / FCM nhận yêu cầu / app tiếp nhận và checkpoint receipt / notification đã tạo / overlay đã tạo / âm đã gọi phát / ACK đã lưu D1.
- Latency có nguồn đồng hồ rõ ràng. Không trừ timestamp giữa hai máy chưa đồng bộ để tạo độ trễ giả chính xác; dùng đồng hồ monotonic cho từng chặng và đo đầu-cuối có đồng bộ/độ sai số đã ghi.
- PSS app, RAM hệ thống, thay đổi Play services, CPU, storage và số lần app bán hàng/app cầu nối bị thu hồi. Không quy mọi thay đổi PSS Play services cho app mới nếu chưa so baseline.
- Dùng `adb shell dumpsys meminfo <package>` và công cụ phù hợp Android 7; ghi chu kỳ sampling. Một ảnh chụp hoặc sampling thưa có thể bỏ sót đỉnh, không gọi đó là peak tuyệt đối.
- App bán hàng: thao tác nhập liệu/scan/chuyển màn hình, focus, độ trễ dễ tái hiện và sự kiện crash/ANR/kill. So sánh với baseline cùng thao tác.
- Số lần thử, event D1 kỳ vọng, app đã tiếp nhận, ID thiếu, receipt/trùng popup/âm, ACK thiếu; p50/p95 khi đủ mẫu và luôn có cỡ mẫu. Đối soát từ D1/biên bản thử ngoài POS, không tạo history local để thuận tiện đo.

Mốc PSS 30–35/50/60 MB của proposal cũ chỉ để tham khảo. Chọn ngưỡng từ số đo và khoảng đệm thực tế, không chỉnh báo cáo để khớp các mốc đó.

## Ma trận thử

| Ca | Thao tác | Điều cần quan sát |
|---|---|---|
| Foreground khởi động | Mở app cầu nối, gửi một event giả | Baseline đủ receipt/notification/popup/âm/ACK; payload không lưu disk |
| Vận hành chính | App bán hàng foreground, app cầu nối background, màn hình sáng | Popup không lấy focus/chặn thao tác; âm đúng setting; ACK độc lập overlay |
| Background lâu | Để app bán hàng hoạt động, app cầu nối nền khoảng hai giờ rồi gửi | Nhận được khi app đã idle, ghi rõ process còn resident hay không |
| Cold receive | Cho OS thu hồi process bằng cách phù hợp, giữ package không force-stop, gửi lại | SDK/callback mở lại được, không cần Activity đang mở; không lặp tin |
| Burst | 10–20 ID khác nhau, lặp nhiều lượt để tổng ít nhất 100 ID | Đủ event, popup có giới hạn, không tăng RAM liên tục; gộp âm không làm mất tin |
| Trùng và đảo thứ tự | Gửi lại cùng ID và đảo thứ tự ID/sequence | Một receipt/ID trong ngày, không âm lặp; D1/cursor không bỏ khoảng thiếu |
| Mất internet | Mất Wi-Fi hoặc internet, có lại; mở app/sync nếu cần | Đối soát đủ event sau replay, không coi tin cũ là tiền mới; ghi thời gian bắt kịp |
| Fetch B lỗi | Tạo timeout/HTTP lỗi ở API lấy nội dung | Pending bền vững, retry được, không ACK đã lưu trước khi có nội dung |
| ACK lỗi | Server từ chối/tạm mất phản hồi ACK | Receipt/ACK chờ chỉ trong ngày; D1 giữ event; retry không phát lặp |
| Overlay mất quyền | Tắt quyền rồi gửi; cấp lại và gửi event mới | D1 còn tin, notification fallback; Ting Ting không phụ thuộc popup, không crash |
| Notification bị chặn | Tắt notification và thử lại | Tiếp nhận/checkpoint và khả năng overlay riêng; UI báo hạn chế, không tuyên bố fallback hoạt động |
| Âm lượng/âm app bán hàng | Bật/tắt Ting Ting, đổi volume, thử lúc app bán hàng phát âm | Tôn trọng setting/audio focus, không giữ tài nguyên thừa, không cố vượt mute bằng TTS |
| Reboot | Khởi động lại, thử sau mở khóa trước/sau chủ động mở app | Ghi rõ khả năng thực tế và bước khôi phục; tự chạy sau reboot chưa là yêu cầu cứng MVP |
| Force-stop | Force-stop từ Settings rồi gửi; mở app và replay | Ghi đây là trạng thái khác OS kill; không kỳ vọng FCM vượt force-stop; lịch sử bắt kịp sau khôi phục |
| Screen off bổ sung | Tắt màn hình trong thời gian đã ghi rồi gửi, sau đó bật lại | Đo độ trễ/hạn chế thực; không đánh tráo thành điều kiện chính của POS luôn sáng |
| Gỡ/cài lại hoặc token đổi | Đăng ký lại push token rồi gửi | Server cập nhật token, token lỗi có trạng thái, không tự cấp quyền nhóm |
| Rollover đang chạy | Nhận trước/sau 00:00 VN; có card/âm/ACK/retry đang chờ | Task/receipt cũ không tái ghi/phát âm, store không payload và chỉ ngày mới; config/credential còn |
| Rollover khi dừng | Process không chạy qua ngày, mở lại/nhận push sau đó | Dọn store trước truy cập; không kỳ vọng lịch dọn chạy đúng 00:00 lúc máy tắt |
| Push lịch sử sau reset | Reset receipt ngày mới rồi gửi/replay ID cũ từ D1 | Không popup/âm như tiền mới; khi API D1 lỗi thì báo cần sync thay vì đoán |
| Giới hạn dữ liệu | Nhiều ID, đổi ngày/timezone, kiểm DB/file/cache/notification do app tạo | Trần row/byte, không payload history/cache/backup local; không xóa cấu hình |

Soak 24–72 giờ và sáu hướng đổi mode thuộc giai đoạn ổn định khi có đủ chức năng; Phase 0 vẫn cần nhiều chu kỳ nhận/đóng popup đủ để phát hiện tăng RAM, không cần xây cả ba mode trước khi đo.

## Quyết định Go / điều chỉnh / No-Go

**Go:** có báo cáo bằng số trên POS thật cho điều kiện chính, D1/tiếp nhận/replay đối soát đủ ID thử, không phát trùng do retry, overlay dùng được trên app mục tiêu và có fallback khi thiếu quyền; không crash/ANR hoặc tác động xấu lên app bán hàng có thể tái hiện do prototype. Không history payload trên POS, daily metadata được dọn trước truy cập ngày mới, config/credential còn. RAM không tăng bất thường qua các lượt thử; có khoảng đệm phù hợp baseline. Ghi latency so với mục tiêu thử p95 khoảng 5 giây khi mạng ổn, nêu rõ mẫu và lỗi.

**Điều chỉnh:** A/B có chênh lệch đáng kể, API fetch bị chậm, quyền ROM cản trở hoặc RAM chưa phù hợp. Giảm tài nguyên, thay cách xử lý/lifecycle rồi chạy lại đúng ca thất bại. Không thêm nhiều service để che nguyên nhân.

**No-Go cho FCM:** vẫn không đạt điều kiện vận hành chính sau khi xác định nguyên nhân và thử chỉnh hợp lý. Dừng xây phần app đầy đủ trên giả định FCM đã đạt. Thử WebSocket tối giản tuần tự trên cùng POS, gồm cả RAM/service/kết nối nền/reconnect; không chọn chỉ vì nó nhận nhanh trong một lần thử. Nếu cả hai không đạt, ghi giới hạn thiết bị và đánh giá lại yêu cầu/tài nguyên trước khi đi tiếp.

Screen-off, force-stop và tự bật sau reboot được ghi đúng phạm vi; chúng không được dùng để che việc thất bại khi POS đang vận hành bình thường, cũng không tự làm trượt POS luôn sáng vì một tính năng chưa cam kết.

## Biên bản đầu ra

| Mục | Kết quả |
|---|---|
| Model/ROM/OS/Play services/app bán hàng | Chưa đo |
| APK/SDK/FCM API/payload A-B | Chưa chọn/chưa đo |
| N, tiếp nhận/receipt thiếu-trùng, popup/âm trùng | Chưa đo |
| Latency tiếp nhận/popup/ACK, p50/p95 và sai số đồng hồ | Chưa đo |
| PSS baseline/idle/cold/burst, RAM hệ thống/CPU/storage | Chưa đo |
| App bán hàng: lag/focus/ANR/kill trước-sau | Chưa đo |
| Lỗi nền/quyền/mạng, rollover/day store/cache/backup, đường khôi phục | Chưa thử |
| Transport/payload được chọn và lý do | Chờ bằng chứng |
| Go/No-Go và ca cần thử lại | Chưa quyết định |

Các ngưỡng nghiệm thu thực tế được ghi trước lượt chạy dùng để kết luận. Không lấy một ca nhận thành công làm bằng chứng hoạt động lâu dài hoặc trên mọi ROM.
