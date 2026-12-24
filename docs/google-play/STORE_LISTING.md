# Google Play: listing and forms (draft)

Draft texts for the maintainer to paste into Play Console. Nothing here has been submitted.

## Listing

**App name** (30 characters at most): `TRISAT: Galileo OSNMA`

**Short description** (80 at most):

> Checks Galileo navigation data with OSNMA. GNSS signals, receivers and logs.

**Full description** (4000 at most):

> TRISAT shows the satellites your phone receives and checks whether the navigation data of Galileo is authentic, using
> OSNMA, the open authentication service of Galileo.
>
> WHAT IT DOES
> • Verifies OSNMA on your phone, with the official public key: signature, TESLA key chain and tags.
> • Computes a Galileo-only position from authenticated navigation data, and shows it apart from the ordinary position.
> • Shows satellites, signal levels, a sky plot, speed, heading and a map.
> • Looks for signs of jamming and spoofing. Each check gives its own result, and says "not checked" when there is no data.
> • Reads u-blox receivers with a native USB port (ZED-F9P, NEO-M8), or the TRISAT ESP32 bridge over Wi-Fi.
> • Records routes and session logs, and replays a log on the phone.
>
> GOOD TO KNOW
> • OSNMA with the phone alone needs a GNSS chip that reports Galileo navigation messages. Many phones do not. An external
>   receiver works without it.
> • The first check takes several minutes with a clear view of the sky.
> • OSNMA protects the navigation data, not the distance measurements. An authenticated result does not prove that the
>   position is free from spoofing.
> • TRISAT is not certified for navigation. Do not use it where safety depends on it.
> • It includes a simulation mode, always marked as such.
>
> No accounts, no ads, no analytics. TRISAT is an independent project, not an official app of any public body.
> Map data © OpenStreetMap contributors.

**Category:** Tools. **Images** in [`images/`](images/): icon, feature graphic and five phone screenshots (1080 × 1920) on the
emulator: *Home* open, *Navigate*, *Signal*, *Security* and *Home* with the map. The two of *Home* are of v2.7.4, the
others of v2.7.0, whose screens have not changed. No real position appears: the location of *Home* is a test one in
Fuentecén (Burgos), its satellites are recorded ones, its OSNMA result is a replay and says so, and those of *Signal* and *Security* are marked *PREDICTED* and *SIMULATED*.

## Data safety form

Not needed while the app is only on the internal testing track. Needed for closed, open and production tracks.
Google counts data as *collected* when it leaves the phone.

| Question | Proposed answer | Why |
| :--- | :--- | :--- |
| Collects or shares data? | Yes: location | The map tile requests tell OpenStreetMap the area on screen. Google does not say whether tile requests count; declaring them is the cautious answer |
| Precise or approximate? | Both | Zoomed in, the screen covers less than the 3 km² that Google calls approximate |
| Optional? | Yes | The map background can be turned off |
| Purpose | App functionality | |
| Encrypted in transit? | Check before answering | Map tiles use HTTPS, but the optional Bluetooth stream sends the position without encryption |
| Can users ask for deletion? | No | The developer holds no data of theirs |

## Other declarations

- **Ads:** none. **Account needed:** no. **Audience:** adults; not aimed at children.
- **App access:** everything is open; the reviewer needs no login or receiver (simulation mode).
- **Background location and foreground service:** not used.
