# Trạng thái triển khai

- Repo mới private: https://github.com/ngoloc2k4/BridgeNotiBank ; không sửa repo cũ.
- P0a tài liệu: commit `6a9bae5391c5ab8690b69110e10233f88265e56a`, [CI xanh](https://github.com/ngoloc2k4/BridgeNotiBank/actions/runs/45671920066).
- Khóa ký dev: đã tạo riêng, đưa vào bốn Actions Secrets và xóa file tạm local; không trong repo/cache, chưa phải APK production.
- P0a Android: [CI xanh commit 6e28517](https://github.com/ngoloc2k4/BridgeNotiBank/actions/runs/45673749859), signed release APK/checksum và test/lint reports trong artifact. Shared Gradle cache đã có cache hit ở các run sau.
- P0b code: [CI xanh commit 51b2e64](https://github.com/ngoloc2k4/BridgeNotiBank/actions/runs/45675356969), UI credential Keystore/Cloudflare secrets, FCM A/B, D1 prototype/schema, test API và APK release. [CI xanh commit 27b7e37](https://github.com/ngoloc2k4/BridgeNotiBank/actions/runs/45676057362) đã kiểm guard callback/ACK qua ngày và priority. Chưa deploy cloud hoặc đo POS thật.
- P0c: chưa kiểm chứng. ADB không có thiết bị; người dùng xác nhận chưa có POS kết nối/cloud mới. Chưa có số đo RAM/latency thực.
- P1–P5: đang triển khai theo yêu cầu tiếp tục toàn bộ; nghiệm thu POS/cloud tách riêng và chưa kiểm chứng.

Không build APK/Gradle/test Android ở local. Artifact chỉ sinh trong GitHub Actions, không dùng CI xanh làm kết luận POS đạt.
