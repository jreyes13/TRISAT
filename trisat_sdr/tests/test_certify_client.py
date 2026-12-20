import json
import unittest
from unittest.mock import MagicMock, patch

from trisat_sdr.certify_client import (
    CertifierError,
    build_certify_payload,
    submit_certification,
)


def _sample_snapshot(*, source: str = "live", auth_svids=None) -> dict:
    if auth_svids is None:
        auth_svids = [4, 9, 11, 24]
    return {
        "source": source,
        "pvt": {
            "valid_fix": True,
            "latitude_deg": 40.416775,
            "longitude_deg": -3.703790,
            "altitude_m": 650.2,
            "hdop": 0.9,
            "pdop": 1.5,
            "gst_wn": 1401,
            "gst_tow": 465514,
            "satellites": [
                {"svid": 4, "constellation": "GALILEO", "cn0_dbhz": 44.2, "has_osnma": 4 in auth_svids},
                {"svid": 9, "constellation": "GALILEO", "cn0_dbhz": 41.8, "has_osnma": 9 in auth_svids},
                {"svid": 11, "constellation": "GALILEO", "cn0_dbhz": 39.6, "has_osnma": 11 in auth_svids},
                {"svid": 24, "constellation": "GALILEO", "cn0_dbhz": 42.1, "has_osnma": 24 in auth_svids},
                {"svid": 12, "constellation": "GPS", "cn0_dbhz": 43.0, "has_osnma": False},
            ],
        },
        "osnma": {
            "status": "simulated" if source == "simulated" else "live",
            "pkid": 1,
            "dsm_kroot_ecdsa_verified": source != "simulated",
            "tesla_chain_verified": source != "simulated",
            "authenticated_svids": auth_svids if source != "simulated" else [],
            "server_vs_gst_delta_ms": 1180,
        },
    }


class TestCertifyClient(unittest.TestCase):
    def test_simulated_snapshot_stays_honest(self):
        payload = build_certify_payload(_sample_snapshot(source="simulated"))
        self.assertEqual(payload["osnma"]["status"], "SIMULATED")
        self.assertEqual(payload["osnma"]["authenticated_sv_count"], 0)
        self.assertFalse(payload["osnma"]["tesla_root_verified"])
        self.assertTrue(all(not s["mac_verified"] for s in payload["osnma"]["satellites"]))

    def test_live_authenticated_snapshot_maps_fields(self):
        payload = build_certify_payload(_sample_snapshot(source="live", auth_svids=[4, 9, 11, 24]))
        self.assertEqual(payload["osnma"]["status"], "AUTHENTICATED")
        self.assertEqual(payload["osnma"]["authenticated_sv_count"], 4)
        self.assertTrue(payload["osnma"]["tesla_root_verified"])
        prns = [s["prn"] for s in payload["osnma"]["satellites"]]
        self.assertEqual(prns, ["E04", "E09", "E11", "E24"])
        self.assertTrue(all(s["mac_verified"] for s in payload["osnma"]["satellites"]))

    def test_no_valid_fix_raises_value_error(self):
        snap = _sample_snapshot(source="live")
        snap["pvt"]["valid_fix"] = False
        with self.assertRaises(ValueError):
            build_certify_payload(snap)

    @patch("trisat_sdr.certify_client.urlopen")
    def test_submit_certification_posts_to_api(self, mock_urlopen):
        mock_resp = MagicMock()
        mock_resp.read.return_value = json.dumps({"csv_code": "ABCD1234EFGH5678"}).encode("utf-8")
        mock_resp.__enter__.return_value = mock_resp
        mock_urlopen.return_value = mock_resp

        res = submit_certification(_sample_snapshot(source="live"), certifier_url="http://127.0.0.1:8096")
        self.assertEqual(res["csv_code"], "ABCD1234EFGH5678")
        req = mock_urlopen.call_args[0][0]
        self.assertEqual(req.full_url, "http://127.0.0.1:8096/api/v1/certify")
        self.assertEqual(req.get_method(), "POST")


if __name__ == "__main__":
    unittest.main()
