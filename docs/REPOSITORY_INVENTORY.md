# Repository Inventory

What each top-level part of the repository is, so that maintained code, test data, third-party material and old
copies are not mistaken for one another (audit F39). Nothing listed here as legacy or third-party has been removed:
removal is the maintainer's decision, and the open questions are at the end.

## 1. Maintained sources (built, tested and shipped)

| Path | What ships from it | Tested by |
| :--- | :--- | :--- |
| `trisat_ios/` | iPhone, iPad and Mac app (one Xcode project, three destinations) and the iPad USB DriverKit extension | Simulator and macOS builds (`README.md`); no unit test target |
| `trisat_android/` | Android app (APK on the website) | `./gradlew :trisat_android:testDebugUnitTest` |
| `trisat_win/` | Windows app (`Trisat.Win`) and the shared .NET core (`Trisat.Core`) | `dotnet test trisat_win/TrisatWin.sln` (CI on `windows-latest`) |
| `trisat_linux/` | Linux app (Avalonia), built on `Trisat.Core` | `dotnet test trisat_linux/TrisatLinux.sln` |
| `trisat_web/` | Public website and the certifier service | `npm run build`, `python -m unittest discover -s tests` |
| `trisat_sdr/` | Python SDR engine | `python -m unittest discover -s trisat_sdr/tests` |
| `trisat_hw/esp32/` | ESP32 bridge firmware | Arduino build only (no automated test) |
| `trisat_hw/zed_f9p/` | ZED-F9P USB-to-UDP bridge and factory reset | `python -m unittest discover -s trisat_hw/zed_f9p/tests` |
| `trisat_hw/sxblue/*.py`, `run_bridge.sh` | Geneq SXblue USB-to-UDP bridge | No automated test |
| `testdata/` | Shared captures and EUSPA files for the tests ([`testdata/README.md`](../testdata/README.md)) | `SHA256SUMS`, checked in CI |
| `docs/` | Manuals and guides; `docs/EUSPA/` holds the public EUSPA specifications | Not tested |

## 2. Legacy code (kept, not maintained)

| Path | Status |
| :--- | :--- |
| `trisat_mac/` | Older macOS Xcode project with no live OSNMA verifier, authenticated position or session log. The Mac app is built from `trisat_ios/` ([`MAC_GUIDE.md`](MAC_GUIDE.md)). It holds two `GnssTelemetryBridge.swift` files: the project builds `trisat_mac/TRISAT/GnssTelemetryBridge.swift`; `trisat_mac/TRISAT/Services/GnssTelemetryBridge.swift` is not referenced by the project. Nothing in CI builds this folder. |

## 3. Third-party material (not TRISAT code)

| Path | What it is | Used by TRISAT code |
| :--- | :--- | :--- |
| `trisat_hw/sxblue/SXBlueConfigDesktop_v3.5.15.msi` and `.zip` | Geneq's Windows configuration tool installer (the zip holds the same installer) | No |
| `trisat_hw/sxblue/SDK_141126.zip` and `trisat_hw/sxblue/SDK/` | Geneq's iOS SDK sample (Objective-C, prebuilt static libraries); `SDK/` is the unpacked zip | No |
| `trisat_hw/sxblue/PDFs/` | Geneq brochures and manuals (16 MB) | No (reference) |
| `trisat_hw/docs/` | Espressif ESP32 and u-blox ZED-F9P datasheets, plus TRISAT's own `ZED-F9P_Interface_Guide.md` | No (reference) |
| `gradle/wrapper/gradle-wrapper.jar` (and the identical copy in `trisat_android/`) | Gradle wrapper | Yes, the Android build. CI checks the two copies match |

## 4. Agent and IDE files

| Path | What it is |
| :--- | :--- |
| `.agent/` | Google Antigravity rules and scratch plan (`AGENTS.md` §3) |
| `docs/agents/HANDOFF.md` | Shared log between the agents and the maintainer |
| `trisat_linux/.idea/` | JetBrains Rider project settings (encodings, index layout, VCS root); no user or machine state |
| `audit/` | Local audit working folder; git-ignored, never committed |
| `field_logs/` | Local field-test logs with real positions; git-ignored, never committed |

## 5. Open questions for the maintainer

1. **`trisat_mac/`**: remove it, or keep it as a frozen reference? Every guide already points to `trisat_ios/`.
2. **Geneq files** (`.msi`, the two `.zip` files, `SDK/`, `PDFs/`, about 24 MB): their licence for redistribution in a
   public repository is not recorded. Keep them, replace them with links to Geneq's site, or move them out of the
   repository.
3. **`trisat_linux/.idea/`**: keep the shared Rider settings, or ignore the folder like the root `.gitignore` does for
   other `.idea` content.
