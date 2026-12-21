# iPad (M-series): ZED-F9P over USB-C and RTL-SDR interference monitor

This guide covers how TRISAT on an **M-series iPad** (M1, M2, M3, M4 and later) reaches a
**Galileo-only, OSNMA-authenticated position** with a u-blox ZED-F9P on USB-C. It also covers how an
RTL-SDR on the same iPad watches the E1/L1 band for interference.

> **Status (field tests on an iPad Air 11-inch M4, iPadOS 26):**
> - **Verified on hardware (2026-12-09):**
>   - driver approval and loading;
>   - stable USB-C link to a ZED-F9P;
>   - receiver configuration accepted;
>   - NMEA, UBX-RXM-SFRBX and UBX-RXM-RAWX received;
>   - **DSM-KROOT verified 5.5 min after start**, then TESLA keys, 386 tags and 17 ephemerides (9 Galileo SVs) authenticated live.
>   - No position that day: the antenna site was partly obstructed (most Galileo E1 signals were 25–33 dB-Hz against the 35 dB-Hz floor), so fewer than 4 authenticated satellites were strong enough.
> - **Galileo-only authenticated position reached (2026-12-11, log `20261211_161342_TRISAT.log`):**
>   - USB-C link with 0 read and write errors.
>   - DSM-KROOT verified at 15:31:43 UTC (PKID 2).
>   - **First authenticated fix 31 s later** with E02, E10, E11 and E25, at the normal 35 dB-Hz floor (weak-signal mode off).
>   - 75 fixes in 75 s: 49 with 4 SVs, 26 with 5 SVs (E32 added); 66 used E1+E5b iono-free; 25 passed the residual check (needs 5 SVs).
>   - Horizontal distance to the ZED-F9P's own (unauthenticated) fix: median 3.9 m, min 0.3 m, max 8.9 m. The iPad was static.
>   - OSNMA: 9 TESLA keys, 27 tags and 7 ephemerides authenticated, no failed tag. After 15:33:29 fewer than 4 authenticated SVs were above 35 dB-Hz, so the fix dropped.
>   - The first Galileo I/NAV page arrived 12 min after the receiver was connected, so the time to first fix was about 18 min from plug-in.
> - **Not tested:** the 30 dB-Hz weak-signal mode (§4) live; the RTL-SDR with RTLBridge on the iPad (only against a simulated rtl_tcp server).
> - **RTL-SDR alone or with the u-blox (2026-12-21):** the RTL-SDR settings no longer depend on the operating mode, and the RF card shows on the Threats standby screen. Builds for iPad and Mac; not yet tried with a real RTL-SDR.
> - For comparison, the Android S22 with the same receiver over USB (2026-12-17, log `20261217_202113_TRISAT.log`) gave 256 authenticated fixes with 4 to 6 SVs, median 2.5 m horizontal against the receiver.

## 1. What runs where

| Part | Where | What it does |
| :--- | :--- | :--- |
| `trisat_ios/TRISATUbloxDriver/` (DriverKit extension, embedded in `TRISAT.app/SystemExtensions`) | iPad kernel-side user space | Claims the CDC-ACM **data** interface of u-blox receivers (VID `0x1546`). It reads the bulk IN endpoint into a 256 KiB ring buffer and writes UBX commands to bulk OUT. It reads only while the app asks for data, and after a read error waits 10 ms, doubling up to 1 s, before the next read. |
| `IpadUsbGnssManager.swift` | TRISAT app | Opens the driver with IOKit and maps the ring read-only (polled at 20 Hz). It frames NMEA/UBX with `SerialStreamFramer` and enables UBX-RXM-SFRBX + UBX-RXM-RAWX on connection. |
| `OsnmaLiveVerifier.swift` | TRISAT app | Live OSNMA verification from SFRBX pages, against the local public key: DSM-KROOT (ECDSA P-256), TESLA chain, ADKD 0/4 tags and delayed ADKD 12 tags. |
| `GalileoAuthenticatedPvt.swift` | TRISAT app | Galileo-only position from **OSNMA-authenticated ephemerides** plus the RAWX pseudoranges. It uses E1+E5b iono-free, or E1 alone. |
| RTLBridge (third-party app, Apache-2.0, TestFlight) | iPad | USBDriverKit port of librtlsdr. It serves **rtl_tcp on 127.0.0.1:1234** and keeps running in the background. |
| `RtlSdrInterferenceMonitor.swift` | TRISAT app | rtl_tcp client tuned to 1575.42 MHz with a fixed gain (AGC off). It reports wideband power rise, narrowband peaks and ADC clipping against a learned baseline. |

The RTL-SDR does **not** contribute to the position: it is an independent RF watchdog. The dB values it
reports are relative and uncalibrated, and its thresholds are heuristics.

## 2. Hardware

- iPad with an M-series chip, on iPadOS 26 or later. RTLBridge needs iPadOS 26; the TRISAT driver itself needs iPadOS 17 or later.
- **Powered USB-C hub.** The ZED-F9P and the RTL-SDR (with bias tee on) together can exceed what the iPad port supplies.
- **Active GNSS antenna** for the ZED-F9P (L1/E1 + L2/E5b).
- To give the RTL-SDR the same antenna, use a **GNSS splitter with DC pass on one port only**, and power the antenna from that port, normally the ZED-F9P's. Keep the TRISAT *Bias tee* switch **off** in that case. A separate L1 antenna for the RTL-SDR also works; turn the bias tee on if that antenna is active.
- An RTL-SDR with an R820T/R820T2/R828D tuner. RTLBridge verifies R820T2. The RTL-SDR Blog V4 is listed but unverified there.

## 3. Build and install (Xcode, development signing)

The driver uses Apple's **development** DriverKit entitlements. They need a **paid Apple Developer Program
membership**: a free *Personal Team* cannot sign them (Xcode reports "Personal development teams … do not
support the DriverKit … capabilities"). With a paid membership no request to Apple is needed:
- **Driver extension:** `com.apple.developer.driverkit` and `com.apple.developer.driverkit.transport.usb` with `idVendor = "*"`, plus `com.apple.developer.driverkit.allow-any-userclient-access`.
- **App (iPadOS only):** `com.apple.developer.driverkit.communicates-with-drivers` (`TRISAT/TRISAT-iOS.entitlements`).

These builds run only on your own devices installed from Xcode. App Store / TestFlight distribution would
need Apple to grant the USB transport entitlement for VID `0x1546` (request it at
developer.apple.com/system-extensions). The request was submitted on 2026-12-19 (ID `98BRG9AG33`, waiting for Apple); details in [`APPLE_DRIVERKIT_REQUEST.md`](APPLE_DRIVERKIT_REQUEST.md).

1. Open `trisat_ios/TRISAT.xcodeproj`, select the **TRISAT** scheme and your iPad, and run.
   - With automatic signing, Xcode registers the `com.jreyes13.TRISAT.UbloxDriver` App ID with the DriverKit capabilities on the first build.
   - If signing fails, open *Signing & Capabilities* for both targets (**TRISAT** and **TRISATUbloxDriver**) and let Xcode fix the profiles.
2. Plug the ZED-F9P into the iPad (through the hub).
3. On the iPad, open **Settings › Apps › TRISAT › Drivers** (or **Settings › General › Drivers**, which lists every installed driver) and turn the TRISAT driver on. This is needed once. The per-app *Drivers* entry exists only because TRISAT ships a `Settings.bundle`.
4. In TRISAT open **Settings** and select the **Bluetooth/External** mode: the USB card is at the top of that panel. The *u-blox Receiver on USB-C (DriverKit)* card turns **CONNECTED**, and TRISAT switches to Mode 1 on that first connection. It also sends `CFG-MSG` for UBX-RXM-SFRBX and UBX-RXM-RAWX and polls `MON-VER`.

The driver has two matching personalities:
- `idVendor 5446 / idProduct 425 (0x01A9) / configuration 1 / interface 1`: the ZED-F9P CDC data interface.
- Any CDC data interface (`bInterfaceClass 10 / subclass 0`); the driver declines non-u-blox devices in `Start`.

## 4. Reaching the authenticated position

1. **Public key:** in *Settings › OSNMA Trust Anchors*, use *Download from trisat.jreyes13.net*, or select the Public Key and Merkle Tree XML from the GSC. Nothing is authenticated without them.
2. **Antenna with open sky.** OSNMA needs continuous E1-B pages:
   - The DSM-KROOT is spread over several subframes, so the first verified KROOT can take from a few minutes up to about 10 minutes.
   - After that, TESLA keys and ADKD 0 tags authenticate each satellite's ephemeris.
3. **Partly obstructed sky:** turn on *Settings › OSNMA Trust Anchors › Accept weaker signals (30 dB-Hz)*. The authenticated position then uses E1 signals down to 30 dB-Hz instead of 35. It is less accurate, because weak signals are often reflected, but the navigation data stays OSNMA-authenticated. The threshold in use is shown on the position card and written to the log.
4. **Optional:** use *Galileo Only* in the USB card (`UBX-CFG-GNSS`) to give all receiver channels to Galileo. The TRISAT position uses only Galileo either way.
5. **Watch the progress:** the *OSNMA-Authenticated Position (Galileo)* card on the **Dashboard** turns green (*AUTHENTICATED NAV DATA*) with the fix. In *Threat Analysis*:
   - *Live OSNMA Verification*: KROOT, TESLA keys, tags, authenticated SVs.
   - *Galileo-Only Authenticated Position*.
   - At least **4 authenticated Galileo satellites with RAWX pseudoranges** are needed. 5 or more add a residual consistency check.
6. **The session log** (Files app › On My iPad › TRISAT › Logs) records:
   - `INAV`, `OSNMA`, `RAWX` and `AUTH-PVT` lines, including the `FIRST authenticated Galileo fix of the session`;
   - `[RF]` lines from the interference monitor.

   The web Log Analyzer reads these logs.

## 5. RTL-SDR interference monitor

1. Install RTLBridge (TestFlight), plug in the RTL-SDR, allow its driver in Settings › Apps › RTLBridge › Drivers (or Settings › General › Drivers), and turn on its **rtl_tcp server** (port 1234).
2. In TRISAT, open *Settings* › *RTL-SDR Interference Monitor*. Since 2026-12-21 the card is there in every
   operating mode, so the RTL-SDR can be plugged in **alone** (no u-blox, no hub) or next to the ZED-F9P through a
   powered hub:
   - host `127.0.0.1`, port `1234`, gain 40 dB;
   - Bias tee as explained in §2;
   - press **Connect**.
3. Keep the band clean for the first **20 s**: TRISAT learns the baseline then. Use *Re-learn baseline* after moving the antenna or changing the gain.
4. Levels (heuristics):

   | Level | Wideband rise | Narrowband excess | Clipping |
   | :--- | :--- | :--- | :--- |
   | ELEVATED | ≥ 3 dB | ≥ 6 dB | ≥ 0.5 % |
   | INTERFERENCE | ≥ 6 dB | ≥ 12 dB | ≥ 2 % |

   INTERFERENCE also raises the *Jamming & RF Interference* threat card.

   With the RTL-SDR alone there is no GNSS telemetry, so *Threats* keeps its standby screen and shows the RF card
   on it. The RF card never changes the position or the OSNMA status.

The same monitor works on a Mac or PC: run `rtl_tcp -a 0.0.0.0` there and enter that host.

## 6. Troubleshooting and diagnostics

| Symptom | Cause / what to check |
| :--- | :--- |
| Xcode: "Personal development teams … do not support the DriverKit … capabilities" | A free Apple ID team. Join the paid Apple Developer Program; the Team ID stays the same, and `xcodebuild -allowProvisioningUpdates` then creates the DriverKit profiles. |
| No *Drivers* entry in Settings | TRISAT must ship `TRISAT/Settings.bundle` (it does since 2026-12-09); the toggle is in *Settings › Apps › TRISAT › Drivers*. |
| USB card flips CONNECTED / NOT CONNECTED every few seconds | The driver process is crashing. Fetch crash logs with `xcrun devicectl device copy from --device <UDID> --domain-type systemCrashLogs --source / --destination <dir>` and look for `TRISATUbloxDriver-*.ips`. This was the 2026-12-09 `WriteBytes` SIGBUS: OUT buffers must be created `kIOMemoryDirectionInOut`. |
| Connected, but no data | Read the `[USB] driver: …` log line. It shows whether the driver is reading or paused, bytes, read count/errors, last read/write IOReturn, line-state result, interface and endpoint addresses, and the last user-client selector. They come from the diagnostic fields of `TrisatUbloxRingHeader`. |
| `OSNMA-STATUS … Load the EUSPA XML files` | No trust anchors on the device: use *Download from trisat.jreyes13.net*, or select the two XML files (Files › On My iPad › TRISAT › EUSPA). |
| KROOT and tags verified, but `[AUTH-PVT] NO FIX … weak, below 35 dB-Hz` | Signal quality, not OSNMA. Improve the antenna view of the sky, or use the 30 dB-Hz mode. |
| `TagFailed … from E18` | Seen on every E18 tag on 2026-12-09, while all other satellites verified. E18's OSNMA field does not verify (it is likely not in OSNMA service). TRISAT correctly rejects it. Open item: show this less alarmingly than "possible tampering". |

Reading the session log from the Mac while TRISAT runs:
```bash
xcrun devicectl device copy from --device <UDID> --domain-type appDataContainer --domain-identifier com.jreyes13.TRISAT --source Documents/Logs/<file>.log --destination session.log
```
Run one copy at a time: concurrent `devicectl` copies of the same file return empty files and can leave the device's file service unresponsive for minutes. For long sessions, prefer *Files › On My iPad › TRISAT › Logs* on the iPad.

## 7. Known limitations

- iPadOS suspends TRISAT in the background, so keep it in the foreground during a session. In the background TRISAT asks the driver to stop reading the receiver (since 2026-12-18, driver build 2); data from the pause is lost, and on return TRISAT starts again from fresh data. The receiver itself stays powered from the iPad: unplug it when it is not in use. RTLBridge stays alive in the background by itself.
- iPhone has no USBDriverKit: use the ESP32 BLE/Wi-Fi bridge or the Mac/PC `f9p_bridge.py` over Wi-Fi.
- The ZED-F9P PID `0x01A9` comes from u-blox's USB ID; if your unit reports another PID, the generic CDC personality still matches it.
- Development signing only: builds run on devices registered to the team, installed from Xcode. App Store or TestFlight distribution needs Apple to grant the USB transport entitlement for VID `0x1546`.
- Sustained throughput is verified only up to the ~30 min field test (6.5 MB, no read errors).
