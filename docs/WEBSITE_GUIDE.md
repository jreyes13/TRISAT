# TRISAT public website (trisat.jreyes13.net): build, content and deployment

This guide is for whoever maintains the public website: the maintainer, Claude Code or Google Antigravity
(Gemini). It is not the local SDR dashboard on port 8085; that one is in
[`WEB_SERVER_GUIDE.md`](WEB_SERVER_GUIDE.md).

> **State on 2026-12-24:** the live site and the certifier match `trisat_web/` with the texts that no longer name EUSPA (AGENTS.md rule 8), with APK 2.7.4. Backups: `index.html.bak-20261224` and `-20261224b`, `release-info.json.bak-20261224b`, `-20261224c` and `-20261224d`, `manifest.json.bak-20261224` and the certifier's `backup_2026-12-24_before_official_key_texts/`. The certifier also has the OSNMA rules for subframes with missing pages (backup, database included: `backup_2026-12-24_before_incomplete_subframes/`).
> The page was last deployed by Claude Code on 2026-12-22, the APK on 2026-12-24; the open items are in §7.

## 1. What the site is

| Item | Value |
| :--- | :--- |
| URL | https://trisat.jreyes13.net |
| Source | `trisat_web/`: React 19 + TypeScript + Vite 6 + Tailwind 4 single-page app |
| Build output | `trisat_web/dist/` (relative asset paths, `base: './'` in `vite.config.ts`) |
| Server | Apache behind nginx on the maintainer's Plesk VPS. Document root: `/var/www/vhosts/jreyes13.net/trisat/` |
| Static legacy page | `trisat_web/portada/` (older CDN-Tailwind landing page; not part of the Vite build) |

The site has six tabs (`ActiveTab` in `src/components/Navbar.tsx`):

| Tab | Component | Content |
| :--- | :--- | :--- |
| `planner` | `App.tsx`, `MissionPlanner.tsx`, `Skyplot.tsx` | Mission planner: SGP4 skyplot from `src/core/tleCache.json` (CelesTrak element sets of 2026-12-22; renew them every few weeks, and the number tables in `src/core/orbitMath.ts` when satellites change) |
| `cockpit` | `SignalSpectrum.tsx`, `InavTerminal.tsx` | Signal and I/NAV demonstration views (simulated data, labelled as such) |
| `threats` | `ThreatAnalysis.tsx` | Threat-analysis explainer |
| `architecture` | `App.tsx` | Suite architecture |
| `logs` | `LogAnalyzer.tsx`, `logAnalysis.ts` | **Client-side** session-log analyzer: the file never leaves the browser. It parses the `[RAWX]`, `[OSNMA]`, `[OSNMA-STATUS]` and `[AUTH-PVT]` lines written by every TRISAT client (Windows, Android, iPad/iPhone/Mac) and shows the time to KROOT, the first RAWX and the first authenticated position. `SessionPlayback.tsx` + `playbackData.ts` add a session playback (since 2026-12-18): a time slider and play button move a ball along the position track on an OpenStreetMap background that can be zoomed (+ / − buttons, mouse wheel, double click, pinch), dragged and reframed on the whole track (green authenticated, orange approximate or weak geometry, red inconsistent, blue receiver GGA), and a Galileo skyplot draws each satellite's track up to the current time. The satellite azimuth/elevation come from the broadcast ephemerides decoded in the browser from the log's own `[INAV]` pages (29-byte Android, 30-byte 240-bit and 32-byte UBX-RXM-SFRBX layouts); GPS and other constellations are not drawn because the log carries no ephemeris for them. The OSM tiles are the only network request and can be switched off. |
| `downloads` | `Downloads.tsx` | Android APK, Windows ZIP, trust-file mirror |

## 2. Downloads and the key mirror

Everything under `trisat_web/public/` is copied unchanged into `dist/` by the build.

| Path on the site | Source in the repo | Used by |
| :--- | :--- | :--- |
| `/privacy.html` | `public/privacy.html` | Google Play and the link in the Android app: keep this address |
| `/downloads/TRISAT-v2.7.4-debug.apk`, `/downloads/trisat-latest.apk` | `public/downloads/` | Android users |
| `/downloads/release-info.json` | written by `scripts/stage-downloads.ps1` | Downloads page (sizes, SHA-256). On the server since 2026-12-17, Android only (§7) |
| `/downloads/euspa/manifest.json` | `public/downloads/euspa/manifest.json` | the **"Download from trisat.jreyes13.net"** button on iPad/iPhone/Mac (`EuspaKeyDownloader.swift`) and the Downloads page |
| `/downloads/euspa/OSNMA_PublicKey_20251210100000_newPKID_2.xml` | same folder | same |
| `/downloads/euspa/OSNMA_MerkleTree_20251210100000_newPKID_2.xml` | same folder | same |

**The key mirror is not a trust anchor** (AGENTS.md rule 3). Clients accept the files only if the Public
Key verifies against the Merkle tree, and the tree's root equals the root built into the app
(`832E15ED…F842F04E`, PKID 2).

When the GSC publishes new files:
1. Download them from the GSC.
2. Replace both XML files in `public/downloads/euspa/`.
3. Update `manifest.json`: file names, `issueDate`, `merkleRoot`, `pkid`, and `sha256` (`shasum -a 256 <file>`).
4. Update the pinned root in every client. On iOS/macOS that is `EuspaKeyDownloader.pinnedMerkleRootHex`.

If the root changes and a client is not updated, that client refuses the download on purpose.

## 3. Build

```bash
cd trisat_web && npm install && npm run build
```

`npm run build` runs `tsc` and then `vite build`. Any TypeScript error fails the build. Check that
`dist/downloads/euspa/` exists before uploading. The 7 December build that lacked it is why the iPad got
HTTP 404 on 2026-12-09.

Preview locally with `npm run dev` (port 5173, LAN-visible) or `npm run preview`.

New APK or Windows ZIP: `scripts/stage-downloads.ps1` (PowerShell, Windows only) builds them, copies them
into `public/downloads/`, and writes `release-info.json`. On a Mac, copy the APK by hand and either write
`release-info.json` by hand with the same fields (`url`, `fileName`, `version`, `bytes`, `sha256`, `builtAt`)
or leave the page's built-in fallback.

## 4. Deploy

Deploy only when the maintainer asks for it in that session (AGENTS.md §3.6).

Each agent has its **own SSH key and host alias** for the restricted `deploy` user, in the maintainer's
`~/.ssh/config`:

| Agent | Host alias |
| :--- | :--- |
| Claude Code | `deploy-claude` |
| Gemini / Antigravity | `deploy-gemini` |
| LM Studio | `deploy-lmstudio` |

Never use the root aliases, and never copy keys, passwords or the contents of the maintainer's private
server notes into the repository, logs, commits or chat.

```bash
# 1. Back up the live index (cheap rollback)
ssh deploy-gemini 'cd /var/www/vhosts/jreyes13.net/trisat && cp -p index.html index.html.bak-$(date +%Y%m%d)'
# 2. See what would change
rsync -rlvzn --checksum --omit-dir-times --no-perms trisat_web/dist/ deploy-gemini:/var/www/vhosts/jreyes13.net/trisat/
# 3. Upload
rsync -rlz --checksum --omit-dir-times --no-perms --chmod=Du=rwx,Dgo=rx,Fu=rw,Fgo=r trisat_web/dist/ deploy-gemini:/var/www/vhosts/jreyes13.net/trisat/
```

**Do not use `--delete`.** The document root also holds files that are not in `dist/`: the `app/` folder,
older APKs and `index.html.bak*` backups. Old hashed files in `assets/` are harmless; remove them only
deliberately.

Check after deploying:
```bash
for p in / /downloads/euspa/manifest.json /downloads/euspa/OSNMA_PublicKey_20251210100000_newPKID_2.xml /downloads/trisat-latest.apk; do
  printf "%s " "$p"; curl -s -o /dev/null -w "%{http_code}\n" "https://trisat.jreyes13.net$p"; done
```
All should return `200`. Also open the site and check the Downloads and Logs tabs.

**Rollback:** copy the `index.html.bak-<date>` back to `index.html`. The previous hashed `assets/*.js|css`
are still on the server, because nothing is deleted.

## 5. Content rules

These are the same rules as the rest of the repository (AGENTS.md §1):
- English only.
- Simulated data is always labelled as simulated.
- Nothing is called authenticated, verified or live unless it was cryptographically verified.
- iPad/iPhone/Mac and Windows verify OSNMA live against the local public keys. So does the Android code since 2026-12-15, and the APK published on 2026-12-17 includes it. The Android texts say so since the site build of 2026-12-17. ADKD 12 (slow MAC) is verified on Android, iPad/iPhone/Mac and Windows/Linux since 2026-12-17 (the Windows/Linux code is not compiled or tested yet).

## 6. Facts the site should reflect (from the 2026-12-09 and 2026-12-11 iPad field tests)

- iPad (M-series) now takes a ZED-F9P directly on USB-C through TRISAT's DriverKit driver. It needs a paid Apple Developer account and an Xcode install; there is no App Store build. See [`USB_DRIVERKIT_IPADOS.md`](USB_DRIVERKIT_IPADOS.md).
- On the iPad, live OSNMA verified the DSM-KROOT 5.5 min after start and authenticated 17 Galileo ephemerides (9 satellites).
  - The authenticated position needs 4 authenticated satellites with E1 ≥ 35 dB-Hz.
  - An optional weak-signal mode (30 dB-Hz) exists.
  - A live Galileo-only authenticated fix on the iPad **was** observed on 2026-12-11: first fix 31 s after the KROOT, 75 fixes with 4–5 SVs, median 3.9 m horizontal against the receiver's own fix (static, one short session). Say "first field test", not "validated". The 30 dB-Hz mode is still untested live.
- The RTL-SDR interference monitor (rtl_tcp, e.g. RTLBridge on the iPad) is implemented. It has been tested only against a simulated server.

## 7. Open items for the website

1. `release-info.json` lists only the Android APK, so the page shows no Windows ZIP. Generate it with the ZIP (§3) and redeploy.
2. `Downloads.tsx` points iPhone/iPad/Mac users to `docs/IPAD_IPHONE_GUIDE.md`. Add the USB-C driver path (`docs/USB_DRIVERKIT_IPADOS.md`) and the paid-account requirement.
3. Log analyzer compatibility (checked 2026-12-09):
   - `logAnalysis.ts` detects the first fix with `startsWith('FIRST')`, so the iPad's longer first-fix line, which now states the C/N0 threshold, still parses.
   - The iPad's `[USB]` and `[RF]` lines are SYS lines. SYS lines containing "failed", "error" or "tamper" become alerts, and so do the E18 `TagFailed` events. Consider softening the E18 case (see `USB_DRIVERKIT_IPADOS.md` §6).
4. The log analyzer counts Android fixes marked `approximate (weak signals)` together with the authenticated ones; show them apart. The session playback already colours them apart (2026-12-18); the summary statistics and `TrajectoryPlot` still mix them.
6. Trajectory certificate: the certifier (`certifier.py`, `/api/v1/certify`) issues single-position certificates only. A trajectory certificate (map with the coloured track, skyplot with satellite tracks, share of the time with an authenticated position, SHA-256 of the log) is proposed; it touches Antigravity's certifier, so agree on it in `docs/agents/HANDOFF.md` first.
5. Decide what to do with `trisat_web/portada/` (legacy landing page): keep it, deploy it, or remove it.
7. Certifier (external audit of 2026-12-20, P0): since 2026-12-21 the code disables `POST /api/v1/certify` unless `TRISAT_CERTIFY_API_KEY` is set, labels demos `DEMO` (never signed), labels single positions as declared by the client, escapes every value on `/verify` and ignores stale lookups. Deployed to production on 2026-12-21 (commit `1ba5b72`; `/api/v1/certify` answers 403 there). Do not set `TRISAT_CERTIFY_API_KEY` on the production server unless a trusted client needs it. Details: `trisat_web/README.md` §3.
8. Certifier, deployed on 2026-12-22 (commit `bcb593d`, then `83e0524`; trajectory certificate layout on 2026-12-23): access token in the QR, date and reason of a revocation, `document_state`, lookup by log (F29), 64 MiB log limit (F32), OSNMA "Don't use" and chain changes. Certificates issued before have no token in their QR: until `python admin.py link CODE` makes a link, their PDF answers 403 and `/verify` shows the reduced view. **Open:** nginx refuses uploads somewhere between 30 and 60 MiB (`413`), below the certifier's own 64 MiB; to use the full limit, the server administrator has to set `client_max_body_size 65m`.
