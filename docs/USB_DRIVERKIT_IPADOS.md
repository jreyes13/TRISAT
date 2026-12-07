# iPadOS M-Series (`USBDriverKit`) Direct USB GNSS Guide

This document describes how to connect a **u-blox ZED-F9P** (or other USB CDC-ACM GNSS receiver) directly via USB-C to an **Apple Silicon iPad (M1, M2, M4)** in **TRISAT** using a **DriverKit Extension (`.dext`)**.

> **Important Platform Constraint:**
> - **Supported:** iPad Pro / iPad Air with **M-series chips (M1, M2, M4+)** running iPadOS 16+.
> - **Not Supported:** **iPhone** and A-series iPads do **not** support `USBDriverKit`. They must continue using Bluetooth LE (`TRISAT-GNSS-BLE` via ESP32) or Wi-Fi UDP (`:9090`).

---

## 1. Entitlements: Local Xcode Development vs. App Store

Apple gates USB DriverKit extensions with `com.apple.developer.driverkit.transport.usb`:

### A. Local Development Testing on Your Own iPad M4 (No Apple Approval Needed)
Xcode supports automatic signing for local debugging using a **wildcard string** (`"*"`) for `idVendor`:

**Driver Extension (`.dext`) Entitlements (`TRISATUsbDriver.entitlements`):**
```xml
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>com.apple.developer.driverkit</key>
    <true/>
    <key>com.apple.developer.driverkit.transport.usb</key>
    <array>
        <dict>
            <key>idVendor</key>
            <string>*</string>
        </dict>
    </array>
</dict>
</plist>
```

**Host App Entitlements (`TRISAT.entitlements`):**
```xml
<key>com.apple.developer.driverkit.communicates-with-drivers</key>
<true/>
```
*(Do **not** put `communicates-with-drivers` inside the `.dext` entitlements; it belongs strictly on the host app.)*

### B. Production / TestFlight / App Store Distribution (Requires Apple Approval)
1. Sign in to `https://developer.apple.com/system-extensions` with the Apple Developer account (`LT5ANEE9LF`).
2. Request **DriverKit USB Transport** (`com.apple.developer.driverkit.transport.usb`) specifying u-blox Vendor ID **`0x1546`** (decimal `5446`).
3. Once approved, replace `"*"` with the integer `5446` in the `.dext` entitlements and regenerate distribution provisioning profiles.

---

## 2. Xcode Project Structure (`trisat_ios/TRISAT.xcodeproj`)

Add a new **DriverKit Extension** target to `trisat_ios/TRISAT.xcodeproj`:
- **Product Name:** `TRISATUsbDriver`
- **Bundle Identifier:** `com.jreyes13.TRISAT.UsbDriver`
- **Supported Destinations:** `iPad` (iPadOS only; exclude iPhone from embedding if needed or guard availability with `@available(iOS 16.0, *)` + `UIDevice.current.userInterfaceIdiom == .pad`)
- **Frameworks linked to `.dext`:** `DriverKit.framework`, `USBDriverKit.framework`

### `IOKitPersonalities` in `TRISATUsbDriver/Info.plist`
Match the u-blox USB CDC-ACM Data interface (`bInterfaceClass = 10` / `0x0A`, `idVendor = 5446`):
```xml
<key>IOKitPersonalities</key>
<dict>
    <key>TRISATUbloxGnss</key>
    <dict>
        <key>CFBundleIdentifier</key>
        <string>$(PRODUCT_BUNDLE_IDENTIFIER)</string>
        <key>IOClass</key>
        <string>IOUserService</string>
        <key>IOMatchCategory</key>
        <string>TRISATUsbSerialDriver</string>
        <key>IOProviderClass</key>
        <string>IOUSBHostInterface</string>
        <key>IOUserClass</key>
        <string>TRISATUsbSerialDriver</string>
        <key>IOUserServerName</key>
        <string>$(PRODUCT_BUNDLE_IDENTIFIER)</string>
        <key>idVendor</key>
        <integer>5446</integer>
        <key>bInterfaceClass</key>
        <integer>10</integer>
    </dict>
</dict>
```
*(Verify exact `idProduct` and `bInterfaceNumber` by plugging the receiver into macOS and running `ioreg -p IOUSB -l -w 0 | grep -A 25 -i u-blox`.)*

---

## 3. DriverKit C++ Architecture (`.iig` + `.cpp`)

1. **`TRISATUsbSerialDriver.iig` / `.cpp`:**
   - Subclasses `IOService`.
   - In `Start(IOService *provider)`: casts `provider` to `IOUSBHostInterface`, calls `Open(this, 0, nullptr)`.
   - Iterates descriptors via `CopyConfigurationDescriptor()` / `GetEndpointDescriptor()` to locate **Bulk IN** (NMEA + `UBX-RXM-SFRBX`) and **Bulk OUT** (UBX commands) `IOUSBHostPipe` instances.
   - Allocates `IOBufferMemoryDescriptor` and schedules asynchronous `AsyncIO()` reads via `OSAction`.
   - Calls `RegisterService()` so the Swift host app can discover it.
2. **`TRISATUsbUserClient.iig` / `.cpp`:**
   - Subclasses `IOUserClient` created by `NewUserClient()`.
   - Streams incoming serial chunks to Swift via `IOUserClient` async action / shared `IOMemoryDescriptor` ring buffer, and forwards outgoing UBX configuration bytes from Swift to the Bulk OUT pipe.

---

## 4. Swift Host Bridge (`IpadUsbDriverManager.swift`)

Inside `trisat_ios/TRISAT/`:
1. Uses `IOKit` (`IOServiceGetMatchingService` matching `TRISATUsbSerialDriver`, `IOServiceOpen`) to connect to `TRISATUsbUserClient`.
2. Feeds incoming bytes into the same line/UBX framer used by `MacSerialPortManager.swift` (`F9pStream`-style NMEA + `UBX-RXM-SFRBX` parser).
3. Publishes `onLineReceived` and `onInavFrameReceived` into `GnssViewModel` whenever `selectedMode == 1`.

---

## 5. First-Time Activation on iPad M4

1. Build & run the `TRISAT` scheme on your iPad Pro M4 from Xcode.
2. Connect the u-blox ZED-F9P via USB-C.
3. On the iPad, open **Settings $\to$ Privacy & Security** (or **Settings $\to$ General $\to$ Drivers** / **Settings $\to$ TRISAT $\to$ Drivers**) and toggle **TRISATUsbDriver** ON.
4. Open TRISAT and switch to **Mode 1 (`📡 Bluetooth / External`)** to see live NMEA, Skyplot, C/N0 bars, and Galileo I/NAV frames.
