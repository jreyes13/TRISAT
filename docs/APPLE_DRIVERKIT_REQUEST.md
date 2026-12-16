# Apple request: DriverKit USB transport entitlement (u-blox receivers on iPad)

Status: **draft, not submitted**. The maintainer submits it from the paid developer account.

The iPad USB-C driver runs today with Apple's *development* entitlements, only on registered devices
installed from Xcode. To ship the driver in a TestFlight or App Store build, Apple has to grant the
USB transport entitlement to the team first.

## Where

1. Sign in with the developer account and open <https://developer.apple.com/system-extensions/>.
2. Follow the link to request an entitlement.
3. Request everything the product needs **in one group**: Apple asks for the complete set of entitlements used by one product ([Apple documentation](https://developer.apple.com/documentation/driverkit/requesting-entitlements-for-driverkit-development)).

## Main risk: the vendor ID is not ours

Apple's documentation asks for "your company's hardware vendor ID". TRISAT needs `0x1546`, which belongs to
u-blox AG. We found no Apple statement on whether a third-party vendor ID is accepted. State it openly in
the request, and consider asking u-blox for a short written consent to attach.

## Answers to paste

| Field | Answer |
| :--- | :--- |
| Transport | USB |
| Vendor ID | `0x1546` (5446), u-blox AG |
| Product ID | `0x01A9` (425), ZED-F9P |
| App bundle ID | `com.jreyes13.TRISAT` |
| Driver bundle ID | `com.jreyes13.TRISAT.UbloxDriver` |
| Entitlements, driver | `com.apple.developer.driverkit`, `com.apple.developer.driverkit.transport.usb` |
| Entitlement, app | `com.apple.developer.driverkit.communicates-with-drivers` |

**Device description**

> The u-blox ZED-F9P is a commercially available multi-band GNSS receiver module. It connects over USB as a
> standard CDC-ACM device and sends satellite navigation data (NMEA text and u-blox UBX messages).

**App and driver description**

> TRISAT is a GNSS integrity app. It verifies Galileo OSNMA, the European Union's public authentication
> service for satellite navigation data, to help detect GNSS spoofing. On an iPad with an M-series chip, the user connects
> a u-blox receiver to the USB-C port. iPadOS gives apps no access to USB serial devices, so TRISAT embeds a
> small USBDriverKit extension. The driver claims only the CDC data interface of the receiver, passes its
> data to TRISAT and sends receiver configuration messages. It declines devices from other vendors.

**Relationship with the hardware vendor**

> We are not the manufacturer. u-blox AG owns vendor ID 0x1546. We develop an independent app for customers
> who own these receivers, and we request access only to the product listed above.

## Before a distribution build

- Replace the development wildcard `idVendor "*"` in `trisat_ios/TRISATUbloxDriver/TRISATUbloxDriver.entitlements` with the granted vendor ID (and product ID, if Apple limits it).
- Review `com.apple.developer.driverkit.allow-any-userclient-access`: Apple documents it for macOS only, and it lets any app open the driver. Test on the iPad whether `communicates-with-drivers` on the app is enough without it.
- The second driver personality matches any CDC data interface and declines other vendors in code. Narrow it to vendor `0x1546` for distribution.
- Enable the granted DriverKit capabilities on the driver App ID and create a distribution profile.

## Meanwhile

A first TestFlight build can leave the driver out and use the ESP32 bridge over BLE or Wi-Fi. This build
configuration does not exist yet.
