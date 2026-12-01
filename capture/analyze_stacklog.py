#!/usr/bin/env python3
"""
analyze_stacklog.py - extract GATT-level facts from OPPO/OnePlus Bluetooth
stack text logs (bluetooth_YYYYMMDD_HHMMSS_<pid>.log).

These text logs do NOT contain the written value bytes, but they do reveal
the ATT handles, CCCD configuration, connection id, write type and exact
timing of every GATT write. Useful when the vendor's HCI snoop file is empty.

    python3 capture/analyze_stacklog.py
    python3 capture/analyze_stacklog.py --log capture/raw/stack_log.log --out capture/out
"""
from __future__ import annotations

import argparse
import csv
import re
from collections import Counter, defaultdict
from pathlib import Path

HERE = Path(__file__).resolve().parent
DEFAULT_LOG = HERE / "raw" / "stack_log.log"
DEFAULT_OUT = HERE / "out"

LINE_RE = re.compile(
    r"^\[(?P<mono>[^\]]*)\]\[(?P<ts>[^\]]*)\]\[(?P<level>[A-Z])\]"
    r"\[(?P<tid>\d+)\]\s*(?P<msg>.*)$"
)

RULES: list[tuple[str, re.Pattern[str], str]] = [
    ("write_char", re.compile(r"btif_gattc_write_char(?!_descr)\b"), "写特征值"),
    ("write_descr", re.compile(r"btif_gattc_write_char_descr\b"), "写描述符(CCCD)"),
    ("write_cmpl", re.compile(r"bta_gattc_write_cmpl: Handling write response type:\s*"
                              r"(?P<type>\d+):\s*handle\s+(?P<handle>0x[0-9a-fA-F]+)"), "写入完成"),
    ("cccd_detail", re.compile(r"oplus_power_gattc_write_char_descr_notify_internal:\s*"
                               r"conn_id\s*=\s*(?P<conn>\d+),\s*handle\s*=\s*(?P<handle>\d+),"
                               r".*?len\s*=\s*(?P<len>\d+)"), "CCCD 写入详情"),
    ("cccd_value", re.compile(r"CCCD value\s*=\s*(?P<value>0x[0-9a-fA-F]+)"), "CCCD 值"),
    ("descr_handle", re.compile(r"Descriptor handle\s*=\s*(?P<handle>0x[0-9a-fA-F]+)"), "描述符句柄"),
    ("char_handle", re.compile(r"Characteristic handle\s*=\s*(?P<handle>0x[0-9a-fA-F]+)"), "特征句柄"),
    ("conn", re.compile(r"bta_gattc_sm_execute:\s*Connect Id:\s*(?P<conn>\d+).*?"
                        r"Addr\s+(?P<addr>[0-9a-fA-Fx:]{17})"), "连接上下文"),
    ("connect", re.compile(r"(?:oplus_gatt_connect: Starting background connect|GATT_Connect)"), "发起连接"),
    ("notify", re.compile(r"(?:gattc_notify|notification_cb|Handle Value Notification)"), "通知"),
    ("discover", re.compile(r"(?:BTA_GATTC_API_READ|gatt_disc|discover_|service_disc)"), "服务发现"),
]


def analyse(path: Path, out: Path) -> int:
    if not path.exists():
        print(f"[x] 找不到文本日志: {path}", file=__import__("sys").stderr)
        return 2
    out.mkdir(parents=True, exist_ok=True)
    events: list[dict] = []
    total = 0
    with path.open(encoding="utf-8", errors="replace") as f:
        for lineno, raw in enumerate(f, 1):
            total += 1
            m = LINE_RE.match(raw.rstrip("\n"))
            if not m:
                continue
            msg = m.group("msg")
            for kind, pat, label in RULES:
                hit = pat.search(msg)
                if not hit:
                    continue
                events.append({
                    "line": lineno, "time": m.group("ts"), "kind": kind,
                    "label": label, "detail": hit.group(0)[:180],
                    **{k: v for k, v in hit.groupdict().items() if v},
                })
                break

    with (out / "stacklog_events.csv").open("w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=["line", "time", "kind", "label", "detail",
                                          "conn", "addr", "handle", "type", "len", "value"],
                           extrasaction="ignore")
        w.writeheader()
        for e in events:
            w.writerow(e)

    writes = [e for e in events if e["kind"] == "write_char"]
    cmpls = [e for e in events if e["kind"] == "write_cmpl"]
    descrs = [e for e in events if e["kind"] == "write_descr"]
    handles = Counter(e["handle"] for e in cmpls)
    addrs = Counter(e["addr"] for e in events if e.get("addr"))
    conns = Counter(e["conn"] for e in events if e.get("conn") and e["kind"] == "conn")
    types = Counter(e["type"] for e in cmpls if e.get("type"))
    cccd_values = [e["value"] for e in events if e["kind"] == "cccd_value" and e.get("value")]
    descr_h = [e["handle"] for e in events if e["kind"] == "descr_handle"]
    char_h = [e["handle"] for e in events if e["kind"] == "char_handle"]

    lines = ["# 蓝牙协议栈文本日志分析（GATT 层）", "",
             f"- 日志: `{path}`", f"- 总行数: {total:,}，命中事件: {len(events):,}",
             f"- 时间范围: `{events[0]['time'] if events else '-'}` ~ "
             f"`{events[-1]['time'] if events else '-'}`", "",
             "> 注意：这类文本日志**不包含写入的 value 字节**，只能给出句柄、类型和时间线。"
             "要拿指令内容仍需 HCI snoop，或反编译小程序包。", "",
             "## 设备与连接", ""]
    if addrs or conns:
        lines += ["| 项目 | 值 |", "|---|---|",
                  f"| GATT conn_id | {', '.join(conns) or '-'} |",
                  f"| 对端地址 | {', '.join(addrs) or '-'} |", ""]
        if addrs:
            lines += ["（厂商日志会脱敏 MAC 前几段，完整地址请用 nRF Connect 读取）", ""]
    else:
        lines += ["未捕获到连接上下文。", ""]

    lines += ["## GATT 句柄地图", "", "| handle | 推断角色 | 证据 |", "|---|---|---|"]
    for h, n in handles.most_common():
        role = "控制写入特征（小程序的主要下发通道）" if n >= 2 else "写入过的句柄"
        lines.append(f"| {h} | {role} | 写入完成回执 {n} 次 |")
    for h in char_h:
        lines.append(f"| {h} | 通知特征 | `Characteristic handle` 日志 |")
    for h in descr_h:
        lines.append(f"| {h} | CCCD（通知开关） | `Descriptor handle` 日志 |")
    if not (handles or char_h or descr_h):
        lines.append("| - | 未发现 | - |")
    lines += ["", f"CCCD 写入值: {', '.join(dict.fromkeys(cccd_values)) or '-'}"
              "（0x0100 = 启用通知）", "",
              f"写入回执类型: {', '.join(types) or '-'}（带响应的 Write Request，而非 Write Without Response）"
              if any(t != "1" for t in types) else "", "",
              "## 写入时间线", "",
              "| # | 时间 | 事件 | handle | 说明 |", "|---:|---|---|---|---|"]
    timeline = [e for e in events if e["kind"] in
                ("write_descr", "cccd_detail", "cccd_value", "write_char", "write_cmpl")]
    for i, e in enumerate(timeline[:120], 1):
        h = e.get("handle", "")
        extra = []
        if e.get("type"):
            extra.append(f"type={e['type']}")
        if e.get("len"):
            extra.append(f"len={e['len']}")
        if e.get("value"):
            extra.append(f"value={e['value']}")
        lines.append(f"| {i} | {e['time']} | {e['label']} | {h} | {', '.join(extra) or '-'} |")
    if len(timeline) > 120:
        lines.append(f"| … | 另有 {len(timeline) - 120} 条，见 `stacklog_events.csv` | | | |")

    lines += ["", "## 已确认 / 仍缺失", "",
              "已确认：", "",
              f"- 控制指令写入 {len(writes)} 次，CCCD 写入 {len(descrs)} 次，写入完成回执 {len(cmpls)} 次",
              f"- 主要写入句柄: {', '.join(handles) or '-'}",
              f"- 写入类型: {'带响应 (Write Request)' if types else '未识别'}", "",
              "仍缺失：", "",
              "- **每条写入的 value 字节** —— 这才是真正的指令内容",
              "- Service / Characteristic 的 128-bit UUID（ATT handle 不等于 UUID）",
              "- 完整 MAC 地址（日志被脱敏）", "",
              "补齐方式：让 HCI snoop 落盘后重抓，或反编译小程序 `.wxapkg`，"
              "并用 nRF Connect 读取 GATT 表。", ""]
    (out / "stacklog_findings.md").write_text("\n".join(lines), encoding="utf-8")

    print(f"[ok] 分析完成: {total:,} 行 / {len(events):,} 事件 -> {out / 'stacklog_findings.md'}")
    print(f"     写入 {len(writes)} 次 / 回执 {len(cmpls)} 次 / 句柄 {dict(handles)}")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--log", default=str(DEFAULT_LOG))
    ap.add_argument("--out", default=str(DEFAULT_OUT))
    a = ap.parse_args()
    return analyse(Path(a.log).expanduser(), Path(a.out).expanduser())


if __name__ == "__main__":
    raise SystemExit(main())
