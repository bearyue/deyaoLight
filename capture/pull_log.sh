#!/usr/bin/env bash
# pull_log.sh - export the Android Bluetooth HCI snoop log to capture/raw/btsnoop_hci.log
#
#   ./capture/pull_log.sh                      # USB + adb: try direct paths, then bugreport
#   ./capture/pull_log.sh --zip ~/Downloads/bugreport.zip   # report shared from the phone
#   ./capture/pull_log.sh --file ~/Desktop/btsnoop_hci.log # log file you already have
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RAW="$HERE/raw"
OUT="$RAW/btsnoop_hci.log"
mkdir -p "$RAW"

usage() {
  cat <<'EOF'
用法:
  ./capture/pull_log.sh                          USB 连着手机时自动导出
  ./capture/pull_log.sh --zip <bugreport.zip>    从手机分享的 bug 报告里提取
  ./capture/pull_log.sh --file <btsnoop_hci.log> 直接导入本地日志文件

提示: 若 adb 不可用，可在手机「开发者选项 → 生成错误报告」里生成 zip 并传到 Mac，
     再用 --zip 导入，效果相同。
EOF
}

MODE="adb"; ARG=""
case "${1:-}" in
  "") ;;
  --zip)  MODE="zip";  ARG="${2:-}" ;;
  --file) MODE="file"; ARG="${2:-}" ;;
  -h|--help) usage; exit 0 ;;
  *) echo "未知参数: $1" >&2; usage >&2; exit 2 ;;
esac

if [[ -f "$OUT" ]]; then
  BAK="$RAW/btsnoop_hci.prev.$(date +%Y%m%d-%H%M%S).log"
  cp "$OUT" "$BAK"
  echo "[i] 已备份上一份日志 -> $BAK"
fi

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

extract_zip() {
  local zip="$1"
  python3 - "$zip" "$OUT" "$RAW" <<'PY'
import re
import sys
import zipfile
from pathlib import Path

zp, out, raw = Path(sys.argv[1]), Path(sys.argv[2]), Path(sys.argv[3])
z = zipfile.ZipFile(zp)
names = z.namelist()


def stamp(name):
    m = re.search(r"(20\d{2})[_-]?(\d{2})[_-]?(\d{2})[_-]?(\d{6})", name)
    return m.group(0) if m else ""


binaries = [n for n in names if re.search(r"(btsnoop.*\.log|\.cfa(\.curf)?)$", n, re.I)]
binaries.sort(key=lambda n: (stamp(n), z.getinfo(n).date_time))
texts = [n for n in names if re.search(r"bluetooth_\d{8}_\d{6}_\d+\.log$", n)]
texts.sort(key=lambda n: (stamp(n), z.getinfo(n).date_time))

print("[i] bugreport 中的 HCI snoop 文件（最新 5 个）:")
for n in binaries[-5:]:
    print(f"    {z.getinfo(n).file_size:>10} B  {n}")
if texts:
    print("[i] 协议栈文本日志（最新 3 个）:")
    for n in texts[-3:]:
        print(f"    {z.getinfo(n).file_size:>10} B  {n}")
    data = z.read(texts[-1])
    (raw / "stack_log.log").write_bytes(data)
    print(f"[i] 已导出最新文本日志 -> {raw / 'stack_log.log'} ({len(data):,} B)")

valid = []
for n in binaries:
    if z.getinfo(n).file_size <= 16:
        continue
    with z.open(n) as f:
        head = f.read(8)
    if head == b"btsnoop\x00":
        valid.append(n)

if not valid:
    print("")
    print("[x] 没有拿到含数据的 HCI snoop 日志：所有 .cfa / btsnoop 文件都只有 16 字节文件头。")
    print("    OPPO/一加系机型把抓包数据留在内存（collectSnoopLogcat 服务未运行，开启需 root），")
    print("    bugreport 只能取到文件头。这与抓包操作无关，重抓也不会改变。")
    print("")
    print("    可选路径：")
    print("    1) 反编译小程序 .wxapkg 直接读指令（推荐，绕开手机抓包）")
    print("    2) 用 OPPO 工程模式导出蓝牙调试日志")
    print("    3) 换一台标准 Android 机抓 HCI snoop")
    print("")
    print("    文本日志仍可做 GATT 层分析: python3 capture/analyze_stacklog.py")
    sys.exit(3)

pick = valid[-1]
data = z.read(pick)
out.write_bytes(data)
print(f"[ok] 已导出 HCI snoop: {pick} ({len(data):,} B) -> {out}")
PY
}

if [[ "$MODE" == "file" ]]; then
  [[ -n "$ARG" && -f "$ARG" ]] || { echo "[x] 文件不存在: $ARG" >&2; exit 2; }
  cp "$ARG" "$OUT"

elif [[ "$MODE" == "zip" ]]; then
  [[ -n "$ARG" && -f "$ARG" ]] || { echo "[x] zip 不存在: $ARG" >&2; exit 2; }
  extract_zip "$ARG"

else
  command -v adb >/dev/null 2>&1 || { echo "[x] 找不到 adb，请用 --zip / --file" >&2; exit 2; }
  DEV="$(adb devices | awk 'NR>1 && $2=="device" {print $1; exit}')"
  if [[ -z "$DEV" ]]; then
    echo "[x] adb 没有检测到已授权的设备。" >&2
    echo "    请开启 USB 调试并点「允许 USB 调试」；或改用 --zip 导入手机生成的报告。" >&2
    exit 2
  fi
  echo "[i] 已连接设备: $DEV"

  PATHS=(
    "/sdcard/btsnoop_hci.log"
    "/sdcard/Download/btsnoop_hci.log"
    "/sdcard/MIUI/debug_log/btsnoop_hci.log"
    "/sdcard/MIUI/debug_log/common/btsnoop_hci.log"
    "/sdcard/log/bt/btsnoop_hci.log"
    "/sdcard/Android/data/com.android.bluetooth/files/btsnoop_hci.log"
    "/storage/emulated/0/btsnoop_hci.log"
    "/data/log/bt/btsnoop_hci.log"
    "/data/misc/bluetooth/logs/btsnoop_hci.log"
  )
  FOUND=0
  for p in "${PATHS[@]}"; do
    if adb shell "test -s '$p'" >/dev/null 2>&1; then
      echo "[i] 发现日志: $p"
      if adb pull "$p" "$TMP/direct.log" >/dev/null 2>&1 && [[ -s "$TMP/direct.log" ]]; then
        cp "$TMP/direct.log" "$OUT"
        FOUND=1
        break
      fi
    fi
  done

  if [[ "$FOUND" -eq 0 ]]; then
    echo "[i] 直取失败（正常，/data 分区通常无权限）。改用 adb bugreport，约需 1-3 分钟 ..."
    adb bugreport "$TMP/bugreport.zip" >/dev/null
    extract_zip "$TMP/bugreport.zip"
  fi
fi

python3 - "$OUT" "$HERE" <<'PY'
import sys
from pathlib import Path
sys.path.insert(0, sys.argv[2])
from btsnoop import is_btsnoop, parse
p = Path(sys.argv[1])
size = p.stat().st_size
if not is_btsnoop(p):
    print(f"[x] 文件头不是 btsnoop（大小 {size} 字节），可能导出的是别的日志。")
    raise SystemExit(1)
log = parse(p)
frames = log.frames
print(f"[ok] 导出成功: {p}")
print(f"     大小 {size:,} 字节 / {log.total_records} 条记录 / {len(frames)} 条 ATT 帧")
if frames:
    from datetime import datetime
    fmt = lambda t: datetime.fromtimestamp(t).strftime("%Y-%m-%d %H:%M:%S")
    print(f"     时间范围: {fmt(frames[0].ts)} ~ {fmt(frames[-1].ts)} ({log.duration:.1f}s)")
    w = [f for f in frames if f.is_write and f.value]
    print(f"     Host→设备写指令: {len(w)} 条")
    for mac, d in sorted(log.devices.items(), key=lambda kv: -kv[1].adv_count)[:8]:
        print(f"     设备 {mac}  名称={sorted(d.names) or '-'}  句柄={[hex(h) for h in d.conn_handles]}")
else:
    print("[!] 没有解析到 ATT 帧：确认抓包时确实操作了灯，且日志没被循环缓冲覆盖。")
PY

echo ""
echo "下一步: python3 capture/analyze.py --tshark"
