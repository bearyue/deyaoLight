#!/bin/bash
# Build AquaLight.app with the system Swift compiler (no Xcode project needed).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP="$ROOT/build/AquaLight.app"
mkdir -p "$APP/Contents/MacOS"
cp "$ROOT/Info.plist" "$APP/Contents/Info.plist"

echo "[i] 编译 Swift 源码 ..."
swiftc -O -o "$APP/Contents/MacOS/AquaLight" \
  "$ROOT/Sources/main.swift" \
  "$ROOT/Sources/Protocol.swift" \
  "$ROOT/Sources/BLEController.swift" \
  "$ROOT/Sources/ControlPanel.swift" \
  -framework AppKit \
  -framework SwiftUI \
  -framework CoreBluetooth \
  -framework Foundation

chmod +x "$APP/Contents/MacOS/AquaLight"
echo "[i] ad-hoc 签名 ..."
codesign -s - --force --deep "$APP" 2>/dev/null || true

echo "[ok] 已构建: $APP"
echo "     运行: open \"$APP\""
echo "     日志: /tmp/aqualight_app.log"
