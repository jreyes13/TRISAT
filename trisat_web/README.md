# TRISAT Web Certification & Verification Portal (`trisat_web`)

Standalone web landing page (all 24 official EU languages), QR/CSV verification portal, and eIDAS PAdES PDF certification microservice for TRISAT.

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

## 2. Signing with FNMT / eIDAS (PAdES + RFC 3161)

Set environment variables before starting `uvicorn`:

```bash
export TRISAT_P12_PATH="/path/to/your_certificate.p12"
export TRISAT_P12_PASS="your_p12_password"
# Optional RFC 3161 Time Stamping Authority (TSA):
export TRISAT_TSA_URL="http://timestamp.digicert.com"
# Optional: enable POST /api/v1/certify (declared positions) for a trusted client only
export TRISAT_CERTIFY_API_KEY="a long random value"
# Optional: where the database and PDFs live (default: this folder)
export TRISAT_DATA_DIR="/var/lib/trisat-certifier"
```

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
* `GET /api/v1/verify/{csv_code}` — Returns the registry metadata, `status` (`VALID`, `REVOKED` or `DEMO`), `demo`, `position_source`, the signature details of the requested language variant and its `pdf_sha256`. Demos issued before 2026-12-21 (stored as `VALID`, `session_id` starting with `trisat_demo_`) are reported as `DEMO`.
* `GET /api/v1/certificates/{csv_code}/pdf` — Downloads the generated PDF.
