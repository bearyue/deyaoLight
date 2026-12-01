"""
btsnoop.py - zero-dependency reader for Android Bluetooth HCI snoop logs.

Parses the btsnoop container, H4 packets, HCI ACL -> L2CAP (CID 0x0004) -> ATT,
and HCI LE Meta events so we can associate an ACL connection handle with the
peer MAC address and advertised name.

Why plain bytes instead of tshark: the ATT PDUs we care about (Write Command /
Write Request / Notification) have a trivial fixed layout. Doing it ourselves
keeps the analyser deterministic and testable without depending on Wireshark
field names, which change between releases. tshark is still used (optionally)
by analyze.py purely as a human-readable cross-check.
"""
from __future__ import annotations

import struct
from dataclasses import dataclass, field
from pathlib import Path

MAGIC = b"btsnoop\x00"
HEADER_LEN = 16
RECORD_HEADER_LEN = 24
EPOCH_2000_US = 946684800_000000  # 2000-01-01T00:00:00Z in microseconds

ATT_OPCODES: dict[int, str] = {
    0x01: "Error Response",
    0x02: "Exchange MTU Request",
    0x03: "Exchange MTU Response",
    0x04: "Find Information Request",
    0x05: "Find Information Response",
    0x06: "Find By Type Value Request",
    0x07: "Find By Type Value Response",
    0x08: "Read By Type Request",
    0x09: "Read By Type Response",
    0x0A: "Read Request",
    0x0B: "Read Response",
    0x0C: "Read Blob Request",
    0x0D: "Read Blob Response",
    0x0E: "Read Multiple Request",
    0x0F: "Read Multiple Response",
    0x10: "Read By Group Type Request",
    0x11: "Read By Group Type Response",
    0x12: "Write Request",
    0x13: "Write Response",
    0x16: "Prepare Write Request",
    0x17: "Prepare Write Response",
    0x18: "Execute Write Request",
    0x19: "Execute Write Response",
    0x1B: "Handle Value Notification",
    0x1D: "Handle Value Indication",
    0x1E: "Handle Value Confirmation",
    0x52: "Write Command",
    0xD2: "Signed Write Command",
}

# ATT PDUs that carry "opcode(1) + handle(2) + value(n)"
HANDLE_VALUE_OPS = {
    0x12, 0x52, 0xD2, 0x16, 0x17, 0x1B, 0x1D, 0x0A, 0x0B, 0x0C, 0x0D,
}
# Host -> peripheral: the bytes we want to reverse engineer
WRITE_OPS = {0x12, 0x52, 0xD2, 0x16, 0x18}
# Peripheral -> host: state reports, useful but not commands
NOTIFY_OPS = {0x1B, 0x1D}


@dataclass
class Frame:
    no: int
    ts: float
    direction: str          # "tx" host->controller, "rx" controller->host
    acl_handle: int
    opcode: int
    att_handle: int | None
    value: bytes

    @property
    def opcode_name(self) -> str:
        return ATT_OPCODES.get(self.opcode, f"Unknown 0x{self.opcode:02X}")

    @property
    def is_write(self) -> bool:
        return self.opcode in WRITE_OPS

    @property
    def value_hex(self) -> str:
        return " ".join(f"{b:02X}" for b in self.value)


@dataclass
class Device:
    addr: str
    names: set[str] = field(default_factory=set)
    adv_count: int = 0
    conn_handles: set[int] = field(default_factory=set)


@dataclass
class Log:
    path: Path
    datalink: int
    total_records: int
    frames: list[Frame]
    devices: dict[str, Device]
    handle_to_addr: dict[int, str]
    h4_offset: int
    epoch_base: str
    truncated: bool = False

    @property
    def duration(self) -> float:
        if len(self.frames) < 2:
            return 0.0
        return self.frames[-1].ts - self.frames[0].ts


def _mac(raw6: bytes) -> str:
    """Bluetooth addresses are stored little-endian in HCI payloads."""
    return ":".join(f"{b:02X}" for b in raw6[::-1])


def _ad_names(data: bytes) -> list[str]:
    names: list[str] = []
    i = 0
    while i + 1 < len(data):
        length = data[i]
        if length == 0:
            break
        if i + 1 + length > len(data):
            break
        ad_type = data[i + 1]
        payload = data[i + 2:i + 1 + length]
        if ad_type in (0x08, 0x09):  # shortened / complete local name
            try:
                name = payload.decode("utf-8").strip("\x00")
            except UnicodeDecodeError:
                name = payload.decode("latin-1", "replace")
            if name:
                names.append(name)
        i += 1 + length
    return names


def _read_records(data: bytes) -> tuple[int, int, list[tuple[float, int, bytes]], bool, bool]:
    if not data.startswith(MAGIC):
        raise ValueError("不是 btsnoop 文件：文件头应为 'btsnoop\\0'")
    version, datalink = struct.unpack_from(">II", data, 8)
    if version != 1:
        raise ValueError(f"不支持的 btsnoop 版本: {version}")
    records: list[tuple[float, int, bytes]] = []
    pos = HEADER_LEN
    truncated = False
    used_1970 = False
    while pos + RECORD_HEADER_LEN <= len(data):
        orig_len, incl_len, flags, _drops, ts_us = struct.unpack_from(
            ">IIIIq", data, pos
        )
        pos += RECORD_HEADER_LEN
        if incl_len > len(data) - pos:
            truncated = True
            incl_len = len(data) - pos
            if incl_len <= 0:
                break
        packet = data[pos:pos + incl_len]
        pos += incl_len
        if not packet or incl_len < orig_len:
            continue
        # btsnoop timestamps are microseconds since 2000-01-01, but a few
        # vendor ROMs write Unix-epoch microseconds instead. Detect it.
        ts = (EPOCH_2000_US + ts_us) / 1_000_000.0
        if not (1_420_070_400 < ts < 2_051_222_400):  # 2015..2035
            ts = ts_us / 1_000_000.0
            used_1970 = True
        records.append((ts, flags, packet))
    return datalink, len(records), records, truncated, used_1970


def _decode(records: list[tuple[float, int, bytes]], h4_offset: int
            ) -> tuple[list[Frame], dict[str, Device], dict[int, str]]:
    frames: list[Frame] = []
    devices: dict[str, Device] = {}
    handle_to_addr: dict[int, str] = {}

    def dev(addr: str) -> Device:
        return devices.setdefault(addr, Device(addr=addr))

    for no, (ts, flags, packet) in enumerate(records, start=1):
        if len(packet) <= h4_offset:
            continue
        direction = "rx" if (flags & 0x01) else "tx"
        body = packet[h4_offset:]
        if not body:
            continue
        h4_type = body[0]
        payload = body[1:]

        if h4_type == 0x02:  # HCI ACL data
            if len(payload) < 4:
                continue
            handle_flags = struct.unpack_from("<H", payload, 0)[0]
            acl_handle = handle_flags & 0x0FFF
            l2_len = struct.unpack_from("<H", payload, 2)[0]
            l2 = payload[4:4 + l2_len]
            if len(l2) < 4:
                continue
            cid = struct.unpack_from("<H", l2, 2)[0]
            if cid != 0x0004:  # ATT only
                continue
            att = l2[4:]
            if not att:
                continue
            opcode = att[0]
            att_handle: int | None = None
            value = b""
            if opcode in HANDLE_VALUE_OPS and len(att) >= 3:
                att_handle = struct.unpack_from("<H", att, 1)[0]
                value = att[3:]
            elif opcode in (0x01, 0x13, 0x19, 0x1E, 0x02, 0x03):
                value = att[1:]
            frames.append(Frame(
                no=no, ts=ts, direction=direction, acl_handle=acl_handle,
                opcode=opcode, att_handle=att_handle, value=value,
            ))

        elif h4_type == 0x04:  # HCI event
            if len(payload) < 2:
                continue
            event_code, _plen = payload[0], payload[1]
            params = payload[2:]
            if event_code != 0x3E or not params:  # LE Meta
                continue
            sub = params[0]
            if sub in (0x01, 0x0A) and len(params) >= 11:  # (Enhanced) LE Connection Complete
                handle = struct.unpack_from("<H", params, 2)[0]
                addr = _mac(params[6:12])
                d = dev(addr)
                d.conn_handles.add(handle & 0x0FFF)
                handle_to_addr[handle & 0x0FFF] = addr
            elif sub == 0x02:  # LE Advertising Report
                count = params[1] if len(params) > 1 else 0
                p = 2
                for _ in range(min(count, 32)):
                    if p + 8 > len(params):
                        break
                    addr = _mac(params[p + 2:p + 8])
                    data_len = params[p + 8]
                    adv = params[p + 9:p + 9 + data_len]
                    p += 9 + data_len + 1  # + RSSI
                    d = dev(addr)
                    d.adv_count += 1
                    for name in _ad_names(adv):
                        d.names.add(name)
    return frames, devices, handle_to_addr


def parse(path: str | Path) -> Log:
    p = Path(path).expanduser()
    data = p.read_bytes()
    datalink, total, records, truncated, used_1970 = _read_records(data)
    best: tuple[int, list[Frame], dict[str, Device], dict[int, str]] | None = None
    # 1001 = plain H4. Some ROMs prepend a small pseudo-header; probe a few
    # offsets and keep whichever yields the most decoded ATT frames.
    for offset in (0, 1, 2, 4):
        frames, devices, handle_map = _decode(records, offset)
        if best is None or len(frames) > len(best[1]):
            best = (offset, frames, devices, handle_map)
        if offset == 0 and len(frames) > 0:
            break
    assert best is not None
    offset, frames, devices, handle_map = best
    frames.sort(key=lambda f: f.ts)
    return Log(
        path=p, datalink=datalink, total_records=total, frames=frames,
        devices=devices, handle_to_addr=handle_map, h4_offset=offset,
        epoch_base="1970-01-01" if used_1970 else "2000-01-01",
        truncated=truncated,
    )


def is_btsnoop(path: str | Path) -> bool:
    try:
        with open(path, "rb") as f:
            return f.read(8) == MAGIC
    except OSError:
        return False
