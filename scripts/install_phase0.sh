#!/usr/bin/env bash
set -euo pipefail

APK_PATH="${1:-app/build/outputs/apk/debug/app-debug.apk}"

if [ ! -f "$APK_PATH" ]; then
  echo "APK not found at: $APK_PATH"
  echo "Build first: ./gradlew :app:assembleDebug"
  exit 1
fi

echo "Installing $APK_PATH as com.bridgenotibank.app (Play Store installer tag for parallel run with TingTing v2.0.0)..."
adb install -r -d -i "com.android.vending" "$APK_PATH"

echo "Done. Verify parallel install (non-conflicting package IDs):"
adb shell pm list packages | grep -E "bridgenotibank|tingting" || true
