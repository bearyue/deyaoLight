#!/usr/bin/env python3
"""
unpack_wxapkg.py - unpack WeChat .wxapkg packages cached by Mac WeChat and
hunt for BLE command byte arrays.

The mini-program package contains the JS that calls
wx.writeBLECharacteristicValue; the command bytes are usually right there as
plain arrays. This bypasses phone-side HCI capture entirely.

    python3 capture/unpack_wxapkg.py --scan
    python3 capture/unpack_wxapkg.py --appid wx... --out capture/out/wxapkg
    python3 capture/unpack_wxapkg.py --file /path/__APP__.wxapkg --out capture/out/wxapkg
"""
from __future__ import annotations

import argparse
import re
import struct
from pathlib import Path

WECHAT_PKGS = (Path.home() /
               "Library/Containers/com.tencent.xinWeChat/Data/.wxapplet/packages")

KEYWORDS = ("writeBLECharacteristicValue", "createBLEConnection", "serviceId",
            "characteristicId", "万物亿联", "水族灯", "金龙灯", "Arowana",
            "Brontosaurus", "Greenskin")

BLE_PATTERNS = [
    r"writeBLECharacteristicValue",
    r"sendData\s*\(",
    r"notifyBLECharacteristicValueChange",
    r"createBLEConnection|startBluetoothDevicesDiscovery",
    r"serviceId|writeCharacteristicsId|notifyCharacteristicsId|characteristicId|deviceId",
    r"productId|uart|B2b03",
    r"[\"'][0-9a-fA-F]{8,80}[\"']",
    r"(?:0x[0-9a-fA-F]{2}\s*,\s*){3,}0x[0-9a-fA-F]{2}",
    r"new Uint8Array\(\[[^\]]{4,}\]\)",
    r"\.buffer\s*=|ArrayBuffer\(|setUint8\(",
]


def decrypt_v1mmwx(path: Path, raw: bytes) -> bytes:
    """Decrypt Mac/PC WeChat V1MMWX wxapkg.

    Layout: b"V1MMWX" + AES-256-CBC(plain[0:1023] + PKCS7 padding)
            + XOR(plain[1023:], ord(appid[-2]))
    AES key = PBKDF2-HMAC-SHA1(appid, b"saltiest", 1000, 32)
    AES IV  = b"the iv: 16 bytes"
    The AppID comes from the path: .../packages/<appid>/<version>/...
    """
    import hashlib
    import subprocess

    wxid = None
    parts = path.parts
    for i, part in enumerate(parts):
        if part == "packages" and i + 1 < len(parts) and parts[i + 1].startswith("wx"):
            wxid = parts[i + 1]
            break
    if not wxid:
        raise ValueError("加密包，但无法从路径推断 AppID")
    key = hashlib.pbkdf2_hmac("sha1", wxid.encode(), b"saltiest", 1000, 32)
    head = subprocess.run(
        ["openssl", "enc", "-d", "-aes-256-cbc", "-K", key.hex(),
         "-iv", b"the iv: 16 bytes".hex(), "-nopad"],
        input=raw[6:1030], capture_output=True, check=True,
    ).stdout
    pad = head[-1] or 1
    return head[:-pad] + bytes(b ^ ord(wxid[-2]) for b in raw[1030:])


def read_pkg(path: Path) -> dict[str, bytes]:
    d = path.read_bytes()
    if d[:6] == b"V1MMWX":
        d = decrypt_v1mmwx(path, d)
    if len(d) < 18 or d[0] != 0xBE or d[13] != 0xED:
        raise ValueError("不是标准 wxapkg（解密失败或格式不符）")
    _info, idx_len, _body_len = struct.unpack(">III", d[1:13])
    count = struct.unpack(">I", d[14:18])[0]
    pos = 18
    entries: list[tuple[str, int, int]] = []
    for _ in range(count):
        if pos + 12 > len(d):
            raise ValueError("索引截断")
        nlen = struct.unpack(">I", d[pos:pos + 4])[0]
        pos += 4
        name = d[pos:pos + nlen].decode("utf-8", "replace")
        pos += nlen
        off, size = struct.unpack(">II", d[pos:pos + 8])
        pos += 8
        entries.append((name, off, size))
    body_start = 14 + idx_len
    files: dict[str, bytes] = {}
    for name, off, size in entries:
        if body_start + off + size > len(d):
            continue
        files[name] = d[body_start + off:body_start + off + size]
    return files


def scan(root: Path) -> None:
    print(f"扫描 Mac 微信小程序缓存: {root}")
    if not root.exists():
        print("  [x] 目录不存在，Mac 微信可能没打开过小程序")
        return
    found = 0
    for appdir in sorted(p for p in root.iterdir() if p.is_dir() and p.name.startswith("wx")):
        for pkg in sorted(appdir.rglob("*.wxapkg")):
            found += 1
            try:
                files = read_pkg(pkg)
                text = b"\n".join(files.values()).decode("utf-8", "ignore")
                hits = {k: text.count(k) for k in KEYWORDS if text.count(k)}
            except ValueError as e:
                print(f"  [!] {pkg.name}: {e}")
                continue
            print(f"  {appdir.name}/{pkg.parent.name}/{pkg.name}: {len(files)} 文件"
                  + (f"  ★命中 {hits}" if hits else ""))
    print(f"共 {found} 个包。若没有「万物亿联」，在 Mac 微信里搜索并打开一次该小程序即可缓存。")


def unpack(paths: list[Path], out: Path) -> dict[str, bytes]:
    out.mkdir(parents=True, exist_ok=True)
    merged: dict[str, bytes] = {}
    for pkg in paths:
        try:
            files = read_pkg(pkg)
        except ValueError as e:
            print(f"  [!] 跳过 {pkg.name}: {e}")
            continue
        print(f"  {pkg.name}: {len(files)} 个文件")
        for name, data in files.items():
            merged[f"{pkg.stem}/{name}"] = data
            parts = Path(name.replace("\\", "/").lstrip("/")).parts
            if ".." in parts:
                continue
            dest = out / pkg.stem / Path(*parts)
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(data)
    return merged


def hunt(files: dict[str, bytes], out: Path) -> None:
    hits: list[tuple[str, str, str]] = []
    for name, data in files.items():
        if not any(k in data for k in (b"BLE", b"ble", b"0x", b"serviceId")):
            continue
        text = data.decode("utf-8", "ignore")
        for pat in BLE_PATTERNS:
            for m in re.finditer(pat, text):
                s, e = max(0, m.start() - 260), min(len(text), m.end() + 260)
                hits.append((name, pat, text[s:e].replace("\n", " ")))
                if len(hits) >= 400:
                    break
            if len(hits) >= 400:
                break
        if len(hits) >= 400:
            break
    lines = ["# 小程序包中的 BLE 线索", "",
             f"命中 {len(hits)} 处。重点找 `writeBLECharacteristicValue` 附近的字节数组。", ""]
    for name, pat, ctx in hits:
        lines += [f"## {name}", "", f"- 命中模式: `{pat}`", "", "```js", ctx, "```", ""]
    (out / "ble_hints.md").write_text("\n".join(lines), encoding="utf-8")
    print(f"[ok] BLE 线索 -> {out / 'ble_hints.md'}（{len(hits)} 处命中）")


def extract_commands(files: dict[str, bytes], out: Path) -> None:
    """Pull out every sendData(...) call, hex payload and GATT id assignment."""
    call_re = re.compile(r"sendData\s*\(\s*([^)]{1,240})\s*\)")
    hex_re = re.compile(r"[\"']([0-9a-fA-F]{6,120})[\"']")
    id_re = re.compile(
        r"(serviceId|writeCharacteristicsId|notifyCharacteristicsId|characteristicId)"
        r"\s*[:=]\s*[\"']([^\"']{1,60})[\"']")
    rows: list[str] = ["# 小程序里的 BLE 指令", "",
                       "来源：解包后的 JS/WXML。`sendData(hex)` 会把 hex 字符串直接写成 "
                       "`wx.writeBLECharacteristicValue` 的 value，所以参数就是协议字节。", "",
                       "## sendData 调用", "",
                       "| # | 文件 | 参数 / hex | 上下文 |", "|---:|---|---|---|"]
    n = 0
    ids: list[str] = []
    for name, data in files.items():
        if not any(k in data for k in (b"sendData", b"writeBLE", b"serviceId")):
            continue
        text = data.decode("utf-8", "ignore")
        for m in id_re.finditer(text):
            ids.append(f"| `{m.group(1)}` | `{m.group(2)}` | {name} |")
        for m in call_re.finditer(text):
            n += 1
            arg = m.group(1).replace("\n", " ")
            hexes = hex_re.findall(arg)
            ctx = text[max(0, m.start() - 180):m.end() + 120].replace("\n", " ")
            rows.append(f"| {n} | {name.split('/')[-1]} | "
                        f"`{', '.join(hexes) if hexes else arg[:100]}` | "
                        f"`{ctx[:260]}` |")
    rows += ["", f"共 {n} 处调用。", "",
             "## GATT id 赋值", "",
             "| 字段 | 值 | 文件 |", "|---|---|---|"] + sorted(set(ids))
    (out / "commands_from_pkg.md").write_text("\n".join(rows), encoding="utf-8")
    print(f"[ok] sendData 调用 {n} 处 -> {out / 'commands_from_pkg.md'}")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--scan", action="store_true", help="扫描 Mac 微信缓存，找出目标小程序")
    ap.add_argument("--appid", help="解包指定 AppID 的所有 wxapkg")
    ap.add_argument("--file", help="解包单个 .wxapkg 文件")
    ap.add_argument("--dir", default=str(WECHAT_PKGS), help="wxapkg 根目录")
    ap.add_argument("--out", default=str(Path(__file__).resolve().parent / "out" / "wxapkg"))
    a = ap.parse_args()
    root, out = Path(a.dir).expanduser(), Path(a.out).expanduser()
    if a.scan:
        scan(root)
        return 0
    if a.appid:
        appdir = root / a.appid
        paths = sorted(appdir.rglob("*.wxapkg")) if appdir.exists() else []
        if not paths:
            print(f"[x] 找不到 {appdir} 下的包。先在 Mac 微信里打开一次该小程序。")
            return 2
    elif a.file:
        paths = [Path(a.file).expanduser()]
    else:
        ap.print_help()
        return 2
    files = unpack(paths, out)
    if not files:
        print("[x] 没有解出任何文件")
        return 2
    hunt(files, out)
    extract_commands(files, out)
    print(f"[ok] 已解包 {len(files)} 个文件 -> {out}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
