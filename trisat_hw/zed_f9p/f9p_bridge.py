#!/usr/bin/env python3
"""
f9p_bridge.py
-------------
Cross-platform telemetry bridge for u-blox ZED-F9P (and M8/M10) receivers.
Auto-detects USB serial ports across macOS (/dev/cu.usbmodem*), Linux (/dev/ttyACM*),
and Windows (COM*) and broadcasts NMEA + UBX frames via UDP (:9090) across localhost
and local LAN (for iPhone/iPad/Desktop on Wi-Fi).
"""

import argparse
import glob
import socket
import sys

if __package__:
    from .f9p_stream import F9pStream, build_ubx_msg
    from .galileo_inav import decode_sfrbx
else:
    from f9p_stream import F9pStream, build_ubx_msg
    from galileo_inav import decode_sfrbx

UDP_PORT = 9090
MAX_UDP_PAYLOAD = 65_507
UBLOX_USB_VID = 0x1546


def find_f9p_port(explicit_port=None):
    """Return the serial port of a u-blox receiver.

    Order: explicit --port, u-blox USB vendor ID, u-blox product description, then the first
    USB CDC-ACM node (/dev/cu.usbmodem*, /dev/ttyACM*). Generic USB-UART nodes (/dev/ttyUSB*,
    FTDI/CH340, e.g. a Geneq SXblue) are never guessed: pass --port for those, because this
    bridge writes UBX configuration commands to the port it opens.
    """
    if explicit_port:
        return explicit_port

    try:
        from serial.tools import list_ports

        ports = list(list_ports.comports())
        for p in ports:
            if p.vid == UBLOX_USB_VID:
                return p.device
        for p in ports:
            desc = f"{p.description or ''} {p.manufacturer or ''}".lower()
            if "u-blox" in desc or "ublox" in desc:
                return p.device
    except Exception:
        pass

    for pattern in ("/dev/cu.usbmodem*", "/dev/ttyACM*"):
        candidates = sorted(glob.glob(pattern))
        if candidates:
            print(f"[!] Warning: {candidates[0]} was not identified as u-blox (VID 0x1546); using it as a CDC-ACM fallback.")
            return candidates[0]
    return None


def main(argv=None):
    parser = argparse.ArgumentParser(description="TRISAT u-blox USB-to-UDP telemetry bridge")
    parser.add_argument("--port", help="Explicit serial port (e.g. COM5, /dev/ttyACM0, /dev/cu.usbmodem2101)")
    parser.add_argument("--baud", type=int, default=115200, help="Serial baud rate (default: 115200)")
    parser.add_argument("--emit-galinav", action="store_true", help="Also relay CRC-checked Galileo E1-B and E5b-I words.")
    args = parser.parse_args(argv)

    port = find_f9p_port(args.port)
    if not port:
        print("[-] Error: No u-blox GNSS receiver detected on USB (macOS/Linux/Windows).")
        print("    Connect the USB-C cable directly to the u-blox board or pass --port COMx / /dev/ttyACMx.")
        sys.exit(1)

    import serial

    print("=" * 64)
    print("  TRISAT - u-blox ZED-F9P USB Native Telemetry Bridge")
    print(f"  Target UDP: Broadcast on port :{UDP_PORT}")
    print(f"  Serial Port: {port}")
    print("=" * 64)

    # Setup UDP socket with broadcast enabled so iPhone/iPad on local Wi-Fi can receive
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)

    try:
        ser = serial.Serial(port, args.baud, timeout=1.0)
        ser.dtr = True
        ser.rts = True
        print(f"[+] Connected to {port} at {args.baud} bps")
    except Exception as e:
        sock.close()
        print(f"[-] Error opening {port}: {e}")
        sys.exit(1)

    try:
        ser.write(build_ubx_msg(0x0A, 0x04))  # Poll hardware version.
        # The three-byte CFG-MSG sets the rate for the current port (USB).
        # Enable NMEA GSV, GGA, RMC, GSA, GST, the Galileo I/NAV pages (UBX-RXM-SFRBX) and the
        # pseudoranges (UBX-RXM-RAWX) that TRISAT uses for the OSNMA-authenticated position.
        messages = (
            (0xF0, 0x03), (0xF0, 0x00), (0xF0, 0x04),
            (0xF0, 0x02), (0xF0, 0x07), (0x02, 0x13), (0x02, 0x15),
        )
        for msg_class, msg_id in messages:
            ser.write(build_ubx_msg(0x06, 0x01, bytes((msg_class, msg_id, 1))))
        ser.flush()

        print(f"[+] Live streaming active (Localhost & Wi-Fi Broadcast :{UDP_PORT}). Press Ctrl+C to stop.\n")
        stream = F9pStream()
        while True:
            chunk = ser.read(min(ser.in_waiting, 4096) or 1)
            for frame in stream.feed(chunk):
                if frame.startswith(b"$"):
                    ascii_str = frame.decode("ascii").strip()
                    print(f"[NMEA] {ascii_str}")
                    payload = (ascii_str + "\n").encode("ascii")
                else:
                    payload = b"RAW:" + frame
                    if len(payload) > MAX_UDP_PAYLOAD:
                        continue
                    hex_str = " ".join(f"{byte:02X}" for byte in frame[:16])
                    print(f"[UBX-RAW] {hex_str}...")
                sock.sendto(payload, ("127.0.0.1", UDP_PORT))
                sock.sendto(payload, ("255.255.255.255", UDP_PORT))
                if args.emit_galinav and frame.startswith(b"\xb5\x62\x02\x13"):
                    page = decode_sfrbx(frame[6:-2])
                    if page is not None:
                        sentence = page.sentence()
                        sock.sendto(sentence, ("127.0.0.1", UDP_PORT))
                        sock.sendto(sentence, ("255.255.255.255", UDP_PORT))

    except KeyboardInterrupt:
        print("\n[+] Bridge stopped by user.")
    finally:
        ser.close()
        sock.close()


if __name__ == "__main__":
    main()
