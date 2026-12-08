# TRISAT on iPad, iPhone and Mac — build, install and connect a u-blox receiver

This guide covers the SwiftUI app in `trisat_ios/` (one target for iPhone, iPad and macOS).
It explains how to build and install it from Xcode, and the three ways to feed it a
u-blox ZED-F9P: Wi-Fi UDP (works today), direct USB on a Mac (works today) and direct USB
on an M-series iPad (planned, needs DriverKit).

## 1. What the iOS/iPadOS app verifies today

Be clear about this before a field test (AGENTS.md rule 2):

| Capability | Windows (`trisat_win`) | iOS / iPadOS / macOS (`trisat_ios`) |
| :--- | :--- | :--- |
| Receive Galileo I/NAV pages, CRC-24Q check, GST | Yes | Yes |
| OSNMA cryptography (ECDSA DSM-KROOT, TESLA chain, MAC tags) | Yes (`OsnmaLiveVerifier`) | **Not yet** |
| Bitwise 40-bit cross-check against the Assisted OSNMA reference | Yes | Yes (needs internet) |
| Position from OSNMA-authenticated ephemerides (`GalileoPvtSolver`) | Yes (needs UBX-RXM-RAWX) | **Not yet** |

The strongest status the Apple app can show is **BITWISE VERIFIED**. It never shows a
cryptographic "AUTHENTICATED (LIVE)" state. Porting `OsnmaLiveVerifier` and
`GalileoPvtSolver` to Swift (CryptoKit has P-256 ECDSA and HMAC-SHA256) is the next step.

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

In the app open **Settings** and select the **🌐 UDP** mode. The app listens on UDP port
**9090** on all interfaces. Pick one of these sources:

### Option A — ESP32 access point (field use, no laptop)

`trisat_hw/esp32/esp32_hybrid_bridge/esp32_hybrid_bridge.ino` on an ESP32 wired to the
ZED-F9P (GPIO 19 RX2, GPIO 18 TX2, 115200 bps).

1. Flash the current firmware (it was fixed on 2026-12-08: the word type is now read from
   bits 29..24 of SFRBX word 0, and only E1 pages are forwarded).
2. Join the Wi-Fi network **TRISAT-GNSS** from the iPhone/iPad.
3. Select **UDP** mode in TRISAT. Every Galileo E1 I/NAV page is broadcast to UDP :9090
   unpaced (the 1200 ms pacing applies only to BLE), together with the NMEA sentences.

This network has **no internet**. iOS usually keeps mobile data for internet traffic while
joined to a Wi-Fi network without internet, so on an iPhone with mobile data the bitwise
cross-check can still reach the Assisted OSNMA server. On a Wi-Fi-only iPad it cannot.

### Option B — Windows laptop running TRISAT (home or office Wi-Fi)

1. Connect the ZED-F9P to the laptop by USB and connect in TRISAT for Windows.
2. Tick **Relay COM Stream to Wi-Fi UDP :9090**. Windows rebroadcasts NMEA, `$GALINAV`
   (E1, 32-byte SFRBX hex with the CRC-checked word type) and `$GALE5` (E5b, ignored by iOS).
3. Put the iPhone/iPad on the same Wi-Fi network and select **UDP** mode.

The device keeps its internet connection, and the laptop performs the real OSNMA
cryptography and the authenticated position at the same time, so this is the best setup
for comparing both apps. Some routers isolate Wi-Fi clients or block broadcast; if nothing
arrives, try a phone hotspot or another router.

### Option C — `f9p_bridge.py` on a Mac/Linux/Windows computer

`trisat_hw/zed_f9p/f9p_bridge.py` broadcasts NMEA as text but UBX frames as binary
`RAW:` datagrams, which the iOS app does not decode. Only NMEA (position, satellites)
reaches iOS this way; there is no OSNMA data. Use Option A or B for OSNMA.

### Do I need internet?

- **Receiving and showing data:** no.
- **Real OSNMA cryptography** (Windows today, iOS once ported): no. The trust anchors are the
  local EUSPA XML files (Public Key and Merkle tree). The device clock must be correct to
  within the TESLA time tolerance; a phone whose clock was synchronised by the network
  recently is fine.
- **Bitwise cross-check** (iOS today): yes, it compares against the Assisted OSNMA server.
- **TLE orbits** in *Internal + TLE* mode: yes, from CelesTrak.

## 4. Direct USB

### Mac (Apple Silicon M-series or Intel)

The macOS build of the same project already reads the receiver directly:
`MacSerialPortManager.swift` opens `/dev/cu.usbmodem*` (ZED-F9P USB CDC) or
`/dev/cu.usbserial*` and decodes UBX-RXM-SFRBX pages. No driver is needed. Build with the
**My Mac** destination, or use the dedicated `trisat_mac/` project:

```sh
xcodebuild -project trisat_mac/TRISAT.xcodeproj -scheme TRISAT -destination 'platform=macOS,arch=arm64' build
```

The M-series chip is not required on the Mac. It matters only for the iPad (below).

### iPad with an M-series chip (M1, M2, M4 or later) — planned

iPadOS gives apps no access to USB serial devices. The only route is a **DriverKit**
extension (`.dext`) bundled with the app, which Apple supports only on M-series iPads.
iPhones and A-series iPads cannot do this; use Wi-Fi.

What is needed (details in [USB_DRIVERKIT_IPADOS.md](USB_DRIVERKIT_IPADOS.md)):

1. A paid Apple Developer Program membership.
2. A new DriverKit target in `TRISAT.xcodeproj` that matches the u-blox VID `0x1546` and
   opens the CDC-ACM bulk endpoints, plus an `IOUserClient` that passes bytes to the app.
3. The entitlements `com.apple.developer.driverkit`,
   `com.apple.developer.driverkit.transport.usb` (with the VID) and, in the app,
   `com.apple.developer.driverkit.communicates-with-drivers`. Development signing works on
   your own iPad; App Store or TestFlight distribution needs Apple to grant the USB
   transport entitlement.
4. On the iPad, enable the driver once after installing (iPadOS lists app drivers in the
   Settings app; see the activation section of the DriverKit guide).

None of this is in the repository yet. Until it is, use Option A or B over Wi-Fi.

## 5. Field checklist for an iPhone/iPad test

1. EUSPA files are not needed on iOS yet (no crypto); the bitwise check needs internet.
2. Flash the current ESP32 firmware (Option A) or tick the Windows relay (Option B).
3. Join the right Wi-Fi network, open TRISAT, select **UDP** mode.
4. Allow Local Network access when asked. If you denied it earlier, enable it in
   **Settings > Privacy & Security > Local Network > TRISAT**.
5. Check the NMEA terminal in **Signal Processing** for `$GALINAV` lines and the packet
   counter in **Settings > UDP Telemetry Stream**.
