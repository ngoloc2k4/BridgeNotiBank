# BridgeNotiBank

[![CI & Release](https://github.com/ngoloc2k4/BridgeNotiBank/actions/workflows/phase0-ci.yml/badge.svg)](https://github.com/ngoloc2k4/BridgeNotiBank/actions/workflows/phase0-ci.yml)
[![Latest Release](https://img.shields.io/github/v/release/ngoloc2k4/BridgeNotiBank?color=10B981&label=ci-latest)](https://github.com/ngoloc2k4/BridgeNotiBank/releases/tag/ci-latest)
[![Android minSdk](https://img.shields.io/badge/Android-minSdk%2024-blue)](https://developer.android.com)

Cầu nối thông báo tiền vào (`credit`) từ **Sender** tới **Receiver/POS** và Telegram
(`com.bridgenotibank.app`, Kotlin + XML Views, `minSdk 24`). Dùng online, hai kênh
độc lập, không Firebase/Google FCM, không backend riêng.

## Kiến trúc hiện tại

```text
[App ngân hàng] -> NotificationListener (chỉ mode SENDER)
  -> OtpGate fail-closed -> Parser credit fail-closed -> chống trùng 3 lớp
  -> Hàng đợi giao hàng (retry 30 phút, trạng thái riêng từng kênh/từng máy)
       |- ntfy fan-out: mỗi máy đã ghép một topic + khóa AES-256-GCM riêng
       |    (cache bật cho giao dịch thật)
       |    -> Receiver/POS giữ stream bằng foreground service (push riêng)
       |    -> persist inbox trước khi báo, dedupe theo eventId
       '- Telegram Bot (bản ghi bền + thông báo điện thoại)
```

- **3 mode độc quyền**: SENDER đọc thông báo và forward; RECEIVER/POS chỉ nhận,
  không đọc/forward thông báo ngân hàng trên chính máy đó.
- **Ghép đôi ntfy v4**: quét QR (bí mật ngẫu nhiên 256-bit, HKDF, mỗi QR chỉ
  dùng cho 1 máy) hoặc nhập mã 8 ký tự dự phòng (PBKDF2). Máy chính xác nhận
  thiết bị mới cấp **topic + khóa riêng cho chính máy đó**; sổ thiết bị hiện
  trạng thái từng máy, thu hồi/đổi khóa một máy không ảnh hưởng máy còn lại.
  Máy bản cũ/kênh dùng chung cũ phải cập nhật và ghép lại, không được cấp
  khóa âm thầm.
- **Không mất khi chập mạng ngắn**: sender retry theo một lịch duy nhất trong
  30 phút; receiver lấy bù từ cache ntfy bằng `since=lastSyncId`, cursor chỉ
  tiến sau khi persist. Quá hạn hiện FAILED trên dashboard, không mất im lặng.
- **Bảo mật lưu trữ**: secret mã hóa bằng Android Keystore, lỗi Keystore thì
  không lưu plaintext; raw thông báo xóa sau 7 ngày, lịch sử inbox giữ 30 ngày,
  hàng đợi giao hàng giữ dòng SENT 7 ngày và FAILED 30 ngày rồi tự dọn
  (PENDING không bị dọn theo lịch này).
- **Telegram nhắc lại trên máy Sender**: mỗi tin Telegram gắn mã nhắc ngắn
  suy từ `eventId`. Telegram đăng lại/gửi lại tin chưa đọc thì Sender khớp
  mã (tin cũ chưa có mã khớp dự phòng số tiền + nội dung, duy nhất mới
  nhận) và chỉ đọc lại chuông/TTS giao dịch cũ — không cộng thêm giao
  dịch, không ghi inbox, không forward lại. Đọc nhắc tối thiểu cách nhau
  3 phút cho cùng giao dịch và tôn trọng giờ im lặng của Sender.
- **Cập nhật**: app đọc `version.json` từ GitHub Releases `ci-latest`, chỉ
  nhận `apkName` là tên file `.apk` an toàn, tải kèm file `.sha256` và kiểm
  SHA-256 của APK theo kiểu fail-closed (thiếu/sai checksum, sai package
  hoặc không mới hơn bản đang cài thì xóa file đã tải, không mở installer).

## Build

Yêu cầu JDK 17, Android SDK Platform 34.

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:assembleDebug :app:assembleRelease
```

CI trên GitHub Actions chạy unit test + lint + assemble và publish APK vào
release `ci-latest` khi merge vào `main`.

## Tài liệu lịch sử

`evaluation/`, `docs/adr/` và `PROJECT_PLAN.md` ghi lại các giai đoạn trước
(Worker/FCM/Phase 0). Kiến trúc đó đã bị thay thế bởi ntfy + Telegram ở trên;
ADR 0002/0003 đã đánh dấu superseded.
