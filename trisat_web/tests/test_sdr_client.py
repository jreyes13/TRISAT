"""The SDR's certification client against the real certifier over local HTTP (audit F17)."""

from __future__ import annotations

import importlib
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

WEB_DIR = Path(__file__).resolve().parents[1]
for folder in (WEB_DIR, WEB_DIR / "tests", WEB_DIR.parent):
    if str(folder) not in sys.path:
        sys.path.insert(0, str(folder))

import live_server  # noqa: E402

from trisat_sdr.certify_client import CertifierError, submit_certification  # noqa: E402

KEY = "local-test-key"


def _snapshot(source: str) -> dict:
    svids = [4, 9, 11, 24] if source == "live" else []
    return {
        "source": source,
        "pvt": {
            "valid_fix": True, "latitude_deg": 50.1, "longitude_deg": 14.4, "altitude_m": 250.0, "hdop": 0.9, "pdop": 1.5,
            "gst_wn": 1401, "gst_tow": 465514,
            "satellites": [{"svid": s, "constellation": "GALILEO", "cn0_dbhz": 40.0, "has_osnma": True} for s in svids],
        },
        "osnma": {
            "status": source, "pkid": 1, "dsm_kroot_ecdsa_verified": source == "live",
            "tesla_chain_verified": source == "live", "authenticated_svids": svids,
        },
    }


class SdrClientAgainstTheCertifier(unittest.TestCase):
    def setUp(self) -> None:
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        env = mock.patch.dict(os.environ, {"TRISAT_DATA_DIR": tmp.name, "TRISAT_CERTIFY_API_KEY": KEY})
        env.start()
        self.addCleanup(env.stop)
        os.environ.pop("TRISAT_P12_PATH", None)
        import server

        self.server = importlib.reload(server)
        running = live_server.running(self.server.app)
        self.base = running.__enter__()
        self.addCleanup(running.__exit__, None, None, None)

    def test_a_live_snapshot_is_issued_as_a_declared_position(self) -> None:
        issued = submit_certification(_snapshot("live"), certifier_url=self.base, api_key=KEY)
        self.assertEqual((issued["status"], issued["document_state"]), ("VALID", "draft"))
        self.assertEqual(issued["position_source"], "declared_by_client")
        record = live_server.get(f"{self.base}/api/v1/verify/{issued['csv_code']}").json()
        self.assertEqual((record["auth_sv_count"], record["location_detail"]), (4, "reduced"))
        self.assertIn("did not recompute", record["position_source_label"])

    def test_a_wrong_key_a_missing_key_and_a_simulated_snapshot_are_refused(self) -> None:
        with self.assertRaises(CertifierError) as caught:
            submit_certification(_snapshot("live"), certifier_url=self.base, api_key="wrong")
        self.assertEqual(caught.exception.status_code, 401)
        with self.assertRaises(CertifierError) as caught:
            submit_certification(_snapshot("simulated"), certifier_url=self.base, api_key=KEY)
        self.assertEqual(caught.exception.status_code, 422)
        os.environ.pop("TRISAT_CERTIFY_API_KEY")  # the certifier's default: this route is off
        with self.assertRaises(CertifierError) as caught:
            submit_certification(_snapshot("live"), certifier_url=self.base)
        self.assertEqual(caught.exception.status_code, 403)
        self.assertEqual(list(self.server.STORAGE_DIR.iterdir()), [])


if __name__ == "__main__":
    unittest.main()
