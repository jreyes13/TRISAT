"""Regression tests for the certificate issuance rules (external audit, P0 findings F02 and F03).

- Single-position issuance trusts what the client declares, so it is disabled unless the
  operator sets TRISAT_CERTIFY_API_KEY, and its documents say the position is declared.
- Demo documents carry status DEMO, are never signed (even with a signer configured) and
  are labelled DEMO in the API and the PDF.
- Each PDF variant (code, language, demo label) is registered once with its own hash, date and signature
  details, stays the same when the signing configuration changes, and a stored copy that no longer matches
  is reported and not served (F13, F14).
- A signature is described from the file (/SubFilter), never as a validated PAdES profile (F15).
"""

from __future__ import annotations

import importlib
import io
import json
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


def _make_test_p12(folder: Path) -> Path:
    """A throwaway self-signed signing certificate, only for these tests."""
    from datetime import datetime, timedelta, timezone

    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import ec
    from cryptography.hazmat.primitives.serialization import pkcs12
    from cryptography.x509.oid import NameOID

    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "TRISAT unit test signer")])
    now = datetime.now(timezone.utc)
    cert = (
        x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
        .serial_number(x509.random_serial_number()).not_valid_before(now - timedelta(days=1))
        .not_valid_after(now + timedelta(days=30))
        .add_extension(x509.KeyUsage(True, True, False, False, False, False, False, False, False), critical=True)
        .sign(key, hashes.SHA256())
    )
    path = folder / "unit_test_signer.p12"
    path.write_bytes(pkcs12.serialize_key_and_certificates(b"test", key, cert, None, serialization.BestAvailableEncryption(b"test")))
    return path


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
        self._saved_env = {
            k: os.environ.get(k)
            for k in ("TRISAT_DATA_DIR", "TRISAT_CERTIFY_API_KEY", "TRISAT_P12_PATH", "TRISAT_P12_PASS", "TRISAT_TSA_URL")
        }
        os.environ["TRISAT_DATA_DIR"] = self._tmp.name
        os.environ.pop("TRISAT_CERTIFY_API_KEY", None)
        os.environ.pop("TRISAT_P12_PATH", None)
        os.environ.pop("TRISAT_P12_PASS", None)
        os.environ.pop("TRISAT_TSA_URL", None)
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
        variant = self.server._get_or_create_variant(self._row(issued["csv_code"]), "en", _FakeRequest.base_url)
        text = _pdf_text(variant["path"].read_bytes())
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

        variant = self.server._get_or_create_variant(self._row(issued["csv_code"]), "en", _FakeRequest.base_url)
        text = _pdf_text(variant["path"].read_bytes())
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

    def test_public_verify_shows_a_rounded_location_without_track_or_session(self) -> None:
        # Audit F16: anyone with the code can open /verify; the exact data stays in the PDF.
        os.environ["TRISAT_CERTIFY_API_KEY"] = "operator-test-key"
        req = self._declared_request(session_id="s22_20261217_195047Z")
        req.pvt.latitude, req.pvt.longitude, req.pvt.altitude_m = 50.087654, 14.421234, 247.0
        code = self.server.certify(req, _FakeRequest(), x_trisat_key="operator-test-key")["csv_code"]
        record = self.server.verify_csv(code, _FakeRequest(), lang="en")
        self.assertNotIn("session_id", record)
        self.assertEqual((record["latitude"], record["longitude"], record["altitude_m"]), (50.09, 14.42, 200))
        self.assertEqual(record["location_detail"], "reduced")
        # The PDF keeps the exact position for the holder
        pdf = self.server._get_or_create_variant(self._row(code), "en", _FakeRequest.base_url)["path"].read_bytes()
        self.assertIn("50.087654", _pdf_text(pdf))

        fixes = [
            {"lat": 50.0870, "lon": 14.4210, "utc_s": 0, "cls": "authenticated"},
            {"lat": 50.0960, "lon": 14.4210, "utc_s": 1, "cls": "authenticated"},
        ]
        evidence = json.loads(self._row(code)["evidence_json"])
        evidence.update(kind="TRAJECTORY", fixes=fixes, receiver_track=fixes)
        with self.server.get_db() as conn:
            conn.execute("UPDATE certificates SET evidence_json = ? WHERE csv_code = ?", (json.dumps(evidence), code))
        traj = self.server.verify_csv(code, _FakeRequest(), lang="en")
        for key in ("fixes", "receiver_track", "session_id"):
            self.assertNotIn(key, traj)
        self.assertEqual(traj["track_summary"], {"fix_count": 2, "extent_m": 1000})
        self.assertEqual(traj["latitude"], 50.09)

    def test_an_uncertain_upload_can_be_checked_by_the_log_hash(self) -> None:
        # Audit F29: after a lost answer the page asks by the log's SHA-256 before uploading again.
        code = self._issue_declared()
        log_hash = "ab" * 32
        evidence = json.loads(self._row(code)["evidence_json"])
        evidence.update(kind="TRAJECTORY", log_sha256=log_hash)
        with self.server.get_db() as conn:
            conn.execute("UPDATE certificates SET evidence_json = ? WHERE csv_code = ?", (json.dumps(evidence), code))
        found = self.server.certificates_for_log(log_hash.upper())["certificates"]
        self.assertEqual([c["csv_code"] for c in found], [code])
        self.assertEqual(self.server.certificates_for_log("cd" * 32)["certificates"], [])
        with self.assertRaises(self.server.HTTPException):
            self.server.certificates_for_log("not-a-hash")

    def test_a_log_over_the_size_budget_is_refused_before_parsing(self) -> None:
        # Audit F32: the upload is read up to the budget, never in full
        import io
        from unittest import mock

        big = mock.Mock()
        big.file = io.BytesIO(b"x" * 2049)
        with mock.patch.object(self.server, "MAX_TRAJECTORY_LOG_BYTES", 2048), \
                mock.patch.object(self.server, "parse_trajectory_log") as parse:
            with self.assertRaises(self.server.HTTPException) as caught:
                self.server.certify_trajectory(_FakeRequest(), file=big, lang="en", verify_base_url=None)
        self.assertEqual(caught.exception.status_code, 413)
        parse.assert_not_called()

    def test_pdf_maps_ask_no_tile_server_unless_the_operator_allows_it(self) -> None:
        import certifier
        from unittest import mock

        os.environ.pop("TRISAT_MAP_TILES", None)
        with mock.patch.object(certifier.urllib.request, "urlopen") as urlopen:
            self.assertIsNone(certifier._fetch_osm_tile(17, 70000, 44000))
            certifier._render_map_image(50.0876, 14.4212, 5.0)
            urlopen.assert_not_called()

    def _issue_declared(self) -> str:
        os.environ["TRISAT_CERTIFY_API_KEY"] = "operator-test-key"
        return self.server.certify(self._declared_request(), _FakeRequest(), x_trisat_key="operator-test-key")["csv_code"]

    def test_variants_stay_stable_when_the_signing_configuration_changes(self) -> None:
        # F13: issued unsigned; signer enabled, then disabled again. Each variant keeps what it was made with.
        code = self._issue_declared()
        en = self.server.verify_csv(code, _FakeRequest(), lang="en")
        self.assertFalse(en["signature"]["signed"])
        self.assertEqual(en["pdf_variant"]["hash_source"], "issued")

        os.environ["TRISAT_P12_PATH"] = str(_make_test_p12(Path(self._tmp.name)))
        os.environ["TRISAT_P12_PASS"] = "test"
        try:
            es1 = self.server.verify_csv(code, _FakeRequest(), lang="es")
            es2 = self.server.verify_csv(code, _FakeRequest(), lang="es")
            self.assertTrue(es1["signature"]["signed"])
            self.assertEqual(es1["signature"], es2["signature"])
            self.assertEqual(es1["pdf_sha256"], es2["pdf_sha256"])
            self.assertEqual(es1["pdf_variant"], es2["pdf_variant"])
            # The English file made before the signer existed is still the unsigned one
            self.assertEqual(self.server.verify_csv(code, _FakeRequest(), lang="en")["pdf_sha256"], en["pdf_sha256"])
        finally:
            os.environ.pop("TRISAT_P12_PATH", None)
            os.environ.pop("TRISAT_P12_PASS", None)

        es3 = self.server.verify_csv(code, _FakeRequest(), lang="es")
        self.assertEqual(es3["signature"], es1["signature"])
        self.assertEqual(es3["pdf_sha256"], es1["pdf_sha256"])
        fr = self.server.verify_csv(code, _FakeRequest(), lang="fr")
        self.assertFalse(fr["signature"]["signed"])
        by_lang = {v["lang"]: v for v in fr["pdf_variants"]}
        self.assertEqual(set(by_lang), {"en", "es", "fr"})
        self.assertEqual(by_lang["es"]["pdf_sha256"], es1["pdf_sha256"])
        self.assertTrue(by_lang["es"]["signed"])

    def test_a_stored_copy_that_changed_is_reported_and_not_served(self) -> None:
        # F14: the registered hash is the reference; the stored copy is compared with it on every lookup
        code = self._issue_declared()
        es = self.server.verify_csv(code, _FakeRequest(), lang="es")
        self.assertEqual(es["pdf_variant"]["stored_copy"], "MATCH")
        self.server.download_pdf(code, _FakeRequest(), lang="es")

        path = self.server.STORAGE_DIR / f"{code}_es.pdf"
        path.write_bytes(path.read_bytes() + b"\n% altered copy\n")
        again = self.server.verify_csv(code, _FakeRequest(), lang="es")
        self.assertEqual(again["pdf_sha256"], es["pdf_sha256"])
        self.assertEqual(again["pdf_variant"]["stored_copy"], "MISMATCH")
        with self.assertRaises(HTTPException) as ctx:
            self.server.download_pdf(code, _FakeRequest(), lang="es")
        self.assertEqual(ctx.exception.status_code, 409)
        # The other language is not affected
        self.assertEqual(self.server.verify_csv(code, _FakeRequest(), lang="en")["pdf_variant"]["stored_copy"], "MATCH")

    def test_files_from_before_the_registry_are_registered_honestly(self) -> None:
        code = self._issue_declared()
        with self.server.get_db() as conn:
            conn.execute("DELETE FROM pdf_variants WHERE csv_code = ?", (code,))
        # The issued file keeps the issue hash and date; another older file gets its own hash, marked as such
        it_path = self.server.STORAGE_DIR / f"{code}_it.pdf"
        it_path.write_bytes(b"%PDF-1.7 older Italian copy")
        self.server._sig_sidecar(it_path).write_text('{"signed": false, "mode": "UNSIGNED_PREVIEW"}', encoding="utf-8")
        en = self.server.verify_csv(code, _FakeRequest(), lang="en")
        self.assertEqual(en["pdf_variant"]["hash_source"], "issued")
        self.assertEqual(en["pdf_sha256"], self._row(code)["pdf_sha256"])
        self.assertEqual(en["pdf_variant"]["created_at_utc"], self._row(code)["issued_at_utc"])
        it = self.server.verify_csv(code, _FakeRequest(), lang="it")
        self.assertEqual(it["pdf_variant"]["hash_source"], "first_lookup")
        self.assertFalse(it["signature"]["signed"])

    def test_the_issue_hash_stays_checkable_when_the_issued_file_is_gone(self) -> None:
        # Files issued before 2026-12-19 were lost on the server: the variants made later are new renderings,
        # but the SHA-256 recorded at issue is still given, so a holder's copy of the original can be checked.
        code = self._issue_declared()
        issued_hash = self._row(code)["pdf_sha256"]
        self.assertTrue(self.server.verify_csv(code, _FakeRequest(), lang="en")["issued_pdf_stored"])
        with self.server.get_db() as conn:
            conn.execute("DELETE FROM pdf_variants WHERE csv_code = ?", (code,))
        (self.server.STORAGE_DIR / f"{code}_en.pdf").unlink()
        record = self.server.verify_csv(code, _FakeRequest(), lang="en")
        self.assertEqual(record["issued_pdf_sha256"], issued_hash)
        self.assertFalse(record["issued_pdf_stored"])

    def test_signature_is_described_from_the_file_not_as_a_validated_profile(self) -> None:
        # F15
        import certifier

        os.environ["TRISAT_P12_PATH"] = str(_make_test_p12(Path(self._tmp.name)))
        os.environ["TRISAT_P12_PASS"] = "test"
        try:
            code = self._issue_declared()
        finally:
            os.environ.pop("TRISAT_P12_PATH", None)
            os.environ.pop("TRISAT_P12_PASS", None)
        record = self.server.verify_csv(code, _FakeRequest(), lang="en")
        pdf = (self.server.STORAGE_DIR / f"{code}_en.pdf").read_bytes()
        self.assertEqual(certifier.pdf_signature_subfilters(pdf), ["ETSI.CAdES.detached"])
        self.assertEqual(record["signature"]["mode"], "PDF_SIGNED")
        self.assertFalse(record["signature"]["profile_validated"])
        self.assertEqual(record["signature"]["target_profile"], "PAdES-B-B")
        self.assertIn("ETSI.CAdES.detached, no timestamp", record["signature_label"])
        self.assertIn("not checked by an independent validator", record["signature_label"])
        self.assertNotIn(b"eIDAS PAdES", pdf)
        # A file signed before this change: its own /SubFilter is reported, whatever the stored mode said
        legacy = certifier.describe_signature(
            {"signed": True, "mode": "PADES_WITH_TSA", "tsa_url": "http://tsa"}, b"<< /SubFilter /adbe.pkcs7.detached >>"
        )
        self.assertIn("adbe.pkcs7.detached, with an RFC 3161 timestamp", legacy)

    def _row(self, code: str):
        with self.server.get_db() as conn:
            return conn.execute("SELECT * FROM certificates WHERE csv_code = ?", (code,)).fetchone()


if __name__ == "__main__":
    unittest.main()
