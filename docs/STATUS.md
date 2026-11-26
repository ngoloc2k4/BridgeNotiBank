# Trạng thái triển khai

Repo mới riêng: https://github.com/ngoloc2k4/BridgeNotiBank ; chưa public, không sửa repo khác.

- CI commit `2bfb695a04ff507dde2f3ccf93ac6c7050d4035e`: [tất cả job xanh](https://github.com/ngoloc2k4/BridgeNotiBank/actions/runs/45684967607), gồm emulator Android 7 runtime tests cho local day store/Keystore/sáu chuyển mode. Các chỉnh sửa tiếp sau đang chờ run exact SHA trước bàn giao.
- CI `87ab52a118ffd8143b25ce94a4391610c86de4d1`: build APK release, unit/backend/doc tests xanh; emulator Android 7 tìm thấy lỗi SQLite PRAGMA và đã sửa trong `2bfb695`.
- APK chỉ được tạo trong GitHub Actions; ký dev dùng encrypted Actions secrets, keystore runner bị xóa; không có signing material trong tracked files.
- Shared Gradle cache được restore trên main; Gradle chỉ có một cache owner. Emulator runtime job chỉ đọc cache.
- Android đã có modes Gửi/Nhận/POS (pause độc lập), listener allowlist/rule RE2/J, OTP/auth fail-closed trước parser, daily sender outbox/receiver receipt với retry hiển thị trước ACK, Ting Ting ba mode, TTS Gửi/Nhận, D1 online history, 50 notification cards POS fallback, popup queue và FCM replay/cursor.
- Backend đã có D1 migrations, role-scoped credentials, one-use pairing + approval, revoke, event idempotency, per-recipient ACK/cursor, retry leases, Telegram realtime tùy chọn, monthly JSON/CSV/report/manifest, re-download/hash verification, watermark cleanup, tombstones và restore không side effect.
- App UI có nhập credential, provision D1/Worker mới, secrets, bot Group, quản lý thiết bị và restore. Không có Firebase/service credentials hardcode.
- Chưa có POS/ADB hoặc tài khoản Worker/D1/Firebase/Telegram mới được cung cấp. Không tuyên bố overlay, RAM, FCM, provisioning live, Telegram lưu trữ hoặc cloud deletion đã được nghiệm thu trên thiết bị/tài khoản thật. Fixture/preset TPBank/ShinhanBank thật còn thiếu.
