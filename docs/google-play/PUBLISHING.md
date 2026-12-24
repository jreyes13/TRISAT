# Publishing TRISAT on Google Play

> **Status (2026-12-24):** v2.6.2 (code 9) is in the internal test. v2.7.4 (code 14) is tried on the emulator and installed (debug build) on two phones, still to be
> signed and uploaded by the maintainer. It replaces v2.7.0 to v2.7.3 (codes 10 to 13). The privacy policy is live.

| | Google Play build (`release`) | Website APK (`debug`) |
| :--- | :--- | :--- |
| Application ID | `net.jreyes13.trisat` (permanent after the first upload) | `com.example.myapplication` |
| Signed with | The maintainer's upload key; Google signs what users install | The debug key |

Android treats them as two apps: both can be installed, and logs, keys and settings do not pass from one to the other.

## 1. Upload key (once, maintainer only)

```bash
mkdir -p ~/keys && keytool -genkeypair -v -keystore ~/keys/trisat-upload.jks -alias trisat-upload -keyalg RSA -keysize 4096 -validity 10000
```

It asks for a password. Keep the file and the password outside the repository, with a copy in a password manager.
Never paste the password in a chat, a script or a commit.

## 2. Build and sign

1. Raise `versionCode` in `trisat_android/build.gradle.kts`: Google Play refuses a number it has already seen.
2. From the repository root:

```bash
./gradlew :trisat_android:testDebugUnitTest :trisat_android:bundleRelease
```

```bash
jarsigner -keystore ~/keys/trisat-upload.jks trisat_android/build/outputs/bundle/release/trisat_android-release.aab trisat-upload
```

`jarsigner` asks for the password and signs the file in place, so the build never needs the key. The warning about a self-signed
certificate is normal.

**Always try the release build before uploading:** it is optimized by R8, which the debug build is not. A partial optimization
(`packageScope`) made it close on starting while every unit test passed.

## 3. Internal test

Up to 100 testers by email; it can start before the listing is complete.

1. Play Console › *Create app*: name, language, *App*, *Free*, and the declarations.
2. *Testing › Internal testing*: create the testers list, create a release, accept Play App Signing and upload the `.aab`.
3. Send the opt-in link to the testers. They install it from Google Play.

## 4. Before a closed test or production

- [x] Privacy policy at <https://trisat.jreyes13.net/privacy.html>, source `trisat_web/public/privacy.html`. Update it, date included,
      whenever the app sends or stores something new.
- [ ] Enter its address in Play Console, *Set privacy policy*.
- [ ] Listing, images and forms: [`STORE_LISTING.md`](STORE_LISTING.md).
- [ ] Required for this account: a closed test with at least 12 testers, opted in for 14 days in a row.
- [ ] Try it on real phones with a receiver (audits F22, F23, F24).

Google's pages: [testing tracks](https://support.google.com/googleplay/android-developer/answer/9845334),
[target API level](https://support.google.com/googleplay/android-developer/answer/11926878),
[personal accounts](https://support.google.com/googleplay/android-developer/answer/14151465),
[data safety](https://support.google.com/googleplay/android-developer/answer/10787469).
