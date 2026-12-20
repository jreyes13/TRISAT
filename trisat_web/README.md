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

Open `http://127.0.0.1:8096` in your browser and click **Generate Demo Certificate** to test:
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
```

### Important Note on FNMT Certificates
* **FNMT Personal Certificate (Persona Física):** Works technically for testing and development (`pyHanko` signs valid PAdES recognized by Adobe/VALIDe), but it signs with your personal name/NIF and is not intended for unattended server automation.
* **Production (eIDAS Automated):** Use an **Electronic Seal Certificate (Sello Electrónico)** (issued by FNMT or another EU QTSP) or connect `sign_pdf_pades()` in `certifier.py` to a QTSP REST API.

---

## 3. REST API

* `POST /api/v1/certify` — Issues a certificate from a TRISAT OS-NMA session JSON (requires `authenticated_sv_count >= 4`).
* `POST /api/v1/demo-certify` — Issues a sample certificate for testing.
* `GET /api/v1/verify/{csv_code}` — Returns official TRISAT registry metadata & `pdf_sha256`.
* `GET /api/v1/certificates/{csv_code}/pdf` — Downloads the generated PDF.
