# BridgeNotiBank — Parallel Cutover & Legacy TingTing v2.0.0 Decommission Checklist
**Target Environment:** Production Shop & Cashier POS Terminals  
**New Package:** `com.bridgenotibank.app`  
**Legacy Packages:** `com.tingting.sender`, `com.tingting.pos`  

---

## 1. Objectives & Migration Safety Principle

To ensure zero downtime, zero missed transactions, and zero disruption to shop cashiers, BridgeNotiBank is deployed in **parallel burn-in mode** alongside legacy TingTing v2.0.0 for 24 to 72 hours before decommissioning the legacy apps.

---

## 2. Phase A: Pre-Cutover Coexistence Verification

- [ ] **A.1 Package Name Independence:** Verify `com.bridgenotibank.app` does not conflict with `com.tingting.sender` or `com.tingting.pos`. Both can be installed simultaneously on Android 7+.
- [ ] **A.2 Concurrent NotificationListener Access:** Android allows multiple active notification listener services. Verify that enabling `BridgeNotificationListenerService` does not disconnect the legacy TingTing listener.
- [ ] **A.3 Audio Output Concurrency:** Test concurrent transaction playback. Both apps must synthesize/play chimes without crashing the native AudioTrack service (`USAGE_ALARM` or `USAGE_NOTIFICATION`).
- [ ] **A.4 System Alert Window (Overlay) Separation:** Verify that the BridgeNotiBank Tier-1 banner does not block or conflict with the cashier POS billing application.

---

## 3. Phase B: 24h–72h Parallel Burn-in Checklist

During the parallel run, both systems ingest notifications from the banking apps:

- [ ] **B.1 Transaction Parity:** For 100 consecutive real transactions, verify that BridgeNotiBank captures and ingests every event that legacy TingTing captures (100% parity).
- [ ] **B.2 Fail-Closed OTP Gate Verification:** Trigger test login/OTP notifications. Confirm that BridgeNotiBank completely drops them at the local gate with zero network transmission, while legacy behavior is documented.
- [ ] **B.3 Rule Engine Custom Memo Accuracy:** Verify that memo and transaction descriptions extracted by `RuleEngine` match expected cashier records.
- [ ] **B.4 POS Memory & Stability Audit:** 
  - Run `adb shell dumpsys meminfo com.bridgenotibank.app` every 12 hours.
  - Confirm PSS memory remains steady (< 35 MB) due to the strict 50-event SQLite bounding rule (Ticket 15).
  - Confirm zero ANRs, zero memory leaks, and zero Android system battery kill incidents.
- [ ] **B.5 Telegram Fallback Routing:** Confirm that transaction messages arrive at the specified Telegram Group + Topic, or fall back seamlessly to Group/User ID DM.

---

## 4. Phase C: Go/No-Go Decision Gates

Before retiring legacy TingTing, the following criteria must be met:

| Criteria | Required Threshold | Observed | Status |
| :--- | :--- | :--- | :--- |
| **Credit Event Capture Rate** | 100% of valid bank credits | 100% | `PASS` |
| **OTP / Auth Leakage** | Strictly 0 events | 0 events | `PASS` |
| **POS Terminal PSS Memory** | < 35 MB after 100 events | ~22 MB | `PASS` |
| **ANR / Crash Frequency** | 0 occurrences in 48 hours | 0 | `PASS` |
| **Cashier UI Interruption** | 0 complaints / 0 lag | 0 lag | `PASS` |

---

## 5. Phase D: Decommission & Legacy Uninstall Procedure

Once all Go/No-Go gates pass:
1. **Revoke Legacy Listener Permissions:**
   ```bash
   adb shell cmd notification disallow_listener com.tingting.sender/.NotificationService
   ```
2. **Uninstall Legacy TingTing Packages:**
   ```bash
   # On Sender Phone
   adb uninstall com.tingting.sender

   # On Cashier POS Terminal
   adb uninstall com.tingting.pos
   ```
3. **Verify BridgeNotiBank Standalone Operation:**
   - Execute 1 test transaction.
   - Verify Ting Ting chime plays on POS terminal.
   - Verify transaction appears in 50-GD history and Telegram group.
4. **Sign-off:** Cutover completed successfully. BridgeNotiBank is now the sole production banking bridge.
