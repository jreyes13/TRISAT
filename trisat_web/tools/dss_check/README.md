# Validating the PDF signature with DSS (audit F15)

`certifier.py` signs with the PAdES sub-filter and records the profile as a target, "not validated". This tool asks an
independent validator: the European Commission's [DSS](https://github.com/esig/dss) library, version 6.5.2. It runs on
your computer. It sends no file anywhere and makes no AIA, CRL or OCSP request. The first run downloads DSS from Maven
Central.

```bash
./gradlew -q -p trisat_web/tools/dss_check run --args="TRUST_FOLDER SIGNED.pdf"
```

`TRUST_FOLDER` holds the root certificates to trust (`.crt`) of the signer and of the timestamp authority, and their
revocation lists (`.crl`). Run it outside the repository's folders: the report is written next to the PDF
(`SIGNED.pdf.dss.xml`) and names the signer.

## Results on 2026-12-21

PDFs signed by `certifier.sign_pdf_pades` with a throwaway test authority and a local test timestamp server:

| PDF | Revocation list | Profile found by DSS | Result |
| :--- | :--- | :--- | :--- |
| No timestamp | Clean | PAdES-BASELINE-B | TOTAL_PASSED |
| With timestamp | Clean | PAdES-BASELINE-T | TOTAL_PASSED, timestamp PASSED |
| Either | None | B or T | INDETERMINATE (no revocation data) |
| Either | Signer revoked | B or T | INDETERMINATE / REVOKED_NO_POE |
| One byte changed | Clean | PAdES-BASELINE-T | TOTAL_FAILED / HASH_FAILURE |

So the form of the signature is right.

On 2026-12-22 a PDF issued in production with the **real** certificate was checked in the same way, without revocation
lists: PAdES-BASELINE-T, `INDETERMINATE` (`CERTIFICATE_CHAIN_GENERAL_FAILURE`: no revocation data), timestamp
`INDETERMINATE` for the same reason. The issuing authority chains to a root that macOS trusts. Until it is repeated with the
authorities' current revocation lists, the web page and the PDF keep saying "not validated". The PDF holds
no revocation data (that would be B-LT), so a validator needs the authority's list.
