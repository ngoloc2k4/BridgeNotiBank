# 0003 — Cloudflare D1, Single-Owner Bootstrap và Dọn Archive sau 24 giờ

- **Status**: superseded (30/12/2026, kiến trúc ntfy + Telegram, không Firebase/Worker) — formerly proposed (DB benchmark scheduled in Phase 3)

Backend dùng mô hình **Single-owner tự host** trên một Cloudflare Worker + **Cloudflare D1** (ứng viên số 1 cho cả dữ liệu vận hành và metadata Archive), khởi tạo chủ sở hữu bằng `OWNER_ADMIN_SECRET` một lần (không dùng Trust-On-First-Use), và xóa dữ liệu tháng trên Cloud DB sau khi Archive đạt `VERIFIED` cộng **Grace Period 24 giờ**.

## Considered Options
- **Cloudflare KV TTL 3 ngày** (TingTing v2.0.0): Không hỗ trợ giao dịch SQL nguyên tử, khó truy vấn `serverSequence`, cursor liên tục và báo cáo cuối tháng.
- **Durable Objects SQLite**: Mạnh về trạng thái tập trung nhưng phức tạp hơn khi truy vấn báo cáo/archive toàn cục và ràng buộc gói Cloudflare Free Tier.
- **Multi-tenant với Grace Period 7–30 ngày**: Tốn dung lượng và quota đọc/ghi D1 miễn phí, tăng phức tạp phân quyền.

## Consequences
- Chủ máy cài đặt bằng `OWNER_ADMIN_SECRET` đặt trong Worker secret để nhận `Owner Device Credential`, sau đó duyệt các máy Receiver/POS qua Pairing Code dùng một lần có scope riêng.
- Dữ liệu tháng đã `VERIFIED` (tải lại kiểm tra SHA-256, số lượng, tổng tiền) được dọn theo lô đúng 24 giờ sau khi verify xong nhằm bảo toàn dung lượng Cloudflare Free Tier; thiết bị offline lâu hơn 24 giờ qua kỳ đóng tháng sẽ tra cứu lịch sử cũ trên Telegram Archive.
- Luôn giữ bảng `ArchiveReceipt` và watermark tối giản sau cleanup để chống archive lặp hoặc xung đột sequence.
