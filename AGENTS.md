# AGENTS.md — Shared instructions for AI coding agents

This file is the **single source of truth** for every AI agent working on TRISAT
(Claude Code, Google Antigravity, or any other). Agent-specific files only point here:

| Agent | Entry file | What it does |
| :--- | :--- | :--- |
| Claude Code | `CLAUDE.md` | Imports this file |
| Google Antigravity | `.agent/rules/trisat-shared.md` | Always-on rule that points here |

Edit the rules **here**, never in the agent-specific files.

---

## 1. Project rules

1. **All documentation is written in English**: README files, `docs/`, code comments, commit messages, UI text and this file. Agents may talk to the maintainer in Spanish, but anything committed to the repository is English.
2. **Data provenance must stay honest.** Never label data as authenticated, verified or live unless it was cryptographically verified (or bitwise cross-checked, and labelled as such). Simulated data is always labelled as simulated.
3. **OSNMA trust model.** Trust anchors (Public Key, Merkle Root) come only from local copies of the official key XML files published by the GSC. A remote Assisted OSNMA server is never a trust anchor: its DSM-KROOT is accepted only if it verifies against the local Public Key, and unsigned KROOT parameters are rejected (`trisat_win/Trisat.Core/Engines/OsnmaLiveVerifier.cs`).
4. **Android OSNMA status.** `VERIFIED` is reserved for the on-device verification (`data/gnss/osnma/OsnmaLiveVerifier.kt`: DSM-KROOT signature with the local public key, TESLA chain, ADKD 0/4 tags, ADKD 12 tags with the key disclosed 330 s later). Without it the strongest status is `BITWISE_VERIFIED` (recent 40-bit match against the Assisted OSNMA reference). Simulated data must never reach `LiveOsnmaSession`. Pseudoranges are never cryptographically protected, so the position is "computed from authenticated navigation data", not an authenticated measurement. ADKD 12 tags count only as delay protection: they never mark a satellite or an ephemeris as authenticated. Not implemented: MACSEQ, CMAC, DSM-PKR (full list in [`docs/OSNMA_PROFILE.md`](docs/OSNMA_PROFILE.md); keep it current when a verifier changes).
5. **Android Galileo I/NAV format.** `GnssNavigationMessage` `TYPE_GAL_I` pages are 2 × 114 = 228 bits in **29 bytes**, MSB first, sync and tail excluded. Parse with `GalileoINavBitParser.parseAndroidNavMessage`: it also accepts the Pixel 6 (Broadcom), which puts the 4 spare bits first instead of last.
6. **Never commit secrets.** Server credentials live outside the repository; do not copy them into the repo, logs or commit messages.
7. **UBX-RXM-SFRBX Galileo layout.** 8 little-endian 32-bit words; after swapping each word to MSB first, the even half-page is in words 0-3 and the odd half-page starts at **bit 128** (word 4), as in RTKLIB `decode_enav`. Do not use bit 114 for SFRBX (that is the Android 29-byte layout).

8. **Do not name EUSPA** (maintainer, 2026-12-24) in anything a person reads: app texts, website, certificates, guides, store listing, video. Write "official public key", "key files" or, for where the files come from, "European GNSS Service Centre (GSC)". Do not present TRISAT as an official app of any public body. These keep the old name because something depends on it: file, class and folder names (`docs/EUSPA/`, `EuspaTrustAnchors`), the address `/downloads/euspa/` that installed apps use, the internal source label `EUSPA XML`, the names inside the official files and certificates, the tests, and past entries of `HANDOFF.md`.

## 2. Build and test commands

| Module | Command |
| :--- | :--- |
| Android | `./gradlew :trisat_android:testDebugUnitTest :trisat_android:assembleDebug` (JDK: Android Studio JBR) |
| Windows / Core | `dotnet test trisat_win/TrisatWin.sln` |
| Linux | `dotnet test trisat_linux/TrisatLinux.sln` |
| SDR (Python) | `python -m unittest discover -s trisat_sdr/tests -v` |
| Field-test reports | `python3 -m unittest discover -s tools/tests` |
| Web | `cd trisat_web && npm run build` (deploy: [`docs/WEBSITE_GUIDE.md`](docs/WEBSITE_GUIDE.md), each agent with its own `deploy-*` SSH alias) |
| iOS / macOS | see `README.md` (`xcodebuild ...`) |

Each platform has a guide in `docs/` (`ANDROID_GUIDE.md`, `MAC_GUIDE.md`, `WINDOWS_GUIDE.md`, `LINUX_GUIDE.md`, `IPAD_IPHONE_GUIDE.md`, `USB_DRIVERKIT_IPADOS.md`). When a change alters what a user does or sees on a platform, or a field test changes what is verified, update that guide's status box in the same change.

GitHub Actions runs all of these on every push (`.github/workflows/tests.yml`, plus `sdr-tests.yml`), and also the ZED-F9P bridge tests (`python -m unittest discover -s trisat_hw/zed_f9p/tests`).

Run the tests of every module you touched before handing off, and say in the handoff log which ones you could **not** run.

## 3. Working together (Claude Code ⇄ Antigravity)

Both agents may work on the same checkout. To avoid overwriting each other:

1. **Before starting:** run `git status` and read the latest entries of [`docs/agents/HANDOFF.md`](docs/agents/HANDOFF.md). Uncommitted changes you did not make belong to the other agent or to the maintainer: do not revert, reformat or overwrite them.
2. **Claim your area.** Add a line under *Active claims* in `HANDOFF.md` with the agent name, date and the files or module you are editing. Do not edit files another agent has claimed; ask the maintainer instead.
3. **Small, scoped changes.** One topic per commit. Commit messages in English, prefixed with the module, for example `android: parse 29-byte TYPE_GAL_I pages`.
4. **When you finish:** remove your claim and append a handoff entry (template in `HANDOFF.md`): what changed, what was verified, what was not verified, open follow-ups.
5. **Plans.** Antigravity keeps its working plan in `.agent/plan.md` (tracked in git; it is Antigravity's scratch plan, not a shared contract). Decisions that matter to both agents go in `HANDOFF.md` or in this file, not only in a private plan.
6. **Only the maintainer commits, pushes and deploys** unless they ask an agent to do it in that session.
7. **Agent entry files must keep pointing here.** `CLAUDE.md` must keep its `@AGENTS.md` import line and `.agent/rules/trisat-shared.md` must keep its reference to this file. Agents may add project context to their entry file, but shared rules belong here.
8. **Commit only your own files, and never discard someone else's.** When the maintainer asks for a commit:
   - Stage files by name; never use `git add -A`, `git add .` or `git commit -a`. If a file also holds changes that are not yours, stage only your hunks, or ask the maintainer.
   - Read `git diff --cached --stat` before committing: every file listed must belong to the topic in the commit message.
   - Never run `git reset --hard`, `git checkout -- .`, `git restore .`, `git stash` or `git clean` while the tree holds changes you did not make.
   - When both agents work for long at the same time, prefer one git worktree and branch per agent.
