# Agent handoff log

Shared log between Claude Code, Google Antigravity and the maintainer. Rules: see [`AGENTS.md`](../../AGENTS.md#3-working-together-claude-code--antigravity).

## Active claims

<!-- One line per claim: - YYYY-MM-DD · <agent> · <files or module> · <purpose> -->

## Handoff entries

### 2026-12-16 · Google Antigravity (Gemini) · ESP32 hybrid bridge SPI transport, Galileo RAWX (`$PTRSRAWX`), unicast UDP & live flash
- **Changed:**
  - `trisat_hw/esp32/esp32_hybrid_bridge/esp32_hybrid_bridge.ino`:
    - Switched receiver link from UART2 to **hardware SPI @ 2 MHz** matching the photo-verified physical wiring (`LOLIN32 ESP32` ↔ `SparkFun GPS-RTK-SMA ZED-F9P` with `D_SEL` closed): `SCK=GPIO18` (pink), `MISO=GPIO19` (white/grey ← `TX/MISO`), `MOSI=GPIO23` (orange → `RX/MOSI`), `CS=GPIO33` (green ← `CS`), `3V3` (red), `GND` (black). Idle `0xFF` bytes are skipped only outside UBX frames so `0xFF` inside binary UBX payloads/checksums is preserved; SPI is drained in 64-byte bursts so `CS` is never held LOW during Wi-Fi/BLE/Serial I/O.
    - Added ZED-F9P SPI RAM initialization (`UBX-CFG-VALSET` for `CFG-SPIINPROT-UBX`, `CFG-SPIOUTPROT-UBX/NMEA`, `CFG-MSGOUT-UBX_RXM_SFRBX_SPI`, `CFG-MSGOUT-UBX_RXM_RAWX_SPI` + 3-byte `UBX-CFG-MSG` for GGA/GSA/GSV/RMC/GST/SFRBX/RAWX at 1 Hz) and a 5 s `[STAT]` serial diagnostic heartbeat.
    - Added `UBX-RXM-RAWX` (`0x02 0x15`) decoding and Galileo-only (`gnssId == 2`) forwarding as `$PTRSRAWX,<hex>*CS\n` over Wi-Fi UDP (matching Windows `UbxRawxParser.BuildGalileoRelaySentence` and iOS `UbxRawxParser.parseRelaySentence`), capped at 22 measurements (11 dual-frequency SVs, <= 1454 B per UDP datagram to avoid IP fragmentation).
    - Expanded `ubxPayload` from 256 B to `3072` B (with `UBX_SKIP_PAYLOAD` sync-safe draining) so full multi-GNSS `RAWX` frames are never truncated.
    - Added `TRISAT_PING` UDP client registration (up to 4 unicast clients with 15 s timeout, falling back to `192.168.4.255` broadcast when 0 clients are registered) to match `GnssTelemetryBridge.swift` and avoid iOS broadcast drops / duplicate packets.
    - Added Arduino-ESP32 4.x BLE compatibility (`BLEStream` NUS when `ESP_ARDUINO_VERSION_MAJOR >= 4`, keeping `BLEDevice`/`BLEServer` for 2.x/3.x) and preserved Galileo I/NAV Word Type 0 in `$GALINAV`.
  - `trisat_hw/esp32/esp32_sniffer/esp32_sniffer.ino`: updated to the photo-verified SPI pinout (`SCK=18, MISO=19, MOSI=23, CS=33`) with an active `UBX-MON-VER` SPI poll and continuous SPI stream monitor.
  - Documentation & UI pinout alignment across the repo: `trisat_hw/README.md`, `trisat_hw/docs/zed_f9p/ZED-F9P_Interface_Guide.md`, `README.md`, `CLAUDE.md`, `docs/USER_MANUAL.md`, `docs/IPAD_IPHONE_GUIDE.md`, `docs/MULTIPLATFORM_USB_ARCHITECTURE.md`, `trisat_web/src/components/HardwareAndKeys.tsx`, and `trisat_sdr/ui/web_pages.py` now all document the verified 6-wire SPI pinout (`Black=GND, Red=3V3, Green=CS/GPIO33, Orange=MOSI/GPIO23, White/Grey=MISO/GPIO19, Pink=SCK/GPIO18`), `Huge APP` + `115200` CH340 flashing settings, Galileo `$PTRSRAWX` over ESP32 Wi-Fi UDP, and `TRISAT_PING` unicast registration.
- **Verified:**
  - `esp32_hybrid_bridge.ino` compiled cleanly with `arduino-cli` (`esp32:esp32:esp32:PartitionScheme=huge_app`, `esp32:esp32@4.0.0`): 1,748,233 B flash (55%), 71,464 B RAM (21%), 0 warnings.
  - `esp32_sniffer.ino` compiled cleanly with `arduino-cli` (`esp32:esp32:esp32`, `esp32:esp32@4.0.0`): 297,069 B flash (22%), 23,304 B RAM (7%), 0 warnings.
  - Flashed `esp32_hybrid_bridge.ino` onto physical ESP32-D0WDQ6 (CH340 on `COM4`, 115200 baud) with verified flash hashes.
  - Live SPI hardware verification on `COM4` (ESP32 powering ZED-F9P `FWVER=HPG 1.51` indoors): clean 1 Hz NMEA (`$GNRMC`, `$GNGGA`, `$GNGSA`, `$GPGSV`, `$GLGSV`, `$GAGSV`, `$GBGSV`, `$GNGST`) and checksum-valid binary UBX frames (`[STAT] SPI rx=7970 B | NMEA=210 UBX=23`), `TRISAT-GNSS` Wi-Fi AP + `TRISAT-GNSS-BLE` active.
  - Also configured ZED-F9P `UART1` and `UART2` permanently in Flash (`UBX-CFG-VALSET` 24/24 verified via `COM3`) at 115200 bps with NMEA + SFRBX + RAWX for any future UART use.
  - `python -m unittest discover -s trisat_sdr/tests -v`: 17/17 passed.
  - `cd trisat_web && npm run build` (`tsc && vite build`): passed cleanly (0 errors).
- **Not verified:**
  - Outdoors live sky test with Galileo satellites in view (to observe `[GALILEO I/NAV]` + `[GALILEO RAWX]` over SPI and end-to-end OSNMA + authenticated Galileo position on the iPhone via Wi-Fi `TRISAT-GNSS`).
  - `trisat_web/dist` was not deployed to `trisat.jreyes13.net` (only local build verified).
- **Follow-ups:**
  - Connect iPhone/iPad to Wi-Fi `TRISAT-GNSS` (mode 🌐 UDP :9090) and verify `[UDP] Registered unicast client`, `$GALINAV`, `$PTRSRAWX`, live OSNMA verification, and Galileo authenticated position outdoors.
  - Optional: extend ESP32 SoftAP UDP delivery to iterate DHCP client IPs (so Windows/Linux passive listeners work concurrently alongside iPhone/iPad `TRISAT_PING` clients) and add UDP `:9090` mode to `trisat_android`.

### 2026-12-15 (night) · Claude Code · Android: clean launcher icon and start lights for the authenticated position
- **Changed:**
  - `android`: `ic_launcher_background.xml` was the Android Studio template grid (white lines over the icon); now it is the plain brand colour.
  - `android`: new `AuthenticationLights.kt` and a row of five start lights in the Signal Monitor (`AuthenticationLightsRow.kt`) (all red: no signal or no keys; one orange per authenticated satellite; all green: authenticated position), with the DSM-KROOT percentage (`OsnmaLiveSummary.krootPercent`) and a timer. At the maintainer's request Android no longer has the strip under the top bar (`PositionTrustBanner.kt` removed): the badge at the top right says FIX (neutral), AUTH FIX (green) or OSNMA FAILED (red). The lights show progress only; `PositionTrust` still decides, and its rule and texts did not change.
  - `android`: Signal Monitor order is now receiver position, OSNMA, then the radio signal. The list of satellite channels is a vertical C/N0 bar chart (`SignalStrengthCard.kt`): all satellites, or one constellation, with the iPad thresholds. The band spectrum no longer shows invented C/N0 values for a band without satellites.
  - `android`: the start-up screen uses the icon background colour (`brand_background`) instead of white.
- **Verified:** `testDebugUnitTest` (4 new tests) and `assembleDebug`. All the light states seen on the Pixel 9 emulator with temporary fake data, since removed.
- **Not verified:** the lights with a live signal on a phone.
- **Set aside by the maintainer (Android first):** `dotnet test` for Windows and Linux; the new build on the iPad; iPad battery in standby; outdoor test with the ZED-F9P on the S22. The start lights are Android only for now.

### 2026-12-15 (evening) · Claude Code · All platforms: dummy tags, page-level KROOT, "is my position authenticated?" strip, iPad power use
- **Changed:**
  - `ios`, `win` (`Trisat.Core`, so `linux` too): tags with COP = 0 are verified over zeros, as on Android (event `TagDummy`). An out-of-service satellite such as E18 no longer raises a false `TAMPER DETECTED`.
  - `android`, `ios`, `win`: the DSM-KROOT is collected byte by byte from every CRC-valid page whose subframe also has the DSM_ID/BID page, instead of only from complete subframes. The ECDSA signature still decides.
  - All platforms: an always-visible strip that says whether the position is authenticated right now, and if not, why. One rule and the same texts in `PositionTrust.kt`, `PositionTrust.swift` and `PositionTrust.cs`: green needs an authenticated fix at most 10 s old, consistent ranges and PDOP up to 10. Change the three files together.
  - `android`: Threat Analysis said "Cryptographic OSNMA verified" whenever there was no threat, even without OSNMA; corrected. The OSNMA sub-score is labelled as navigation data, not position. The FIX badge is neutral: green is kept for the authenticated position.
  - `linux`: reads `UBX-RXM-RAWX` from the serial port and computes the authenticated position, like Windows.
  - `ios`: in the background the app stops location, timers, the Bluetooth scan, the UDP listener and the RTL-SDR stream; a connected Bluetooth receiver keeps working. Wi-Fi discovery pings (every 2.5 s) now run only in UDP mode. The iOS Simulator build works again.
- **Verified:** Android `testDebugUnitTest` and `assembleDebug`. iOS, iOS Simulator and macOS builds. The Swift verifier, run on the Mac with the real S22 session: 47 tags authenticated, 0 failed, 3 E18 dummy tags; with one page of every subframe dropped, the KROOT still verifies. iPad simulator: the UDP socket closes in the background and reopens in the foreground. The strip was seen only in its grey state (iPad simulator, Android emulator).
- **Not verified:** **no .NET code was compiled or tested** (no .NET SDK on this Mac): run `dotnet test` for `TrisatWin.sln` and `TrisatLinux.sln` first. The green, amber and red strip on a device; battery use on a real iPad; COP = 0 on a live signal.
- **No measured gain:** on the three S22 logs the page-level KROOT verifies at the same second as before, and the internal-chip log still has no KROOT.
- **Follow-ups:** `TRISATUbloxDriver.cpp` re-arms the bulk read at once after most errors and keeps reading while the app is closed; check it on the iPad, with the receiver plugged in, as a possible battery drain. `trisat_mac/` (the old copy) did not get these changes.

### 2026-12-15 (later) · Claude Code · Android: EUSPA keys, on-device OSNMA and authenticated position (port of the iPad work)
- **Changed:**
  - `android`: new `data/gnss/osnma/`: EUSPA XML loading, storage and mirror download (pinned Merkle root), `OsnmaLiveVerifier`, `GalileoPvtSolver`, `SessionLog`, and `LiveOsnmaSession`, which `LocationGnssManager` feeds. Beyond the iPad: `PhoneRawxBuilder` makes pseudoranges from the phone's own chip.
  - `android`: new `ui/components/OsnmaCards.kt` (trust anchors, weak-signal switch, session logs, authenticated position, events). It replaces switches that did nothing and System Information rows that were not true.
  - `android`: `OsnmaStatus.VERIFIED` is now reachable, only from the on-device verifier. A tag failure or a reference mismatch gives `FAILED`. The screen stays on while keys are loaded, except in simulation.
  - `android`: the ZED-F9P is now also asked for `UBX-RXM-RAWX` over USB.
  - `AGENTS.md` rule 4, `README.md`, `USER_MANUAL.md` §5 and `WEBSITE_GUIDE.md` §5.
  - `android`: tags with COP = 0 are verified over zeros, as OSNMA SIS ICD v1.1 §4.2.1.2 and §6.7 require (new event `TagDummy`). **`trisat_ios` and `trisat_win` ignore COP**, so an out-of-service satellite such as E18 raises a false `TAMPER DETECTED` there. This is the likely cause of the E18 failures in the iPad field test.
  - `android`: the authenticated position is marked WEAK GEOMETRY when PDOP is above 10.
- **Verified live (Galaxy S22 + ZED-F9P over USB-C, by the maintainer):** KROOT verified; 64 and 61 tags authenticated in two sessions; first fix 15:17:13 UTC. Best: 5 SVs, E1+E5b, PDOP 3.2, 4.6-4.9 m horizontal and about 12-13 m vertical from the receiver's own position. With PDOP 47 the fix was 72 m off horizontally. `UBX-RXM-RAWX` arrives over USB, so the configuration works. The 4 failed tags were all E18 dummy tags (COP = 0, health status 01); that session is now a test fixture.
- **Verified live (S22 internal chip):** 691 CRC-valid I/NAV pages with OSNMA from 8 satellites and 842 measurement epochs in 13 minutes. No KROOT: few subframes were complete (all 15 pages), and in most usable subframes the HKROOT carried a DSM-PKR (DSM_ID 12), not the DSM-KROOT.
- **Verified:** `testDebugUnitTest` (52 tests) and `assembleDebug`. The Windows test capture gives the same result as on the iPad: KROOT verified, 23 tags authenticated, 0 failed, 5 ephemerides. Solver checked with synthetic ranges. On a Galaxy S22 (SM-S901B, Android 16): installs, downloads and verifies PKID 2 from the mirror, keeps the keys after a restart, and writes the session log.
- **Not verified:** an authenticated position with the phone's own chip; the dummy-tag fix on a live signal; a real ESP32; file import and log export on a device. It is not known whether `CFG-VALSET` (`0x209102A7`) or the legacy `CFG-MSG` enabled RAWX.
- **Follow-ups:** (COP = 0 port and DSM-KROOT from incomplete subframes: done, see the entry above.) The website still describes the published APK: update its Android texts only with a new APK. As on the iPad, a failed tag keeps `TAMPER_DETECTED` for the rest of the session.

### 2026-12-15 · Claude Code · Android: ESP32 over Wi-Fi, first-launch GNSS fix, honest UI; Apple driver request draft
- **Changed:**
  - `android`: new `data/gnss/net/` (`UdpGnssReceiver`, `GalinavSentence`, `UdpSourceLock`): external mode also receives the ESP32 bridge on UDP `:9090`. USB has priority. `$GALINAV` sentences with extra fields (simulators, Windows relay) are rejected.
  - `android`: the phone's GNSS callbacks are now registered after the location permission is granted on first launch (previously only after an app restart).
  - `android`: the BLE sensor pod asks for the Bluetooth permissions, reports failures, and advertises its name in the scan response (name + UUID exceeded 31 bytes).
  - `android`: removed fabricated values: hard-coded San Francisco "authenticated" coordinates, per-constellation positions and accuracies, fixed Galileo PRNs shown as I/NAV active, and the permanent "LOCKED" badge.
  - `docs`: `APPLE_DRIVERKIT_REQUEST.md` (draft, not submitted), `USER_MANUAL.md` §5, pointer in `USB_DRIVERKIT_IPADOS.md`.
- **Verified:** `testDebugUnitTest` (35 tests, 4 new in `UdpGnssTest`), `assembleDebug`, `bundleRelease`. On the Pixel 9 emulator: GNSS registrations go from 0 to 4 after the first grant; ESP32-format UDP packets reach the UI; the BLE pod asks for permission and advertises.
- **Not verified:** no physical phone, ZED-F9P or ESP32 was used. Real I/NAV pages over Wi-Fi and USB, and Wi-Fi broadcast reception on a Samsung, are untested.
- **Follow-ups:** test on a Galaxy S22 (internal, USB-C, Wi-Fi); Play readiness (`applicationId` is still `com.example.myapplication`, target API 36, upload key, privacy policy); OSNMA cryptography on Android; submit the Apple request.

### 2026-12-12 · Google Antigravity (Gemini) · Web LogAnalyzer charts & iPadOS EUSPA key status UI (`trisat_web`, `trisat_ios`)
- **Changed:**
  - `trisat_web/src/components/logAnalysis.ts`: extended `LogAnalysis` with `ggaPoints`, `authFixPoints`, `timelineSeries` (1-second resolution up to 3600s, adaptive above: `galGsvInView`, `galGsvStrong` ≥ 35 dB-Hz, `galAuthSvs`, `allSatsUsed`, `maxGalCn0`, `osnmaState`), `durations` (`totalMs`, `ggaFixMs`, `osnmaLiveMs`, `authPvtFixMs`), and `skyComparison.expectedSvs` (with `observed` and `authenticated` flags).
  - `trisat_web/src/components/LogCharts.tsx`, `LogAnalyzer.tsx`: added:
    - `SessionTimelineChart`: interactive SVG time-series with top OSNMA state bar, satellite/C/N0 curves, hover tooltip, preset time windows (`Full`, `10 min`, `5 min`, `2 min`, `1 min`), and a horizontal X-axis range slider (`Scroll X`) to pan through time.
    - `TrajectoryPlot`: 2D local-meter scatter/track plot comparing `$GNGGA` receiver track against `AUTH-PVT` fixes (`E1+E5b` vs `E1`), with scale bar and `Zoom on AUTH-PVT` toggle.
    - `LogSkyplot`: polar skyplot showing SGP4 expected satellites vs tracked vs OSNMA-authenticated (Galileo-first with all-constellations toggle).
    - `Authenticated Galileo Fix` card now displays `OSNMA live` and `AUTH-PVT` effective durations.
  - `trisat_ios/TRISAT/OsnmaLiveViews.swift`:
    - `OsnmaTrustAnchorsCard`: added a prominent `KEYS LOADED · PKID <id>` / `KEYS MISSING` badge, a highlighted status box confirming keys are active and persisted across launches, and downgraded the download button to bordered `"Re-download / update from trisat.jreyes13.net"` when keys are already loaded.
    - `AuthenticatedPositionCard`: added a green `"EUSPA keys loaded (PKID <id>, Merkle verified)"` indicator line on the Dashboard.
- **Verified:**
  - `cd trisat_web && npm run build` (`tsc && vite build`) succeeded with 0 errors.
  - `xcodebuild -project trisat_ios/TRISAT.xcodeproj -scheme TRISAT -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO build` succeeded (`** BUILD SUCCEEDED **`).
  - Deployed `trisat_web/dist/` to `trisat.jreyes13.net` via `deploy-gemini` (without `--delete`, with `index.html.bak-20261212` backup).
  - Verified HTTP `200` on `https://trisat.jreyes13.net/` (serving `index-DIKJx17B.js`) and `/downloads/euspa/manifest.json`.
- **Not verified:**
  - Interactive browser rendering of the new `LogAnalyzer` charts on a live browser session.
  - Live iPadOS device run (only generic iOS build verified).
- **Follow-ups:**
  - Maintainer to commit/push local changes when ready (per `AGENTS.md` §3.6).

### 2026-12-11 · Google Antigravity (Gemini) · Web Home landing tab, enhanced Log Analyzer, Hardware & Keys + deploy (`trisat_web`)
- **Changed:**
  - `trisat_web/src/components/LandingHome.tsx`, `Navbar.tsx`, `App.tsx`: integrated the landing page as the default `home` tab inside the React SPA (instead of the separate `portada/` static page), with prominent CTAs for **Upload & Analyze Session Log**, **Launch Mission Planner**, **Downloads (APK · WIN · EUSPA)**, and **Hardware & Keys**, plus Triad Architecture & OSNMA Trust Model cards.
  - `trisat_web/src/core/orbitMath.ts`: extracted `calculateSatellitesAtTime` to compute SGP4 satellite visibility at an exact UTC `Date` (reused by `calculateSatellitesForEpoch`).
  - `trisat_web/src/components/logAnalysis.ts`: added `firstGga`, NMEA `GSV` parsing per constellation (ordered **Galileo first**, then GPS, BeiDou, GLONASS), `osnmaBySv` per-SV counts (`inavPages`, `tagsOk`, `tagsFail`, `ephOk`, `maxCn0`), and `skyComparison` comparing observed PRNs against the SGP4 Mission Planner sky (10° elevation mask) at the session's position and midpoint time.
  - `trisat_web/src/components/LogAnalyzer.tsx`: added the **Session Story** summary cards (app start/duration, first GGA fix, first OSNMA-authenticated Galileo fix, observed constellations with Galileo first), **Constellations & Mission Planner Sky Comparison** (showing expected vs observed and missing/obstructed satellites with Az/El), and the **Galileo Per-Satellite OSNMA Status** table.
  - `trisat_web/src/components/Downloads.tsx`, `HardwareAndKeys.tsx`: removed direct public download buttons for the EUSPA XML files from the web UI and directed human visitors to the official GSC portal (`https://www.gsc-europa.eu/galileo/services/galileo-open-service-navigation-message-authentication-osnma/galileo-osnma-idd`), while keeping `/downloads/euspa/manifest.json` + XMLs on the server for in-app fetching (`EuspaKeyDownloader.swift`).
  - `trisat_web/src/components/Navbar.tsx`, `LandingHome.tsx`, `DocumentationHub.tsx`, `App.tsx`, `index.css`: simplified the top header (logo, **Docs & HW**, **Downloads**, **Dark/Light** toggle, `jreyes13.net`), fixed `trisat_logo.png` aspect ratio (`w-auto object-contain`), removed duplicate hero buttons, clearly labelled **Live Cockpit** and **Anti-Spoofing Lab** as simulated demos, and added `DocumentationHub` covering OSNMA cryptography, Galileo PVT solver, hardware compatibility, and links to all `docs/*.md` manuals on GitHub.
- **Verified:**
  - `cd trisat_web && npm run build` (`tsc && vite build`) passes cleanly (0 errors; `dist/downloads/euspa/` verified present).
  - Deployed `trisat_web/dist/` to `trisat.jreyes13.net` via `deploy-gemini` (without `--delete`, with `index.html.bak-20261211` backup).
  - Verified HTTP `200` on `/`, `/downloads/euspa/manifest.json`, `/downloads/euspa/OSNMA_PublicKey_20251210100000_newPKID_2.xml`, and `/downloads/trisat-latest.apk`.
- **Not verified:**
  - Live browser test on a real multi-constellation session log.
- **Follow-ups:**
  - Maintainer to commit/push local changes when ready (per `AGENTS.md` §3.6).


### 2026-12-09 (night) · Google Antigravity (Gemini) · Hardware & OSNMA Keys pages on trisat_web, trisat_sdr and docs
- **Changed:**
  - `trisat_web/src/components/HardwareAndKeys.tsx`, `Navbar.tsx`, `App.tsx`: added the **Hardware & Keys** tab (`hardware` in `ActiveTab`) covering macOS, Windows, GNU/Linux, Android (HAL + USB-C OTG + GPSTest links, `BITWISE_VERIFIED`), iPad M-series (`USBDriverKit` `.dext`), iPhone (no generic USB serial), **Septentrio mosaic-H** Dev Kit, **u-blox ZED-F9P** + ESP32/Arduino bridge, BLE bandwidth/pacing limitations (`1 frame / 1200 ms`, no `RAWX` over BLE), pending hardware (**Raspberry Pi 4 + Uputronics ZED-F9P HAT Rev 1.3**, **RTL-SDR Blog V4**, **ADALM-Pluto**, **HackRF One + PortaPack H2M**, and completing RF accessories), plus the public **Galileo OSNMA Keys & EUSPA** guide linked to the **Downloads** tab.
  - `trisat_sdr/ui/web_pages.py`, `trisat_sdr/ui/web_dashboard.py`: added `/hardware` and `/osnma-keys` routes with matching header navigation.
  - `docs/OSNMA_KEYS_GUIDE.md`, `docs/MULTIPLATFORM_USB_ARCHITECTURE.md`, `README.md`: documented public EUSPA OSNMA key files (`PublicKey` & `MerkleTree` XML) and updated the hardware roadmap.
- **Verified:**
  - Static code inspection of `HardwareAndKeys.tsx`, `Navbar.tsx`, `App.tsx`, `web_pages.py`, and `web_dashboard.py`.
- **Not verified:**
  - `cd trisat_web && npm run build` and `python -m unittest discover -s trisat_sdr/tests -v` were **not** run because `run_command` in this session is bound to a non-existent CWD (`/Users/jreyes13/Documents/GitHub/TRISAT`).
  - **Not deployed** to `trisat.jreyes13.net` yet for the same reason.
- **Follow-ups:**
  - Run `cd /Users/jreyes13/GitHub/TRISAT/trisat_web && npm run build` and deploy `dist/` via `deploy-gemini` (without `--delete`, per `docs/WEBSITE_GUIDE.md` §4).

### 2026-12-09 (evening) · Claude Code · iPad field test, weak-signal mode, website deploy — handover to Gemini for the web
- **Changed:**
  - `ios`: optional **30 dB-Hz weak-signal mode** for the Galileo-only authenticated position (`GalileoPvtSolver.weakSignalMinCnoDbHz`, `GnssViewModel.acceptWeakSignals` persisted in `UserDefaults` as `authPvtAcceptWeakSignals`, toggle in *Settings › OSNMA Trust Anchors*). Off by default (35 dB-Hz). The threshold appears on the position card, in NO FIX reasons and in the first-fix log line. Windows `Trisat.Core` still uses a fixed 35 dB-Hz.
  - `ios`: the Files app now shows *On My iPad › TRISAT* (Logs, EUSPA). Xcode silently drops `INFOPLIST_KEY_UIFileSharingEnabled`, so the key comes from the partial `trisat_ios/TRISAT/Info.plist` (`INFOPLIST_FILE`, merged with the generated plist).
  - `web`: rebuilt and **deployed** to trisat.jreyes13.net with `deploy-claude`. The EUSPA mirror `/downloads/euspa/` is live (all files 200 and byte-identical to the repo). The previous index is kept as `index.html.bak-20261209`. Nothing was deleted on the server.
  - `docs`: new `docs/WEBSITE_GUIDE.md` (site structure, EUSPA mirror, build, per-agent deploy, rollback, open items). `USB_DRIVERKIT_IPADOS.md` now has the field-test status, the paid-account requirement, the weak-signal mode and a troubleshooting table.
- **Verified:**
  - iPad Air M4 live, ZED-F9P on USB-C, antenna outdoors:
    - link stable for about 30 min (6.5 MB, 0 read errors);
    - DSM-KROOT verified 5.5 min after start (ECDSA P-256, PKID 2);
    - 48 TESLA keys, 386 tags and 17 ephemerides from 9 SVs authenticated.
  - iOS-device and macOS builds pass after every change.
  - Website endpoints return 200.
- **Not verified:**
  - **No live authenticated position yet**: the site was partly obstructed (Galileo E1 mostly 25–33 dB-Hz).
  - The 30 dB-Hz mode was installed but not run live.
  - The RTL-SDR with RTLBridge on the iPad.
  - No Android or Windows tests were run; those modules were not touched.
- **Findings / open items:**
  1. **E18:** all 59 failed tags of the session came from E18 (its own tags, ADKD 0 and 4), while every other satellite verified. E18 is most likely not in OSNMA service. TRISAT rejects it correctly but labels it "possible tampering", which also triggers web log-analyzer alerts. Proposal: classify repeated failures confined to one SV whose other data is consistent as "SV not in OSNMA service", without the tampering wording. Needs a decision across Windows, iOS and the web analyzer.
  2. **Website (Gemini):** see `docs/WEBSITE_GUIDE.md` §7: `release-info.json` missing (404), the Downloads page lacks the iPad USB-C path, and `portada/` is undecided. Deploy with the `deploy-gemini` alias, never `--delete`.
  3. The ESP32 bridge still cannot forward UBX-RXM-RAWX, so there is no authenticated position over BLE.
  4. iOS OSNMA badge colours (Windows `OsnmaBadgePalette`) are still pending.
  5. Next iPad field test: a clear sky, or the 30 dB-Hz mode; look for `[AUTH-PVT] FIRST authenticated Galileo fix` in the log.
- **Local commits not pushed:** the maintainer pushes.

### 2026-12-09 · Claude Code · First hardware run on the iPad Air M4 (ZED-F9P over USB-C)
- **Changed:**
  - Driver: the bulk OUT buffer is now created `kIOMemoryDirectionInOut`. With `kIOMemoryDirectionOut` the dext's mapping is read-only, so the `memcpy` in `WriteBytes` crashed (SIGBUS) on every UBX command, and the receiver link cycled every 4 s.
  - Driver: diagnostic fields (last read/write status, line-state status, endpoints, last user-client selector) in the former reserved bytes of the ring header; the app logs them as `[USB] driver: ...`.
  - App: `Settings.bundle` added, so iPadOS shows *Settings › Apps › TRISAT › Drivers* (the driver toggle was not listed anywhere without it).
  - App: Bluetooth no longer starts or scans on launch or on mode change on iOS; it starts only with *Scan BLE*, as on macOS. Mode 1 is labelled "Bluetooth/External".
- **Verified on hardware (iPad Air 11-inch M4):**
  - signing with the paid team;
  - the driver toggle and driver loading;
  - a stable driver PID;
  - receiver configuration accepted;
  - NMEA and UBX-RXM-RAWX received over USB-C;
  - macOS build still passes.
- **Not verified:**
  - an OSNMA-authenticated fix: the antenna was indoors with no Galileo C/N0;
  - the RTL-SDR with RTLBridge.

### 2026-12-09 · Claude Code · iPad M-series: ZED-F9P over USB-C (DriverKit) and RTL-SDR interference monitor
- **Changed:**
  - New DriverKit extension `trisat_ios/TRISATUbloxDriver/` (target `TRISATUbloxDriver`, embedded in `TRISAT.app/SystemExtensions`, iOS only via platform filter):
    - claims the CDC-ACM data interface of u-blox receivers (VID `0x1546`; ZED-F9P PID `0x01A9` personality plus a generic CDC-data personality that declines other vendors);
    - reads bulk IN into a 256 KiB ring shared read-only with the app; writes UBX commands to bulk OUT through `IOUserClient`;
    - uses development entitlements (`transport.usb` with `idVendor "*"`, `allow-any-userclient-access`); the app has `communicates-with-drivers` (`TRISAT/TRISAT-iOS.entitlements`, iphoneos only).
  - New `IpadUsbGnssManager.swift` (IOKit via `TRISAT-Bridging-Header.h`, `-framework IOKit` on iphoneos): polls the ring, frames NMEA/UBX, enables SFRBX + RAWX on connection, and feeds Mode 1 like the macOS serial port (`MainTabView`, Settings card with Galileo-only / multi-GNSS buttons).
  - `SerialStreamFramer` moved out of `MacSerialPortManager.swift` into the shared `SerialStreamFramer.swift`, with `UbxMessages` (frame builder, MON-VER summary, SFRBX/RAWX enable commands).
  - New `RtlSdrInterferenceMonitor.swift` + `RfInterferenceViews.swift`:
    - rtl_tcp client (RTLBridge on the iPad, or any `rtl_tcp` server);
    - tunes to 1575.42 MHz with fixed gain and AGC off;
    - learns a 20 s baseline, then reports wideband power rise, narrowband peak-to-median excess and ADC clipping (heuristic ELEVATED / INTERFERENCE thresholds);
    - shows a card in Threat Analysis, raises the jamming card, writes `[RF]` SYS lines to the session log.
  - `docs/USB_DRIVERKIT_IPADOS.md` rewritten as the iPad setup guide (hardware, signing, first-run driver approval, convergence steps, RF monitor); `CLAUDE.md` / `README.md` updated.
- **Verified:**
  - `xcodebuild` of the `TRISAT` scheme for iOS device (dext embedded), iOS Simulator and macOS: no compiler warnings.
  - Replay harness (Swift files compiled outside Xcode):
    - the real `zedf9p_e1b_sfrbx_live.csv` with the EUSPA keys gives authenticated ephemerides for E03/E05/E13/E23/E27;
    - synthetic pseudoranges for the capture site, encoded as a real UBX-RXM-RAWX frame and decoded with `UbxFrameDecoder` / `UbxRawxParser`, give a Galileo-only authenticated fix with 0.000 m error (4 SVs, E1+E5b iono-free).
  - RF monitor against a simulated rtl_tcp server:
    - sends the expected rtl_tcp commands;
    - CW tone detected as +20 dB narrowband;
    - an +8 dB wideband noise step measured as +8.2 dB;
    - checked in the iPad Pro 11-inch simulator, where the card, the jamming card and the `[RF]` log lines all appeared.
- **Not verified:**
  - nothing on a physical iPad: driver matching, first-run approval, `SET_CONTROL_LINE_STATE`, throughput, signing of the dext App ID;
  - no live sky test of OSNMA convergence through USB;
  - RTLBridge interoperability (only a simulated rtl_tcp server).
- **Follow-ups:**
  - First hardware run on the iPad Air M4: check `Settings › General › Drivers`, the USB card counters and the `FIRST authenticated Galileo fix` log line.
  - ESP32 bridge still cannot forward UBX-RXM-RAWX.
  - iOS OSNMA badge colours (Windows `OsnmaBadgePalette`) are still pending.
  - Upload of `trisat_web/dist` is still pending.

### 2026-12-08 · Claude Code · iPad port of the Windows OSNMA / authenticated-position session work
- **Changed:**
  - `trisat_ios/TRISAT/GnssTelemetryBridge.swift` + `GalileoAuthenticatedPvt.swift` (`UbxFrameDecoder`, `UbxGalileoSfrbx`): UDP datagrams `RAW:<UBX frame>` from `f9p_bridge.py` were silently dropped on iOS/iPadOS. They are now checksum-checked and decoded in UDP mode: UBX-RXM-SFRBX (Galileo E1-B / E5b-I) goes to live OSNMA, UBX-RXM-RAWX to the OSNMA-authenticated position.
  - `trisat_hw/zed_f9p/f9p_bridge.py`: also enables UBX-RXM-RAWX on USB, so the iPad (and Mac) get pseudoranges over Wi-Fi; test updated.
  - New `trisat_ios/TRISAT/SessionLogWriter.swift`: per-session log in the Windows `SessionLogWriter.cs` format (`RX`, `INAV`, `RAWX`, `OSNMA`, `OSNMA-STATUS`, `AUTH-PVT`, `SYS`; same status names as `ThreatAnalyzer`), so the web Log Analyzer reads iPad sessions. Files go to `Documents/Logs` (iOS/iPadOS, visible in the Files app: `UIFileSharingEnabled` + `LSSupportsOpeningDocumentsInPlace` added to the generated Info.plist) or `Documents/TRISAT/Logs` (macOS).
  - `GnssViewModel.swift`: writes the log; live OSNMA now uses the page arrival time (`msg.timestamp`) instead of `Date()`.
- **Verified:**
  - The Swift `OsnmaLiveVerifier` (compiled with `swiftc` outside Xcode) replayed `zedf9p_e1b_sfrbx_live.csv` with the EUSPA fixtures: KROOT verified, 8 TESLA keys, 23 tags authenticated / 0 failed, ephemerides of E03, E05, E13, E23, E27 authenticated, the same as the Windows tests; without keys it stays unverified.
  - `xcodebuild` of `trisat_ios` for the iOS Simulator and macOS: no compiler warnings.
  - iPad Pro 11-inch simulator: in UDP mode, 60 `RAW:` SFRBX frames sent to `:9090` appear as `[INAV] ... CRC OK` lines plus `OSNMA-STATUS` transitions in the session log.
  - `python3 -m unittest discover -s trisat_hw/zed_f9p/tests` passes.
- **Not verified:** a live ZED-F9P over Wi-Fi to a real iPad; a RAWX epoch end to end on iOS (no RAWX capture fixture); `trisat_mac` (not touched).
- **Follow-ups:**
  - The ESP32 bridge cannot forward UBX-RXM-RAWX, so there is no authenticated position over BLE / the ESP32 Wi-Fi AP.
  - The OSNMA badge on iOS does not yet use the Windows colour palette (`OsnmaBadgePalette`).

### 2026-12-08 · Claude Code · Web downloads, session log analyzer, iOS EUSPA download button
- **Changed:**
  - `trisat_web`:
    - The Downloads tab now offers the Android APK, a portable self-contained Windows x64 ZIP and a mirror of the EUSPA OSNMA XML files (`public/downloads/euspa/`, with `manifest.json`).
    - Sizes and SHA-256 of the binaries come from `public/downloads/release-info.json`. `trisat_web/scripts/stage-downloads.ps1` builds the APK and the Windows ZIP, copies them and writes that file. Binaries and `release-info.json` are gitignored; the EUSPA XMLs are tracked.
    - Without `release-info.json` the page falls back to the old `TRISAT-v2.5-debug.apk` and its known hash.
    - New Log Analyzer tab (`LogAnalyzer.tsx`, `logAnalysis.ts`). It reads a Windows/Linux session log in the browser (streamed, never uploaded) and shows:
      - a verdict;
      - a timeline: first sentence, first E1-B page, KROOT, first TESLA key, first tag, first ephemeris, first authenticated fix;
      - OSNMA event counts and authenticated SVs;
      - I/NAV and receiver statistics;
      - AUTH-PVT spread and offset statistics;
      - OSNMA-STATUS changes and alerts.
  - iOS:
    - New `EuspaKeyDownloader.swift` and a "Download from trisat.jreyes13.net" button in the trust-anchor card.
    - Downloaded files are accepted only if the key verifies as a Merkle leaf and the root equals the pinned root `832E15ED…F04E`.
    - Fixed mojibake (`Â·`, `â€¦`) in `EuspaTrustAnchors.swift` strings.
  - Android `versionCode` 4 / `versionName` 2.5.1. Windows footer and about text say v2.5.
- **Verified:**
  - `npm run build` passes.
  - The log parser was run in Node on a synthetic log covering every category.
  - `dotnet test trisat_win/TrisatWin.sln`: 42 pass.
  - The Windows self-contained publish and ZIP were built (73.3 MB).
  - The pinned root matches the root in the EUSPA Merkle XML.
- **Not verified:**
  - Android build: Gradle needs the SDK licences accepted for `build-tools;36.0.0` and `platforms;android-37.0`, which only the maintainer may do, so no new APK was built and the Android tests did not run.
  - No Swift compiler: the iOS button has not been compiled.
  - The analyzer has not been run on a real multi-hour log.
  - Nothing has been uploaded to the server.
- **Follow-ups:**
  - Accept the SDK licences, run `stage-downloads.ps1`, `npm run build`, then upload `dist/`.
  - An Inno Setup installer instead of the ZIP (Inno Setup is not installed).
  - The iOS app does not write a session log, so the analyzer only covers Windows/Linux logs.
  - When EUSPA renews the Merkle tree, update `pinnedMerkleRootHex` and the mirror files together.

### 2026-12-08 · Claude Code · iOS/macOS: live OSNMA verification and authenticated position in Swift
- **Changed:**
  - New `trisat_ios/TRISAT/OsnmaLiveVerifier.swift`: port of the Windows `OsnmaLiveVerifier` (page timing from in-band time words, subframe assembly, DSM-KROOT ECDSA P-256 + P_DK with CryptoKit, TESLA chain, ADKD=0/4 tags, events, authenticated ephemerides).
  - New `EuspaTrustAnchors.swift`: EUSPA Merkle/Public Key XML loader (Merkle leaf check, PEM/SEC1/DER keys), copies kept in Application Support and reloaded at start.
  - New `GalileoAuthenticatedPvt.swift`: RAWX parser, I/NAV ephemeris decoder, `GalileoPvtSolver` and `Geodesy` ports.
  - New `OsnmaLiveViews.swift`: Settings card to pick the XML files, Dashboard authenticated-position card, Threat Analysis live event card. The OSNMA threat card shows "AUTHENTICATED (LIVE)" or "OSNMA TAG FAILURE" from the on-device verifier.
  - `GnssViewModel` feeds E1-B pages to the verifier and RAWX epochs to the solver; GGA gives the receiver reference (ellipsoidal height).
  - `MacSerialPortManager` enables and decodes UBX-RXM-RAWX. UDP clients get RAWX as `$PTRSRAWX,<hex>` from the Windows relay.
  - Windows: `UbxRawxParser.BuildGalileoRelaySentence` and the relay of `$PTRSRAWX` when "Relay COM Stream to Wi-Fi UDP :9090" is ticked.
- **Verified:** `dotnet test trisat_win/TrisatWin.sln`: 42 Core tests pass (2 new RAWX relay tests).
- **Not verified:** no Swift compiler on the Windows machine; the Swift code has not been compiled or run. Needs an Xcode build, then a live run on Mac USB and over the Windows relay, comparing against the Windows session log.
- **Follow-ups:**
  - Swift unit tests replaying the capture in `OsnmaLiveCaptureTests.cs` (same vectors).
  - ESP32 cannot forward RAWX (256-byte UBX buffer); the authenticated position over the ESP32 AP needs a firmware change.
  - `trisat_mac/` is a separate copy of the sources and did not get these changes.

### 2026-12-08 · Claude Code · iOS/iPadOS: build guide and Wi-Fi I/NAV fixes
- **Changed:**
  - New `docs/IPAD_IPHONE_GUIDE.md`: Xcode build and install on iPad/iPhone, Wi-Fi sources (ESP32 AP, Windows relay, `f9p_bridge.py`), when internet is needed, direct USB on Mac, and the DriverKit route for M-series iPads.
  - `esp32_hybrid_bridge.ino`: the `$GALINAV` word type is now read from bits 29..24 of SFRBX word 0 (it read bits 7..2), and only E1 pages (sigId 0/1) are forwarded, because the sentence has no band field and E5b pages were labelled E1-B.
  - iOS `GnssViewModel.handleInavMessage`: when a page passes CRC, its parsed word type replaces the one written in the sentence (`GalileoINavMessage.submessageId` is now `var`).
  - iOS UDP status text no longer says it listens on 127.0.0.1 only.
- **Verified:** nothing on Apple hardware or an ESP32; these were edited on Windows. No .NET code changed.
- **Not verified:** Xcode build, firmware compile and flash, a live Wi-Fi run on iPhone.
- **Follow-ups:**
  - Port `OsnmaLiveVerifier` and `GalileoPvtSolver` to Swift (CryptoKit P-256 + HMAC-SHA256) so iOS can authenticate.
  - `f9p_bridge.py` sends UBX as binary `RAW:` datagrams that iOS does not decode; it could also emit `$GALINAV` lines.
  - DriverKit extension for M-series iPads is still only documented.

### 2026-12-08 · Claude Code · Windows: Galileo position from OSNMA-authenticated navigation data
- **Changed:**
  - `UbxRawxParser` (new) decodes UBX-RXM-RAWX, and the ZED-F9P init sequence now enables it.
  - `GalileoEphemerisDecoder` (new) decodes I/NAV words 1..5: ephemeris, clock, BGD and health.
  - `OsnmaLiveVerifier` keeps, per SV, the ephemeris decoded from exactly the words an authenticated ADKD=0 tag covered (`GetAuthenticatedEphemerides()`, event `EphemerisAuthenticated`).
  - `GalileoPvtSolver` (new) computes a Galileo-only weighted least-squares fix from those ephemerides only:
    - E1+E5b iono-free combination with at least 4 dual-frequency SVs, otherwise E1 with BGD and no iono model;
    - troposphere model and Sagnac correction;
    - C/N0 ≥ 35 dB-Hz and receiver pseudorange sigma ≤ 2 m;
    - chi-square fault detection and exclusion when 2 or more SVs are redundant.
  - New model `GnssPvtModels.cs`. `GnssPosition` now carries the GGA geoid separation.
  - Dashboard: new "OSNMA-authenticated position (Galileo)" panel, green when consistent and amber when the residual check fails. The session log gets `[RAWX]` (raw frames) and `[AUTH-PVT]` lines (first fix, every fix, no-fix reasons).
  - UI and logs state that OSNMA authenticates the navigation data, not the pseudoranges.
- **Verified:**
  - 40 Core tests pass, including:
    - plausible authenticated ephemerides from the real capture;
    - a synthetic-range test that recovers a known position exactly;
    - unauthenticated or weak SVs are never used.
  - Linux: 9 tests pass.
  - Live on `COM3`: the first authenticated fix came 1 s after the KROOT, 216 s after connecting. Replaying the session log through the verifier and solver gives a median of 9 m (max 18 m) horizontal against the receiver's own SBAS fix, using 4 SVs.
  - Before the C/N0 and sigma filters, weak reflected SVs (E04, E21 at 27-30 dB-Hz) biased the fix by 50-120 m.
- **Not verified:**
  - Only 4-5 authenticated SVs were in view on an obstructed terrace (average C/N0 about 20 dB-Hz), so fault exclusion has not been exercised with real redundancy.
  - No open-sky accuracy figure yet.
- **Follow-ups:**
  - Use GPS/other constellations only as an unauthenticated cross-check, never in the authenticated fix.
  - Linux has no RAWX/PVT wiring.
  - ADKD=4 (GST-UTC/GGTO) is not used.

### 2026-12-08 · Claude Code · Windows: per-session log file and OSNMA status colours
- **Changed:**
  - New `trisat_win/Trisat.Core/Services/SessionLogWriter.cs`. Every TRISAT run writes `Documents\TRISAT\Logs\YYYYMMDD_HHMMSS_TRISAT.log`: the file name uses local start time, and each line is `UTC timestamp [CATEGORY] message`. Categories:
    - `RX`: every received line, even while the terminal view is paused.
    - `INAV`: every I/NAV page with its full hex payload (`INAV-SIMULATED` for simulated pages).
    - `OSNMA`: verifier events.
    - `OSNMA-STATUS`: each change of the OSNMA status, with details.
    - `SYS`: system log lines.
  - `OsnmaLiveVerifier` queues `OsnmaLiveEvent`s, collected with `DrainEvents()` (bounded at 10 000). The events are:
    - DSM-KROOT verified or rejected; a rejection is logged once per distinct message;
    - TESLA key verified or rejected;
    - each tag: authenticated, failed, inconclusive, or HMAC-consistent/inconsistent without a verified KROOT (explicitly labelled NOT authenticated).

    Each event names the SV, ADKD, tag index and subframe GST. New types `OsnmaLiveEventKind` and `OsnmaLiveEvent` are in `OsnmaModels.cs`.
  - The OSNMA badge and the status-bar text are now coloured by state (`Trisat.Win/ViewModels/OsnmaBadgePalette.cs`):
    - green: authenticated;
    - blue: bitwise only;
    - amber: unverified;
    - red: tamper or simulated tamper;
    - grey: no data.
- **Verified:**
  - `dotnet test trisat_win/TrisatWin.sln`: 36 passed. The real-capture test checks that event counts match the summary counters. `dotnet test trisat_linux/TrisatLinux.sln`: 9 passed.
  - Live run on `COM3`: the EUSPA keys auto-loaded at startup, which also confirms the previous entry. KROOT `0A2DFD4F…` was verified at 08:29 UTC. The status changed to AUTHENTICATED (LIVE), logged with SVs E19, E23, E28 and E31. The badge showed green.
  - The log grew by about 1 MB per 4 minutes.
- **Not verified:** the UTF-8 BOM change in `SessionLogWriter` was made after the live run (tests pass).
- **Follow-ups:**
  - Logs are not rotated or deleted (about 14 MB/hour), and `Documents` is OneDrive-synced on the maintainer's PC.
  - The Linux app has neither the session log nor the badge colours.
  - The per-page "CRC OK · UNVERIFIED" badge is unchanged. Pages are not individually authenticated; tags authenticate data of the following subframe.

### 2026-12-08 · Claude Code · Windows: first live OSNMA authentication; remember EUSPA key files
- **Changed:**
  - New `trisat_win/Trisat.Core/Services/EuspaKeyPathStore.cs`. It saves the MerkleTree/PublicKey XML paths of the last successful load to `%LOCALAPPDATA%\TRISAT\euspa_keys.json`. Only the paths are stored: the key material is always re-read and re-verified from the local XML files.
  - `trisat_win/Trisat.Win/ViewModels/MainViewModel.cs` saves the paths after a successful "Load EUSPA XML Keys". It reloads them at startup when the files still exist; if they don't, it logs a message. Tests are in `EuspaKeyPathStoreTests.cs`.
- **Verified:**
  - **First live authenticated OSNMA on Windows.** Setup: ZED-F9P on `COM3` outdoors, real EUSPA PKID 2 key. Result: `AUTHENTICATED (LIVE)` with 65 tags and 19 TESLA keys verified and 0 failures. SVs E10, E11, E19, E21, E23, E27 and E28 were authenticated; NMA status was OPERATIONAL. Before the keys were loaded, 141/141 tags were HMAC-consistent (unauthenticated).
  - `dotnet test trisat_win/TrisatWin.sln`: 34 passed. `dotnet test trisat_linux/TrisatLinux.sln`: 9 passed. `Trisat.Win` builds with 0 warnings.
- **Not verified:** the startup auto-load has not been tested in the running app yet (the app was running an older build).
- **Follow-ups:**
  - The threat score showed 85% "CRITICAL THREAT" only because the jamming C/N0 average includes satellites at 0 dB-Hz.
  - The serial port still opens at 19200 baud.
  - The Linux app has no equivalent of the startup auto-load.

### 2026-12-07 · Claude Code · Windows: live OSNMA tag verification, EUSPA Merkle loader fix, console auto-scroll, icon
- **Changed:**
  - `trisat_win/Trisat.Win/Controls/AutoScrollBehavior.cs` (new): the NMEA and SDR console lists follow the latest line and stop following only on real user input (wheel, click, keys, thumb drag).
  - `trisat_win/Trisat.Win/Assets/trisat.ico`: the PNG-compressed entries crashed WPF at startup (`XamlParseException`, image unrecognized); re-encoded as 32bpp BMP/DIB entries.
  - `trisat_win/Trisat.Core/Engines/OsnmaLiveVerifier.cs`: tags could never verify on live signals. Pages are now placed in GST from in-band time words (TOW = page start + 1 s) plus the arrival time, not the PC clock. DSM-KROOT is DSM_ID 0..11 (12..15 is DSM-PKR). The full MACK is parsed (Tag0, MACSEQ, Tag&Info, key at its real offset). Each TESLA key is checked at its own subframe GST. ADKD 0 and 4 tags of subframe S are verified with the key of S+30. Stale-data mismatches count as inconclusive, not as tamper. Without a verified KROOT the verifier reports HMAC consistency only, never authentication. `OsnmaLiveSummary` has new counters. The Windows `MainViewModel` passes the arrival timestamp to the verifier.
  - `trisat_win/Trisat.Core/Parsers/EuspaOsnmaXmlLoader.cs`: the Merkle XML node is `j` = level and `i` = index (the loader had them swapped and picked a wrong root). The root level comes from `<N>`. The public key is checked as a leaf of the tree, and loading fails with `FormatException` if it is not one. If no public key file is given, the loader uses the key embedded in the Merkle file.
  - Tests: `Fixtures/zedf9p_e1b_sfrbx_live.csv` (270 s live ZED-F9P E1-B capture) and the public EUSPA files `OSNMA_PublicKey/MerkleTree_20251210100000_newPKID_2.xml`. They cover:
    - the unauthenticated, test-signed and tampered cases;
    - the real Merkle leaf check;
    - the real EUSPA PKID 2 key verifying the broadcast DSM-KROOT and authenticating 23 tags with 0 failures.
- **Verified:**
  - `dotnet test trisat_win/TrisatWin.sln`: 31 passed.
  - `dotnet test trisat_linux/TrisatLinux.sln`: 9 Linux tests passed.
  - The app ran on Windows against the ZED-F9P on `COM3`, with the console auto-scroll working.
  - The OSNMA path was verified on the recorded capture with the real EUSPA key.
- **Not verified:** no authenticated fix in the running app yet. The antenna was indoors and no I/NAV pages arrived; the maintainer will test outdoors.
- **Follow-ups:**
  - GDOP mixes the receiver DOP with a value computed from filtered satellites (maintainer deferred the fix).
  - The "USB Serial Device" port opens at 19200 baud.
  - SNTP is not synced at startup: with the PC clock about 7.7 s fast, the app raised a false TIME-SPOOFING alert until the user pressed "Sync SNTP".
  - ADKD 12, MACSEQ checks and DSM-PKR are not implemented.
  - The Linux `MainViewModel` does not yet pass the arrival timestamp or use the resolved page GST, so it falls back to the PC clock.

### 2026-12-07 · Antigravity · Windows/Linux Galileo SFRBX sigId filter, double-ingestion fix & ubxfwupdate docs

- **Changed:**
  - `trisat_win/Trisat.Core/Parsers/UbxF9pStream.cs`: `TryDecodeGalileoSfrbx` now filters Galileo `sigId` (`payload[2]`) and requires `numWords == 8` — accepting E1-C/M8-reserved (`0`), E1-B (`1`) as `GAL_E1`, and E5b-I (`5`) as `GAL_E5B` while rejecting E5a F/NAV (`3`/`4`), E5b-Q (`6`), etc. OSNMA bits are extracted only on E1-B (never on E5b-I), and E5b-I relay sentences emit `$GALE5,GAL_E5B,...` instead of `$GALINAV`. Added `FormatSfrbxTerminalLine(GalileoINavMessage)` for non-`$` diagnostic terminal output.
  - `trisat_win/Trisat.Win/Services/WindowsSerialService.cs` and `trisat_linux/Trisat.Linux/Services/LinuxSerialService.cs`: emit `FormatSfrbxTerminalLine` on `NmeaLineReceived` instead of `$GALINAV` so live USB SFRBX pages are no longer double-ingested via `NmeaParser.TryParseNavigationSentence` (UDP `:9090` relay still forwards the NMEA sentence).
  - `trisat_win/Trisat.Win/ViewModels/MainViewModel.cs` and `trisat_linux/Trisat.Linux/ViewModels/MainViewModel.cs`: `AddInavMessage` only feeds `GAL_E1` pages into `_liveOsnma`, `_assistStore`, and `_assistClient` (E5b/E6 pages stay in `InavMessages` only).
  - `trisat_win/Trisat.Core.Tests/UbxF9pStreamTests.cs`: added `TryDecodeGalileoSfrbx_SigIdFiltering_KeepsOsnmaStrictlyOnE1B`.
  - `docs/USER_MANUAL.md` §4: documented the verified Windows `ubxfwupdate.exe` CLI fallback (`\\.\COMx`, `-a 1 -t 0`, `--usb-alt 0`) for u-center GUI Safeboot `ERROR: Version is null` and `WriteFile err=22` issues.
- **Verified:** `dotnet test trisat_linux/TrisatLinux.sln` (26 `Trisat.Core.Tests` + 9 `Trisat.Linux.Tests` passed), `dotnet test trisat_win/TrisatWin.sln -p:EnableWindowsTargeting=true` (26 passed), and `dotnet build trisat_win/Trisat.Win/Trisat.Win.csproj -p:EnableWindowsTargeting=true` (0 warnings, 0 errors).
- **Not verified:** runtime execution of `trisat_win` on Windows 10/11 against the live ZED-F9P on `COM3` (this agent runs in a remote Linux VM without access to local Windows COM ports).
- **Follow-ups:** maintainer to pull/commit changes and launch `trisat_win` locally on Windows against `COM3`.

### 2026-12-07 · Claude Code · trisat_mac build warnings

- **Changed:** same fixes as in `trisat_ios`: `GnssViewModel.init` creates its defaults inside the main-actor initializer; 10 `onChange(of:perform:)` calls (including `SdrSbfToolsView`) moved to the iOS 17 / macOS 14 form; `MiniMapView` uses `Map(position:)` + `Marker` and follows longitude too; 4 redundant `_ =` removed in `MacSerialPortManager`. The app icon set now matches `trisat_ios` (one 1024 px iOS icon, generated Mac sizes; the invalid `"platform": "macos"` entry and the unused `AppIcon.png` / `TRISAT_logo_ios.jpg` removed). `trisat_mac` has no random-payload BLE bug.
- **Verified:** clean builds for macOS (arm64) and the iOS Simulator with zero compiler and asset-catalog warnings (46 before).
- **Not verified:** the macOS app was not run after the change.

### 2026-12-07 · Claude Code · trisat_ios build warnings

- **Changed:** `BluetoothManager.parseInavJson` used 30 random bytes instead of the received `hex` payload and passed them on as a real (not simulated) I/NAV page; it now decodes the payload with `GalileoINavMessage.decodeHexPayload` and drops invalid frames. `GnssViewModel.init` creates its default repository and BLE manager inside the main-actor initializer (default arguments ran outside it; a Swift 6 error). `onChange(of:perform:)` moved to the iOS 17 / macOS 14 form; `MiniMapView` uses `Map(position:)` + `Marker` and now follows longitude changes too. App icon set: Mac sizes generated from `AppIcon1024.png` with `sips`, the invalid `"platform": "macos"` entry and the unused `AppIcon.png` / `TRISAT_logo_ios.jpg` removed. Two redundant `_ =` removed in `MacSerialPortManager`.
- **Verified:** clean builds for macOS (arm64) and the iOS Simulator with zero compiler and asset-catalog warnings; the dashboard map checked in the iPhone Duo simulator.
- **Not verified:** BLE JSON I/NAV path with a real ESP32/SDR stream.
- **Follow-ups:** `trisat_mac` was not reviewed for warnings; its `project.pbxproj` has an uncommitted Xcode settings update from the maintainer.

### 2026-12-03 · Claude Code · trisat_ios macOS readability and adaptive dashboard

- **Changed:** `ContentView.swift` adds a `Font` extension (`tCaption2`, `tCaption`, `tSubheadline`, `tHeadline`…, `scaled(size:)`, `styled(_:design:)`). On macOS the sizes are close to the Windows/Linux apps (caption2 12 pt, caption 13, subheadline 14, body 15, headline 16; fixed sizes × 1.25); iOS/iPadOS sizes are unchanged. Every `.font(...)` in the view files now uses these helpers. `DashboardView` measures the window: two columns from 760 pt wide, and the columns take the window height (minimum 640 pt, then the page scrolls), with the skyplot and the map filling the free height like the Windows star-sized grid. `SkyPlotView.height` and `MiniMapView.mapHeight` accept nil to fill; skyplot markers scale with the font.
- **Docs:** `USER_MANUAL.md` gives a step-by-step ZED-F9P firmware update procedure (u-center on Windows or a Windows VM with USB passthrough).
- **Verified:** macOS and iOS Simulator builds succeed; the macOS app was run at 1800×1130 and the Dashboard, Signal Proc. and Settings tabs checked by screenshot.
- **Not verified:** small windows (below 760 pt wide), iPad layout at runtime, Threat Analysis tab.
- **Follow-ups:** `trisat_mac` still uses the small fonts.

<!--
Template (newest first):

### YYYY-MM-DD · <agent> · <short title>
- **Changed:** files / behaviour
- **Verified:** tests or checks that ran and passed
- **Not verified:** what could not be run, and why
- **Follow-ups:** open items for the next agent or the maintainer
-->

### 2026-12-03 · Claude Code · trisat_ios macOS: Bluetooth only after "Scan BLE"
- **Changed (maintainer request):** on macOS nothing Bluetooth runs until the user presses **Scan BLE** in Settings.
  - `BluetoothManager.swift`: `CBCentralManager` and the EAAccessory observers are created lazily in `activateBluetooth()` (called by `startScanning`); `centralManager` is optional; `centralManagerDidUpdateState` scans only if a scan was requested. iOS keeps the old behaviour (activates and scans at launch).
  - `MacSerialPortManager.swift`: paired IOBluetooth devices are listed only when `includeBluetoothPorts` is true (set by Scan BLE); auto-connect only opens `usbmodem` / `usbserial` paths, never `/dev/cu.<Bluetooth SPP>` nodes.
  - `SettingsView.swift`: switching to mode 1 no longer starts a BLE scan on macOS; Scan BLE also enables Bluetooth ports in the USB/serial picker.
- **Verified:** `xcodebuild` for macOS and the iOS Simulator succeeds.
- **Not verified:** not run; no runtime check that macOS shows no Bluetooth prompt at launch.
- **Follow-ups:** `trisat_mac` (separate project) still lists paired Bluetooth devices on every port refresh.

### 2026-12-03 · Claude Code · trisat_ios macOS serial: framer hang fix, firmware and Galileo counters
- **Changed:** `trisat_ios/TRISAT/MacSerialPortManager.swift`: the inline read loop could spin forever on the serial queue when the buffer started with `0xB5` not followed by `0x62`, or when a read ended on a lone `0xB5` (step 4 found the next start at index 0 and removed nothing). Replaced by `SerialStreamFramer` (copied from `trisat_mac`, same file). Checksum-failing UBX no longer swallows the bytes after it. `UBX-MON-VER` is polled on connect; `receiverFirmware` and Galileo E1 page / CRC OK / OSNMA counters are published and shown in `SettingsView` under the connected port.
- **Verified:** `xcodebuild` for macOS and the iOS Simulator succeeds; the framer is the one tested standalone earlier.
- **Not verified:** not run with the receiver attached.
- **Follow-ups:** `trisat_ios/TRISAT/SettingsView.swift` `onAppear` replaces `macSerialManager.onLineReceived` set in `MainTabView` with a handler that has no `selectedMode` guard (invariant 1) once Settings is opened.

### 2026-12-03 · Claude Code · trisat_mac direct USB SFRBX decoding; read-only receiver inspector
- **Changed:**
  - `trisat_mac/TRISAT/MacSerialPortManager.swift`: the serial reader decoded every 512-byte chunk as ASCII and passed the whole chunk as one "line", so binary UBX data dropped or garbled NMEA and SFRBX was never decoded. New `SerialStreamFramer` (same file, the project has no synchronized groups) emits one NMEA/log line per call and checksum-valid UBX messages. Galileo E1 SFRBX pages (`sigId` 0/1) go to `onInavFrameReceived`; the UI gets a non-parsable `[UBX-RXM-SFRBX] …` line. `UBX-MON-VER` is polled on `usbmodem` ports; firmware and page counters are published. RFCOMM data goes through the same framer.
  - `trisat_mac/TRISAT/SettingsView.swift`: wires `onInavFrameReceived` to `GnssViewModel.handleInavMessage` only when `selectedMode == 1`; shows firmware and Galileo page / CRC OK / OSNMA counters.
  - New `trisat_hw/zed_f9p/f9p_info.py` (+ `tests/test_f9p_info.py`): read-only inspector (MON-VER, CFG-VALGET of signal/SFRBX keys, GSV sky summary, SFRBX CRC/OSNMA). `docs/USER_MANUAL.md` §4 documents it and the firmware-update situation on macOS.
- **Verified:** Python tests (18) pass; `trisat_mac` builds; `SerialStreamFramer` checked with a standalone swiftc test at every split point. `f9p_info.py` ran against the maintainer's receiver: ZED-F9P, FWVER=HPG 1.13, PROTVER=27.12, Galileo E1/E5b and SFRBX-on-USB enabled; indoors, no Galileo in view, so no pages yet.
- **Not verified:** `trisat_mac` not run with the receiver attached; no Galileo page decoded live yet.
- **Follow-ups:** in `trisat_mac`, BLE `onInavFrameReceived` is never assigned (BLE pages only arrive through `$GALINAV` text); `onLineReceived` still does not check `selectedMode` (invariant 1).

### 2026-12-03 · Claude Code · Android USB Host receiver; SFRBX odd half-page fix on all platforms
- **Changed:**
  - **SFRBX layout bug (all platforms):** every `parseUbxSfrbx228` / `TryParseUbxSfrbxPayload` read the odd half-page at bit 114; u-blox puts it at bit 128 (word 4), as RTKLIB `decode_enav` does. With a real receiver every page would fail CRC and OSNMA bits would come from the wrong place. Fixed in `trisat_android` (`AssistedOsnmaClient.kt`, `GalileoINavBitParser`), `trisat_ios/TRISAT/OsnmaEngine.swift`, `trisat_mac/TRISAT/OsnmaEngine.swift`, `trisat_win/Trisat.Core/Parsers/GalileoINavParser.cs` (parser and `BuildUbxSfrbxPayloadWords`). C# fallback word type now reads bits 29..24 (`UbxF9pStream.cs`), test updated. Rule added to `AGENTS.md` §1.7.
  - **Android USB Host:** new `trisat_android/.../data/gnss/usb/` (`UsbGnssReceiver`, `UbxNmeaFramer`, `UbxProtocol` + `SfrbxDecoder`, `NmeaGnssParser`). Mode `EXTERNAL_HARDWARE` is now "External Receiver (USB)" (it previously did nothing on Android). SFRBX E1 pages are repacked to the 29-byte layout and go through the shared `ingestGalileoInavPage` (refactored out of the `GnssNavigationMessage` callback). Manifest: optional `usb.host` feature, `USB_DEVICE_ATTACHED` filter (`res/xml/usb_gnss_device_filter.xml`, VID 5446), `MainActivity` is `singleTop`. Settings shows a USB receiver card.
  - Docs: `docs/USER_MANUAL.md` §5 (USB receiver how-to), `docs/MULTIPLATFORM_USB_ARCHITECTURE.md` §3 (implemented + SFRBX layout), `CLAUDE.md` Android rows (factual update only).
- **Verified:** Android `testDebugUnitTest` 31 tests pass (12 new in `UsbGnssTest`) and `assembleDebug`; `xcodebuild` of `trisat_ios` (macOS) and `trisat_mac` succeed.
- **Not verified:** no on-device USB test yet (Pixel + ZED-F9P); .NET tests not run (no `dotnet`); the bit-128 layout is confirmed against RTKLIB source, not yet against a live receiver.
- **Follow-ups:** FTDI/CH340/CP210x support for SXblue on Android (e.g. `usb-serial-for-android`); ESP32 firmware still extracts the word type from bits 2..7; Linux/Windows `SerialService` do not filter Galileo `sigId` (E5b pages may reach the OSNMA path).

### 2026-12-03 · Claude Code · Review of Antigravity USB changes; bridge, reset and SFRBX fixes
- **Changed:**
  - `CLAUDE.md`: restored the `@AGENTS.md` import (it had been dropped when the file was rewritten) and noted that the ESP32 1200 ms BLE pacing forwards only about 1 in 5 I/NAV pages. `AGENTS.md`: `.agent/plan.md` is tracked, not git-ignored; new rule 7 (entry files must keep pointing to `AGENTS.md`).
  - `trisat_hw/zed_f9p/f9p_bridge.py`: `main(argv=None)` so the existing test no longer fails on unittest's argv; port detection no longer matches "gnss" descriptions or `/dev/ttyUSB*` (e.g. an FTDI SXblue), because the bridge writes UBX configuration to the port; unidentified CDC-ACM fallbacks print a warning.
  - `trisat_hw/zed_f9p/f9p_factory_reset.py`: without `--port` it only accepts a device with u-blox USB VID `0x1546` and exits otherwise (it used to guess `/dev/cu.usbmodem*` or a hard-coded `/dev/cu.usbmodem2101` and then erase BBR/Flash).
  - New `trisat_hw/zed_f9p/tests/test_port_detection.py` (7 tests); `test_f9p_stream.py` calls `main([])`.
  - `trisat_ios/TRISAT/MacSerialPortManager.swift` (UBX-RXM-SFRBX): word type now comes from `GalileoINavBitParser.parseUbxSfrbx228` (it was read from the wrong bits); requires 8 words and a consistent length; only Galileo `sigId` 0/1 (E1) and 5 (E5b-I) accepted. Each page used to be emitted twice: once as raw words and once as a `$GALINAV` sentence carrying the constant test-vector OSNMA field `827BB238C8`, which `parseGalinavSentence` fed into the Assisted OSNMA bitwise cross-check. Now only the page is forwarded; the terminal gets a non-parsable `[UBX-RXM-SFRBX] ... OSNMA <real bits>` line. Same fix for the ESP32 serial log path.
  - `trisat_ios/TRISAT/GnssViewModel.swift` `handleInavMessage`: OSNMA bits are taken only from E1-B pages, never E5b-I.
- **Verified:** `python3 -m unittest discover -s trisat_hw/zed_f9p/tests` (13 tests OK); `xcodebuild` of the `TRISAT` scheme for macOS and the iOS Simulator (unsigned) succeeds.
- **Not verified:** no run against a real ZED-F9P; no Swift unit tests exist for the SFRBX path.
- **Follow-ups:**
  - `trisat_mac/` (separate project) enables SFRBX but does not decode it at all.
  - The bridges use legacy `UBX-CFG-MSG`/`CFG-PRT`; MAX-M10 does not accept them, so `CFG-VALSET` is needed before claiming M10 support.
  - `docs/USB_DRIVERKIT_IPADOS.md`: the `IOKitPersonalities` match (`idVendor` + `bInterfaceClass`) is probably not a valid USB interface matching combination; prefer `idVendor`+`idProduct`+`bConfigurationValue`+`bInterfaceNumber` or matching the whole device. Start with a minimal `.dext` spike on the iPad Pro M4.
  - Android USB Host: recommended `usb-serial-for-android` (CDC-ACM + FTDI), device filter for VID 5446 and 1027, and reuse of `parseAndroidNavMessage`.

### 2026-12-03 · Claude Code · Assisted OSNMA trust model, Android I/NAV parsing, agent coordination
- **Changed:**
  - `trisat_win/Trisat.Core/Engines/OsnmaLiveVerifier.cs`: remote Assisted OSNMA material can no longer activate an unsigned KROOT or replace the local EUSPA Public Key / Merkle Root; only a DSM-KROOT that verifies against the local Public Key is accepted (`LastAssistRejectionReason` explains rejections). Windows and Linux view models log the outcome.
  - Android: bitwise results are recomputed locally from the reference bits (server verdict not trusted), expire after 30 s, are ignored while disconnected and reset on reconnect. `TYPE_GAL_I` pages are parsed in the documented 29-byte / 228-bit layout (previously only 30-byte pages were accepted, so real phones never yielded OSNMA bits). New I/NAV diagnostics card (pages, CRC OK, non-zero OSNMA, payload size, satellites).
  - Docs: Assisted OSNMA trust model (`trisat_win/README.md`), Android device compatibility with the GPSTest database (`docs/USER_MANUAL.md`, `README.md`).
  - Added `AGENTS.md`, `CLAUDE.md`, `.agent/rules/trisat-shared.md` and this log.
  - Android `versionName` 2.5.0 (`versionCode` 3). Web download page (`trisat_web/src/components/Downloads.tsx`) points to `TRISAT-v2.5-debug.apk` with its SHA-256, and no longer claims OSNMA cryptographic authentication on Android. `trisat_web/dist` rebuilt with the new APK.
- **Verified:** Android `testDebugUnitTest` (19 tests) and `assembleDebug` pass; SDR Python tests pass; `trisat_web` `npm run build` passes.
- **Not verified:** .NET tests (no `dotnet` SDK on the Mac used); no on-device Android test yet; nothing committed.
- **Follow-ups:**
  - Upload `trisat_web/dist/` to trisat.jreyes13.net (server was down on 2026-12-03).
  - The Google Drive link on the download page still points to an older APK.
  - Field test on Pixel 6, Pixel 10 and Galaxy S22 (see `docs/USER_MANUAL.md` §5).
  - Port the OSNMA verifier (`OsnmaLiveVerifier`) to Kotlin and Swift with the Annex A vectors.
  - ESP32 bridge drops ~80 % of I/NAV pages over BLE (1 page / 1.2 s pacing), does not filter E1-B by `sigId`, and probably extracts the word type from the wrong bits.
  - Android "Galileo-Only Authenticated Position" card shows hard-coded values.
  - Merkle Root is not yet used to authenticate over-the-air Public Key renewals (DSM-PKR).
