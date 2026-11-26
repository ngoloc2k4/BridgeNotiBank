# BridgeNotiBank

Cầu nối chuyển tiếp thông báo biến động số dư ngân hàng một chiều (chỉ tiền vào `credit`) từ **Sender** tới **Receiver** và **POS** (`com.bridgenotibank.app`, Kotlin + XML Views, `minSdk 24`) qua trạm trung chuyển Cloudflare Worker + Cloudflare D1.

## Tài liệu Cốt lõi

- **[PROJECT_PLAN.md](./PROJECT_PLAN.md)** — Kế hoạch tổng thể v1.0, ranh giới MVP, kiến trúc và lộ trình Phase 0 → Phase 6.
- **[docs/PHASE_0_PLAN.md](./docs/PHASE_0_PLAN.md)** — Kế hoạch kiểm chứng thực địa Phase 0 (`S01`–`S13`) & tiêu chí Gate 0 Go/No-Go trên máy POS Android 7 (1 GB RAM).
- **[GLOSSARY.md](./GLOSSARY.md)** — Ngôn ngữ miền (Domain Glossary).
- **[docs/adr/](./docs/adr/)** — Các Architecture Decision Records (`0001`–`0004`).

## Trạng thái Hiện tại

Đang thực hiện **Phase 0 (POS Go/No-Go Prototype)** trước khi mở rộng sang Phase 1–6.
