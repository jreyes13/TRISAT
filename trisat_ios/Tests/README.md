# Tests of the iPhone, iPad and Mac app

The Xcode project has no test target. These tests are a separate Swift package (`trisat_ios/Package.swift`) that
compiles the app's own sources, all of them except `TRISATApp.swift` and the resources, and runs on a Mac. The Xcode
project does not know about it.

```bash
swift test --package-path trisat_ios --skip testOfficialVectors
```

| File | What it covers |
| :--- | :--- |
| `PositionTests.swift` | The shared position cases (`testdata/pvt`), PDOP limits, E1 fallback, position colours and notices |
| `OsnmaTests.swift` | The shared captures (`testdata/osnma`), "Don't use", and the official vectors |
| `SessionTests.swift` | Transport checks, session logs, clock lines, and a session recorded and replayed by the app's own view model |

The official vectors (`docs/EUSPA/test_vectors`, not in the repository) are slow in a debug build. In release:

```bash
swift test -c release -Xswiftc -enable-testing --package-path trisat_ios --filter "testOfficialVectors|testP521"
```

`testFullDisk` and `testLargestReplayMemory` need preparation: see
[`testdata/README.md`](../../testdata/README.md). Not covered: the screens, Bluetooth, the USB driver, Core Location,
and anything that behaves differently on iOS than on macOS.
