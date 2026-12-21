# OSNMA profile implemented by TRISAT

Audit F19 (B3-03). This page says which parts of Galileo OSNMA the TRISAT verifiers implement, which they do not, and
what has and has not been tested. It covers the four verifiers, which follow the same design:

| Verifier | File |
| :--- | :--- |
| Android | `trisat_android/.../data/gnss/osnma/OsnmaLiveVerifier.kt` |
| iOS, iPadOS, macOS | `trisat_ios/TRISAT/OsnmaLiveVerifier.swift` |
| Windows, Linux | `trisat_win/Trisat.Core/Engines/OsnmaLiveVerifier.cs` |
| Web certifier (replays logs) | `trisat_web/osnma_verifier.py` |

References: OSNMA SIS ICD v1.1 and Receiver Guidelines v1.3, both in `docs/EUSPA/`.

**TRISAT does not claim conformance to the OSNMA specification.** It implements the configuration Galileo broadcasts
today, which is listed below. Nothing has been run against the official GSC test vectors.

## Supported configuration

| Item | Supported | Notes |
| :--- | :--- | :--- |
| Signal | Galileo E1-B I/NAV | E5b I/NAV pages are used for navigation only, not for OSNMA |
| Trust anchor | Local EUSPA Public Key and Merkle Tree XML | Never a remote server (`AGENTS.md` rule 3) |
| DSM-KROOT signature | ECDSA P-256 with SHA-256, plus the P_DK padding check | P-521 is not implemented on the apps |
| Hash function (HF) | SHA-256 | The HF field is read but not enforced. SHA3-256 is not implemented, so a SHA3 chain fails key verification and is never authenticated |
| MAC function (MF) | HMAC-SHA-256 (MF = 0) | Tags are only verified when MF = 0. CMAC-AES is not implemented |
| Key and tag sizes (KS, TS) | Read from the DSM-KROOT | |
| TESLA chain | Each disclosed key is checked against the KROOT or the last verified key | Hourly KROOTs of the same chain keep the keys already verified |
| ADKD 0 (ephemeris, clock, status) and ADKD 4 (GST-UTC, GST-GPS) | Verified with the key disclosed in the next subframe | Only an ADKD 0 tag marks an ephemeris as authenticated |
| ADKD 12 (slow MAC) | Verified with the key disclosed 10 subframes (330 s) later | Delay protection only. It never marks a satellite as authenticated |
| Tag0 and cross-authentication (PRN_D ≠ PRN_A) | Yes | |
| NMA status | `Don't use` and reserved: the MACK is ignored. `Test` and `Operational` are processed and the status is shown | |
| Time | GST from the in-band words WT0/WT5/WT6. TESLA keys are rejected if the device clock is more than 30 s off | |

## Not implemented

| Item | Effect |
| :--- | :--- |
| MACSEQ and the MAC look-up table check (which ADKD each tag slot should carry) | A tag in the wrong slot is not detected as such. Its MAC must still verify |
| CMAC-AES (MF = 1) | Such a chain is never authenticated |
| DSM-PKR (public key renewal or revocation over the air) | A new public key needs new local XML files. The apps cannot detect a revocation broadcast in the signal |
| Chain renewal, revocation and alert handling through CPKS | CPKS is shown but not acted on |
| ECDSA P-521 and SHA3-256 | See the table above |
| ADKD 12 as satellite authentication | Excluded by design |
| Protection of pseudoranges | OSNMA does not cover measurements. A position is only "computed from authenticated navigation data" |

## Tests and their limits

- Unit tests replay real captures (`testdata/osnma`, inventory in `testdata/README.md`: ZED-F9P SFRBX, Samsung S22 `TYPE_GAL_I`)
  with the real EUSPA public key on Android, .NET and the web certifier. The iOS verifier is a port of the same design
  and is exercised in the app, not by an equivalent test suite.
- `Trisat.Core.Tests` checks the Merkle tree against the ICD Annex A example.
- The official OSNMA test vectors published by the GSC have **not** been run. Run them before claiming conformance.
  Then extend this page with the vectors used, their version and which configurations passed.
