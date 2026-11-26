# BridgeNotiBank

Dự án Android 7+ mới, độc lập: ba chế độ Gửi / Nhận / POS; đọc notification ngân hàng được chọn, loại OTP trước lưu/relay/audio; Ting Ting ở ba mode, TTS chỉ Gửi/Nhận.

- [Kế hoạch sản phẩm](PROJECT_PLAN.md)
- [Toàn bộ phase và đầu việc](IMPLEMENTATION_PHASES.md)
- [Kiểm chứng POS bắt buộc](PHASE_0_POS.md)
- [Trạng thái và bằng chứng CI](docs/STATUS.md)

Dữ liệu chuẩn: Cloudflare D1 theo tháng → backup được kiểm chứng trên Telegram Group dài hạn. Local không có lịch sử giao dịch; dữ liệu kỹ thuật cần thiết chỉ trong ngày, cấu hình và ghép máy được giữ.

**Mọi build APK/test Android chạy GitHub Actions, không build local.** Sau mỗi push phải xem CI đúng SHA trước khi tiếp tục. Build APK và emulator Android 7 đều qua GitHub Actions; điều này chưa thay thế nghiệm thu POS thật.

## Bản phát triển hiện có

Đã có các mode Gửi/Nhận/POS, parser RE2/J fail-closed, retention local trong ngày, daily outbox/receipt ID, Firebase FCM, Worker/D1, ghép/thu hồi máy, retry, backup tháng Telegram và UI provision tài nguyên mới. Event thử/test giả mặc định bị tắt khi tạo Worker. [Hướng dẫn cấu hình](docs/SETUP_PHASE0.md).

APK release có ký nằm ở artifact [GitHub Actions](https://github.com/ngoloc2k4/BridgeNotiBank/actions). Chưa deploy cloud hoặc qua kiểm chứng POS thật.
