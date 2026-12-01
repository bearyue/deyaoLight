#!/bin/bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT"

GRADLE_BIN="${GRADLE_BIN:-$(command -v gradle || true)}"
if [[ -z "$GRADLE_BIN" && -d "$HOME/.gradle/wrapper/dists" ]]; then
  GRADLE_BIN="$(find "$HOME/.gradle/wrapper/dists" -type f \
    -path '*/gradle-8.10.2/bin/gradle' -print -quit)"
fi

if [[ -z "${GRADLE_BIN:-}" || ! -x "$GRADLE_BIN" ]]; then
  echo "[x] 找不到 Gradle 8.10.2，请设置 GRADLE_BIN" >&2
  exit 1
fi

echo "[i] Gradle: $GRADLE_BIN"
echo "[i] Java:   ${JAVA_HOME:-使用 PATH 中的 Java}"
"$GRADLE_BIN" --no-daemon assembleDebug "$@"

APK="$ROOT/app/build/outputs/apk/debug/app-debug.apk"
cp "$APK" "$ROOT/AquaLight-debug.apk"
echo ""
echo "[ok] APK: $ROOT/AquaLight-debug.apk"
echo "     安装: adb install -r \"$ROOT/AquaLight-debug.apk\""
