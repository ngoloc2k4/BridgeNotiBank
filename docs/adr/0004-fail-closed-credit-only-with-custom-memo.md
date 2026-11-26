# 0004 — Lọc Fail-Closed chỉ nhận tiền vào (Credit) kèm Custom Memo & Telegram Topic Routing

- **Status**: accepted

BridgeNotiBank chỉ chuyển tiếp giao dịch **tiền vào (`credit`)** khớp Rule trong danh sách Package ngân hàng cho phép (bỏ qua hoàn toàn giao dịch trừ tiền, bỏ phân loại ngôn ngữ Hàn/Trung/Việt). Người dùng được phép cấu hình tự do **Custom Regex** và **Custom Memo** theo từng Rule, đứng sau **OTP Gate** fail-closed; đồng thời hỗ trợ định tuyến Telegram có fallback (`Group + Topic -> Group -> User ID bắt buộc`).

## Considered Options
- **Cấm hoàn toàn `memo` và ép độ dài cứng**: An toàn tối đa nhưng làm mất khả năng tùy biến regex/nội dung đối chiếu của cửa hàng khi cần.
- **Tự động phân loại Unicode Hàn/Trung/Việt & chặn từ khóa cứng ở mọi package**: Tăng phức tạp bảo trì cho kịch bản thực tế chỉ cần một chuẩn thông báo chung.

## Consequences
- Người dùng tự loại trừ ứng dụng SMS khỏi Package Allowlist; mọi notification chứa nội dung xác thực/OTP/mơ hồ hoặc không khớp Rule đều bị **OTP Gate** chặn theo cơ chế fail-closed và không bao giờ gửi bản thô.
- Tại POS, popup hiển thị theo mô hình **2 tầng thay thế nóng**: banner gọn mới nhất thay thế banner cũ (~10s, không tô màu phân mức tiền), chạm vào mới mở thẻ chi tiết nổi; vẫn giữ tùy chọn `USAGE_ALARM` cho Ting Ting.
- Khi bật Telegram, `targetUserId` là trường bắt buộc để đảm bảo mọi cảnh báo và archive luôn có đích đến ngay cả khi không điền `groupId` hoặc `topicId`.
