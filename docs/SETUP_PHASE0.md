# Cài prototype Phase 0

APK release lấy từ artifact workflow CI của commit cần thử. Mọi Android build/test chạy Actions, không chạy Gradle local. Development signature ổn định nằm trong Actions Secrets; không có keystore trong repo/cache/local.

1. Tạo Firebase project và Android app **mới**, package `vn.bridgenotibank`, FCM HTTP v1 được bật. Không cần nhúng google-services.json; lấy project ID, app ID, project number/sender ID và Android API key để nhập UI.
2. Tạo Worker/D1 **mới**; dùng `backend/worker.mjs`, chạy `backend/migrations/0001_phase0.sql`, binding tên `DB`. Xem [backend setup](../backend/README.md). Prototype chưa tự tạo tài khoản/cloud resource; không sử dụng Worker/D1 của repo khác.
3. Mở “Thiết lập cloud” trên máy quản trị. Nhập URL Worker, Cloudflare account/tên script, API token quyền chỉnh Worker secret, admin credential ngẫu nhiên và Firebase service-account JSON. Bấm chuyển secret sang server. Token Cloudflare và service-account không lưu cấu hình máy nhận, không gửi qua GitHub; UI xóa hai ô đó sau chuyển thành công. Cấp quyền Cloudflare token tối thiểu cần thiết trên tài khoản/resource mới.
4. Nhập device ID thử và credential riêng máy nhận (ngẫu nhiên ít nhất 32 ký tự), bấm tạo máy nhận. Backend chỉ lưu hash credential; không dùng admin credential cho recipient.
5. Trên POS, nhập URL/credential riêng và bốn trường Firebase, bấm lưu/đăng ký. Chỉ config nhận được mã hóa Keystore để dùng sau khởi động lại. UI không đưa admin/service-account sang POS tự động.
6. Cấp overlay/notification, bật Ting Ting; thử popup giả trước. Từ máy quản trị bấm gửi A hoặc B. Nhãn synthetic phải bắt đầu `TEST `; D1 có event/pending trước push.
7. Đối soát D1 deliveries ACK, receipt count local (không payload), popup/âm. Nút sync chỉ lấy tối đa 100 event thử theo trang, không tự phát âm dữ liệu replay.
8. Làm ma trận [Phase 0](../PHASE_0_POS.md) và ghi số đo thật; CI xanh không thay thế phép đo này.

Giới hạn prototype: chưa production pairing/revoke UI, scheduler retry, archive tháng, banking parser hoặc ba mode đầy đủ. Cấu hình màn hình quản trị phải do chủ thiết bị thao tác; không cài secret quản trị vào POS chia sẻ. Không public credential hoặc ghi chúng vào issue/log/screenshot.

Khi Google Play services/OS không cho start receive service ở nền (đặc biệt normal priority Android mới), prototype ghi mã cần sync và dữ liệu vẫn ở D1. Ghi nhận ca này trong so sánh A/B/priority; không coi service là cách vượt hạn chế nền.
