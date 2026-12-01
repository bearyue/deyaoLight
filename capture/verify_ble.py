#!/usr/bin/env python3
"""
verify_ble.py - replay the protocol decoded from the mini-program, from the Mac.

The mini-program discovers GATT dynamically (first writable characteristic +
first notifiable one), so we do the same: no UUID lookup needed.

    pip install bleak
    python3 capture/verify_ble.py --scan                 # list nearby BLE devices
    python3 capture/verify_ble.py --init                # 5011 + 5001 + 3004
    python3 capture/verify_ble.py --on / --off          # power toggle
    python3 capture/verify_ble.py --raw fe0100023004     # arbitrary frame
    python3 capture/verify_ble.py --address AA:BB:CC:DD:EE:FF --init

Before running: quit the WeChat mini-program on the phone (BLE is single-link),
and make sure the lamp is powered and within range.
"""
from __future__ import annotations

import argparse
import asyncio
import sys
from datetime import datetime

MAGIC = bytes.fromhex("fe01")

# Mac 端实测值（本机灯 productId = LBY003）。脚本仍走动态发现，这里仅用于核对。
KNOWN = {
    "device": "LBY003",
    "service": "FA879AF4-D601-420C-B2B4-07FFB528DDE3",
    "write": "B02EAEAA-F6BC-4A7E-BC94-F7B7FC8DED0B",
    "notify": "10E2FDE2-D7FE-4845-B3F3-A32010EBB095",
}


def frame(cmd_hex: str, data: bytes = b"") -> bytes:
    cmd = bytes.fromhex(cmd_hex)
    return MAGIC + (len(cmd) + len(data)).to_bytes(2, "big") + cmd + data


CMD_QUERY_INFO = frame("5011")           # ask productId / software version -> 5012
CMD_QUERY_STATE = frame("3004")          # ask current uart state
CMD_ON = frame("3203", bytes.fromhex("a101"))
CMD_OFF = frame("3203", bytes.fromhex("a100"))


def time_frame() -> bytes:
    """5001: year(2B) + month/day/hour/minute/second(1B each) - encoding to verify."""
    n = datetime.now()
    data = n.year.to_bytes(2, "big") + bytes(
        [n.month, n.day, n.hour, n.minute, n.second])
    return frame("5001", data)


def on_notify(_char, data: bytearray) -> None:
    print(f"  <- {bytes(data).hex(' ').upper()}")


async def run(args: argparse.Namespace) -> int:
    try:
        from bleak import BleakClient, BleakScanner
    except ImportError:
        print("[x] 缺少 bleak：先运行  pip install bleak", file=sys.stderr)
        return 2

    print("扫描附近的 BLE 设备（5 秒）...")
    devices = await BleakScanner.discover(timeout=5)
    for d in devices:
        print(f"  {d.address}  {d.name or '(无名称)'}  rssi={d.rssi}")
    if args.scan:
        return 0

    if args.address:
        dev = next((d for d in devices if d.address.upper() == args.address.upper()), None)
    else:
        hints = ("0335", "aqua", "light", "led", "lby", "lfhs")
        candidates = [d for d in devices
                      if any(h in (d.name or "").lower() for h in hints)]
        dev = candidates[0] if candidates else None
    if dev is None:
        print("[x] 没找到灯。用 --address <MAC> 指定，或先跑 --scan 看列表。")
        return 2
    print(f"[i] 连接 {dev.address} ({dev.name or '-'})")

    async with BleakClient(dev.address, timeout=15) as client:
        write_ch = notify_ch = None
        for svc in client.services:
            for ch in svc.characteristics:
                props = set(ch.properties or [])
                if write_ch is None and props & {"write", "write-without-response"}:
                    write_ch = ch
                if notify_ch is None and props & {"notify", "indicate"}:
                    notify_ch = ch
        if write_ch is None:
            print("[x] 没有找到可写特征")
            return 2
        print(f"  write  char: {write_ch.uuid}  props={write_ch.properties}")
        if notify_ch:
            print(f"  notify char: {notify_ch.uuid}  props={notify_ch.properties}")
            await client.start_notify(notify_ch.uuid, on_notify)

        async def send(name: str, payload: bytes) -> None:
            print(f"  -> {name}: {payload.hex(' ').upper()}")
            try:
                await client.write_gatt_char(write_ch.uuid, payload, response=True)
            except TypeError:
                await client.write_gatt_char(write_ch.uuid, payload)
            await asyncio.sleep(0.35)

        if args.init:
            await send("5011 查询产品信息", CMD_QUERY_INFO)
            await send("5001 同步时间", time_frame())
            await send("3004 查询状态", CMD_QUERY_STATE)
        if args.on:
            await send("3203 A1 01 开", CMD_ON)
        if args.off:
            await send("3203 A1 00 关", CMD_OFF)
        if args.raw:
            await send("自定义帧", bytes.fromhex(args.raw.replace(" ", "")))
        if not any((args.init, args.on, args.off, args.raw)):
            print("[i] 未指定动作，仅完成连接与 GATT 发现。可用 --init / --on / --off / --raw")
        await asyncio.sleep(0.8)
        if notify_ch:
            await client.stop_notify(notify_ch.uuid)
    return 0


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--scan", action="store_true", help="只扫描并列出设备")
    ap.add_argument("--address", help="灯的 MAC（--scan 后指定）")
    ap.add_argument("--init", action="store_true", help="发连接初始化三条指令")
    ap.add_argument("--on", action="store_true", help="发开机指令")
    ap.add_argument("--off", action="store_true", help="发关机指令")
    ap.add_argument("--raw", help="发送任意 hex 帧，例如 fe0100023004")
    return asyncio.run(run(ap.parse_args()))


if __name__ == "__main__":
    raise SystemExit(main())
