# TRISAT on Android: install, connect a receiver, reach an authenticated position

This guide covers the Android app in `trisat_android/` (Kotlin, Jetpack Compose). It explains how to install it, which
GNSS sources it can use, and how it reaches a **Galileo-only, OSNMA-authenticated position**. The screens are
described in [`USER_MANUAL.md`](USER_MANUAL.md) §3 and §5; this guide is the setup path.

> **Status (verified on hardware):**
> - **v2.7.5 (2026-12-24, not published; installed on an S22, where it starts, not yet used with satellites):** OSNMA keys and tags are also taken from subframes with missing pages.
>   Replaying the field logs of 2026-12-24, about twice as many tags verify and none fails.
> - **v2.7.4 (2026-12-24, on the website; installed on an S22 and a Pixel 6):** the OSNMA state (*AUTH FIX*, *CAUTION*, *FAILED*, *NOT AUTHENTICATED*) is back in
>   the centre of the speedometer.
> - **v2.7.3 (2026-12-24):** *Home* shows each value once. The altitude has its own tile,
>   the speed is only in a smaller speedometer (panel fully open) and in *Navigate*, and "Position confirmed by OSNMA" is no
>   longer cut short.
> - **v2.7.2 (2026-12-24, emulator only):** texts of the OSNMA keys and of the log.
> - **v2.7.1 (2026-12-24, emulator only, not on the website):** Settings no longer shows *GNSS Raw Measurements* and
>   *Detection Sensitivity Level*, two controls that did nothing, nor the note about the missing RINEX export.
> - **v2.7.0 (2026-12-24):** new layout, on a Galaxy S22 and a Pixel 6 since 2026-12-23. The tabs are *Home · Navigate ·
>   Signal · Security · Log*, with *Settings* behind the gear; see §3, "Where things are". It also fixes three things:
>   - **Pixel 6 (Broadcom BCM4776):** its Galileo pages come 4 bits further on than on the S22, and the app rejected them.
>     All 82 pages of the logs of 2026-12-21 are now read, and 26 of 26 live ones on 2026-12-23, with OSNMA bits.
>     Authenticated fixes since 2026-12-24 (below).
>   - **Receiver clock:** the warning looks at sudden changes, no longer at the drift itself (§3).
>   - **Position history:** without samples it showed made-up values (1.20 m and 2.10 m). It now shows "--".
> - **Google Play build:** the release build has its own ID, `net.jreyes13.trisat`, targets Android 16 (API 36) and does
>   not declare background location. Recorded routes and points of interest are left out of the cloud backup. v2.6.2 is in
>   the internal test and installs on the S22. How to publish: [`google-play/PUBLISHING.md`](google-play/PUBLISHING.md).
> - **Threat checks corrected (2026-12-22, the *Security* tab since 2.7.0):** earlier builds added unrelated checks into a "trust score". It could read
>   *HIGH TRUST, cryptographically authenticated* with a failed OSNMA check or with nothing checked. There is no score
>   now: each check gives its own result, *NOT CHECKED* without data, and a failed OSNMA check is always the main alert.
>   The DOP was computed with a wrong formula (too optimistic), and clock values were made up when the phone gave none.
>   Seen on the Pixel 9 emulator only. The strip that says whether the position is authenticated was never affected.
> - **Predicted sky corrected (2026-12-22):** builds before this date drew the satellites in wrong places (typically 60 to
>   90 degrees off) and with wrong numbers, and fell back to a made-up catalogue. It is now real SGP4 with the numbers
>   receivers use: the median is 0.4 to 0.6 degrees from the angles a ZED-F9P reported in 8 logs. Checked with the shared cases in the tests; not yet looked at on a phone. OSNMA, the authenticated
>   position and the sky sent by a receiver were never affected.
> - **RTL-SDR interference monitor (2026-12-21, not yet tried with a real dongle):** Settings › *RTL-SDR
>   Interference Monitor*, in every receiver mode. Unit tests cover the spectrum analysis, the levels and the
>   rtl_tcp protocol against a fake server; no RTL-SDR has been plugged into a phone yet. See §3.
> - **Assisted OSNMA switched off (2026-12-21):** the Assisted OSNMA card is hidden and the app never contacts an
>   Assisted OSNMA server, so `BITWISE_VERIFIED` cannot appear. OSNMA verification on the phone is unchanged. To turn
>   it back on, set `AssistedOsnmaFeature.ENABLED` in `AssistedOsnmaClient.kt`.
> - **Samsung Galaxy S22 (Exynos) + u-blox ZED-F9P on USB-C:** OSNMA verified on the phone and Galileo-only
>   authenticated fixes. On 2026-12-17 (log `field_logs/S22/20261217_202113_TRISAT.log`, git-ignored): DSM-KROOT
>   verified 3.5 min after the receiver was connected, first authenticated fix 1 s later, 256 fixes with 4–6 SVs, median
>   2.5 m horizontal against the receiver's own fix (max 13.7 m, at PDOP 16), no failed tag.
> - **The Pixel 6's own GNSS chip:** first authenticated fixes in its logs on 2026-12-24 with 2.7.3 (log
>   `field_logs/P6/20261224_135828_TRISAT.log`, git-ignored, 33 min, cold start): DSM-KROOT verified after 12 min, first
>   fix after 16 min, 510 fixes, median 7.6 m from the phone's own position (95 % under 27 m). A second session that day
>   (8.5 min, warm start) verified TESLA keys but no ephemeris; the cause has not been looked into.
> - **The S22's own GNSS chip:** OSNMA verified on the phone and Galileo-only authenticated fixes. On 2026-12-18 (log
>   `field_logs/S22/20261218_184211_TRISAT.log`, 34 min, outdoors and moving): warm start from the saved DSM-KROOT, a new
>   DSM-KROOT verified over the air at 17:51:58 UTC, first authenticated fix after 9 min, 772 fixes with 4–5 SVs, most
>   of them approximate (weak signals); median 14.7 m horizontal against the phone's own fix (90 % 40 m, max 109 m), no
>   failed tag. Replayed cold on the phone (§6): first fix at 17:52:15 UTC, 697 fixes, no failed tag.
> - **ESP32 bridge over Wi-Fi:** OSNMA verification. Builds from 2026-12-21 also read the bridge's `$PTRSRAWX`
>   measurements (and `RAW:` UBX frames from `f9p_bridge.py`) for the authenticated position, and register with the
>   bridge so an iPhone or PC on the same network no longer stops the stream (audits F22, F23). Unit tests only: not
>   yet tried with the ESP32.
> - Published APK: v2.7.4 (2026-12-24), debug-signed with the same key as before. Its icon has a light background; the
>   Google Play build keeps the dark one, to tell them apart on a phone that has both.
> - **Builds from 2026-12-21 (unit tests and emulator build only, not on a phone):** one log file per run, visible log
>   state, replay to the end of the log, and USB "receiving" shown apart from "link open" with Wi-Fi fallback (§3, §6).

## 1. Requirements

- Android 7.0 (API 24) or later. The app targets API 36.
- For the phone's own receiver: a GNSS chipset that exposes Galileo navigation messages (see §5).
- For an external receiver: a u-blox receiver with a native USB port (ZED-F9P, NEO-M8; USB vendor ID `0x1546`), an
  active GNSS antenna and a USB-C cable or OTG adapter. The phone powers both. Receivers behind FTDI, CH340 or CP210x
  USB-UART adapters (for example the Geneq SXblue) are **not** supported on Android.

## 2. Install

### From the website (no build)

1. On the phone, open <https://trisat.jreyes13.net>, tab **Downloads**, and download `trisat-latest.apk` (the same file
   as `TRISAT-v2.7.4-debug.apk`). The page shows its SHA-256.
2. Allow your browser to install unknown apps when Android asks, and install it. It is a debug build, so Google Play
   Protect may warn; the website build is signed with the same key for every version, so it updates in place.

### From source

```bash
./gradlew :trisat_android:testDebugUnitTest :trisat_android:assembleDebug
adb install -r trisat_android/build/outputs/apk/debug/*.apk
```

Use the JDK bundled with Android Studio (JBR). The application ID is `com.example.myapplication` in debug
builds (the website APK) and `net.jreyes13.trisat` in release builds (Google Play). Android treats them as two apps.

Build from the repository root: it is the canonical entry (Gradle 9.8.1 with a checked SHA-256, AGP 9.5.3, Gradle
daemon on a JDK 25 toolchain, compileSdk 37, targetSdk 36, Java 11 bytecode). `trisat_android/` also opens on its own in
Android Studio; its Gradle files are copies of the root ones, and CI fails if they drift apart (audit F35).

### First start

Allow **precise location** (needed for GNSS measurements and navigation messages). Keep **automatic date and time**
on: the TESLA keys are checked against the phone's clock, and a clock off by more than 30 s blocks them.

## 3. Choose a source

### Where things are (since v2.7.0)

| Tab | What it has |
| :--- | :--- |
| **Home** | The map and a panel with three heights: position state, the six OSNMA lights, sky, altitude, accuracy and satellites. Fully open it adds the speedometer |
| **Navigate** | *Instruments* (compass, horizon, tiles), *Routes and points* (GPX, points of interest, map background), *History* |
| **Signal** | *Satellites*, *Bands*, *I/NAV* (what the receiver delivers) |
| **Security** | *Summary* (one result per check), *OSNMA*, *Events* |
| **Log** | *Session* (save it) and *Replay* |
| **Settings** (gear) | Appearance and units, position source, OSNMA keys, RF monitor, measurements and Bluetooth, testing, about |

The magnifying glass finds a function by name. Themes: *Auto · Day · Dark · Night* (red on black) *· Sun* (highest contrast).
The label in the header says what the position is: FIX, NO FIX, NETWORK, AUTH FIX, FAILED, PREDICTED, SIMULATED or REPLAY.

### Receiver mode

In **Settings → Position source**, pick the receiver mode:

| Mode | Source | OSNMA verification | Authenticated position |
| :--- | :--- | :--- | :--- |
| **Internal + TLE** | The phone's GNSS chip (`GnssNavigationMessage` `TYPE_GAL_I`, raw measurements) | Yes, if the chip exposes Galileo pages with OSNMA bits | Yes, if it also reports Galileo raw measurements (noisier) |
| **External Receiver (USB / Wi-Fi)** | u-blox on USB-C | Yes | Yes (`UBX-RXM-RAWX`) |
| External Receiver (USB / Wi-Fi) | ESP32 bridge on the `TRISAT-GNSS` Wi-Fi, UDP `:9090` | Yes | Builds from 2026-12-21: yes (`$PTRSRAWX`), not yet field-tested |
| Orbital Simulation & SDR Lab | Built-in orbit simulation | No: simulated data never reaches the verifier | No |

### u-blox on USB-C (recommended)

1. Select **External Receiver (USB / Wi-Fi)**.
2. Plug in the receiver and accept Android's question to let TRISAT use it. If Android does not ask, tap
   **Connect USB receiver**.
3. The **USB GNSS Receiver** card shows the firmware (`UBX-MON-VER`) and counters for bytes, NMEA, UBX and Galileo
   SFRBX pages.
4. On connection TRISAT enables NMEA, `UBX-RXM-SFRBX` and `UBX-RXM-RAWX` on the receiver's USB port, in RAM only.
   Unplugging the receiver restores its saved configuration. **Galileo only** and **Restart position (cold start)**
   are optional buttons for this source.

### ESP32 bridge over Wi-Fi

Join the `TRISAT-GNSS` network (stay connected when Android warns that there is no internet) and select **External
Receiver (USB / Wi-Fi)**. The ESP32 card shows the sender (`192.168.4.1`) and counters. A USB receiver takes
priority while it delivers data: the USB card shows **RECEIVING**, or **NO DATA** when the link is open but silent,
with the age of the last frame. After 5 s of USB silence the Wi-Fi receiver is used instead, and USB takes over again
when its data returns; each change of source resets the signal state, so the two receivers are never mixed (builds
from 2026-12-21, audit F24). While listening, TRISAT sends `TRISAT_PING` to `192.168.4.1` every 5 s: the bridge sends
to registered clients only and broadcasts while none is registered, so without it an iPhone or PC joining the network
cut the phone off (audit F23). The bridge holds 4 clients at most. Details and limits: [`USER_MANUAL.md`](USER_MANUAL.md) §5, "ESP32 bridge over Wi-Fi (Android)".

### RTL-SDR interference monitor (optional)

An RTL-SDR (RTL-SDR Blog V3/V4, R820T2 or R828D tuner) watches the Galileo E1 / GPS L1 band (1575.42 MHz) for
jamming. It works in **any** receiver mode: alone on the USB-C port while the phone's own GNSS chip gives the
position (Galaxy S22, Pixel), or next to a u-blox through a **powered** USB-C hub. It never authenticates anything
and never feeds the position or the OSNMA status.

1. Install the free **SDR driver** app (rtl_tcp_andro) from Google Play. TRISAT does not include a USB driver for
   the RTL-SDR.
2. Antenna: the RTL-SDR needs its own active GNSS antenna (turn on *Bias tee* to power it; the SDR driver app may
   ignore that command), or a splitter with DC pass on one port only, powered from the u-blox side.
3. Settings › *RTL-SDR Interference Monitor* › **Start USB RTL-SDR**. The SDR driver asks for USB access and
   starts rtl_tcp on `127.0.0.1:1234`; TRISAT then connects (1575.42 MHz, 2.048 MS/s, fixed gain 40 dB, AGC off).
   **Connect to rtl_tcp** instead connects to the host and port typed in the card, for example a PC running
   `rtl_tcp -a 0.0.0.0`.
4. Keep the band clean for the first 20 s while TRISAT learns the baseline; *Re-learn baseline* after moving the
   antenna. Levels: ELEVATED at ≥ 3 dB wideband rise, ≥ 6 dB narrowband peak or ≥ 0.5 % clipping; INTERFERENCE at
   ≥ 6 dB, ≥ 12 dB or ≥ 2 %. The dB values are relative and uncalibrated.
5. *Security* shows the RF card (level, spectrum, values). With no GNSS satellites the standby screen stays and the
   RF card appears above it. State changes go to the session log as `[RF]` lines.

An INTERFERENCE level turns the jamming result into an alert, and ELEVATED into a caution, in any mode (unit tests only).

### Security tab: what each result means

- **Jamming:** the levels (*WEAK SIGNALS* below a mean of 24 dB-Hz), the receiver's gain if it reports it, and the RTL-SDR.
- **Spoofing:** the OSNMA result, a mock location, and levels that are nearly equal or too high (*UNUSUAL LEVELS*, which
  chance or a good antenna can also cause). Doppler and satellite directions are not compared with the orbits.
- **Receiver clock:** *SUDDEN CHANGE* when the drift moves more than 250 ns/s from the seconds before. The drift itself
  is not judged: each phone has its own (about -2900 ns/s on the S22, +75 ns/s on the Pixel 6). Limit set from a few
  minutes on those two phones, not tested against false signals.

## 4. Load the public key

In **Settings → Galileo OSNMA keys**:

- **Download from trisat.jreyes13.net** (internet once): the files are accepted only if the public key is a leaf of
  the Merkle tree **and** the tree root equals the root built into the app. The website mirror is never a trust anchor.
- or **Select key files (XML)**: pick the Merkle Tree and Public Key files together (from the Galileo Service Centre).

The keys stay on the phone until **Forget keys**. More on keys and their renewal: [`OSNMA_KEYS_GUIDE.md`](OSNMA_KEYS_GUIDE.md).

## 5. Reach the authenticated position

1. Go outdoors with a clear view of the sky (the antenna outside, not behind a window).
2. Watch the lights on **Home** (details in **Security → OSNMA**): six start lights (key, four satellites, position) with a
   timer and a line that says what is missing. A satellite light stays green while its authenticated navigation
   data is still usable for the position (up to 4 h), even between tags.
3. Expect the DSM-KROOT a few minutes after the first Galileo pages, then TESLA keys and tags every 30 s.
4. **Home** and the **Security → OSNMA** cards answer "is my position
   authenticated?":
   - **green** `OSNMA-AUTHENTICATED POSITION`: an authenticated fix at most 10 s old, consistent ranges, PDOP ≤ 10. With
     4 satellites nothing checks the pseudoranges, and with 5 the check is limited: an error of 100 m can go unnoticed.
     The second line says so (F05);
   - **amber**: `… · APPROXIMATE` (weak signals were used), `… · WEAK GEOMETRY`, inconsistent ranges, or
     `POSITION AUTHENTICATION LOST`;
   - **red** `OSNMA CHECK FAILED`: a tag did not match its data: do not trust the position;
   - **grey** `POSITION NOT AUTHENTICATED`: no authenticated fix yet; the second line says what is missing.
   If Galileo broadcasts the OSNMA status "Don't use", everything authenticated before is discarded and the position
   stops being authenticated (F19; tested with the official vectors, never seen live).
5. **Settings → Position source → Weakest signal for the authenticated position**: a slider from 20 (default) to 35 dB-Hz in 1 dB steps, red at 20,
   orange towards the strong threshold and green from it (since 2.5.3; before, buttons 20/25/30/35 with 25 by default). Only
   strong signals (35 dB-Hz with an external receiver, 30 with the phone's antenna) can give green; weaker ones give an
   orange, approximate fix. Fixes with PDOP above 20 are discarded.

OSNMA authenticates the navigation data (orbits, clocks, health), not the pseudoranges: the position is "computed
from authenticated navigation data".

### Does my phone's own chip work?

It depends on the chipset and its firmware, not the Android version. Check the GPSTest device database (column
**Navigation messages**) and the reference table in [`USER_MANUAL.md`](USER_MANUAL.md) §5. Then use **Signal → I/NAV →
Galileo I/NAV & OSNMA Receiver Test** outdoors: `OSNMA BITS RECEIVED` means the chip can feed OSNMA; `OSNMA ZERO` means
the firmware strips the field. The Exynos S22 works, the Pixel 6 delivers pages with OSNMA since v2.7.0; the Snapdragon S22 does not expose navigation messages.

## 6. Session logs

Every run writes `YYYYMMDD_HHMMSS_TRISAT.log` (local start time in the name, UTC in each line) in the app's private
storage (`no_backup/Logs/`). In builds from 2026-12-21 each run gets a new file (`YYYYMMDD_HHMMSS_2_TRISAT.log` if a run started in
the same second) with a session id in its header; older files that mix two runs are flagged in the replay (audit F30).
The Session Logs card shows where the log is being written and when data last reached it; if writing fails it shows
**STOPPED** with the reason and a **Start a new log file** button, and saving that log says it is incomplete (F31). **Log → Session → Save a session log…** saves a copy where you choose; the
website's **Logs** tab analyses it in the browser without uploading it. Logs contain your position.

To list them over USB debugging (debug builds only):

```bash
adb shell run-as com.example.myapplication ls no_backup/Logs
```

The maintainer keeps field logs in `field_logs/<device>/`, which is git-ignored.

Since 2026-12-21 `[CLOCK]` lines record where the phone's time comes from, its offset and uncertainty (Android 13 or
later, when the phone has network time; otherwise "unknown") and any jump. The replay card repeats them (F18). A log
too large for the phone's memory is refused with a message instead of closing the app (F32).

### Replay a session on the phone

**Log → Replay** (since 2.5.3) plays a log back on the phone: pick one with **Saved log…** or **Open
file…** (any TRISAT log, also from iPad, Mac or Windows), choose where to start and the speed (1×, 4×, 16×, 60×), then
**Play**. The replay runs to the last dated line of the log, not only to the last measurement, so a silence at the end
ages the state as it did live; the card says how long that silence was (builds from 2026-12-21, audit F33).

- The Galileo E1 pages and the pseudoranges in the log (`[INAV]`, `[RAWX]`, and `[RX]` NMEA for the receiver's
  reference position) are verified again with the public key loaded on the phone, on the log's own clock. The results
  written in the log (`[OSNMA]`, `[AUTH-PVT]`) are not read.
- A replay starts as the recorded session did. A warm start writes the signed DSM-KROOT in the log (`[OSNMA-DSM]`,
  since 2.5.3 of 2026-12-19); the replay verifies its ECDSA signature again with the local public key and its age on the
  log's clock, then uses it. Older logs have no such line and replay cold, so their first authenticated fix can come
  later than it did in the field. A replay never saves a DSM-KROOT for the next live start.
- It runs in its own OSNMA session: the live session keeps running and writing its log; nothing replayed is written.
- While it is on screen, a purple **REPLAY · NOT LIVE DATA** strip is shown under the top bar, and the top bar badge,
  the start lights, the OSNMA cards and the authenticated position show the replay. The satellite list, the C/N0 bars
  (without locks) and the map stay live. A phone-chip log has no receiver position, so the sixth light never turns blue
  in a replay.
- Simulated pages (`[INAV-SIMULATED]`) are never replayed.
- **Stop · back to live** returns every screen to the live session.

Useful lines: `[OSNMA-DSM] DSM-KROOT <hex> · …` (warm start only: the whole signed DSM-KROOT message, so a replay or
the web certifier can verify it with the local public key instead of trusting the phone), `[OSNMA] KrootVerified`, `[OSNMA-STATUS] AUTHENTICATED (LIVE)`, `[AUTH-PVT] FIRST authenticated Galileo
fix of the session`, and `[AUTH-PVT] NO FIX · …` (says why there is no fix).

## 7. Troubleshooting

| Symptom | Likely cause and fix |
| :--- | :--- |
| No permission dialog when the receiver is plugged in | Tap **Connect USB receiver**. Try another cable: some USB-C cables are charge-only. |
| USB counters stay at 0 | The receiver is not a native-USB u-blox (FTDI/CH340/CP210x adapters are not supported). |
| NMEA arrives but no Galileo pages | No sky view yet, or the receiver was configured not to track Galileo. Try **Restart position (cold start)**. |
| Pages arrive, `OSNMA ZERO` | The phone chip strips OSNMA; use an external receiver. |
| Tags verified but `NO FIX · N authenticated Galileo satellite(s) with strong enough signals (4 needed)` | Signal quality, not OSNMA: improve the sky view, or lower the weakest-signal setting (orange, approximate fix). |
| TESLA keys rejected | Phone clock wrong (turn on automatic time), or a replayed/recorded signal. |
| `OSNMA FAILED` (red) | A tag did not match its navigation data. Treat the position as untrusted and keep the log. |

## 8. Known limitations

- The ESP32 path has no pseudoranges on Android, and over BLE it forwards about 1 in 5 pages (Android has no BLE
  receiver client anyway).
- Not implemented: MACSEQ, CMAC, DSM-PKR (public key renewal over the air): renew keys by downloading new files.
- The website publishes debug builds. On Google Play there is only an internal test.
