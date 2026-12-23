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

---

## 5. Bluetooth Low Energy (BLE) Bandwidth & Pacing Constraints

When using the **u-blox ZED-F9P** wirelessly via an **ESP32 / LOLIN32** (`trisat_hw/esp32/esp32_hybrid_bridge/esp32_hybrid_bridge.ino`, wired over **2 MHz SPI**: `SCK=GPIO18` pink, `MISO=GPIO19` white/grey, `MOSI=GPIO23` orange, `CS=GPIO33` green, `3V3` red, `GND` black, with `D_SEL` closed):
- **Why BLE needs pacing:** Standard BLE GATT notifications use small payloads (20-byte ATT MTU chunks) and the ESP32 BLE stack has a shallow notification queue. Bursting dual-frequency GSV + full binary `UBX-RXM-SFRBX` + `UBX-RXM-RAWX` saturates BLE and causes CoreBluetooth disconnects.
- **TRISAT strategy:** Over BLE (`TRISAT-GNSS-BLE`), the ESP32 filters essential NMEA (`$GNGGA`, `$GNRMC`, `$GAGSV`, `$GPGSV`) and paces Galileo I/NAV (`$GALINAV`) to **1 frame every 1200 ms** with 4 ms inter-chunk delays (no `RAWX` over BLE). Full unthrottled multi-frequency throughput — including all Galileo E1 `$GALINAV` pages and Galileo-only `UBX-RXM-RAWX` (`$PTRSRAWX`) — is available over **USB** and **ESP32 Wi-Fi UDP (`:9090`, unicast via `TRISAT_PING`)**.

---

## 6. Transport Formats and Checksums

The bridges (`f9p_bridge.py`, the ESP32, `sxblue_reader.py`) only carry bytes: the app that **uses** the data checks
it. A checksum only detects transmission errors; it never authenticates anything (OSNMA does that for the navigation
data, and nothing protects the pseudoranges). Audit F25.

| Format | Written by | Carried over | Check | Checked by (before use) |
| :--- | :--- | :--- | :--- | :--- |
| NMEA 0183 `$...*HH` | the receiver | USB/serial, UDP (`f9p_bridge.py`, ESP32), BLE, TCP | XOR of the body | **Android**: `UbxNmeaFramer` (USB) and `UdpGnssReceiver` (Wi-Fi) need a valid checksum. **iPad/iPhone/Mac**: `SerialStreamFramer` (USB/serial) and `processIncomingNmea` (UDP, BLE) drop a mismatch; a line without `*HH` still passes (in-app simulator, some vendors). **Windows/Linux**: `TransportIntake.CheckLine` needs a valid checksum on every transport. `f9p_bridge.py` forwards NMEA unchecked |
| `$GALINAV,<sv>,<wt>,<hex>*HH`, `$GALE5` | ESP32, Windows relay, TRISAT apps | UDP, BLE | XOR, then the CRC-24Q of the I/NAV page | XOR as for NMEA; every platform's I/NAV parser checks the CRC-24Q and OSNMA uses CRC-valid pages only |
| `$PTRSRAWX,<hex RAWX payload>*HH` | ESP32 (Wi-Fi only), Windows relay | UDP | XOR (required) and length = 16 + 32 × measurement count | **iPad/iPhone/Mac**: `UbxRawxParser.parseRelaySentence`. **Windows/Linux**: `TransportIntake.TryParseRawxRelay`, used only while no serial receiver is connected. **Android**: `RawxRelaySentence.payload` (builds from 2026-12-21, audit F22), used only while the USB receiver is silent |
| UBX frame `B5 62 ...` | the receiver | USB/serial; UDP as `RAW:` + frame (`f9p_bridge.py`) | Fletcher-8 over class, id, length, payload | `f9p_stream.py` before sending; **Android** `UbxNmeaFramer`; **iPad/Mac** `SerialStreamFramer`; **Windows/Linux** the serial services, and `TransportIntake.CheckUbxFrame` for each UDP datagram (SFRBX and RAWX); `UbxF9pStream.TryDecodeGalileoSfrbx` checks again |
| SXblue `$BIN` message | the receiver | UDP as `RAW:` + message (`sxblue_reader.py`) | Length and CR LF framing; 16-bit sum of the data (Hemisphere layout, not yet confirmed on a real SXblue) | `sxblue_stream.py` drops the FTDI status bytes of every USB packet and frames `$BIN` by its length, so a 0x0A inside the data no longer splits it; the checksum result is printed, not enforced. The apps show the datagram in the system log and never use it |
| TRISAT JSON `{...}` | TRISAT-SDR, BLE GATT | UDP, BLE | none | the JSON parser; never authenticated |

A frame cut short by the transport (partial), a wrong checksum and a missing required checksum are dropped and
counted: Windows/Linux log the first five and then every 100th in the system log (`RejectedTransportCount`); iPad,
iPhone and Mac write `[RX-DROPPED]` session log lines the same way (`rejectedTransportCount`). Tests:
`trisat_win/Trisat.Core.Tests/TransportIntakeTests.cs` (valid, partial and bad-checksum input for each format) and
`trisat_hw/zed_f9p/tests` (the Python framer, fragmented and corrupted streams).

### Session log format (audit F18, F28)

All apps write the same text format: `<UTC time> [CATEGORY] text`, one line per event. Since 2026-12-21 the header ends
with `· session <id> · format 2`; an app that replays a newer format than it knows says so. Older logs have no format
number and still replay.

`[CLOCK]` lines say how good the times in the log are. They are written at the start, every minute, when the clock is
synchronised (desktop) and when somebody moves it:

```text
[CLOCK] source <name> · offset <+s> · uncertainty <s|unknown> · monotonic <s> · keys checked against the device clock|network time[ · JUMP <+s>]
```

| Platform | Offset and uncertainty |
| :--- | :--- |
| Android 13+ | From the system's network time, when the phone has one; otherwise unknown |
| Older Android, iPhone, iPad, Mac | Always `unknown`: the system does not tell the app |
| Windows, Linux | From **Sync SNTP / GST Clock** (half the round trip); `unknown` before a sync |

Android also writes, every 10 seconds, what the phone's own receiver says about its clock and speed. They are only for
diagnosis: the replay ignores them, and they carry no position.

```text
[PHONE-CLOCK] drift <+ns/s|not reported> · uncertainty <ns/s|unknown> · discontinuities <n>[ · DRIFT JUMP <+ns/s>]
[PHONE-SPEED] speed <m/s> · uncertainty <m/s|unknown> · position accuracy <m>
```

"Unknown" is written as such and shown in the replay notes and in the web certifier's evidence (`log_clock`). Nothing
here has been compared with a reference clock.

---

## 7. Pending Field Node & SDR Hardware Roadmap

### Raspberry Pi 4 + Uputronics ZED-F9P HAT (Rev 1.3)
- **Hardware:** Raspberry Pi 4 Model B + Uputronics `ZED-F9P-02B-00` 40-pin GPIO expansion board (SMA antenna connector + `POWER`/`GEOFENCE`/`TIMEPULSE`/`RTK STATUS` LEDs).
- **Role:** Headless Linux field node running `f9p_bridge.py` / `trisat_sdr`, logging `.ubx`/`.sbf`/RINEX to microSD and streaming UDP `:9090` over Wi-Fi/Ethernet.

### SDR Front-Ends
1. **RTL-SDR Blog V4:** `R828D` tuner, 1 PPM TCXO, 4.5V Bias-T. Covers `1575.42 MHz` (GPS L1 C/A & Galileo E1 center), limited to ~2.4–3.2 MHz bandwidth (narrower than full E1 CBOC &plusmn;6.138 MHz subcarriers).
2. **ADALM-Pluto (PlutoSDR):** `AD9363` (70 MHz–6 GHz), up to 20/56 MHz bandwidth &mdash; captures full Galileo E1 CBOC and E6 HAS (requires external Bias-T and optional TCXO/GPSDO mod).
3. **HackRF One + PortaPack H2M:** Primary wideband SDR (1 MHz–6 GHz, 20 MS/s, 3.3V Bias-T, 10 MHz `CLKOUT/CLKIN` for Dual-HackRF E1 + E6/E5 AltBOC). With the **PortaPack H2M** expansion board, it captures standalone `.C8` IQ recordings and monitors RF spectrum in the field without a laptop.

### Recommended Completing Accessories
- **Multi-band Active GNSS Antenna (L1/L2/L5/E6) + Ground Plane**
- **DC-Block RF Power Splitter** (to share one antenna safely with Bias-T enabled)
- **10 MHz GPSDO / OCXO Reference** (for coherent Dual-HackRF carrier-phase tracking)
- **SAW Bandpass Filters (1575 / 1278 MHz) &amp; 20–30 dB RF Attenuators**
- **Septentrio mosaic-H Dev Kit** (dual-antenna Heading / Angle-of-Arrival spoofing detection, native E6 HAS, AIM+ RF spectrum analyzer, native OSNMA)

