# Agent handoff log

Shared log between Claude Code, Google Antigravity and the maintainer. Rules: see [`AGENTS.md`](../../AGENTS.md#3-working-together-claude-code--antigravity).

## Active claims

<!-- One line per claim: - YYYY-MM-DD · <agent> · <files or module> · <purpose> -->


## Handoff entries

### 2026-12-24 · Claude Code · Production key checked up to the root (F20), and the official vectors in `cert/`
- **Checked:** the GSC files for PKID 2 and `OSNMA ICA-001`, downloaded by the maintainer, with `trisat_web/euspa_material.py`: key and Merkle tree proved up to the root, not revoked, and identical to the XML files in the repository and on the website. Details in `docs/OSNMA_PROFILE.md`. No trust anchor changed.
- **Changed:** the maintainer keeps `test_vectors` and `production_keys` in `cert/` (git-ignored) instead of `docs/EUSPA/`. The tests of the four platforms look there; with the old path they were skipped without an error.
- **Verified:** the official vectors ran on Android, .NET, Swift and the certifier, 0 failed, none skipped.
- **Not verified:** the root's fingerprint against a second source.

### 2026-12-24 · Claude Code · iOS and Mac: releasing the session log no longer aborts the app
- **Changed:** `SessionLogWriter.swift`. `deinit` closes the file directly instead of through `queue.sync`, which aborted when a queued write held the last reference. Queued writes now keep the writer alive: with the weak reference, the lines still queued at the end were lost.
- **Verified:** new `trisat_ios/Tests/SessionLogWriterTests.swift` (300 logs released with lines queued): crashes with the earlier code, passes now with every line and one closing line in each file. The 41 iOS tests (2 skipped) 12 times in a row, the 7 Mac tests, and the iOS simulator and Mac builds.
- **Not verified:** on a device.

### 2026-12-24 · Claude Code · Android 2.7.5 on the S22, and the certifier deployed
- **Changed:** `versionCode 15` / `versionName 2.7.5` for the OSNMA change below. Installed over 2.7.4 on the S22 (test app `com.example.myapplication`; its logs are kept). The app from Google Play on that phone is still 2.6.2.
- **Deployed:** the certifier's `osnma_verifier.py`, and nothing else. Backup with the database: `backup_2026-12-24_before_incomplete_subframes/`. The service is active, the file on the server is the committed one, and the 10 certificates and 10 PDFs are still there.
- **Not verified:** 2.7.5 with satellites (it starts; the screen was off); the Pixel 6 was not connected; no certificate was issued with the new certifier on the server. Not on the website or Google Play.

### 2026-12-24 · Claude Code · iOS, Mac, Windows and Linux: OSNMA from subframes with missing pages
- **Changed:** `OsnmaLiveVerifier.swift` (iPhone, iPad, Mac) and `OsnmaLiveVerifier.cs` (Windows, Linux) follow the rules of `docs/OSNMA_PROFILE.md`, as Android and the certifier already do.
- **Verified:** 115 .NET tests (official vectors included), 40 Swift tests (2 skipped), 7 Mac tests, the official vectors in Swift (0 failed), the iOS simulator and Mac builds. The three captures give 31, 51 and 97 tags in the .NET, Swift and certifier tests. New tests in both as on Android.
- **Not verified:** any device or live receiver; the Windows and Linux apps themselves were not run.
- **Found, not changed:** `SessionLogWriter.swift` can abort the app. A queued write holds the last reference, `deinit` runs on the log queue and `close()` calls `queue.sync` on that same queue. One of 5 runs of the Swift tests crashed there (`testRecordAndReplayGiveTheSamePosition`); the code is older than this change. Fixed later the same day.

### 2026-12-24 · Claude Code · Certifier: OSNMA from subframes with missing pages
- **Changed:** `trisat_web/osnma_verifier.py` follows the same rules as Android (entry below, `docs/OSNMA_PROFILE.md`), page-order check included. The rule for a green fix (a tag within 300 s) is unchanged. `tools/field_report.py` says that needing 15 of 15 pages applies up to app version 2.7.4.
- **Verified:** the certifier tests, 5 of them new; the official vectors give the same counts. The committed and the new verifier side by side on the field logs: same keys and tags as Android on each phone log compared, no tag lost, none twice, no new failure. Green fixes on 2026-12-24 at 13:58: S22 877 to 1120, Pixel 6 315 to 362; iPad on 2026-12-11: 10 to 74. No other log changed.
- **Tests changed:** the two S22 captures give 51 tags instead of 47, and 97 (17 ADKD 12) instead of 70 (11).
- **Seen, older than this change:** two iPad logs of 2026-12-09 give 10 and 13 failed tags with both verifiers. In the one looked at, the app logged E5b pages as E1, so a new ephemeris word arrives before the E1-B subframe that starts using it.
- **Not verified:** on the server. Not deployed. Deploy with the next Android version or before; certificates already issued keep their registered PDF.
- **Follow-ups:** iOS/Mac and Windows/Linux: entry above.

### 2026-12-24 · Claude Code · Android: OSNMA from subframes with missing pages
- **Changed (Android only):** `OsnmaLiveVerifier.kt` puts the TESLA key together with pages of any satellite and checks each tag as soon as its own pages are there. The rules are in `docs/OSNMA_PROFILE.md`, "Incomplete subframes": a mismatch from an incomplete subframe is inconclusive, never an alarm. New check, also for complete subframes: a page without its own time in a slot where its word type is never sent is not used (a late page in the gap of a lost one gave a false alarm in a test).
- **Verified:** the whole Android suite, with 5 new tests (every subframe incomplete, key page missing everywhere, tampered data, signal replayed late, misplaced pages), and the debug build. The official vectors give the same keys as before. The committed and the new verifier side by side on the 13 field logs above 60 kB: no tag lost, none twice, no failure and no rejected key. Tags on 2026-12-24: Pixel 6 177 to 389 and 0 to 5, S22 390 to 709 and 22 to 53. Four satellites authenticated: S22 at 16:36 after 176 s instead of 236; Pixel 6 at 13:58 after 728 s instead of 786; S22 at 13:58 the same.
- **Not verified:** on a phone; the number of fixes (only the verifier was replayed, not the position).
- **Tests changed:** the ZED-F9P capture gives 31 tags instead of 23 on Android. `PvtCasesTest` keeps the issue of data the cases were calculated with: the verifier now goes on to a newer one of E15.
- **Follow-ups:** the iOS/Mac and Windows/Linux verifiers still need the 15 pages (certifier: entry above). No version change.

### 2026-12-24 · Claude Code · Field-test reports, and the logs of 2026-12-24 explained
- **Changed:** new `tools/field_report.py` (standard library only) and its tests; one row each in `AGENTS.md` and `REPOSITORY_INVENTORY.md`. `python3 tools/field_report.py --lang es --name 2026-12-24_1358 S22=<log> "Pixel 6=<log>"` writes `report.html`, `summary.csv` and `notes.md` (never overwritten) in `field_logs/reports/<name>/`. No coordinates in them. It repeats the OSNMA results of the app; it does not verify them.
- **Pixel 6 without a fix at 16:36 (the open question of the 2.7.4 entry):** missing pages, not an OSNMA fault. Its signal was 3.4 dB lower than on the S22 and only 2 subframes with OSNMA had their 15 pages; both TESLA keys were correct.
- **Finding, code not changed:** `OsnmaLiveVerifier.ingest` uses the MACK of a satellite only when its 15 pages arrived. The TESLA key is in pages 11 to 15 and is the same on every satellite; each tag needs 2 or 3 pages. Offline replay with real HMAC and chain checks, KROOT taken as known, ADKD 0 and 4 tags verified now and with incomplete subframes: 136 to 296 and 0 to 5 (Pixel 6, 13:58 and 16:36), 284 to 502 and 21 to 50 (S22). No tag failed. The Pixel 6 at 16:36 would still have had no fix (2 satellites). The iOS/Mac and Windows/Linux verifiers have the same rule.
- **Also seen, not changed:** the log header has no app version or phone model; recording stops when the app is not in front (86 min gap on the Pixel 6 at 11:39 local; the cause is not in the log, but the app has no foreground service); the S22 clock was 4.4 to 5.3 s behind satellite time and the Pixel 6 2 s ahead (OSNMA accepts 30 s).
- **Verified:** 4 tests of the tool; the report of 13:58 looked at in the browser.
- **Not verified:** the tool with iPad, Mac or u-blox logs.

### 2026-12-24 · Claude Code · iPhone and iPad: the layout of Android 2.7.4
- **Changed (`trisat_ios/`):** new screens *Home · Navigate · Signal · Security · Log*, header with badge, theme, search and Settings (`AppDesign`, `AppComponents`, `AppShell`, `HomeView`, `NavigateView`, `SignalView`, `SecurityView`, `LogView`), the Android colours and the *Sun* theme. `MainTabView` uses `AppShell` on iOS only; the Mac app and the macOS destination keep their screens. The shared cards take the new look through `cardSurface()`, which on the Mac draws the earlier grey. The OSNMA, assisted, NMEA and I/NAV cards are now separate views.
- **Fixed in the shared engine (also Mac):** the last position of a source stayed when a replay started or the source changed (next to the OSNMA result of the log it read as confirmed); a replay without satellites showed a predicted sky as replayed; `isSimulatedTelemetry` stayed on after stopping the simulator.
- **Verified:** 38 iOS tests (6 new) and 7 Mac tests; the iOS simulator build, `trisat_mac` and the macOS destination of `trisat_ios` build. Seen on the iPhone Duo (closed, open) and iPad Pro 11" (both orientations) simulators: the five tabs, the five themes, moving device location, simulator, and a replay made from `testdata/` up to the green state.
- **Not verified:** any device, a receiver, VoiceOver, the TestFlight archive with these files. The Mac windows were built, not looked at.
- **Later the same day:** `AppMark` is now the transparent symbol cut from `AppLogo`, on a background that follows the theme (red symbol in *Night*). In *Night*, *Signal › Bands* is red, because the filter hid its cyan and green; *Signal › I/NAV* says SIMULATED or REPLAY. Looked at on the iPhone 17e simulator (tab bar at the bottom), with the inner tabs and settings not opened before; tests and Mac builds repeated.
- **Installed 2026-12-24** on the iPad Air M4 over the earlier app (Debug, signed, with the USB driver): it starts and keeps the keys and logs. Its screens and the receiver are still to be checked there.
- **Differences from Android:** no position history (this app keeps none); *Navigate › Position* has coordinates and accuracy instead.
- **Follow-ups:** the in-app simulator sends NMEA with fixed checksums, so most sentences are dropped and it gives no position (older than this change). Build number still 2: raise it before the next TestFlight upload.

### 2026-12-24 · Claude Code · Android 2.7.4: the OSNMA state is back in the speedometer
- **Changed (Android only):** 2.7.3 had removed the OSNMA state from the centre of the speedometer as a repeated value; the maintainer wants it there. `Speedometer.kt` shows it under the speed. `versionCode 14` / `versionName 2.7.4`.
- **Verified:** 130 Android tests (2 skipped); debug, release and bundle build. On the Pixel 9 emulator, at 360 dp: not authenticated, caution and authenticated (replay of the log of 2026-12-15); the optimized release build opens every tab without closing.
- **Not verified:** the new speedometer with a position on a phone. On the S22 (updated from 2.6.2) it starts and shows the new Home, without satellites at that moment. On the Pixel 6 (updated from 2.7.3) it starts and keeps its logs; the screen was locked, so the Home was not seen.
- **Field logs of 2026-12-24 (each phone's own chip):** Pixel 6 with 2.7.3, 510 authenticated fixes, the first in its logs; S22, 1465 and 244. In the second session (16:36) the S22 got fixes and the Pixel 6 verified no ephemeris: open.
- **Follow-ups:** the maintainer signs and uploads the bundle (code 14, instead of 13).
- **Video:** `trisat-promo-en.mp4` (not committed) made again with the 2.7.4 Home in its two Home scenes; same voice and length. The satellites in them are a replay, the altitude and speed a test location of the emulator, and the label says both.
- **Video and store screenshots, corrected the same day:** the sky was empty and no satellite was in use, because a replay keeps the satellites live and those of the emulator have no direction. Now the GSV and GSA sentences recorded on 2026-12-15 reach the emulator over UDP `:9090` with a test position in Fuentecén (Burgos), the starting point the maintainer wants in every demonstration. Only NMEA is sent, so nothing reaches the live OSNMA session. All five app scenes of the video and `screenshot-1` and `-5` are new; the label is *RECORDED SATELLITES · TEST LOCATION*. The accuracy reads `---` because the app does not take it from an external receiver.
- **Store screenshots:** `screenshot-1-home.jpg` made again with 2.7.4 (replay, authenticated) and `screenshot-5-home-map.jpg` added.
- **Deployed 2026-12-24** at the maintainer's request: `TRISAT-v2.7.4-debug.apk`, `trisat-latest.apk` and `release-info.json` (backup `-20261224d`); live hashes checked.

### 2026-12-24 · Claude Code · Android 2.7.3: Home without repeated values
- **Changed (Android only), at the maintainer's request:** `SpeedSignalRing.kt` became `Speedometer.kt` (200 dp, speed only). The altitude left the position row for its own tile, in place of the speed; tapping it changes the unit. The position title has the full width, so "Position confirmed by OSNMA" is no longer cut. Fully open, the panel stops below the warning, which used to cover that title. The replay badge has two lines (on 360 dp "REPLAY · AUTH FIX" was cut). `versionCode 13` / `versionName 2.7.3`.
- **No longer on Home:** the mean C/N0 (it is in *Signal*) and the number of authenticated satellites in the ring (the lights and the line under them say it). With the panel at half height the speed is not visible: open it fully or use *Navigate*.
- **Not changed:** iOS, Mac, Windows and Linux keep the ring.
- **Verified:** 130 Android tests (2 skipped); debug, release and bundle build. On the Pixel 9 emulator, the optimized release build: every tab, simulated location at 83 km/h, large text, no crash. The debug build at 360 dp with a replay of the log of 2026-12-15: whole title in one line, green state.
- **Not verified:** on a phone.
- **Deployed 2026-12-24** at the maintainer's request: `TRISAT-v2.7.3-debug.apk`, `trisat-latest.apk` and `release-info.json` (backup `-20261224c`); live hashes checked.
- **Follow-ups:** the maintainer signs and uploads the bundle (code 13). The store screenshots and the video still show Home as it was in 2.7.2.
- **Also:** the redundant worktree `TRISAT-cenit` and its branch `cenit-trial` were deleted at the maintainer's request; everything in them was in `main`.

### 2026-12-24 · Claude Code · EUSPA no longer named in texts people read; promotional video
- **Changed:** the maintainer asked to remove EUSPA everywhere and to write a rule: `AGENTS.md`, project rule 8, with what keeps the old name and why. It completes the change of 2026-12-20: Android, Mac, Windows/Linux city list, SDR pages, website, the certifier's pages (all languages), errors and trajectory PDF text (renderer `2026-12-24a`), guides, store listing. The origin of the keys is now given as "GSC".
- **Log lines:** `[EUSPA] Trust anchors …` is now `[KEYS] Trust anchors …`, and the `[OSNMA-DSM]` line ends in "local public key". No reader in the repository uses those words, so older logs still work.
- **Android 2.7.2 (code 12):** 2.7.1 plus the texts. It replaces the 2.7.1 bundle.
- **Video:** `docs/google-play/video/trisat-promo-en.mp4` (85 s, English, about 37 MB, not committed). Voice: Kokoro-82M `af_bella`, Apache 2.0. Replayed, test and predicted data are labelled; the green position is a replay of the S22 + receiver log of 2026-12-15, verified again by the app; the receiver scene names no brand.
- **Verified:** Android tests (130, 2 skipped) and debug, release and bundle builds; 50 Python tests of the certifier; `npm run build`; 29 SDR tests; 109 .NET tests; the Mac app builds.
- **Not verified:** 2.7.2 on a phone (on the Pixel 9 emulator the debug and the optimized release build open every tab without closing, 2.7.2 keeps the data of 2.7.1, and the keys download from the live mirror); the iOS and WPF builds (texts and comments only); the video has not been listened to by the agent.
- **Deployed 2026-12-24** at the maintainer's request: site, `manifest.json` of the key mirror and certifier (texts only; backup `backup_2026-12-24_before_official_key_texts/`, database included). Checked live: 11 addresses answer 200 without the name, files equal to the build, key hashes match the manifest, service active. Later the same day: `TRISAT-v2.7.2-debug.apk`, `trisat-latest.apk`, `release-info.json` and the page, which now says "Android 7.0 or later (API 24+)" (backups `-20261224b`); live hashes checked. The maintainer signed 2.7.2; the signature was checked.

### 2026-12-24 · Claude Code · Android 2.7.1: two Settings controls that did nothing are gone
- **Changed (Android only):** *GNSS Raw Measurements* and *Detection Sensitivity Level* removed from Settings, with the note about the missing RINEX export that shared a card with the first. The sections are now *Bluetooth bridge* and *Testing*. `versionCode 11` / `versionName 2.7.1`; it replaces the 2.7.0 bundle.
- **Why removed, not connected:** the authenticated position needs the raw measurements, and the alarm limits of `TrustScoringEngine` have not been calibrated with real interference.
- **Verified:** 130 Android tests (2 skipped); debug, release and bundle build. On the Pixel 9 emulator, the optimized release build: both sections and the five tabs, no crash; the debug build starts.
- **Not verified:** on a phone. The website still has v2.7.0.
- **Follow-ups:** the maintainer signs and uploads the bundle (code 11).

### 2026-12-24 · Claude Code · Android 2.7.0: new layout, Pixel 6, APK on the website
- **Changed (Android only):**
  - Tabs *Home · Navigate · Signal · Security · Log*, Settings behind the gear, function search, *Sun* theme. The guide is a design by Raúl; no code of it was used. The TRISAT logo and the English texts stay.
  - Pixel 6 (Broadcom): the 228-bit pages come right-aligned in the 29 bytes. `alignAndroid228` detects it by the spare bits, not by the CRC. Test data: 82 broadcast pages of E28.
  - Receiver clock: `ClockJumpDetector` (250 ns/s change) replaces the fixed 100 ns/s drift limit, which was a constant false alarm on the S22 (about -2900 ns/s).
  - Log lines `[PHONE-CLOCK]` and `[PHONE-SPEED]`. Debug icon with a light background, release icon dark.
- **Published:** `TRISAT-v2.7.0-debug.apk`, `trisat-latest.apk` and `release-info.json` only (backup `release-info.json.bak-20261224`); the page itself was not rebuilt.
- **Verified:** 130 Android tests (2 skipped). The optimized release build on the Pixel 9 emulator: every tab, EUSPA keys, 126 orbits, a replay of the S22 log of 2026-12-17 (202 tags correct, 0 failed, 6.0 m from the receiver; run just before the last three layout fixes, in *Position source*, *About* and *Bands*). The debug APK updates 2.6.x in place. A build with the same layout and fixes on the S22 and the Pixel 6 on 2026-12-23, without closing. Live site: HTTP 200, SHA-256 `163c2fef…add747`, same signer.
- **Not verified:** 2.7.0 with a u-blox or the ESP32; an authenticated position with the Pixel 6 or in open sky; the clock check against false signals; this exact build on a phone.
- **Follow-ups:** the maintainer signs and uploads the bundle (code 10). *GNSS Raw Measurements* and *Detection Sensitivity Level* in Settings do nothing. The Downloads page says "Android 9 to 15 (API 28+)"; the app needs Android 7.0 (API 24) or later.

### 2026-12-23 · Claude Code · Privacy policy live, Android 2.6.2 in the Google Play internal test
- **Changed:** `trisat_web/public/privacy.html` (it was a draft in `docs/google-play/`) uploaded alone with `deploy-claude`; no other file of the site was touched. The maintainer signed v2.6.2 (code 9) with their upload key and uploaded it to internal testing. Store images added in `docs/google-play/images/`.
- **Verified:** the live page answers 200 and has the same SHA-256 as the repository; the home page still answers 200. The signature of the uploaded bundle.
- **Verified by the maintainer:** v2.6.2 installs from Google Play on the S22.
- **Not verified:** the Play build with a receiver on the S22.
- **Follow-ups (maintainer):** policy address, data safety, category, contact and listing in Play Console. Production needs a closed test (12 testers, 14 days).

### 2026-12-23 · Claude Code · Android release build for the Google Play internal test
- **Changed:**
  - Release builds have the ID `net.jreyes13.trisat` (chosen by the maintainer). Debug builds, so the website APK, keep `com.example.myapplication` and still update in place. `targetSdk 36`, `versionCode 9` / `versionName 2.6.2`.
  - `ACCESS_BACKGROUND_LOCATION` removed (never used); Bluetooth is optional; recorded routes and points of interest are left out of the cloud backup; Settings links to `https://trisat.jreyes13.net/privacy.html`, **which does not exist yet**.
  - R8 now optimizes the whole app. With `packageScope` the release build closed on starting (`IllegalAccessError`), which no unit test shows.
  - New `docs/google-play/`: publishing steps, listing and data safety drafts, privacy policy draft with three blanks to fill in.
- **Verified:** 122 Android unit tests (2 skipped), debug APK and release bundle build. The optimized build on the Pixel 9 emulator, before and after a reboot: the four tabs, EUSPA key download, a replay of the S22 log of 2026-12-17 (key and 4 satellites authenticated, position 6.0 m from the receiver's), 126 orbits downloaded, the privacy link. Signing the bundle rehearsed with a throwaway key.
- **Not verified:** on a phone, with a receiver, the Bluetooth bridge, or in Play Console. One "not responding" on the emulator while the Mac was overloaded and going to sleep: the main thread was waiting in Android's `unregisterGnssMeasurementsCallback` on a mode change. It did not happen again; watch for it on phones.
- **Follow-ups (maintainer):** upload key, app in Play Console, privacy policy name and contact, then its deployment. CI does not build the release variant.

### 2026-12-22 · Claude Code · Trajectory certificate: layout, five languages, C/N0 per satellite
- **Changed:**
  - `trisat_web/certifier.py`: the summary card grows with its text (the override notice covered the log SHA-256), the map fills its card, a six-item legend, A/B start and end markers, white paper. The scale bar was wrong when zoomed out (24 px were always drawn, whatever the distance) and tracks too long for zoom 12 were cut: both fixed.
  - New `trisat_web/trajectory_i18n.py`: the trajectory PDF in EN/ES/FR/IT/CS (it was always in English). It must be uploaded with `certifier.py`.
  - `trisat_web/trajectory.py`: `sv_cno_dbhz` (median, lowest and highest E1 C/N0 per satellite) from `[RAWX]` lines, phone text or UBX frames. Older certificates say it was not recorded.
  - The QR is centred in its card and links to the certificate's page (so does the printed address); the signature frame is 150 x 55 points (`SIGNATURE_BOX`).
  - `trisat_web/server.py`: `verify_base_url` must be an address of this certifier (422 otherwise). Before, whoever uploaded a log could put any address in the QR of a signed PDF. None of the 10 certificates on the server used it.
- **Deployed** 2026-12-23 before the commit (backup `backup_2026-12-23_before_trajectory_layout/`, database included); hashes match, service active.
- The footer text sits beside the signature, and the map, skyplot and C/N0 bars take the 50 points it leaves (renderer `2026-12-23a`). Deployed 2026-12-23 as well (backup `backup_2026-12-23_before_footer_layout/`).
- **Verified:** 50 Python and 8 page tests; previews from an S22 and an iPad log, also with the server's DejaVu font. Existing PDFs are not made again.
- **Not verified:** no trajectory certificate issued in production with this version.
- **Street map:** chosen by the maintainer; `TRISAT_MAP_TILES=osm` is set in `/etc/trisat-certifier.env` since 2026-12-23, seen in the running service, and a map of an invented track was drawn on the server. OpenStreetMap now learns the area of each certificate (audit F16). The privacy notice of the upload page says so.
- **Never empty `issued_pdfs/` on the server to refresh a layout:** it holds the signed certificates, not a cache. A deleted file comes back with another signature and hash, or as `MISSING`.

### 2026-12-22 · Claude Code · Android APK v2.6.1 on trisat.jreyes13.net
- **Changed:** `versionCode 8` / `versionName 2.6.1`; `Downloads.tsx` no longer links to the old APK on Google Drive; guides name the new APK. Deployed with `deploy-claude` (no `--delete`; backups `index.html.bak-20261222` and `downloads/release-info.json.bak-20261222`). The upload also published the renewed TLEs of the mission planner. Certifier updated to `83e0524` the same day: only `euspa_material.py` differed (backup with the database in `backup_2026-12-22_before_83e0524/`).
- **Verified:** Android unit tests and `assembleDebug`; same signing certificate as v2.6.0; `npm run build`; HTTP 200 on the site, the EUSPA mirror and both APK paths; the live APK has the SHA-256 of `release-info.json` (`862389c6…757a4b`, 28994493 bytes). Certifier: 46 Python and 8 page tests, file hash on the server, service active, a DEMO document issued and shown by `/verify`.
- **Not verified:** v2.6.1 has not been installed on a phone.

### 2026-12-22 · Claude Code · Threats on Android and Windows/Linux name only the checks made
- **Changed:**
  - **Android:** `TrustLevel`, `TrustSubScores` and the gauge are gone. `TrustScoringEngine` returns `ThreatFinding`s (jamming, spoofing, clock); the header shows the most serious one. A failed OSNMA check used to give "HIGH TRUST · Cryptographically authenticated". Signs with innocent causes (levels, AGC, drift) are cautions; a single constellation is no longer a threat. The RTL-SDR verdict now counts.
  - **Android:** real DOP (`GeometryDop`) instead of a formula without clock or cross terms; missing clock drift, bias and AGC are "--" (they were 0, or made up: -12.4 ns/s, -45.2 ns).
  - **Windows/Linux:** `ThreatAnalyzer` gives a `ThreatTone` per card, without a score. It knows if the sky is received, predicted or simulated (`SkySource`). Real failures come before drills. A time mismatch is an alert only against a network-synced clock. `ThreatBadge` colours the labels by result (jamming was always green, OSNMA on Linux always amber).
  - **Windows/Linux:** GST RMS from field 2 (it was 3); the ring's accuracy comes from the latitude and longitude errors; satellites of a silent receiver are dropped after 30 s, and on starting or stopping the simulated stream.
- **Verified:** Android 122 (2 skipped), .NET 99 + 10; the Windows app compiles, XAML included. Seen: Threats on the Pixel 9 emulator, and in the Linux app run on a Mac (no data, drill, simulated stream).
- **Not verified:** any of it with a real receiver, on a phone, on Windows or on Linux; dropping a silent receiver has no automatic test.
- **Follow-ups:** the 100 ns/s drift limit of Android may be too low for an ordinary phone oscillator and give a constant caution: check on the S22.

### 2026-12-22 · Claude Code · Threat cards on iOS and Mac name only the checks made
- **Changed (shared Swift code):**
  - `ThreatFinding` (`ThreatAnalysisView.swift`) decides the text of the jamming, spoofing, meaconing, HAS and EWSS cards from real data: C/N0, RTL-SDR, OSNMA tags, and Galileo time against the device clock. Without data they say NOT CHECKED; HAS and EWSS say NOT AVAILABLE, as the app has no decoder for them (Settings said it had one).
  - The invented "% RISK" is replaced by the most serious finding. Weak signals are a caution, not "JAMMING DETECTED"; a clock difference is a caution, not "SPOOFING DETECTED (OSNMA)".
  - Failed OSNMA tags now raise the spoofing card, and a simulated attack does not hide them. Every simulated text says so.
- **Verified:** Swift 31 (2 skipped) and Mac 7 tests pass, the clock check with a real capture included; the three Apple builds compile; the cards seen in the iPhone simulator with simulated data.
- **Not verified:** with a receiver connected, on a device, or in the Mac app's window.
- **Follow-ups:** the header of the app still names "E6 HAS-UA v2.0". Android and Windows/Linux: see the entry above.

### 2026-12-22 · Claude Code · Computed DOP on iOS and Mac instead of made-up values
- **Changed (shared Swift code):**
  - The DOP of the predicted sky came from a table by number of satellites; it is now computed from their directions (`Sgp4OrbitPropagator.dop`, the definition of `GalileoPvtSolver`). The made-up errors (±0.22 m, ±0.25 m) and the start values are gone: "--" until a source gives them.
  - The values are cleared when the mode, the simulated threat or the source changes, and when the receiver falls silent.
  - The badge of the DOP card always said "EXCELLENT 3D"; it now follows the PDOP and says PREDICTED or SIMULATED when it is.
  - The pseudorange error of a receiver was read from GST field 3 (semi-major axis); it is now the RMS, field 2.
- **Verified:** Swift 29 (2 skipped) and Mac 7 tests pass, with a geometry solved by hand and the changes of source; the three Apple builds compile; the card seen in the iPhone simulator.
- **Not verified:** with a receiver connected, on a device, or in the Mac app's window.
- **Follow-ups:** mode 0 draws the sky of a default place (Madrid) until the device has a position.

### 2026-12-22 · Claude Code · Real SGP4 and satellite numbers for the predicted sky
- **Changed:**
  - The iOS/Mac, Android and Windows/Linux apps called "SGP4" a formula that ignored the epoch of the TLE, moved the node with the slider, had no parallax, and used wrong satellite numbers. It is replaced by the deep-space SGP4 of satellite.js in Swift, Kotlin and C# (`Sgp4DeepSpace`), with number tables from the GSC (Galileo) and the orbital slots (GLONASS). Orbits outside GNSS and lines with a bad checksum are refused.
  - The made-up catalogue of iOS and Android is gone: without a download there is no predicted sky and the app says so. A constellation that fails to download keeps its previous orbits. Android now keeps the download between runs. The age of the orbits is shown. All satellites above 10 degrees are drawn (it was 6 per constellation). C/N0 averages of the predicted sky are marked as estimates.
  - Web: `tleCache.json` renewed (it was 6 weeks old) and the same number tables in `orbitMath.ts`. Not deployed.
  - `testdata/tle/`: 126 satellites and 378 answers from satellite.js, read by the three suites.
  - `PvtCasesTest.anAmberFixIsNotTheFirstAuthenticatedPosition` (Android) read the log before the writer thread had closed it, and failed under load: it now waits.
- **Verified:** Swift 27 (2 skipped), Mac 7, Android 123 (2 skipped), .NET 95 + 10, web 46 and the web build pass; iOS Simulator, both macOS targets and the Windows app compile. Against the angles a ZED-F9P reported in 8 logs (5839 samples): median 0.43 degrees Galileo, 0.51 GPS, 0.60 GLONASS, 0.46 BeiDou. Seen in the iPhone simulator, without and with a download.
- **Not verified:** the new screens on a phone, iPad, Windows or Linux, or in the Mac app's window. GLONASS slots 1 and 13 are about 4 degrees off for an unknown reason, and the satellite the receiver hears in slot 23 is not in CelesTrak's `glo-ops` group.
- **Follow-ups:** the website's list of OSNMA satellites (`OSNMA_PRNS`) is out of date. `trisat_ios/TRISAT.xcodeproj` lists its files one by one (only `trisat_mac` takes new shared files by itself), so the new Swift code went into existing files.

### 2026-12-22 · Claude Code · Mac app rebuilt on the shared sources, with desktop features
- **Changed:**
  - `trisat_mac/` no longer has copies: its Xcode project takes `trisat_ios/TRISAT/` as a synchronized group (new shared files join by themselves) and keeps only desktop files. Own bundle ID `com.jreyes13.TRISAT.Mac`, macOS only. `trisat_ios/TRISAT.xcodeproj` was not touched. The old files are in git history.
  - New: receivers side by side, analysis of many logs (`--session-report`), engine page inside the SDR tab, `trisat_mac/Package.swift` with 7 tests, CI job `mac`. `sxblue_reader.py` accepts `--udp-port`.
  - Fixed in the shared macOS code: RAWX over the Mac's USB is logged as a whole frame (it was only a summary, so F34 could not pass); a port was closed twice; every sentence switched to mode 1 (invariant 1); Settings replaced the line handler with one without a mode guard; stopping the simulator killed any `trisat_sdr/main.py`; serial input is now raw (no CR/LF or XON/XOFF changes).
- **Verified:** Mac tests 7 and iOS tests 22 (2 skipped) pass; both macOS builds and the iOS Simulator build. Three real iPad sessions give the same fixes, tags and times in the report as in the app's replay. In the window: two UDP receivers with test positions 3.70 m apart, analysis of the saved logs, SDR engine started, its page loaded, and closed with the app.
- **Not verified:** any receiver, HackRF or RTL-SDR attached to TRISAT Mac; the SBF panel with a recording; the SDR page as drawn on screen (macOS does not draw it while the window is behind others); the CI job (needs a push).
- **Follow-ups (maintainer):** F34 in the new app with a new recording; when TRISAT Mac has been used with real receivers, decide whether `trisat_ios` keeps its macOS destination.

### 2026-12-22 · Claude Code · Certifier deployed, EUSPA authorities, CI fixes
- **Changed:** the certifier of commit `bcb593d` is live (F16, F29, F32). Backup on the server, database included: `backup_2026-12-22_before_bcb593d/`. `euspa_material.py` reads the files of `pki.euspa.europa.eu`, which wrap the PEM in a tag. CI: the Apple job runs on `xcode-27` (`macos-latest` has Xcode 26 and failed), a failed Android run names its tests, and the shortest wait in `SessionLogReplayTest` went from 2 to 8 s.
- **Verified:** rehearsal on the server with a copy of the data, then the live site (installed files match the commit, 9 certificates kept, a real certificate's PDF answers 403 without its token, demos open, `/certify` 403, by-log lookup). EUSPA root and SCA: chain and revocation lists. Web 46 and Android 118 (2 skipped) tests pass. On GitHub the Windows, .NET, Python and web jobs pass.
- **Not verified:** the new CI settings (they need a push); the cause of the one Android failure on GitHub (`dac34ed`): the same code passed in the runs before and after, and the timing tests passed 5 times here with the processor saturated. Opening a real certificate with its token was tested in the rehearsal only.
- **Follow-ups (maintainer):** access links for the 5 real certificates (`admin.py link`); nginx upload limit below 64 MiB; GSC files for PKID 2 and `OSNMA ICA-001`; revocation lists for F15; field tests F22, F23, F24, F26; F34; F39.

### 2026-12-21 · Claude Code · Functional audit, phase 2 (local commits, not pushed)

**Changed**
- **OSNMA, four verifiers (F19):** the next chain's KROOT waits until that chain is in force; "Don't use" discards earlier authentications (verified KROOT, or the same header in two settled subframes in a row).
- **Position (F05, maintainer's decision):** a 5-satellite fix stays green and says the check is limited. Shared cases in `testdata/pvt`.
- **Windows badge (F37):** the authenticated-position badge was green for approximate or weak-geometry fixes; it now follows `PositionTrust`.
- **Session logs (F18, F28, F31, F32):** header `format 2`, `[CLOCK]` lines, Android lines lost right after a restart, a full disk that threw out of the desktop writer, a too-large log on a small Android heap. Format in `docs/MULTIPLATFORM_USB_ARCHITECTURE.md` §6.
- **Apple replay (F28):** 29-byte pages of Android logs were ignored; now read. Time parsing about six times faster.
- **Apple tests:** Swift package `trisat_ios/Package.swift` + `trisat_ios/Tests/`, apart from the Xcode project, with a CI step.
- **Web certifier (F01, F02, F03, F14, F16, F20):** access token in the QR, `document_state`, revocation with date and reason (`admin.py`), orphan files set aside, `euspa_material.py`, page tests. **F15:** `tools/dss_check`.
- **SDR (F21, F17):** a recorded IQ file stops at its end (`--iq-repeat` to loop; an older entry below says it wraps), and `certify_client.py` sends the operator key.

**Verified** on this Mac: Android 118 tests (2 skipped: they need preparation) and `assembleDebug`; Core 91, Linux 10; web 45, page 8, `npm run build`; SDR 29, F9P 18, SXblue 12; Swift 22 (2 skipped) plus the official vectors in release; macOS and iOS Simulator builds; `testdata` hashes. The 18 official vectors in the four verifiers. DSS on PDFs signed with a throwaway certificate. A real full disk (8 MB volume) with the three log writers.

**Not verified:** nothing ran on a phone, an iPad, Windows or with a receiver. `Trisat.Win` was edited but not built (WPF; only CI builds it). CI has not run any of this. The web changes are **not deployed**. The real signing certificate was not validated. The production EUSPA key was not checked against its certificate.

**Open:** partial findings F15, F16, F17, F18, F20, F22, F23, F24, F26, F29, F31, F32, F34, F36, F37, F39. Deploying the certifier adds four database columns: back it up first (`docs/WEBSITE_GUIDE.md` §7.8). Uncommitted changes in `project.pbxproj`, `xcshareddata/`, `Info.plist`, `AGENTS.md`, part of `IPAD_IPHONE_GUIDE.md` and the TestFlight entry below are **not** from this work.

### 2026-12-21 · Claude Code · iOS: first TestFlight upload, build 2, background modes

- **State:** the maintainer uploaded **1.0 (1)** to App Store Connect from Xcode on 2026-12-21 at 23:07 (internal testing). Processing by Apple not confirmed yet.
- **What changed:**
  - `project.pbxproj`: app `CURRENT_PROJECT_VERSION` 1 → **2** in Debug, Release and TestFlight, for the next upload (not uploaded yet). Removed `INFOPLIST_KEY_UIBackgroundModes`, which never reached the built Info.plist.
  - `TRISAT/Info.plist`: `UIBackgroundModes` = `bluetooth-central`, `external-accessory`. No Swift change: `MainTabView.suspendForBackground` already keeps the engine running with a wireless receiver connected.
- **Scope:** only BLE and MFi receivers continue in the background. Wi-Fi (UDP), USB, the RF monitor and Core Location still stop there by design (battery).
- **Verified:** TestFlight archive for iOS succeeds, with build 2, both modes in the archived Info.plist, the privacy manifest and no driver; Debug for macOS builds.
- **Not verified:** background reception on a real iPhone or iPad, and its battery use. Build 1 does not have these modes.
- **Open:** `TRISAT.xcodeproj/xcshareddata/` (shared scheme, Archive = TestFlight) is still untracked in git.

### 2026-12-21 · Claude Code · Where the RTL-SDR monitor is in the git history

Parts of the RTL-SDR interference monitor were swept into commits on other topics. No code was lost. The history was
left as it is (maintainer's decision); use this table to find or revert the work:

| Commit | Title is about | RTL-SDR content it also holds |
| :--- | :--- | :--- |
| `86a9a5e` | android: E1 fallback | `data/rf/*.kt`, `rfMonitor` in `GnssViewModel.kt` |
| `3bcba2c` | android: RAWX log line forms | `RfInterferenceCards.kt`, `RtlSdrMonitorTest.kt`, RF cards in `SettingsScreen.kt` and `ThreatAnalysisScreen.kt` |
| `b7d26ac` | docs: Android guide date | iPad monitor in any mode: `RfInterferenceViews.swift`, `SettingsView.swift`, `ThreatAnalysisView.swift` |
| `511aab6` | ios: TestFlight configuration | RTL-SDR notes in `docs/USB_DRIVERKIT_IPADOS.md` |
| `01ebbee` | core/desktop: RTL-SDR monitor (correct title) | Windows, Linux and Core; platform guides; `RtlSdrMonitorTest.kt` fix |

- **Do not** `git revert` the first four whole to undo only their titled change: that would also remove RTL-SDR work.
- **Changed:** `AGENTS.md` §3 has a new rule 8 (stage by name, check the staged list, never discard others' changes).
- **Verified:** `Trisat.Core.Tests` 84/84, `Trisat.Linux.Tests` 10/10 and the Android unit tests pass at `511aab6`.
- **Not verified:** iOS was not rebuilt at `511aab6`; no real RTL-SDR dongle tried on any platform.

### 2026-12-21 · Google Antigravity (Gemini) · Deploy Android APK v2.6.0 to trisat.jreyes13.net
- **Changed:**
  - Staged `trisat_android/build/outputs/apk/debug/trisat_android-debug.apk` (`versionName 2.6.0`, `versionCode 7`) into `trisat_web/public/downloads/TRISAT-v2.6.0-debug.apk` and `trisat_web/public/downloads/trisat-latest.apk`, updated `release-info.json` (`29161198` bytes, SHA-256 `926880def0ca572104a9c5b468505a80964c41a42b751465dfe0328c154a4f27`), rebuilt `trisat_web/dist/`, and deployed via `deploy-gemini` (`rsync` without `--delete`, with `index.html.bak-20261221` backup).
- **Verified:**
  - `./gradlew :trisat_android:testDebugUnitTest :trisat_android:assembleDebug` (`BUILD SUCCESSFUL`).
  - `cd trisat_web && npm run build` (`tsc && vite build`, 0 errors).
  - HTTP `200` on `/`, `/downloads/euspa/manifest.json`, `/downloads/euspa/OSNMA_PublicKey_20251210100000_newPKID_2.xml`, `/downloads/trisat-latest.apk`, `/downloads/TRISAT-v2.6.0-debug.apk`, and `/downloads/release-info.json`.
- **Not verified:**
  - Interactive browser check of the Downloads tab UI after upload.
- **Follow-ups:**
  - Maintainer to commit `docs/agents/HANDOFF.md` if desired (`AGENTS.md` §3.6).

### 2026-12-21 · Claude Code · Audit F22–F33, F35–F39 (remaining code findings)

**Changed** (one commit per topic, `acecaa1`..`2b43cec`)
- F29 web: `/verify` time limits, retry, and `GET /api/v1/certificates/by-log/{sha}` so an upload whose answer was lost is looked up before issuing again.
- F30/F31 Android, Core, iOS: one exclusive log file per run (`_2_TRISAT.log` in the same second) with a session id; visible recording state, the reason a log stopped, and *Start a new log file*; replay warns when a file mixes sessions.
- F33 Android, iOS: replay runs to the last dated line. F24 Android: USB link and data age shown apart; Wi-Fi only after 5 s of USB silence.
- F27 Android, Core, iOS: E1 fix when the iono-free set is too small. F28 Android, iOS: RAWX log lines classified (frame, payload, phone, summary) and replayed; iOS summary lines start with `SUMMARY`.
- F25 Core, iOS, docs: every transport line and UDP datagram checked before use (`TransportIntake`; table in `MULTIPLATFORM_USB_ARCHITECTURE.md` §6).
- F32 Android, iOS, web: session log 64 MiB per part with a bounded writer queue (`[LOG-DROPPED]`); replay and certifier refuse logs over 64 MiB before reading.
- F35 one set of Gradle/AGP versions for the root and standalone Android builds (CI compares them). F36 `requirements.txt` for the bridges; SDR tests also run without numpy/scipy.
- F37 Core, Windows, Linux: `DesktopSessionRecorder` writes the session log for both desktop apps (`6611d6f`, after the RTL-SDR claim was released; only my hunks were committed, the RTL-SDR edits stay uncommitted). Linux now writes `TRISAT/Logs` under Documents like Windows.
- F38 shared captures moved to `testdata/osnma` with `testdata/README.md` (origin, format, expected results) and `SHA256SUMS` checked in CI.
- F39 `docs/REPOSITORY_INVENTORY.md`: maintained, legacy and third-party files; nothing removed, questions for the maintainer at the end.
- F26 hw: `sxblue_stream.py` drops FTDI status bytes per packet and frames `$BIN` by length; used by the three SXblue scripts; tests in CI.
- F22/F23 Android: `$PTRSRAWX` and `RAW:` UBX over Wi-Fi feed the authenticated position through the USB path; Android, Windows and Linux register with the ESP32 (`TRISAT_PING` every 5 s) and ignore other clients' pings.

**Verified**: Android `testDebugUnitTest` (all classes) and `assembleDebug`; `Trisat.Core.Tests` 84; Linux solution 84 + 9; web unittest; zed_f9p 18, SXblue 12, SDR with and without its requirements; iOS simulator build after each iOS change. `.NET`, Android capture tests and web also from a clean clone after the `testdata/` move.

**Not verified**: Trisat.Win was not built here (WPF needs Windows; CI builds it). iOS has no unit test target: its changes are build-checked only. Nothing was tried on a device or with hardware: ESP32 over Wi-Fi (F22, F23), SXblue (F26, its `$BIN` layout is assumed), USB silence on the S22 (F24), full disk (F31), memory under a large import (F32). CI has not run these commits. The web changes (F29, F32) are not deployed.

**Open**: F39 decisions (`trisat_mac/`, Geneq installers/SDK/PDFs, `trisat_linux/.idea/`); field tests for F22–F24, F26, F31, F32; F18 and F20 need external evidence.

### 2026-12-21 · Claude Code · iOS: TestFlight build configuration without the USB driver

- **What changed:**
  - `trisat_ios/TRISAT.xcodeproj`: new build configuration **TestFlight** (copy of Release) on the project, the app and the driver target.
    - App, TestFlight only: `TRISAT_EMBED_USB_DRIVER = NO`, `SWIFT_ACTIVE_COMPILATION_CONDITIONS += TRISAT_NO_USB_DRIVER`, no iOS entitlements file (drops `communicates-with-drivers`).
    - Driver target, TestFlight only: `CODE_SIGNING_ALLOWED = NO` (it still builds, unsigned, and is not embedded).
    - The "Embed System Extensions" copy phase was replaced by a script phase **Embed USB driver**: on `iphoneos` it copies `$(CONFIGURATION)-driverkit/TRISATUbloxDriver.dext` into the app when `TRISAT_EMBED_USB_DRIVER = YES` (Debug, Release), and skips it otherwise. Reason: with the copy phase, stripping the dext afterwards fails Xcode's `ValidateEmbeddedBinary`. `ENABLE_USER_SCRIPT_SANDBOXING = NO` on the app target for this script.
    - Unused `bluetooth-peripheral` removed from `INFOPLIST_KEY_UIBackgroundModes` (no `CBPeripheralManager` in the app).
  - `IpadUsbGnssManager.swift`: with `TRISAT_NO_USB_DRIVER` the manager is `.unsupported` ("This build does not include the USB-C driver...") and `start()` does nothing; the Settings USB section shows that text.
  - New `trisat_ios/TRISAT/PrivacyInfo.xcprivacy` (no tracking, no collected data; UserDefaults `CA92.1`, file timestamps `C617.1`) in the app resources.
  - `TRISAT/Info.plist`: `ITSAppUsesNonExemptEncryption = false` (HTTPS plus OSNMA signature/MAC checks only). Export-compliance answer confirmed by the maintainer on 2026-12-21.
- **Verified:** `xcodebuild archive -configuration TestFlight -destination generic/platform=iOS` succeeds; the archived app has no `SystemExtensions/`, no DriverKit entitlement, contains `PrivacyInfo.xcprivacy`, encryption key false. Debug for iOS still embeds the signed dext (`codesign --verify --deep --strict` OK, `communicates-with-drivers` present); Debug for macOS builds.
- **Not verified:** export/upload to App Store Connect (needs a distribution certificate and the app record, maintainer's account); running the TestFlight build on a device; installing a Debug build on the iPad after the copy-phase change (should be identical bytes, but not field-tested).
- **Found, not fixed:** `INFOPLIST_KEY_UIBackgroundModes` does not reach the generated Info.plist (the archived app has no `UIBackgroundModes`), so the BLE and external-accessory background modes were never active. Move them into `TRISAT/Info.plist` if background reception is wanted.
- **How to upload (maintainer):** Xcode › Product › Scheme › Edit Scheme › Archive › Build Configuration = TestFlight, then Product › Archive › Distribute App › TestFlight. Or `xcodebuild archive -project trisat_ios/TRISAT.xcodeproj -scheme TRISAT -configuration TestFlight -destination 'generic/platform=iOS' -archivePath <path>`. Raise `CURRENT_PROJECT_VERSION` before each new upload.
- **Follow-ups:** once Apple grants request `98BRG9AG33`, embed the driver in distribution builds (see `docs/APPLE_DRIVERKIT_REQUEST.md` › Before a distribution build). Mac TestFlight needs App Sandbox (serial + network entitlements), not done. External testers need Beta App Review, a privacy policy URL and an MFi review question for `external-accessory`.

### 2026-12-21 · Claude Code · RTL-SDR interference monitor on Windows and Linux

- **Changed:** new `Trisat.Core/Rf/` (`RfSpectrumAnalyzer`, `RfInterferenceClassifier`, `RtlTcpInterferenceMonitor`,
  `RfThreatOverlay`), the same method and thresholds as iPad and Android. Both desktop apps get a
  `MainViewModel.Rf.cs` partial, an `RfSpectrumControl`, an RTL-SDR card in Settings (any mode) and an RF card in
  Threats while connected. `MainViewModel.cs` on both platforms only gained `partial`, `InitRfMonitor()`, the
  `WithRfVerdict(...)` wrapper around `ThreatAnalyzer.Evaluate` and `_rfMonitor.Dispose()`. An INTERFERENCE verdict
  raises the jamming card; the monitor never touches the position or the OSNMA status.
- **Verified:** `Trisat.Core.Tests` 82/82 (8 new in `RfMonitorTests.cs`: FFT, narrowband tone, odd chunks, clipping,
  classifier, rtl_tcp bytes and header, threat overlay, end to end against a fake rtl_tcp server), `TrisatLinux.sln`
  9/9, Linux app build, WPF C# compile check against the reference assemblies, both XAML files well-formed.
- **Not verified:** WPF XAML compile and a run on Windows; a run on a Linux desktop; any real RTL-SDR dongle.
- **Note:** another agent was editing `trisat_win/Trisat.Win/ViewModels/MainViewModel.cs` (`DesktopSessionRecorder`)
  at the same time; my four hooks sit on top of that work and leave it untouched.
- **Follow-ups:** Android INTERFERENCE does not yet raise the jamming card (iPad, Windows and Linux do).

### 2026-12-21 · Claude Code · RTL-SDR interference monitor on Android, any mode on iPad

- **What changed:**
  - Android: new `data/rf/` (`RfSpectrumAnalyzer`, `RfInterferenceClassifier`, `RtlSdrInterferenceMonitor`), a port of `RtlSdrInterferenceMonitor.swift` (rtl_tcp client, 1575.42 MHz, fixed gain, same heuristics). `ui/components/RfInterferenceCards.kt`: Settings card in every receiver mode (*Start USB RTL-SDR* opens the "SDR driver" app, rtl_tcp_andro, with an `iqsrc://` intent; *Connect to rtl_tcp* for a LAN server) and a Threats card, also shown above the standby screen when connected. `[RF]` lines go to the session log as SYS. Monitor owned by `GnssViewModel`.
  - iOS/iPadOS/macOS: the RTL-SDR settings moved out of the Bluetooth/External mode into the common settings list, and the RF card shows on the Threats standby screen, so the RTL-SDR works without the u-blox.
  - Docs: `ANDROID_GUIDE.md` (status + RTL-SDR section), `USB_DRIVERKIT_IPADOS.md` (status + §5).
- **Verified:** Android unit tests including 7 new ones (`RtlSdrMonitorTest`: FFT, tone detection, clipping, odd chunks, levels, rtl_tcp bytes, end to end against a fake rtl_tcp server) and debug build, installed on the Pixel 6; iOS simulator and macOS builds.
- **Not verified:** any real RTL-SDR (no dongle tried on the Pixel, S22 or iPad); the SDR driver intent and USB permission flow; the cards on screen (Pixel was locked). Not done: on Android an INTERFERENCE level does not yet raise the jamming threat or change the trust score (iPad does).

### 2026-12-21 · Claude Code · Audit F16 (public location detail)

**Changed**: chosen by the maintainer: reduced public view. `GET /api/v1/verify/{code}` and `/verify` round the location to 2 decimals and the altitude to 100 m (`location_detail: reduced`), drop `session_id`, and for trajectories return `track_summary` instead of `fixes` and `receiver_track`. The map loads OpenStreetMap tiles only when the visitor asks for it and draws a ~1 km area. The certifier no longer requests map tiles for PDFs unless `TRISAT_MAP_TILES=osm` (new PDFs get a grid map). `?v=20261221e`. README §4.

**Verified**: web unittest 21 OK (rounded location, no track or session in the response, exact position still in the PDF, no tile request by default); `/verify` in the browser pane: no tile request on load, 6 at zoom 13 after the button, no console error.

**Deployed** 2026-12-21 at `c3904aa` together with F40 (backup `backup_2026-12-21_before_c3904aa/`, database included); hashes match, service active, `TRISAT_MAP_TILES` not set. Live: the 2026-12-18 trajectory returns 50.11, 14.44, 300 m, 772 fixes within 3000 m, no fixes, track or session.

**Open**: the PDF download still needs only the code, so the code gives access to the exact data; a separate download token would close that and needs a decision. Retention of logs and records is not defined yet.

### 2026-12-21 · Claude Code · Audit F17 (CI), F19 (OSNMA profile), F34 (Mac build command), F40 (/verify header)

**Changed**: `.github/workflows/tests.yml` runs Android unit tests and debug build, `Trisat.Core.Tests` and the Linux solution on Ubuntu, the Windows solution on Windows, the certifier unittests, the Vite build, the F9P bridge tests and an iOS simulator build (actions pinned by SHA like `sdr-tests.yml`). New `docs/OSNMA_PROFILE.md` lists what the four verifiers implement and what not (MACSEQ, CMAC, DSM-PKR, SHA3, P-521, CPKS); `AGENTS.md` points to it. README, CLAUDE.md and the user manual now build the Mac app from `trisat_ios` (macOS destination), not `trisat_mac/`. The `/verify` header wraps on narrow screens (`?v=20261221d`).

**Verified**: iOS simulator and macOS scheme builds with `CODE_SIGNING_ALLOWED=NO`; F9P tests 18 OK; `/verify` at 320/360/390 px has no horizontal scroll in es/bg/sl/ga, desktop header unchanged.

**Not verified**: the workflow has not run on GitHub yet (it runs on the next push); Android, .NET and Windows jobs were not run in this exact form. `/verify` CSS change not deployed. The OSNMA profile has not been checked against the official GSC test vectors.

### 2026-12-21 · Claude Code · Audit F11 (weak signals per fix) and F13/F14/F15 (certificate variants and signature)

**Changed**
- F11, all apps: every fix carries the C/N0 floor applied and the used satellites below the 35 dB-Hz strong floor (`minCnoDbHz`/`weakSvids`; C# `MinCnoDbHz`/`WeakSvids`). A fix that used a weak signal is approximate (amber `… · APPROXIMATE`, never green) on iOS and Windows/Linux too, not only on Android; selecting the 30 dB-Hz floor alone changes nothing. FIX log lines end with ` · min C/N0 NN dB-Hz`, then ` · weak signals used: E05,…` and ` · approximate (weak signals)` when they apply (same text on the three platforms; Linux writes no FIX lines).
- F11, certifier: classifies a fix as approximate when its line lists weak signals. Older logs without the per-fix floor take it from the settings lines (`minimum E1 C/N0 30 dB-Hz`); below 35 every such fix is approximate, because the log cannot show which ones used weak signals. Evidence adds `cno_floors_dbhz`, `cno_floor_per_fix_count`, `cno_floor_from_settings_count`, `weak_signal_fix_count`; `/verify` and the PDF show a "Signal Floor" row.
- F13/F14: new table `pdf_variants` (code + language + demo): each variant is written once and registered with its SHA-256, date, signature details and renderer version. Lookups return the registered values and compare the stored copy (`pdf_variant.stored_copy` MATCH/MISMATCH/MISSING); a copy that does not match is not downloaded (HTTP 409). Files from before the registry are registered at first lookup (`hash_source` `issued` if it is the issued file, else `first_lookup`). `pdf_variants` lists every variant, and the browser check recognises a file in another language. The check says it does not validate the signature. Sidecar `.sig.json` files are only read for older files.
- F15: the signature now uses `/SubFilter /ETSI.CAdES.detached`; `signature` adds `subfilter`, `target_profile` (PAdES-B-B/B-T) and `profile_validated: false`, modes are `PDF_SIGNED`/`PDF_SIGNED_TSA`. `/verify` shows `signature_label`, read from the stored file's own /SubFilter, with "not checked by an independent validator". "eIDAS" removed from the PDF subtitle, footer and visible stamp. A configured `.p12` that does not load now fails issuance instead of signing nothing.
- `?v=20261221b` on `/verify` assets; `trisat_web/README.md` §2 and §4, Mac and iPad guides.

**Verified**: web unittest 18 OK (signing config switched on and off between language lookups, altered stored copy, pre-registry files, a real signature with a throwaway self-signed test certificate shows `ETSI.CAdES.detached`); `/verify` in the browser pane against a local server (variant row, Spanish file recognised, altered file rejected); `Trisat.Core.Tests` 66/66 (new synthetic test: 30/34 dB-Hz satellites at a 30 floor give an approximate fix, at 35 they are left out); `Trisat.Linux.Tests` 9/9; Android `testDebugUnitTest` 84/84; iOS simulator build.

**Not verified**: no independent PAdES validation (DSS) was run, so the profile stays "not validated"; the production signer was not exercised with the new subfilter; `Trisat.Win` not built on macOS; no field log with the new FIX suffix yet.

**Deployed** 2026-12-21 at `d8090a2` (backup `backup_2026-12-21_before_d8090a2/`, database included); hashes match, service active. Live check: a real certificate from 2026-12-18 had no `{code}_en.pdf`, so its EN and ES variants were made at that lookup with the production signer and TSA; both report `ETSI.CAdES.detached, with an RFC 3161 timestamp`. The issue-time file of that certificate is not on the server: nothing in `issued_pdfs/` is older than 2026-12-19, so it cannot be backfilled. Follow-up (same day): the verify response adds `issued_pdf_sha256` and `issued_pdf_stored`, `/verify` shows an "Issued PDF" row, and the browser check recognises a holder's copy of the original by that hash. Web unittest 19 OK. Deployed at `3a0a6a7` (backup `backup_2026-12-21_before_3a0a6a7/`); live, the 2026-12-18 certificate reports `issued_pdf_stored: false` with its issue hash. The maintainer's Drive held a byte-identical copy of one original, demo `25LDNUF4BF6WEGAH`; it is archived in `trisat_certifier/issued_originals/` (not served, not registered as a variant), because it is an unlabelled demo whose stamp says "eIDAS PAdES SEAL" (what F02/F15 removed). The other 8 originals were not found.

**Open**: no revocation endpoint (status `REVOKED` is a manual database change with no reason or date); the landing page in 24 languages still describes "eIDAS PAdES" seals; `hash_match_other_lang`/`hash_scope` are translated to Spanish only (others fall back to English).

### 2026-12-21 · Claude Code · Audit F07 (certificate tag age) and F10 (PDOP 20 cutoff)

**Changed**
- `trisat_web` certifier (F07): a green app fix whose satellites all had a verified ADKD=0 tag, but one of them more than 300 s before the fix (within the 4 h ephemeris validity), is now class `auth-earlier` (amber). It is no longer called `inconsistent`. A satellite with no verified tag at all gives `unauthenticated` (red). `inconsistent` is kept for failed residuals or failed tags. Policy chosen by the maintainer: amber, not green. Evidence adds `auth_earlier_count`, `auth_earlier_max_age_s`, `unauthenticated_count`, `unauthenticated_s` and `auth_window_s`. `/verify` and the PDF show a "Tag Age" row. New verifier helper `last_sv_authentication_s`.
- F10: iOS and `Trisat.Core` return no fix above geometric PDOP 20 (`maxUsablePdop` / `MaxUsablePdop`), as Android's `WeakSignalPvtSolver` already did. Between 10 and 20 the fix stays amber.

**Verified**: web unittest 14 OK (the fixture test now replays the audit case: the same satellites 301 s later give `auth-earlier`, an untagged satellite gives `unauthenticated`); `node --check static/app.js`; `Trisat.Core.Tests` 64/64; `Trisat.Linux.Tests` 9/9; iOS simulator build.

**Not verified**: Android not rerun (only a comment changed); `Trisat.Win` not built on macOS; no unit test drives a fix above PDOP 20 on iOS/C#. The certifier change is not deployed. The app does not warn before upload that the certificate is stricter (the reason shows only on `/verify` and in the PDF).

### 2026-12-21 · Codex · Independent module checks

- **Changed** Added path-filtered F9P, web, Android, desktop and Apple workflows. Tested the SDR client's HTTP errors against the local API and released temporary SQLite files on Windows.
- **Verified locally** F9P tests, web tests, Vite production build and Android debug assembly with unit tests. The private S22 log was absent.
- **Runner checks** Windows and Linux solutions need .NET 8. Both Apple destinations use the shared TRISAT project on macOS. No device, signing or deployment checks.

### 2026-12-21 · Claude Code · Audit F06/F21 (SDR sources), F08/F09 (PDOP), F12 (first authenticated fix)

**Changed**
- `trisat_sdr`: only driver `simulator` synthesizes IQ. `file` reads the IQ file in order and wraps at its end (F21: no skipped or repeated samples). `auto`, `hackrf`, `soapysdr` and `rtlsdr` raise `SdrUnavailableError` (live capture is not implemented); a missing file does too. The default config is now the explicit `simulator`. CLI: `--driver`, `--iq-file`, `--iq-file2`, `--iq-format`; the snapshot and banner show `iq_source`. README updated.
- PDOP (F08): iOS and `Trisat.Core` now compute the geometric PDOP/HDOP/VDOP with unit weights, as Android already did. The weighted covariance is no longer used for DOP.
- Log PDOP (F09): `PositionTrust.logPdop` / `LogPdop` rounds up to hundredths, so the logged value is on the same side of 10 as the computed one. HDOP/VDOP are logged with 2 decimals.
- First fix (F12): `PositionTrust.isAdmissible` (green rule without age). The log now has `FIRST fix from authenticated navigation data` (first computed fix) and `FIRST authenticated Galileo fix of the session` (first green fix). Android and iOS cards show both times. Windows/Linux log both.

**Verified**: SDR unittest 26 OK (5 new); Android 83 tests, 0 failures, plus `assembleDebug`; `Trisat.Core.Tests` 64/64; `Trisat.Linux.Tests` 9/9; web unittest 14 OK; iOS simulator build.

**Not verified**: `Trisat.Win` (WPF) not built on macOS; no field log replayed with the new PDOP on iOS/Windows (expect higher values there to drop to Android's); the server certifier is not redeployed (only its test changed).

**Open**: a third milestone, "first cross-checked fix" (PASSED, not NOT_TESTABLE), is not logged. F07 (300 s tag age on the server) and F10 (PDOP 20 cutoff in Kotlin only) remain.

### 2026-12-21 · Claude Code · Position trust: 4-satellite caveat and exclusion ambiguity (audit F04/F05, B4-01/B4-02)

- **Decided by the maintainer:** a fix from 4 satellites stays green, with the caveat "No redundancy check (4 satellites)"; an ambiguity test turns a fix amber.
- **What changed (Android, iOS/macOS, Windows/Linux core, same rule and texts):**
  - New consistency state `AMBIGUOUS` (log label `residual check AMBIGUOUS`). When the residual test removed satellites, the solver tries every other set that leaves out as many; if one also passes the test with a position more than 50 m (3D) away, the fix is amber "OSNMA-AUTHENTICATED POSITION · AMBIGUOUS". More than 2 removals: ambiguous without searching. 50 m is a screening value, not a validated error bound.
  - Fix records gain the satellites removed by the residual test and the separation; the log line adds `removed by the residual test: …` and `alternative fit N m away`.
  - Green detail starts with "No redundancy check (4 satellites)" or "Ranges cross-checked". Android and iOS position cards say "AUTHENTICATED NAV DATA · NO REDUNDANCY CHECK" / "· AMBIGUOUS". Android's weak-signal fallback treats ambiguous like failed.
  - Web: `trajectory.py` and the playback class `ambiguous` (amber, counted with approximate/weak time). Trajectory evidence adds `auth_fix_unchecked_count` / `auth_fix_cross_checked_count`, counted by the server from the satellites each fix used; `/verify` and the PDF show a "Redundancy" row ("not recorded" for older certificates).
- **Verified:** Android 81 unit tests + debug build; iOS simulator build; `Trisat.Core.Tests` 57/57, `Trisat.Linux.Tests` 9/9; web unittest 14 OK + `npm run build`. New regression test (Kotlin and C#) replays the audit sweep (slow-MAC ephemerides, 30 N 40 E, 5 and 6 satellites, one range ±100 m): 36 fixes, the 6-satellite case that removed a healthy satellite (244 m off) is now ambiguous, and no green fix is more than 100 m off after a removal. Replay of the real field logs (not committed): ambiguity fired on 48 S22 weak-signal fixes, all already amber as approximate; no change on the iPad/ZED-F9P session.
- **Not done / not verified:**
  - With 5 satellites a ±100 m fault on a weakly observable satellite (E15 in the sweep) still passes the test: 2 green fixes 224–244 m off. Needs a protection-level style check or a measured reference (audit B4-02); not solved here.
  - Windows/Linux `MainViewModel.cs` (card badge and log line) were not touched because they carry other uncommitted work: on Windows the card badge still says authenticated for an ambiguous fix (the main trust ring is correct) and the desktop log line lacks the new fragments.
  - Platform guides and `USER_MANUAL.md` not updated (same reason: uncommitted edits by another session). Screens not checked on devices. Certifier change not deployed.
  - No Swift unit tests exist for this code.

### 2026-12-21 · Claude Code · Assisted OSNMA switched off in every app

- **What changed:** at the maintainer's request, Assisted OSNMA is hidden and disabled (code kept) on Android, iOS/macOS, Windows and Linux. One switch per code base, all `false`: `AssistedOsnmaFeature.ENABLED` (`trisat_android/.../engine/AssistedOsnmaClient.kt`), `AssistedOsnmaFeature.enabled` (`trisat_ios/TRISAT/OsnmaEngine.swift`), `AssistedOsnmaFeature.Enabled` (`trisat_win/Trisat.Core/Services/TrisatAssistClient.cs`, used by Windows and Linux). The cards / server and client rows are hidden, and connect (and, on desktop, starting the `:8095` reference server) returns at once, so `BITWISE_VERIFIED` cannot appear. The desktop card is now titled "Live cryptographic verifier & independent GST clock"; its bitwise banner is hidden. Guides and `USER_MANUAL.md` §6 say it is switched off. `trisat_mac/` (old separate project) and the web were not touched.
- **Verified:** Android unit tests and debug build, installed on a Pixel 6 (not looked at on screen); iOS simulator build; `Trisat.Core.Tests` 54/54 and `Trisat.Linux.Tests` 9/9; the Windows C# compile check against the WPF reference assemblies.
- **Not verified:** the Windows XAML compile and a run on Windows; the screens on any device.

### 2026-12-21 · Claude Code · Certifier: audit P0 fixes (F01, F02, F03), stored XSS on /verify

Requested by the maintainer after the external functional audit (local only, `audit/`, revision `bde3ca5`). Antigravity owns the certifier; these are scoped fixes, please review.

- **`POST /api/v1/certify` (F02).** It accepted any JSON and stored a `VALID` record with the client's coordinates and satellite count; the server re-verifies nothing. Now:
  - disabled (403) unless `TRISAT_CERTIFY_API_KEY` is set; with it, the `X-TRISAT-Key` header must match (401, constant-time compare);
  - a `session_id` starting with `trisat_demo_` is refused (422);
  - evidence, API and PDF say `position_source: declared_by_client`; the PDF title is "Declared Position Record", subtitle "Position declared by the client · not re-verified by the server", grey "DECLARED BY CLIENT" badge (EN/ES/FR/IT/CS).
- **Demo (F03).** Status `DEMO`, signature mode `DEMO_UNSIGNED`: `_render_and_sign_pdf` never calls the signer for a demo, even with `TRISAT_P12_PATH` set. PDF: "DEMO — NOT A CERTIFICATE", amber badge, diagonal DEMO watermark, demo footer. Older demo rows (stored `VALID`, `session_id` `trisat_demo_*`) are reported as `DEMO` and served a freshly labelled `*_demo.pdf`.
- **Trajectory.** Evidence and API add `position_source: log_coordinates_navigation_reverified` with a label saying the coordinates come from the log and were not recomputed (audit B5-01).
- **Language variants (F13, partly).** Each `{code}_{lang}.pdf` gets a `{code}_{lang}.sig.json` with the signature details of that exact file; lookups return those instead of the original issuance's.
- **`/verify` page (F01).** Each lookup gets a sequence number and an `AbortController`; older responses are dropped, the previous record is cleared while loading, and a response for another code is ignored. Network errors show a message (part of F29). Badge: `DEMO — NOT A CERTIFICATE` or `REGISTERED · UNSIGNED PREVIEW` (amber) instead of "VALID CERTIFICATE". New "Position Source" row and provenance note for every kind.
- **Stored XSS (not in the audit).** `metaGrid`, the skyplot and the map popup put client-supplied values (`session_id`, `prn`) into `innerHTML`; with the open `/api/v1/certify` anyone could plant script on `trisat.jreyes13.net/verify/<code>`. All values are now escaped.
- `TRISAT_DATA_DIR` (optional) moves the database and PDFs; tests use a temporary one.
- **Verified:**
  - `unittest` 14 tests pass (7 new in `tests/test_server_issuance.py`); the 7 new ones fail against the previous `server.py`/`certifier.py`.
  - Local server in the browser pane: the audit's race (hold A, look up revoked B, release A) now stays on B (badge REVOKED, B's PDF link); a `session_id` of `<img src=x onerror=…>` renders as text and does not run; the demo button shows the amber DEMO badge and `DEMO_UNSIGNED`; demo (ES) and declared (EN) PDFs rendered and checked by eye.
- **Not verified / not done:**
  - **Deployed 2026-12-21** with the maintainer's go-ahead, via `deploy-claude`: `server.py`, `certifier.py` and `static/{app.js,i18n.js,index.html,styles.css}` (server files matched `db1d383` before upload; backup with the database in `trisat_certifier/backup_20261221_before_1ba5b72/`). No sudo for `deploy`: the service (runs as `deploy`, `Restart=always`) was restarted by stopping its process. Live checks: `POST /api/v1/certify` → 403; the old demo `UHWVPR9Y6SF5G3EZ` → `DEMO`, `DEMO_UNSIGNED`; new `app.js`/`i18n.js` served. `TRISAT_CERTIFY_API_KEY` is not set in `/etc/trisat-certifier.env`.
  - The production registry holds 4 single-position records from 2026-12-18 (`CTD2AAVEL9S9KFGY`, `H9G27D84XXZPT8AF`, `L2JK4F3YA6DE53E6`, `VY7DEVTL3REZMV7Q`, sessions from the iPad and the S22, apparently tests). They now show as declared by the client; they stay `VALID` in the database.
  - Only EN and ES texts for the new web strings; the other 22 languages fall back to English. The old `cta_demo` translations in other languages still say "demo certificate".
  - The drop zone still sends `.json` files to `/api/v1/certify`; on production after redeploy that shows the 403 message.
  - Audit F05/F07–F16 (redundancy, 300 s window, PDOP, PAdES profile, revocation flow, public fields) are untouched.

### 2026-12-21 · Claude Code · Windows Cockpit tab and themes (step 2 of the desktop port)

- **What changed:** `trisat_win/Trisat.Win` now matches Linux. Tabs Cockpit · Signal · Threats · SDR & SBF Tools · Settings. Cockpit tab (`MainWindow.xaml`): map with a Night dimming layer, position, DOP; speed and signal ring (`Controls/SpeedSignalRingControl.cs`, WPF port of the Linux control), OSNMA start lights card, constellation matrix; square sky plot (`Controls/SquareSideConverter.cs`); five tiles. View model: RMC speed and course, last receiver fix time, GST RMS, `RefreshCockpit` (same rules as Linux: no lamps for simulated data, STANDBY for TLE and device location; lamp logic in `Trisat.Core/Models/AuthenticationLights.cs`). Themes: `TrisatThemes.cs` swaps `Themes/Palette.Dark|Day|Night.xaml` (same keys and values as Linux) at run time; Auto reads `AppsUseLightTheme` and follows Windows changes; choice saved in `%APPDATA%\trisat\theme`; the title bar is light only in Day. Every fixed colour in `MainWindow.xaml` and `Themes/DarkAerospaceTheme.xaml` is now a palette key used with `DynamicResource`. `OsnmaBadgePalette` reads the palette; sky plot and signal bars redraw on theme change (red constellation colours in Night). `docs/WINDOWS_GUIDE.md` and `docs/LINUX_GUIDE.md`: status boxes and tab names.
- **Verified:** `dotnet test trisat_win/Trisat.Core.Tests` 54/54 and `trisat_linux/TrisatLinux.sln` 9 + 54 on the Mac. The `Trisat.Win` C# compiles against the cached WPF 8.0 reference assemblies (scratch project; the WinRT/serial services stubbed). The XAML files are well-formed XML and every `DynamicResource` key exists in the palettes.
- **Not verified:** XAML compilation (the Homebrew SDK has no WindowsDesktop SDK) and any run on Windows. First thing on a Windows machine: `dotnet build trisat_win/TrisatWin.sln`, open each tab in each theme, connect the ZED-F9P.
- **Follow-ups:** `MiniMapControl` overlays keep their dark colours in every theme (readable on map tiles); `AdaptiveScrollViewer` is no longer used by the Cockpit tab.

### 2026-12-21 · Claude Code · Linux Cockpit tab (step 1 of the desktop port)

- **Core:** `NmeaParser.TryParseRmc` (speed m/s, course) and `Models/AuthenticationLights.cs` (start lights, same rules as Android/iOS; no KROOT percent on desktop yet; `Standby()` for TLE / device location). Tests in `AuthenticationLightsTests.cs`.
- **Linux:** first tab is now **Cockpit** (tabs: Cockpit · Signal · Threats · SDR & SBF Tools · Settings). Three columns: map + position + DOP · speed and signal ring (`Controls/SpeedSignalRingControl.cs`) + OSNMA lights card + constellation matrix · sky view; full-width tile row (speed, TRK, ALT, accuracy, sats in fix). Ring shows no satellites for the TLE sky (predicted, not tracked); OSNMA card shows STANDBY with unlit lamps in TLE / device-location modes and no lamps for simulated data.
- **Dev aid:** `TRISAT_SNAPSHOT=/path.png` (+ `_TAB`, `_SIZE`, `_MODE`, `_TEST=1`) makes the window save a PNG of itself and close (`MainWindow.axaml.cs`).
- **Verified:** `dotnet test trisat_linux/TrisatLinux.sln` (9 + 54) on macOS; snapshots at 1600×1000 with no source, TLE simulation and the simulated test stream.
- **Themes (same day):** header button cycles Auto · Day · Dark · Night, saved in `$XDG_CONFIG_HOME/trisat/theme` (`TrisatThemes.cs`). One palette per theme in `Themes/DarkAerospaceTheme.axaml` (`ThemeDictionaries`; Night is a custom `ThemeVariant` that inherits Dark); every fixed colour in `MainWindow.axaml` now uses a meaning key with `DynamicResource` (Good, Warn, Alert, Info, Computed, CyanAccent, *Bg). Sky plot, signal bars, ring and the position strip read the palette; Night dims the map tiles with a red overlay. Start lights keep their real colours in every theme.
- **Not done / not verified:** narrow-window layout, a real receiver, a Linux desktop (Auto follows the system theme only where Avalonia can read it). Windows not ported yet.

### 2026-12-20 · Claude Code · .NET 8 SDK on the maintainer's Mac; C# 12 build fix

- **Installed:** .NET 8 SDK 8.0.134 via Homebrew (`brew install dotnet@8`, keg-only). Use it with `export DOTNET_ROOT=/opt/homebrew/opt/dotnet@8/libexec PATH=/opt/homebrew/opt/dotnet@8/bin:$PATH`.
- **Fixed:** `Split(['\r', '\n'], …)` is ambiguous in C# 12 (SDK 8: CS0121 between `char[]` and `string`), so `Trisat.Core` did not build there. Replaced with `new[] { '\r', '\n' }` in `UdpTelemetryService.cs`, `TleService.cs`, `WindowsBleService.cs`, `LinuxBleService.cs`. No behaviour change.
- **Verified:** `dotnet test` Trisat.Core.Tests 48/48 and `trisat_linux/TrisatLinux.sln` 9/9 + 48/48 on macOS.
- **Not possible here:** building `Trisat.Win` (WPF). The Homebrew SDK has no `Microsoft.NET.Sdk.WindowsDesktop`; it needs Microsoft's official SDK (with `-p:EnableWindowsTargeting=true`) or a Windows PC.

### 2026-12-20 · Claude Code · Agreed mockup in code: themes, speed and signal ring, map functions, tab names (Android, iOS/macOS)

- **Design:** mockup canvas agreed with the maintainer (map first, then a double ring for speed and signal, then compass and horizon; themes Auto/Day/Dark/Night; map with Maps, Record, Go to POI; desktop with more weight on constellations and precision).
- **Android (2.6.0, uncommitted):**
  - New `ui/theme/ThemeMode.kt`: `ThemeMode`, `ThemePreference` saved in SharedPreferences `trisat_ui`, and `TrisatColors` (`Trisat.colors`) with the semantic colours of the three palettes.
  - `Theme.kt` adds a red Night colour scheme. `MainActivity` follows the saved mode. The top-bar logo and a new theme button cycle it.
  - New `ui/cockpit/SpeedSignalRing.kt`; `CockpitDashboard.kt` reordered: map, `MapActions`, Maps dialog with saved routes, ring, instruments, tiles. Wide layout (≥ 640 dp): ring and instruments on the left, map on the right.
  - Phone accelerometer g-load in `OrientationSensors`.
  - Map, compass, horizon, status badge and trust gauge use the theme colours; the map tiles are tinted red in Night.
  - Tabs: Cockpit, Signal, Threats, Settings. `SettingsScreen` gets an Appearance card (theme, speed unit, altitude unit).
- **iOS/macOS (uncommitted):**
  - New `TrisatTheme.swift`: `ThemeMode` stored in `@AppStorage("themeMode")`, `NightFilter` (colorMultiply red at the root), `TrisatPalette`, `ThemeCycleButton`, `SpeedScale`, `SpeedSignalRing`. Added to the pbxproj.
  - `CockpitView` follows the same order as Android, with a Maps sheet.
  - Tabs renamed; Appearance card in Settings; theme button in the Dashboard and Settings headers.
  - Mode 0 passes no satellites to the ring: they are TLE predictions.
- **Honesty:** the ring marks a satellite green only for `usableSvids` of the live verifier. Simulated or replayed data never shows as authenticated. Offline maps: only the normal tile cache. Bulk download is not done: the OSM tile policy forbids it, and MapKit does not offer it. The UI and USER_MANUAL say so.
- **Verified:**
  - Android: `testDebugUnitTest` (78 tests, 0 failures) and `assembleDebug`; Pixel 9 emulator in Day, Dark and Night (map, buttons, ring, compass, Settings › Appearance).
  - iOS Simulator and macOS builds; iPad Pro 11" simulator in Day, Dark and Night.
- **Not verified:** a real phone (S22 or Pixel 6), real motion and recording, the iPhone layout, the macOS window, the landscape/tablet Android layout, `dotnet test`.
- **Open:**
  - Windows/Linux cockpit and tab names (no dotnet on this Mac).
  - The desktop precision/history panel and the constellations card from the mockup are not in code yet.
  - A foreground service for GPX recording.
  - Leftover hard-coded colours in other Android screens (Signal, Threats lists).
  - A real offline map source (for example MBTiles import), if wanted.

### 2026-12-20 · Claude Code · UI text: "public key" instead of "EUSPA"

- **What changed:** the maintainer asked to stop repeating "EUSPA" in the apps. About 90 user-visible strings now say "public key" / "key files" (Android, iOS/macOS, Windows, Linux, web `src/components/Downloads.tsx` and `HardwareAndKeys.tsx`). New button names: **Select key files (XML)**, **Load Public Key Files**, section **OSNMA Trust Anchors (public key)**, status **NO PUBLIC KEY**. The platform guides, USER_MANUAL and README follow the new names.
- **Left on purpose:** session-log tags (`[EUSPA] Trust anchors …`, the `[OSNMA-DSM]` suffix), class and file names (`EuspaTrustAnchors`, `docs/EUSPA/`), the loader `Source: "EUSPA XML"` used by tests, the "Prague — EUSPA HQ" preset, one attribution on the web ("Root of Trust from EUSPA (GSC)"), and Antigravity's `trisat_web/*.py` and `static/` texts.
- **Verified:** Android `testDebugUnitTest` (78 tests, 0 failures) + `assembleDebug`; iOS Simulator and macOS builds; `npm run build` for the web.
- **Not verified:** `dotnet test` for Windows and Linux (dotnet is not installed on this Mac); the changes there are string literals only. Web not deployed.

### 2026-12-20 · Claude Code · Cockpit dashboard, GPX route, POI navigation (Android, then iOS)
Requested by the maintainer (PPL pilot): make the user side usable in a car or a light aircraft. Plan and status:
1. **Signal Processing order (Android: done, compiles).** Skyplot → C/N0 bars → start lights → position for the constellation chosen in the bar chips (one shared filter for skyplot, bars and position). Galileo shows the OSNMA-authenticated position; any other choice shows the receiver's own position, labelled as not authenticated, with how many satellites of that constellation the receiver used. TRISAT computes no GPS/GLONASS/BeiDou-only position yet (would need LNAV etc. decoding: follow-up). Files: `ui/screens/SignalMonitorScreen.kt`, `ui/components/SignalStrengthCard.kt` (filter hoisted), new `ui/components/FilteredPositionCard.kt`.
2. **Cockpit dashboard (Android: in progress).** Tiles with a source tag each (GNSS, OSNMA, PHONE SENSOR, COMPUTED): ground speed (tap: km/h, kt, mph, m/s), true track, GNSS altitude MSL (receiver MSL, else ellipsoid − Android geoid model `AltitudeConverter`, API 34; else labelled ellipsoid; tap: m/ft), ±H/±V accuracy, vertical speed (computed from GNSS altitude), pressure altitude from the phone barometer (1013.25 hPa, cabin pressure, not QNH), UTC, satellites, OSNMA state. Tabs: Instruments (compass rose: magnetic heading + declination → true, GNSS track marker, target marker; tilt indicator with a "level" reference and a warning that it is wrong in coordinated turns), Map, Go to. Footer: "supplementary aid, not certified for navigation". Weather/QNH from a service: not done (would send the position to a third party; ask first).
3. **Map + GPX route (Android: data layer done).** `data/nav/NavigationController.kt` records GPX 1.1 to `filesDir/routes/` (separate from the session log), one point per second, with `trisat:osnma` (authenticated/caution/alert/not-authenticated/simulated), `trisat:authOffsetM`, `trisat:altRef` (msl/ellipsoid), speed, course, hAcc. Unfinished files are closed at the next start. Export through the Storage Access Framework. Map: `ui/cockpit/TrackMap.kt`, OSM tiles via Coil (switchable), track coloured by trust, follows the position until dragged. Recording runs only while the app runs (no foreground service yet: follow-up).
4. **POI + go-to (Android: data layer done).** POIs stored as GPX waypoints (`filesDir/poi.gpx`), import/export GPX (wpt and rtept; DTDs refused). Go-to: arrow relative to track (moving) or true heading, distance, bearing, ETA, cross-track from where the target was chosen, height difference, slant range and vertical angle when the POI has an altitude. Math in `data/nav/NavMath.kt`.
5. **NMEA RMC** (speed, course) added to `NmeaGnssParser`; `LocationData` gained `hasSpeed`, `hasBearing`, `mslAltitudeM`, `ellipsoidAltitudeM`.
6. **Android: done, version 2.6.0 (versionCode 7).** `ui/cockpit/CockpitDashboard.kt`, `CockpitInstruments.kt`, `TrackMap.kt`; `DashboardScreen.kt` shows the cockpit at the top (skyplot and authenticated-position cards moved to Signal Processing). New `NavigationTest` (9 tests: NavMath, distance format, GPX track/waypoints/rtept, DTD refused, RMC, coordinate parsing). `testDebugUnitTest` 78 tests, 0 failures; `assembleDebug` OK. Checked on the Pixel 9 emulator with simulated positions: tiles, compass and tilt, OSM map with position, Go to tab, Signal Monitor order. **Not checked on the S22** (maintainer travelling) or with real motion, recording or a real barometer.
7. **iOS/iPadOS/macOS: done, same features.** New `NavModel.swift` (NavFix, NavMath, units, GPX writer/reader with DTDs refused, POI), `NavigationController.swift` (preferences, POI in Application Support/Navigation/poi.gpx, GPX recording in Navigation/Routes, trail, vertical speed; `OrientationSensors`: CLHeading, CoreMotion gravity, CMAltimeter; empty on macOS), `CockpitView.swift` (tiles, compass, tilt, MapKit map with the trail coloured by trust, go-to, routes and POI sheets with ShareLink/fileImporter), `FilteredPositionCard.swift` (shared constellation chips). `GnssViewModel` publishes `navFix` (CoreLocation in mode 0; GGA+RMC+GST in modes 1-2) and owns `navigation`. Signal Processing reordered (skyplot, bars with chips, lights, position); Dashboard starts with the cockpit (TLE skyplot kept there for mode 0). `NSMotionUsageDescription` added. Builds for iOS Simulator and macOS. Checked on the iPad Pro 11" simulator with a simulated drive: speed/track tiles, map, POI added, go-to guidance, 24-point GPX recorded and parsed. Not checked: Signal Processing with a receiver, iPhone layout, compass/tilt/barometer on a device.
8. **Done the same day, see the entry above.** Original request: visual design first, then code. Agree a mockup before changing the layout, for Android, iPhone and iPad (portrait and landscape), macOS, Windows and Linux:
   - Top: **auto-ranging speedometer** (dial). Scale starts at 0-30 km/h; when the speed passes the top it steps up (30 → 50 → 100 → …) and never steps down until the app closes. Visual reading first.
   - Centre of the dial: satellites in fix, altitude, and the phone sensors available, including inertia (acceleration / g-load).
   - Under it: a **square map** with the blue position dot and direction arrow, Record (GPX) and Go to POI.
   - Below: compass and the cockpit tiles.
   - Windows/Linux have no cockpit yet. Docs (ANDROID_GUIDE, IPAD_IPHONE_GUIDE, USER_MANUAL) wait until the layout is agreed.

### 2026-12-19 · Antigravity · trisat_web: warm-start [OSNMA-DSM] DSM-KROOT verification in trajectory logs
- **Changed:**
  - `trisat_web/osnma_verifier.py`: added `restore_dsm_kroot(dsm, line_utc_s)` and PKID check in `_verify_and_activate_dsm_kroot()`. Verifies warm-start DSM-KROOT length/NB_DK, age (`0 <= line_gst - kroot_gst <= 40 h`), PKID match against local EUSPA key, ECDSA P-256 over NMA header + DSM bytes, and `P_DK` padding. Tracks `kroot_source` (`broadcast_pages` vs `warm_start_log`) and `kroot_source_label`.
  - `trisat_web/trajectory.py`: `parse_trajectory_log()` parses `[OSNMA-DSM] DSM-KROOT <hex>` (up to first space, ignoring non-hex lines), calls `verifier.restore_dsm_kroot()`, and includes `kroot_source` / `kroot_source_label` in the evidence dict.
  - `trisat_web/certifier.py`, `trisat_web/server.py`, `trisat_web/static/app.js`: display `kroot_source_label` (`"signed message carried by the log (warm start), signature verified by the server"` vs `"assembled from broadcast pages"`) in the PDF and `/api/v1/verify/{csv_code}`.
  - `trisat_web/tests/test_trajectory.py`: added `test_warm_start_osnma_dsm_kroot_line` (valid `[OSNMA-DSM]` accepted, flipped byte rejected, age > 40 h rejected, missing line refused when broadcast is incomplete).
- **Verified:**
  - `trisat_web/.venv/bin/python -m unittest discover -s trisat_web/tests -v`: 7/7 passed.
  - `node --check trisat_web/static/app.js`: passed.
- **Not verified:**
  - Not tested against a live S22 log with `[OSNMA-DSM]` yet (fixture-derived warm-start test used), and not deployed to `trisat.jreyes13.net` (deploy when maintainer asks).

### 2026-12-19 · Claude Code · web: zoom and pan in the log analyzer map
- **Changed:** `trisat_web/src/components/SessionPlayback.tsx`. The playback map keeps its look (same colours, ball, scale bar) but can now be zoomed (+ / − buttons, mouse wheel, double click, Shift + double click to zoom out, two-finger pinch), dragged, and reframed on the whole track. Zoom levels 3-19; the scale bar follows the zoom. No new dependency (no Leaflet).
- **Verified:** `npm run build` OK; local preview with the 2026-12-18 18:42 log: buttons, drag, reframe and wheel zoom work, no console errors. Not checked on a phone (pinch). Deployed 2026-12-19 by Claude Code (bundle index-BoycR6eE.js; index.html backed up first).

### 2026-12-19 · Claude Code · Android: signed DSM-KROOT of a warm start written in the session log
- **Why:** the S22 session of 2026-12-19 19:20 (8 min, warm start) reached 153 authenticated fixes on the phone, but `trajectory.py` refuses it: only 43 of the 104 DSM-KROOT bytes were broadcast in those 8 minutes, and the log only said that the saved KROOT was verified, so the server could not check it.
- **Changed (Android):** at a warm start `LiveOsnmaSession` writes `<UTC> [OSNMA-DSM] DSM-KROOT <hex> · saved by an earlier session, signature verified again with the local EUSPA key`. `<hex>` is the whole DSM-KROOT message as broadcast (NB_DK|PKID … KROOT, DS r||s, P_DK), the same bytes that are assembled from the HKROOT field. The session replay reads the line (`ReplayEntry.DsmKroot`) and calls `restoreLoggedDsmKroot`: ECDSA P-256 and P_DK checked again with the local key, age ≤ 40 h on the log clock. Test `warmStart_writesTheSignedDsmKroot_andAReplayVerifiesIt` (line written, replay verifies it, a flipped byte is rejected).
- **iOS/macOS, Windows/Linux:** no change. They have no warm start, so their logs carry the DSM-KROOT only as broadcast pages.
- **Verified:** 69 Android tests pass; APK installed on the S22, the new log of 21:38 carries a 104-byte `[OSNMA-DSM]` line. That hex passes `osnma_verifier.OsnmaLiveVerifier._verify_and_activate_dsm_kroot` (True) and fails with one byte flipped (False); `trajectory.py` itself was not touched.
- **For Antigravity (`trisat_web/trajectory.py`):** when a line `[OSNMA-DSM] DSM-KROOT <hex>` appears, verify `<hex>` with the same DSM-KROOT routine as for broadcast pages (local EUSPA key, ECDSA, P_DK). Never trust it without that check. Also check its age as Android does: the KROOT time (WN_K, TOWH_K, minus 30 s) at most 40 h before the line's UTC time and not after it. If it verifies, count the KROOT as verified from that time and say so in the evidence and the PDF, for example "DSM-KROOT: signed message carried by the log (warm start), signature verified by the server". If it does not verify, add an alert and go on as without the line. Logs from before 2026-12-19 21:38 have no such line and stay refused when the broadcast DSM-KROOT is incomplete.


### 2026-12-19 · Claude Code · Android 2.5.3: session log replay
- **Changed** (`trisat_android/`):
  - New `data/gnss/osnma/SessionLogReplay.kt`: `SessionLogParser` reads `[INAV]` E1 pages (29-byte Android, 240-bit and 32-byte SFRBX layouts), `[RAWX]` epochs (phone `PHONE WN ... TOW ...` text and u-blox RAWX frames in hex) and `[RX]` NMEA; skips `[INAV-SIMULATED]`; result lines are not read. `SessionLogReplayer` plays them at 1/4/16/60× from a chosen start.
  - `LiveOsnmaSession`: injectable clock and `forReplay()`, a separate session with the same EUSPA keys that starts cold, never restores or saves a DSM-KROOT and writes to `SessionLog.disabled()`. `LiveOsnmaUiState.replayClockMillis` carries the log clock. The live session is never fed replayed data.
  - `GnssViewModel.liveOsnmaState` switches to the replay's state while a replay is on screen. `rememberAuthentication`, `AuthenticatedPositionCard` use the log clock; the live receiver position and the live C/N0 bar locks are not mixed with a replay. Top bar badge prefixed `REPLAY ·` and a purple `REPLAY · NOT LIVE DATA` strip under it.
  - Settings → Session Log Replay card (`OsnmaCards.kt`, `SettingsScreen.kt`).
  - Docs: `ANDROID_GUIDE.md` (status box, §6), `USER_MANUAL.md` (Settings).
- **Verified:** `testDebugUnitTest` (68 tests, 0 failures; new `SessionLogReplayTest`: parser layouts, replay of the u-blox fixture on its own clock without touching the live session or the key store, and a local-only replay of `field_logs/S22/20261218_184211_TRISAT.log`: first authenticated fix 17:52:15 UTC, 697 fixes, 14 tags, 0 failed; skipped when the log is absent). `assembleDebug`; installed on the S22.
- **Verified on the S22 (2026-12-19):** Settings → Session Log Replay loaded `20261218_184211_TRISAT.log` (33:37, 1542 pages, 2009 epochs), played at 60×; purple strip and `REPLAY` badge on every screen, lights and position card on the log clock; at the end of the log: key green, approximate position with 5 authenticated SVs. Stop returned to live (badge `NETWORK`, strip gone); the live session log got no replayed line and the saved DSM-KROOT was unchanged.
- **Not verified:** replay of iPad, Mac or Windows logs on Android (only the parser test). APK not published.
- **Fixed the same day:** the satellite lights, the bar locks and the "N of 4 satellites authenticated" count now use `OsnmaLiveSummary.usableSvids`: a tag verified in the last 5 min, or an authenticated ephemeris still valid (healthy, ≤ 4 h from toe, as the PVT solver). `status` and `authenticatedSvids` keep the 5 min rule. Test in `OsnmaLiveCaptureTest`; on the S22 the end of the 18:42 replay now shows Key + E02/E10/E11/E25 green next to "5 authenticated satellites".
- **Aligned on all platforms (2026-12-19):** iOS/iPadOS/macOS (`OsnmaLiveSummary.ephemerisSvids`/`usableSvids` in `OsnmaLiveVerifier.swift`, lights and count in `PositionTrust.swift`) and Windows/Linux core (`OsnmaLiveSummary.EphemerisSvids`/`UsableSvids`, count in `PositionTrust.cs`; new assertions in `OsnmaLiveCaptureTests`). Verified: Android 68 tests; `xcodebuild` iOS Simulator and macOS builds succeed. **Not run:** the .NET tests (no .NET SDK on this Mac) and no Swift unit test target exists; the iPad and Mac were not checked on screen.

### 2026-12-19 · Antigravity · Mandatory server-side OSNMA verification & alert reporting
- **Changed:**
  - New `trisat_web/osnma_verifier.py`: Python port of `EuspaTrustAnchors.kt` and `OsnmaLiveVerifier.kt` (`load_euspa_trust_anchors`, `parse_inav_page` for 29/30/32-byte layouts, `OsnmaLiveVerifier` verifying DSM-KROOT ECDSA P-256 + `P_DK`, TESLA chain, ADKD 0/4 tags, ADKD 12 slow MAC tags at `S + 330 s`, dummy tags COP=0, and per-SV authentication/failure windows).
  - `trisat_web/trajectory.py`: `parse_trajectory_log()` now mandatorily re-verifies OSNMA from `[INAV]` pages against local EUSPA XML (`trisat_web/public/downloads/euspa/`), refuses logs with `INAV-SIMULATED`, no verified DSM-KROOT, or 0 server-verified authenticated fixes; recomputes every fix class (server wins on disagreement, invalidates SVs on `TagFailed` until re-verified, counts `server_overrides`); builds per-alert details (`kind`, `prn`, `adkd`, `utc`, `used_in_position`) and `prominent_warning`.
  - `trisat_web/certifier.py`, `trisat_web/server.py`, `trisat_web/static/app.js`: updated wording ("Position computed only from Galileo satellites whose navigation data was authenticated by OSNMA. Pseudoranges are not cryptographically protected."), server-override note, and prominent alert banner.
  - `trisat_web/tests/test_trajectory.py`: added tests against all three C# fixtures (`zedf9p_e1b_sfrbx_live.csv`, `s22_zedf9p_inav_e18_dummy_tags.csv`, `s22_zedf9p_e1b_inav_slowmac.csv`) and lying/unverified-KROOT refusal.
- **Verified:**
  - `trisat_web/.venv/bin/python -m unittest discover -s trisat_web/tests -v`: 6/6 passed (`zedf9p_e1b_sfrbx_live`: KROOT + >=7 keys + >=20 tags; `s22_zedf9p_inav_e18_dummy_tags`: 47 tags, 0 failed; `s22_zedf9p_e1b_inav_slowmac`: 70 tags, 11 slow MAC, 0 failed).
  - `node --check trisat_web/static/app.js`: passed.
  - Local PAdES-signed PDF from `field_logs/S22/20261218_184211_TRISAT.log`: server independently verified DSM-KROOT + 14 tags from `[INAV]` pages, overrode 163 early warm-start fixes before over-the-air KROOT, confirmed 25 green fixes, 1-page PDF (`463 852 B`).
- **Not verified:**
  - Not deployed to `trisat.jreyes13.net` (deploy only when maintainer asks).
  - Note for deployment: `trisat_web/public/downloads/euspa/` XMLs must also be present on the VPS (or pointed to by `DEFAULT_EUSPA_DIR`) when deploying.

### 2026-12-19 · Claude Code · Decisions by the maintainer: trajectory certificate
Agreed with the maintainer on 2026-12-19 for the trajectory certificate (`trajectory.py`, `certifier.py`, `server.py`, `/verify`):

1. **Server-side OSNMA verification, always.** The server re-verifies OSNMA from the log's `[INAV]` pages with the local EUSPA Public Key and Merkle root (AGENTS.md §1 rule 3): DSM-KROOT signature, TESLA chain, ADKD 0/4 tags and ADKD 12 tags (key S + 330 s). The app's `[OSNMA]` and `[AUTH-PVT]` lines are only cross-checked, never trusted; the server recomputes every fix class, and where the app disagrees the server wins and the certificate says so. Reference: `trisat_android/.../osnma/OsnmaLiveVerifier.kt` (or `trisat_sdr` if it already verifies), tested against `trisat_win/Trisat.Core.Tests/Fixtures/`.
2. **Alerts are reported, not a reason to reject.** A log is refused only when there is nothing to certify: `INAV-SIMULATED` data, no verified DSM-KROOT, or no authenticated fix.
   - A failed tag removes that satellite's authentication from that subframe until it verifies again with new data (new IODnav). Any fix that used it in that window is red, not green.
   - Each alert is listed with satellite, ADKD, time and whether the satellite was used in any position. Example from the S22 log of 2026-12-15: "4 tags failed, all from E18, not used in any position" (E18 is likely outside the OSNMA service, `USB_DRIVERKIT_IPADOS.md` §6).
   - A prominent warning box when: failed tags on a satellite used in a position, failed tags on several satellites, DSM-KROOT rejected, or TESLA keys rejected.

**Gap against the Antigravity entry below (same date):** `trajectory.py` takes the fix classes and tag counts from the log, so point 1 is not met yet, and failed tags only raise a global banner instead of downgrading the affected satellite and fixes (point 2). Wording stays as before: "position computed only from Galileo satellites whose navigation data was authenticated by OSNMA"; never "authenticated measurement".

**API contract:** accepted as written below (`POST /api/v1/certify-trajectory`, multipart `file`, `lang`, `verify_base_url`). Claude Code will add the "Request trajectory certificate" button in the React log analyzer (`trisat_web/src/`) once server-side verification is in; not started.

### 2026-12-19 · Antigravity · Trajectory certificate (PDF, /api/v1/certify-trajectory, /verify UI)
- **Changed:**
  - New `trisat_web/trajectory.py`: ports `playbackData.ts` & `logAnalysis.ts` to Python — parses raw TRISAT logs (Android, iOS/macOS, Windows/Linux), computes `log_sha256`, decodes `[INAV]` words 1–5 (29-, 30-, and 32-byte layouts), computes Galileo ECEF & az/el sky tracks from broadcast ephemerides, classifies fixes per `PositionTrust.kt` (`authenticated`, `approximate`, `weak-geometry`, `inconsistent`), refuses `INAV-SIMULATED` or logs with 0 green authenticated fixes.
  - `trisat_web/certifier.py`: added `build_trajectory_pdf()` (1-page A4: coloured track map with `>15 s` gap breaks, Start/End markers, scale bar, OSM attribution; Galileo skyplot with broadcast tracks marking authenticated SVs; 2-row PVT/OSNMA timeline bar; summary with durations, first fix, KROOT PKID, tag/rejection counts, platform/version, `log_sha256`; honest provenance & PAdES seal).
  - `trisat_web/server.py`: added `POST /api/v1/certify-trajectory` (`multipart/form-data`) and extended `GET /api/v1/verify/{csv_code}` for `kind: "TRAJECTORY"`.
  - `trisat_web/static/` (`index.html`, `app.js`, `styles.css`): added trajectory track rendering (coloured + `>15 s` gap breaks), skyplot tracks, alert banner, honest provenance note, and upload form with privacy notice.
  - New `trisat_web/tests/test_trajectory.py`: 5 unit tests covering 29/30/32-byte `[INAV]` layouts, Galileo nominal (~29,600 km) & eccentric E14/E18 orbits, fix classes, refusal of simulated/unauthenticated logs, and 1-page PDF generation.
- **API Contract for Claude Code (`trisat_web/src/` "Request trajectory certificate" button):**
  - Endpoint: `POST /api/v1/certify-trajectory` (`multipart/form-data` with `file` = raw `.log` bytes, optional `lang` = `en|es|fr|it|cs`, optional `verify_base_url`).
  - Response `201`: `{ csv_code, kind: "TRAJECTORY", verify_url, pdf_url, log_sha256, evidence_sha256, pdf_sha256, signature, issued_at_utc }`.
  - Errors: `422` `{ detail }` if `INAV-SIMULATED` is present, no green `authenticated` fix exists, or log has no timestamped records.
  - Rejection policy (`TagFailed` / `KrootRejected` / `TeslaKeyRejected`): allowed if >= 1 green `authenticated` fix exists, and displayed prominently in an alert banner on both the PDF and `/verify/{csv}`.
  - Privacy: the UI must warn the user before uploading that the certificate embeds the full route and is public to anyone with the QR/CSV.
- **Verified:**
  - `trisat_web/.venv/bin/python -m unittest discover -s trisat_web/tests -v`: 5/5 passed.
  - `node --check trisat_web/static/app.js`: passed.
  - Generated a 1-page PAdES-signed trajectory PDF locally from `field_logs/S22/20261218_184211_TRISAT.log` (17 broadcast ephemerides decoded, 188 green fixes, 8 Galileo sky tracks) and checked the rendered PNG visually (nothing committed/uploaded from `field_logs/`).
- **Not verified:**
  - Not deployed to `trisat.jreyes13.net` (per task: deploy only when maintainer asks).
  - Live browser click-through of `/verify/{csv}` for a trajectory certificate against a running server.

### 2026-12-19 · Claude Code · Android 2.5.3: C/N0 slider in Receiver Configuration
- **Changed:** `OsnmaCards.kt`: the 20/25/30/35 chips become `MinCnoSlider` (20-35 dB-Hz, 1 dB steps, saved when the finger is lifted; red at 20, orange towards `strongCnoDbHz`, green from it: 35 with a u-blox, 30 with the phone). `LiveOsnmaSession`: `DEFAULT_MIN_CNO` 25 -> 20, `MIN_CNO_OPTIONS` -> `MIN_CNO_RANGE = 20..35`. `LiveOsnmaSessionTest` uses the constant. Version 2.5.3 (versionCode 6). `ANDROID_GUIDE.md`, `USER_MANUAL.md` and the web `DocumentationHub.tsx` text updated.
- **Verified:** `testDebugUnitTest` (65 tests, 0 failures) and `assembleDebug`; `aapt2` shows 2.5.3 / 6; installed on the S22 over Wi-Fi.
- **Not verified:** the slider not looked at on screen yet. A phone that already saved a limit keeps it (the new default applies only to new installs or after clearing data). APK 2.5.3 and the web text not published.

### 2026-12-18 (night) · Claude Code · trisat_web: session playback in the log analyzer
- **Changed:**
  - New `trisat_web/src/components/playbackData.ts`: decodes Galileo I/NAV words 1-5 from the log's `[INAV]` pages (29-byte Android, 30-byte, 32-byte SFRBX layouts), computes satellite ECEF positions (OS SIS ICD Keplerian model) and azimuth/elevation from the median fix; fix classes follow `PositionTrust.kt` (approximate / PDOP > 10 / residual check FAILED are not green).
  - New `trisat_web/src/components/SessionPlayback.tsx`: play/pause, x1/x10/x30/x60, time slider and clickable timeline (rows: OSNMA position, OSNMA status, receiver GGA); map with the coloured track and a moving ball on OpenStreetMap tiles (toggle "Map"); Galileo skyplot with tracks, a lock for satellites with an OSNMA-authenticated ephemeris (filled when used in the fix at that moment), cyan when I/NAV is received, grey when only predicted.
  - `logAnalysis.ts`: collects `playback` (fixes with SV lists and class, no-fix reasons, EphemerisAuthenticated events, I/NAV times, sky tracks). `LogAnalyzer.tsx`: shows the playback above the trajectory plot.
  - `.claude/launch.json` (new, local preview config for `trisat_web` on port 4174).
- **Verified:** `tsc --noEmit` and `npm run build`. In the browser pane with the S22 log of 2026-12-18 18:42 (34 min, field log, not in git): playback runs, status and skyplot follow the time, no console errors. Ephemeris check in Node: 17 sets decoded, orbit radii about 29 600 km; azimuth/elevation agree with the Mission Planner TLE skyplot of the same log; an iPad SFRBX log decodes too (E14, eccentric orbit, 26 800 km, unhealthy). The Android code confirms the authenticated position uses Galileo only (`GalileoAuthenticatedPvt.kt`: `gnssId == GALILEO` and an OSNMA-authenticated ephemeris).
- **Published 2026-12-19:** `dist/` to trisat.jreyes13.net (`downloads/` excluded; rollback `index.html.bak-20261219`). Live checks: `index.html` identical to dist, assets, APK, EUSPA manifest and `/verify` return 200; the 18:42 log plays on the live site with no console errors and no request carrying the log.
- **Not verified / not done:** Logs from Windows/Linux not tried with the playback. Trajectory certificate PDF not started (see `WEBSITE_GUIDE.md` §7 item 6; it touches Antigravity's `certifier.py`).

### 2026-12-18 · Claude Code · Android and Windows/Linux: DSM-KROOT collection fix (port from iOS)

**Changed:**
- `trisat_android/.../osnma/OsnmaLiveVerifier.kt` and `trisat_win/Trisat.Core/Engines/OsnmaLiveVerifier.cs` (also used by Linux): same fix as iOS on 2026-12-18. `DsmBytes.put`/`Put` no longer drops every collected byte when one byte differs; a different byte replaces only that byte (the ECDSA signature still decides). DSM-KROOT bytes are taken from a subframe only once it is settled (complete, or the satellite has moved on to a later subframe), not page by page. A slot that received two different pages, the later one without a time word, is marked conflicted and skipped. The NMA header update moved from the collection function into ingest.
- New tests: `OsnmaLiveCaptureTests.LatePagesInUsbBurst_DoNotDropTheCollectedDsmKroot` (C#) and `OsnmaLiveCaptureTest.latePagesInUsbBurst_doNotDropTheCollectedDsmKroot` (Android): the real ZED-F9P capture with two pages per satellite delivered 5.1 s late at 120 s must still verify the KROOT with the real EUSPA key. Checked that both fail with the old collection logic (C#: the committed verifier; Android: old `put` and page-by-page collection restored temporarily).

**Verified:** `dotnet test trisat_win/TrisatWin.sln` 48/48, `dotnet test trisat_linux/TrisatLinux.sln` 48/48 + 9/9, `./gradlew :trisat_android:testDebugUnitTest :trisat_android:assembleDebug` 65 tests, 0 failures, APK built.

**Not verified:** on a phone or on Windows with live signals. Phone chips that lose many pages: an incomplete subframe now gives its bytes when the next subframe of that satellite starts (up to 30 s later), and not at all if the satellite is not seen again within 300 s (pruning).

### 2026-12-18 · Claude Code · iOS/macOS: session log replay mode

**Changed** (`trisat_ios/TRISAT/`):
- New `SessionLogReplayer.swift`: parses a TRISAT session log (`[RX]` NMEA, `[INAV]` SFRBX pages, `[RAWX]` epochs; `[INAV-SIMULATED]` skipped) off the main actor and plays it at 1×/4×/16×/60× from a chosen start time, with pause and stop.
- New `SessionReplayViews.swift`: *Settings > Session Log Replay* card (file importer, list of logs saved on the device, start slider, speed) and a purple `REPLAY · NOT LIVE DATA` strip above every tab.
- `GnssViewModel.swift`: `currentTime` (the log clock during a replay, else `Date()`) now drives the OSNMA, RAWX, GSV and staleness time checks; `beginReplay`/`endReplay` reset the OSNMA session, select mode 2, zero the network clock offset and restore it afterwards. During a replay CoreLocation, BLE/USB callbacks, the UDP listener, the simulator and the Assisted OSNMA bitwise check are ignored.
- `SessionLogWriter.swift`: `isSuspended`; nothing replayed is written to the session log (only `[SYS] [REPLAY]` start and stop lines).
- `PositionTrust.swift`, `OsnmaLiveViews.swift`: lights and badge use the replay clock; badge and failure banner prefixed `REPLAY ·`.
- Docs: `USER_MANUAL.md` (Settings tab), `MAC_GUIDE.md` (status and §7), `IPAD_IPHONE_GUIDE.md` (§1).

**Verified:**
- macOS and generic iOS builds succeed; signed build installed on the iPad Air M4.
- In the Mac app, replaying the 2026-12-11 iPad log at 16×: key light green, first authenticated fix at 15:32:14 UTC (same as in the field log; KROOT verified there at 15:31:43). Stop returns to live UDP; the live session log only got the two `[SYS] [REPLAY]` lines.

**Not verified:**
- Not tried on the iPad or iPhone itself (installed, launch failed because the iPad was locked).
- Replay of a Windows or Android log, and of a log with BLE-paced `$GALINAV` only.
- No unit tests for the parser (the app target has no test target).

**Follow-ups:** port the same replay to Android and Windows if wanted; `field_logs/` stays git-ignored (real positions).

### 2026-12-18 · Claude Code · iOS/macOS: start lights instead of the position strip, DSM-KROOT collection fix
- **Changed (`trisat_ios`):**
  - The grey "POSITION NOT AUTHENTICATED" strip above every tab is gone (maintainer's request). `PositionTrust.swift` now has `AuthenticationLights` (same six lights and rules as Android `AuthenticationLights.kt`, without the approximate weak-signal fix), `AuthenticationLightsCard` (in *Signal Proc.*, also in its standby screen; hidden in mode 0), `PositionFixBadge` (FIX / NO FIX / DEVICE / SIMULATED / AUTH FIX / OSNMA FAILED, in the Dashboard header pills) and `OsnmaFailureBanner` (red strip above every tab, only while `PositionTrust` is ALERT). `PositionTrust.evaluate` is unchanged.
  - `OsnmaLiveSummary`: `receivingSvids` (OSNMA field in the last 30 s, `OsnmaLiveVerifier.signalTimeout`) and `krootPercent`. `GnssViewModel`: `firstOsnmaPageAt`, `lastOsnmaPageAt`, `lastReceiverFixAt` (GGA with fix) and `receiverGalileoSvidsInFix` (GSA with NMEA 4.11 system ID 3).
  - **Bug fix, `OsnmaLiveVerifier.swift`:** the byte-level DSM-KROOT collection added on 2026-12-16 dropped every collected byte when one byte differed. Over iPad USB, pages delivered late (two pages 5 s late in one burst) are placed by arrival time in the wrong page slot, so the KROOT was reset again and again. Replaying the iPad field log of 2026-12-11 (`field_logs/ipad_air_m4/20261211_161342_TRISAT.log`), the current code never verified the KROOT, while the build used that day verified it at 15:31:43. Now: a different byte replaces only that byte; bytes are taken from a subframe once it is settled (complete, or the satellite has moved on to a later subframe); slots that received two different pages, the later one without a time word, are skipped. The replay now verifies the KROOT at 15:31:43 with no rejections, and the percentage climbs 60, 75, 87, 94 %.
- **Verified:** `xcodebuild` of `TRISAT` for generic iOS and macOS. Swift replays: the iPad log above (KROOT 15:31:43, satellites E02, E10, E11, E25, E32 authenticated, 0 failed); `s22_zedf9p_inav_e18_dummy_tags.csv` (47 tags, 0 failed, no false failures with 20/45/60 s background bursts, as before); `s22_zedf9p_e1b_inav_slowmac.csv` (70 tags, 11 ADKD 12, 0 failed, 0 keys rejected, as before). Mac app with the iPad log sent over UDP (`$GALINAV` + NMEA): lights red, then key orange with percentage, satellites orange, position blue; with the simulator the lights hide and the caption says simulated data is never authenticated; no strip above the tabs; Dashboard badge DEVICE in mode 0.
- **Not verified:** on the iPad itself; the green position light and AUTH FIX on a device (the UDP replay has no RAWX, and old tags fail the time check). Stopping the simulator switches to mode 0 and stops the UDP listener, and `isSimulatedTelemetry` stays true after switching back to UDP (existing behaviour, not changed).
- **Follow-ups:** ~~port the fix to Android and Windows/Linux~~ done 2026-12-18 (entry above). Apple has no saved KROOT (warm start) yet.

### 2026-12-18 · Antigravity · Interactive Leaflet map on /verify + centered skyplot & full satellite table
- **Changed:**
  - `trisat_web/certifier.py`: vertically centered skyplot when C/N0 bars are absent and increased satellite table height (`68 + n*15 pt`) so all rows render without clipping.
  - `trisat_web/server.py`: `/api/v1/verify/{csv_code}` now returns `hdop`, `pdop`, and `horizontal_error_m`.
  - `trisat_web/static/index.html`, `styles.css`, `app.js`: added an interactive Leaflet + OpenStreetMap map (`#verifyMap`) with zoom/pan, marker, and estimated error circle to the `/verify/{csv}` portal.
  - Uploaded to VPS and cleared `issued_pdfs/*.pdf`.
- **Verified:**
  - `node --check trisat_web/static/app.js` and local 1-page PDF generation passed.
- **Open:**
  - Restart `trisat-certifier` on the VPS (`systemctl restart trisat-certifier`) to activate the updated `server.py` and `certifier.py`.

### 2026-12-18 · Antigravity · Production PAdES + RFC 3161 + logo aspect ratio verified on trisat.jreyes13.net
- **Changed:**
  - `trisat_web/certifier.py`: fixed `trisat_logo.png` (1600×500, 3.2:1) drawing with `preserveAspectRatio=True` (`112×35 pt`) and shifted header text right (`x=158`); uploaded to VPS.
- **Verified (live HTTPS on `https://trisat.jreyes13.net`):**
  - `H9G27D84XXZPT8AF` PDFs in `es`, `it`, and `cs` all returned `200`, `pages=1`, `sig_intact=True`, `sig_valid=True`, embedded RFC 3161 timestamp (`2026-12-18 10:46:15–20 UTC`), and exact SHA-256 match with `/api/v1/verify/H9G27D84XXZPT8AF?lang=...`.

### 2026-12-18 · Antigravity · trisat_web: independent /pricing/ page in all 24 EU languages
- **Changed:**
  - `trisat_web/server.py`: mounted `/pricing/assets` and added `GET /pricing` and `GET /pricing/` serving `trisat_web/static/pricing.html`.
  - `trisat_web/static/pricing.html`, `trisat_web/static/pricing.js`, `trisat_web/static/pricing-i18n.js`: added independent Commercial & Partner Pricing Guide page in all 24 official EU languages, explaining that TRISAT is a free open-source demo/reference platform while companies/partners handle eIDAS certificates, pay-per-use/user-tiered hosting, self-hosted dedicated servers, support, terminal/GNSS hardware rental or donation (Android, iOS, u-blox, SXblue, Septentrio, SDR), and non-binding European reference price ranges (€).
  - `trisat_web/static/styles.css`: added layout styles for `.topbar-actions`, `.nav-link`, `.theme-toggle`, `.grid-3`, `.tier-card`, `.notice-box`, and `html[data-theme="light"]` theme variables.
  - `trisat_web/static/pricing.html` & `trisat_web/static/pricing.js`: added dark/light theme toggle (`#themeToggle`) persisted in `localStorage` (`trisat_theme`) with `prefers-color-scheme` fallback.
- **Verified:**
  - `node --check` on `pricing.js` and `pricing-i18n.js` passed; verified all 24 EU languages × 86 `data-i18n` keys present.
  - Deployed to `trisat.jreyes13.net` (`/var/www/vhosts/jreyes13.net/trisat_certifier/`) with Plesk nginx `location ^~ /pricing` proxy to `127.0.0.1:8096`.
  - Live HTTPS check confirmed `200` for `/pricing/` (including `#reference-prices`), `/pricing/assets/{styles.css,pricing.js,pricing-i18n.js}`, and `/verify`.

### 2026-12-18 · Antigravity · Full-page A4 PDF (logo, OSM map + error circle, skyplot, C/N0, EN/ES/FR/IT/CS)
- **Changed:**
  - `trisat_web/static/trisat_logo.png`: copied from `trisat_web/public/trisat_logo.png` so the certifier always has the official TRISAT logo.
  - `trisat_web/certifier.py`: redesigned `build_certificate_pdf()` as a full 1-page A4 certificate with TRISAT logo, status badge, QR (CSV), OSM map tile crop + estimated error circle + scale bar (with vector-grid offline fallback), polar Galileo skyplot + C/N0 mini-bars, satellite evidence table, and **EN/ES/FR/IT/CS** translations (`PDF_I18N`) using UTF-8 TrueType fonts (`DejaVuSans` on Linux / `Arial` on macOS) for Czech diacritics.
  - `trisat_web/server.py` & `trisat_web/static/app.js`: added `?lang=en|es|fr|it|cs` support on `/api/v1/verify/{csv_code}` and `/api/v1/certificates/{csv_code}/pdf` with per-language PDF caching and matching `pdf_sha256`.
  - Uploaded updated files to `deploy-gemini:/var/www/vhosts/jreyes13.net/trisat_certifier/`.
- **Verified:**
  - `node --check trisat_web/static/app.js` passed.
  - Local `http://127.0.0.1:8096`: `POST /api/v1/demo-certify` + `GET /api/v1/verify/{csv}?lang=en|es|fr` + `GET /api/v1/certificates/{csv}/pdf?lang=en|es|fr` returned 1-page PAdES-signed (`PADES_WITH_TSA`) PDFs; `build_certificate_pdf()` also verified for `it` and `cs` (1 page each, UTF-8 TrueType fonts).
- **Open:**
  - Restart `trisat-certifier` on the VPS (`systemctl restart trisat-certifier`) so production picks up the new PDF layout, and configure `TRISAT_P12_PATH` / `TRISAT_P12_PASS` in `/etc/trisat-certifier.env` for PAdES signing in production.

### 2026-12-18 · Antigravity · Deployed trisat_web certifier to https://trisat.jreyes13.net/verify
- **Changed:**
  - `trisat_web/server.py` & `trisat_web/static/index.html`: mounted static portal assets at `/verify/assets/` so `/verify` and `/api/v1/` coexist cleanly behind nginx on `trisat.jreyes13.net` without colliding with the main React app at `/`.
- **Deployed:**
  - Uploaded `server.py`, `certifier.py`, `requirements.txt`, and `static/` to `/var/www/vhosts/jreyes13.net/trisat_certifier/` via `deploy-gemini` (systemd service `trisat-certifier.service` on `127.0.0.1:8096` + nginx proxy for `/verify` and `/api/v1/`).
- **Verified (live HTTPS):**
  - `GET /`, `GET /verify`, `GET /verify/assets/{styles.css,i18n.js,app.js}` -> `200`.
  - `POST /api/v1/demo-certify` -> `201` (`UHWVPR9Y6SF5G3EZ`, `verify_url = https://trisat.jreyes13.net/verify/UHWVPR9Y6SF5G3EZ`).
  - `GET /api/v1/verify/UHWVPR9Y6SF5G3EZ` -> `200` (`VALID`).
  - `GET /api/v1/certificates/UHWVPR9Y6SF5G3EZ/pdf` -> `200` (8359 bytes, SHA-256 verified).
- **Open:**
  - Production service currently runs in `UNSIGNED_PREVIEW` mode until `TRISAT_P12_PATH` and `TRISAT_P12_PASS` are configured in `/etc/trisat-certifier.env`.

### 2026-12-18 · Antigravity · trisat_web: FNMT PAdES + RFC 3161 signing verified
- **Changed:**
  - `.gitignore`: added `/cert/` so local `.p12` files are never tracked.
- **Verified:**
  - Started `trisat_web` locally with `TRISAT_P12_PATH` (FNMT `.p12`, outside git), `TRISAT_P12_PASS`, and `TRISAT_TSA_URL=http://timestamp.digicert.com`.
  - `POST /api/v1/demo-certify` issued CSV `G7BLVJL9DE92S95L` with `signature.mode = "PADES_WITH_TSA"`.
  - Verified downloaded PDF SHA-256 matches `pdf_sha256` and `pyhanko` confirmed `Signature intact: True`, `Signature valid: True`, and embedded RFC 3161 timestamp.

### 2026-12-18 · Antigravity · trisat_web/static: About the Certificate & EU QTSPs (24 EU languages)
- **Changed:**
  - `trisat_web/static/index.html`: added `#about-cert` section explaining demo/personal FNMT certificate vs. user/organization-owned eIDAS Electronic Seals in production, a table of official EU QTSPs (ES, CZ, IT, BE, FR, DE, PT, NL, PL, AT), and a link to the official EU Trusted List (EUTL) browser.
  - `trisat_web/static/i18n.js`: added translations for all 10 new keys across all 24 official EU languages.
  - `trisat_web/static/styles.css`: added styles for `.qtsp-box`, `.qtsp-table`, and `.eutl-link`.
- **Verified:**
  - `node --check trisat_web/static/i18n.js` passed.
  - Verified served HTML and `i18n.js` on `http://127.0.0.1:8096`.

### 2026-12-18 · Antigravity · trisat_web certification server & trisat_sdr /api/v1/certify integration
- **Changed:**
  - `trisat_web/requirements.txt`: pinned `reportlab>=4.2.0,<5.0` and added `eval_type_backport>=0.2.0` for Python < 3.10 so `trisat_web` runs on macOS system Python 3.9.6 as well as 3.10+.
  - `.gitignore`: ignored `trisat_web/.venv/`, `trisat_web/issued_pdfs/`, and `trisat_web/trisat_certs.db`.
  - `trisat_sdr/certify_client.py`: added stdlib-only client (`build_certify_payload`, `submit_certification`, `utc_to_gst`, `CertifierError`) that maps `TrisatSdrReceiver.get_status_snapshot()` to `trisat_web` `POST /api/v1/certify` while preserving honest provenance (`SIMULATED` snapshots keep `authenticated_sv_count=0` and are rejected with 422).
  - `trisat_sdr/ui/web_dashboard.py`: added `POST /api/certify` endpoint delegating to `submit_certification()`.
  - `trisat_sdr/tests/test_certify_client.py`: added 4 unit tests covering simulated provenance, live authenticated mapping, invalid-fix rejection, and mocked `POST /api/v1/certify`.
- **Verified:**
  - `trisat_web` venv created and `uvicorn server:app --host 127.0.0.1 --port 8096` running locally.
  - Tested `POST /api/v1/demo-certify` (201), `GET /api/v1/verify/{csv_code}` (200), `GET /api/v1/certificates/{csv_code}/pdf` (matching SHA-256), `GET /verify/{csv_code}` (200), and `POST /api/v1/certify` (< 4 SVs -> 422; live 4-SV payload -> 201).
  - `python3 -m unittest discover -s trisat_sdr/tests -v`: 21/21 passed.
- **Not verified:**
  - PAdES + RFC 3161 signing with a real `.p12` FNMT/QTSP certificate (`TRISAT_P12_PATH` not set; currently runs in `UNSIGNED_PREVIEW` mode).
  - Browser UI click-through on `http://127.0.0.1:8096` (verified via HTTP/API; ready for user inspection in browser).

### 2026-12-18 · Claude Code · Docs: one guide per platform
- **Changed (docs only):**
  - New `docs/ANDROID_GUIDE.md`, `docs/MAC_GUIDE.md`, `docs/WINDOWS_GUIDE.md`, `docs/LINUX_GUIDE.md`. Same structure as the iPad guide: status box (what is verified on hardware, with dates and logs), requirements, install or build, connect the receiver, EUSPA keys, authenticated position, logs, troubleshooting, limitations.
  - `IPAD_IPHONE_GUIDE.md`: §4 no longer says the iPad USB-C driver is "planned" and points to `USB_DRIVERKIT_IPADOS.md`; Option C now says the app decodes `f9p_bridge.py` `RAW:` datagrams (it does since the RAW: port); the Mac part points to `MAC_GUIDE.md`.
  - `USER_MANUAL.md` §5 links every guide; its iOS/macOS paragraph now says to use `trisat_ios`, not `trisat_mac/`.
  - Links from `README.md`, `CLAUDE.md`, `trisat_win/README.md`, `trisat_linux/README.md`. `AGENTS.md` §2: update a platform guide's status box when a change or a field test changes what users do or what is verified.
- **Verified:** UI labels, file paths and settings named in the guides were checked against the code (`GnssReceiverMode.kt`, `PositionTrust.kt`, `LocationGnssManager.kt` → `no_backup/Logs`, `SettingsView.swift`, `SessionLogWriter.swift` → `~/Documents/TRISAT/Logs`, `MainWindow.xaml`, `MainWindow.axaml`, `EuspaKeyPathStore.cs`, `99-trisat-gnss.rules`). All relative links resolve.
- **Not verified:** nothing was run on Windows, Linux or a Mac with a receiver. The Windows and Linux guides describe the code, and their status boxes say the .NET changes since 2026-12-15 are not compiled. The Mac guide says no Mac session log with a KROOT exists.
- **Findings for the maintainer:** Linux has no session log and does not remember the EUSPA files; Windows and Linux have no built-in Merkle root; `trisat_mac/` is an outdated copy (decide whether to delete it).

### 2026-12-18 · Claude Code · Docs: the iPad reached a Galileo-only authenticated fix (2026-12-11)
- **Found:** `field_logs/ipad_air_m4/20261211_161342_TRISAT.log` (git-ignored) shows the first live Galileo-only authenticated fix on the iPad Air M4, ZED-F9P on USB-C through the DriverKit driver. DSM-KROOT verified at 15:31:43 UTC; first fix 31 s later (E02, E10, E11, E25, 35 dB-Hz floor, weak-signal mode off); 75 fixes with 4–5 SVs until 15:33:29; median 3.9 m horizontal against the receiver's own fix (max 8.9 m); 0 failed tags. The first I/NAV page came 12 min after plug-in. The S22 log `field_logs/S22/20261217_202113_TRISAT.log` (same receiver, USB) has 256 fixes, median 2.5 m.
- **Changed (docs only):** status block of `USB_DRIVERKIT_IPADOS.md`, §6 of `WEBSITE_GUIDE.md` (the site may now say the iPad reached an authenticated fix, as a first field test), `IPAD_IPHONE_GUIDE.md` (intro, capability table, port note) and the iPadOS row of `CLAUDE.md`. Item 5 of the 2026-12-09 evening entry ("look for the FIRST fix line") is done.
- **Verified:** the numbers above, counted from the two logs with `grep`.
- **Not verified:** no code changed, no tests run. The 30 dB-Hz mode and the RTL-SDR on the iPad are still untested live. The site texts were not changed or deployed.

### 2026-12-18 · Claude Code · iPad USB driver: no reads while TRISAT is in the background, backoff after read errors
- **Changed (`trisat_ios`):**
  - `TRISATUbloxDriver`: reads the bulk IN endpoint only while a connected app asks for data (new selector `kTrisatUbloxMethodSetStreaming` = 2 in `TrisatUbloxShared.h`). No read starts at driver start any more; a user client that closes (app terminated) stops its request. Pausing aborts the pending read. Request changes from the user client run on the driver's default queue (`DispatchSync`).
  - `TRISATUbloxDriver`: after a read error (or a failed `AsyncIO`) the next read waits 10 ms, doubling up to 1 s while the errors continue (`IOTimerDispatchSource`), instead of re-arming at once. Unplug statuses still stop reading.
  - Ring header: the former `reserved0` byte is now `streaming` (layout unchanged). The `[USB] driver:` log line says `reading` or `paused`.
  - `IpadUsbGnssManager`: starts the driver's reads on connection, pauses them in `suspendForBackground`, and on resume skips the bytes stored before the pause. This also fixes the stale-data problem found on 2026-12-16: after a pause, old RAWX epochs and pages were processed with the current time. With an older driver the start/pause call returns "unsupported" and is only logged.
  - Driver target `CURRENT_PROJECT_VERSION` 1 → 2, so iPadOS replaces the installed driver.
- **Verified:** `xcodebuild` of the `TRISAT` scheme for generic iOS (the driver compiles with no warnings and is embedded as `CFBundleVersion` 2) and macOS. The `TRISATUbloxDriver` scheme alone has no valid generic destination (existing; build it through the app).
- **Not verified:** nothing on the iPad. To check: the receiver still streams after plugging in; `[USB] driver: paused` after the app goes to the background and `reading` on return; battery with the cover closed and the receiver plugged in; that iPadOS loads driver build 2 (a new approval in *Settings › Apps › TRISAT › Drivers* may be needed). The retry backoff was not exercised: it needs a read error.
- **Follow-ups:** the Apple USB transport entitlement request (`docs/APPLE_DRIVERKIT_REQUEST.md`) was submitted on 2026-12-19 (ID `98BRG9AG33`), waiting for Apple.

### 2026-12-17 (late night) · Claude Code · OSNMA ADKD 12 (slow MAC) on Android, iOS/macOS and Windows/Linux
- **Changed (`android`, `trisat_ios`, `trisat_win/Trisat.Core`, docs, web texts):**
  - `OsnmaLiveVerifier` (.kt, .swift, .cs): ADKD 12 tags of subframe S are verified over the ADKD 0 data with the TESLA key of S + 330 s (`SLOW_MAC_KEY_DELAY_SECONDS` / `slowMacKeyDelaySeconds` / `SlowMacKeyDelaySeconds`). Navigation words are kept for 15 min (at most 40 per word type) and tags and keys for 13 subframes. A verified ADKD 12 tag counts in `verifiedTags`, `verifiedSlowMacTags` and `slowMacSvids`, but never marks a satellite or ephemeris as authenticated (that stays ADKD 0).
  - A new DSM-KROOT of the same chain (same CIDKR and alpha) keeps the verified keys, and keys older than the KROOT are no longer re-checked against it. Before this, a second KROOT in one session produced false "TESLA key REJECTED" events.
  - UI: the Live OSNMA card on Android and iOS shows "(n delayed ADKD 12)" in the tag line.
  - Docs: `AGENTS.md` rule 4, `USER_MANUAL.md` (delayed tags), `OSNMA_KEYS_GUIDE.md` §3, `WEBSITE_GUIDE.md` §5, `README.md`, `USB_DRIVERKIT_IPADOS.md`; web `DocumentationHub.tsx` and `HardwareAndKeys.tsx`.
  - New fixture `trisat_win/Trisat.Core.Tests/Fixtures/s22_zedf9p_e1b_inav_slowmac.csv`: 13 minutes of S22 + ZED-F9P Galileo pages (29-byte Android layout), navigation broadcast only, no position.
- **Verified:** the 330 s delay on five S22 field logs: 304 ADKD 12 tags authenticated, none failed (delays of 270, 300 and 360 s fail). Android `testDebugUnitTest` (new `slowMacTags_verifyWithTheKeyTenSubframesLater`) and `assembleDebug`. Swift: the same fixture through the iOS verifier gives 11 ADKD 12 tags authenticated, 0 failed, 0 keys rejected; `xcodebuild` for generic iOS and macOS (`trisat_ios`). The iOS simulator build fails because DriverKit cannot build for the simulator (not related).
- **Not verified:** the C# code was **not compiled or tested** (no .NET on this Mac): run `dotnet test trisat_win/TrisatWin.sln` and add a C# test with the new fixture. `trisat_mac` does not contain the live verifier. `trisat_sdr/nav/osnma_engine.py` still lists ADKD 12 without the key delay (informational only).
- **Published (2026-12-18, at the maintainer's request):** Android `versionName` 2.5.2 (`versionCode` 5) as `TRISAT-v2.5.2-debug.apk` and `trisat-latest.apk` (SHA-256 `5bbc7b0b…e248e`, same signer), with a new `release-info.json`; v2.4, v2.5 and v2.5.1 kept. The site was rebuilt and deployed with the ADKD 12 texts. Rollback: `index.html.bak-20261218`. Not installed on the S22 yet (not connected).
- **Web key texts (2026-12-18, deployed at the maintainer's request):** Downloads now explains how each version gets the EUSPA files: Android and Apple apps (download button or file picker, checked against the built-in Merkle root), Windows and Linux (files from the GSC portal, leaf-of-the-Merkle-tree check, no built-in root), SDR replay, and key renewal. Also fixed: the Windows step that pointed to files "below", the log analyzer text (Android and iPhone logs too) and the checksum hint (macOS/Linux `shasum`). `docs/EUSPA/` (the public GSC PDFs, moved from the tracked `EUSPA/PDFs/`) is now git-ignored. Rollback: `index.html.bak-20261218b`.
- **Open:** Windows and Linux have no built-in Merkle root and no download button; adding both would make key loading the same on every platform.

### 2026-12-17 (night) · Claude Code · Android: six start lights, weak signals, lock and frequencies in the bars, u-blox configuration
- **Changed (`android` only):**
  - Start lights: key, four satellites, position (`AuthenticationLights.kt`). Blue position = not authenticated; orange = uses an authenticated satellite, or approximate; green = `PositionTrust` AUTHENTICATED.
  - `WeakSignalPvtSolver`: strong signals first; otherwise signals down to the user's limit (default 25 dB-Hz), with the fix flagged `approximate`, which is CAUTION in `PositionTrust` and never green. Fixes with PDOP above 20 are discarded. This replaces the "Accept weaker signals" switch. **`PositionTrust.swift` and `PositionTrust.cs` do not have this yet.**
  - `NmeaGnssParser` keeps one entry per signal (NMEA 4.11 signal ID). Satellite counts and trust scores use `GnssStatusData.strongestSignals`, one entry per satellite.
  - Signal bars: lock on OSNMA-authenticated Galileo satellites; the BeiDou label at 1207 MHz is B2.
  - Settings, Receiver Configuration: C/N0 limit, Galileo only (`CFG-SIGNAL-*_ENA`, RAM layer, with `CFG-VALGET` readback) and cold start (`UBX-CFG-RST`). USB only.
  - Warm start: the verified DSM-KROOT is saved and its signature is verified again with the local EUSPA key at start (at most 40 h old). It is not a trust anchor.
- **Verified:** `testDebugUnitTest` (new tests for all of the above) and `assembleDebug`. Two field sessions replayed at the four limits: at 25 dB-Hz the first position of the terrace session comes after 4 min 19 s instead of 22 min 51 s, 1611 s with an approximate position (median offset 30 m, 95 % 150 m, maximum 539 m); the green positions do not change (55 s, maximum 31 m). In the other session green stays at 2.4 m median, 6.1 m maximum. The terrace session was also sent to the emulator over UDP: lights, locks, E1/E5b bars and warm start seen on screen.
- **Published (2026-12-17, at the maintainer's request):** this build as `TRISAT-v2.5.1-debug.apk` and `trisat-latest.apk`, with a `release-info.json` written by hand (Android only). The site was then rebuilt and deployed: Android texts corrected (on-device OSNMA), the ADKD 12 claim removed, and the log charts and ESP32 SPI pinout of 2026-12-16 are now public. Rollback: `index.html.bak-20261217`.
- **Not verified:** Galileo only and cold start on a real receiver; the green position light on a device (the UDP replay has no pseudoranges).


### 2026-12-17 · Claude Code · Android: Signal Monitor block order, and analysis of the S22 field logs
- **Changed:**
  - `android`: Signal Monitor order is now position, signal strength, OSNMA authentication, raw signal monitor, reception per constellation, OSNMA reception, I/NAV receiver test. All card titles have the same style, and their badges are no longer cut off.
  - `.gitignore`: `/field_logs/` holds the session logs of the field tests. They contain real positions: never commit them.
- **Verified:** `testDebugUnitTest` and `assembleDebug`; order and titles seen on the Pixel 9 emulator (dark theme). First authenticated positions outdoors with the external receiver on the S22.
- **Not verified:** the new order on a tablet.
- **Field result:** beside a building, six satellites were authenticated within 6 minutes but only two stayed above 35 dB-Hz, so there was no position. Fixes with extreme PDOP (up to 400) were kilometres off; they are never green, but they are still shown as "weak geometry".
- **Open idea, undecided:** position from three satellites plus height.

### 2026-12-16 · Google Antigravity (Gemini) · ESP32 hybrid bridge SPI transport, Galileo RAWX (`$PTRSRAWX`), unicast UDP & live flash
- **Changed:**
  - `trisat_hw/esp32/esp32_hybrid_bridge/esp32_hybrid_bridge.ino`:
    - Switched receiver link from UART2 to **hardware SPI @ 2 MHz** matching the photo-verified physical wiring (`LOLIN32 ESP32` ↔ `SparkFun GPS-RTK-SMA ZED-F9P` with `D_SEL` closed): `SCK=GPIO18` (pink), `MISO=GPIO19` (white/grey ← `TX/MISO`), `MOSI=GPIO23` (orange → `RX/MOSI`), `CS=GPIO33` (green ← `CS`), `3V3` (red), `GND` (black). Idle `0xFF` bytes are skipped only outside UBX frames so `0xFF` inside binary UBX payloads/checksums is preserved; SPI is drained in 64-byte bursts so `CS` is never held LOW during Wi-Fi/BLE/Serial I/O.
    - Added ZED-F9P SPI RAM initialization (`UBX-CFG-VALSET` for `CFG-SPIINPROT-UBX`, `CFG-SPIOUTPROT-UBX/NMEA`, `CFG-MSGOUT-UBX_RXM_SFRBX_SPI`, `CFG-MSGOUT-UBX_RXM_RAWX_SPI` + 3-byte `UBX-CFG-MSG` for GGA/GSA/GSV/RMC/GST/SFRBX/RAWX at 1 Hz) and a 5 s `[STAT]` serial diagnostic heartbeat.
    - Added `UBX-RXM-RAWX` (`0x02 0x15`) decoding and Galileo-only (`gnssId == 2`) forwarding as `$PTRSRAWX,<hex>*CS\n` over Wi-Fi UDP (matching Windows `UbxRawxParser.BuildGalileoRelaySentence` and iOS `UbxRawxParser.parseRelaySentence`), capped at 22 measurements (11 dual-frequency SVs, <= 1454 B per UDP datagram to avoid IP fragmentation).
    - Expanded `ubxPayload` from 256 B to `3072` B (with `UBX_SKIP_PAYLOAD` sync-safe draining) so full multi-GNSS `RAWX` frames are never truncated.
    - Added `TRISAT_PING` UDP client registration (up to 4 unicast clients with 15 s timeout, falling back to `192.168.4.255` broadcast when 0 clients are registered) to match `GnssTelemetryBridge.swift` and avoid iOS broadcast drops / duplicate packets.
    - Added Arduino-ESP32 4.x BLE compatibility (`BLEStream` NUS when `ESP_ARDUINO_VERSION_MAJOR >= 4`, keeping `BLEDevice`/`BLEServer` for 2.x/3.x) and preserved Galileo I/NAV Word Type 0 in `$GALINAV`.
  - `trisat_hw/esp32/esp32_sniffer/esp32_sniffer.ino`: updated to the photo-verified SPI pinout (`SCK=18, MISO=19, MOSI=23, CS=33`) with an active `UBX-MON-VER` SPI poll and continuous SPI stream monitor.
  - Documentation & UI pinout alignment across the repo: `trisat_hw/README.md`, `trisat_hw/docs/zed_f9p/ZED-F9P_Interface_Guide.md`, `README.md`, `CLAUDE.md`, `docs/USER_MANUAL.md`, `docs/IPAD_IPHONE_GUIDE.md`, `docs/MULTIPLATFORM_USB_ARCHITECTURE.md`, `trisat_web/src/components/HardwareAndKeys.tsx`, and `trisat_sdr/ui/web_pages.py` now all document the verified 6-wire SPI pinout (`Black=GND, Red=3V3, Green=CS/GPIO33, Orange=MOSI/GPIO23, White/Grey=MISO/GPIO19, Pink=SCK/GPIO18`), `Huge APP` + `115200` CH340 flashing settings, Galileo `$PTRSRAWX` over ESP32 Wi-Fi UDP, and `TRISAT_PING` unicast registration.
- **Verified:**
  - `esp32_hybrid_bridge.ino` compiled cleanly with `arduino-cli` (`esp32:esp32:esp32:PartitionScheme=huge_app`, `esp32:esp32@4.0.0`): 1,748,233 B flash (55%), 71,464 B RAM (21%), 0 warnings.
  - `esp32_sniffer.ino` compiled cleanly with `arduino-cli` (`esp32:esp32:esp32`, `esp32:esp32@4.0.0`): 297,069 B flash (22%), 23,304 B RAM (7%), 0 warnings.
  - Flashed `esp32_hybrid_bridge.ino` onto physical ESP32-D0WDQ6 (CH340 on `COM4`, 115200 baud) with verified flash hashes.
  - Live SPI hardware verification on `COM4` (ESP32 powering ZED-F9P `FWVER=HPG 1.51` indoors): clean 1 Hz NMEA (`$GNRMC`, `$GNGGA`, `$GNGSA`, `$GPGSV`, `$GLGSV`, `$GAGSV`, `$GBGSV`, `$GNGST`) and checksum-valid binary UBX frames (`[STAT] SPI rx=7970 B | NMEA=210 UBX=23`), `TRISAT-GNSS` Wi-Fi AP + `TRISAT-GNSS-BLE` active.
  - Also configured ZED-F9P `UART1` and `UART2` permanently in Flash (`UBX-CFG-VALSET` 24/24 verified via `COM3`) at 115200 bps with NMEA + SFRBX + RAWX for any future UART use.
  - `python -m unittest discover -s trisat_sdr/tests -v`: 17/17 passed.
  - `cd trisat_web && npm run build` (`tsc && vite build`): passed cleanly (0 errors).
- **Not verified:**
  - Outdoors live sky test with Galileo satellites in view (to observe `[GALILEO I/NAV]` + `[GALILEO RAWX]` over SPI and end-to-end OSNMA + authenticated Galileo position on the iPhone via Wi-Fi `TRISAT-GNSS`).
  - `trisat_web/dist` was not deployed to `trisat.jreyes13.net` (only local build verified).
- **Follow-ups:**
  - Connect iPhone/iPad to Wi-Fi `TRISAT-GNSS` (mode 🌐 UDP :9090) and verify `[UDP] Registered unicast client`, `$GALINAV`, `$PTRSRAWX`, live OSNMA verification, and Galileo authenticated position outdoors.
  - Optional: extend ESP32 SoftAP UDP delivery to iterate DHCP client IPs (so Windows/Linux passive listeners work concurrently alongside iPhone/iPad `TRISAT_PING` clients) and add UDP `:9090` mode to `trisat_android`.

### 2026-12-15 (night) · Claude Code · Android: clean launcher icon and start lights for the authenticated position
- **Changed:**
  - `android`: `ic_launcher_background.xml` was the Android Studio template grid (white lines over the icon); now it is the plain brand colour.
  - `android`: new `AuthenticationLights.kt` and a row of five start lights in the Signal Monitor (`AuthenticationLightsRow.kt`) (all red: no signal or no keys; one orange per authenticated satellite; all green: authenticated position), with the DSM-KROOT percentage (`OsnmaLiveSummary.krootPercent`) and a timer. At the maintainer's request Android no longer has the strip under the top bar (`PositionTrustBanner.kt` removed): the badge at the top right says FIX (neutral), AUTH FIX (green) or OSNMA FAILED (red). The lights show progress only; `PositionTrust` still decides, and its rule and texts did not change.
  - `android`: Signal Monitor order is now receiver position, OSNMA, then the radio signal. The list of satellite channels is a vertical C/N0 bar chart (`SignalStrengthCard.kt`): all satellites, or one constellation, with the iPad thresholds. The band spectrum no longer shows invented C/N0 values for a band without satellites.
  - `android`: the start-up screen uses the icon background colour (`brand_background`) instead of white.
- **Verified:** `testDebugUnitTest` (4 new tests) and `assembleDebug`. All the light states seen on the Pixel 9 emulator with temporary fake data, since removed.
- **Not verified:** the lights with a live signal on a phone.
- **Set aside by the maintainer (Android first):** `dotnet test` for Windows and Linux; the new build on the iPad; iPad battery in standby; outdoor test with the ZED-F9P on the S22. The start lights are Android only for now.

### 2026-12-15 (evening) · Claude Code · All platforms: dummy tags, page-level KROOT, "is my position authenticated?" strip, iPad power use
- **Changed:**
  - `ios`, `win` (`Trisat.Core`, so `linux` too): tags with COP = 0 are verified over zeros, as on Android (event `TagDummy`). An out-of-service satellite such as E18 no longer raises a false `TAMPER DETECTED`.
  - `android`, `ios`, `win`: the DSM-KROOT is collected byte by byte from every CRC-valid page whose subframe also has the DSM_ID/BID page, instead of only from complete subframes. The ECDSA signature still decides.
  - All platforms: an always-visible strip that says whether the position is authenticated right now, and if not, why. One rule and the same texts in `PositionTrust.kt`, `PositionTrust.swift` and `PositionTrust.cs`: green needs an authenticated fix at most 10 s old, consistent ranges and PDOP up to 10. Change the three files together.
  - `android`: Threat Analysis said "Cryptographic OSNMA verified" whenever there was no threat, even without OSNMA; corrected. The OSNMA sub-score is labelled as navigation data, not position. The FIX badge is neutral: green is kept for the authenticated position.
  - `linux`: reads `UBX-RXM-RAWX` from the serial port and computes the authenticated position, like Windows.
  - `ios`: in the background the app stops location, timers, the Bluetooth scan, the UDP listener and the RTL-SDR stream; a connected Bluetooth receiver keeps working. Wi-Fi discovery pings (every 2.5 s) now run only in UDP mode. The iOS Simulator build works again.
- **Verified:** Android `testDebugUnitTest` and `assembleDebug`. iOS, iOS Simulator and macOS builds. The Swift verifier, run on the Mac with the real S22 session: 47 tags authenticated, 0 failed, 3 E18 dummy tags; with one page of every subframe dropped, the KROOT still verifies. iPad simulator: the UDP socket closes in the background and reopens in the foreground. The strip was seen only in its grey state (iPad simulator, Android emulator).
- **Not verified:** **no .NET code was compiled or tested** (no .NET SDK on this Mac): run `dotnet test` for `TrisatWin.sln` and `TrisatLinux.sln` first. The green, amber and red strip on a device; battery use on a real iPad; COP = 0 on a live signal.
- **No measured gain:** on the three S22 logs the page-level KROOT verifies at the same second as before, and the internal-chip log still has no KROOT.
- **Follow-ups:** `TRISATUbloxDriver.cpp` re-arms the bulk read at once after most errors and keeps reading while the app is closed; check it on the iPad, with the receiver plugged in, as a possible battery drain. `trisat_mac/` (the old copy) did not get these changes.

### 2026-12-15 (later) · Claude Code · Android: EUSPA keys, on-device OSNMA and authenticated position (port of the iPad work)
- **Changed:**
  - `android`: new `data/gnss/osnma/`: EUSPA XML loading, storage and mirror download (pinned Merkle root), `OsnmaLiveVerifier`, `GalileoPvtSolver`, `SessionLog`, and `LiveOsnmaSession`, which `LocationGnssManager` feeds. Beyond the iPad: `PhoneRawxBuilder` makes pseudoranges from the phone's own chip.
  - `android`: new `ui/components/OsnmaCards.kt` (trust anchors, weak-signal switch, session logs, authenticated position, events). It replaces switches that did nothing and System Information rows that were not true.
  - `android`: `OsnmaStatus.VERIFIED` is now reachable, only from the on-device verifier. A tag failure or a reference mismatch gives `FAILED`. The screen stays on while keys are loaded, except in simulation.
  - `android`: the ZED-F9P is now also asked for `UBX-RXM-RAWX` over USB.
  - `AGENTS.md` rule 4, `README.md`, `USER_MANUAL.md` §5 and `WEBSITE_GUIDE.md` §5.
  - `android`: tags with COP = 0 are verified over zeros, as OSNMA SIS ICD v1.1 §4.2.1.2 and §6.7 require (new event `TagDummy`). **`trisat_ios` and `trisat_win` ignore COP**, so an out-of-service satellite such as E18 raises a false `TAMPER DETECTED` there. This is the likely cause of the E18 failures in the iPad field test.
  - `android`: the authenticated position is marked WEAK GEOMETRY when PDOP is above 10.
- **Verified live (Galaxy S22 + ZED-F9P over USB-C, by the maintainer):** KROOT verified; 64 and 61 tags authenticated in two sessions; first fix 15:17:13 UTC. Best: 5 SVs, E1+E5b, PDOP 3.2, 4.6-4.9 m horizontal and about 12-13 m vertical from the receiver's own position. With PDOP 47 the fix was 72 m off horizontally. `UBX-RXM-RAWX` arrives over USB, so the configuration works. The 4 failed tags were all E18 dummy tags (COP = 0, health status 01); that session is now a test fixture.
- **Verified live (S22 internal chip):** 691 CRC-valid I/NAV pages with OSNMA from 8 satellites and 842 measurement epochs in 13 minutes. No KROOT: few subframes were complete (all 15 pages), and in most usable subframes the HKROOT carried a DSM-PKR (DSM_ID 12), not the DSM-KROOT.
- **Verified:** `testDebugUnitTest` (52 tests) and `assembleDebug`. The Windows test capture gives the same result as on the iPad: KROOT verified, 23 tags authenticated, 0 failed, 5 ephemerides. Solver checked with synthetic ranges. On a Galaxy S22 (SM-S901B, Android 16): installs, downloads and verifies PKID 2 from the mirror, keeps the keys after a restart, and writes the session log.
- **Not verified:** an authenticated position with the phone's own chip; the dummy-tag fix on a live signal; a real ESP32; file import and log export on a device. It is not known whether `CFG-VALSET` (`0x209102A7`) or the legacy `CFG-MSG` enabled RAWX.
- **Follow-ups:** (COP = 0 port and DSM-KROOT from incomplete subframes: done, see the entry above.) The website still describes the published APK: update its Android texts only with a new APK. As on the iPad, a failed tag keeps `TAMPER_DETECTED` for the rest of the session.

### 2026-12-15 · Claude Code · Android: ESP32 over Wi-Fi, first-launch GNSS fix, honest UI; Apple driver request draft
- **Changed:**
  - `android`: new `data/gnss/net/` (`UdpGnssReceiver`, `GalinavSentence`, `UdpSourceLock`): external mode also receives the ESP32 bridge on UDP `:9090`. USB has priority. `$GALINAV` sentences with extra fields (simulators, Windows relay) are rejected.
  - `android`: the phone's GNSS callbacks are now registered after the location permission is granted on first launch (previously only after an app restart).
  - `android`: the BLE sensor pod asks for the Bluetooth permissions, reports failures, and advertises its name in the scan response (name + UUID exceeded 31 bytes).
  - `android`: removed fabricated values: hard-coded San Francisco "authenticated" coordinates, per-constellation positions and accuracies, fixed Galileo PRNs shown as I/NAV active, and the permanent "LOCKED" badge.
  - `docs`: `APPLE_DRIVERKIT_REQUEST.md` (draft, not submitted), `USER_MANUAL.md` §5, pointer in `USB_DRIVERKIT_IPADOS.md`.
- **Verified:** `testDebugUnitTest` (35 tests, 4 new in `UdpGnssTest`), `assembleDebug`, `bundleRelease`. On the Pixel 9 emulator: GNSS registrations go from 0 to 4 after the first grant; ESP32-format UDP packets reach the UI; the BLE pod asks for permission and advertises.
- **Not verified:** no physical phone, ZED-F9P or ESP32 was used. Real I/NAV pages over Wi-Fi and USB, and Wi-Fi broadcast reception on a Samsung, are untested.
- **Follow-ups:** test on a Galaxy S22 (internal, USB-C, Wi-Fi); Play readiness (`applicationId` is still `com.example.myapplication`, target API 36, upload key, privacy policy); OSNMA cryptography on Android; submit the Apple request.

### 2026-12-12 · Google Antigravity (Gemini) · Web LogAnalyzer charts & iPadOS EUSPA key status UI (`trisat_web`, `trisat_ios`)
- **Changed:**
  - `trisat_web/src/components/logAnalysis.ts`: extended `LogAnalysis` with `ggaPoints`, `authFixPoints`, `timelineSeries` (1-second resolution up to 3600s, adaptive above: `galGsvInView`, `galGsvStrong` ≥ 35 dB-Hz, `galAuthSvs`, `allSatsUsed`, `maxGalCn0`, `osnmaState`), `durations` (`totalMs`, `ggaFixMs`, `osnmaLiveMs`, `authPvtFixMs`), and `skyComparison.expectedSvs` (with `observed` and `authenticated` flags).
  - `trisat_web/src/components/LogCharts.tsx`, `LogAnalyzer.tsx`: added:
    - `SessionTimelineChart`: interactive SVG time-series with top OSNMA state bar, satellite/C/N0 curves, hover tooltip, preset time windows (`Full`, `10 min`, `5 min`, `2 min`, `1 min`), and a horizontal X-axis range slider (`Scroll X`) to pan through time.
    - `TrajectoryPlot`: 2D local-meter scatter/track plot comparing `$GNGGA` receiver track against `AUTH-PVT` fixes (`E1+E5b` vs `E1`), with scale bar and `Zoom on AUTH-PVT` toggle.
    - `LogSkyplot`: polar skyplot showing SGP4 expected satellites vs tracked vs OSNMA-authenticated (Galileo-first with all-constellations toggle).
    - `Authenticated Galileo Fix` card now displays `OSNMA live` and `AUTH-PVT` effective durations.
  - `trisat_ios/TRISAT/OsnmaLiveViews.swift`:
    - `OsnmaTrustAnchorsCard`: added a prominent `KEYS LOADED · PKID <id>` / `KEYS MISSING` badge, a highlighted status box confirming keys are active and persisted across launches, and downgraded the download button to bordered `"Re-download / update from trisat.jreyes13.net"` when keys are already loaded.
    - `AuthenticatedPositionCard`: added a green `"EUSPA keys loaded (PKID <id>, Merkle verified)"` indicator line on the Dashboard.
- **Verified:**
  - `cd trisat_web && npm run build` (`tsc && vite build`) succeeded with 0 errors.
  - `xcodebuild -project trisat_ios/TRISAT.xcodeproj -scheme TRISAT -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO build` succeeded (`** BUILD SUCCEEDED **`).
  - Deployed `trisat_web/dist/` to `trisat.jreyes13.net` via `deploy-gemini` (without `--delete`, with `index.html.bak-20261212` backup).
  - Verified HTTP `200` on `https://trisat.jreyes13.net/` (serving `index-DIKJx17B.js`) and `/downloads/euspa/manifest.json`.
- **Not verified:**
  - Interactive browser rendering of the new `LogAnalyzer` charts on a live browser session.
  - Live iPadOS device run (only generic iOS build verified).
- **Follow-ups:**
  - Maintainer to commit/push local changes when ready (per `AGENTS.md` §3.6).

### 2026-12-11 · Google Antigravity (Gemini) · Web Home landing tab, enhanced Log Analyzer, Hardware & Keys + deploy (`trisat_web`)
- **Changed:**
  - `trisat_web/src/components/LandingHome.tsx`, `Navbar.tsx`, `App.tsx`: integrated the landing page as the default `home` tab inside the React SPA (instead of the separate `portada/` static page), with prominent CTAs for **Upload & Analyze Session Log**, **Launch Mission Planner**, **Downloads (APK · WIN · EUSPA)**, and **Hardware & Keys**, plus Triad Architecture & OSNMA Trust Model cards.
  - `trisat_web/src/core/orbitMath.ts`: extracted `calculateSatellitesAtTime` to compute SGP4 satellite visibility at an exact UTC `Date` (reused by `calculateSatellitesForEpoch`).
  - `trisat_web/src/components/logAnalysis.ts`: added `firstGga`, NMEA `GSV` parsing per constellation (ordered **Galileo first**, then GPS, BeiDou, GLONASS), `osnmaBySv` per-SV counts (`inavPages`, `tagsOk`, `tagsFail`, `ephOk`, `maxCn0`), and `skyComparison` comparing observed PRNs against the SGP4 Mission Planner sky (10° elevation mask) at the session's position and midpoint time.
  - `trisat_web/src/components/LogAnalyzer.tsx`: added the **Session Story** summary cards (app start/duration, first GGA fix, first OSNMA-authenticated Galileo fix, observed constellations with Galileo first), **Constellations & Mission Planner Sky Comparison** (showing expected vs observed and missing/obstructed satellites with Az/El), and the **Galileo Per-Satellite OSNMA Status** table.
  - `trisat_web/src/components/Downloads.tsx`, `HardwareAndKeys.tsx`: removed direct public download buttons for the EUSPA XML files from the web UI and directed human visitors to the official GSC portal (`https://www.gsc-europa.eu/galileo/services/galileo-open-service-navigation-message-authentication-osnma/galileo-osnma-idd`), while keeping `/downloads/euspa/manifest.json` + XMLs on the server for in-app fetching (`EuspaKeyDownloader.swift`).
  - `trisat_web/src/components/Navbar.tsx`, `LandingHome.tsx`, `DocumentationHub.tsx`, `App.tsx`, `index.css`: simplified the top header (logo, **Docs & HW**, **Downloads**, **Dark/Light** toggle, `jreyes13.net`), fixed `trisat_logo.png` aspect ratio (`w-auto object-contain`), removed duplicate hero buttons, clearly labelled **Live Cockpit** and **Anti-Spoofing Lab** as simulated demos, and added `DocumentationHub` covering OSNMA cryptography, Galileo PVT solver, hardware compatibility, and links to all `docs/*.md` manuals on GitHub.
- **Verified:**
  - `cd trisat_web && npm run build` (`tsc && vite build`) passes cleanly (0 errors; `dist/downloads/euspa/` verified present).
  - Deployed `trisat_web/dist/` to `trisat.jreyes13.net` via `deploy-gemini` (without `--delete`, with `index.html.bak-20261211` backup).
  - Verified HTTP `200` on `/`, `/downloads/euspa/manifest.json`, `/downloads/euspa/OSNMA_PublicKey_20251210100000_newPKID_2.xml`, and `/downloads/trisat-latest.apk`.
- **Not verified:**
  - Live browser test on a real multi-constellation session log.
- **Follow-ups:**
  - Maintainer to commit/push local changes when ready (per `AGENTS.md` §3.6).


### 2026-12-09 (night) · Google Antigravity (Gemini) · Hardware & OSNMA Keys pages on trisat_web, trisat_sdr and docs
- **Changed:**
  - `trisat_web/src/components/HardwareAndKeys.tsx`, `Navbar.tsx`, `App.tsx`: added the **Hardware & Keys** tab (`hardware` in `ActiveTab`) covering macOS, Windows, GNU/Linux, Android (HAL + USB-C OTG + GPSTest links, `BITWISE_VERIFIED`), iPad M-series (`USBDriverKit` `.dext`), iPhone (no generic USB serial), **Septentrio mosaic-H** Dev Kit, **u-blox ZED-F9P** + ESP32/Arduino bridge, BLE bandwidth/pacing limitations (`1 frame / 1200 ms`, no `RAWX` over BLE), pending hardware (**Raspberry Pi 4 + Uputronics ZED-F9P HAT Rev 1.3**, **RTL-SDR Blog V4**, **ADALM-Pluto**, **HackRF One + PortaPack H2M**, and completing RF accessories), plus the public **Galileo OSNMA Keys & EUSPA** guide linked to the **Downloads** tab.
  - `trisat_sdr/ui/web_pages.py`, `trisat_sdr/ui/web_dashboard.py`: added `/hardware` and `/osnma-keys` routes with matching header navigation.
  - `docs/OSNMA_KEYS_GUIDE.md`, `docs/MULTIPLATFORM_USB_ARCHITECTURE.md`, `README.md`: documented public EUSPA OSNMA key files (`PublicKey` & `MerkleTree` XML) and updated the hardware roadmap.
- **Verified:**
  - Static code inspection of `HardwareAndKeys.tsx`, `Navbar.tsx`, `App.tsx`, `web_pages.py`, and `web_dashboard.py`.
- **Not verified:**
  - `cd trisat_web && npm run build` and `python -m unittest discover -s trisat_sdr/tests -v` were **not** run because `run_command` in this session is bound to a non-existent CWD (`/Users/jreyes13/Documents/GitHub/TRISAT`).
  - **Not deployed** to `trisat.jreyes13.net` yet for the same reason.
- **Follow-ups:**
  - Run `cd /Users/jreyes13/GitHub/TRISAT/trisat_web && npm run build` and deploy `dist/` via `deploy-gemini` (without `--delete`, per `docs/WEBSITE_GUIDE.md` §4).

### 2026-12-09 (evening) · Claude Code · iPad field test, weak-signal mode, website deploy — handover to Gemini for the web
- **Changed:**
  - `ios`: optional **30 dB-Hz weak-signal mode** for the Galileo-only authenticated position (`GalileoPvtSolver.weakSignalMinCnoDbHz`, `GnssViewModel.acceptWeakSignals` persisted in `UserDefaults` as `authPvtAcceptWeakSignals`, toggle in *Settings › OSNMA Trust Anchors*). Off by default (35 dB-Hz). The threshold appears on the position card, in NO FIX reasons and in the first-fix log line. Windows `Trisat.Core` still uses a fixed 35 dB-Hz.
  - `ios`: the Files app now shows *On My iPad › TRISAT* (Logs, EUSPA). Xcode silently drops `INFOPLIST_KEY_UIFileSharingEnabled`, so the key comes from the partial `trisat_ios/TRISAT/Info.plist` (`INFOPLIST_FILE`, merged with the generated plist).
  - `web`: rebuilt and **deployed** to trisat.jreyes13.net with `deploy-claude`. The EUSPA mirror `/downloads/euspa/` is live (all files 200 and byte-identical to the repo). The previous index is kept as `index.html.bak-20261209`. Nothing was deleted on the server.
  - `docs`: new `docs/WEBSITE_GUIDE.md` (site structure, EUSPA mirror, build, per-agent deploy, rollback, open items). `USB_DRIVERKIT_IPADOS.md` now has the field-test status, the paid-account requirement, the weak-signal mode and a troubleshooting table.
- **Verified:**
  - iPad Air M4 live, ZED-F9P on USB-C, antenna outdoors:
    - link stable for about 30 min (6.5 MB, 0 read errors);
    - DSM-KROOT verified 5.5 min after start (ECDSA P-256, PKID 2);
    - 48 TESLA keys, 386 tags and 17 ephemerides from 9 SVs authenticated.
  - iOS-device and macOS builds pass after every change.
  - Website endpoints return 200.
- **Not verified:**
  - **No live authenticated position yet**: the site was partly obstructed (Galileo E1 mostly 25–33 dB-Hz).
  - The 30 dB-Hz mode was installed but not run live.
  - The RTL-SDR with RTLBridge on the iPad.
  - No Android or Windows tests were run; those modules were not touched.
- **Findings / open items:**
  1. **E18:** all 59 failed tags of the session came from E18 (its own tags, ADKD 0 and 4), while every other satellite verified. E18 is most likely not in OSNMA service. TRISAT rejects it correctly but labels it "possible tampering", which also triggers web log-analyzer alerts. Proposal: classify repeated failures confined to one SV whose other data is consistent as "SV not in OSNMA service", without the tampering wording. Needs a decision across Windows, iOS and the web analyzer.
  2. **Website (Gemini):** see `docs/WEBSITE_GUIDE.md` §7: `release-info.json` missing (404), the Downloads page lacks the iPad USB-C path, and `portada/` is undecided. Deploy with the `deploy-gemini` alias, never `--delete`.
  3. The ESP32 bridge still cannot forward UBX-RXM-RAWX, so there is no authenticated position over BLE.
  4. iOS OSNMA badge colours (Windows `OsnmaBadgePalette`) are still pending.
  5. Next iPad field test: a clear sky, or the 30 dB-Hz mode; look for `[AUTH-PVT] FIRST authenticated Galileo fix` in the log.
- **Local commits not pushed:** the maintainer pushes.

### 2026-12-09 · Claude Code · First hardware run on the iPad Air M4 (ZED-F9P over USB-C)
- **Changed:**
  - Driver: the bulk OUT buffer is now created `kIOMemoryDirectionInOut`. With `kIOMemoryDirectionOut` the dext's mapping is read-only, so the `memcpy` in `WriteBytes` crashed (SIGBUS) on every UBX command, and the receiver link cycled every 4 s.
  - Driver: diagnostic fields (last read/write status, line-state status, endpoints, last user-client selector) in the former reserved bytes of the ring header; the app logs them as `[USB] driver: ...`.
  - App: `Settings.bundle` added, so iPadOS shows *Settings › Apps › TRISAT › Drivers* (the driver toggle was not listed anywhere without it).
  - App: Bluetooth no longer starts or scans on launch or on mode change on iOS; it starts only with *Scan BLE*, as on macOS. Mode 1 is labelled "Bluetooth/External".
- **Verified on hardware (iPad Air 11-inch M4):**
  - signing with the paid team;
  - the driver toggle and driver loading;
  - a stable driver PID;
  - receiver configuration accepted;
  - NMEA and UBX-RXM-RAWX received over USB-C;
  - macOS build still passes.
- **Not verified:**
  - an OSNMA-authenticated fix: the antenna was indoors with no Galileo C/N0;
  - the RTL-SDR with RTLBridge.

### 2026-12-09 · Claude Code · iPad M-series: ZED-F9P over USB-C (DriverKit) and RTL-SDR interference monitor
- **Changed:**
  - New DriverKit extension `trisat_ios/TRISATUbloxDriver/` (target `TRISATUbloxDriver`, embedded in `TRISAT.app/SystemExtensions`, iOS only via platform filter):
    - claims the CDC-ACM data interface of u-blox receivers (VID `0x1546`; ZED-F9P PID `0x01A9` personality plus a generic CDC-data personality that declines other vendors);
    - reads bulk IN into a 256 KiB ring shared read-only with the app; writes UBX commands to bulk OUT through `IOUserClient`;
    - uses development entitlements (`transport.usb` with `idVendor "*"`, `allow-any-userclient-access`); the app has `communicates-with-drivers` (`TRISAT/TRISAT-iOS.entitlements`, iphoneos only).
  - New `IpadUsbGnssManager.swift` (IOKit via `TRISAT-Bridging-Header.h`, `-framework IOKit` on iphoneos): polls the ring, frames NMEA/UBX, enables SFRBX + RAWX on connection, and feeds Mode 1 like the macOS serial port (`MainTabView`, Settings card with Galileo-only / multi-GNSS buttons).
  - `SerialStreamFramer` moved out of `MacSerialPortManager.swift` into the shared `SerialStreamFramer.swift`, with `UbxMessages` (frame builder, MON-VER summary, SFRBX/RAWX enable commands).
  - New `RtlSdrInterferenceMonitor.swift` + `RfInterferenceViews.swift`:
    - rtl_tcp client (RTLBridge on the iPad, or any `rtl_tcp` server);
    - tunes to 1575.42 MHz with fixed gain and AGC off;
    - learns a 20 s baseline, then reports wideband power rise, narrowband peak-to-median excess and ADC clipping (heuristic ELEVATED / INTERFERENCE thresholds);
    - shows a card in Threat Analysis, raises the jamming card, writes `[RF]` SYS lines to the session log.
  - `docs/USB_DRIVERKIT_IPADOS.md` rewritten as the iPad setup guide (hardware, signing, first-run driver approval, convergence steps, RF monitor); `CLAUDE.md` / `README.md` updated.
- **Verified:**
  - `xcodebuild` of the `TRISAT` scheme for iOS device (dext embedded), iOS Simulator and macOS: no compiler warnings.
  - Replay harness (Swift files compiled outside Xcode):
    - the real `zedf9p_e1b_sfrbx_live.csv` with the EUSPA keys gives authenticated ephemerides for E03/E05/E13/E23/E27;
    - synthetic pseudoranges for the capture site, encoded as a real UBX-RXM-RAWX frame and decoded with `UbxFrameDecoder` / `UbxRawxParser`, give a Galileo-only authenticated fix with 0.000 m error (4 SVs, E1+E5b iono-free).
  - RF monitor against a simulated rtl_tcp server:
    - sends the expected rtl_tcp commands;
    - CW tone detected as +20 dB narrowband;
    - an +8 dB wideband noise step measured as +8.2 dB;
    - checked in the iPad Pro 11-inch simulator, where the card, the jamming card and the `[RF]` log lines all appeared.
- **Not verified:**
  - nothing on a physical iPad: driver matching, first-run approval, `SET_CONTROL_LINE_STATE`, throughput, signing of the dext App ID;
  - no live sky test of OSNMA convergence through USB;
  - RTLBridge interoperability (only a simulated rtl_tcp server).
- **Follow-ups:**
  - First hardware run on the iPad Air M4: check `Settings › General › Drivers`, the USB card counters and the `FIRST authenticated Galileo fix` log line.
  - ESP32 bridge still cannot forward UBX-RXM-RAWX.
  - iOS OSNMA badge colours (Windows `OsnmaBadgePalette`) are still pending.
  - Upload of `trisat_web/dist` is still pending.

### 2026-12-08 · Claude Code · iPad port of the Windows OSNMA / authenticated-position session work
- **Changed:**
  - `trisat_ios/TRISAT/GnssTelemetryBridge.swift` + `GalileoAuthenticatedPvt.swift` (`UbxFrameDecoder`, `UbxGalileoSfrbx`): UDP datagrams `RAW:<UBX frame>` from `f9p_bridge.py` were silently dropped on iOS/iPadOS. They are now checksum-checked and decoded in UDP mode: UBX-RXM-SFRBX (Galileo E1-B / E5b-I) goes to live OSNMA, UBX-RXM-RAWX to the OSNMA-authenticated position.
  - `trisat_hw/zed_f9p/f9p_bridge.py`: also enables UBX-RXM-RAWX on USB, so the iPad (and Mac) get pseudoranges over Wi-Fi; test updated.
  - New `trisat_ios/TRISAT/SessionLogWriter.swift`: per-session log in the Windows `SessionLogWriter.cs` format (`RX`, `INAV`, `RAWX`, `OSNMA`, `OSNMA-STATUS`, `AUTH-PVT`, `SYS`; same status names as `ThreatAnalyzer`), so the web Log Analyzer reads iPad sessions. Files go to `Documents/Logs` (iOS/iPadOS, visible in the Files app: `UIFileSharingEnabled` + `LSSupportsOpeningDocumentsInPlace` added to the generated Info.plist) or `Documents/TRISAT/Logs` (macOS).
  - `GnssViewModel.swift`: writes the log; live OSNMA now uses the page arrival time (`msg.timestamp`) instead of `Date()`.
- **Verified:**
  - The Swift `OsnmaLiveVerifier` (compiled with `swiftc` outside Xcode) replayed `zedf9p_e1b_sfrbx_live.csv` with the EUSPA fixtures: KROOT verified, 8 TESLA keys, 23 tags authenticated / 0 failed, ephemerides of E03, E05, E13, E23, E27 authenticated, the same as the Windows tests; without keys it stays unverified.
  - `xcodebuild` of `trisat_ios` for the iOS Simulator and macOS: no compiler warnings.
  - iPad Pro 11-inch simulator: in UDP mode, 60 `RAW:` SFRBX frames sent to `:9090` appear as `[INAV] ... CRC OK` lines plus `OSNMA-STATUS` transitions in the session log.
  - `python3 -m unittest discover -s trisat_hw/zed_f9p/tests` passes.
- **Not verified:** a live ZED-F9P over Wi-Fi to a real iPad; a RAWX epoch end to end on iOS (no RAWX capture fixture); `trisat_mac` (not touched).
- **Follow-ups:**
  - The ESP32 bridge cannot forward UBX-RXM-RAWX, so there is no authenticated position over BLE / the ESP32 Wi-Fi AP.
  - The OSNMA badge on iOS does not yet use the Windows colour palette (`OsnmaBadgePalette`).

### 2026-12-08 · Claude Code · Web downloads, session log analyzer, iOS EUSPA download button
- **Changed:**
  - `trisat_web`:
    - The Downloads tab now offers the Android APK, a portable self-contained Windows x64 ZIP and a mirror of the EUSPA OSNMA XML files (`public/downloads/euspa/`, with `manifest.json`).
    - Sizes and SHA-256 of the binaries come from `public/downloads/release-info.json`. `trisat_web/scripts/stage-downloads.ps1` builds the APK and the Windows ZIP, copies them and writes that file. Binaries and `release-info.json` are gitignored; the EUSPA XMLs are tracked.
    - Without `release-info.json` the page falls back to the old `TRISAT-v2.5-debug.apk` and its known hash.
    - New Log Analyzer tab (`LogAnalyzer.tsx`, `logAnalysis.ts`). It reads a Windows/Linux session log in the browser (streamed, never uploaded) and shows:
      - a verdict;
      - a timeline: first sentence, first E1-B page, KROOT, first TESLA key, first tag, first ephemeris, first authenticated fix;
      - OSNMA event counts and authenticated SVs;
      - I/NAV and receiver statistics;
      - AUTH-PVT spread and offset statistics;
      - OSNMA-STATUS changes and alerts.
  - iOS:
    - New `EuspaKeyDownloader.swift` and a "Download from trisat.jreyes13.net" button in the trust-anchor card.
    - Downloaded files are accepted only if the key verifies as a Merkle leaf and the root equals the pinned root `832E15ED…F04E`.
    - Fixed mojibake (`Â·`, `â€¦`) in `EuspaTrustAnchors.swift` strings.
  - Android `versionCode` 4 / `versionName` 2.5.1. Windows footer and about text say v2.5.
- **Verified:**
  - `npm run build` passes.
  - The log parser was run in Node on a synthetic log covering every category.
  - `dotnet test trisat_win/TrisatWin.sln`: 42 pass.
  - The Windows self-contained publish and ZIP were built (73.3 MB).
  - The pinned root matches the root in the EUSPA Merkle XML.
- **Not verified:**
  - Android build: Gradle needs the SDK licences accepted for `build-tools;36.0.0` and `platforms;android-37.0`, which only the maintainer may do, so no new APK was built and the Android tests did not run.
  - No Swift compiler: the iOS button has not been compiled.
  - The analyzer has not been run on a real multi-hour log.
  - Nothing has been uploaded to the server.
- **Follow-ups:**
  - Accept the SDK licences, run `stage-downloads.ps1`, `npm run build`, then upload `dist/`.
  - An Inno Setup installer instead of the ZIP (Inno Setup is not installed).
  - The iOS app does not write a session log, so the analyzer only covers Windows/Linux logs.
  - When EUSPA renews the Merkle tree, update `pinnedMerkleRootHex` and the mirror files together.

### 2026-12-08 · Claude Code · iOS/macOS: live OSNMA verification and authenticated position in Swift
- **Changed:**
  - New `trisat_ios/TRISAT/OsnmaLiveVerifier.swift`: port of the Windows `OsnmaLiveVerifier` (page timing from in-band time words, subframe assembly, DSM-KROOT ECDSA P-256 + P_DK with CryptoKit, TESLA chain, ADKD=0/4 tags, events, authenticated ephemerides).
  - New `EuspaTrustAnchors.swift`: EUSPA Merkle/Public Key XML loader (Merkle leaf check, PEM/SEC1/DER keys), copies kept in Application Support and reloaded at start.
  - New `GalileoAuthenticatedPvt.swift`: RAWX parser, I/NAV ephemeris decoder, `GalileoPvtSolver` and `Geodesy` ports.
  - New `OsnmaLiveViews.swift`: Settings card to pick the XML files, Dashboard authenticated-position card, Threat Analysis live event card. The OSNMA threat card shows "AUTHENTICATED (LIVE)" or "OSNMA TAG FAILURE" from the on-device verifier.
  - `GnssViewModel` feeds E1-B pages to the verifier and RAWX epochs to the solver; GGA gives the receiver reference (ellipsoidal height).
  - `MacSerialPortManager` enables and decodes UBX-RXM-RAWX. UDP clients get RAWX as `$PTRSRAWX,<hex>` from the Windows relay.
  - Windows: `UbxRawxParser.BuildGalileoRelaySentence` and the relay of `$PTRSRAWX` when "Relay COM Stream to Wi-Fi UDP :9090" is ticked.
- **Verified:** `dotnet test trisat_win/TrisatWin.sln`: 42 Core tests pass (2 new RAWX relay tests).
- **Not verified:** no Swift compiler on the Windows machine; the Swift code has not been compiled or run. Needs an Xcode build, then a live run on Mac USB and over the Windows relay, comparing against the Windows session log.
- **Follow-ups:**
  - Swift unit tests replaying the capture in `OsnmaLiveCaptureTests.cs` (same vectors).
  - ESP32 cannot forward RAWX (256-byte UBX buffer); the authenticated position over the ESP32 AP needs a firmware change.
  - `trisat_mac/` is a separate copy of the sources and did not get these changes.

### 2026-12-08 · Claude Code · iOS/iPadOS: build guide and Wi-Fi I/NAV fixes
- **Changed:**
  - New `docs/IPAD_IPHONE_GUIDE.md`: Xcode build and install on iPad/iPhone, Wi-Fi sources (ESP32 AP, Windows relay, `f9p_bridge.py`), when internet is needed, direct USB on Mac, and the DriverKit route for M-series iPads.
  - `esp32_hybrid_bridge.ino`: the `$GALINAV` word type is now read from bits 29..24 of SFRBX word 0 (it read bits 7..2), and only E1 pages (sigId 0/1) are forwarded, because the sentence has no band field and E5b pages were labelled E1-B.
  - iOS `GnssViewModel.handleInavMessage`: when a page passes CRC, its parsed word type replaces the one written in the sentence (`GalileoINavMessage.submessageId` is now `var`).
  - iOS UDP status text no longer says it listens on 127.0.0.1 only.
- **Verified:** nothing on Apple hardware or an ESP32; these were edited on Windows. No .NET code changed.
- **Not verified:** Xcode build, firmware compile and flash, a live Wi-Fi run on iPhone.
- **Follow-ups:**
  - Port `OsnmaLiveVerifier` and `GalileoPvtSolver` to Swift (CryptoKit P-256 + HMAC-SHA256) so iOS can authenticate.
  - `f9p_bridge.py` sends UBX as binary `RAW:` datagrams that iOS does not decode; it could also emit `$GALINAV` lines.
  - DriverKit extension for M-series iPads is still only documented.

### 2026-12-08 · Claude Code · Windows: Galileo position from OSNMA-authenticated navigation data
- **Changed:**
  - `UbxRawxParser` (new) decodes UBX-RXM-RAWX, and the ZED-F9P init sequence now enables it.
  - `GalileoEphemerisDecoder` (new) decodes I/NAV words 1..5: ephemeris, clock, BGD and health.
  - `OsnmaLiveVerifier` keeps, per SV, the ephemeris decoded from exactly the words an authenticated ADKD=0 tag covered (`GetAuthenticatedEphemerides()`, event `EphemerisAuthenticated`).
  - `GalileoPvtSolver` (new) computes a Galileo-only weighted least-squares fix from those ephemerides only:
    - E1+E5b iono-free combination with at least 4 dual-frequency SVs, otherwise E1 with BGD and no iono model;
    - troposphere model and Sagnac correction;
    - C/N0 ≥ 35 dB-Hz and receiver pseudorange sigma ≤ 2 m;
    - chi-square fault detection and exclusion when 2 or more SVs are redundant.
  - New model `GnssPvtModels.cs`. `GnssPosition` now carries the GGA geoid separation.
  - Dashboard: new "OSNMA-authenticated position (Galileo)" panel, green when consistent and amber when the residual check fails. The session log gets `[RAWX]` (raw frames) and `[AUTH-PVT]` lines (first fix, every fix, no-fix reasons).
  - UI and logs state that OSNMA authenticates the navigation data, not the pseudoranges.
- **Verified:**
  - 40 Core tests pass, including:
    - plausible authenticated ephemerides from the real capture;
    - a synthetic-range test that recovers a known position exactly;
    - unauthenticated or weak SVs are never used.
  - Linux: 9 tests pass.
  - Live on `COM3`: the first authenticated fix came 1 s after the KROOT, 216 s after connecting. Replaying the session log through the verifier and solver gives a median of 9 m (max 18 m) horizontal against the receiver's own SBAS fix, using 4 SVs.
  - Before the C/N0 and sigma filters, weak reflected SVs (E04, E21 at 27-30 dB-Hz) biased the fix by 50-120 m.
- **Not verified:**
  - Only 4-5 authenticated SVs were in view on an obstructed terrace (average C/N0 about 20 dB-Hz), so fault exclusion has not been exercised with real redundancy.
  - No open-sky accuracy figure yet.
- **Follow-ups:**
  - Use GPS/other constellations only as an unauthenticated cross-check, never in the authenticated fix.
  - Linux has no RAWX/PVT wiring.
  - ADKD=4 (GST-UTC/GGTO) is not used.

### 2026-12-08 · Claude Code · Windows: per-session log file and OSNMA status colours
- **Changed:**
  - New `trisat_win/Trisat.Core/Services/SessionLogWriter.cs`. Every TRISAT run writes `Documents\TRISAT\Logs\YYYYMMDD_HHMMSS_TRISAT.log`: the file name uses local start time, and each line is `UTC timestamp [CATEGORY] message`. Categories:
    - `RX`: every received line, even while the terminal view is paused.
    - `INAV`: every I/NAV page with its full hex payload (`INAV-SIMULATED` for simulated pages).
    - `OSNMA`: verifier events.
    - `OSNMA-STATUS`: each change of the OSNMA status, with details.
    - `SYS`: system log lines.
  - `OsnmaLiveVerifier` queues `OsnmaLiveEvent`s, collected with `DrainEvents()` (bounded at 10 000). The events are:
    - DSM-KROOT verified or rejected; a rejection is logged once per distinct message;
    - TESLA key verified or rejected;
    - each tag: authenticated, failed, inconclusive, or HMAC-consistent/inconsistent without a verified KROOT (explicitly labelled NOT authenticated).

    Each event names the SV, ADKD, tag index and subframe GST. New types `OsnmaLiveEventKind` and `OsnmaLiveEvent` are in `OsnmaModels.cs`.
  - The OSNMA badge and the status-bar text are now coloured by state (`Trisat.Win/ViewModels/OsnmaBadgePalette.cs`):
    - green: authenticated;
    - blue: bitwise only;
    - amber: unverified;
    - red: tamper or simulated tamper;
    - grey: no data.
- **Verified:**
  - `dotnet test trisat_win/TrisatWin.sln`: 36 passed. The real-capture test checks that event counts match the summary counters. `dotnet test trisat_linux/TrisatLinux.sln`: 9 passed.
  - Live run on `COM3`: the EUSPA keys auto-loaded at startup, which also confirms the previous entry. KROOT `0A2DFD4F…` was verified at 08:29 UTC. The status changed to AUTHENTICATED (LIVE), logged with SVs E19, E23, E28 and E31. The badge showed green.
  - The log grew by about 1 MB per 4 minutes.
- **Not verified:** the UTF-8 BOM change in `SessionLogWriter` was made after the live run (tests pass).
- **Follow-ups:**
  - Logs are not rotated or deleted (about 14 MB/hour), and `Documents` is OneDrive-synced on the maintainer's PC.
  - The Linux app has neither the session log nor the badge colours.
  - The per-page "CRC OK · UNVERIFIED" badge is unchanged. Pages are not individually authenticated; tags authenticate data of the following subframe.

### 2026-12-08 · Claude Code · Windows: first live OSNMA authentication; remember EUSPA key files
- **Changed:**
  - New `trisat_win/Trisat.Core/Services/EuspaKeyPathStore.cs`. It saves the MerkleTree/PublicKey XML paths of the last successful load to `%LOCALAPPDATA%\TRISAT\euspa_keys.json`. Only the paths are stored: the key material is always re-read and re-verified from the local XML files.
  - `trisat_win/Trisat.Win/ViewModels/MainViewModel.cs` saves the paths after a successful "Load EUSPA XML Keys". It reloads them at startup when the files still exist; if they don't, it logs a message. Tests are in `EuspaKeyPathStoreTests.cs`.
- **Verified:**
  - **First live authenticated OSNMA on Windows.** Setup: ZED-F9P on `COM3` outdoors, real EUSPA PKID 2 key. Result: `AUTHENTICATED (LIVE)` with 65 tags and 19 TESLA keys verified and 0 failures. SVs E10, E11, E19, E21, E23, E27 and E28 were authenticated; NMA status was OPERATIONAL. Before the keys were loaded, 141/141 tags were HMAC-consistent (unauthenticated).
  - `dotnet test trisat_win/TrisatWin.sln`: 34 passed. `dotnet test trisat_linux/TrisatLinux.sln`: 9 passed. `Trisat.Win` builds with 0 warnings.
- **Not verified:** the startup auto-load has not been tested in the running app yet (the app was running an older build).
- **Follow-ups:**
  - The threat score showed 85% "CRITICAL THREAT" only because the jamming C/N0 average includes satellites at 0 dB-Hz.
  - The serial port still opens at 19200 baud.
  - The Linux app has no equivalent of the startup auto-load.

### 2026-12-07 · Claude Code · Windows: live OSNMA tag verification, EUSPA Merkle loader fix, console auto-scroll, icon
- **Changed:**
  - `trisat_win/Trisat.Win/Controls/AutoScrollBehavior.cs` (new): the NMEA and SDR console lists follow the latest line and stop following only on real user input (wheel, click, keys, thumb drag).
  - `trisat_win/Trisat.Win/Assets/trisat.ico`: the PNG-compressed entries crashed WPF at startup (`XamlParseException`, image unrecognized); re-encoded as 32bpp BMP/DIB entries.
  - `trisat_win/Trisat.Core/Engines/OsnmaLiveVerifier.cs`: tags could never verify on live signals. Pages are now placed in GST from in-band time words (TOW = page start + 1 s) plus the arrival time, not the PC clock. DSM-KROOT is DSM_ID 0..11 (12..15 is DSM-PKR). The full MACK is parsed (Tag0, MACSEQ, Tag&Info, key at its real offset). Each TESLA key is checked at its own subframe GST. ADKD 0 and 4 tags of subframe S are verified with the key of S+30. Stale-data mismatches count as inconclusive, not as tamper. Without a verified KROOT the verifier reports HMAC consistency only, never authentication. `OsnmaLiveSummary` has new counters. The Windows `MainViewModel` passes the arrival timestamp to the verifier.
  - `trisat_win/Trisat.Core/Parsers/EuspaOsnmaXmlLoader.cs`: the Merkle XML node is `j` = level and `i` = index (the loader had them swapped and picked a wrong root). The root level comes from `<N>`. The public key is checked as a leaf of the tree, and loading fails with `FormatException` if it is not one. If no public key file is given, the loader uses the key embedded in the Merkle file.
  - Tests: `Fixtures/zedf9p_e1b_sfrbx_live.csv` (270 s live ZED-F9P E1-B capture) and the public EUSPA files `OSNMA_PublicKey/MerkleTree_20251210100000_newPKID_2.xml`. They cover:
    - the unauthenticated, test-signed and tampered cases;
    - the real Merkle leaf check;
    - the real EUSPA PKID 2 key verifying the broadcast DSM-KROOT and authenticating 23 tags with 0 failures.
- **Verified:**
  - `dotnet test trisat_win/TrisatWin.sln`: 31 passed.
  - `dotnet test trisat_linux/TrisatLinux.sln`: 9 Linux tests passed.
  - The app ran on Windows against the ZED-F9P on `COM3`, with the console auto-scroll working.
  - The OSNMA path was verified on the recorded capture with the real EUSPA key.
- **Not verified:** no authenticated fix in the running app yet. The antenna was indoors and no I/NAV pages arrived; the maintainer will test outdoors.
- **Follow-ups:**
  - GDOP mixes the receiver DOP with a value computed from filtered satellites (maintainer deferred the fix).
  - The "USB Serial Device" port opens at 19200 baud.
  - SNTP is not synced at startup: with the PC clock about 7.7 s fast, the app raised a false TIME-SPOOFING alert until the user pressed "Sync SNTP".
  - ADKD 12, MACSEQ checks and DSM-PKR are not implemented.
  - The Linux `MainViewModel` does not yet pass the arrival timestamp or use the resolved page GST, so it falls back to the PC clock.

### 2026-12-07 · Antigravity · Windows/Linux Galileo SFRBX sigId filter, double-ingestion fix & ubxfwupdate docs

- **Changed:**
  - `trisat_win/Trisat.Core/Parsers/UbxF9pStream.cs`: `TryDecodeGalileoSfrbx` now filters Galileo `sigId` (`payload[2]`) and requires `numWords == 8` — accepting E1-C/M8-reserved (`0`), E1-B (`1`) as `GAL_E1`, and E5b-I (`5`) as `GAL_E5B` while rejecting E5a F/NAV (`3`/`4`), E5b-Q (`6`), etc. OSNMA bits are extracted only on E1-B (never on E5b-I), and E5b-I relay sentences emit `$GALE5,GAL_E5B,...` instead of `$GALINAV`. Added `FormatSfrbxTerminalLine(GalileoINavMessage)` for non-`$` diagnostic terminal output.
  - `trisat_win/Trisat.Win/Services/WindowsSerialService.cs` and `trisat_linux/Trisat.Linux/Services/LinuxSerialService.cs`: emit `FormatSfrbxTerminalLine` on `NmeaLineReceived` instead of `$GALINAV` so live USB SFRBX pages are no longer double-ingested via `NmeaParser.TryParseNavigationSentence` (UDP `:9090` relay still forwards the NMEA sentence).
  - `trisat_win/Trisat.Win/ViewModels/MainViewModel.cs` and `trisat_linux/Trisat.Linux/ViewModels/MainViewModel.cs`: `AddInavMessage` only feeds `GAL_E1` pages into `_liveOsnma`, `_assistStore`, and `_assistClient` (E5b/E6 pages stay in `InavMessages` only).
  - `trisat_win/Trisat.Core.Tests/UbxF9pStreamTests.cs`: added `TryDecodeGalileoSfrbx_SigIdFiltering_KeepsOsnmaStrictlyOnE1B`.
  - `docs/USER_MANUAL.md` §4: documented the verified Windows `ubxfwupdate.exe` CLI fallback (`\\.\COMx`, `-a 1 -t 0`, `--usb-alt 0`) for u-center GUI Safeboot `ERROR: Version is null` and `WriteFile err=22` issues.
- **Verified:** `dotnet test trisat_linux/TrisatLinux.sln` (26 `Trisat.Core.Tests` + 9 `Trisat.Linux.Tests` passed), `dotnet test trisat_win/TrisatWin.sln -p:EnableWindowsTargeting=true` (26 passed), and `dotnet build trisat_win/Trisat.Win/Trisat.Win.csproj -p:EnableWindowsTargeting=true` (0 warnings, 0 errors).
- **Not verified:** runtime execution of `trisat_win` on Windows 10/11 against the live ZED-F9P on `COM3` (this agent runs in a remote Linux VM without access to local Windows COM ports).
- **Follow-ups:** maintainer to pull/commit changes and launch `trisat_win` locally on Windows against `COM3`.

### 2026-12-07 · Claude Code · trisat_mac build warnings

- **Changed:** same fixes as in `trisat_ios`: `GnssViewModel.init` creates its defaults inside the main-actor initializer; 10 `onChange(of:perform:)` calls (including `SdrSbfToolsView`) moved to the iOS 17 / macOS 14 form; `MiniMapView` uses `Map(position:)` + `Marker` and follows longitude too; 4 redundant `_ =` removed in `MacSerialPortManager`. The app icon set now matches `trisat_ios` (one 1024 px iOS icon, generated Mac sizes; the invalid `"platform": "macos"` entry and the unused `AppIcon.png` / `TRISAT_logo_ios.jpg` removed). `trisat_mac` has no random-payload BLE bug.
- **Verified:** clean builds for macOS (arm64) and the iOS Simulator with zero compiler and asset-catalog warnings (46 before).
- **Not verified:** the macOS app was not run after the change.

### 2026-12-07 · Claude Code · trisat_ios build warnings

- **Changed:** `BluetoothManager.parseInavJson` used 30 random bytes instead of the received `hex` payload and passed them on as a real (not simulated) I/NAV page; it now decodes the payload with `GalileoINavMessage.decodeHexPayload` and drops invalid frames. `GnssViewModel.init` creates its default repository and BLE manager inside the main-actor initializer (default arguments ran outside it; a Swift 6 error). `onChange(of:perform:)` moved to the iOS 17 / macOS 14 form; `MiniMapView` uses `Map(position:)` + `Marker` and now follows longitude changes too. App icon set: Mac sizes generated from `AppIcon1024.png` with `sips`, the invalid `"platform": "macos"` entry and the unused `AppIcon.png` / `TRISAT_logo_ios.jpg` removed. Two redundant `_ =` removed in `MacSerialPortManager`.
- **Verified:** clean builds for macOS (arm64) and the iOS Simulator with zero compiler and asset-catalog warnings; the dashboard map checked in the iPhone Duo simulator.
- **Not verified:** BLE JSON I/NAV path with a real ESP32/SDR stream.
- **Follow-ups:** `trisat_mac` was not reviewed for warnings; its `project.pbxproj` has an uncommitted Xcode settings update from the maintainer.

### 2026-12-03 · Claude Code · trisat_ios macOS readability and adaptive dashboard

- **Changed:** `ContentView.swift` adds a `Font` extension (`tCaption2`, `tCaption`, `tSubheadline`, `tHeadline`…, `scaled(size:)`, `styled(_:design:)`). On macOS the sizes are close to the Windows/Linux apps (caption2 12 pt, caption 13, subheadline 14, body 15, headline 16; fixed sizes × 1.25); iOS/iPadOS sizes are unchanged. Every `.font(...)` in the view files now uses these helpers. `DashboardView` measures the window: two columns from 760 pt wide, and the columns take the window height (minimum 640 pt, then the page scrolls), with the skyplot and the map filling the free height like the Windows star-sized grid. `SkyPlotView.height` and `MiniMapView.mapHeight` accept nil to fill; skyplot markers scale with the font.
- **Docs:** `USER_MANUAL.md` gives a step-by-step ZED-F9P firmware update procedure (u-center on Windows or a Windows VM with USB passthrough).
- **Verified:** macOS and iOS Simulator builds succeed; the macOS app was run at 1800×1130 and the Dashboard, Signal Proc. and Settings tabs checked by screenshot.
- **Not verified:** small windows (below 760 pt wide), iPad layout at runtime, Threat Analysis tab.
- **Follow-ups:** `trisat_mac` still uses the small fonts.

<!--
Template (newest first):

### YYYY-MM-DD · <agent> · <short title>
- **Changed:** files / behaviour
- **Verified:** tests or checks that ran and passed
- **Not verified:** what could not be run, and why
- **Follow-ups:** open items for the next agent or the maintainer
-->

### 2026-12-03 · Claude Code · trisat_ios macOS: Bluetooth only after "Scan BLE"
- **Changed (maintainer request):** on macOS nothing Bluetooth runs until the user presses **Scan BLE** in Settings.
  - `BluetoothManager.swift`: `CBCentralManager` and the EAAccessory observers are created lazily in `activateBluetooth()` (called by `startScanning`); `centralManager` is optional; `centralManagerDidUpdateState` scans only if a scan was requested. iOS keeps the old behaviour (activates and scans at launch).
  - `MacSerialPortManager.swift`: paired IOBluetooth devices are listed only when `includeBluetoothPorts` is true (set by Scan BLE); auto-connect only opens `usbmodem` / `usbserial` paths, never `/dev/cu.<Bluetooth SPP>` nodes.
  - `SettingsView.swift`: switching to mode 1 no longer starts a BLE scan on macOS; Scan BLE also enables Bluetooth ports in the USB/serial picker.
- **Verified:** `xcodebuild` for macOS and the iOS Simulator succeeds.
- **Not verified:** not run; no runtime check that macOS shows no Bluetooth prompt at launch.
- **Follow-ups:** `trisat_mac` (separate project) still lists paired Bluetooth devices on every port refresh.

### 2026-12-03 · Claude Code · trisat_ios macOS serial: framer hang fix, firmware and Galileo counters
- **Changed:** `trisat_ios/TRISAT/MacSerialPortManager.swift`: the inline read loop could spin forever on the serial queue when the buffer started with `0xB5` not followed by `0x62`, or when a read ended on a lone `0xB5` (step 4 found the next start at index 0 and removed nothing). Replaced by `SerialStreamFramer` (copied from `trisat_mac`, same file). Checksum-failing UBX no longer swallows the bytes after it. `UBX-MON-VER` is polled on connect; `receiverFirmware` and Galileo E1 page / CRC OK / OSNMA counters are published and shown in `SettingsView` under the connected port.
- **Verified:** `xcodebuild` for macOS and the iOS Simulator succeeds; the framer is the one tested standalone earlier.
- **Not verified:** not run with the receiver attached.
- **Follow-ups:** `trisat_ios/TRISAT/SettingsView.swift` `onAppear` replaces `macSerialManager.onLineReceived` set in `MainTabView` with a handler that has no `selectedMode` guard (invariant 1) once Settings is opened.

### 2026-12-03 · Claude Code · trisat_mac direct USB SFRBX decoding; read-only receiver inspector
- **Changed:**
  - `trisat_mac/TRISAT/MacSerialPortManager.swift`: the serial reader decoded every 512-byte chunk as ASCII and passed the whole chunk as one "line", so binary UBX data dropped or garbled NMEA and SFRBX was never decoded. New `SerialStreamFramer` (same file, the project has no synchronized groups) emits one NMEA/log line per call and checksum-valid UBX messages. Galileo E1 SFRBX pages (`sigId` 0/1) go to `onInavFrameReceived`; the UI gets a non-parsable `[UBX-RXM-SFRBX] …` line. `UBX-MON-VER` is polled on `usbmodem` ports; firmware and page counters are published. RFCOMM data goes through the same framer.
  - `trisat_mac/TRISAT/SettingsView.swift`: wires `onInavFrameReceived` to `GnssViewModel.handleInavMessage` only when `selectedMode == 1`; shows firmware and Galileo page / CRC OK / OSNMA counters.
  - New `trisat_hw/zed_f9p/f9p_info.py` (+ `tests/test_f9p_info.py`): read-only inspector (MON-VER, CFG-VALGET of signal/SFRBX keys, GSV sky summary, SFRBX CRC/OSNMA). `docs/USER_MANUAL.md` §4 documents it and the firmware-update situation on macOS.
- **Verified:** Python tests (18) pass; `trisat_mac` builds; `SerialStreamFramer` checked with a standalone swiftc test at every split point. `f9p_info.py` ran against the maintainer's receiver: ZED-F9P, FWVER=HPG 1.13, PROTVER=27.12, Galileo E1/E5b and SFRBX-on-USB enabled; indoors, no Galileo in view, so no pages yet.
- **Not verified:** `trisat_mac` not run with the receiver attached; no Galileo page decoded live yet.
- **Follow-ups:** in `trisat_mac`, BLE `onInavFrameReceived` is never assigned (BLE pages only arrive through `$GALINAV` text); `onLineReceived` still does not check `selectedMode` (invariant 1).

### 2026-12-03 · Claude Code · Android USB Host receiver; SFRBX odd half-page fix on all platforms
- **Changed:**
  - **SFRBX layout bug (all platforms):** every `parseUbxSfrbx228` / `TryParseUbxSfrbxPayload` read the odd half-page at bit 114; u-blox puts it at bit 128 (word 4), as RTKLIB `decode_enav` does. With a real receiver every page would fail CRC and OSNMA bits would come from the wrong place. Fixed in `trisat_android` (`AssistedOsnmaClient.kt`, `GalileoINavBitParser`), `trisat_ios/TRISAT/OsnmaEngine.swift`, `trisat_mac/TRISAT/OsnmaEngine.swift`, `trisat_win/Trisat.Core/Parsers/GalileoINavParser.cs` (parser and `BuildUbxSfrbxPayloadWords`). C# fallback word type now reads bits 29..24 (`UbxF9pStream.cs`), test updated. Rule added to `AGENTS.md` §1.7.
  - **Android USB Host:** new `trisat_android/.../data/gnss/usb/` (`UsbGnssReceiver`, `UbxNmeaFramer`, `UbxProtocol` + `SfrbxDecoder`, `NmeaGnssParser`). Mode `EXTERNAL_HARDWARE` is now "External Receiver (USB)" (it previously did nothing on Android). SFRBX E1 pages are repacked to the 29-byte layout and go through the shared `ingestGalileoInavPage` (refactored out of the `GnssNavigationMessage` callback). Manifest: optional `usb.host` feature, `USB_DEVICE_ATTACHED` filter (`res/xml/usb_gnss_device_filter.xml`, VID 5446), `MainActivity` is `singleTop`. Settings shows a USB receiver card.
  - Docs: `docs/USER_MANUAL.md` §5 (USB receiver how-to), `docs/MULTIPLATFORM_USB_ARCHITECTURE.md` §3 (implemented + SFRBX layout), `CLAUDE.md` Android rows (factual update only).
- **Verified:** Android `testDebugUnitTest` 31 tests pass (12 new in `UsbGnssTest`) and `assembleDebug`; `xcodebuild` of `trisat_ios` (macOS) and `trisat_mac` succeed.
- **Not verified:** no on-device USB test yet (Pixel + ZED-F9P); .NET tests not run (no `dotnet`); the bit-128 layout is confirmed against RTKLIB source, not yet against a live receiver.
- **Follow-ups:** FTDI/CH340/CP210x support for SXblue on Android (e.g. `usb-serial-for-android`); ESP32 firmware still extracts the word type from bits 2..7; Linux/Windows `SerialService` do not filter Galileo `sigId` (E5b pages may reach the OSNMA path).

### 2026-12-03 · Claude Code · Review of Antigravity USB changes; bridge, reset and SFRBX fixes
- **Changed:**
  - `CLAUDE.md`: restored the `@AGENTS.md` import (it had been dropped when the file was rewritten) and noted that the ESP32 1200 ms BLE pacing forwards only about 1 in 5 I/NAV pages. `AGENTS.md`: `.agent/plan.md` is tracked, not git-ignored; new rule 7 (entry files must keep pointing to `AGENTS.md`).
  - `trisat_hw/zed_f9p/f9p_bridge.py`: `main(argv=None)` so the existing test no longer fails on unittest's argv; port detection no longer matches "gnss" descriptions or `/dev/ttyUSB*` (e.g. an FTDI SXblue), because the bridge writes UBX configuration to the port; unidentified CDC-ACM fallbacks print a warning.
  - `trisat_hw/zed_f9p/f9p_factory_reset.py`: without `--port` it only accepts a device with u-blox USB VID `0x1546` and exits otherwise (it used to guess `/dev/cu.usbmodem*` or a hard-coded `/dev/cu.usbmodem2101` and then erase BBR/Flash).
  - New `trisat_hw/zed_f9p/tests/test_port_detection.py` (7 tests); `test_f9p_stream.py` calls `main([])`.
  - `trisat_ios/TRISAT/MacSerialPortManager.swift` (UBX-RXM-SFRBX): word type now comes from `GalileoINavBitParser.parseUbxSfrbx228` (it was read from the wrong bits); requires 8 words and a consistent length; only Galileo `sigId` 0/1 (E1) and 5 (E5b-I) accepted. Each page used to be emitted twice: once as raw words and once as a `$GALINAV` sentence carrying the constant test-vector OSNMA field `827BB238C8`, which `parseGalinavSentence` fed into the Assisted OSNMA bitwise cross-check. Now only the page is forwarded; the terminal gets a non-parsable `[UBX-RXM-SFRBX] ... OSNMA <real bits>` line. Same fix for the ESP32 serial log path.
  - `trisat_ios/TRISAT/GnssViewModel.swift` `handleInavMessage`: OSNMA bits are taken only from E1-B pages, never E5b-I.
- **Verified:** `python3 -m unittest discover -s trisat_hw/zed_f9p/tests` (13 tests OK); `xcodebuild` of the `TRISAT` scheme for macOS and the iOS Simulator (unsigned) succeeds.
- **Not verified:** no run against a real ZED-F9P; no Swift unit tests exist for the SFRBX path.
- **Follow-ups:**
  - `trisat_mac/` (separate project) enables SFRBX but does not decode it at all.
  - The bridges use legacy `UBX-CFG-MSG`/`CFG-PRT`; MAX-M10 does not accept them, so `CFG-VALSET` is needed before claiming M10 support.
  - `docs/USB_DRIVERKIT_IPADOS.md`: the `IOKitPersonalities` match (`idVendor` + `bInterfaceClass`) is probably not a valid USB interface matching combination; prefer `idVendor`+`idProduct`+`bConfigurationValue`+`bInterfaceNumber` or matching the whole device. Start with a minimal `.dext` spike on the iPad Pro M4.
  - Android USB Host: recommended `usb-serial-for-android` (CDC-ACM + FTDI), device filter for VID 5446 and 1027, and reuse of `parseAndroidNavMessage`.

### 2026-12-03 · Claude Code · Assisted OSNMA trust model, Android I/NAV parsing, agent coordination
- **Changed:**
  - `trisat_win/Trisat.Core/Engines/OsnmaLiveVerifier.cs`: remote Assisted OSNMA material can no longer activate an unsigned KROOT or replace the local EUSPA Public Key / Merkle Root; only a DSM-KROOT that verifies against the local Public Key is accepted (`LastAssistRejectionReason` explains rejections). Windows and Linux view models log the outcome.
  - Android: bitwise results are recomputed locally from the reference bits (server verdict not trusted), expire after 30 s, are ignored while disconnected and reset on reconnect. `TYPE_GAL_I` pages are parsed in the documented 29-byte / 228-bit layout (previously only 30-byte pages were accepted, so real phones never yielded OSNMA bits). New I/NAV diagnostics card (pages, CRC OK, non-zero OSNMA, payload size, satellites).
  - Docs: Assisted OSNMA trust model (`trisat_win/README.md`), Android device compatibility with the GPSTest database (`docs/USER_MANUAL.md`, `README.md`).
  - Added `AGENTS.md`, `CLAUDE.md`, `.agent/rules/trisat-shared.md` and this log.
  - Android `versionName` 2.5.0 (`versionCode` 3). Web download page (`trisat_web/src/components/Downloads.tsx`) points to `TRISAT-v2.5-debug.apk` with its SHA-256, and no longer claims OSNMA cryptographic authentication on Android. `trisat_web/dist` rebuilt with the new APK.
- **Verified:** Android `testDebugUnitTest` (19 tests) and `assembleDebug` pass; SDR Python tests pass; `trisat_web` `npm run build` passes.
- **Not verified:** .NET tests (no `dotnet` SDK on the Mac used); no on-device Android test yet; nothing committed.
- **Follow-ups:**
  - Upload `trisat_web/dist/` to trisat.jreyes13.net (server was down on 2026-12-03).
  - The Google Drive link on the download page still points to an older APK.
  - Field test on Pixel 6, Pixel 10 and Galaxy S22 (see `docs/USER_MANUAL.md` §5).
  - Port the OSNMA verifier (`OsnmaLiveVerifier`) to Kotlin and Swift with the Annex A vectors.
  - ESP32 bridge drops ~80 % of I/NAV pages over BLE (1 page / 1.2 s pacing), does not filter E1-B by `sigId`, and probably extracts the word type from the wrong bits.
  - Android "Galileo-Only Authenticated Position" card shows hard-coded values.
  - Merkle Root is not yet used to authenticate over-the-air Public Key renewals (DSM-PKR).
