#!/usr/bin/env python3
"""
f9p_info.py
-----------
Read-only u-blox receiver inspector (macOS, Linux, Windows). A small stand-in for the parts of
u-center that TRISAT needs, so the receiver can be checked without Windows:

  * firmware / protocol version (UBX-MON-VER)
  * whether Galileo E1 / E5b and UBX-RXM-SFRBX output on USB are enabled (UBX-CFG-VALGET, RAM layer)
  * satellites in view per constellation with C/N0 (NMEA GSV)
  * Galileo I/NAV pages from UBX-RXM-SFRBX: CRC-24Q result and whether the 40-bit OSNMA field is non-zero

It only sends polls (MON-VER, CFG-VALGET). It never changes or saves the receiver configuration.

Usage:
  python3 trisat_hw/zed_f9p/f9p_info.py [--port PORT] [--seconds 30]
"""

import argparse
import sys
import time
from collections import Counter, defaultdict

if __package__:
    from .f9p_bridge import find_f9p_port
    from .f9p_stream import F9pStream, build_ubx_msg
else:
    from f9p_bridge import find_f9p_port
    from f9p_stream import F9pStream, build_ubx_msg

# CFG-SIGNAL-* and CFG-MSGOUT-* keys (u-blox F9 interface description), all 1-byte values.
CONFIG_KEYS = {
    0x1031001F: "GPS enabled",
    0x10310021: "Galileo enabled",
    0x10310007: "Galileo E1 enabled",
    0x1031000A: "Galileo E5b enabled",
    0x10310022: "BeiDou enabled",
    0x10310025: "GLONASS enabled",
    0x20910234: "UBX-RXM-SFRBX rate on USB",
}

TALKERS = {"GP": "GPS", "GL": "GLONASS", "GA": "Galileo", "GB": "BeiDou", "BD": "BeiDou", "GQ": "QZSS"}
GALILEO_SIGNALS = {0: "E1-C", 1: "E1-B", 5: "E5b-I", 6: "E5b-Q"}
SFRBX_ODD_OFFSET_BITS = 128  # u-blox: odd half-page in word 4 (RTKLIB decode_enav)


# ---------------------------------------------------------------------------
# Galileo I/NAV page decoding (UBX-RXM-SFRBX)
# ---------------------------------------------------------------------------

def crc24q(data: bytes) -> int:
    crc = 0
    for byte in data:
        crc ^= byte << 16
        for _ in range(8):
            crc <<= 1
            if crc & 0x1000000:
                crc ^= 0x1864CFB
    return crc & 0xFFFFFF


def sfrbx_words_to_bits(words: bytes) -> int:
    """8 little-endian 32-bit words -> one 256-bit integer, MSB first."""
    value = 0
    for i in range(8):
        value = (value << 32) | int.from_bytes(words[4 * i:4 * i + 4], "little")
    return value


def get_bits(value: int, offset: int, length: int, total: int = 256) -> int:
    return (value >> (total - offset - length)) & ((1 << length) - 1)


def decode_galileo_sfrbx(words: bytes):
    """Returns (crc_ok, word_type, osnma40_hex) for a 32-byte SFRBX Galileo I/NAV payload."""
    bits = sfrbx_words_to_bits(words)
    odd = SFRBX_ODD_OFFSET_BITS
    even_flag = get_bits(bits, 0, 1)
    odd_flag = get_bits(bits, odd, 1)
    # CRC-24Q input: 4 zero bits + 114 even bits + 82 odd bits = 200 bits = 25 bytes.
    crc_input = (get_bits(bits, 0, 114) << 82) | get_bits(bits, odd, 82)
    crc_ok = (even_flag == 0 and odd_flag == 1 and
              crc24q(crc_input.to_bytes(25, "big")) == get_bits(bits, odd + 82, 24))
    word_type = get_bits(bits, 2, 6)
    osnma = get_bits(bits, odd + 18, 40)
    return crc_ok, word_type, f"{osnma:010X}"


# ---------------------------------------------------------------------------
# UBX helpers
# ---------------------------------------------------------------------------

def valget_poll(keys) -> bytes:
    payload = bytes([0x00, 0x00, 0x00, 0x00])  # version 0, layer RAM, position 0
    for key in keys:
        payload += key.to_bytes(4, "little")
    return build_ubx_msg(0x06, 0x8B, payload)


def parse_valget(payload: bytes) -> dict:
    values = {}
    o = 4
    while o + 4 <= len(payload):
        key = int.from_bytes(payload[o:o + 4], "little")
        size_code = (key >> 28) & 0x7
        size = {1: 1, 2: 1, 3: 2, 4: 4, 5: 8}.get(size_code)
        if size is None or o + 4 + size > len(payload):
            break
        values[key] = int.from_bytes(payload[o + 4:o + 4 + size], "little")
        o += 4 + size
    return values


def parse_mon_ver(payload: bytes) -> list:
    def text(chunk):
        return chunk.split(b"\x00", 1)[0].decode("ascii", "replace").strip()
    lines = [f"Software: {text(payload[0:30])}", f"Hardware: {text(payload[30:40])}"]
    for o in range(40, len(payload) - 29, 30):
        ext = text(payload[o:o + 30])
        if ext:
            lines.append(f"  {ext}")
    return lines


def ubx_parts(frame: bytes):
    """(class, id, payload) of a complete UBX frame from F9pStream."""
    return frame[2], frame[3], frame[6:-2]


# ---------------------------------------------------------------------------

def main(argv=None):
    parser = argparse.ArgumentParser(description="TRISAT read-only u-blox receiver inspector")
    parser.add_argument("--port", help="Explicit serial port (e.g. COM5, /dev/ttyACM0, /dev/cu.usbmodem2101)")
    parser.add_argument("--seconds", type=int, default=30, help="How long to listen (default: 30)")
    args = parser.parse_args(argv)

    port = find_f9p_port(args.port)
    if not port:
        print("[-] No u-blox receiver found. Connect it over USB or pass --port.")
        sys.exit(1)

    import serial

    try:
        ser = serial.Serial(port, 115200, timeout=0.2)
    except Exception as e:
        print(f"[-] Cannot open {port}: {e}")
        print("    Close any other program using the port (TRISAT app, f9p_bridge.py, factory reset script).")
        sys.exit(1)

    print("=" * 64)
    print(f"  TRISAT u-blox inspector · {port} · listening {args.seconds} s (read-only)")
    print("=" * 64)

    ser.write(build_ubx_msg(0x0A, 0x04))
    ser.write(valget_poll(CONFIG_KEYS.keys()))
    ser.flush()

    stream = F9pStream()
    mon_ver = None
    config = None
    valget_nak = False
    nmea_count = 0
    ubx_count = Counter()
    sats = defaultdict(dict)  # constellation -> {svid: cn0}
    pages = Counter()  # (sigId) -> pages
    crc_ok = Counter()
    osnma_nonzero = Counter()
    osnma_svids = set()
    last_osnma = None

    deadline = time.monotonic() + args.seconds
    try:
        while time.monotonic() < deadline:
            chunk = ser.read(4096)
            for frame in stream.feed(chunk):
                if frame.startswith(b"$"):
                    nmea_count += 1
                    sentence = frame.decode("ascii", "replace").strip()
                    if sentence[3:6] == "GSV":
                        constellation = TALKERS.get(sentence[1:3])
                        fields = sentence.split("*")[0].split(",")
                        for i in range(4, len(fields) - 3, 4):
                            if constellation and fields[i] and fields[i + 3]:
                                sats[constellation][fields[i]] = int(fields[i + 3])
                    continue
                cls, mid, payload = ubx_parts(frame)
                ubx_count[(cls, mid)] += 1
                if (cls, mid) == (0x0A, 0x04):
                    mon_ver = parse_mon_ver(payload)
                elif (cls, mid) == (0x06, 0x8B):
                    config = parse_valget(payload)
                elif (cls, mid) == (0x05, 0x00) and payload[:2] == b"\x06\x8B":
                    valget_nak = True
                elif (cls, mid) == (0x02, 0x13) and len(payload) >= 40 and payload[0] == 2 and payload[4] == 8:
                    svid, sig = payload[1], payload[2]
                    pages[sig] += 1
                    ok, _wt, osnma = decode_galileo_sfrbx(payload[8:40])
                    if ok:
                        crc_ok[sig] += 1
                        if osnma != "0000000000" and sig in (0, 1):
                            osnma_nonzero[sig] += 1
                            osnma_svids.add(svid)
                            last_osnma = f"E{svid:02d} {osnma}"
    except KeyboardInterrupt:
        pass
    finally:
        ser.close()

    print("\n[Firmware · UBX-MON-VER]")
    print("\n".join(f"  {line}" for line in mon_ver) if mon_ver else "  No answer (not a u-blox receiver, or the port is busy).")

    print("\n[Configuration · RAM layer]")
    if config:
        for key, label in CONFIG_KEYS.items():
            value = config.get(key)
            shown = "n/a" if value is None else ("yes" if value == 1 and "enabled" in label else str(value))
            if value == 0 and "enabled" in label:
                shown = "NO"
            print(f"  {label:<28} {shown}")
    elif valget_nak:
        print("  CFG-VALGET not supported (older generation such as M8: use the legacy CFG messages).")
    else:
        print("  No answer to CFG-VALGET.")

    print(f"\n[Sky · last {args.seconds} s] NMEA sentences: {nmea_count}")
    if sats:
        for constellation, svs in sorted(sats.items()):
            listing = ", ".join(f"{sv}:{cn0}" for sv, cn0 in sorted(svs.items(), key=lambda x: -x[1]))
            print(f"  {constellation:<8} {len(svs):>2} sats  (svid:C/N0 dB-Hz) {listing}")
    else:
        print("  No satellites with C/N0 reported (no sky view, or GSV disabled).")

    print("\n[Galileo I/NAV · UBX-RXM-SFRBX]")
    if not pages:
        print("  No Galileo SFRBX pages. Causes: no Galileo in view (check the GSV line above),")
        print("  or SFRBX output disabled on USB (see configuration).")
    for sig in sorted(pages):
        name = GALILEO_SIGNALS.get(sig, f"sigId {sig}")
        extra = f", OSNMA non-zero {osnma_nonzero[sig]}" if sig in (0, 1) else " (no OSNMA on E5b)"
        print(f"  {name:<6} pages {pages[sig]:>4}, CRC OK {crc_ok[sig]:>4}{extra}")
    if osnma_svids:
        print(f"  Satellites with OSNMA: {', '.join(f'E{s:02d}' for s in sorted(osnma_svids))} · last {last_osnma}")

    return 0


if __name__ == "__main__":
    main()
