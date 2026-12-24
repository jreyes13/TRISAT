# TRISAT on the Mac: build, connect a receiver, reach an authenticated position

This guide covers TRISAT on macOS. It explains which of the two Mac projects to use, how to build it, how to connect
a u-blox receiver, and how to reach a **Galileo-only, OSNMA-authenticated position**. iPhone and iPad are in
[`IPAD_IPHONE_GUIDE.md`](IPAD_IPHONE_GUIDE.md) and [`USB_DRIVERKIT_IPADOS.md`](USB_DRIVERKIT_IPADOS.md).

> **Status:**
> - **Subframes with missing pages (2026-12-24):** OSNMA keys and tags are now also taken from them, with the rules of
>   [`OSNMA_PROFILE.md`](OSNMA_PROFILE.md). Checked with the recorded captures and the official vectors, not with a live receiver.
> - **Threat cards corrected (2026-12-22):** the cards of the Threats tab reported checks that the app does not make
>   (Doppler against the orbits, a clock within 15 ns, HAS corrections, emergency warnings) and an invented risk
>   percentage. They now name only the checks made and say *NOT CHECKED* or *NOT AVAILABLE* otherwise.
> - **DOP and error corrected (2026-12-22):** without a receiver, earlier builds showed made-up DOP values and a made-up
>   error of ±0.22 m, and with a receiver the pseudorange error was read from the wrong `GST` field. The DOP is now
>   computed from the predicted sky, and what no source gives is shown as "--". The authenticated position was never affected.
> - **Predicted sky corrected (2026-12-22):** builds before this date drew the satellites in wrong places (typically 60 to
>   90 degrees off) and with wrong numbers, and fell back to a made-up catalogue. It is now real SGP4 with the numbers
>   receivers use: the median is 0.4 to 0.6 degrees from the angles a ZED-F9P reported in 8 logs. Checked with the shared cases in the tests; not looked at in the Mac app's window. OSNMA, the authenticated
>   position and the sky sent by a receiver were never affected.
> - **TRISAT Mac (2026-12-22):** `trisat_mac/` is again the Mac app. It is built from the same source files as iPhone and
>   iPad and adds the desktop features of §8. Three real iPad sessions give the same positions, tags and times in its log
>   analysis as in the app's replay (the one of 2026-12-11: 75 fixes, 74 reliable enough to count).
> - **Not verified with hardware:** several receivers were tested with pseudo-terminals and UDP test data, not with a
>   ZED-F9P and an SXblue attached. The SDR engine starts and its page loads without a HackRF; the SBF panel was not
>   tested with a recording.
> - **Fixed 2026-12-22:** session logs of a receiver on the Mac's USB kept only a summary of the pseudoranges, so they
>   could not be replayed to a position. Logs recorded before that date stay that way.
> - **Assisted OSNMA switched off (2026-12-21):** the Assisted OSNMA card is hidden in Threats and the app never
>   contacts an Assisted OSNMA server. On-device OSNMA verification is unchanged. Switch: `AssistedOsnmaFeature.enabled`
>   in `trisat_ios/TRISAT/OsnmaEngine.swift`.
> - Both macOS builds compile (Apple Silicon). They contain the live OSNMA verifier,
>   the authenticated position and the session log, the same code that reached an authenticated fix on the iPad
>   (2026-12-11).
> - **Unit tests (2026-12-21):** the app's sources have a test package that runs on the Mac
>   ([`trisat_ios/Tests/README.md`](../trisat_ios/Tests/README.md)). A session recorded and replayed by the app's view
>   model gives the same position. The app's window was not used for that test.
> - **Not verified on the Mac with live signals:** there is no Mac session log with a DSM-KROOT or an authenticated
>   fix yet. The Swift verifier was checked on the Mac by replaying a real S22 session (47 tags authenticated, 0 failed),
>   and, with the in-app *Session Log Replay* (2026-12-18), by replaying the iPad session of 2026-12-11: DSM-KROOT
>   verified and first authenticated fix at 15:32:14 UTC, as in the field.

## 1. Which project

| Project | Use it? | What it has |
| :--- | :--- | :--- |
| **`trisat_mac/TRISAT.xcodeproj`** | **Yes** | **TRISAT Mac**: live OSNMA, authenticated position, session log and direct USB from the shared sources, plus the desktop features of §8. |
| `trisat_ios/TRISAT.xcodeproj`, destination **My Mac** | Also works | The iPhone and iPad app on the Mac: the same engine and screens without the desktop features. |

They are two apps for macOS (different bundle identifiers) and share the session logs and the public keys. Open only one
at a time: a serial port and UDP `:9090` accept one program.

## 2. Requirements

- A Mac (Apple Silicon or Intel) with a recent Xcode. No M-series chip, no paid developer account and no driver are
  needed for USB on the Mac.
- A u-blox receiver with native USB (ZED-F9P), or a Geneq SXblue (FTDI), and an active GNSS antenna.

## 3. Build and run

In Xcode: open `trisat_mac/TRISAT.xcodeproj`, pick the **TRISAT** scheme and the **My Mac** destination, then Run
(Cmd+R). From the terminal:

```bash
xcodebuild -project trisat_mac/TRISAT.xcodeproj -scheme TRISAT -destination 'platform=macOS' build
```

The Mac app is not sandboxed (`ENABLE_APP_SANDBOX = NO`), so it can open `/dev/cu.*` serial ports. Allow
**Location** when asked (used for the comparison with the Mac's own location and in *Internal + TLE* mode).

## 4. Connect the receiver

### Direct USB (recommended)

1. Plug the ZED-F9P into the Mac. It appears as `/dev/cu.usbmodem*` (USB CDC, no driver needed).
2. In **Settings**, select the **📡 Bluetooth/External** mode.
3. In the **Plug & Play USB CDC-ACM & Serial Ports (/dev/cu.*)** section, pick the port and connect. The section shows
   `Connected to: … (115200 bps)`, the receiver firmware (`UBX-MON-VER`) and counters for Galileo E1 SFRBX pages,
   CRC-OK pages, pages with OSNMA bits and RAWX epochs.
4. On connection TRISAT enables NMEA, `UBX-RXM-SFRBX` and `UBX-RXM-RAWX` on the receiver (RAM only).

An SXblue on its FTDI adapter appears as `/dev/cu.usbserial*`; it gives NMEA but no Galileo pages for OSNMA.

### Over the network (UDP `:9090`)

Select the **🌐 UDP** mode. Sources: the ESP32 access point `TRISAT-GNSS`, the Windows app's *Relay COM Stream to
Wi-Fi UDP :9090*, or `trisat_hw/zed_f9p/f9p_bridge.py` (its binary `RAW:` datagrams carry SFRBX and RAWX, which the app
decodes). Details: [`IPAD_IPHONE_GUIDE.md`](IPAD_IPHONE_GUIDE.md) §3.

## 5. Load the public key

**Settings → OSNMA Trust Anchors (public key)**: **Download from trisat.jreyes13.net** (accepted only if the public key is
a leaf of the Merkle tree whose root is built into the app) or **Select key files (XML)** (Merkle Tree and Public Key
together). The keys stay on the Mac. See [`OSNMA_KEYS_GUIDE.md`](OSNMA_KEYS_GUIDE.md).

## 6. Reach the authenticated position

1. Put the antenna outside with a clear view of the sky.
2. **Threats → Live OSNMA Verification** lists the KROOT, TESLA key, tag and ephemeris events. Expect the
   DSM-KROOT a few minutes after the first Galileo pages.
3. **Signal → OSNMA-Authenticated Position (Galileo)** turns green with the fix. It needs 4 authenticated Galileo
   satellites with E1 C/N0 ≥ 35 dB-Hz, or ≥ 30 dB-Hz with *Accept weaker signals (30 dB-Hz)* in **Settings → OSNMA Trust
   Anchors** (less accurate; untested live). A fix that used a signal below 35 dB-Hz is amber `… · APPROXIMATE`, never
   green, and its log line says `min C/N0 30 dB-Hz · weak signals used: …`.
4. Keep the Mac's clock on automatic time: TESLA keys are rejected if it is more than 30 s off.

## 7. Session logs

Every run writes `~/Documents/TRISAT/Logs/YYYYMMDD_HHMMSS_TRISAT.log` (local start time in the name, UTC in each line),
in the same format as Windows, Android and the iPad. The website's **Logs** tab analyses it in the browser. Look for
`[OSNMA] KrootVerified` and `[AUTH-PVT] FIRST authenticated Galileo fix of the session`.

**Replay a log in the app:** *Settings > Session Log Replay* plays any TRISAT session log (Mac, iPad, Windows) back
through OSNMA, the start lights and the authenticated position with the log's own clock, at up to 60×. Replayed data is
labelled REPLAY and is not written to the session log. Android logs replay too since 2026-12-21; before, their
navigation pages were ignored. See *Settings Tab* in [`USER_MANUAL.md`](USER_MANUAL.md).

`[CLOCK]` lines record clock jumps; macOS does not tell the app the offset or uncertainty, so they say "unknown" (F18).
With 4 or 5 satellites the green text
adds that the pseudoranges were not checked, or only partly (an error of 100 m can go unnoticed, F05). If Galileo
broadcasts "Don't use", earlier authentications are discarded (F19).

## 8. Only in TRISAT Mac

- **Receivers:** add serial ports (type of receiver and speed) or UDP ports next to the main receiver. Each one has its
  own OSNMA verifier, so one receiver never authenticates another's data. The distances to the reference receiver use
  only positions of the same instant and include the real distance between the antennas. Two receivers that agree do not
  prove that the position is genuine. A u-blox added here gets its messages switched on in RAM only.
- **SXblue next to a ZED-F9P:** the SXblue's USB has no serial port on the Mac. Run
  `trisat_hw/sxblue/run_bridge.sh --udp-port 9091` (it asks for the administrator password) and press **Listen** on 9091.
- **Tools for the main receiver:** restore the ZED-F9P's factory settings, or switch on the SXblue's messages. Both are
  saved in the receiver and ask for confirmation first.
- **SDR & SBF:** starts and stops the dual-HackRF engine and the Septentrio SBF replay, shows their web page in the
  window, and has the RTL-SDR interference monitor beside them. The Python packages of `trisat_sdr/requirements.txt` are
  needed.
- **Logs:** analyzes many session logs at once, each in its own process (up to 512 MB each; the replay on screen reads
  less). From Terminal: `"TRISAT Mac.app/Contents/MacOS/TRISAT Mac" --session-report FILE` prints the same result as JSON.
- **Predicted sky from another place:** in UDP mode, while the sky is predicted, a menu in the header moves the
  observer. The place is never shown as a position.

## 9. Troubleshooting

| Symptom | Likely cause and fix |
| :--- | :--- |
| No port in the list | Check `ls /dev/cu.*` in Terminal; try another cable (charge-only cables have no data lines). |
| Port opens but counters stay at 0 | Another program (u-center, `f9p_bridge.py`, a terminal) holds the port; close it. |
| NMEA but no Galileo pages | No sky view, or the receiver does not track Galileo; `trisat_hw/zed_f9p/f9p_factory_reset.py` resets it. |
| Tags verified but `NO FIX … weak, below 35 dB-Hz` | Signal quality: improve the sky view, or use the 30 dB-Hz mode. |
| *Receivers* says a port is in use | It is the main receiver, or it is already in the list. |

## 10. Known limitations

- No live field test of the Mac build yet (see the status box).
- Receivers added in *Receivers* are not written to the session log; only the main receiver is.
- The RTL-SDR interference monitor needs an rtl_tcp server (for example `rtl_tcp` from librtlsdr on the Mac); it has
  only been tested against a simulated server.
