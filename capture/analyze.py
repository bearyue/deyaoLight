"""
analyze.py - turn an Android btsnoop HCI log into a BLE command table draft.

Usage:
    python3 capture/analyze.py
    python3 capture/analyze.py --log capture/raw/btsnoop_hci.log --gap 2.0
    python3 capture/analyze.py --marks capture/marks.jsonl     # precise mode
    python3 capture/analyze.py --mac AA:BB:CC:DD:EE:FF        # force device
    python3 capture/analyze.py --tshark                       # Wireshark cross-check

Outputs go to capture/out/. Nothing here talks to the lamp; it is pure analysis.
"""
from __future__ import annotations

import argparse
import csv
import json
import subprocess
import sys
from collections import Counter, defaultdict
from datetime import datetime
from functools import reduce
from operator import xor
from pathlib import Path

HERE = Path(__file__).resolve().parent
DEFAULT_LOG = HERE / "raw" / "btsnoop_hci.log"
DEFAULT_OUT = HERE / "out"

from btsnoop import WRITE_OPS, Frame, Log, parse  # noqa: E402

KEYWORDS = ("水族", "0335", "aqua", "led", "light", "lamp", "fish", "bt", "ble")


def iso(ts: float) -> str:
    return datetime.fromtimestamp(ts).strftime("%Y-%m-%d %H:%M:%S.%f")[:-3]


def rel(ts: float, t0: float) -> str:
    return f"{ts - t0:.3f}"


def ascii_of(value: bytes) -> str:
    return "".join(chr(b) if 32 <= b < 127 else "." for b in value)


def dec_of(value: bytes) -> str:
    return " ".join(str(b) for b in value)


def load_actions() -> list[dict]:
    data = json.loads((HERE / "actions.json").read_text(encoding="utf-8"))
    return data["actions"]


def choose_device(log: Log, forced_mac: str | None) -> tuple[list[int], str, str]:
    """Return (acl handles, mac, why)."""
    if forced_mac:
        mac = forced_mac.upper()
        handles = sorted(log.devices.get(mac).conn_handles) if mac in log.devices else []
        return handles, mac, f"命令行 --mac 指定 {mac}"

    writes_by_handle = Counter(
        f.acl_handle for f in log.frames if f.opcode in (0x12, 0x52, 0xD2) and f.value
    )
    if not writes_by_handle:
        return [], "(unknown)", "日志中没有写指令，无法自动判定连接句柄"

    scored: list[tuple[int, int, str, str]] = []
    for handle, count in writes_by_handle.most_common():
        mac = log.handle_to_addr.get(handle, "")
        names = sorted(log.devices.get(mac).names) if mac in log.devices else []
        name_hit = any(k in (mac + " " + " ".join(names)).lower() for k in KEYWORDS)
        scored.append((1 if name_hit else 0, count, handle, mac))
    scored.sort(reverse=True)
    _, count, handle, mac = scored[0]
    handles = [handle]
    if mac and mac in log.devices and log.devices[mac].conn_handles:
        handles = sorted(log.devices[mac].conn_handles)
    names = sorted(log.devices[mac].names) if mac in log.devices else []
    why = (f"连接句柄 0x{handle:03X} 上有 {count} 条写指令"
           + (f"，对应 MAC {mac} 名称 {names}" if mac else "，未捕获到 LE Connection Complete"))
    if len(scored) > 1:
        why += f"；另有 {len(scored) - 1} 个句柄也有写入（见 devices.md），可用 --mac 纠正"
    return handles, mac or "(unknown)", why


def segment(writes: list[Frame], gap: float) -> list[list[Frame]]:
    if not writes:
        return []
    groups: list[list[Frame]] = [[writes[0]]]
    for prev, cur in zip(writes, writes[1:]):
        if cur.ts - prev.ts > gap:
            groups.append([cur])
        else:
            groups[-1].append(cur)
    return groups


def load_marks(path: Path) -> list[dict]:
    marks = []
    with path.open(encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                marks.append(json.loads(line))
    marks.sort(key=lambda m: m["ts"])
    return marks


def align_offset(writes: list[Frame], marks: list[dict]) -> float:
    """Find the clock skew that puts each mark shortly after a real write.

    A mark is recorded right after the user finishes an action, so the ideal
    skew leaves the last write of that action ~0.2s before the mark. Ties are
    broken toward zero, otherwise the search would drift to a large negative
    offset that happens to cover everything with a wide window.
    """
    if not writes or not marks:
        return 0.0
    wts = [f.ts for f in writes]
    best_score, best = float("-inf"), 0.0
    for i in range(-300, 301):  # -30s .. +30s in 0.1s steps
        off = i / 10.0
        score = 0.0
        for m in marks:
            target = m["ts"] + off
            earlier = [t for t in wts if t <= target]
            if not earlier:
                score -= 0.5
                continue
            gap = target - max(earlier)
            if 0 <= gap <= 1.5:
                score += 1.0 - abs(gap - 0.2) * 0.2
            elif 0 <= gap <= 3.0:
                score += 0.3
            else:
                score -= 0.5
        if score > best_score or (score == best_score and abs(off) < abs(best)):
            best_score, best = score, off
    return best


def checksum_report(values: list[bytes]) -> list[str]:
    out = []
    if len(values) < 2:
        return out
    algos: dict[str, object] = {
        "xor(前 n-1 字节) == 末字节": lambda v: reduce(xor, v[:-1], 0) == v[-1],
        "sum(前 n-1 字节) & 0xFF == 末字节": lambda v: sum(v[:-1]) & 0xFF == v[-1],
        "(0x100 - sum(前 n-1)) & 0xFF == 末字节":
            lambda v: (-sum(v[:-1])) & 0xFF == v[-1],
        "xor(全部字节) == 0": lambda v: reduce(xor, v, 0) == 0,
        "sum(全部字节) & 0xFF == 0": lambda v: sum(v) & 0xFF == 0,
        "sum(前 n-1) + 1 & 0xFF == 末字节": lambda v: (sum(v[:-1]) + 1) & 0xFF == v[-1],
    }
    for name, fn in algos.items():
        hits = sum(1 for v in values if fn(v))
        ratio = hits / len(values)
        if ratio >= 0.6:
            out.append(f"- `{name}` — 命中 {hits}/{len(values)} ({ratio:.0%})")
    return out


def write_text(path: Path, text: str) -> None:
    path.write_text(text.rstrip() + "\n", encoding="utf-8")


def main() -> int:
    ap = argparse.ArgumentParser(description="解析 Android btsnoop 蓝牙日志，生成指令表草稿")
    ap.add_argument("--log", default=str(DEFAULT_LOG), help="btsnoop_hci.log 路径")
    ap.add_argument("--out", default=str(DEFAULT_OUT), help="输出目录")
    ap.add_argument("--mac", default=None, help="灯的 MAC（可选，自动识别失败时用）")
    ap.add_argument("--gap", type=float, default=2.0, help="动作之间最小静默秒数，默认 2.0")
    ap.add_argument("--marks", default=None, help="mark.py 生成的 marks.jsonl，启用精确对齐")
    ap.add_argument("--tshark", action="store_true", help="额外用 tshark 生成人工核对文本")
    args = ap.parse_args()

    log_path = Path(args.log).expanduser()
    out = Path(args.out).expanduser()
    out.mkdir(parents=True, exist_ok=True)
    if not log_path.exists():
        print(f"[x] 找不到日志: {log_path}\n    先运行 ./capture/pull_log.sh 导出", file=sys.stderr)
        return 2
    try:
        log = parse(log_path)
    except ValueError as e:
        print(f"[x] {e}", file=sys.stderr)
        return 2

    t0 = log.frames[0].ts if log.frames else 0.0
    handles, mac, why = choose_device(log, args.mac)
    cmd_writes = [f for f in log.frames
                  if f.opcode in (0x12, 0x52, 0xD2) and f.value
                  and (not handles or f.acl_handle in handles)]
    other_writes = [f for f in log.frames if f.opcode in WRITE_OPS and f not in cmd_writes]
    notify = [f for f in log.frames if f.opcode in (0x1B, 0x1D) and f.value]
    groups = segment(cmd_writes, args.gap)
    actions = load_actions()

    # ---------- timeline.csv ----------
    with (out / "timeline.csv").open("w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["frame", "time", "t_rel_s", "acl_handle", "dir", "opcode",
                    "opcode_name", "att_handle", "len", "value_hex", "value_dec", "ascii"])
        for fr in log.frames:
            h = f"0x{fr.att_handle:04X}" if fr.att_handle is not None else ""
            w.writerow([fr.no, iso(fr.ts), rel(fr.ts, t0), f"0x{fr.acl_handle:03X}",
                        fr.direction, f"0x{fr.opcode:02X}", fr.opcode_name, h,
                        len(fr.value), fr.value_hex, dec_of(fr.value), ascii_of(fr.value)])

    # ---------- writes.csv ----------
    with (out / "writes.csv").open("w", newline="", encoding="utf-8") as f:
        w = csv.writer(f)
        w.writerow(["segment", "frame", "time", "t_rel_s", "acl_handle", "opcode",
                    "att_handle", "len", "value_hex", "value_dec", "ascii"])
        for gi, g in enumerate(groups, 1):
            for fr in g:
                h = f"0x{fr.att_handle:04X}" if fr.att_handle is not None else ""
                w.writerow([gi, fr.no, iso(fr.ts), rel(fr.ts, t0),
                            f"0x{fr.acl_handle:03X}", f"0x{fr.opcode:02X}", h,
                            len(fr.value), fr.value_hex, dec_of(fr.value), ascii_of(fr.value)])

    # ---------- devices.md ----------
    lines = ["# 抓包期间出现的 BLE 设备", "",
             f"- 选定连接句柄: {', '.join(f'0x{h:03X}' for h in handles) or '(无)'}",
             f"- 判定依据: {why}", "",
             "| MAC | 广播名 | 广播包数 | 连接句柄 | 写指令数 |", "|---|---|---:|---|---:|"]
    wc = Counter(f.acl_handle for f in log.frames if f.opcode in (0x12, 0x52, 0xD2))
    for addr, d in sorted(log.devices.items(), key=lambda kv: -kv[1].adv_count):
        hs = ", ".join(f"0x{h:03X}" for h in sorted(d.conn_handles)) or "-"
        n = sum(wc[h] for h in d.conn_handles) if d.conn_handles else "-"
        lines.append(f"| {addr} | {', '.join(sorted(d.names)) or '-'} | {d.adv_count} | {hs} | {n} |")
    if not log.devices:
        lines.append("| (未捕获到 LE 事件) | - | - | - | - |")
    lines += ["", "若上表没有灯的 MAC，说明 LE 连接建立发生在开启日志之前 —— 下次先开日志再打开小程序。"]
    write_text(out / "devices.md", "\n".join(lines))

    # ---------- clusters.md ----------
    clusters: dict[tuple[int | None, str], list[Frame]] = defaultdict(list)
    for fr in cmd_writes:
        clusters[(fr.att_handle, fr.value_hex)].append(fr)
    lines = ["# 写指令聚类（同一条指令被重复发送会合并）", "",
             f"共 {len(cmd_writes)} 条写入，{len(clusters)} 种不同值。", "",
             "| 次数 | att_handle | value (hex) | 长度 | 首次 t+s | 末次 t+s | 备注 |",
             "|---:|---|---|---:|---:|---:|---|"]
    for (h, hexv), frames in sorted(clusters.items(), key=lambda kv: (-len(kv[1]), kv[1][0].ts)):
        hs = f"0x{h:04X}" if h is not None else "-"
        intervals = [b.ts - a.ts for a, b in zip(frames, frames[1:])]
        note = ""
        if len(frames) >= 4 and intervals:
            avg = sum(intervals) / len(intervals)
            if avg and all(abs(i - avg) < avg * 0.3 for i in intervals):
                note = f"疑似心跳/轮询，平均间隔 {avg:.2f}s"
        lines.append(f"| {len(frames)} | {hs} | `{hexv}` | {len(frames[0].value)} | "
                     f"{rel(frames[0].ts, t0)} | {rel(frames[-1].ts, t0)} | {note} |")
    write_text(out / "clusters.md", "\n".join(lines))

    # ---------- bytemap.md ----------
    lines = ["# 指令字节结构推断", "",
             "固定不变的字节通常是帧头/命令字，随操作变化的字节是参数（模式、亮度、RGB、时间）。", ""]
    by_handle: dict[int | None, list[Frame]] = defaultdict(list)
    for fr in cmd_writes:
        by_handle[fr.att_handle].append(fr)
    for h, frames in sorted(by_handle.items(), key=lambda kv: kv[0] or 0):
        hs = f"0x{h:04X}" if h is not None else "(无 handle)"
        lengths = Counter(len(f.value) for f in frames)
        common_len, common_n = lengths.most_common(1)[0]
        same_len = [f.value for f in frames if len(f.value) == common_len]
        lines += [f"## att_handle {hs}", "",
                  f"- 写入 {len(frames)} 条，长度分布 {dict(sorted(lengths.items()))}，主长度 {common_len} 字节", ""]
        if len(same_len) >= 2 and common_len >= 2:
            lines += ["| 字节位置 | 取值 | 判断 |", "|---:|---|---|"]
            for pos in range(common_len):
                vals = sorted({v[pos] for v in same_len})
                shown = ", ".join(f"0x{x:02X}" for x in vals[:12])
                if len(vals) > 12:
                    shown += f" … 共 {len(vals)} 种"
                role = "固定" if len(vals) == 1 else "变化 → 参数/校验"
                lines.append(f"| {pos} | {shown} | {role} |")
            lines.append("")
        uniq = list(dict.fromkeys(f.value for f in frames))
        lines += [f"不同的值（{len(uniq)} 种，按出现顺序）:", ""]
        for v in uniq[:80]:
            suffix = f"  = `{ascii_of(v)}`" if all(32 <= b < 127 for b in v) else ""
            lines.append(f"- `{' '.join(f'{b:02X}' for b in v)}`{suffix}")
        if len(uniq) > 80:
            lines.append(f"- … 另有 {len(uniq) - 80} 种，见 writes.csv")
        lines.append("")
        cs = checksum_report(uniq)
        lines += ["校验和推断:", ""] + (cs or ["- 未发现明显的 xor/sum 校验（可能无校验，或为其它算法）"])
        lines.append("")
    write_text(out / "bytemap.md", "\n".join(lines))

    # ---------- segments.md ----------
    lines = ["# 自动分段（按写入之间的静默时间切分）", "",
             f"分隔阈值 `--gap {args.gap}s`。动作内重复点击间隔约 0.5s，动作之间 3s。", "",
             "| 段 | 时间 | 帧数 | 去重后的值 |", "|---:|---|---:|---|"]
    for i, g in enumerate(groups, 1):
        vals = list(dict.fromkeys(f.value_hex for f in g))
        vtext = "<br>".join(f"`{v}`" for v in vals[:6])
        if len(vals) > 6:
            vtext += f"<br>… 共 {len(vals)} 种"
        lines.append(f"| {i} | {iso(g[0].ts)} ~ {iso(g[-1].ts)} | {len(g)} | {vtext} |")
    write_text(out / "segments.md", "\n".join(lines))

    # ---------- by_action.md + commands.json ----------
    commands: list[dict] = []
    lines = ["# 动作 → 指令对应表（草稿）", ""]
    if args.marks:
        mp = Path(args.marks).expanduser()
        if not mp.exists():
            print(f"[x] 找不到 {mp}", file=sys.stderr)
            return 2
        marks = load_marks(mp)
        off = align_offset(cmd_writes, marks)
        lines += [f"精确模式：marks.jsonl 共 {len(marks)} 个打点，自动时钟偏移 **{off:+.1f}s**", "",
                  "| 动作 | 标签 | 窗口内写入指令 (hex) |", "|---:|---|---|"]
        for i, m in enumerate(marks):
            start = marks[i - 1]["ts"] + off if i else t0 - 1.0
            end = m["ts"] + off + 0.3
            frs = [f for f in cmd_writes if start < f.ts <= end]
            vals = list(dict.fromkeys(f.value_hex for f in frs))
            commands.append({"action_id": m["id"], "label": m["label"], "values": vals})
            lines.append(f"| {m['id']} | {m['label']} | " +
                         ("<br>".join(f"`{v}`" for v in vals) or "(无写入)") + " |")
    else:
        matched = min(len(groups), len(actions))
        lines += [f"节奏模式：识别到 {len(groups)} 段，动作清单 {len(actions)} 项，"
                  f"按顺序对应前 {matched} 项。", ""]
        if len(groups) != len(actions):
            lines += ["> ⚠️ 段数与动作数不一致。常见原因：亮度滑块产生连续帧、小程序有心跳帧、"
                      "或点按节奏偏慢把同一动作切开。可调 `--gap`，或用 `mark.py` 打点后加 `--marks` 精确对齐。", ""]
        lines += ["| 动作 | 标签 | 对应段 | 写入指令 (hex) |", "|---:|---|---:|---|"]
        for i in range(matched):
            a, g = actions[i], groups[i]
            vals = list(dict.fromkeys(f.value_hex for f in g))
            commands.append({"action_id": a["id"], "label": a["label"], "values": vals})
            lines.append(f"| {a['id']} | {a['label']} | {i + 1} | " +
                         ("<br>".join(f"`{v}`" for v in vals) or "-") + " |")
        for j in range(matched, len(groups)):
            vals = list(dict.fromkeys(f.value_hex for f in groups[j]))
            lines.append(f"| (多出段 {j + 1}) | 未匹配 | {j + 1} | " +
                         "<br>".join(f"`{v}`" for v in vals[:8]) + " |")
        lines += ["", "如果对应错位，最快的修正方式：", "",
                  "1. 看 `segments.md` 里每段的实际时间，调整 `--gap`（滑块动作通常会裂成多段）；",
                  "2. 或重抓一次，用 `python3 capture/mark.py` 边点边打点，再用 `--marks` 分析。"]
    write_text(out / "by_action.md", "\n".join(lines))
    (out / "commands.json").write_text(json.dumps({
        "source": str(log_path), "mac": mac, "acl_handles": [f"0x{h:03X}" for h in handles],
        "commands": commands,
    }, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    # ---------- protocol_draft.md (never overwrite user edits) ----------
    draft = out / "protocol_draft.md"
    if not draft.exists():
        rows = ["| 功能 | 动作 # | att_handle | 指令 hex | 变化字节 | 备注 |", "|---|---:|---|---|---|---|"]
        for c in commands:
            v = c["values"][0] if c["values"] else ""
            rows.append(f"| {c['label']} | {c['action_id']} |  | `{v}` |  |  |")
        write_text(draft, "\n".join([
            "# 水族灯 BLE 协议（待确认）", "",
            f"- 设备 MAC: {mac}", "",
            "- Service UUID: （用 nRF Connect 补）",
            "- Write Characteristic UUID: （用 nRF Connect 补）",
            "- 写入方式: Write With Response / Write Without Response（看 timeline.csv 的 opcode，0x12=Request 0x52=Command）",
            "- 帧结构: 帧头 / 命令字 / 参数 / 校验（见 bytemap.md）", "",
            "## 指令表", ""] + rows + ["", "## 待验证", "",
            "- [ ] 用 bleak 重放单条指令，确认灯有反应",
            "- [ ] 开关指令是 toggle 还是 on/off 各一条",
            "- [ ] 定时是写入设备 RTC 还是手机本地闹钟（设完断开手机看到点是否亮）",
            "- [ ] 连接后是否有握手/鉴权帧（见 timeline.csv 前 20 行）", "",
        ]))

    # ---------- summary.md ----------
    lines = ["# 抓包分析总览", "",
             f"- 日志: `{log_path}` ({log_path.stat().st_size:,} 字节)",
             f"- datalink: {log.datalink}, H4 偏移: {log.h4_offset}, "
             f"记录数: {log.total_records}, ATT 帧: {len(log.frames)}, 时长: {log.duration:.1f}s",
             f"- 时间范围: {iso(t0)} ~ {iso(log.frames[-1].ts) if log.frames else '-'}",
             f"- 选定设备: **{mac}** — {why}",
             f"- 写指令帧: {len(cmd_writes)}（其中不同值 {len(clusters)} 种），"
             f"其它写入 {len(other_writes)}，通知 {len(notify)}",
             f"- 自动分段: {len(groups)} 段 / 动作清单 {len(actions)} 项"
             + ("（mark 精确模式）" if args.marks else "（节奏模式）"), ""]
    if log.truncated:
        lines += ["> ⚠️ 日志尾部有截断记录，可能导出不完整。", ""]
    if not cmd_writes:
        lines += ["> ⚠️ 没有解析出任何写指令。排查：HCI 日志是否真的开启？抓包期间是否操作了灯？"
                  "文件是否被循环缓冲覆盖？可用 `--tshark` 交叉核对。", ""]
    lines += ["## 产物", "",
              "| 文件 | 用途 |", "|---|---|",
              "| `by_action.md` | **最重要** — 每个操作对应哪条指令 |",
              "| `bytemap.md` | 帧结构、参数字节位置、校验和推断 |",
              "| `clusters.md` | 去重后的指令全集与心跳识别 |",
              "| `segments.md` / `writes.csv` | 时间线，用于校正对齐 |",
              "| `timeline.csv` | 全部 ATT 帧，含连接后的握手与通知 |",
              "| `devices.md` | 设备 MAC / 广播名 / 连接句柄 |",
              "| `commands.json` | 机器可读结果，下一步生成 bleak / Swift 常量 |",
              "| `protocol_draft.md` | 协议表模板，确认后填写 |", "",
              "## 下一步", "",
              "1. 核对 `by_action.md` 是否与实际点按顺序一致；错位就调 `--gap` 或用 `mark.py` 重抓。",
              "2. 用 nRF Connect 补上 Service / Characteristic UUID，填进 `protocol_draft.md`。",
              "3. 写 `bleak` 脚本重放指令，验证 Mac 能开关灯 —— 验证通过再动菜单栏 App。", ""]
    if args.tshark:
        try:
            att = subprocess.run(
                ["tshark", "-r", str(log_path), "-Y", "btatt", "-T", "fields",
                 "-E", "separator=\t", "-e", "frame.number", "-e", "frame.time",
                 "-e", "btatt.opcode", "-e", "btatt.handle", "-e", "btatt.value"],
                capture_output=True, text=True, timeout=180,
            )
            att_lines = [l for l in att.stdout.splitlines() if l.strip()]
            if att_lines:
                (out / "tshark_view.txt").write_text(
                    "# Wireshark ATT 字段视图 (frame / time / opcode / handle / value)\n"
                    + att.stdout, encoding="utf-8")
                lines += [f"tshark 交叉核对：解析出 {len(att_lines)} 行 ATT 字段，见 `tshark_view.txt`。"]
            else:
                fb = subprocess.run(
                    ["tshark", "-r", str(log_path), "-T", "fields",
                     "-E", "separator=\t", "-e", "frame.number", "-e", "frame.time",
                     "-e", "_ws.col.Protocol", "-e", "_ws.col.Info"],
                    capture_output=True, text=True, timeout=180,
                )
                (out / "tshark_view.txt").write_text(
                    "# 本机 tshark 未把该日志解码到 ATT 层（Wireshark 2.x 对 btsnoop H4 支持有限，属正常）\n"
                    "# 下面是 Wireshark 通用帧列表，仅供人工核对；主分析器不依赖 tshark。\n"
                    "# 若这里显示的年份明显不对（旧版把时间戳按 1970 基准解读），以 timeline.csv 为准。\n"
                    "# 查看原始字节: tshark -r <log> -x\n\n" + (fb.stdout or fb.stderr),
                    encoding="utf-8")
                lines += ["tshark 交叉核对：ATT 层未解码，已降级为通用帧列表"
                          "（不影响主结果，见 `tshark_view.txt`）。"]
        except (OSError, subprocess.TimeoutExpired) as e:
            lines += [f"tshark 交叉核对失败（不影响主结果）: {e}"]
    write_text(out / "summary.md", "\n".join(lines))

    print(f"[ok] 解析完成: {len(log.frames)} 条 ATT 帧, {len(cmd_writes)} 条写指令, "
          f"{len(groups)} 段 -> {out}")
    print(f"     设备 {mac}: {why}")
    print("     先看 out/by_action.md 和 out/bytemap.md")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
