"""Regression tests for the certificate issuance rules (external audit, P0 findings F02 and F03).

- Single-position issuance trusts what the client declares, so it is disabled unless the
  operator sets TRISAT_CERTIFY_API_KEY, and its documents say the position is declared.
- Demo documents carry status DEMO, are never signed (even with a signer configured) and
  are labelled DEMO in the API and the PDF.
- Each language variant keeps the signature details of its own file.
"""

from __future__ import annotations

import importlib
import io
import os
import sys
import tempfile
import unittest
from pathlib import Path

WEB_DIR = Path(__file__).resolve().parents[1]
if str(WEB_DIR) not in sys.path:
    sys.path.insert(0, str(WEB_DIR))

from fastapi import HTTPException  # noqa: E402
from pyhanko.pdf_utils.reader import PdfFileReader  # noqa: E402


class _FakeRequest:
    base_url = "http://testserver/"


def _pdf_text(pdf_bytes: bytes) -> str:
    reader = PdfFileReader(io.BytesIO(pdf_bytes))
    page = reader.root["/Pages"]["/Kids"][0]
    contents = page["/Contents"]
    if isinstance(contents, list) or hasattr(contents, "__iter__") and not hasattr(contents, "data"):
        return b"".join(c.data for c in contents).decode("latin-1", "replace")
    return contents.data.decode("latin-1", "replace")


class IssuanceRulesTest(unittest.TestCase):
    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self._saved_env = {k: os.environ.get(k) for k in ("TRISAT_DATA_DIR", "TRISAT_CERTIFY_API_KEY", "TRISAT_P12_PATH")}
        os.environ["TRISAT_DATA_DIR"] = self._tmp.name
        os.environ.pop("TRISAT_CERTIFY_API_KEY", None)
        os.environ.pop("TRISAT_P12_PATH", None)
        import server

        self.server = importlib.reload(server)

    def tearDown(self) -> None:
        for key, value in self._saved_env.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value
        self._tmp.cleanup()

    def _declared_request(self, session_id: str = "field_session_1"):
        s = self.server
        return s.CertifyRequest(
            session_id=session_id,
            pvt=s.PvtData(latitude=50.08, longitude=14.42, altitude_m=250.0, gst_wn=1400, gst_tow=1000),
            osnma=s.OsnmaData(authenticated_sv_count=6),
        )

    def test_single_position_is_disabled_without_operator_key(self) -> None:
        with self.assertRaises(HTTPException) as ctx:
            self.server.certify(self._declared_request(), _FakeRequest(), x_trisat_key=None)
        self.assertEqual(ctx.exception.status_code, 403)
        self.assertEqual(list(self.server.STORAGE_DIR.iterdir()), [])

    def test_single_position_rejects_a_wrong_key(self) -> None:
        os.environ["TRISAT_CERTIFY_API_KEY"] = "operator-test-key"
        for wrong in (None, "", "operator-test-kez"):
            with self.assertRaises(HTTPException) as ctx:
                self.server.certify(self._declared_request(), _FakeRequest(), x_trisat_key=wrong)
            self.assertEqual(ctx.exception.status_code, 401)

    def test_single_position_with_key_is_labelled_declared(self) -> None:
        os.environ["TRISAT_CERTIFY_API_KEY"] = "operator-test-key"
        issued = self.server.certify(self._declared_request(), _FakeRequest(), x_trisat_key="operator-test-key")
        self.assertEqual(issued["status"], "VALID")
        self.assertFalse(issued["demo"])
        self.assertEqual(issued["position_source"], "declared_by_client")

        record = self.server.verify_csv(issued["csv_code"], _FakeRequest(), lang="en")
        self.assertEqual(record["position_source"], "declared_by_client")
        self.assertIn("did not recompute", record["position_source_label"])
        pdf_path, _, _ = self.server._get_or_create_lang_pdf(
            self._row(issued["csv_code"]), "en", _FakeRequest.base_url
        )
        text = _pdf_text(pdf_path.read_bytes())
        self.assertIn("Declared Position Record", text)
        self.assertNotIn("Authenticated Position Certificate", text)

    def test_client_cannot_pose_as_a_demo(self) -> None:
        os.environ["TRISAT_CERTIFY_API_KEY"] = "operator-test-key"
        with self.assertRaises(HTTPException) as ctx:
            self.server.certify(
                self._declared_request("trisat_demo_fake"), _FakeRequest(), x_trisat_key="operator-test-key"
            )
        self.assertEqual(ctx.exception.status_code, 422)

    def test_demo_is_never_valid_nor_signed(self) -> None:
        # Even with a signer path configured, a demo must not reach the signer.
        os.environ["TRISAT_P12_PATH"] = str(Path(self._tmp.name) / "would_be_production.p12")
        Path(os.environ["TRISAT_P12_PATH"]).write_bytes(b"not a real p12")
        issued = self.server.demo_certify(_FakeRequest())
        self.assertEqual(issued["status"], "DEMO")
        self.assertTrue(issued["demo"])
        self.assertFalse(issued["signature"]["signed"])
        self.assertEqual(issued["signature"]["mode"], "DEMO_UNSIGNED")

        for lang in ("en", "es", "fr", "it", "cs"):
            record = self.server.verify_csv(issued["csv_code"], _FakeRequest(), lang=lang)
            self.assertEqual(record["status"], "DEMO", lang)
            self.assertTrue(record["demo"], lang)
            self.assertFalse(record["signature"]["signed"], lang)

        pdf_path, _, _ = self.server._get_or_create_lang_pdf(self._row(issued["csv_code"]), "en", _FakeRequest.base_url)
        text = _pdf_text(pdf_path.read_bytes())
        self.assertIn("DEMO", text)
        self.assertIn("NOT A CERTIFICATE", text)

    def test_legacy_demo_row_reads_as_demo(self) -> None:
        # Demos issued before the DEMO status existed were stored as VALID.
        issued = self.server.demo_certify(_FakeRequest())
        with self.server.get_db() as conn:
            conn.execute("UPDATE certificates SET status = 'VALID' WHERE csv_code = ?", (issued["csv_code"],))
        record = self.server.verify_csv(issued["csv_code"], _FakeRequest(), lang="es")
        self.assertEqual(record["status"], "DEMO")
        self.assertTrue(record["demo"])

    def test_language_variant_keeps_its_own_signature_details(self) -> None:
        os.environ["TRISAT_CERTIFY_API_KEY"] = "operator-test-key"
        issued = self.server.certify(self._declared_request(), _FakeRequest(), x_trisat_key="operator-test-key")
        code = issued["csv_code"]
        first = self.server.verify_csv(code, _FakeRequest(), lang="es")
        second = self.server.verify_csv(code, _FakeRequest(), lang="es")
        self.assertEqual(first["signature"], second["signature"])
        self.assertEqual(first["pdf_sha256"], second["pdf_sha256"])
        self.assertTrue((self.server.STORAGE_DIR / f"{code}_es.sig.json").exists())

    def _row(self, code: str):
        with self.server.get_db() as conn:
            return conn.execute("SELECT * FROM certificates WHERE csv_code = ?", (code,)).fetchone()


if __name__ == "__main__":
    unittest.main()
