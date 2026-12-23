# CLAUDE.md — TRISAT Repository Guide & Engineering Context

This file provides high-level context for **TRISAT (Tri-band Real-time Integrity & Satellite Authentication Terminal)** across iOS, iPadOS, macOS, Android, Windows/Linux hardware bridges, and SDR engines.

> **Shared agent rules (Claude Code and Antigravity):** @AGENTS.md — read it and `docs/agents/HANDOFF.md` before starting work.

---

## 1. Repository Layout

- `trisat_ios/` — Native **SwiftUI** app targeting **iOS, iPadOS, and macOS** (`com.jreyes13.TRISAT`, Team `LT5ANEE9LF`).
  - `GnssViewModel.swift`: Authoritative state machine for the 3 mutually exclusive operating modes:
    - **Mode `0` (`Internal + TLE`)**: CoreLocation coordinates + CelesTrak 24h SGP4 orbit propagator (`Sgp4OrbitPropagator.swift`). `SignalProcessingView` and `ThreatAnalysisView` stay in clean Standby (`isTelemetryActive == false`).
    - **Mode `1` (`Bluetooth` / Direct USB)**: External physical receiver via BLE Nordic UART Service (`BluetoothManager.swift`), macOS POSIX serial (`MacSerialPortManager.swift`), or the iPadOS M-series DriverKit extension (`trisat_ios/TRISATUbloxDriver/` + `IpadUsbGnssManager.swift`). Auto-activates Mode `1` only on initial `bluetoothManager.$isConnected` transition (never hijacks mode per-sentence).
    - **Mode `2` (`UDP` / Simulator)**: Localhost/LAN UDP listener on port `9090` (`GnssTelemetryBridge.swift`) and in-process Galileo E1/E6 + GPS L1/L5 simulator.
  - `OsnmaEngine.swift` & `GalileoINavMessage.swift`: Galileo I/NAV subframe & CRC-24Q parser.
- `trisat_mac/` — The Mac app (**TRISAT Mac**, `com.jreyes13.TRISAT.Mac`). It is built from the shared sources in `trisat_ios/TRISAT/` (synchronized group in Xcode, `Shared` link for SwiftPM) plus its own desktop files in `trisat_mac/TRISAT/`: several receivers at once (`ReceiverSession.swift`, `ReceiverLinks.swift`), log analysis (`SessionReport.swift`), SDR and SBF panel. Never copy a shared file into it: fix it in `trisat_ios/TRISAT/`. The macOS destination of `trisat_ios/` still builds, without the desktop features.
- `trisat_android/` — Native **Kotlin / Jetpack Compose** app using Android GNSS HAL (`TYPE_GAL_I` raw I/NAV frames, AGC levels, RINEX logging). Android USB Host (`UsbManager`) CDC-ACM reader for u-blox ZED-F9P / NEO-M8 in `data/gnss/usb/` (External Receiver (USB) mode).
- `trisat_hw/` — Physical GNSS receiver firmware & cross-platform USB/UDP bridges:
  - `esp32/esp32_hybrid_bridge/esp32_hybrid_bridge.ino`: LOLIN32/ESP32 DevKit firmware wired to SparkFun ZED-F9P (`D_SEL` closed) over **hardware SPI @ 2 MHz** (`SCK=GPIO18` pink, `MISO=GPIO19` white/grey, `MOSI=GPIO23` orange, `CS=GPIO33` green, `3V3` red, `GND` black). Configures SPI NMEA + `SFRBX` + `RAWX` at boot; advertises Wi-Fi AP (`TRISAT-GNSS` / `trisat4ever`, UDP `:9090` with `TRISAT_PING` unicast for up to 4 clients + broadcast fallback, unthrottled Galileo E1 `$GALINAV` + Galileo `$PTRSRAWX`) and BLE NUS (`TRISAT-GNSS-BLE`, `$GALINAV` paced to **1 frame / 1200 ms**, Arduino-ESP32 `4.x` `BLEStream` & `2.x`/`3.x` compatible). Flash with `PartitionScheme=huge_app` and `UploadSpeed=115200` on CH340.
  - `zed_f9p/f9p_bridge.py` & `f9p_factory_reset.py`: Cross-platform (**macOS, Linux, Windows**) Python USB-to-UDP `:9090` bridge and factory-reset/optimizer using `pyserial` (`list_ports`, u-blox VID `0x1546`).
  - `sxblue/`: Geneq SXblue FTDI USB (`VID: 0x0403, PID: 0xb5a0`) UDP bridge (`:9090`).
- `trisat_sdr/` — Python Dual-HackRF SDR engine (`E1 OSNMA`, `E6 HAS-UA`, Web UI `:8085`).
- `docs/` — Technical manuals and architecture guides:
  - `docs/USER_MANUAL.md`
  - Platform guides (one per platform, same structure: status, install, receiver, keys, authenticated fix, logs, troubleshooting): `docs/ANDROID_GUIDE.md`, `docs/MAC_GUIDE.md`, `docs/WINDOWS_GUIDE.md`, `docs/LINUX_GUIDE.md`, `docs/IPAD_IPHONE_GUIDE.md`
  - `docs/WEB_SERVER_GUIDE.md`
  - `docs/MULTIPLATFORM_USB_ARCHITECTURE.md`
  - `docs/USB_DRIVERKIT_IPADOS.md` (iPad USB-C driver, field-test status, troubleshooting)
  - `docs/google-play/` (publishing the Android app: `PUBLISHING.md` and listing drafts; the privacy policy is `trisat_web/public/privacy.html`)
  - `docs/WEBSITE_GUIDE.md` (public site trisat.jreyes13.net: build, EUSPA mirror, deploy, open items)
  - `docs/REPOSITORY_INVENTORY.md` (maintained sources, legacy code, third-party files; shared test data in `testdata/`)

---

## 2. Multiplatform USB GNSS Support Matrix

| Platform | Direct USB Support | Mechanism |
| :--- | :--- | :--- |
| **macOS** | Yes (native) | `MacSerialPortManager.swift` (`/dev/cu.usbmodem*`, `/dev/cu.usbserial*`) or `f9p_bridge.py` -> UDP `:9090` |
| **Windows** | Yes (via bridge) | `trisat_hw/zed_f9p/f9p_bridge.py` (`COM*` via `pyserial`) -> UDP `:9090` + `trisat_sdr` Web UI `:8085` |
| **Linux** | Yes (via bridge) | `trisat_hw/zed_f9p/f9p_bridge.py` (`/dev/ttyACM*`, `/dev/ttyUSB*`) -> UDP `:9090` + `trisat_sdr` Web UI `:8085` |
| **Android** | Yes (native USB-C OTG) | Android USB Host API (`UsbManager` + CDC-ACM bulk endpoints) in `trisat_android/` |
| **iPadOS (M1/M2/M4+)** | Yes (DriverKit, development signing; Galileo-only authenticated fix reached on an iPad Air M4, 2026-12-11) | `TRISATUbloxDriver.dext` (USBDriverKit, CDC data interface, VID `0x1546`) + `IpadUsbGnssManager.swift` (IOKit user client, shared ring buffer). RTL-SDR via the third-party RTLBridge rtl_tcp server for the RF interference monitor (`RtlSdrInterferenceMonitor.swift`). M-series iPad only; **not supported on iPhone** |
| **iPhone (iOS)** | No (Apple restriction) | Wireless via ESP32 BLE (`TRISAT-GNSS-BLE`) or Wi-Fi UDP (`:9090`) |

---

## 3. Key Engineering Invariants

1. **No Mode Hijacking:** `GnssViewModel.selectedMode` is authoritative. Incoming NMEA/UDP packets must only be processed when their corresponding mode is active (`selectedMode == 1` for BLE/USB, `selectedMode == 2` for UDP/Simulator).
2. **Standby Consistency:** When `selectedMode == 0`, both `SignalProcessingView` and `ThreatAnalysisView` must display their Standby screens (`isTelemetryActive == false`).
3. **BLE Stability:** Never burst unpaced `UBX-RXM-SFRBX` / `$GALINAV` frames over ESP32 BLE; keep the 1200 ms pacing in `esp32_hybrid_bridge.ino`. Known limitation: this pacing forwards only about 1 in 5 I/NAV pages, so OSNMA over BLE is incomplete; replace it only with a measured, throughput-tested alternative.
4. **Language:** Keep all UI strings, comments, logs, and documentation in English.
