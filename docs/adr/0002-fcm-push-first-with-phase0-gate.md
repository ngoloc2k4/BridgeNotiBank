# 0002 — Chọn FCM làm Transport Push ưu tiên có cổng kiểm chứng Phase 0

- **Status**: superseded (30/12/2026, kiến trúc ntfy + Telegram, không Firebase/Worker) — formerly proposed (requires Phase 0 Go/No-Go on Android 7 POS)

BridgeNotiBank chọn **Firebase Cloud Messaging (FCM)** làm tín hiệu đẩy ưu tiên (Wake-up / Minimal Payload) từ Cloudflare Worker xuống Receiver/POS, kết hợp cơ chế **Cursor / Replay** qua HTTPS trên database bền vững để bù đắp trường hợp push mất hoặc đảo thứ tự.

## Considered Options
- **Adaptive ETag HTTP Polling** (đang dùng ở TingTing v2.0.0 `:app-pos`): Rất nhẹ RAM (`304 Not Modified`), không phụ thuộc Google Play Services, nhưng vẫn phải chạy polling timer liên tục theo chu kỳ (2s–30s).
- **WebSocket kết nối liên tục**: Độ trễ thấp nhưng tốn RAM/pin để duy trì foreground service và socket trước Doze/OEM killer trên POS 1 GB RAM.
- **FCM Push + Cursor Replay**: Tận dụng kết nối Play Services có sẵn của hệ thống, không cần tự giữ socket 24/7.

## Consequences
- Bắt buộc thực hiện **Phase 0 (Go/No-Go)** trên máy POS Android 7 thật để so sánh Payload A (event tối giản) với Payload B (signal-only) qua kịch bản background, Doze, process kill và burst.
- Nếu FCM trên POS bị Doze trì hoãn hoặc ngốn RAM vượt mức chấp nhận, **Adaptive ETag HTTP Polling** là ứng viên fallback ưu tiên số 1 bên cạnh WebSocket.
