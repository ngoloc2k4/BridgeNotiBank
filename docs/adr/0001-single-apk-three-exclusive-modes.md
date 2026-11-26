# 0001 — Single APK với 3 Mode loại trừ lẫn nhau

- **Status**: accepted (pending Phase 0 hardware gate)

BridgeNotiBank đóng gói thành **một APK duy nhất** (`com.bridgenotibank.app`, Kotlin + XML Views, `minSdk 24`) tích hợp ba Mode loại trừ lẫn nhau (**Sender**, **Receiver**, **POS**) thông qua `ModeController`, `modeGeneration` và cơ chế lazy-init / bật tắt component động bằng `PackageManager`.

## Considered Options
- **Giữ mô hình 2 APK tách biệt** (giống TingTing v2.0.0: `:app-sender` + `:app-pos` 43 KB zero-dependency): Tối ưu tuyệt đối cho POS nhưng tăng gấp đôi công sức phát hành, kiểm thử, đồng bộ phiên bản và cấu hình người dùng.
- **1 APK duy nhất với 3 Mode loại trừ lẫn nhau**: Dễ cài đặt, dễ ký/cập nhật tập trung một bản release duy nhất và giảm chi phí bảo trì.

## Consequences
- Phải tránh Jetpack Compose, DI nặng và SDK không cần thiết để APK/RAM vẫn đủ nhẹ cho POS Android 7 (1 GB RAM).
- Khi chuyển Mode, `ModeController` phải tăng `modeGeneration`, hủy mọi callback/retry cũ và vô hiệu hóa component không thuộc Mode hiện tại (`NotificationListenerService` chỉ bật ở Sender; Receiver/FCM chỉ nhận ở Receiver/POS).
- **Cổng thoát**: Nếu Phase 0 đo được kích thước APK hoặc RAM PSS trên POS thật vượt ngưỡng chấp nhận, tách riêng build flavor `:app-pos` nhưng vẫn dùng chung core module.
