# TRISAT Multiplatform USB GNSS Architecture

This document defines how TRISAT connects physical USB GNSS receivers (**u-blox ZED-F9P**, **NEO-M8N**, **MAX-M10S**, **Septentrio mosaic-H**, and **Geneq SXblue**) across **macOS, Windows, Linux, Android, iPadOS (Apple Silicon M-series), and iPhone**.

---

## 1. Platform Capabilities & Transport Matrix

| Target OS | USB-C Direct Serial | Native App Integration | Wireless Fallback (No Root / No MFi) |
| :--- | :--- | :--- | :--- |
| **macOS** | Yes (`/dev/cu.usbmodem*`, `/dev/cu.usbserial*`) | `MacSerialPortManager.swift` (POSIX `termios`) | BLE NUS (`TRISAT-GNSS-BLE`) / UDP `:9090` |
| **Windows** | Yes (`COMx` via USB CDC-ACM / FTDI / CH340) | `f9p_bridge.py` -> UDP `:9090` (or Web UI `:8085`) | Wi-Fi UDP `:9090` |
| **Linux** | Yes (`/dev/ttyACM*`, `/dev/ttyUSB*`) | `f9p_bridge.py` -> UDP `:9090` (or Web UI `:8085`) | Wi-Fi UDP `:9090` |
| **Android** | Yes (USB Host OTG `UsbManager`) | `trisat_android/` CDC-ACM USB Host reader (`data/gnss/usb/`) | BLE NUS (`TRISAT-GNSS-BLE`) / UDP `:9090` |
| **iPadOS (M1/M2/M4)** | Yes via **`USBDriverKit` `.dext`** | `TRISATUsbDriver` (`.dext` C++ + `IOUserClient` Swift) *(see `docs/USB_DRIVERKIT_IPADOS.md`)* | BLE NUS / Wi-Fi UDP `:9090` |
| **iPhone (iOS)** | **No** (iOS blocks generic USB CDC-ACM & lacks DriverKit) | N/A | BLE NUS (`TRISAT-GNSS-BLE`) / Wi-Fi UDP `:9090` |

> **Note on Septentrio mosaic-H:** In addition to USB CDC-ACM serial ports, the Septentrio mosaic-H exposes a standard **USB Ethernet (CDC-ECM)** interface (`192.168.3.1`). On **iPadOS M4**, **macOS**, **Windows**, and **Linux**, it can stream NMEA/SBF over UDP/TCP directly through the USB-C cable without needing a custom serial driver.

---

## 2. Windows & Linux Setup (`trisat_hw/zed_f9p/`)

`f9p_bridge.py` and `f9p_factory_reset.py` support **Windows, Linux, and macOS** via `pyserial` (`serial.tools.list_ports`), automatically matching u-blox USB Vendor ID `0x1546`.

### Prerequisites
```bash
pip install pyserial
```

### Run the USB-to-UDP Telemetry Bridge
- **Windows (PowerShell / CMD):**
  ```powershell
  python trisat_hw\zed_f9p\f9p_bridge.py
  # Or specify COM port explicitly:
  python trisat_hw\zed_f9p\f9p_bridge.py --port COM5
  ```
- **Linux:**
  Ensure your user is in the `dialout` group (`sudo usermod -aG dialout $USER`), then run:
  ```bash
  python3 trisat_hw/zed_f9p/f9p_bridge.py
  # Or specify device explicitly:
  python3 trisat_hw/zed_f9p/f9p_bridge.py --port /dev/ttyACM0
  ```

The bridge enables NMEA (`GSV`, `GGA`, `RMC`, `GSA`, `GST`) and raw `UBX-RXM-SFRBX` frames, then broadcasts them on UDP port `9090` (`127.0.0.1` and `255.255.255.255`).

---

## 3. Android USB Host (`trisat_android/`) — implemented

Android reads u-blox receivers directly over USB-C OTG through `UsbManager` (no root, no third-party driver). Code in `trisat_android/src/main/java/com/example/myapplication/data/gnss/usb/`:

1. **Manifest:** `<uses-feature android:name="android.hardware.usb.host" android:required="false" />`, a `USB_DEVICE_ATTACHED` intent filter on `MainActivity` and `res/xml/usb_gnss_device_filter.xml` (u-blox VID `5446` = `0x1546`).
2. **`UsbGnssReceiver`:** finds a u-blox (or any CDC-ACM) device, requests permission, claims the CDC control and data interfaces, sends `SET_LINE_CODING` + `SET_CONTROL_LINE_STATE` (DTR/RTS), and reads the bulk IN endpoint on a background thread.
3. **`UbxProtocol`:** on connect, polls `UBX-MON-VER` and enables NMEA + `UBX-RXM-SFRBX` on USB with `UBX-CFG-VALSET` (RAM layer only), then the legacy 3-byte `UBX-CFG-MSG` for M8.
4. **`UbxNmeaFramer` / `SfrbxDecoder` / `NmeaGnssParser`:** split the stream into checksum-valid UBX and NMEA frames, extract Galileo I/NAV pages (E1 only for OSNMA), and build satellites/position from GGA, GSV and GSA.
5. **Pipeline:** SFRBX pages are repacked to the Android 29-byte `TYPE_GAL_I` layout (`GalileoINavBitParser.sfrbxWordsToAndroid228`) and go through the same diagnostics and Assisted OSNMA bitwise path as the phone's own `GnssNavigationMessage` pages. Active only in the **External Receiver (USB)** mode.

Not yet supported on Android: FTDI/CH340/CP210x USB-UART adapters (Geneq SXblue), and MAX-M10 modules (no native USB).

### UBX-RXM-SFRBX Galileo I/NAV word layout

All TRISAT parsers use this layout (it matches RTKLIB `decode_enav`): the payload carries 8 little-endian 32-bit words. After converting each word to MSB-first order, the **even half-page occupies words 0-3 (bits 0-113, then tail and padding)** and the **odd half-page starts at bit 128 (word 4)**. The CRC-24Q covers 4 zero bits + the 114 even bits + the first 82 odd bits, and is read at odd-half bit 82 (absolute bit 210).

---

## 4. iPadOS M-Series (`USBDriverKit`)

For **M1/M2/M4 iPads** running iPadOS 16+, see [`docs/USB_DRIVERKIT_IPADOS.md`](USB_DRIVERKIT_IPADOS.md) for the complete `.dext` C++ architecture, entitlements (local development wildcard vs. Apple App Store approval), and Swift `IOUserClient` integration.
