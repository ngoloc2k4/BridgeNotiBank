#!/usr/bin/env bash
set -euo pipefail

# Phase 0 POS Go/No-Go Matrix Helper (Scenarios S03, S04, S06, S10, S13)
# Usage:
#   WORKER_URL="https://..." PHASE0_TOKEN="..." FCM_TOKEN="..." bash scripts/run_phase0_matrix.sh [VARIANT] [POS_APP_PKG]

VARIANT="${1:-A}"
POS_APP_PKG="${2:-}"
WORKER_URL="${WORKER_URL:-}"
PHASE0_TOKEN="${PHASE0_TOKEN:-}"
FCM_TOKEN="${FCM_TOKEN:-}"
PKG="com.bridgenotibank.app"
OUT_DIR=".scratch/bridgenotibank-mvp/reports"
mkdir -p "$OUT_DIR"
REPORT_FILE="$OUT_DIR/phase0-matrix-${VARIANT}-$(date +%Y%m%d-%H%M%S).txt"

if ! adb get-state >/dev/null 2>&1; then
  echo "No ADB device connected. Connect Android 7 POS first."
  exit 1
fi

trigger_events() {
  local count="$1"
  if [ -z "$WORKER_URL" ] || [ -z "$PHASE0_TOKEN" ] || [ -z "$FCM_TOKEN" ]; then
    echo "Skipping remote trigger (set WORKER_URL, PHASE0_TOKEN, FCM_TOKEN to trigger remotely)."
    return 0
  fi
  curl -fsS -X POST "${WORKER_URL%/}/phase0/trigger" \
    -H "Authorization: Bearer $PHASE0_TOKEN" \
    -H "Content-Type: application/json" \
    -d "{\"variant\":\"$VARIANT\",\"count\":$count,\"fcmToken\":\"$FCM_TOKEN\"}"
  echo ""
}

snapshot_mem() {
  local label="$1"
  echo "--- Memory Snapshot: $label ($(date -Iseconds)) ---"
  adb shell cat /proc/meminfo | head -n 5
  adb shell dumpsys meminfo "$PKG" | grep -E "TOTAL|Native Heap|Dalvik Heap|Views|Activities" || true
  if [ -n "$POS_APP_PKG" ]; then
    echo "[POS Cashier App: $POS_APP_PKG]"
    adb shell dumpsys meminfo "$POS_APP_PKG" | grep -E "TOTAL|Native Heap|Dalvik Heap" || true
  fi
}

{
  echo "=== BridgeNotiBank Phase 0 Matrix Run (Variant $VARIANT) ==="
  snapshot_mem "Pre-Test"

  echo "=== S04: Force Doze & Trigger 5 Events ==="
  adb shell dumpsys battery unplug || true
  adb shell dumpsys deviceidle force-idle || true
  trigger_events 5
  sleep 10
  adb shell dumpsys deviceidle unforce || true
  adb shell dumpsys battery reset || true
  snapshot_mem "Post-S04-Doze"

  echo "=== S06: Process Kill (am kill) & Trigger ==="
  adb shell am kill "$PKG" || true
  sleep 5
  trigger_events 1
  sleep 5
  snapshot_mem "Post-S06-Kill"

  echo "=== S10: Burst 15 Events ==="
  trigger_events 15
  sleep 8
  snapshot_mem "Post-S10-Burst"

  if [ -n "$WORKER_URL" ] && [ -n "$PHASE0_TOKEN" ]; then
    echo "=== Worker Report ==="
    curl -fsS -H "Authorization: Bearer $PHASE0_TOKEN" "${WORKER_URL%/}/phase0/report"
    echo ""
  fi
} | tee "$REPORT_FILE"

echo "Saved matrix capture to: $REPORT_FILE"
