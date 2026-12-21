# TRISAT on Linux: build, connect a receiver, reach an authenticated position

This guide covers the Linux desktop app in `trisat_linux/` (.NET, Avalonia 11, X11 or Wayland). It shares the OSNMA
and position engine (`Trisat.Core`) with Windows. Architecture: [`trisat_linux/README.md`](../trisat_linux/README.md).

> **Status:**
> - **Assisted OSNMA switched off (2026-12-21):** the reference server and client controls are hidden in Threats and
>   the app never starts the server on `:8095` or contacts one. Live OSNMA verification with the public key files and
>   the GST clock are unchanged. Switch: `AssistedOsnmaFeature.Enabled` in `Trisat.Core/Services/TrisatAssistClient.cs`.
> - **Tested:** the unit tests (`Trisat.Core.Tests` + `Trisat.Linux.Tests`) passed on Ubuntu up to 2026-12-08.
> - **Not tested live on Linux:** no Linux session has verified a DSM-KROOT or produced an authenticated fix. The
>   RAWX reading and the authenticated position were added on 2026-12-15 without a compiler (no .NET on the Mac used):
>   run `dotnet test trisat_linux/TrisatLinux.sln` first.
> - **Cockpit and themes (2026-12-21):** tabs are now Cockpit · Signal · Threats · SDR & SBF Tools · Settings, with the
>   speed and signal ring, the OSNMA start lights and the five tiles. The header **Theme** button cycles Auto · Day ·
>   Dark · Night (red), saved in `~/.config/trisat/theme`. Built and checked with window snapshots on macOS (.NET 8),
>   not yet on a Linux desktop.
> - The engine is the same as on Windows, where it reached an authenticated fix live (see
>   [`WINDOWS_GUIDE.md`](WINDOWS_GUIDE.md)).

## 1. Requirements

- Ubuntu 22.04, 24.04 or 26.04 (other distributions should work with the .NET SDK).
- .NET SDK: `sudo apt install -y dotnet-sdk-10.0` on Ubuntu 26.04, `dotnet-sdk-8.0` on 22.04/24.04.
- Optional: `python3` for the **SDR & SBF Tools** tab; `gpsd` or GeoClue2 for Mode 0.
- A u-blox receiver with native USB (ZED-F9P), a Geneq SXblue or the ESP32 bridge; an active GNSS antenna.

## 2. Serial port access (once)

```bash
sudo usermod -aG dialout "$USER"
sudo cp trisat_linux/scripts/99-trisat-gnss.rules /etc/udev/rules.d/
sudo udevadm control --reload-rules && sudo udevadm trigger
```

Log out and back in so the `dialout` group applies. Without it the port opens only with `sudo`.

## 3. Build and run

```bash
dotnet test trisat_linux/TrisatLinux.sln
dotnet run --project trisat_linux/Trisat.Linux/Trisat.Linux.csproj
```

Install as a desktop app (`~/.local/bin/trisat` and an Application Menu entry):

```bash
./trisat_linux/scripts/install-desktop.sh
```

## 4. Connect the receiver

1. Plug in the ZED-F9P. It appears as `/dev/ttyACM*` (also under `/dev/serial/by-id/`). TRISAT identifies it from
   sysfs (VID `1546`).
2. Tab **Settings**: set **Mode 1 · External Hardware (/dev/tty* / BLE / UDP)**.
3. **Refresh**, pick the port and connect. **Configure ZED-F9P** enables NMEA, `UBX-RXM-SFRBX` and `UBX-RXM-RAWX`;
   **ZED-F9P Factory Reset** erases the receiver's saved settings.
4. Optional: **Relay TTY Stream to Wi-Fi UDP :9090** for phones and tablets on the same network.

Other sources: Geneq SXblue (`/dev/ttyUSB*`, 19200 bps; NMEA only), the ESP32 bridge over BlueZ BLE (paced, OSNMA
incomplete) or over Wi-Fi (UDP `:9090`). On the bridge's network the app sends
`TRISAT_PING` to `192.168.4.1` every 5 s, so an iPhone or phone registering with the bridge no longer cuts this PC
off (builds from 2026-12-21, audit F23; not yet tried with the ESP32).

## 5. Load the public key

Download the current **Public Key** and **Merkle Tree** XML files from the Galileo Service Centre (or the website's
**Downloads** tab). Tab **Threats** → **Load Public Key Files**, pick both files. The public key must be a leaf
of the Merkle tree; there is no built-in Merkle root, so get the files from the GSC. Linux does **not** remember the
files: load them again at every start. See [`OSNMA_KEYS_GUIDE.md`](OSNMA_KEYS_GUIDE.md).

## 6. Reach the authenticated position

Same rules as Windows: antenna outside; keep the clock synchronised (NTP) because TESLA keys are refused beyond 30 s;
**Threats** shows `AUTHENTICATED (LIVE)`; the **Cockpit** shows the Galileo-only position from authenticated
ephemerides and RAWX pseudoranges once 4 authenticated SVs have E1 C/N0 ≥ 35 dB-Hz. The status strip says whether the
position is authenticated right now and, if not, why.

## 7. Logs

Builds from 2026-12-21 write the same session log as Windows (shared `DesktopSessionRecorder`, audit F37): every run
writes `TRISAT/Logs/YYYYMMDD_HHMMSS_TRISAT.log` under the folder .NET reports as Documents (`~/Documents` on most
desktops, otherwise the home folder); the System log shows the path at start-up. Local start time in the name, UTC in
each line. The website's **Logs** tab analyses it in the browser. Look for `[OSNMA] KrootVerified`, `[AUTH-PVT] FIRST
authenticated Galileo fix of the session` and `[AUTH-PVT] NO FIX · …`. Checked by a unit test, not yet on a Linux
desktop.

## 8. Troubleshooting

| Symptom | Likely cause and fix |
| :--- | :--- |
| Port not listed or "permission denied" | `dialout` group and udev rules (§2), then log in again. |
| Port busy | ModemManager may probe `/dev/ttyACM*` (the TRISAT udev rules do not stop it): `sudo systemctl stop ModemManager`. Close `gpsd` if it holds the port. |
| NMEA but no Galileo pages | Press **Configure ZED-F9P**; check the sky view. |
| Tags verified, no fix | Fewer than 4 authenticated SVs at ≥ 35 dB-Hz: improve the sky view. |

## 9. Known limitations

- No automatic key reload, no built-in Merkle root, no published Linux build.
- Fixed 35 dB-Hz floor for the authenticated position.
- Everything after 2026-12-08 is untested on Linux (see the status box).
