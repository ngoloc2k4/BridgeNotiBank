# BridgeNotiBank — Phase 0 Plan: POS Go/No-Go Prototype

> **Mục tiêu tối thượng:** Chứng minh hoặc bác bỏ tính khả thi của **FCM Push + 1 APK (`minSdk 24`) + POS 2-Tier Overlay + Ting Ting** trên **máy POS Android 7 (1 GB RAM)** thật trước khi viết bất kỳ tính năng đầy đủ nào của BridgeNotiBank.  
> **Thời gian thực hiện dự kiến:** 1 phiên/vòng thử nghiệm tập trung ngay khi có máy POS trên bàn.  
> **Quy tắc kỷ luật:** Không coi 1 lần push thành công khi app đang mở trên màn hình là đạt. Phải chạy đủ ma trận Doze / Process Kill / Burst / POS Foreground.

---

## 1. Đối tượng Phần cứng & Môi trường Kiểm chứng `[TO VALIDATE]`

Trước khi bấm giờ test, ghi lại đầy đủ thông số thực tế của máy POS qua ADB:
- Model phần cứng, phiên bản Android 7 (`API 24/25`), bản vá ROM OEM.
- Phiên bản **Google Play Services** (`dumpsys package com.google.android.gms | grep versionName`).
- RAM vật lý (1 GB) và **RAM khả dụng nền trước khi cài BridgeNotiBank** (`adb shell cat /proc/meminfo | head -n 5` và `dumpsys meminfo`).
- Tên package của phần mềm bán hàng POS đang chạy thực tế tại quầy.

---

## 2. Phạm vi Prototype Tối giản (Không Code Thừa)

Prototype Phase 0 chỉ chứa đúng 4 mảnh ghép tối thiểu để trả lời câu hỏi Go/No-Go (không chứa `NotificationListenerService`, không Rule Engine, không Pairing phức tạp, không Archive):

1. **Android Phase 0 Test APK (`com.bridgenotibank.app`, `minSdk 24`, Kotlin + XML):**
   - Màn hình cấu hình đơn giản: Nhập Worker URL, Test Token, chuyển đổi giữa **Payload A** vs **Payload B**, cấp quyền `SYSTEM_ALERT_WINDOW`, nút chạy **Soak / Diagnostics**.
   - `FirebaseMessagingService` nhận tin nhắn FCM ở 2 chế độ thử nghiệm:
     - **Variant A (Minimal Event Payload):** FCM data mang sẵn `{eventId, bankLabel, amountMinor, observedAt, serverSequence}` -> ghi SQLite local -> hiện Notification/Popup + phát Ting Ting ngay, rồi gửi `ACK` về Worker.
     - **Variant B (Signal-Only Wake-up):** FCM data chỉ mang `{hintSequence}` -> service thức dậy gọi HTTPS `GET /phase0/sync?cursor=...` lấy event -> ghi SQLite -> hiện Notification/Popup + phát Ting Ting -> gửi `ACK`.
   - **2-Tier POS Overlay Proof:**
     - Tầng 1: Banner gọn `FLAG_NOT_FOCUSABLE` (thay thế nóng banner cũ, tự đóng ~10s).
     - Tầng 2: Chạm banner mở Floating Detail Card tại chỗ.
     - Kèm Android System Notification fallback.
   - **Audio Proof:** Phát âm thanh `ting_ting` cục bộ với tùy chọn stream bình thường vs `USAGE_ALARM`.
   - **Telemetry nội bộ:** Ghi timestamp từng chặng (`serverAcceptedAt`, `fcmReceivedAt`, `dbPersistedAt`, `popupShownAt`, `ackSentAt`) để xuất báo cáo độ trễ p50/p95/p99 (chỉ ghi event giả tổng hợp, không dữ liệu ngân hàng thật).

2. **Cloudflare Worker + D1 Stub (Phase 0):**
   - Endpoint `POST /phase0/trigger`: tạo N synthetic events (đơn lẻ hoặc burst 10–20 event), lưu D1, ghi timestamp `serverAcceptedAt` và bắn FCM tới device token của máy POS.
   - Endpoint `GET /phase0/sync` & `POST /phase0/ack`: phục vụ Variant B, replay khi mất mạng, và ghi nhận thời điểm POS `ACK` để tính round-trip latency.
   - Endpoint `GET /phase0/report`: xuất thống kê tỷ lệ giao nhận và latency percentiles.

---

## 3. Ma trận Kiểm thử Bắt buộc Trên Máy POS Thật (13 Kịch bản)

| # | Kịch bản | Cách thực hiện | Dữ liệu bắt buộc ghi nhận |
|---|---|---|---|
| **S01** | **Baseline trước cài app** | Chạy app bán hàng POS 10 phút, chưa cài/chạy prototype | Available RAM, PSS của app POS, cảm giác thao tác |
| **S02** | **App Foreground** | Mở prototype trên màn hình, bắn 20 event cách nhau 5s | Latency p50/p95/p99 cho Variant A & B |
| **S03** | **POS Foreground (Trọng tâm)** | Mở app bán hàng POS, thu ngân thao tác bấm liên tục; bắn 20 event | Popup có lấy focus / chặn chạm bàn phím POS không? Độ trễ popup & âm báo |
| **S04** | **Screen Off / Doze** | Tắt màn hình POS để idle 15–30 phút (hoặc ép Doze bằng ADB), bắn 5 event | FCM có đánh thức máy không? Độ trễ wake-up? Có bị rớt push nào không? |
| **S05** | **Mất mạng & Có mạng lại** | Tắt Wi-Fi POS 5 phút, bắn 10 event trên server, bật lại Wi-Fi | Thời gian đồng bộ bù theo Cursor; tỷ lệ 10/10 event vào SQLite; không lặp âm nếu quá 5p |
| **S06** | **OS Kill Process** | Dùng ADB kill tiến trình nền prototype (`am kill`), đợi 30s, bắn event mới | Android có tự khởi động lại `FirebaseMessagingService` không? Event có phục hồi đủ không? |
| **S07** | **Force-Stop** | Bấm Force Stop trong Cài đặt Android, bắn event | Ghi nhận chính xác hành vi Android (chứng minh giới hạn cần mở lại app sau Force-Stop) |
| **S08** | **Reboot POS** | Khởi động lại máy POS, mở khóa màn hình, không mở app prototype, bắn event | Token FCM và Sync/Boot recovery có tự chạy lại không? |
| **S09** | **Thu hồi/Từ chối Overlay** | Tắt quyền "Hiển thị trên ứng dụng khác", bắn event | App không crash; System Notification + Ting Ting fallback hoạt động bình thường |
| **S10** | **Burst & Thay thế nóng** | Bắn dồn 15 event liên tục trong 10 giây | Banner luôn thay thế bằng event mới nhất mượt mà; SQLite lưu đủ 15/15; queue âm không crash |
| **S11** | **Chạm mở Detail Card** | Chạm vào Banner tầng 1 khi đang mở app POS | Detail Card mở ổn định tại chỗ, không văng khỏi app POS, bấm Đóng quay lại bình thường |
| **S12** | **Xung đột Âm thanh POS** | Cho app POS phát âm thanh/cảnh báo riêng cùng lúc bắn event Ting Ting | Kiểm tra audio focus, không bị mất tiếng hay treo MediaPlayer/SoundPool |
| **S13** | **So sánh Payload A vs B & RAM** | Chạy lặp S03+S10 cho cả A và B, đo `dumpsys meminfo` trước/trong/sau | Bảng so sánh PSS RAM, peak RAM, dung lượng APK, CPU và tỷ lệ thành công A vs B |

---

## 4. Lệnh ADB Đo Đạc Chuẩn (Chạy Từ Máy Dev)

```bash
# 1. Cài Prototype giả lập nguồn Google Play (tránh OEM hạn chế nền):
adb install -r -d -i "com.android.vending" phase0-prototype.apk

# 2. Ghi nhận RAM hệ thống & PSS của app trước/trong/sau burst:
adb shell dumpsys meminfo com.bridgenotibank.app
adb shell cat /proc/meminfo | head -n 5

# 3. Ép trạng thái Doze để test FCM High-Priority Delivery (S04):
adb shell dumpsys battery unplug
adb shell dumpsys deviceidle force-idle

# 4. Thoát Doze sau khi test xong:
adb shell dumpsys deviceidle unforce
adb shell dumpsys battery reset

# 5. Giả lập OS kill tiến trình nền (S06):
adb shell am kill com.bridgenotibank.app
```

---

## 5. Tiêu chí Quyết định `Go / No-Go` (Exit Gate 0)

### 🟢 Quyết định `GO` (Tiếp tục Phase 1 theo kiến trúc chính)
Đạt **tất cả** các điều kiện sau trên máy POS Android 7 thật:
1. Tỷ lệ Event vào được SQLite cục bộ (qua FCM + Cursor sync bù) đạt **100%** trong các kịch bản S02–S06, S08, S10.
2. Khi app POS ở Foreground (S03) và màn hình bật (trạng thái thực tế tại quầy): FCM nhận push ổn định, độ trễ `serverAcceptedAt -> popupShownAt` chấp nhận được tại quầy (mục tiêu tham khảo p95 $\approx$ 5s khi mạng ổn).
3. **Không** có hiện tượng văng app bán hàng POS, **không** cướp focus bàn phím/ô nhập liệu của thu ngân, và **không** làm RAM trống hệ thống tụt xuống mức gây OS kill app bán hàng.
4. Chọn dứt khoát được **Variant A** hoặc **Variant B** dựa trên số liệu đo của S13.

### 🟡 Quyết định `CONDITIONAL GO` (Giữ nền tảng, chỉnh phương án phụ)
- **Trường hợp 1 (Overlay bị ROM POS chặn):** System Notification + Ting Ting hoạt động tốt, chỉ Popup Overlay bị app POS/OEM chặn → Bật chế độ fallback System Notification mặc định trên dòng POS đó, tiếp tục Phase 1.
- **Trường hợp 2 (1 APK vượt ngân sách RAM/APK):** Logic chạy ổn nhưng gói 1 APK làm app nặng trên máy 1 GB RAM → Giữ shared core, tách build flavor riêng cho `:app-pos` trước khi vào Phase 1.

### 🔴 Quyết định `NO-GO` (Dừng ngay — Đổi Transport trước khi code Full App)
Kích hoạt nếu xảy ra bất kỳ lỗi nghiêm trọng nào dưới đây trên máy POS thật:
- Google Play Services trên máy POS không ổn định hoặc FCM liên tục trễ/mất gói khi app POS đang chạy nền.
- **Hành động chuyển hướng ngay lập tức:** Dựng nhánh thử nghiệm đối chứng **Adaptive ETag HTTP Polling** (cơ chế `304 Not Modified` nhẹ RAM từ `:app-pos` v2.0.0) và/hoặc **WebSocket** trong chính Phase 0 này để đo lại toàn bộ 13 kịch bản trước khi sang Phase 1.
