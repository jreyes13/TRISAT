# TRISAT on iPad, iPhone and Mac — build, install and connect a u-blox receiver

This guide covers the SwiftUI app in `trisat_ios/` (one target for iPhone, iPad and macOS).
It explains how to build and install it from Xcode, and the three ways to feed it a
u-blox ZED-F9P: Wi-Fi UDP (works today), direct USB on a Mac (works today) and direct USB
on an M-series iPad (works today with TRISAT's DriverKit driver and a paid developer account; see
[`USB_DRIVERKIT_IPADOS.md`](USB_DRIVERKIT_IPADOS.md)).

## 1. What the iOS/iPadOS app verifies today

Be clear about this before a field test (AGENTS.md rule 2):

> **Subframes with missing pages (2026-12-24):** OSNMA keys and tags are now also taken from them, with the rules of
> [`OSNMA_PROFILE.md`](OSNMA_PROFILE.md). Checked with the recorded captures and the official vectors, not on a device.

> **New layout on iPhone and iPad (2026-12-24):** the same as Android 2.7: *Home · Navigate · Signal · Security · Log*,
> with Settings and a function search in the header (see "Where everything is" below). The Mac app keeps its earlier
> screens. Checked in simulators only (iPhone 17e, iPhone Duo closed and open, iPad Pro 11"): not yet on
> a device or with a receiver.
>
> **Position of another source (corrected 2026-12-24):** when a replay started, or the source changed, the last live
> position stayed on the screen and could be shown next to the OSNMA result of the log. A replay also filled its sky with
> predicted satellites when the log had none, and "simulated" stayed on after stopping the simulator. All three are fixed,
> also on the Mac. The authenticated position itself was never affected.

> **Assisted OSNMA switched off (2026-12-21):** the Assisted OSNMA card is hidden in Security and the app never
> contacts an Assisted OSNMA server, so the bitwise cross-check row below is unavailable for now. On-device OSNMA
> verification is unchanged. Switch: `AssistedOsnmaFeature.enabled` in `trisat_ios/TRISAT/OsnmaEngine.swift`.

> **Predicted sky corrected (2026-12-22):** builds before this date drew the satellites in wrong places (typically 60 to
> 90 degrees off) and with wrong numbers, and fell back to a made-up catalogue. It is now real SGP4 with the numbers
> receivers use: the median is 0.4 to 0.6 degrees from the angles a ZED-F9P reported in 8 logs. Checked in the iPhone simulator; not yet looked at on a device. OSNMA, the authenticated
> position and the sky sent by a receiver were never affected.

> **DOP and error corrected (2026-12-22):** without a receiver, earlier builds showed made-up DOP values and a made-up
> error of ±0.22 m, and with a receiver the pseudorange error was read from the wrong `GST` field. The DOP is now
> computed from the predicted sky, and what no source gives is shown as "--". The authenticated position was never affected.

> **Threat cards corrected (2026-12-22):** the cards of the Threats tab (now *Security*) reported checks that the app does not make
> (Doppler against the orbits, a clock within 15 ns, HAS corrections, emergency warnings) and an invented risk
> percentage. They now name only the checks made and say *NOT CHECKED* or *NOT AVAILABLE* otherwise.

> **TestFlight builds (2026-12-21):** the TestFlight build configuration ships without the USB-C driver until Apple
> grants the DriverKit entitlement (request `98BRG9AG33`). In those builds the iPad connects to the receiver through
> the ESP32 over Bluetooth or Wi-Fi; the USB section says the driver is not included. Builds installed from Xcode
> keep the driver.
>
> **Background reception (from build 2, not field-tested):** a Bluetooth LE or MFi receiver keeps feeding TRISAT with
> the screen locked or another app in front. Wi-Fi (UDP) and USB reception stop in the background to save battery.

| Capability | Windows (`trisat_win`) | iOS / iPadOS / macOS (`trisat_ios`) |
| :--- | :--- | :--- |
| Receive Galileo I/NAV pages, CRC-24Q check, GST | Yes | Yes |
| OSNMA cryptography (ECDSA DSM-KROOT, TESLA chain, MAC tags) | Yes (`OsnmaLiveVerifier`) | Yes (`OsnmaLiveVerifier.swift`, CryptoKit) — verified live on an iPad Air M4 (2026-12-09 and 2026-12-11) |
| Bitwise 40-bit cross-check against the Assisted OSNMA reference | Yes | Yes (needs internet) |
| Position from OSNMA-authenticated ephemerides (`GalileoPvtSolver`) | Yes (needs UBX-RXM-RAWX) | Yes (`GalileoAuthenticatedPvt.swift`) — needs RAWX: iPad USB DriverKit, Mac USB, ESP32 Wi-Fi UDP (`$PTRSRAWX`), or the Windows/Python relay |

The Swift code is a line-by-line port of the Windows engine, which was verified against
live ZED-F9P captures. On 2026-12-11 the iPad (ZED-F9P on USB-C) verified the DSM-KROOT live
and computed 75 Galileo-only authenticated fixes (median 3.9 m horizontal against the
receiver's own fix); see the status block of [`USB_DRIVERKIT_IPADOS.md`](USB_DRIVERKIT_IPADOS.md).

### Where everything is (iPhone and iPad, since 2026-12-24)

| Tab | What it shows |
| :--- | :--- |
| **Home** | The map, and a panel to drag (or tap) to three heights: state of the position, OSNMA lights, sky, altitude, accuracy and satellites; fully open, the speedometer with the OSNMA state. On an iPad, map and panel side by side |
| **Navigate** | *Instruments* (go to, speed, compass and tilt, tiles) · *Routes* (record GPX, points of interest, saved routes, map background) · *Position* (coordinates, copy, Apple Maps, accuracy) |
| **Signal** | *Satellites* · *Bands* · *I/NAV* (pages and NMEA). Standby with the device location |
| **Security** | *Summary* (checks, geometry, RF monitor) · *OSNMA* (lights, authenticated position) · *Events*. Standby with the device location |
| **Log** | *Session* (this log and the saved ones, to share) · *Replay* |

The header says where the position comes from and whether it is authenticated (tap it for OSNMA), and has the theme, the
search and **Settings**: *Appearance and units*, *Position source*, *Galileo OSNMA keys*, *RF interference monitor*, *About*.
The themes are *Auto · Day · Dark · Night* (red on black) *· Sun* (high contrast); the background of the logo changes with them. In the sky, a filled symbol is in use, a
hollow one is not, green is authenticated by OSNMA, and purple is predicted, not received. The device location counts as
current for 60 s, and says its age after 10 s, because iOS renews it seldom when the device does not move. Unlike Android,
there is no position history. On the Mac the tabs are still *Cockpit · Signal · Threats · Settings*, where the replay and the
keys are in *Settings*.

Since 2026-12-18 a saved session can be played back in the app (*Log › Replay*): OSNMA, the start
lights and the authenticated position run again on the log, with its own clock, labelled REPLAY. Checked on the Mac
with the 2026-12-11 iPad log (same KROOT and first-fix times as in the field); installed on the iPad Air M4 but not
yet tried there.

How to arm it, in **Settings > Galileo OSNMA keys**:

- **Download from trisat.jreyes13.net** (needs internet once). The app fetches
  `downloads/euspa/manifest.json` and the two XML files from the website mirror and accepts
  them only if the public key verifies as a leaf of the Merkle tree **and** the tree root
  equals the root compiled into the app (`EuspaKeyDownloader.pinnedMerkleRootHex`, the
  2025-12-10 PKID 2 tree). The mirror is never a trust anchor. When the GSC publishes a new
  tree the download is refused until the pinned root is updated in the app.
- **Select key files (XML)**: pick both the Merkle Tree and the Public Key files at once
  (from the Galileo Service Centre or the Downloads page of the website; copy them to the
  device with AirDrop, or download them in Safari so they land in Files > Downloads). The
  public key must be a leaf of the Merkle tree.

The files are kept on the device and reloaded at every start. Then:

- **Security > OSNMA** shows "AUTHENTICATED (LIVE)" once an ADKD=0 tag verifies with a TESLA
  key that chains to a DSM-KROOT signed by that key (expect about 4 minutes after the first
  pages), and **Security > Events** lists every KROOT, key, tag and
  ephemeris event.
- The same tab shows the "OSNMA-Authenticated Position (Galileo)" card when UBX-RXM-RAWX
  pseudoranges arrive (see section 3 for which sources carry them).
  With *Accept weaker signals (30 dB-Hz)* on, a fix that actually used a signal below 35 dB-Hz is
  amber `… · APPROXIMATE`, never green (audit F11, 2026-12-21; not yet tested live).
  A green position with 4 satellites says that nothing checked the pseudoranges, and with 5 that the check is limited:
  an error of 100 m can go unnoticed (F05).
- If Galileo broadcasts the OSNMA status "Don't use", earlier authentications are discarded (F19; tested with the
  official vectors on a Mac, never seen live).
- The session log's `[CLOCK]` lines record clock jumps; iOS does not tell the app the offset or uncertainty of its
  clock, so they say "unknown" (F18). Android session logs replay on iPad and iPhone too since 2026-12-21.

## 2. Build and install from Xcode

Requirements: a Mac with a recent Xcode, an Apple ID added in Xcode
(**Xcode > Settings > Accounts**), and the iPad or iPhone.

1. Open `trisat_ios/TRISAT.xcodeproj`.
2. Select the **TRISAT** target > **Signing & Capabilities**. Keep *Automatically manage
   signing* on and pick your team (the project uses team `LT5ANEE9LF`; change it if you sign
   with another account). With a free Apple ID the app expires after 7 days; with the paid
   Developer Program it lasts one year.
3. Connect the iPad/iPhone with a cable and trust the Mac on the device.
4. On the device, turn on **Settings > Privacy & Security > Developer Mode** (it reboots).
5. In Xcode pick the device as the run destination and press **Run** (Cmd+R).
6. The first time, iOS may say the developer is untrusted: open
   **Settings > General > VPN & Device Management**, select your certificate and trust it.
7. When the app starts, allow **Location**, **Bluetooth** and **Local Network**. Without the
   Local Network permission iOS silently drops the UDP packets.

Command-line check without a device:

```sh
xcodebuild -project trisat_ios/TRISAT.xcodeproj -scheme TRISAT -sdk iphonesimulator build
```

After the first install over cable, Xcode can also deploy over the network
(**Window > Devices and Simulators > Connect via network**).

## 3. Connect the u-blox over Wi-Fi (iPhone and any iPad)

In the app open **Settings > Position source** and select **Wi-Fi (UDP)**. The app listens on UDP port
**9090** on all interfaces. Pick one of these sources:

### Option A — ESP32 access point (field use, no laptop)

`trisat_hw/esp32/esp32_hybrid_bridge/esp32_hybrid_bridge.ino` on an ESP32 wired to the
SparkFun GPS-RTK-SMA ZED-F9P over **hardware SPI at 2 MHz** (`D_SEL` closed):

| Wire Color | ESP32 Pin | ZED-F9P Pin | Signal |
| :--- | :--- | :--- | :--- |
| Black | `GND` | `GND` | Ground |
| Red | `3V` | `3V3` | 3.3 V power |
| Green | `GPIO 33` | `CS` | SPI Chip Select |
| Orange | `GPIO 23` | `RX / MOSI` | SPI MOSI |
| White / Grey | `GPIO 19` | `TX / MISO` | SPI MISO |
| Pink | `GPIO 18` | `SCK` | SPI Clock (`2 MHz`) |

1. Flash the current firmware (Partition Scheme: **Huge APP**, Upload Speed: **115200** on CH340).
   On boot it configures the ZED-F9P SPI port for 1 Hz NMEA + `UBX-RXM-SFRBX` + `UBX-RXM-RAWX`.
2. Join the Wi-Fi network **TRISAT-GNSS** (password `trisat4ever`) from the iPhone/iPad (up to 4
   concurrent devices).
3. Select **UDP** mode in TRISAT. The app registers its unicast IP with `TRISAT_PING` and receives
   unpaced NMEA, every Galileo E1 I/NAV page (`$GALINAV`, word type from bits 29..24, `sigId 0/1`
   only), and Galileo-only `UBX-RXM-RAWX` epochs (`$PTRSRAWX`, capped at 22 measurements / 11
   dual-frequency SVs to stay under 1460 B without UDP fragmentation).

This network has **no internet**. Live OSNMA cryptography and the authenticated Galileo position
run completely offline using the local key XML files. iOS usually keeps mobile data for internet
traffic while joined to a Wi-Fi network without internet, so on an iPhone with mobile data the
optional bitwise cross-check can still reach the Assisted OSNMA server. On a Wi-Fi-only iPad it
cannot.

### Option B — Windows laptop running TRISAT (home or office Wi-Fi)

1. Connect the ZED-F9P to the laptop by USB and connect in TRISAT for Windows.
2. Tick **Relay COM Stream to Wi-Fi UDP :9090**. Windows rebroadcasts NMEA, `$GALINAV`
   (E1, 32-byte SFRBX hex with the CRC-checked word type), `$GALE5` (E5b, ignored by iOS)
   and `$PTRSRAWX` (the UBX-RXM-RAWX payload with only its Galileo measurements, hex).
3. Put the iPhone/iPad on the same Wi-Fi network and select **UDP** mode.

The device keeps its internet connection and receives everything it needs for both the
OSNMA authentication and the authenticated position. The laptop does the same work
independently, so this is the best setup for comparing both apps (Windows session log
against the iOS "Live OSNMA Verification" card). Some routers isolate Wi-Fi clients or block broadcast; if nothing
arrives, try a phone hotspot or another router.

### Option C — `f9p_bridge.py` on a Mac/Linux/Windows computer

`trisat_hw/zed_f9p/f9p_bridge.py` enables SFRBX and RAWX on the receiver and broadcasts NMEA as text and each UBX frame
as a binary `RAW:` datagram on UDP `:9090`. The app decodes those datagrams (`GnssTelemetryBridge.swift`), so live OSNMA
and the authenticated position work over this path too.

### Do I need internet?

- **Receiving and showing data:** no.
- **Real OSNMA cryptography** (Windows and iOS): no. The trust anchors are the local
  XML files (Public Key and Merkle tree). The device clock must be within 30 s of GST for
  the TESLA keys to be accepted; a phone whose clock was synchronised by the network
  recently is fine.
- **Bitwise cross-check** (iOS today): yes, it compares against the Assisted OSNMA server.
- **TLE orbits** in *Internal + TLE* mode: yes, from CelesTrak, once; the last download is kept.

## 4. Direct USB

### Mac (Apple Silicon M-series or Intel)

The Mac app (`trisat_mac`) reads the receiver directly (`/dev/cu.usbmodem*`), with live OSNMA and the
authenticated position. No driver is needed. See [MAC_GUIDE.md](MAC_GUIDE.md).

### iPad with an M-series chip (M1, M2, M4 or later)

TRISAT includes a DriverKit driver for u-blox receivers on USB-C. It needs a paid Apple Developer Program account and
an install from Xcode, and it reached a Galileo-only authenticated fix on an iPad Air M4 on 2026-12-11. iPhones and
A-series iPads cannot load DriverKit drivers; use Wi-Fi. Full guide: [USB_DRIVERKIT_IPADOS.md](USB_DRIVERKIT_IPADOS.md).

## 5. Field checklist for an iPhone/iPad test

1. Load the key XML files once in **Settings > Galileo OSNMA keys** (they stay on the
   device). The bitwise check is optional and needs internet.
2. Flash the current ESP32 firmware (Option A) or tick the Windows relay (Option B).
3. Join the right Wi-Fi network, open TRISAT, select **Settings > Position source > Wi-Fi (UDP)**.
4. Allow Local Network access when asked. If you denied it earlier, enable it in
   **Settings > Privacy & Security > Local Network > TRISAT**.
5. Check the NMEA terminal in **Signal > I/NAV** for `$GALINAV` lines and the packet
   counter in **Settings > Position source**.
