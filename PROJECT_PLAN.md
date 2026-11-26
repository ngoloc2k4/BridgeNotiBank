# BridgeNotiBank — Master Project Plan (v1.0)

> **Ngày chốt kế hoạch:** 2026-11-26  
> **Trạng thái:** Bản kế hoạch thực thi đã thống nhất toàn bộ quyết định sản phẩm, ranh giới bảo mật, mô hình dữ liệu và lộ trình Phase 0 → Phase 6.  
> **Thay thế cho:** Kiến trúc cũ TingTing v2.0.0 (`app-sender` + `app-pos` + Cloudflare KV). Toàn bộ mã nguồn v2.0.0 được bảo toàn nguyên trạng tại Git tag `v2.0.0` / nhánh lưu trữ `legacy/tingting-v2`.  
> **Ngôn ngữ miền & ADR:** Xem [GLOSSARY.md](./GLOSSARY.md) và [docs/adr/](./docs/adr/).

---

## 0. Quy ước Trạng thái Quyết định

Mọi hạng mục trong kế hoạch này được gắn nhãn rõ ràng để không nhầm lẫn giữa yêu cầu đã chốt và giả định cần đo đạc:
- `[LOCKED]` — Đã chốt dứt điểm qua quá trình thống nhất yêu cầu (Q1–Q18) và ADR.
- `[PROPOSED]` — Phương án thiết kế đề xuất, có thể tinh chỉnh chi tiết khi code.
- `[TO VALIDATE]` — Bắt buộc kiểm chứng bằng số liệu/thiết bị thực tế ở Phase tương ứng (không đoán).
- `[OUT OF SCOPE]` — Chủ động loại khỏi MVP để giữ hệ thống gọn nhẹ và ổn định.

---

## 1. Tóm tắt Sản phẩm & Ranh giới MVP

**BridgeNotiBank** là hệ thống chuyển tiếp thông báo biến động số dư ngân hàng theo thời gian thực gồm một ứng dụng Android native duy nhất (`com.bridgenotibank.app`, Kotlin + XML Views, `minSdk 24`) và trạm trung chuyển Cloudflare Worker + Database bền vững.

### Mục tiêu cốt lõi `[LOCKED]`
1. **Một APK — Ba Mode loại trừ lẫn nhau:** Cài chung `com.bridgenotibank.app` cho cả **Sender (Gửi)**, **Receiver (Nhận)** và **POS**; chỉ kích hoạt tối đa 1 Mode tại một thời điểm thông qua `ModeController`. *(Độc lập `applicationId` với TingTing v2.0.0 để cài thử song song an toàn qua `adb install -i "com.android.vending"` trong suốt Phase 0–4).*
2. **Chỉ chuyển tiếp tiền vào (`credit`) & Privacy-first:** Chỉ quan sát thông báo từ danh sách app ngân hàng được chọn qua `NotificationListenerService`. Loại bỏ giao dịch trừ tiền (`debit`), không đọc SMS, không dùng `AccessibilityService`, không giữ phân loại khách Hàn/Trung/Việt.
3. **Custom Regex + Custom Memo linh hoạt sau OTP Gate:** Người dùng tự do cấu hình Custom Regex và tùy chọn `Custom Memo` theo từng Rule; mọi thông báo chứa dấu hiệu OTP/đăng nhập/mơ hồ đều bị `OTP Gate` chặn fail-closed và không bao giờ đẩy bản thô.
4. **Độ bền giao nhận theo Device-ACK & Cursor:** Lưu `Outbox` trước khi gửi, cấp `serverSequence` tăng dần, `Inbox` duy nhất theo `(recipientId, eventId)`, `ACK` riêng từng thiết bị, đồng bộ bù theo `Cursor` liên tục.
5. **Tối ưu tối đa cho máy POS Android 7 (1 GB RAM):** Không Compose, không DI nặng, không Room/SDK thừa; giữ RAM nhỏ gọn, không TTS trên POS, lịch sử cục bộ tối đa 50 Event, Popup 2 tầng không chiếm tiêu điểm.
6. **Single-Owner Backend + Verify-Before-Cleanup Archive:** 1 chủ sở hữu tự deploy trên Cloudflare Worker + Cloudflare D1 (`[TO VALIDATE]` Phase 3), định tuyến Telegram theo **User ID bắt buộc** + **Group/Topic fallback**, sao lưu tháng `VERIFIED` qua tải lại đối chiếu SHA-256 và dọn dữ liệu trên Cloud sau **Grace Period 24 giờ**.

### Ngoài phạm vi MVP `[OUT OF SCOPE]`
- Mã hóa đầu cuối (E2EE) — payload tối giản đi qua Cloudflare Worker của chính chủ sở hữu.
- Giao dịch trừ tiền (`debit`), phân loại ngôn ngữ Hàn/Trung/Việt.
- Tích hợp sâu phần mềm bán hàng POS, đối soát hóa đơn, camera/QR scanner.
- TTS trên máy POS, MTProto/Telegram client trên POS, Dashboard Web, Crash/Analytics SDK.
- Chạy đồng thời nhiều Mode trên cùng một thiết bị hoặc multi-tenant nhiều chủ quán trên 1 Worker.

---

## 2. Kiến trúc Hệ thống Tổng thể

```text
[Bank App Notification]
        │ (NotificationListenerService — Sender Mode ONLY)
        ▼
[Package Allowlist] ──(không thuộc allowlist / SMS)──► Bỏ qua
        │
        ▼
[OTP Gate (Fail-Closed)] ──(OTP / auth / login / mơ hồ)──► Từ chối (0 log, 0 storage, 0 network)
        │
        ▼
[Rule Engine: Credit-Only + Custom Regex + Optional Custom Memo]
        │
        ▼
[Normalized Transaction Event] ──► [Local Outbox SQLite] ──► [Sender Ting Ting / TTS]
                                          │
                                   HTTPS (Idempotent eventId + Owner/Device Auth)
                                          ▼
                         [Cloudflare Worker + Cloudflare D1 (#1)]
                             │                      │
         (FCM Wake-up/Payload A or B)        (Telegram Bot API)
                             │                      ▼
                             │         [Target User ID (Bắt buộc) / Group + Topic Fallback]
                             │          ├─ Topic: Realtime (tùy chọn)
                             │          ├─ Topic: Monthly Archive (JSON/CSV/Report + SHA-256)
                             │          └─ Topic: System Alerts / User ID DM
                             ▼
            ┌────────────────┴────────────────┐
            ▼                                 ▼
  [Receiver Mode]                       [POS Mode (Android 7, 1GB RAM)]
  - Inbox SQLite (Lâu dài)              - Inbox SQLite (Tối đa 50 Event)
  - Cursor Sync & Per-Device ACK        - Cursor Sync & Per-Device ACK
  - Quiet Hours (T2–CN) + 5p Cutoff     - Quiet Hours (T2–CN) + 5p Cutoff
  - System Noti + Ting Ting + TTS       - System Noti (Fallback) + 2-Tier POS Overlay + Ting Ting
```

### Kiến trúc Quyết định Cốt lõi (ADRs)
1. [ADR-0001: Single APK với 3 Mode loại trừ lẫn nhau](./docs/adr/0001-single-apk-three-exclusive-modes.md) `[LOCKED]`
2. [ADR-0002: Chọn FCM làm Transport Push ưu tiên có cổng kiểm chứng Phase 0](./docs/adr/0002-fcm-push-first-with-phase0-gate.md) `[PROPOSED → PHASE 0]`
3. [ADR-0003: Cloudflare D1, Single-Owner Bootstrap và Dọn Archive sau 24 giờ](./docs/adr/0003-cloudflare-d1-and-24h-archive-cleanup.md) `[PROPOSED → PHASE 3]`
4. [ADR-0004: Lọc Fail-Closed chỉ nhận tiền vào (Credit) kèm Custom Memo & Telegram Topic Routing](./docs/adr/0004-fail-closed-credit-only-with-custom-memo.md) `[LOCKED]`

---

## 3. Đặc tả Chức năng & Chính sách Đã khóa (`FR-01` → `FR-20`)

### 3.1. Vòng đời Mode & Đóng gói (`FR-01`, `FR-02`) `[LOCKED]`
- **Độc quyền Mode:** Chỉ có 3 Mode (`Sender`, `Receiver`, `POS`) + trạng thái `Stopped/Idle`.
- **`ModeController` & `modeGeneration`:** Mọi thao tác chuyển Mode khóa trạng thái, tăng `modeGeneration`, hủy các coroutine/network/TTS/overlay/Ting Ting thuộc generation cũ, sử dụng `PackageManager.setComponentEnabledSetting` để tắt `NotificationListenerService` khi rời Sender và tắt `FirebaseMessagingService` / receiver khi rời Receiver/POS.
- **Lazy Initialization:** Khởi tạo đúng thành phần thuộc Mode đang chạy; không khởi tạo TTS khi đang ở POS Mode.

### 3.2. Bộ lọc, Rule Engine & Event Schema (`FR-03` → `FR-07`) `[LOCKED]`
- **Chỉ tiền vào (`credit`):** Giao dịch ghi nợ (`-`, trừ tiền) bị bỏ qua ở Rule Engine & Validator.
- **OTP Gate độc lập:** Chặn mọi thông báo xác thực/OTP/đăng nhập/PIN trước khi áp Rule. Người dùng tự loại app SMS khỏi Allowlist. Không lưu thông báo gốc để debug; test Rule qua mẫu nhập tay (sanitized fixtures).
- **Custom Regex & Custom Memo:** Rule hỗ trợ regex tùy chỉnh theo `packageName` (ưu tiên kiểm chứng **RE2/J** ở Phase 2 để chống ReDoS trên Android 7 `[TO VALIDATE]`). Trường `memo` tắt mặc định ở preset chung, cho phép bật/tùy chỉnh linh hoạt theo từng Rule sau khi đã qua OTP Gate.
- **Chuẩn hóa số tiền:** Không dùng `Float`/`Double`. Dùng `amountMinor` (chuỗi/số nguyên 64-bit theo đơn vị nhỏ nhất, VD VND: `scale = 0`).
- **Schema Event chuẩn (Draft v1):**
  ```json
  {
    "schemaVersion": 1,
    "eventId": "uuid-v4-stable",
    "senderId": "device-uuid",
    "sourcePackage": "com.tpb.mb.gprsandroid",
    "bankLabel": "TPBank",
    "direction": "credit",
    "amountMinor": "150000",
    "currency": "VND",
    "scale": 0,
    "accountMasked": "***1234",
    "memo": null,
    "observedAt": "2026-11-26T12:00:00+07:00",
    "occurredAt": null,
    "ruleVersion": 1
  }
  ```

### 3.3. Pairing, Xác thực & Single-Owner Bootstrap (`FR-09`) `[LOCKED]`
- **Bootstrap Chủ sở hữu:** Không dùng Trust-On-First-Use (TOFU). Triển khai 1 bí mật **`OWNER_ADMIN_SECRET`** qua Cloudflare Wrangler secret. Ở lần cài Sender đầu tiên, chủ máy nhập secret này 1 lần để đổi lấy **Owner Device Credential** (lưu trong Android Keystore).
- **Pairing thiết bị Nhận / POS:** Sender tạo mã ghép nối 1 lần có thời hạn ngắn (`PairingCode`); Receiver/POS nhập mã kèm tên thiết bị + Role -> trạng thái `pending`; Sender duyệt -> Backend cấp credential có scope riêng cho thiết bị đó (`Device`). Có màn hình danh sách & thu hồi (`revoke`) tức thì.

### 3.4. Giao diện POS 2 Tầng, Âm thanh & Quiet Hours (`FR-13` → `FR-16`) `[LOCKED]`
- **POS Overlay 2 tầng (`POS Mode`):**
  - *Tầng 1 (Banner gọn):* Hiện dạng tin nhắn ngắn ngay khi có Event mới (`FLAG_NOT_FOCUSABLE`, không chiếm tiêu điểm app bán hàng, tự tắt sau ~10s `[PROPOSED]`). Nếu Event mới hơn đến trong lúc Banner đang mở, **thay thế ngay nội dung bằng Event mới nhất** và reset bộ đếm thời gian. **Không phân màu theo mức tiền.**
  - *Tầng 2 (Floating Detail Card):* Khi thu ngân **chạm vào Banner**, mở thẻ chi tiết nổi tại chỗ hiển thị đầy đủ trường Event + nút `Đóng` + nút xem nhanh `Lịch sử 50 GD`. Thẻ chi tiết không tự đóng bằng timer khi người dùng đang đọc.
  - *Fallback:* Luôn tạo System Notification của Android song song/dự phòng khi quyền Overlay bị chặn hoặc tắt.
- **Quy tắc Event Trễ (Old-Event Cutoff):** Event có tuổi vượt quá **5 phút** khi máy đích mới đồng bộ lại (replay sau mất mạng) vẫn được ghi vào Inbox nhưng **không bật Popup / không phát Ting Ting / không đọc TTS**.
- **Quiet Hours (Lịch im lặng theo ngày):** Hỗ trợ cài đặt nhiều khung giờ im lặng riêng biệt cho từng ngày trong tuần (Thứ 2 → Chủ nhật) trên Receiver & POS (tắt âm/popup trong khung giờ nghỉ, vẫn lưu Inbox đầy đủ).
- **Âm thanh & TTS:**
  - *Ting Ting:* File âm thanh cục bộ siêu nhẹ, bật/tắt độc lập trên cả 3 Mode, có **tùy chọn phát qua kênh `USAGE_ALARM`** (để không lỡ tiếng khi máy vô tình gạt im lặng).
  - *TTS:* Chỉ có trên Sender & Receiver (tắt mặc định); POS **không khởi tạo TTS**.

### 3.5. Telegram Routing & Monthly Archive (`FR-18`, `FR-19`) `[LOCKED]`
- **Telegram Target Fallback Chain:** Khi bật tích hợp Telegram, **`targetUserId` là bắt buộc**. Logic định tuyến cho từng loại bản tin (`Realtime`, `Archive`, `Alerts`):
  1. Nếu có `groupId` **và** `topicId` (`message_thread_id`) → Gửi vào Topic đó trong Group.
  2. `Else if` chỉ có `groupId` (trống `topicId`) → Gửi vào luồng chính của Group.
  3. `Else` (trống cả `groupId` và `topicId`) → Gửi trực tiếp về **`targetUserId`**.
- **Monthly Archive State Machine:**
  `PREPARED → UPLOADING → VERIFYING → VERIFIED → CLEANUP_PENDING → CLEANED`
  - Chốt mốc tháng theo `acceptedAt` trên server (múi giờ `Asia/Ho_Chi_Minh`, quy đổi UTC).
  - Xuất JSON (nguồn restore chuẩn) + CSV (chống formula injection) + Report + Manifest có SHA-256.
  - Phải tải ngược lại bytes từ Telegram để verify khớp hash/count/totals mới được chuyển sang `VERIFIED`.
  - **Grace Period 24 giờ (1 ngày):** Sau khi Archive đạt `VERIFIED` đúng 24 giờ, thực thi cleanup theo lô các Event của tháng cũ trên Cloudflare D1 để bảo vệ hạn mức miễn phí (giữ lại `ArchiveReceipt` và watermark).

---

## 4. Chiến lược Giao nhận & Sổ theo dõi Quyết định Mở (`Decision Register`)

Không khóa công nghệ trước khi có số đo thực tế. Các mục dưới đây giữ mở có kiểm soát:

| Quyết định | Trạng thái | Điều kiện để chốt | Mốc chốt |
| :--- | :--- | :--- | :--- |
| **FCM Primary Transport** | `[TO VALIDATE]` | Callback nền, Android 7 + Play Services, Doze, force-stop, cold start, RAM trên POS thật | **Gate 0 (Phase 0)** |
| **FCM Payload A (Minimal Event) vs B (Signal-only)** | `[TO VALIDATE]` | So sánh độ trễ p50/p95, PSS RAM, số request D1 và rò rỉ metadata qua Google | **Gate 0 (Phase 0)** |
| **Fallback Transport** (Adaptive ETag Polling vs WebSocket) | `[PROPOSED]` | Kích hoạt benchmark nếu FCM trượt Gate 0; ưu tiên Adaptive ETag Polling (kiểu `:app-pos` v2.0.0) cùng WebSocket | **Gate 0 (nếu No-Go)** |
| **1 APK vs Tách riêng Flavor POS** | `[LOCKED WITH ESCAPE]` | Nếu 1 APK vượt ngân sách RAM/APK trên POS Android 7 thật dù đã lazy-init | **Gate 0 / Gate 4** |
| **Cloudflare D1 vs Durable Objects SQLite** | `[PROPOSED #1: D1]` | Benchmark atomic event+delivery claim, SQL cursor, archive batch query và Free Tier quota | **Gate 3 (Phase 3)** |
| **Regex Engine (RE2/J vs Java Regex + Timeout)** | `[TO VALIDATE]` | Tương thích Android 7 API 24, kích thước APK/RAM tăng thêm, bộ fixture ReDoS | **Gate 2 (Phase 2)** |
| **Ngưỡng PSS RAM / APK chính thức** | `[TO VALIDATE]` | Đo baseline POS thật trước & sau khi cài app (mục tiêu tham khảo: không lag/ANR POS, idle nhẹ nhất có thể) | **Gate 0 & Gate 4** |

---

## 5. Lộ trình Triển khai & Exit Gates (`Phase 0 → Phase 6`)

> **Quy tắc sắt:** Hoàn thành **Phase 0 (POS Go/No-Go)** trước khi chuyển cấu trúc thư mục toàn repo hoặc viết tính năng đầy đủ.

| Phase | Tên Giai đoạn | Hạng mục trọng tâm | Tiêu chí Qua Cổng (Exit Gate) |
| :--- | :--- | :--- | :--- |
| **Phase 0** | **POS Go/No-Go Prototype** | Prototype tối giản FCM A vs B, Worker+D1 stub, 2-Tier POS Overlay, Ting Ting, kịch bản Doze/Kill/Burst trên máy POS Android 7 thật | Có biên bản đo p50/p95, RAM PSS, xác nhận **GO** cho FCM + 1 APK (hoặc chốt chuyển sang Adaptive Polling / tách APK) — *Xem chi tiết tại [docs/PHASE_0_PLAN.md](./docs/PHASE_0_PLAN.md)* |
| **Phase 1** | **Android Foundation & ModeLifecycle** | Dựng khung `app/` Single APK `com.bridgenotibank.app`, `ModeController` + `modeGeneration`, SQLite schemas (Outbox/Inbox/Cursor/QuietHours), Ting Ting (`USAGE_ALARM` toggle), màn hình Diagnostics & Test giả lập | 6 chiều chuyển đổi Mode (`Sender↔Receiver↔POS`) sạch tài nguyên 100%, không callback/service rò rỉ |
| **Phase 2** | **Sender, OTP Gate & Rule Engine** | `NotificationListenerService`, Allowlist (chặn SMS), `OTP Gate` fail-closed, Rule Editor + Custom Regex + Custom Memo (tắt mặc định), chuẩn hóa `amountMinor`, Rule Tester UI, Outbox retry, Sender TTS | 100% fixture thực tế + OTP + ReDoS pass; bằng chứng audit không lưu/gửi/log thông báo thô |
| **Phase 3** | **Backend Cloudflare Worker + D1** | Khóa D1 qua benchmark, `OWNER_ADMIN_SECRET` bootstrap, Pairing Code 1 lần + Scope Credential + Revoke, Event idempotency, `serverSequence`, Cursor replay, Per-device ACK | Khởi động lại Worker/DB không mất Event; retry/ACK đồng thời an toàn; thiết bị offline đồng bộ bù không sót/lặp |
| **Phase 4** | **Receiver, 2-Tier POS & Hardening** | Receiver Inbox + TTS; POS 2-Tier Overlay (thay thế nóng + Detail Card) + System Notification Fallback + 50-item history; Quiet Hours T2–CN; Ngưỡng trễ 5 phút; Soak test 24–72h | Soak test POS không crash/ANR/lag app bán hàng; replay không lặp âm/popup; PSS ổn định không leak RAM |
| **Phase 5** | **Telegram Routing & Monthly Archive** | Định tuyến Telegram `User ID + Group/Topic Fallback`; State machine Archive tháng; JSON/CSV/Report/Manifest SHA-256; Download verify; Dọn D1 sau `VERIFIED` + 24h; Restore drill vào DB trống | Tải lại Archive khớp 100% hash/count/total; restore thành công không phát âm/popup phụ; dọn đúng dữ liệu tháng cũ |
| **Phase 6** | **Release & Chuyển đổi Production** | Build Release CI/CD ký keystore chuẩn + SHA-256; Hướng dẫn `adb install -i "com.android.vending"`; Kiểm thử song song cùng TingTing v2.0.0; Chuyển đổi chính thức & gỡ bản cũ | Release lặp lại ổn định trên CI/CD; tài liệu vận hành & khôi phục thảm họa đầy đủ |

---

## 6. Backlog Ưu tiên (`P0 → P5`)

### P0 — Blocker / Phase 0 Proof First (Ưu tiên tuyệt đối hiện tại)
- [ ] Ghi nhận model chính xác, bản dựng Android 7, phiên bản Google Play Services và RAM trống baseline của máy POS thật.
- [ ] Dựng Cloudflare Worker + D1 tối giản cho Phase 0 (`/phase0/push`, `/phase0/sync`, `/phase0/ack`).
- [ ] Dựng Prototype APK kiểm thử **FCM Payload A vs B** trên POS thật (foreground, background khi POS app mở, screen off/Doze, kill process, reboot).
- [ ] Kiểm chứng **2-Tier POS Overlay** (`FLAG_NOT_FOCUSABLE` Banner + Tap Detail Card) và fallback System Notification trên app bán hàng POS thật.
- [ ] Kiểm chứng âm thanh **Ting Ting** (kênh thường vs `USAGE_ALARM`) khi app POS đang có âm thanh riêng.
- [ ] Thu thập bảng đo `PSS`, available RAM, CPU, latency p50/p95/p99 và xuất **Biên bản Go/No-Go Phase 0**.

### P1 — Core Android (`app/`)
- [ ] Nhánh `legacy/tingting-v2` được khóa an toàn; dọn sang cấu trúc `app/` + `backend/` khi bắt đầu Phase 1.
- [ ] `ModeController` với `modeGeneration` + bật/tắt component qua `PackageManager`.
- [ ] SQLite migrations cho `settings`, `rules`, `quiet_hours_schedule`, `outbox`, `inbox`, `cursor`, `device_auth`.
- [ ] Module phát Ting Ting dùng chung cho cả 3 Mode + tùy chọn `USAGE_ALARM`.

### P2 — Sender & Privacy Pipeline
- [ ] Package Allowlist picker (loại trừ mặc định SMS/system noise).
- [ ] `OTP Gate` fail-closed độc lập trước Rule Engine.
- [ ] Rule Editor + Custom Regex + Custom Memo + Sanitized Fixture Tester UI.
- [ ] Đánh giá hiệu năng & kích thước **RE2/J** trên Android 7.
- [ ] Outbox persistence + WorkManager/backoff retry + TTS tùy chọn cho Sender.

### P3 — Cloudflare Worker & D1 Backend
- [ ] Benchmark D1 (transactional claim, concurrent ACK, Free Tier quota estimation).
- [ ] `OWNER_ADMIN_SECRET` bootstrap & Android Keystore token storage.
- [ ] Pairing Code generator, pending approval list, scoped bearer token hash, device revoke.
- [ ] Idempotent `POST /events`, `GET /sync?cursor=...`, `POST /ack`, FCM dispatcher.

### P4 — Receiver, POS UX & Reliability Hardening
- [ ] Receiver Inbox + Event Detail + TTS.
- [ ] POS 2-Tier Overlay + bounded 50-item history + Notification fallback.
- [ ] Per-weekday Quiet Hours (Thứ 2–Chủ nhật, nhiều khung giờ/ngày).
- [ ] Rule 5 phút cho old-event replay.
- [ ] Burst test (10–20 GD liên tiếp, >= 100 GD tích lũy) & Soak test 24–72 giờ trên POS thật.

### P5 — Telegram Routing, Archive & Handover
- [ ] Telegram routing fallback (`Group+Topic -> Group -> User ID bắt buộc`).
- [ ] Monthly Archive worker job + state machine + chunking dưới giới hạn Telegram/Worker.
- [ ] Download-back SHA-256 verification + Cleanup sau **Grace Period 24 giờ**.
- [ ] Automated Restore Drill vào D1 trống.
- [ ] CI/CD GitHub Actions signed release `com.bridgenotibank.app` + tài liệu bàn giao.

---

## 7. Quản trị Rủi ro Chính (`Top Risks`)

| Rủi ro | Mức độ | Biện pháp giảm thiểu trực tiếp |
| :--- | :--- | :--- |
| **FCM bị trễ/chặn bởi Doze trên POS Android 7** | Rất cao | Đo ngay tại Phase 0; luôn giữ Cursor Sync làm nguồn sự thật; sẵn sàng chuyển sang **Adaptive ETag Polling** nếu không đạt |
| **Overlay POS cản trở thao tác thu ngân hoặc bị hệ điều hành chặn** | Cao | Banner dùng `FLAG_NOT_FOCUSABLE` không lấy focus; Notification hệ thống luôn chạy làm fallback; chạm mới mở thẻ chi tiết |
| **Xóa dữ liệu D1 sau Archive + 24h khiến máy tắt > 1 ngày mất sync** | Cao | Chỉ xóa khi đã tải lại từ Telegram & verify SHA-256 thành công (`VERIFIED`); máy offline dài ngày tra cứu qua file Archive trên Telegram Topic |
| **Custom Memo / Regex làm lọt nội dung nhạy cảm hoặc treo parser (ReDoS)** | Cao | `OTP Gate` luôn chạy trước Rule; giới hạn độ dài input/timeout parser; ưu tiên kiểm chứng RE2/J ở Phase 2 |
| **Chế độ chuyển Mode rò rỉ callback hoặc chạy song song 2 Mode** | Trung bình/Cao | Khóa chuyển trạng thái + `modeGeneration` + tắt component qua `PackageManager` + test 6 chiều chuyển đổi ở Gate 1 |
