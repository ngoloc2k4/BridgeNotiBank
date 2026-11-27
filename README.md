# BridgeNotiBank

[![Phase 0 CI & Release](https://github.com/ngoloc2k4/BridgeNotiBank/actions/workflows/phase0-ci.yml/badge.svg)](https://github.com/ngoloc2k4/BridgeNotiBank/actions/workflows/phase0-ci.yml)
[![Latest Release](https://img.shields.io/github/v/release/ngoloc2k4/BridgeNotiBank?color=10B981&label=ci-latest)](https://github.com/ngoloc2k4/BridgeNotiBank/releases/tag/ci-latest)
[![Android minSdk](https://img.shields.io/badge/Android-minSdk%2024-blue)](https://developer.android.com)
[![Architecture](https://img.shields.io/badge/Architecture-Clean%20%7C%20Fail--Closed-purple)](#architecture)

Cầu nối chuyển tiếp thông báo biến động số dư ngân hàng một chiều (chỉ nhận tiền vào `credit`) từ trạm **Sender** tới **Receiver** và **POS** (`com.bridgenotibank.app`, Kotlin + XML Views, `minSdk 24`), đồng bộ qua Cloudflare Worker + Cloudflare D1 và thông báo tức thời tới Telegram Bot.

---

## 🏛️ Kiến Trúc Hệ Thống (Architecture)

```text
[ Ngân Hàng / Ví Điện Tử ] (VCB, MB, TCB, MoMo, ACB,...)
           │
           ▼ (NotificationListenerService)
 ┌─────────────────────────────────────────────────────────┐
 │ SENDER STATION (Android App)                            │
 │  ├── OtpGate (Fail-Closed: 0 OTP leak, 0 Raw Log)       │
 │  ├── Credit Filter (+ only, reject debit & card swipe)  │
 │  ├── TingTing Sound Synthesizer + Vietnamese TTS        │
 │  └── SQLite Store & Outbox Dispatcher                   │
 └─────────────┬─────────────────────────────┬─────────────┘
               │                             │
       (Direct / Custom Tpl)       (Idempotent HTTPS Ingest)
               ▼                             ▼
       [ Telegram Bot ]             [ Cloudflare Worker ]
       (HTML-escaped alerts)        (D1 Monotonic Sequence)
                                             │
                                    (FCM Push / Replay Sync)
                                             ▼
                                  [ RECEIVER & POS STATIONS ]
                                  (Floating Banner & POS HUD)
```

---

## ⚡ Tính Năng Cốt Lõi

1. **3 Chế độ hoạt động độc lập (Exclusive Modes):**
   - **Sender Station:** Đọc thông báo biến động số dư từ app ngân hàng, phát âm thanh chuông TingTing / giọng đọc tiếng Việt, chuyển tiếp tức thì tới Telegram và Cloudflare Worker.
   - **Receiver Station:** Nhận biến động số dư từ xa, hiển thị thông báo nổi (heads-up banner) và phát chuông âm thanh.
   - **POS Station:** Bảng điều khiển bán hàng theo phong cách Bento Grid, hiển thị số tiền thanh toán khổ lớn và trạng thái xử lý giao dịch thời gian thực.
2. **Bảo mật tuyệt đối (Zero-OTP & Fail-Closed):**
   - Chặn đứng 100% mã xác thực OTP, mật khẩu dùng một lần, cảnh báo đăng nhập.
   - Chỉ cho phép các ứng dụng ngân hàng nằm trong danh sách kiểm soát (Allowlist).
3. **Trải nghiệm âm thanh & Giao diện hiện đại:**
   - Bộ tổng hợp âm thanh chuông TingTing 2 nốt tần số kép chuẩn thanh toán.
   - Đọc số tiền tiếng Việt bằng giọng nói bản địa (TTS).
   - Thiết kế giao diện lấy cảm hứng từ Magic UI & Aceternity B2B SaaS.

---

## 🛠️ Hướng Dẫn Cài Đặt & Build

### 1. Ứng dụng Android (Client)
Yêu cầu: JDK 17, Android SDK Platform 34.

```bash
# Chạy toàn bộ Unit Tests (JUnit + Robolectric)
./gradlew :app:testDebugUnitTest

# Kiểm tra tĩnh Android Lint (0 lỗi)
./gradlew :app:lintDebug

# Đóng gói APK Debug và Signed Release
./gradlew :app:assembleDebug :app:assembleRelease
```

### 2. Backend Cloudflare Worker
Yêu cầu: Node.js 20+ hoặc 24 LTS.

```bash
cd backend/worker

# Chạy kiểm tra cú pháp và Unit Tests (Node Test Runner)
npm run check
npm test
```

---

## 📦 Tải Xuống Bản Cài Đặt (Release APK)

Bản build mới nhất sau mỗi commit luôn được kiểm thử và phát hành tự động tại:
👉 **[GitHub Releases - ci-latest](https://github.com/ngoloc2k4/BridgeNotiBank/releases/tag/ci-latest)**

Cài đặt nhanh qua ADB:
```bash
adb install -r -d -i "com.android.vending" bridgenotibank-phase0-release.apk
```

---

## 📚 Tài Liệu Kỹ Thuật

- [PROJECT_PLAN.md](./PROJECT_PLAN.md): Kế hoạch tổng thể và lộ trình phát triển.
- [PRODUCT.md](./PRODUCT.md): Định nghĩa sản phẩm, chân dung người dùng và phạm vi MVP.
- [DESIGN.md](./DESIGN.md): Hệ thống thiết kế Design Tokens, bảng màu ngân hàng và quy chuẩn giao diện.
- [GLOSSARY.md](./GLOSSARY.md): Từ vựng miền dữ liệu nghiệp vụ chuẩn hóa.
- [docs/adr/](./docs/adr/): Các bản ghi quyết định kiến trúc (Architecture Decision Records).
- [SECURITY.md](./SECURITY.md): Chính sách an ninh và bảo mật dữ liệu.
