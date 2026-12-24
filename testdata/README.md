# Shared test data

Captures and key files that more than one test suite replays. They live here, outside any platform folder, so moving
or renaming one platform's tests never breaks another platform (audit F38). `SHA256SUMS` pins every file; CI checks it
before the tests run.

## Who reads what

| Suite | How it finds the files |
| :--- | :--- |
| .NET Core (`trisat_win/Trisat.Core.Tests`, also run by `trisat_linux/TrisatLinux.sln`) | The `.csproj` copies `testdata/osnma/**`, `testdata/pvt/*.csv` and `testdata/tle/*.csv` next to the test assembly as `Fixtures/` |
| Android (`trisat_android/src/test`) | `../testdata` or `testdata`, whichever exists (Gradle runs from the module or the root) |
| Web certifier (`trisat_web/tests/test_trajectory.py`) | `ROOT_DIR / "testdata" / "osnma"` |
| iOS/iPadOS/macOS (`trisat_ios/Tests`) | From the path of the test source |

## Inventory

All captures in `osnma/` are real broadcast Galileo E1-B navigation data with no receiver position in them (the I/NAV pages carry
satellite orbits, not where the receiver was). The EUSPA files are the public OSNMA trust anchors as published by
EUSPA; the same bytes are served by the website under `trisat_web/public/downloads/euspa/`.

| File | Origin | Format | Expected results (asserted by the tests) |
| :--- | :--- | :--- | :--- |
| `osnma/OSNMA_PublicKey_20251210100000_newPKID_2.xml` | EUSPA GSC, public key PKID 2, valid from 2025-12-10 | EUSPA XML | Compressed P-256 key `0221…95FC99`, PKID 2, Merkle leaf 1 |
| `osnma/OSNMA_MerkleTree_20251210100000_newPKID_2.xml` | EUSPA GSC, Merkle tree for the same key | EUSPA XML | Root `832E15ED…F842F04E` at level 4; the public key is a verified leaf |
| `osnma/zedf9p_e1b_sfrbx_live.csv` | u-blox ZED-F9P on USB to a PC, 2026-12-07, 270 s, 6 satellites. The PC clock ran about 7.7 s ahead of GNSS time | `arrival_unix_ms,svid,<8 little-endian words hex>` (UBX-RXM-SFRBX) | Signed DSM-KROOT verifies with PKID 2; at least 7 TESLA keys and 20 tags verified, 0 failed (31 tags with incomplete subframes: Android, certifier); at least 4 authenticated ephemerides. Without the public key: tags are consistent but never authenticated. A tampered ephemeris is caught as a tag failure |
| `osnma/s22_zedf9p_inav_e18_dummy_tags.csv` | ZED-F9P on a Samsung Galaxy S22 (TRISAT Android), 2026-12-15. E18 was out of service and broadcast dummy tags | `utc,svid,<29-byte Android I/NAV page hex>` | DSM-KROOT verified; 47 tags verified, 0 failed (51 with incomplete subframes: certifier); E18 dummy tags are reported as dummy, never as tampering, and E18 is never authenticated |
| `osnma/s22_zedf9p_e1b_inav_slowmac.csv` | ZED-F9P on the Galaxy S22 (TRISAT Android), 2026-12-17, 13 minutes | `arrival_unix_ms,svid,<29-byte Android I/NAV page hex>` | DSM-KROOT verified; 70 tags verified, 11 of them ADKD 12 (slow MAC, key of subframe S + 330 s), 0 failed (97 and 17 with incomplete subframes: certifier) |
| `pvt/pvt_cases.csv` | **Synthetic** ranges from the real orbits of the slow-MAC capture, for a made-up receiver at 30 N, 40 E. Written by `pvt/make_pvt_cases.py`, which calculates the answers on its own, apart from the engines | `case,lat,lon,height_m,rcv_tow,gps_week,mode,svid:range_m+…,used,pdop,state,level,error_m` | 228 cases, 192 of them with one range pushed by 100 m. Every engine must give the same satellites, PDOP (±0.002), check result, colour and position error (±5 cm + 0.1 %). 68 green fixes are more than 100 m off, all with four or five satellites: they must carry the "no redundancy" or "limited check" notice |
| `tle/tle_set.csv` | CelesTrak element sets of 2026-12-22 (groups `galileo`, `gps-ops`, `glo-ops`, `beidou`), with the number each satellite has in a receiver | `constellation,number,name,line1,line2`; no number for a spare | 126 satellites; every engine reads the same numbers and refuses a damaged set |
| `tle/tle_cases.csv` | Answers of satellite.js 5.0.0, written by `tle/make_tle_cases.mjs`, for three made-up observers and times from 44 days before to 30 days after the sets | `catalog_number,unix_ms,lat_deg,lon_deg,height_m,teme_x_km,teme_y_km,teme_z_km,azimuth_deg,elevation_deg` | 378 cases; Swift, Kotlin and C# within 10 m and 0.0001 degrees |

The numbers above are the web certifier's assertions; the .NET and Android suites assert the same lower bounds and
statuses. When a verifier change moves one of them, update this table in the same change.

## Required and optional data

- **Required:** everything in this folder. These files are public, small (about 250 KB in total) and every CI run uses
  them. The suites fail, not skip, when one is missing.
- **Optional, never committed:** full session logs from field tests in `field_logs/` (git-ignored, they contain real
  positions). Tests that read them, such as the Android `fieldLog_replaysToAnAuthenticatedFix`, skip when the file
  is absent.

## Tests that need preparation: full disk and large replay (audit F31, F32)

They are skipped, or say `NOT RUN`, unless these variables are set. The full-disk tests refuse a volume of 64 MB or
more. On a Mac:

```bash
hdiutil create -size 8m -fs HFS+ -volname TRISATFULL /tmp/trisat-full.dmg && hdiutil attach /tmp/trisat-full.dmg
export TRISAT_FULL_DISK=/Volumes/TRISATFULL
./gradlew :trisat_android:testDebugUnitTest --tests "*ResourceLimitsTest"
dotnet test trisat_linux/TrisatLinux.sln --filter FullDisk
swift test --package-path trisat_ios --filter testFullDisk
hdiutil detach /Volumes/TRISATFULL
```

`TRISAT_MEASURE_REPLAY=1` imports a 63 MiB log twice in a row and prints the memory (`ResourceLimitsTest`,
`testLargestReplayMemory`). Results on a Mac, 2026-12-21, about 289,000 lines kept:

| Code | Memory kept | Notes |
| :--- | :--- | :--- |
| Android classes on the JVM | about 75 MiB | Fits in heaps of 256 and 512 MiB, both imports. With 96 MiB the import is refused with a message and the app goes on |
| Swift, release build | 200 to 256 MiB, not growing on the second import | 6 s for both imports; it was 40 s before the time parser of this version |

These are not measurements on a phone or an iPad.

## Adding a capture

1. Strip anything that locates a person: keep navigation pages only, no `[RX]` NMEA, `RAWX` or `AUTH-PVT` lines.
2. Put a `#` header line on top that says the receiver, the host, the date, the length and the column format.
3. Add a row to the inventory with the expected results, and the file's hash to `SHA256SUMS`
   (`cd testdata && shasum -a 256 osnma/* pvt/*.csv > SHA256SUMS`).
