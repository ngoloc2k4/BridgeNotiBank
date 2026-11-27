# Security Policy & Architecture

## Security Principles

BridgeNotiBank is designed with strict financial and data privacy constraints:

1. **Zero OTP Retention & Filtering (FR-02):**
   - The application inspects incoming notifications with a fail-closed `OtpGate`.
   - Any notification matching OTP patterns, two-factor authentication, login alerts, or PIN resets is dropped immediately.
   - Dropped notifications trigger **0 SQLite storage, 0 raw log entries, and 0 network transmissions**.

2. **Credit-Only Filter:**
   - Only incoming credit transactions are processed.
   - Debit, card swipe purchases, and balance reduction notices are explicitly rejected to prevent confusion and protect transaction history.

3. **Fail-Closed Allowlist:**
   - Notifications are only accepted from explicitly allowed banking and e-wallet package names stored in SQLite `allowed_packages`.

4. **Sanitized Ingestion & Anti-Injection:**
   - All SQLite and Cloudflare D1 database operations use parameterized binding.
   - Telegram message templates automatically escape HTML reserved characters (`&`, `<`, `>`).
   - Monthly archive exports sanitize CSV formulas against spreadsheet injection attacks.

## Reporting a Vulnerability

If you discover a security vulnerability or potential data leakage risk in this repository:
- Please report it directly via GitHub Issues using the security template or by contacting repository maintainers privately.
- Do not disclose sensitive financial logs or authentication keys publicly.
- Validated issues are triaged and resolved with priority.
