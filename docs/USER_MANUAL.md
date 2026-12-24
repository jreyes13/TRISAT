# TRISAT - Multiplatform User Manual & Technical Reference Guide

Welcome to the **TRISAT (Authenticated Earth Intelligence)** multiplatform application manual. This document explains the repository architecture, features, GNSS testing workflows, and OSNMA verification tools provided by TRISAT across Android, iOS, iPadOS, and macOS ecosystems.

---

## 1. Application Overview & Repository Structure

TRISAT is a **multiplatform GNSS intelligence solution** designed for **Galileo OSNMA (Open Service Navigation Message Authentication) testing**, multi-constellation GNSS signal analysis, anti-spoofing diagnostic evaluation, and spatial coordinate verification.

### Repository Layout:
* 📂 **`trisat_ios/`**: Native iOS & iPadOS Application (Swift, SwiftUI, CoreLocation, CoreBluetooth, MapKit, CryptoKit).
* 📂 **`trisat_mac/`**: Mac app: the sources of `trisat_ios/` plus several receivers at once, log analysis and the SDR panel ([MAC_GUIDE.md](MAC_GUIDE.md)).
* 📂 **`trisat_android/`**: Native Android Application (Kotlin, Jetpack Compose, Android GNSS HAL Location APIs).
* 📂 **`trisat_hw/`**: Hardware firmwares, drivers, and telemetry bridges for physical GNSS receivers:
  * `esp32/esp32_hybrid_bridge/`: ESP32 DevKit firmware bridging u-blox ZED-F9P via Bluetooth Low Energy (Nordic UART NUS) and Wi-Fi UDP (`:9090`).
  * `zed_f9p/`: Python USB-CDC bridge daemon and factory restore scripts for u-blox ZED-F9P.
  * `sxblue/`: Python USB driver and EEPROM configurator for Geneq SXblue sub-meter receivers.
* 📂 **`trisat_sdr/`**: Software-Defined Radio engine (Python 3, Dual-HackRF, E1 OSNMA, E6 HAS-UA, Web UI `:8085`).
* 📂 **`docs/`**: Comprehensive documentation suite (`USER_MANUAL.md`, `WEB_SERVER_GUIDE.md`).
* 📂 **`notebooks/`**: Interactive computational notebooks for OSNMA Annex A and HAS PPP.
* 📄 **`README.md`**: Project overview, feature summary, and build instructions.

---

## 2. Core Capabilities

* **Anti-Flicker Open Sky Polar Skyplot:** Interactive 360° skyplot with constellation color coding (Galileo Cyan, GPS Amber, GLONASS Red, BeiDou Green) with a persistent 30-second satellite cache that **completely eliminates flickering**.
* **Satellite C/N0 Signal Strength Bar Chart:** Real-time vertical SNR bar chart displaying carrier-to-noise ratio in dB-Hz color-coded by signal quality (Green $\ge 35$ dB-Hz, Yellow $\ge 25$ dB-Hz, Red $< 25$ dB-Hz) with constellation PRN badges (`E02`, `G08`, `R05`, `B12`).
* **Geneq SXblue USB Telemetry Bridge:** Low-level PyUSB/libusb driver interfacing with the Geneq SXblue FTDI USB chip (`VID: 0x0403`, `PID: 0xb5a0`) at 19200 bps, broadcasting JSON and raw NMEA/$BIN datagrams to `127.0.0.1:9090` via `Network.framework`.
* **Galileo I/NAV & OSNMA Receiver Test:** Direct extraction and inspection of raw Galileo `TYPE_GAL_I` navigation frames and 250-bit subframe pages.
* **CelesTrak TLE Orbital Propagator & 24h Time Slider:** Download real-time satellite orbital elements and simulate constellation geometries across a 24-hour window ($\pm 12\text{h}$).
* **Differential DGPS / RTK Telemetry Analysis:** Real-time decoding of `$GPGGA` differential fix mode, base station ID, correction age (seconds), HDOP/PDOP, and `$GPGST` pseudorange RMS error statistics.
* **Geospatial Navigator Exporter:** Dynamic hemisphere coordinates (`N`/`S` and `E`/`W`), clean decimal clipboard copying, and direct Apple Maps / Google Maps intent launching.

---

## 3. Screen & Feature Guide

### Is my position authenticated?

On Android, the badge at the top right of every screen answers this: a neutral **FIX** is an ordinary position, a green **AUTH FIX** is an authenticated one, and a red **FAILED** (*OSNMA FAILED* before 2.7.0) means that a tag did not match the navigation data: do not trust the position.

On iPad and iPhone (since 2026-12-24) the same badge is in the header of every tab; on Mac it is at the top right of the *Cockpit* (**FIX**, **NO FIX**, **DEVICE** for the device location, **SIMULATED**, **AUTH FIX** or **OSNMA FAILED**). A red strip appears above every tab only when an OSNMA check has failed.

On Windows and Linux, a strip at the top of every screen answers it:

| Strip | Meaning |
| :--- | :--- |
| Green: OSNMA-AUTHENTICATED POSITION | A position was computed in the last 10 seconds only from satellites whose navigation data OSNMA authenticated. |
| Grey: POSITION NOT AUTHENTICATED | There has been no authenticated position in this session. The second line says what is missing, for example "2 of 4 satellites authenticated". |
| Amber: POSITION AUTHENTICATION LOST | There was one, but not now. The second line gives the reason. Amber is also used for weak satellite geometry and inconsistent ranges. |
| Red: OSNMA CHECK FAILED | A tag did not match the navigation data. Do not trust the position. |

* **Start lights (Android, iPad, iPhone, Mac).** The first authenticated position takes several minutes. In the *Signal* tab, under *Galileo OSNMA Authentication* (on Android since 2.7.0, and on iPad and iPhone since 2026-12-24: *Home* and *Security › OSNMA*), six lights show the progress, with a timer and a line that says what is missing:
  * **Key:** red without the signed OSNMA root key, blinking orange while it is received (with its percentage), green once it is verified. On Android a verified key is saved and its signature is checked again at the next start, so for up to 40 hours the app does not have to wait for it (not yet on Apple). On Apple the percentage advances in steps of up to 30 seconds.
  * **Four satellites:** red without OSNMA, orange while OSNMA is received, green when authenticated: a tag verified in the last 5 minutes, or an OSNMA-authenticated ephemeris still valid (up to 4 h from its reference time), the same satellites the authenticated position may use. The "N of 4 satellites authenticated" line counts the same set, on every platform. Each shows the name of its satellite (for example E05).
  * **Position:** red without a position; blue when there is one but it is not authenticated; orange when it uses at least one authenticated satellite, or is authenticated but only approximate; green when it is authenticated. Only then does the badge at the top right change to **AUTH FIX**.
  * The lights are hidden for the device location and for simulated data, which are never authenticated.
* **Signal bars (Android).** Each satellite has one bar per frequency (for example E1 and E5b). A lock in the first bar means that OSNMA authenticated the navigation data of that Galileo satellite.
* **The trust percentage is not this answer.** On Android, the OSNMA score goes from 75 to 100 % when the navigation data of at least one satellite is authenticated. A position also needs at least four authenticated satellites with good pseudoranges, so it can come later, or not at all.
* **Two positions.** *Position & Telemetry* and the map show the receiver's own position. The authenticated one is in the *OSNMA-Authenticated Position* card; the distance between both is shown with it.
* **Limit.** OSNMA protects the navigation data, not the pseudoranges.

### 🧭 Cockpit Tab (Mac; since 2026-12-20)
The iPad and iPhone have the layout of Android since 2026-12-24: see [`IPAD_IPHONE_GUIDE.md`](IPAD_IPHONE_GUIDE.md).
Android has another layout since 2.7.0, with *Home*, *Navigate*, *Signal*, *Security* and *Log*: see [`ANDROID_GUIDE.md`](ANDROID_GUIDE.md) §3. The maps and colours below are the same. Since 2.7.3 it has a speedometer instead of the speed and signal ring: the mean signal is in *Signal*. Since 2.7.4 the speedometer also shows the OSNMA state under the speed.

Called *Dashboard* before 2026-12-20. From top to bottom:
1. **Map** with the track coloured by trust (green authenticated, blue not authenticated, orange caution, purple simulated) and three buttons: **Maps** (map background, what works offline, saved GPX routes), **Record** (GPX route) and **Go to POI**. Areas already viewed stay in the map cache and may show without a connection; TRISAT does not download whole areas (the OpenStreetMap tile policy does not allow it, and Apple Maps does not offer it to apps).
2. **Speed and signal ring.** The outer arc is the ground speed on a scale that starts at 0–30 and steps up (30, 50, 100, 150, 200, 300, …) when the speed passes the top; it never steps down while the app runs. The inner arc has one segment per tracked satellite: green authenticated by OSNMA, blue used in the fix, grey tracked but not used. In the centre: OSNMA state, speed, altitude, satellites in the fix (and how many authenticated) and accuracy. Tap the ring to change the speed unit. In Mode 0 on Apple devices the predicted (TLE) satellites are not counted.
3. **Compass and horizon** from the phone sensors (not an attitude indicator).
4. **Tiles:** track, vertical speed, altitude source, vertical accuracy, pressure altitude and g-load where the phone has the sensors.

**Themes.** *Auto* follows the system, *Day*, *Dark*, and *Night* (red on black, to keep night vision). Change it in *Settings › Appearance* or with the theme button in the top bar (Android) or the header (Apple), which cycles through them. iPad and iPhone also have *Sun* (high contrast).

### 📱 Previous Dashboard content (Apple, Mode 0)
1. **Open Sky Satellite View (Skyplot):**
   * Displays satellites in polar coordinates (Azimuth $0^\circ - 360^\circ$, Elevation $0^\circ - 90^\circ$).
   * Interactive filter chips allow toggling individual constellations (Galileo, GPS, GLONASS, BeiDou) on or off.
   * **Adaptive Layout:** 1-column vertical on iPhone; 2-column side-by-side on iPad & macOS with 320pt large Skyplot!
2. **Constellation Signal Matrix:**
   * Grid summary showing visible satellite count and average signal power ($C/N_0$) across Galileo, GPS, GLONASS, and BeiDou networks.
3. **DOP Geometry Quality Card:**
   * HDOP, VDOP, PDOP and a quality label. With a receiver they are the values it sends (`GSA`, `GGA`); with the predicted sky they are computed from the satellites above 18° and the label starts with *PREDICTED*. "--" means that no source gives the value.
4. **Embedded Geospatial Mini Map:**
   * Live interactive MapKit view displaying current GPS/Galileo position pin marked `GNSS LIVE`.

---

### 📶 Signal Processing Tab

The **Signal Processing** tab provides a clean, desktop-fitted 2×2 view of all telemetric, RF, and navigation streams (all hardware/SDR configuration controls are centralized in the **Settings** tab):

1. **Top Differential & Telemetry Status Header:**
   * **Active Source & Constellation Filters:** Displays the active receiver source and interactive filter chips (`Galileo`, `GPS`, `GLONASS`, `BeiDou`).
   * **Fix Mode:** *Galileo E6 HAS PPP (SL1)*, *DGPS Differential (SXblue)*, *GPS Autonomous*, *RTK Fixed (Centimeter)*.
   * **Sats in Fix / HDOP:** Live satellite count and Horizontal Dilution of Precision.
   * **Correction Source:** Station / Service ID (e.g. `E6-HAS-MT1` or `0124`) and correction age in seconds.
   * **Pseudorange Error:** RMS pseudorange noise error and DIA Baarda $w$-test statistics.
2. **Open Sky Radar:**
   * Compact polar radar displaying 4-constellation satellite positions ($\bigcirc$) without flickering.
3. **Satellite Signal Strength C/N0 Bar Chart:**
   * Vertical SNR bars in dB-Hz color-coded green/yellow/red with constellation legend and PRN badges (`E02`, `G08`, `R05`, `B12`).
   * **Android:** **All** shows every satellite, Galileo first. Tap a constellation to see only its satellites, and a satellite to see its elevation, azimuth and carrier. Dual-frequency satellites have one bar per signal.
4. **ASCII NMEA Telemetry Stream:**
   * Full-width monospaced green terminal scrolling incoming `$GNGGA`, `$GPGGA`, `$GAGSV`, `$GPGST`, `$GALINAV`, and `$GALE6HAS` sentences.
5. **Galileo I/NAV & E6 HAS Subframes:**
   * Live cards showing demodulated 240-bit Galileo I/NAV v2.2 pages (`WT 1..6, 16, 17..20, 22, 44`), `CRC-24Q` parity status, and 40-bit OSNMA (`HKROOT` + `MACK`) fields.

---

### 🛡️ Threat Analysis Tab
1. **Attack Simulation Bar and overall result:**
   * The label at the top is the most serious result of the cards below. One-click buttons simulate an attack, always labelled *SIMULATED*:
     * **Nominal:** No simulated attack.
     * **Jamming:** Simulates broadband L1/E1/E6 noise floor injection (+18 dB AGC saturation), dropping $C/N_0$ by ~22 dB-Hz and degrading 3D fix geometry.
     * **Spoofing:** Simulates a coherent false-signal emitter with anomalously flat high $C/N_0$ (51–52 dB-Hz), spatial azimuth clustering, and $\pm 48.5\text{ m}$ `$GPGST` pseudorange residual divergence.
     * **Meaconing:** Simulates a delayed RF rebroadcast attack (+420 ns clock jump) with skyplot rotation and DGPS age lag.
     * **OSNMA Fail:** Simulates Galileo E1-B I/NAV navigation data manipulation with a forged 40-bit OSNMA MACK tag caught by HMAC-SHA-256 verification.
2. **Embedded Spatial Skyplot & C/N0 Spectrum Bar Chart:**
   * Displays the live polar **Skyplot** and **Satellite $C/N_0$ Bar Chart** side-by-side inside Threat Analysis so you can visually inspect the spatial and spectral impact of each simulated attack in real time.
3. **Diagnostic Security Cards** (six on iOS and Mac; Android and Windows/Linux have fewer, and none for HAS or EWSS). A card says *NOT CHECKED* when it has no data, never that all is well:
   * **Galileo OSNMA:** result of the verification on the device.
   * **Jamming & RF Interference:** mean $C/N_0$ of the receiver (*WEAK SIGNALS* below 25 dB-Hz, 24 on Android, which being indoors also causes) and the RTL-SDR monitor if connected.
   * **Spoofing:** failed OSNMA tags and the clock check. Signal levels, Doppler and satellite directions are not compared with the orbits.
   * **Meaconing / Replay Delay:** Galileo time against the clock of the device; delays under 5 s are not noticed.
   * **Galileo HAS** and **EWSS & Timing Service:** *NOT AVAILABLE*, the app does not decode them.

---

### ⚙️ Settings Tab
All hardware, telemetry, and constellation orbital controls are centralized in the **Settings** tab via three mutually exclusive operating modes:

1. **Operating Mode Selector:**
   * **`🛰️ Internal + TLE` (Mode 0):** Internal iPhone / Mac GPS (CoreLocation) coordinates combined with the sky predicted from CelesTrak element sets (SGP4). Signal Processing and Threat Analysis views enter a clean Standby mode.
   * **`📡 Bluetooth` (Mode 1):** Connects to the external physical **TRISAT ESP32 Hybrid Bridge** via BLE Nordic UART Service (`TRISAT-GNSS-BLE`) or MFi receivers. Automatically activates when Bluetooth connects and streams real-time `$GNGGA`, `$GAGSV`, `$GPGSV`, and paced `$GALINAV` subframes.
   * **`🌐 UDP` (Mode 2):** Connects to localhost/Wi-Fi UDP port `9090` or launches the internal Swift telemetry simulator (`Start Simulator`) with multi-frequency Galileo E1/E6 + GPS L1/L5 dynamic carrier streams.
2. **CelesTrak 4-Constellation TLE Orbits & Live Skyplot Preview:**
   * Predicted sky of Galileo, GPS, GLONASS and BeiDou, with constellation filter chips and a $\pm 12\text{h}$ time slider. It needs the CelesTrak element sets: press *Refresh TLEs* once with a connection. They are kept for the next runs, and the age of the orbits is shown (refresh them after two weeks). Without them the app says *NO TLE DATA* and draws no satellites.
   * It is a prediction, not reception: the C/N0 values ("est.") are estimated from the elevation. Spare GLONASS satellites without a slot are not drawn.
3. **Bluetooth GNSS Receivers & Hardware USB Serial Ports:**
   * Dedicated BLE scanner listing discovered devices with RSSI metrics and single-tap connection.
   * On macOS: Direct POSIX `/dev/cu.usbserial*` (CH340 ESP32 bridge) and `/dev/cu.usbmodem*` (u-blox CDC) port selectors.
4. **Session log replay (iPad, iPhone, Mac, since 2026-12-18).** *Settings > Session Log Replay* plays a TRISAT session log back through the live OSNMA verifier, the start lights and the authenticated position, at 1×, 4×, 16× or 60×, from a chosen start time. Pick a log saved on this device, or any TRISAT log (also from Windows or another iPad) with *Choose log file…*.
   * The log's own clock drives every time check, so tags and the TESLA chain are verified again with the public key on this device, as in the field. Without the public key nothing is authenticated.
   * Replayed: `[RX]` NMEA sentences, `[INAV]` Galileo pages and `[RAWX]` epochs. Not replayed: simulated pages (`[INAV-SIMULATED]`) and the results written in the log (they are computed again).
   * While it runs, a purple **REPLAY · NOT LIVE DATA** strip is shown above every tab with pause and stop, the badge reads **REPLAY · FIX** or **REPLAY · AUTH FIX**, live receivers, the UDP listener and the simulator are paused, and nothing is written to the session log (only two `[SYS] [REPLAY]` lines mark its start and end). Stop returns to live data with a fresh OSNMA session.

---

## 4. Hardware Receiver Setup & Deployment

### 1️⃣ SparkFun u-blox ZED-F9P + ESP32 Hybrid Bridge (SPI → Wi-Fi & BLE)
The recommended portable setup for iPhone/iPad field testing (LOLIN32 ESP32 wired to SparkFun GPS-RTK-SMA ZED-F9P with **`D_SEL` closed → SPI mode at 2 MHz**):

| Wire Color | ESP32 Pin | SparkFun ZED-F9P Pin | Signal |
| :--- | :--- | :--- | :--- |
| **Black** | `GND` | `GND` | Ground |
| **Red** | `3V` | `3V3` | 3.3 V power |
| **Green** | **`GPIO 33`** | `CS` | SPI Chip Select (active LOW) |
| **Orange** | **`GPIO 23`** | `RX / MOSI` | SPI Master Out → u-blox In |
| **White / Grey** | **`GPIO 19`** | `TX / MISO` | u-blox Out → SPI Master In |
| **Pink** | **`GPIO 18`** | `SCK` | SPI Clock (`2 MHz`, Mode 0) |

* **Firmware:** Located in `trisat_hw/esp32/esp32_hybrid_bridge/esp32_hybrid_bridge.ino`. On boot, it configures the ZED-F9P SPI port in RAM for 1 Hz NMEA (`GGA`, `GSA`, `GSV`, `RMC`, `GST`), `UBX-RXM-SFRBX`, and `UBX-RXM-RAWX`.
* **Flash with Arduino IDE:**
  1. Open `trisat_hw/esp32/esp32_hybrid_bridge/esp32_hybrid_bridge.ino` (compatible with Arduino-ESP32 `4.x` and `2.x`/`3.x`).
  2. Select **Tools → Board → esp32 → ESP32 Dev Module**.
  3. Select **Tools → Partition Scheme → `Huge APP (3MB No OTA/1MB SPIFFS)`** (required for Wi-Fi + BLE).
  4. Select **Tools → Upload Speed → `115200`** (recommended for CH340 boards) and port `COM*` (Windows) or `/dev/cu.usbserial-*` (macOS).
  5. Upload sketch and monitor at `115200 bps` to see live NMEA and 5-second `[STAT]` heartbeats.
* **Operation (Wi-Fi UDP — recommended for live OSNMA + authenticated Galileo position):**
  * Power the unit via USB (the ESP32 supplies 3.3 V to the ZED-F9P over the Red/Black leads).
  * Join the Wi-Fi network **`TRISAT-GNSS`** (password `trisat4ever`) from up to 4 concurrent Apple devices (iPhone/iPad/Mac).
  * In TRISAT, open **Settings** and select **🌐 UDP** (Mode 2, port `9090`). The app sends `TRISAT_PING` to register unicast delivery and receives unthrottled NMEA, `$GALINAV` (E1-B OSNMA), and `$PTRSRAWX` (Galileo pseudoranges).
* **Operation (BLE — lightweight NMEA + paced I/NAV):**
  * Open **Settings** $\to$ **Bluetooth**, tap **Scan BLE**, and select **`🛰️ TRISAT-GNSS-BLE`**. BLE filters NMEA and paces `$GALINAV` to 1 frame / 1200 ms (no `RAWX`).

### 2️⃣ Geneq SXblue USB Receiver (macOS)
Because Geneq SXblue USB receivers use a custom FTDI Product ID (`VID: 0x0403, PID: 0xb5a0`), macOS does not generate a standard `/dev/cu.usbserial` node.
1. Run the bridge launcher:
   ```bash
   sudo ./trisat_hw/sxblue/run_bridge.sh
   ```
2. Open TRISAT macOS (`open build/TRISAT.app` or Run from Xcode).
3. The app will ingest UDP telemetry on port `9090`.

### 3️⃣ Direct USB u-blox ZED-F9P Bridge (macOS)
For bench testing the ZED-F9P directly on a Mac via USB-C:
```bash
python3 trisat_hw/zed_f9p/f9p_bridge.py
```
This script configures the u-blox ZED-F9P for high-rate NMEA and binary `UBX-RXM-SFRBX` output, forwarding all packets to UDP `:9090`.

The macOS apps (`trisat_mac`, and the macOS target of `trisat_ios`) can also open the receiver directly: **Settings → Hardware USB / Serial Ports**, pick `/dev/cu.usbmodem…` and connect. Both then show the receiver firmware and a counter line `Galileo E1 SFRBX pages · CRC OK · OSNMA ≠ 0`, and the terminal shows one `[UBX-RXM-SFRBX] E.. E1-B WT .. CRC OK|FAIL OSNMA …` line per page. Only one program can hold the port at a time: close the bridge or other scripts first.

On macOS, the `trisat_ios` app does not touch Bluetooth until you press **Scan BLE** in Settings: no Bluetooth scan, no paired-device listing and no automatic Bluetooth connection before that. It only auto-connects to USB serial ports (`/dev/cu.usbmodem*`, `/dev/cu.usbserial*`). On iPhone and iPad, BLE scanning still starts automatically.

### 4️⃣ Checking a u-blox receiver without u-center (macOS / Linux / Windows)
u-center and u-center 2 run on Windows only. For day-to-day checks, use the read-only inspector:
```bash
python3 trisat_hw/zed_f9p/f9p_info.py --seconds 30
```
It reports the firmware (`UBX-MON-VER`), whether Galileo E1/E5b and `UBX-RXM-SFRBX` on USB are enabled (`UBX-CFG-VALGET`, RAM layer), satellites in view with C/N0, and Galileo I/NAV pages with their CRC-24Q result and whether the 40-bit OSNMA field is non-zero. It only sends polls and never changes the configuration. Indoors without Galileo in view, the last section reports no pages; that is expected.

**Firmware updates (ZED-F9P).** An update is optional for TRISAT: the app reads the raw I/NAV page bits from `UBX-RXM-SFRBX`, so the OSNMA field reaches TRISAT with old firmware too (for example HPG 1.13). HPG 1.50 and later add the receiver's own OSNMA check (keys must be enrolled) and lower the maximum navigation rate. Flashing needs u-blox's Windows tool u-center (v1); there is no supported macOS flasher. Procedure:

1. Read the module variant on the label (`ZED-F9P-01B`, `-02B`, `-04B`, `-15B`…) and the current firmware with `f9p_info.py`. HPG 1.5x supports the L1/L2 variants; the L1/L5 `-15B` uses a different firmware line. Download only the file the u-blox release note lists for your variant, from the ZED-F9P product page → *Documents and resources* (firmware `.bin` and its release note).
2. Use a Windows PC, or a Windows virtual machine on the Mac (Parallels, VMware Fusion or UTM) with the receiver's USB device passed through to the VM.
3. In u-center: connect to the receiver's COM port, save the current configuration (*Tools → Receiver Configuration*, save to a file) if you changed it.
4. *Tools → Firmware Update*: select the `.bin`, keep the default flash options (*Use chip erase*, *Enter safeboot before update*, *Send training sequence*), press *GO* and wait for "Firmware Update SUCCESS". Do not unplug the cable or let the computer sleep during the update.
   * **Windows CLI fallback (`ERROR: Version is null` or `WriteFile err=22`):** If the u-center GUI loses the COM port during Safeboot USB re-enumeration (`ERROR: Version is null`), or if `--usb-alt 1` triggers `WriteFile err=22` in Windows `usbser.sys`, close u-center and run `ubxfwupdate.exe` directly from the u-center installation directory (for example `C:\Program Files (x86)\u-blox\u-center_v25.03`) using the Windows device path `\\.\COMx`, training sequence disabled (`-t 0`), default USB mode (`--usb-alt 0`), and AutoBaud enabled (`-a 1`):
     ```bat
     ubxfwupdate.exe -p \\.\COM3 -b 9600:9600:115200 --no-fis 1 -s 1 -a 1 -t 0 -v 1 "C:\path\to\UBX_F9_100_HPG151_ZED_F9P.<hash>.bin"
     ```
     Replace `COM3` and the `.bin` path with your local port and downloaded firmware file.
5. Reconnect and run `python3 trisat_hw/zed_f9p/f9p_info.py --port COM3` (or without `--port` on macOS/Linux) to confirm the new `FWVER`. A firmware update can reset the configuration: TRISAT re-enables NMEA and `UBX-RXM-SFRBX` on USB in RAM when it connects (or via **Configure ZED-F9P** in `trisat_win`), and `f9p_factory_reset.py` restores the TRISAT defaults in BBR/Flash.

For configuration and monitoring on macOS without Windows, the open-source PyGPSClient (`pip install pygpsclient`) is a cross-platform alternative to u-center; it does not flash firmware.

---

## 5. How to Test OSNMA on a Physical Device

Step-by-step setup per platform: [Android](ANDROID_GUIDE.md), [iPad USB-C](USB_DRIVERKIT_IPADOS.md), [iPhone/iPad over Wi-Fi](IPAD_IPHONE_GUIDE.md), [Mac](MAC_GUIDE.md), [Windows](WINDOWS_GUIDE.md), [Linux](LINUX_GUIDE.md). This section is the detailed reference.

### Android Device (`trisat_android`):
1. Build and install the APK:
   ```bash
   ./gradlew assembleDebug
   ```
2. Open TRISAT outdoors under clear open sky and grant location permissions.
3. Go to **Signal** $\rightarrow$ **I/NAV** $\rightarrow$ **Galileo I/NAV & OSNMA Receiver Test**.
4. Wait 1–2 minutes and read the badge and counters (`Pages · CRC OK · OSNMA ≠ 0 · Unparsed`, payload size, satellites with OSNMA):
   * **`OSNMA BITS RECEIVED`** (green): CRC-valid Galileo pages with non-zero 40-bit OSNMA fields. The phone can feed OSNMA verification.
   * **`I/NAV OK · OSNMA ZERO`**: pages pass CRC-24Q but the OSNMA field is always zero. The chipset or firmware strips OSNMA bits.
   * **`I/NAV · CRC FAILING`**: pages arrive but none passes CRC-24Q. Check the payload size: Android documents **29 bytes (2 × 114 = 228 bits, sync & tail excluded, MSB first)** per Galileo I/NAV page.
   * **`NO I/NAV DETECTED`**: no `TYPE_GAL_I` pages. The phone does not expose navigation messages, or there is no sky view.

#### Android device compatibility

Whether a phone exposes navigation messages depends on its GNSS chipset and firmware, not on the Android version. Before testing, check the crowdsourced device database built with **GPSTest**:

* GPSTest app (open source): <https://github.com/barbeau/gpstest>
* GPSTest device database (column **Navigation messages**): <https://docs.google.com/spreadsheets/d/1jXtRCoEnnFNWj6_oFlVWflsf-b0jkfZpyhN-BXsv7uo/edit?gid=0#gid=0>

GPSTest can also be installed on the phone to confirm in the field that navigation messages arrive. A **SUPPORTED** entry only means that `GnssNavigationMessage` delivers pages. It does not guarantee that the 40-bit OSNMA field is filled in, which TRISAT's counters above verify.

Reference devices, from the GPSTest database (checked December 2026):

| Device | GNSS chipset (from database) | Navigation messages | Notes |
| :--- | :--- | :--- | :--- |
| Google Pixel 6 | Broadcom BCM4776 | SUPPORTED (most reports, Android 12–17) | Dual-frequency L1/E1 + L5/E5a |
| Google Pixel 10 | Samsung S.LSI K042 | SUPPORTED (most reports, Android 16–17) | Pixel 10a reports NOT_SUPPORTED |
| Samsung Galaxy S22 (Exynos, e.g. SM-S901B) | Samsung S.LSI K401 / K040 | SUPPORTED | European/international variant |
| Samsung Galaxy S22 (Snapdragon, e.g. SM-S901U) | Qualcomm SM_WAIPIO | NOT_SUPPORTED | US/Canada/China variant |

The database has individual reports with a different value for the same model. Treat it as a guide and confirm on your own device.

#### External u-blox receiver over USB-C (Android USB Host)

Phones whose chipset does not expose Galileo navigation messages (or strips the OSNMA field) can use an external u-blox receiver instead. TRISAT reads it directly through Android USB Host (OTG), without root or an extra app.

* **Supported:** u-blox receivers with a native USB port (USB CDC-ACM, vendor ID `0x1546`), such as the ZED-F9P and NEO-M8. Receivers behind FTDI, CH340 or CP210x USB-UART adapters (for example the Geneq SXblue) are not supported yet.
* **Cable:** USB-C to USB-C, or a USB-C OTG adapter for a USB-A cable. The phone powers the receiver and its active antenna.
* **Steps:**
  1. In **Settings**, select **External Receiver (USB / Wi-Fi)**.
  2. Plug in the receiver. Android asks whether to allow TRISAT to access it; accept. If it does not ask, tap **Connect USB receiver**.
  3. The **USB GNSS Receiver** card shows the device, its firmware (`UBX-MON-VER`) and counters for bytes, NMEA sentences, UBX messages and Galileo SFRBX pages.
  4. Satellites, C/N0 and the position come from the receiver's NMEA (`GGA`, `GSV`, `GSA`). Galileo E1-B pages (`UBX-RXM-SFRBX`) go through the same I/NAV diagnostics card and Assisted OSNMA bitwise cross-check as the phone's own pages.
* **Configuration sent on connect (RAM only, nothing saved to flash):** `UBX-CFG-VALSET` enabling NMEA GGA/RMC/GSA/GSV/GST, `UBX-RXM-SFRBX` and `UBX-RXM-RAWX` on USB, then the legacy `UBX-CFG-MSG` form for receivers that predate `CFG-VALSET` (M8). Unplugging the receiver restores its saved configuration.
* **Indoors:** the USB link, NMEA and counters can be checked without sky view. Galileo I/NAV pages and OSNMA need Galileo satellites in view.
* **Trust level:** with the public key loaded, TRISAT verifies OSNMA on the phone (see below). Without them, the strongest status is `BITWISE_VERIFIED` against an Assisted OSNMA server.

#### ESP32 bridge over Wi-Fi (Android)

The same external mode also listens to the ESP32 hybrid bridge on UDP port `9090`.

1. Power the ESP32 and the ZED-F9P. The receiver must already output NMEA and `UBX-RXM-SFRBX` on the UART wired to the ESP32: the bridge does not configure it (`trisat_hw/zed_f9p/f9p_factory_reset.py` erases the receiver configuration and sets this up).
2. On the phone, join the Wi-Fi network `TRISAT-GNSS` and choose to stay connected when Android warns that it has no internet.
3. In TRISAT **Settings**, select **External Receiver (USB / Wi-Fi)**. The **ESP32 Bridge over Wi-Fi** card shows the sender and the packet, NMEA and Galileo page counters. The ESP32 address is `192.168.4.1`.

* **Measurements:** builds from 2026-12-21 read the bridge's `$PTRSRAWX` sentences (the receiver's `UBX-RXM-RAWX` payload, Galileo only, checksum and length checked) and `RAW:` UBX frames from `f9p_bridge.py`, through the same path as USB, so the authenticated position works over Wi-Fi too. Not yet tried with the ESP32 (audit F22).
* **Several clients:** the bridge sends unicast to clients that sent `TRISAT_PING` in the last 15 s, for up to 4 of them, and broadcasts only while none is registered. TRISAT on Android, iPhone/iPad/Mac, Windows and Linux all register every few seconds, so they can share the bridge. A program that only listens (no `TRISAT_PING`) stops receiving as soon as a TRISAT app registers (audit F23).

* **Wi-Fi, not Bluetooth:** the bridge broadcasts every Galileo E1 I/NAV page over Wi-Fi, but limits its BLE link to one page per 1200 ms, so OSNMA over BLE is incomplete. TRISAT for Android has no BLE receiver client.
* **One source at a time:** Wi-Fi data is ignored while a USB receiver is streaming. TRISAT follows a single UDP sender until it has been silent for 5 seconds.
* **Not authenticated link:** UDP checksums detect transmission errors, not a forged sender.
* **Simulators:** `$GALINAV` sentences with the appended OSNMA field, as sent by the TRISAT simulators, are rejected in this mode. Simulated NMEA is not distinguishable, so check the sender address.

#### On-device OSNMA verification and authenticated position (Android)

1. In **Settings → Galileo OSNMA keys**, tap **Download from trisat.jreyes13.net** (the files are accepted only if they match the Merkle root built into the app), or **Select key files (XML)** and pick the Merkle Tree and Public Key files together. The keys stay on the phone until you tap **Forget keys**.
2. Use the phone's own receiver or an external one under open sky. The DSM-KROOT takes a few minutes to assemble. While keys are loaded, TRISAT keeps the screen on, except in simulation mode.
3. **Security → Events** lists the KROOT, TESLA key and tag events. **Security → OSNMA** shows the Galileo position.

| Source | OSNMA verification | Authenticated position |
| :--- | :--- | :--- |
| Phone's GNSS chip | Yes, if it exposes Galileo navigation messages | Yes, if it also reports raw Galileo measurements (noisier) |
| ZED-F9P over USB-C | Yes | Yes (`UBX-RXM-RAWX`) |
| ESP32 bridge over Wi-Fi | Yes | Builds from 2026-12-21: yes, from the bridge's `$PTRSRAWX` (not yet field-tested) |

* **What is protected:** OSNMA authenticates the navigation data (orbits, clocks, health). The pseudoranges are receiver measurements and are not cryptographically protected.
* **The phone's clock matters:** the TESLA check compares the signal with the phone's time. Keep automatic date and time on. A recording replayed late does not authenticate.
* **Session Log Replay** (Android 2.5.3, iPad/iPhone/Mac): plays a recorded session log back and verifies its Galileo pages and pseudoranges again with the local public key, on the log's clock. Everything replayed is marked **REPLAY · NOT LIVE DATA** and nothing replayed is written to the session log. On Android the replay runs beside the live session and starts as the recorded session did: warm when the log carries the signed DSM-KROOT of a warm start (`[OSNMA-DSM]` line, verified again with the local public key), otherwise cold; see `ANDROID_GUIDE.md` §6.
* **Receiver Configuration → Weakest signal for the authenticated position** (Android): a slider from 20 (default) to 35 dB-Hz on E1, red at 20, orange in between and green from the strong threshold. Strong signals (from 35 with an external receiver, or 30 with the phone's antenna) can give a green position. If they are not enough, weaker ones down to this limit are used as well; that position is orange, marked as approximate. In a difficult place it was usually 20 to 30 m off and at worst more than 500 m. A position with very poor geometry (PDOP above 20) is discarded.
* **Galileo only** and **Restart position (cold start)** (Android, u-blox on the USB-C port): the first makes the receiver track only Galileo, the second makes it forget its satellites and position and start again. They are not written to the receiver's permanent memory, so unplugging it restores its own configuration. They are not available through the ESP32, whose link is one-way.
* **Session logs:** every run is saved in the app's private storage and contains your position. **Settings → Session Logs** saves a copy for the website's Log Analyzer.
* **Dummy tags:** a satellite that is out of service can send tags that cover zeros instead of its data (COP = 0). TRISAT lists them as *Dummy tag*; they are neither an authentication nor an alarm.
* **Delayed tags (ADKD 12, slow MAC):** besides the normal tags (ADKD 0 and 4, checked 30 seconds later with the next TESLA key), some satellites send tags over the same orbit and clock data that can only be checked with the key disclosed 5.5 minutes later (330 s). By then an attacker who replays the real signal a few minutes late could already know the normal keys and forge the normal tags, but not these ones. *Threat Analysis → Live OSNMA Verification* lists them as `ADKD=12` and counts them as "delayed ADKD 12" in the tag line. They appear about 6 minutes after the first authenticated tag. A failed one is an alarm like any other failed tag. They do not make the position green sooner: the lights and the authenticated position still use the normal tags. All platforms (Android, iPad/iPhone/Mac and Windows/Linux) check them.
* **Status:** confirmed live on a Galaxy S22 with a ZED-F9P over USB-C (2026-12-15): 5 satellites, dual frequency, about 5 m from the receiver's own position horizontally. The S22's own chip delivers OSNMA data and raw measurements, but has not completed a DSM-KROOT yet.

### iOS / iPadOS / macOS (`trisat_ios`):
Use `trisat_ios/TRISAT.xcodeproj` for iPhone and iPad, and `trisat_mac/TRISAT.xcodeproj` for the Mac. See [MAC_GUIDE.md](MAC_GUIDE.md), [IPAD_IPHONE_GUIDE.md](IPAD_IPHONE_GUIDE.md) and [USB_DRIVERKIT_IPADOS.md](USB_DRIVERKIT_IPADOS.md).

---

## 6. Assisted OSNMA & Independent GST Clock

> **Switched off for now (2026-12-21):** the Assisted OSNMA server and client controls are hidden in every app
> (Android, iOS/macOS, Windows, Linux) and the apps never contact an Assisted OSNMA server. The independent GST clock
> and on-device OSNMA verification with the local public key files work as before. The description below is kept for
> when the feature is switched back on.

**Assisted OSNMA** is TRISAT's open-source, zero-database architecture for fast cold-start Galileo OSNMA authentication and **2-second bitwise anti-spoofing** across Windows, macOS, iOS, and Android.

### Architecture Overview
1. **Bit-Exact Galileo I/NAV Decoding (All Platforms):**
   * Extracts the 128-bit navigation word, validates **CRC-24Q** (`0x1864CFB`), isolates the **40-bit OSNMA field** (`8-bit HKROOT` + `32-bit MACK`), and decodes **Galileo System Time (`GST` — Week Number & TOW)** from Word Types `0`, `5`, and `6` (supporting u-blox `UBX-RXM-SFRBX`, the 228-bit / 29-byte Android `TYPE_GAL_I` layout, and full 240-bit nominal pages).
2. **Independent GST Clock Guard (Anti-Time-Spoofing):**
   * Synchronizes independent network UTC time via **SNTP (RFC 4330 UDP `:123`)** with HTTPS `Date` fallback (or from an Assisted OSNMA server's `/api/osnma/gst` endpoint) and converts it to GST.
   * Continuously monitors `Δt = GST_receiver − GST_network`. If `|Δt| > 5 s`, TRISAT raises a **Time-Spoofing / Meaconing Alert**; if `|Δt| > 30 s`, TESLA key acceptance is blocked per the Galileo OSNMA Receiver Guidelines.
3. **Live Subframe Reassembly & Public Key XML Verification (`trisat_win`):**
   * Reassembles 30-second OSNMA subframes (`15 × 2 s` pages → `120-bit HKROOT` + `480-bit MACK`), parses the `NMA Header` (`NMAS`, `CID`, `CPKS`), reassembles multi-block `DSM-KROOT` messages, and verifies **ECDSA P-256**, SHA-256 `P_DK` padding, TESLA chains, and HMAC-SHA-256 tags using official public GSC XML files (`MerkleTree.xml` and `PublicKey.xml`).
4. **Assisted OSNMA Reference Server & 2-Second Bitwise Cross-Check:**
   * A reference node (e.g. `trisat_win` connected to a stationary u-blox ZED-F9P) starts the built-in **Assisted OSNMA** HTTP JSON server on port `8095` from the **Threat Analysis** tab.
   * Remote clients on **Windows**, **macOS**, **iOS**, and **Android** enter the reference server URL (e.g. `http://<host-ip>:8095`) in the **Threat Analysis** tab and click **Connect**:
     * **Fast Bootstrap (`/api/osnma/assist`):** Downloads Merkle Root, Public Key, and verified `DSM-KROOT` immediately instead of waiting minutes for over-the-air DSM reassembly.
     * **2-Second Bitwise Anti-Spoofing (`/api/osnma/bitwise-check`):** Compares every received 40-bit OSNMA field `(SVID, GST)` bit-by-bit against the reference station's 60-second sliding window. Matching 40/40 bits reports `BITWISE VERIFIED (2s)`; even a single tampered or replayed bit triggers an immediate `BITWISE MISMATCH ALERT` and escalates the Threat Score.

### Assisted OSNMA REST API Reference (Default Port `:8095`)

| Method | Endpoint | Purpose |
| :--- | :--- | :--- |
| `GET` | `/api/osnma/status` | Service status, current GST, NMA header, active reference epochs |
| `GET` | `/api/osnma/gst` | Independent reference GST (`weekNumber`, `towSeconds`, `totalSeconds`, `utcIso`) |
| `GET` | `/api/osnma/assist` | Assisted OSNMA cryptographic bootstrap bundle (`merkleRootHex`, `publicKeyCompressedHex`, `dsmKrootHex`, `krootHex`, `alphaHex`) |
| `GET` | `/api/osnma/reference[?gst=<sec>]` | 40-bit OSNMA hex fields per Galileo satellite (`E01–E36`) for a 2-second GST epoch |
| `GET` | `/api/osnma/satellites` | Per-satellite OSNMA availability and authentication counters |
| `POST` | `/api/osnma/bitwise-check` | Submit `{ svid, gstSeconds, osnmaHex }` for instant 40-bit bitwise cross-check verdict |
| `POST` | `/api/osnma/ingest` | Push `{ svid, gstSeconds, osnmaHex }` from external reference receiver bridges |
