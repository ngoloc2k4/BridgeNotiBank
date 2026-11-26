# BridgeNotiBank — Product Definition & Requirements (PRODUCT.md)

## 1. Tầm Nhìn Sản Phẩm (Product Vision)
BridgeNotiBank là ứng dụng Android native duy nhất (`com.bridgenotibank.app`) thay thế toàn bộ giải pháp TingTing v2.0.0 cũ. Ứng dụng đóng vai trò cầu nối chuyển tiếp thông báo giao dịch biến động số dư ngân hàng một chiều theo nguyên tắc **bảo mật tuyệt đối (fail-closed)**:
- Không bao giờ truyền hay lưu mã OTP, mật khẩu, thông tin xác thực.
- Chuẩn hóa thông báo ngân hàng thành các Transaction Event tối giản.
- Vận hành 3 chế độ chuyên biệt loại trừ lẫn nhau (Mutually Exclusive Modes) trên cùng một bộ cài APK duy nhất.

---

## 2. Chân Dung Người Dùng & Hành Vi Thực Tế (Personas & Real-World Tasks)

### Persona 1: Chủ Cửa Hàng / Quản Lý (Chế độ SENDER)
- **Thiết bị:** Smartphone cá nhân hoặc máy trạm Android cắm sạc cố định tại quầy cài app ngân hàng (Vietcombank, MB, Techcombank, ACB, BIDV...).
- **Hành vi cốt lõi:**
  - Nhận thông báo tiền về từ app ngân hàng và tự động chuyển tiếp an toàn tới máy thu ngân tại quầy và điện thoại quản lý từ xa.
  - Yên tâm 100% không bị rò rỉ mã OTP hay tin nhắn nhạy cảm.
  - Quản lý danh sách máy thu ngân được kết nối, tạo mã ghép nối 1 lần (Pairing Code) và có thể thu hồi quyền bất kỳ lúc nào.
  - Giám sát tình trạng máy trạm: Trạng thái chạy ngầm, pin sạc, kết nối mạng.

### Persona 2: Thu Ngân Tại Quầy (Chế độ POS)
- **Thiết bị:** Máy POS Android tại quầy (Sunmi V2, iMin, Pax, Android 7.0+, RAM 1GB - 2GB) hoặc điện thoại phụ của thu ngân đặt trước quầy.
- **Hành vi cốt lõi:**
  - Nghe chuông Ting Ting to rõ ngay khi khách vừa quét mã VietQR thành công.
  - Liếc nhìn nhanh (0.5 giây) thấy số tiền khổng lồ và ngân hàng qua banner nổi gọn gàng mà không làm gián đoạn phần mềm bán hàng (KiotViet, Sapo, Pos365).
  - Tra cứu nhanh 50 giao dịch gần nhất khi cần đối chiếu bill ca trực.
  - Không đọc giọng nói (zero TTS) để tránh ồn ào hỗn tạp tại quầy.

### Persona 3: Người Quản Lý Từ Xa / Bếp / Kho (Chế độ RECEIVER)
- **Thiết bị:** Smartphone cá nhân của chủ quán hoặc máy tính bảng khu vực pha chế/bếp.
- **Hành vi cốt lõi:**
  - Nhận thông báo dòng tiền về theo thời gian thực từ xa qua Cloudflare Worker.
  - Đọc giọng nói tiếng Việt (TTS) thông báo số tiền nhận được khi đang bận tay làm việc ("Nhận ba trăm năm mươi nghìn đồng từ Techcombank").
  - Hộp thư giao dịch bền vững (Durable Inbox), có thanh tìm kiếm thông minh theo số tiền, nội dung memo, ngân hàng.
  - Tự động im lặng vào ban đêm theo lịch hẹn Quiet Hours (không đọc TTS từ 23:00 đến 07:00).

---

## 3. Ràng Buộc Kỹ Thuật (Technical Constraints)
1. **Khả năng tương thích:** Android 7.0 (`minSdk 24`) đến Android 14 (`targetSdk 34`).
2. **Kiến trúc Native:** 100% Kotlin, XML Views, View Binding/AppCompat, Zero Jetpack Compose, Zero DI, Zero Room.
3. **Hiệu năng & Tài nguyên:** POS Mode tiêu thụ RAM PSS < 35 MB ổn định qua 72 giờ vận hành liên tục; CPU nhàn rỗi < 1%.
4. **Mạng & Đồng Bộ:** SENDER lưu Outbox SQLite bền vững, tự động retry khi mất mạng; RECEIVER/POS sử dụng Cursor watermark để đồng bộ bù không sót giao dịch khi kết nối lại.
