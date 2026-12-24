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
today, which is listed below. The official test vectors were run on 2026-12-21 (see "Official test vectors").

## Supported configuration

| Item | Supported | Notes |
| :--- | :--- | :--- |
| Signal | Galileo E1-B I/NAV | E5b I/NAV pages are used for navigation only, not for OSNMA |
| Trust anchor | Local Public Key and Merkle Tree XML | Never a remote server (`AGENTS.md` rule 3) |
| DSM-KROOT signature | ECDSA P-256 with SHA-256, plus the P_DK padding check | P-521 is not implemented: the apps refuse such a key when it is loaded, the web certifier loads it but never authenticates with it |
| Hash function (HF) | SHA-256 | The HF field is read but not enforced. SHA3-256 is not implemented, so a SHA3 chain fails key verification and is never authenticated |
| MAC function (MF) | HMAC-SHA-256 (MF = 0) | Tags are only verified when MF = 0. CMAC-AES is not implemented |
| Key and tag sizes (KS, TS) | Read from the DSM-KROOT | |
| TESLA chain | Each disclosed key is checked against the KROOT or the last verified key | Hourly KROOTs of the same chain keep the keys already verified |
| ADKD 0 (ephemeris, clock, status) and ADKD 4 (GST-UTC, GST-GPS) | Verified with the key disclosed in the next subframe | Only an ADKD 0 tag marks an ephemeris as authenticated |
| ADKD 12 (slow MAC) | Verified with the key disclosed 10 subframes (330 s) later | Delay protection only. It never marks a satellite as authenticated |
| Tag0 and cross-authentication (PRN_D ≠ PRN_A) | Yes | |
| Subframes with missing pages | Android and certifier, since 2026-12-24 | See "Incomplete subframes". The other verifiers use the MACK of a satellite only when its 15 pages arrived |
| NMA status | `Test` and `Operational` are processed and the status is shown. `Don't use` discards earlier authentications | It counts once a KROOT signed for it verifies, or when the same header is in two settled subframes in a row (phones lose pages, so complete subframes can be rare). A single subframe is not enough. Reserved: the MACK is ignored |
| Chain renewal | The KROOT of the next chain is kept until that chain is in force, and the chain changes at that subframe | |
| Time | GST from the in-band words WT0/WT5/WT6. TESLA keys are rejected if the device clock is more than 30 s off | |

## Incomplete subframes (Android and certifier)

Phones lose pages, and one lost page used to discard the key and the tags of that satellite for 30 s. Android and the certifier also use what
did arrive, under these rules:

- **Key:** every satellite discloses the same key in a subframe, so its pieces may come from several. It counts only if it
  hashes to the verified chain. If it does not, nothing is reported: a misplaced page gives a wrong key without any tampering.
- **Tag:** checked when its own two or three pages arrived. A match authenticates as usual. A mismatch is *inconclusive*, never
  an alarm; complete subframes still raise the alarm.
- **Time:** each page must arrive within 30 s of its own time, which is never looser than the rule for a whole subframe.
- **Status:** the NMA status must be known, from that subframe or (for the key) the one before, and allow using the MACK.
- **Page order:** a page without its own time whose word type does not belong in its slot is not used, in complete
  subframes either. A late page could otherwise fill the gap of a lost one and look like tampering.

## Not implemented

| Item | Effect |
| :--- | :--- |
| MACSEQ and the MAC look-up table check (which ADKD each tag slot should carry) | A tag in the wrong slot is not detected as such. Its MAC must still verify |
| CMAC-AES (MF = 1) | Such a chain is never authenticated |
| DSM-PKR (public key renewal or revocation over the air) | A new public key needs new local XML files. The apps cannot detect a revocation broadcast in the signal |
| Actions on the CPKS field | It is shown only. Renewal and revocation are handled through the KROOT and the NMA status, as above. After a public key change the new key must be loaded from local XML files |
| ECDSA P-521 and SHA3-256 | See the table above |
| ADKD 12 as satellite authentication | Excluded by design |
| Protection of pseudoranges | OSNMA does not cover measurements. A position is only "computed from authenticated navigation data" |

## Tests and their limits

- Unit tests replay real captures (`testdata/osnma`, inventory in `testdata/README.md`: ZED-F9P SFRBX, Samsung S22 `TYPE_GAL_I`)
  with the real public key on Android, .NET, iOS/macOS and the web certifier. The Apple tests are a Swift package
  that compiles the app's own sources ([`trisat_ios/Tests/README.md`](../trisat_ios/Tests/README.md)).
- `Trisat.Core.Tests` checks the Merkle tree against the ICD Annex A example.
- No revocation, chain change or key change has been seen live: they are covered by the official vectors only.

## Official test vectors

The vectors of the Receiver Guidelines v1.3, Annex B, belong to the GSC and are not in the repository. Put them in
`docs/EUSPA/test_vectors` (git-ignored); without them these tests are skipped, so CI does not run them. Their keys are
test keys, loaded in the tests only: never use them as trust anchors.

Run on 2026-12-21 on a Mac with the four verifiers (Kotlin on the JVM, not on a phone). Each vector is one hour:

| Vectors | What they exercise | Result in the four verifiers |
| :--- | :--- | :--- |
| `configuration_1`, `configuration_2` | Two chain configurations | Authenticated |
| `eoc_step1`, `eoc_step2` | End of chain, next chain | Authenticated; the chain changes when it comes into force |
| `crev_step1` to `step3` | Chain revocation | Nothing authenticated while the status is `Don't use`; then the new chain |
| `npk_step1` to `step3` | New public key | Authenticated with the key in force; a change of key file part way through works |
| `pkrev_step1` | Public key revocation | Authenticated until the status is `Don't use`, then nothing |
| `pkrev_step2`, `pkrev_step3`, `nmt_step1` | Signed with PKID 9 only, an ECDSA P-521 key, which TRISAT does not implement | Never authenticated |
| `nmt_step2`, `nmt_step3` | New Merkle tree and its first key | Authenticated from the moment the new P-256 key signs |
| `oam_step1`, `oam_step2` | OSNMA alert message | Authenticated until the alert, then nothing |

That is 18 vectors. No tag failed and no TESLA key was rejected in any of them. This does not test the parts listed under "Not
implemented", and it is not a conformance claim: MACSEQ, for example, could be wrong in a signal without TRISAT noticing.

| Platform | Command |
| :--- | :--- |
| Web | `cd trisat_web && .venv/bin/python -m unittest tests.test_official_vectors -v` |
| Android | `./gradlew :trisat_android:testDebugUnitTest --tests "*OfficialVectorsTest"` |
| .NET | `dotnet test trisat_linux/TrisatLinux.sln --filter OfficialVectors` |
| iOS/macOS | `swift test -c release -Xswiftc -enable-testing --package-path trisat_ios --filter "testOfficialVectors\|testP521"` |

## Where the trust anchors come from (audit F20)

The apps pin the official public key and Merkle root, and the XML files match each other. `trisat_web/euspa_material.py`
checks one step further: that each XML file matches the publisher's certificate or signature for it, that the certificate
chains to the publisher's root, and that it is not revoked. It only reads and reports. For the **test-phase** files of tree 1
the whole chain was proved. For the **production** key (PKID 2, 2025-12-10) it has not been: the `.crt`, `.crl` and
`.p256` files that the GSC publishes with the XML are not in our copy, and neither is the `OSNMA ICA-001` certificate.
The two authorities above it were downloaded from `pki.euspa.europa.eu` on 2026-12-22 and checked: the root
(SHA-256 `63ae2d3ee75a3a8c5d05f68f18dbd67e058282104a4604e7cd962bccb0e933d4`) signs the Galileo SCA, and both current
revocation lists carry valid signatures. The root's fingerprint has not been compared with a second source.
