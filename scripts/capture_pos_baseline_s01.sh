#!/usr/bin/env bash
set -euo pipefail

# Phase 0 Scenario S01: Capture baseline hardware/OS/GMS/RAM before installing BridgeNotiBank
POS_APP_PKG="${1:-}"
OUT_DIR="${2:-.scratch/bridgenotibank-mvp/reports}"
mkdir -p "$OUT_DIR"
OUT_FILE="$OUT_DIR/s01-baseline-$(date +%Y%m%d-%H%M%S).txt"

if ! adb get-state >/dev/null 2>&1; then
  echo "No ADB device connected. Connect Android 7 POS via USB/TCP ADB first."
  exit 1
fi

{
  echo "=== BridgeNotiBank Phase 0 - S01 Hardware Baseline ==="
  echo "CapturedAt: $(date -Iseconds)"
  echo "--- Device Identity ---"
  adb shell getprop ro.product.manufacturer
  adb shell getprop ro.product.model
  adb shell getprop ro.build.version.release
  adb shell getprop ro.build.version.sdk
  adb shell getprop ro.build.display.id
  echo "--- Google Play Services ---"
  adb shell dumpsys package com.google.android.gms | grep -E "versionCode|versionName" | head -n 4 || true
  echo "--- System Memory (/proc/meminfo) ---"
  adb shell cat /proc/meminfo | head -n 8
  echo "--- Installed TingTing Packages ---"
  adb shell pm list packages | grep -i tingting || echo "None"
  if [ -n "$POS_APP_PKG" ]; then
    echo "--- Cashier POS App Meminfo ($POS_APP_PKG) ---"
    adb shell dumpsys meminfo "$POS_APP_PKG" | head -n 40 || true
  fi
} | tee "$OUT_FILE"

echo "Saved baseline report to: $OUT_FILE"
