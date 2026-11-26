# Thiết lập cloud và thử POS

Tải APK release/checksum từ artifact Actions của cùng một commit. Không chạy Gradle hoặc ký APK trên máy local. Mọi credential cloud nhập trong UI có `FLAG_SECURE`; không đưa chúng vào issue, repo, log hoặc Telegram.

1. Tạo Firebase project và Android app mới, package `vn.bridgenotibank`, bật FCM HTTP v1. Chuẩn bị Firebase Android app ID/API key/project ID/project number và service account có quyền gửi FCM.
2. Mở “Tạo D1/Worker mới” trong app quản trị. Nhập Cloudflare account ID, API token tối thiểu cần tạo D1/Worker, tên D1 và tên Worker mới. UI từ chối Worker name đang tồn tại nếu chưa được app ghi nhận là resource nó tạo. Áp dụng migrations D1 và deploy module từ APK.
3. Mở “Cấu hình Firebase/Cloudflare”. Nhập ADMIN_TOKEN ngẫu nhiên, FCM service account, tùy chọn Telegram bot token + Group ID; chọn A/B, normal/high và Telegram realtime. Secret chuyển sang Worker qua HTTPS, UI xóa ô token/service account sau khi cài. Secret không được đưa vào APK build-time.
4. Trên máy Gửi mở Settings, bật Notification Access và thêm rule cho đúng package ngân hàng. Chỉ rules rõ ràng được xử lý; app loại OTP/auth trước parser. Chưa có preset TPBank/ShinhanBank đã xác minh vì chưa có fixture đã khử dữ liệu riêng.
5. Trên Nhận/POS nhập Worker URL, Firebase fields; sinh mã ghép một lần ở Admin, nhập trên máy nhận/POS rồi xác nhận ID pending từ Admin. Mỗi máy dùng credential riêng. Máy POS cần quyền notification và overlay; TTS không được khởi tạo ở POS.
6. Bấm endpoint thử TEST chỉ nếu đã bật explicit test API trong secret Worker. Mặc định endpoint test bị tắt. Event TEST tự hết hạn sau một ngày và bị loại khỏi archive/report giao dịch.
7. Kiểm tra `/health`, đăng ký FCM, đồng bộ replay, notification/popup, D1 ACK, trạng thái archive. Thử archive bằng Telegram Group mới và kiểm restore vào D1 trống trước khi bật cleanup production.
8. Chạy [ma trận nghiệm thu POS](../PHASE_0_POS.md) bằng đúng APK release SHA. Ghi rõ thiết bị/ROM/Play services/PSS/latency và các ca chưa đạt.

Máy hiện chưa được kiểm chứng với account cloud/Telegram thật hoặc POS đã kết nối. CI xanh và emulator Android 7 không thay thế bước này.
