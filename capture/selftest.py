#!/usr/bin/env python3
"""
selftest.py - build a synthetic btsnoop log and run the whole pipeline on it.

Proves that: container parsing, LE event decoding, MAC/name/handle association,
Write Command extraction, burst segmentation, action mapping and checksum
inference all work before we ever touch a real phone log.
"""
from __future__ import annotations

import json
import struct
import subprocess
import sys
import time
from functools import reduce
from operator import xor
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
from btsnoop import MAGIC, EPOCH_2000_US, parse  # noqa: E402

OUT = HERE / "out" / "_selftest"
LOG = OUT / "btsnoop_hci.log"
REPORT = OUT / "report"
REPORT_MARKS = OUT / "report_marks"
MAC_RAW = bytes.fromhex("3355AA0C1E2F")  # stored little-endian -> 2F:1E:0C:AA:55:33
MAC = ":".join(f"{b:02X}" for b in MAC_RAW[::-1])
HANDLE = 0x0040
ATT_HANDLE = 0x0011


def record(ts_us: int, flags: int, packet: bytes) -> bytes:
    return struct.pack(">IIIIq", len(packet), len(packet), flags, 0, ts_us) + packet


def event(params: bytes) -> bytes:
    return b"\x04\x3e" + bytes([len(params)]) + params


def adv_report() -> bytes:
    name = b"AquaLight-0335"
    adv = bytes([len(name) + 1, 0x09]) + name
    params = (b"\x02\x01\x00\x00" + MAC_RAW + bytes([len(adv)]) + adv + b"\xc0")
    return event(params)


def conn_complete() -> bytes:
    params = (b"\x01\x00" + struct.pack("<H", HANDLE) + b"\x00\x00" + MAC_RAW
              + struct.pack("<HHH", 0x0006, 0x0000, 0x01F4) + b"\x00")
    return event(params)


def write_cmd(value: bytes) -> bytes:
    att = b"\x52" + struct.pack("<H", ATT_HANDLE) + value
    l2 = struct.pack("<HH", len(att), 0x0004) + att
    acl = struct.pack("<HH", HANDLE, len(l2)) + l2
    return b"\x02" + acl


def notification(value: bytes) -> bytes:
    att = b"\x1b" + struct.pack("<H", ATT_HANDLE + 1) + value
    l2 = struct.pack("<HH", len(att), 0x0004) + att
    acl = struct.pack("<HH", HANDLE, len(l2)) + l2
    return b"\x02" + acl


def xor_frame(cmd: int, arg: int, level: int) -> bytes:
    body = bytes([0xAA, 0x55, cmd, arg, level])
    return body + bytes([reduce(xor, body, 0)])


def main() -> int:
    OUT.mkdir(parents=True, exist_ok=True)
    REPORT.mkdir(parents=True, exist_ok=True)
    now_us = int((time.time() - EPOCH_2000_US / 1_000_000) * 1_000_000)
    records: list[bytes] = []
    # t=0 advertisement + connection
    records.append(record(now_us, 0x01, adv_report()))
    records.append(record(now_us + 200_000, 0x01, conn_complete()))
    # three "actions", 4s apart, 0.5s between repeated taps
    t = now_us + 1_000_000
    for group, (cmd, arg, level, n) in enumerate([(1, 0, 0, 1), (2, 1, 0, 3), (3, 1, 0, 2)]):
        for i in range(n):
            records.append(record(t + i * 500_000, 0x00,
                                  write_cmd(xor_frame(cmd, arg, level + i))))
        records.append(record(t + n * 500_000, 0x01, notification(b"\x00\x01")))
        t += 4_000_000
    LOG.write_bytes(MAGIC + struct.pack(">II", 1, 1001) + b"".join(records))

    log = parse(LOG)
    assert len(log.frames) == 9, f"expected 9 ATT frames, got {len(log.frames)}"
    assert MAC in log.devices, log.devices
    assert "AquaLight-0335" in log.devices[MAC].names, log.devices[MAC].names
    assert log.handle_to_addr.get(HANDLE) == MAC, log.handle_to_addr
    writes = [f for f in log.frames if f.opcode == 0x52]
    assert len(writes) == 6, len(writes)
    assert all(len(f.value) == 6 and f.att_handle == ATT_HANDLE for f in writes)
    print(f"[ok] 解析器自检: {len(log.frames)} 帧 / MAC {MAC} / 句柄 0x{HANDLE:03X} / {len(writes)} 条写入")

    r = subprocess.run(
        [sys.executable, str(HERE / "analyze.py"), "--log", str(LOG),
         "--out", str(REPORT), "--gap", "2.0"],
        capture_output=True, text=True,
    )
    print(r.stdout.strip())
    if r.returncode:
        print(r.stderr, file=sys.stderr)
        return r.returncode
    for name in ("summary.md", "timeline.csv", "writes.csv", "clusters.md",
                 "bytemap.md", "segments.md", "by_action.md", "commands.json",
                 "protocol_draft.md", "devices.md"):
        assert (REPORT / name).exists(), f"missing {name}"
    by_action = (REPORT / "by_action.md").read_text(encoding="utf-8")
    bytemap = (REPORT / "bytemap.md").read_text(encoding="utf-8")
    devices = (REPORT / "devices.md").read_text(encoding="utf-8")
    segments = (REPORT / "segments.md").read_text(encoding="utf-8")
    assert "连接并进入控制页" in by_action and "电源开关" in by_action
    assert "xor(前 n-1 字节)" in bytemap, "checksum inference failed"
    assert MAC in devices and "AquaLight-0335" in devices
    assert "| 3 |" in segments or "| 2 |" in segments
    cmds = json.loads((REPORT / "commands.json").read_text(encoding="utf-8"))
    assert len(cmds["commands"]) >= 3 and cmds["commands"][1]["values"]
    print("[ok] 分析器自检: 分段 / 动作映射 / 校验和推断 / 设备识别 / 报告生成 全部通过")
    print(f"     示例指令: {cmds['commands'][1]['values'][0]}")

    # ---- precise mark mode + Wireshark cross-check ----
    w = [f for f in log.frames if f.opcode == 0x52]
    bursts = [[w[0]]]
    for p, c in zip(w, w[1:]):
        if c.ts - p.ts > 2:
            bursts.append([])
        bursts[-1].append(c)
    marks = [{"id": i + 1, "label": f"动作{i + 1}", "ts": g[-1].ts + 0.1}
             for i, g in enumerate(bursts)]
    marks_path = OUT / "marks_test.jsonl"
    marks_path.write_text(
        "\n".join(json.dumps(m, ensure_ascii=False) for m in marks) + "\n",
        encoding="utf-8")
    r2 = subprocess.run(
        [sys.executable, str(HERE / "analyze.py"), "--log", str(LOG),
         "--out", str(REPORT_MARKS), "--marks", str(marks_path), "--tshark"],
        capture_output=True, text=True)
    assert r2.returncode == 0, r2.stderr
    precise = (REPORT_MARKS / "by_action.md").read_text(encoding="utf-8")
    assert "精确模式" in precise
    assert "| 1 | 动作1 | `AA 55 01 00 00 FE` |" in precise, precise
    row2 = [l for l in precise.splitlines() if l.startswith("| 2 |")][0]
    assert "AA 55 01 00 00 FE" not in row2, "段1 指令串到了动作2"
    assert (REPORT_MARKS / "tshark_view.txt").stat().st_size > 0, "tshark 降级输出为空"
    print("[ok] 精确打点 + Wireshark 交叉核对自检通过")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
