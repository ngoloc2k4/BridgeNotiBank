# Trạng thái triển khai

- Repo mới private: https://github.com/ngoloc2k4/BridgeNotiBank ; không sửa repo cũ.
- P0a tài liệu: commit `6a9bae5391c5ab8690b69110e10233f88265e56a`, [CI xanh](https://github.com/ngoloc2k4/BridgeNotiBank/actions/runs/45671920066).
- Khóa ký dev: đã tạo riêng, đưa vào bốn Actions Secrets và xóa file tạm local; không trong repo/cache, chưa phải APK production.
- P0a Android: đang xây prototype release CI-only, shared Gradle cache, test policy ngày VN và validation sự kiện.
- P0b: popup/notification/Ting Ting local test dữ liệu giả đang triển khai; FCM/Worker/D1 và UI credential tiếp theo sau CI xanh.
- P0c: chưa kiểm chứng. ADB không có thiết bị; người dùng xác nhận chưa có POS kết nối/cloud mới. Chưa có số đo RAM/latency thực.
- P1–P5: pending, phụ thuộc Go/No-Go POS.

Không build APK/Gradle/test Android ở local. Artifact chỉ sinh trong GitHub Actions, không dùng CI xanh làm kết luận POS đạt.
