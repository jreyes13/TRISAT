#!/usr/bin/env python3
"""
sxblue_reader.py
----------------
Continuous USB telemetry streamer for Geneq SXblue GNSS receiver.
Reads NMEA sentences and raw binary ($BIN) messages via low-level pyusb/libusb,
handles macOS FTDI kernel configuration safeguards, and broadcasts incoming frames
via a local UDP socket (127.0.0.1:9090) to the TRISAT Mac application.
"""

import argparse
import os
import sys
import socket
import usb.core
import usb.util
import usb.backend.libusb1

from sxblue_stream import SxblueStreamSplitter, strip_ftdi_status

# Hardware IDs for Geneq SXblue (FTDI chip)
VENDOR_ID = 0x0403
PRODUCT_ID = 0xB5A0

# FTDI UART parameters
FTDI_BAUD_19200 = 0x009C
FTDI_SET_BAUDRATE_REQ = 0x03
FTDI_RESET_BUFFERS_REQ = 0x00

# Local UDP Bridge configuration
UDP_HOST = "127.0.0.1"
UDP_PORT = 9090

def load_backend():
    """Locate and return a functional libusb backend on macOS."""
    candidate_paths = [
        "/opt/homebrew/lib/libusb-1.0.dylib",
        "/opt/homebrew/opt/libusb/lib/libusb-1.0.dylib",
        "/usr/local/lib/libusb-1.0.dylib",
        "/usr/local/opt/libusb/lib/libusb-1.0.dylib"
    ]
    for lib_path in candidate_paths:
        if os.path.exists(lib_path):
            try:
                b = usb.backend.libusb1.get_backend(find_library=lambda x, p=lib_path: p)
                if b is not None:
                    print(f"[+] Loaded libusb backend from: {lib_path}")
                    return b
            except Exception as err:
                print(f"[-] Warning loading {lib_path}: {err}")

    # Fallback to default dynamic linker resolution
    return usb.backend.libusb1.get_backend()

def main():
    print("=" * 54)
    print(f" SXblue Continuous USB Telemetry Daemon (UDP 127.0.0.1:{UDP_PORT})")
    print("=" * 54)

    # Initialize UDP socket broadcaster
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    print(f"[+] UDP Socket Active -> {UDP_HOST}:{UDP_PORT}")

    backend = load_backend()
    if backend is None:
        print("[-] Fatal: No functional libusb backend found.")
        sys.exit(1)

    # Attach to SXblue peripheral
    dev = usb.core.find(idVendor=VENDOR_ID, idProduct=PRODUCT_ID, backend=backend)
    if dev is None:
        print("[-] Error: SXblue receiver not detected on USB bus.")
        sys.exit(1)

    print(f"[+] Attached to SXblue Receiver (VID: {hex(VENDOR_ID)}, PID: {hex(PRODUCT_ID)})")

    # Detach kernel driver if macOS captured the device
    try:
        if dev.is_kernel_driver_active(0):
            dev.detach_kernel_driver(0)
    except Exception:
        pass

    # Safe configuration handling to avoid Errno 19 on macOS
    try:
        cfg = dev.get_active_configuration()
        if cfg is None or cfg.bConfigurationValue != 1:
            dev.set_configuration()
    except usb.core.USBError:
        try:
            dev.set_configuration()
        except Exception as e:
            print(f"[!] Configuration check bypassed: {e}")

    # Set UART line baud rate to 19200 bps
    try:
        dev.ctrl_transfer(0x40, FTDI_SET_BAUDRATE_REQ, FTDI_BAUD_19200, 0, None)
        dev.ctrl_transfer(0x40, FTDI_RESET_BUFFERS_REQ, 0, 0, None)
        print("[+] FTDI UART configured at 19200 bps.")
    except Exception as err:
        print(f"[-] Warning setting UART baud rate: {err}")

    cfg = dev.get_active_configuration()
    intf = cfg[(0, 0)]
    ep_in = usb.util.find_descriptor(
        intf,
        custom_match=lambda e: usb.util.endpoint_direction(e.bEndpointAddress) == usb.util.ENDPOINT_IN
    )

    if ep_in is None:
        print("[-] Fatal: USB IN endpoint not discovered.")
        sys.exit(1)

    print("\n[+] Streaming telemetry (NMEA sentences & raw hex)... Press Ctrl+C to stop.\n")
    # FTDI status bytes are dropped per packet and $BIN messages are framed by length (sxblue_stream.py, audit F26)
    splitter = SxblueStreamSplitter()
    packet_size = ep_in.wMaxPacketSize or 64

    while True:
        try:
            raw_data = dev.read(ep_in.bEndpointAddress, packet_size, timeout=1000)
            for item in splitter.feed(strip_ftdi_status(bytes(raw_data), packet_size)):
                if item.kind == "nmea":
                    print(f"[NMEA]: {item.text}")
                    sock.sendto(item.data + b"\n", (UDP_HOST, UDP_PORT))
                else:
                    hex_str = " ".join(f"{b:02X}" for b in item.data[:24])
                    label = "BIN" if item.kind == "bin" else "BIN-RAW"
                    note = "" if item.checksum_ok is not False else " (checksum mismatch)"
                    print(f"[{label}]: {hex_str}{note}")
                    # The consumers validate; the bridge only carries the bytes
                    sock.sendto(b"RAW:" + item.data, (UDP_HOST, UDP_PORT))

        except usb.core.USBTimeoutError:
            pass
        except KeyboardInterrupt:
            print("\n[+] Streaming stopped by user.")
            break

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="SXblue USB to UDP bridge")
    parser.add_argument("--udp-port", type=int, default=UDP_PORT, help="local UDP port (default 9090, the app's UDP mode)")
    UDP_PORT = parser.parse_args().udp_port
    main()