# Apple request: DriverKit USB transport entitlement (u-blox receivers on iPad)

Status: **submitted 2026-12-19**, request ID `98BRG9AG33`, waiting for Apple's answer. Submitted by the maintainer
from the paid developer account (team `LT5ANEE9LF`) with: *DriverKit Entitlement* > *USB Transport*, USB Vendor ID
`5446` (decimal for `0x1546`; the form takes a decimal integer), and the description in English below (u-blox only).
*Serial* and *UserClient Access* (macOS) were not requested. Other vendors (RTL-SDR, HackRF, Pluto, Septentrio) are
left for separate requests once their drivers work with development entitlements.

The iPad USB-C driver runs today with Apple's *development* entitlements, only on registered devices
installed from Xcode. To ship the driver in a TestFlight or App Store build, Apple has to grant the
USB transport entitlement to the team first.

## Where

1. Open the request form directly: <https://developer.apple.com/contact/request/system-extension/> and sign in
   with the developer account (the sign-in page returns to the form). Do not start from
   `developer.apple.com/system-extensions/`: since 2026 it redirects to the DriverKit documentation, which links
   back to it, so it loops.
2. Request everything the product needs **in one group**: Apple asks for the complete set of entitlements used by one product ([Apple documentation](https://developer.apple.com/documentation/driverkit/requesting-entitlements-for-driverkit-development)).

## Main risk: the vendor ID is not ours

Apple's documentation asks for "your company's hardware vendor ID". TRISAT needs `0x1546`, which belongs to
u-blox AG. We found no Apple statement on whether a third-party vendor ID is accepted. State it openly in
the request, and consider asking u-blox for a short written consent to attach.

## Checked against Apple's page (2026-12-19)

Compared with *Requesting Entitlements for DriverKit Development* (developer.apple.com/documentation/driverkit):
- **One group:** the three entitlements below go in one request, as Apple asks. The provisioning profile can select only one DriverKit group.
- **Vendor ID:** Apple still asks for "your company's hardware vendor ID"; the risk below stands.
- **System Extension capability:** Apple's page says the installing app needs it, but that is the macOS activation path. On iPadOS the driver ships inside the app and the user enables it in Settings (Apple's DriverKit overview: "In iPadOS, the system automatically discovers and upgrades drivers along with their host apps"), and the macOS app talks to the receiver over serial, not a driver. Do not request it.
- **`allow-any-userclient-access`:** Apple lists it as macOS only. The iPadOS equivalent, *DriverKit Allow Third Party User Clients*, is for apps of other teams; TRISAT's own app only needs *Communicates with Drivers*. Neither is requested; remove the macOS key before a distribution build (see below).

- **`transport.usb` is a list of USB descriptor filters** (`idVendor`, `idProduct`, `idProductArray`, `idProductMask`, `bInterfaceClass`, …). Apple grants it with the values in the request, and every personality in the driver's `Info.plist` must fall inside them. The second personality (any CDC data interface, `bInterfaceClass` 10) needs `idVendor` 5446 added for distribution.
- **No `family.serial`:** that entitlement is for SerialDriverKit drivers that publish a serial port. The TRISAT driver is a plain USBDriverKit driver with its own user client, so it is not requested.

## Answers to paste

| Field | Answer |
| :--- | :--- |
| Transport | USB |
| Vendor ID | `0x1546` (5446), u-blox AG |
| Product ID | `0x01A9` (425), ZED-F9P. If the form allows it, ask for the whole vendor (`idVendor` only) so other u-blox receivers work too; otherwise an `idProductArray`. Check other product IDs on a real device (`ioreg -p IOUSB -l` on a Mac) before adding them. |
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

A first TestFlight build leaves the driver out and uses the ESP32 bridge over BLE or Wi-Fi: archive with the
**TestFlight** build configuration (`TRISAT_EMBED_USB_DRIVER = NO`, no DriverKit entitlement, USB section shows
"This build does not include the USB-C driver"). Debug and Release still embed the driver.
