# Trạng thái triển khai

Repo mới riêng: https://github.com/ngoloc2k4/BridgeNotiBank ; chưa public, không sửa repo khác.

- Code commit `8c3f3d61cfbe6a98af502676feb90c60071d3a41`: [CI toàn bộ xanh](https://github.com/ngoloc2k4/BridgeNotiBank/actions/runs/45757460934). Backend, kiểm tra docs, Android unit/lint/release APK và emulator Android 7 đều pass.
- APK CI artifact: `BridgeNotiBank-dev-8c3f3d61cfbe6a98af502676feb90c60071d3a41`, kích thước 497,432 bytes, SHA-256 `8b742de30e9ce6ec348e5f3849850644b9238bfe402d968fefa1c811a08366c3`; artifact tải trong [run CI](https://github.com/ngoloc2k4/BridgeNotiBank/actions/runs/45757460934) còn hạn 14 ngày.
- CI trước đó `87ab52a118ffd8143b25ce94a4391610c86de4d1` phát hiện SQLite PRAGMA không tương thích Android 7; bản sửa đã được xác minh trong emulator và các run sau.
- APK chỉ được tạo trong GitHub Actions; ký dev dùng encrypted Actions secrets, keystore runner bị xóa; không có signing material trong tracked files.
- Shared Gradle cache được restore trên main; Gradle chỉ có một cache owner. Emulator runtime job chỉ đọc cache.
- Android đã có modes Gửi/Nhận/POS (pause độc lập), listener allowlist/rule RE2/J, heuristic OTP/auth marker filter trước parser, daily sender outbox/receiver receipt với retry hiển thị trước ACK, Ting Ting ba mode, TTS Gửi/Nhận, D1 online history, 50 notification cards POS fallback, popup queue và FCM replay/cursor.
- Backend đã có D1 migrations, role-scoped credentials, one-use pairing + approval, revoke, event idempotency, per-recipient ACK/cursor, retry leases, Telegram realtime tùy chọn, monthly JSON/CSV/report/manifest, re-download/hash verification, watermark cleanup, tombstones và restore không side effect.
- App UI có nhập credential, provision D1/Worker mới, secrets, bot Group, quản lý thiết bị và restore. Không có Firebase/service credentials hardcode.
- Chưa có POS/ADB hoặc tài khoản Worker/D1/Firebase/Telegram mới được cung cấp. Không tuyên bố overlay, RAM, FCM, provisioning live, Telegram lưu trữ hoặc cloud deletion đã được nghiệm thu trên thiết bị/tài khoản thật. Fixture TPBank/ShinhanBank là dữ liệu giả, chỉ kiểm parser.
