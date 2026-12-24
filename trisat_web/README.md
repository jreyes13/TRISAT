# TRISAT Web Certification & Verification Portal (`trisat_web`)

Standalone web landing page (all 24 official EU languages), QR/CSV verification portal, and PDF certification microservice (optionally signed, see §2) for TRISAT.

## 1. Quick Start

```bash
cd trisat_web
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt

uvicorn server:app --host 0.0.0.0 --port 8096
```

Open `http://127.0.0.1:8096` in your browser and click **Generate a demo (sample data)** to test the flow. A demo is stored with status `DEMO`, is never signed and says "DEMO — NOT A CERTIFICATE" on the page and in the PDF. It tests:
1. PDF generation with QR code (`CSV`) and OS-NMA evidence summary.
2. QR verification URL (`/verify/{csv_code}`).
3. Local browser `SHA-256` file integrity check.

---

## 2. Signing the PDF (PKCS#12 + optional RFC 3161 timestamp)

Set environment variables before starting `uvicorn`:

```bash
export TRISAT_P12_PATH="/path/to/your_certificate.p12"
export TRISAT_P12_PASS="your_p12_password"
# Optional RFC 3161 Time Stamping Authority (TSA):
export TRISAT_TSA_URL="http://timestamp.digicert.com"
# Optional: enable POST /api/v1/certify (declared positions) for a trusted client only
export TRISAT_CERTIFY_API_KEY="a long random value"
# Optional: draw PDF maps on OpenStreetMap tiles. Off by default: the tile server would learn the certified area
export TRISAT_MAP_TILES="osm"
# Optional: where the database and PDFs live (default: this folder)
export TRISAT_DATA_DIR="/var/lib/trisat-certifier"
```

### What the signature claims (audit F15)
* The signature uses `/SubFilter /ETSI.CAdES.detached` (the PAdES form), aiming at PAdES B-B, or B-T with a TSA. The
  API records this as `target_profile` with `profile_validated: false`: the server does not check the profile.
* The verify page describes the signature from the stored file itself (its `/SubFilter`, whether a timestamp was
  requested) and says that the profile, certificate chain and revocation were not checked by an independent validator.
  Files signed before 2026-12-21 show `adbe.pkcs7.detached`.
* With a throwaway test certificate, DSS 6.5.2 finds PAdES-BASELINE-B, and -T with a timestamp, and passes both
  (2026-12-21). The real signing certificate's chain, revocation and timestamp have not been validated.
* To claim a PAdES Baseline level or a qualified eIDAS seal, validate the PDF with an independent tool (for example the
  EU DSS library: [`tools/dss_check`](tools/dss_check/README.md) runs it on your computer), keep its report (profile, chain, revocation, time evidence) and use a qualified seal
  certificate. Until then, never present it as more than a signed PDF.
* If `TRISAT_P12_PATH` is set but the certificate cannot be loaded, issuance fails instead of producing an unsigned file.

### Important Note on FNMT Certificates
* **FNMT Personal Certificate (Persona Física):** Works technically for testing and development (`pyHanko` signs valid PAdES recognized by Adobe/VALIDe), but it signs with your personal name/NIF and is not intended for unattended server automation.
* **Production (eIDAS Automated):** Use an **Electronic Seal Certificate (Sello Electrónico)** (issued by FNMT or another EU QTSP) or connect `sign_pdf_pades()` in `certifier.py` to a QTSP REST API.

---

## 3. REST API

* `POST /api/v1/certify-trajectory` — Issues a trajectory certificate from a TRISAT session log. The server re-verifies the OSNMA navigation data from the log's `[INAV]` pages; the coordinates are the ones written in the log (`position_source: log_coordinates_navigation_reverified`).
* `POST /api/v1/certify` — Issues a **declared position record** from a JSON the client writes (requires `authenticated_sv_count >= 4`). The server receives no measurements and re-verifies nothing, so:
  * it is **disabled** (HTTP 403) unless the operator sets `TRISAT_CERTIFY_API_KEY`, and then needs the header `X-TRISAT-Key` with that value (HTTP 401 otherwise);
  * the PDF says "Declared Position Record — position declared by the client, not re-verified by the server", and the API returns `position_source: declared_by_client`.
* `POST /api/v1/demo-certify` — Issues a demo with invented sample data: status `DEMO`, signature mode `DEMO_UNSIGNED` (never signed, even with a `.p12` configured).
* `GET /api/v1/verify/{csv_code}?lang=xx` — Returns the registry metadata, `status` (`VALID`, `REVOKED` or `DEMO`), `document_state` (`issued` = signed PDF, `draft` = not signed, `demo`, `unknown`), `revoked_at_utc`, `revocation_reason`, `pdf_access`, `demo`, `position_source`, and for the requested language variant: `pdf_sha256`, `signature`, `signature_label` and `pdf_variant` (see §5); the location fields are reduced (§4). `pdf_variants` lists every variant of the code made so far. Demos issued before 2026-12-21 (stored as `VALID`, `session_id` starting with `trisat_demo_`) are reported as `DEMO`.
* `GET /api/v1/certificates/{csv_code}/pdf?lang=xx` — Downloads that variant. Needs the access token in the header `X-TRISAT-Access` (HTTP 403 without it, §4), except for demos. HTTP 410 if the certificate was revoked, HTTP 409 if the stored copy no longer matches its registered SHA-256.
* `GET /api/v1/certificates/by-log/{sha256}` — Trajectory certificates already issued for a log. The page asks this after an upload whose answer was lost, before offering to repeat it. The access token is added only for a caller that proves it holds the log (`X-TRISAT-Log-Proof`).

The SDR client (`trisat_sdr/certify_client.py`) sends the operator key from its own `TRISAT_CERTIFY_API_KEY`.

## 4. What the public verify page shows (audit F16)

Anyone who has a code can open `/verify/{code}` and `GET /api/v1/verify/{code}`, so they show a reduced view:
* the location rounded to 2 decimals (about 1.1 km), the altitude to 100 m, with `location_detail: "reduced"`;
* for trajectories, `track_summary` (number of fixes and extent in metres) instead of `fixes` and `receiver_track`;
* no `session_id` (it names the device and the start time).

The satellite sky tracks, OSNMA results and hashes are unchanged.

**The QR gives the exact view.** Each certificate has a random access token, and the QR of its PDF opens
`/verify/{code}#k=<token>`. The part after `#` stays in the browser and is not sent in the address or
written to the web server's log; the page sends it in the header `X-TRISAT-Access`. With it the page shows the exact
position and track and offers the PDF. With the code alone it shows the reduced view and no PDF. Treat the QR like
the PDF: whoever has either sees the position.

Certificates issued before 2026-12-21 have no token, so their old QR opens the reduced view and their PDF cannot be
downloaded. The operator can make a link for one with `python admin.py link CODE` (§6).

 The page loads OpenStreetMap tiles only when the visitor presses "Show the approximate area on a
map", and the server draws the PDF map on a plain grid unless `TRISAT_MAP_TILES=osm`.

## 5. PDF variants and their hashes (audit F13, F14)

* A **variant** is one PDF of a code: its language, plus `_demo` for demos. The first time a variant is needed it is
  rendered, signed with the configuration of that moment, written once and registered in the `pdf_variants` table with
  its SHA-256, creation date, signature details and renderer version. Later lookups return those registered values, so
  repeating a lookup, or changing the signing configuration later, never changes what a variant reports.
* Each lookup hashes the stored copy and compares it with the registered hash: `pdf_variant.stored_copy` is `MATCH`,
  `MISMATCH` or `MISSING`, and a copy that does not match is not served.
* `pdf_variant.hash_source` is `issued` when the hash was taken as the file was made. Files written before the registry
  existed (2026-12-21) are registered at their first lookup: the issued file keeps the hash and date of issue, any other
  older file gets `first_lookup`, the hash it has at that moment and its file date.
* The browser check on `/verify` compares the bytes of a dropped file with the registered hashes of every variant, so a
  file in another language is recognised as such. It does not validate the signature.
* `issued_pdf_sha256` is the hash recorded at issue and `issued_pdf_stored` says whether that file is still one of the
  stored variants. Files issued before 2026-12-19 are no longer on the server, so for those certificates the variants
  are later renderings; a copy of the original kept by its holder is still recognised by the browser check.
* The PDFs issued on 2026-12-18 (8) were lost; nothing here can bring them back.

## 6. Operator commands (audit F02, F14, F20)

Run them on the server, in this folder, with the service's `TRISAT_DATA_DIR`. There is no HTTP endpoint for them.

```bash
python admin.py show CODE
python admin.py revoke CODE --reason "Issued for the wrong session"
python admin.py link CODE
```

* A revocation is final. `/verify` shows its date and reason, and the PDF is no longer served.
* At start-up, files in the storage folder that belong to no certificate (a process killed while issuing) are moved to
  `orphans/`. Nothing is deleted: look at them and delete them yourself.
* Retention: certificates, their evidence and their PDFs are kept until the operator removes them; nothing expires on
  its own. The uploaded log itself is not stored, only its SHA-256 and the evidence taken from it.
* `python euspa_material.py FOLDER --ca CA_FOLDER` checks the key files against their publisher's certificates
  ([`docs/OSNMA_PROFILE.md`](../docs/OSNMA_PROFILE.md)). It changes nothing.

## 7. Tests

```bash
cd trisat_web
.venv/bin/python -m unittest discover -s tests
node --test tests/verify_page.test.cjs
npm run build
```
