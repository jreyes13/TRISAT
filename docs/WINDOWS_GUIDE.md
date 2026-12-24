# TRISAT on Windows: build, connect a receiver, reach an authenticated position

This guide covers the Windows desktop app in `trisat_win/` (.NET 8, WPF). It explains how to build it, connect a
u-blox ZED-F9P, load the public key and reach a **Galileo-only, OSNMA-authenticated position**. The architecture and
the Assisted OSNMA API are in [`trisat_win/README.md`](../trisat_win/README.md) and [`USER_MANUAL.md`](USER_MANUAL.md) §6.

> **Status:**
> - **Subframes with missing pages (2026-12-24):** OSNMA keys and tags are now also taken from them, with the rules of
>   [`OSNMA_PROFILE.md`](OSNMA_PROFILE.md). Checked with the recorded captures and the official vectors, not with a live receiver.
> - **Threats tab corrected (2026-12-22):** earlier builds showed an invented risk percentage, said *NOMINAL / SAFE* and
>   *LOW RISK* when nothing had been checked, and judged the estimated levels of the predicted sky as if received. Each
>   check now gives its own result, *NOT CHECKED* without data, and a failed OSNMA check is always the main alert. The
>   range error was read from the wrong `GST` field, and the ring's accuracy now uses the latitude and longitude errors.
>   Satellites of a silent receiver are dropped after 30 s. The app compiles on a Mac but was not run on Windows.
> - **Predicted sky corrected (2026-12-22):** builds before this date drew the satellites in wrong places (typically 60 to
>   90 degrees off) and with wrong numbers, and fell back to a made-up catalogue. It is now real SGP4 with the numbers
>   receivers use: the median is 0.4 to 0.6 degrees from the angles a ZED-F9P reported in 8 logs. Checked with the shared cases in the tests; the app was built on a Mac, not run on Windows. OSNMA, the authenticated
>   position and the sky sent by a receiver were never affected.
> - **Assisted OSNMA switched off (2026-12-21):** the reference server and client controls are hidden in Threats and
>   the app never starts the server on `:8095` or contacts one. Live OSNMA verification with the public key files and
>   the GST clock are unchanged. Switch: `AssistedOsnmaFeature.Enabled` in `Trisat.Core/Services/TrisatAssistClient.cs`.
> - **Verified live (2026-12-08, ZED-F9P on `COM3`):** DSM-KROOT verified, first authenticated fix 1 s after it
>   (216 s after connecting); replaying that session gave a median of 9 m horizontal (max 18 m) against the receiver's
>   own fix, with 4 SVs on an obstructed terrace.
> - **Not compiled or tested since 2026-12-15:** dummy tags (COP = 0), page-level KROOT collection, the "is my position
>   authenticated?" strip and ADKD 12 (slow MAC) tags were written on a Mac without .NET. Run `dotnet test` first.
> - **Cockpit and themes (2026-12-21):** tabs are now Cockpit · Signal · Threats · SDR & SBF Tools · Settings, with the
>   speed and signal ring, the OSNMA start lights and the five tiles, as on Linux, Android and iOS. The header **Theme**
>   button cycles Auto (follows Windows) · Day · Dark · Night (red). The C# compiled on a Mac against the WPF reference
>   assemblies; the XAML was **not** compiled and the app was **not** run on Windows yet.
> - No Windows build is published on the website yet (`release-info.json` has `"windows": null`): build from source.
> - **RTL-SDR interference monitor (2026-12-21):** optional rtl_tcp client in Settings and an RF card in Threats, in any
>   mode. Core logic and a fake rtl_tcp server are unit-tested; the C# compiled against the WPF reference assemblies on a
>   Mac, the XAML was **not** compiled, and no real dongle was tried on Windows.

## 1. Requirements

- Windows 10 or 11, x64.
- .NET 8 SDK (`winget install Microsoft.DotNet.SDK.8`) or Visual Studio 2022 with *.NET desktop development*.
- Optional: Python 3.12+ on `PATH` for the **SDR & SBF Tools** tab.
- A u-blox receiver with native USB (ZED-F9P), or a Geneq SXblue, or the ESP32 bridge; an active GNSS antenna.

## 2. Build and run

```powershell
dotnet test trisat_win\TrisatWin.sln
dotnet run --project trisat_win\Trisat.Win\Trisat.Win.csproj
```

Single-file executable:

```powershell
dotnet publish trisat_win\Trisat.Win\Trisat.Win.csproj -c Release -r win-x64 --self-contained true -p:PublishSingleFile=true -o trisat_win\publish
```

Or open `trisat_win\TrisatWin.sln` in Visual Studio and press F5.

## 3. Connect the receiver

1. Plug in the ZED-F9P. Windows installs its USB CDC driver by itself; the receiver appears as a `COM` port (Device
   Manager → Ports).
2. Tab **Settings**: set **Mode 1 · External Hardware (COM / BLE / UDP)**.
3. Under **WINDOWS USB / HARDWARE SERIAL PORTS (COM*)**: **Refresh**, pick the port, and connect. Keep
   **Auto-configure u-blox ZED-F9P (NMEA + UBX-RXM-SFRBX)** ticked: TRISAT then enables NMEA, `UBX-RXM-SFRBX` and
   `UBX-RXM-RAWX`. **Configure ZED-F9P** sends it again; **ZED-F9P Factory Reset** erases the receiver's saved settings.
4. Optional: **Relay COM Stream to Wi-Fi UDP :9090** rebroadcasts NMEA, Galileo pages and RAWX to iPhone, iPad, Mac or
   Android on the same network.

Other sources: a Geneq SXblue (COM, 19200 bps, **SXblue Wake-up ($JBIN)**; NMEA only, no OSNMA), the ESP32 bridge over
BLE (**Connect Selected BLE**; paced, so OSNMA is incomplete) or over Wi-Fi (UDP `:9090`). On the bridge's network the app sends
`TRISAT_PING` to `192.168.4.1` every 5 s, so an iPhone or phone registering with the bridge no longer cuts this PC
off (builds from 2026-12-21, audit F23; not yet tried with the ESP32).

### RTL-SDR interference monitor (optional)

An RTL-SDR dongle can watch the 1575.42 MHz band for interference, in any mode and with or without the u-blox. It
does not decode Galileo: it is an independent RF watchdog, the same as on iPad and Android.

1. Install the WinUSB driver for the dongle once with Zadig, and get `rtl_tcp.exe` from an rtl-sdr release for Windows.
2. Plug in the RTL-SDR with a GNSS antenna. If the antenna is active and nothing else powers it, tick **Bias tee**.
3. Start the server: `rtl_tcp.exe -a 127.0.0.1`.
4. In **Settings › RTL-SDR Interference Monitor (rtl_tcp)**, keep `127.0.0.1:1234` (or enter another rtl_tcp host on
   the LAN), set the gain (40 dB by default) and press **Connect to rtl_tcp**.
5. Keep known interference sources off for the first 20 s while the clean-band baseline is learned.

The monitor tunes 1575.42 MHz at 2.048 MS/s with a fixed gain (AGC off) and compares, once per second, the wideband
power, the narrowband peak-to-median ratio and the share of clipped ADC samples with that baseline. **ELEVATED** means a
3 dB rise, a 6 dB narrowband peak or 0.5 % clipping; **INTERFERENCE** means 6 dB, 12 dB or 2 %. While it is connected,
**Threats** shows an RTL-SDR card with the spectrum and the figures, and an INTERFERENCE verdict raises the jamming card
(`RF INTERFERENCE (RTL-SDR)`). Level changes go to the system log as `[RF]` lines and in the session log. The figures are relative,
uncalibrated dB; the monitor never authenticates anything and never feeds the position or the OSNMA status. Use
**Re-learn baseline** only while the band is known to be clean.

## 4. Load the public key

1. Download the current **Public Key** and **Merkle Tree** XML files from the Galileo Service Centre (or the website's
   **Downloads** tab, which mirrors them).
2. Tab **Threats** → **Load Public Key Files**, and pick both files.
3. TRISAT accepts the public key only if it is a leaf of the Merkle tree. Unlike Android and Apple, the Windows app has
   **no built-in Merkle root**, so the trust comes from where you got the files: download them from the GSC.
4. The paths are remembered in `%LOCALAPPDATA%\TRISAT\euspa_keys.json` and loaded again at the next start.

An Assisted OSNMA server (`:8095`) is never a trust anchor: its DSM-KROOT is used only if it verifies against your
local public key. See [`OSNMA_KEYS_GUIDE.md`](OSNMA_KEYS_GUIDE.md).

## 5. Reach the authenticated position

1. Antenna outside with a clear sky view. Optionally **Sync SNTP / GST Clock** in **Threats**: TESLA keys are
   refused when the receiver time and network time differ by more than 30 s.
2. **Threats** shows `AUTHENTICATED (LIVE)` once a tag verifies with a key that chains to a signed DSM-KROOT;
   the event list shows KROOT, keys, tags and ephemerides.
3. **Cockpit → OSNMA-authenticated position (Galileo)** shows the fix: E1+E5b iono-free with 4 dual-frequency SVs,
   otherwise E1 only; 4 authenticated SVs with E1 C/N0 ≥ 35 dB-Hz and pseudorange sigma ≤ 2 m. With 5 or more SVs a
   residual check excludes a faulty one. With 4 or 5 the text adds that the pseudoranges were not checked, or only
   partly (an error of 100 m can go unnoticed, F05). The card's badge is green only when the status strip is. The threshold is fixed at 35 dB-Hz on Windows.

## 6. Session logs

Every run writes `Documents\TRISAT\Logs\YYYYMMDD_HHMMSS_TRISAT.log` (local start time in the name, UTC in each line).
The website's **Logs** tab analyses it in the browser. Look for `[OSNMA] KrootVerified`, `[AUTH-PVT] FIRST
authenticated Galileo fix of the session` and `[AUTH-PVT] NO FIX · …`. `[CLOCK]` lines record the clock's source,
offset and uncertainty after **Sync SNTP / GST Clock**, "unknown" before it (F18). If the disk fills up, the log
stops, the app says so and goes on (F31; tested on a Mac with the shared code).

## 7. Troubleshooting

| Symptom | Likely cause and fix |
| :--- | :--- |
| No COM port | Check Device Manager; try another cable; close u-center or `f9p_bridge.py`, which may hold the port. |
| NMEA but no Galileo pages | Auto-configure was off (press **Configure ZED-F9P**), or no sky view. |
| Pages but no KROOT after 10 min | Check that keys are loaded and current (new keys after a renewal). |
| Tags verified, `NO FIX` with "strong enough signals" | Signal quality: fewer than 4 authenticated SVs at ≥ 35 dB-Hz. Improve the sky view. |
| TESLA keys rejected | PC clock or GST check off by more than 30 s: sync the clock. |
| BLE connected but OSNMA never completes | Expected: the ESP32 paces BLE to 1 page / 1.2 s. Use USB or Wi-Fi. |

## 8. Known limitations

- No published Windows build and no built-in Merkle root or key download button (the Android and Apple apps have both).
- The authenticated position uses a fixed 35 dB-Hz floor (no weak-signal mode).
- Not implemented: MACSEQ (beyond the Annex A self-test), CMAC, DSM-PKR.
- The code changes since 2026-12-15 are untested on Windows (see the status box).
