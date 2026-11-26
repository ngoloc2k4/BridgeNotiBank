# BridgeNotiBank

Cầu nối chuyển tiếp thông báo giao dịch ngân hàng một chiều từ điện thoại nguồn tới điện thoại nhận và máy POS thu ngân theo nguyên tắc tối giản dữ liệu và không lưu nội dung nhạy cảm.

## Vai trò và Chế độ (Modes)

**Sender (Gửi)**:
Thiết bị nguồn được cấp quyền quan sát thông báo ngân hàng, lọc nội dung nhạy cảm, chuẩn hóa thành Event và lưu Outbox để gửi lên máy chủ.
_Avoid_: Máy Hàn Quốc, app-sender, thiết bị chính

**Receiver (Nhận)**:
Điện thoại phụ nhận Event từ Sender, lưu vào Inbox lâu dài để tra cứu lịch sử và phát tín hiệu âm thanh tùy chọn.
_Avoid_: Máy Việt Nam, máy giám sát

**POS**:
Thiết bị thu ngân cấu hình thấp tại quầy, nhận Event để hiển thị thông báo nổi không chiếm tiêu điểm và phát âm thanh Ting Ting, không giữ lịch sử dài hạn hay đọc giọng nói.
_Avoid_: app-pos, máy tính tiền

**Mode**:
Một trong ba trạng thái vận hành loại trừ lẫn nhau của ứng dụng (Sender, Receiver, hoặc POS); tại một thời điểm thiết bị chỉ được phép chạy tối đa một Mode.
_Avoid_: Vai trò kép, chế độ chạy song song

## Dữ liệu và Quy tắc Xử lý

**Transaction Event (Event)**:
Bản ghi giao dịch tiền vào (credit) đã được chuẩn hóa ở mức tối giản (ngân hàng, số tiền theo đơn vị nhỏ nhất, loại tiền, tài khoản che một phần, mốc thời gian và tùy chọn trích xuất mô tả ngắn theo Rule), hoàn toàn tách biệt với thông báo gốc.
_Avoid_: Raw notification, bản tin gốc, biến động thô, giao dịch trừ tiền

**Custom Memo**:
Trường mô tả giao dịch tùy biến do từng Rule cấu hình trích xuất theo nhu cầu cửa hàng sau khi thông báo đã vượt qua kiểm tra allowlist và OTP Gate; tắt mặc định ở các preset chung.
_Avoid_: Nội dung thô, toàn văn thông báo

**Quiet Hours**:
Cấu hình khung giờ im lặng tùy biến riêng theo từng ngày trong tuần (hỗ trợ nhiều khung giờ trong ngày) nhằm tạm tắt âm thanh và popup trên thiết bị đích mà vẫn tiếp tục lưu Event vào Inbox.
_Avoid_: Tắt ứng dụng, dừng dịch vụ

**POS Overlay**:
Cơ chế hiển thị nổi hai tầng trên POS: tầng một là banner thông báo gọn không chiếm tiêu điểm (giao dịch mới thay thế ngay banner cũ), và tầng hai là thẻ chi tiết nổi mở ra khi thu ngân chạm vào banner.
_Avoid_: Popup xếp chồng, màn hình chặn thao tác

**Telegram Routing**:
Cơ chế định tuyến bản tin Telegram theo thứ bậc: bắt buộc có một User ID mục tiêu, ưu tiên gửi vào Topic cụ thể trong một Group nếu có cấu hình, không có Topic thì gửi vào Group chính, và mặc định gửi về User ID nếu thiếu thông tin Group.
_Avoid_: Bắt buộc đa kênh, bot chat tự do

**OTP Gate**:
Cổng kiểm duyệt bảo mật độc lập đứng trước bộ bóc tách, từ chối hoàn toàn mọi thông báo chứa mã xác thực, đăng nhập hoặc nội dung mơ hồ theo nguyên tắc đóng mặc định (fail-closed).
_Avoid_: Blacklist từ khóa

**Rule**:
Tập quy tắc gán theo ứng dụng ngân hàng để trích xuất và chuẩn hóa Transaction Event; không được phép chuyển tiếp dữ liệu thô khi không khớp Rule.
_Avoid_: Parser hardcode

## Chuyển phát và Lưu trữ

**Outbox**:
Hàng đợi bền vững tại Sender lưu các Transaction Event hợp lệ chờ máy chủ xác nhận tiếp nhận.
_Avoid_: Hàng đợi mạng, bộ nhớ tạm

**Inbox**:
Kho lưu trữ cục bộ bền vững tại Receiver hoặc POS chứa các Transaction Event đã nhận an toàn và chống trùng lặp theo mã định danh sự kiện.
_Avoid_: Lịch sử tạm

**Pairing Code**:
Mã ghép nối dùng một lần, có thời hạn ngắn do Sender tạo để Receiver hoặc POS xin tham gia hệ thống và chỉ có hiệu lực sau khi Sender phê duyệt.
_Avoid_: Mật khẩu dùng chung, Shared API Key

**ACK**:
Xác nhận từ từng thiết bị đích gửi về máy chủ sau khi thiết bị đó đã ghi nhận thành công Event vào Inbox cục bộ của mình.
_Avoid_: Đã gửi thông báo đẩy, đã hiện popup

**Cursor**:
Vị trí đồng bộ liên tục cao nhất mà một thiết bị đích đã lưu bền vững vào Inbox, dùng để tải bù các Event bị thiếu khi mất mạng hoặc lỡ tín hiệu đẩy.
_Avoid_: Mốc thời gian máy khách

**Archive Snapshot**:
Bản sao lưu định kỳ theo tháng gồm dữ liệu Event đã chuẩn hóa, báo cáo tổng hợp và bảng kiểm toàn vẹn; dữ liệu gốc trên máy chủ chỉ được dọn dẹp sau khi bản sao lưu đã được tải lại và đối chiếu thành công.
_Avoid_: File export, log tháng
