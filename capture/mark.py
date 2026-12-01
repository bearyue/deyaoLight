#!/usr/bin/env python3
"""
mark.py - optional precise mode: record the exact time you finish each action.

    python3 capture/mark.py --list     # just print the action checklist
    python3 capture/mark.py            # interactive, appends capture/marks.jsonl
    python3 capture/mark.py --reset    # start a fresh run

While capturing, do the action on the phone, then press Return here on the Mac.
A second pair of hands is not required: press Return with one hand right after
tapping with the other. analyze.py --marks then slices the log by these marks
and auto-corrects the phone/Mac clock skew.
"""
from __future__ import annotations

import argparse
import json
import time
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
MARKS = HERE / "marks.jsonl"


def actions() -> list[dict]:
    return json.loads((HERE / "actions.json").read_text(encoding="utf-8"))["actions"]


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--list", action="store_true", help="只打印动作清单")
    ap.add_argument("--reset", action="store_true", help="清空已有打点记录")
    args = ap.parse_args()
    acts = actions()

    if args.list or args.reset:
        if args.list:
            print(f"共 {len(acts)} 个动作。节奏：动作内点击间隔约 0.5s，动作之间停 3s。\n")
            for a in acts:
                print(f"{a['id']:>2}. {a['label']}  ×{a['repeat']}   {a['hint']}")
        if args.reset:
            MARKS.unlink(missing_ok=True)
            print("\n[i] 已清空 marks.jsonl")
        return 0

    if MARKS.exists() and MARKS.stat().st_size:
        print(f"[!] 已有 {len(MARKS.read_text(encoding='utf-8').splitlines())} 条打点记录。")
        print("    继续会追加到同一文件；若要重来，先 Ctrl-C 再运行 --reset。\n")

    print("开始抓包后，按 actions.json 顺序操作手机；每完成一个动作，回到这里按回车。")
    print("命令: 回车=记录 / s=跳过该动作 / q=保存并退出\n")
    print(f"[准备] 打开小程序连接灯之前，先按回车记录起点 ... ", end="", flush=True)
    input()
    start = time.time()
    print(f"[i] 起点 {datetime.fromtimestamp(start).strftime('%H:%M:%S')}，开始动作 1\n")

    with MARKS.open("a", encoding="utf-8") as f:
        for i, a in enumerate(acts, 1):
            print(f"[{i:>2}/{len(acts)}] {a['label']}  ×{a['repeat']}")
            print(f"      {a['hint']}")
            print("      完成后按回车 (s 跳过 / q 退出): ", end="", flush=True)
            ans = input().strip().lower()
            if ans == "q":
                break
            if ans == "s":
                print("      (已跳过)\n")
                continue
            ts = time.time()
            rec = {"id": a["id"], "label": a["label"], "ts": ts,
                   "local": datetime.fromtimestamp(ts).isoformat(timespec="milliseconds")}
            f.write(json.dumps(rec, ensure_ascii=False) + "\n")
            f.flush()
            print(f"      已记录 {datetime.fromtimestamp(ts).strftime('%H:%M:%S.%f')[:-3]}\n")

    print("[ok] 打点结束。立刻导出日志，然后用精确模式分析:")
    print("     ./capture/pull_log.sh")
    print("     python3 capture/analyze.py --marks capture/marks.jsonl")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
