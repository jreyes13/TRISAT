"""Unit tests for TRISAT trajectory log parsing, server-side OSNMA verification, I/NAV ephemeris decoding, and fix classes."""

from __future__ import annotations

import hashlib
import io
import math
import sys
import unittest
from unittest import mock
from dataclasses import replace
from datetime import datetime
from pathlib import Path

WEB_DIR = Path(__file__).resolve().parents[1]
ROOT_DIR = WEB_DIR.parent
FIXTURES_DIR = ROOT_DIR / "testdata" / "osnma"  # shared captures, inventory in testdata/README.md (audit F38)

if str(WEB_DIR) not in sys.path:
    sys.path.insert(0, str(WEB_DIR))

from pyhanko.pdf_utils.reader import PdfFileReader  # noqa: E402

import certifier  # noqa: E402
import osnma_verifier as ov  # noqa: E402
import trajectory  # noqa: E402


def _build_page_bytes_29_30_32(word_bytes: bytes) -> tuple[str, str, str]:
    assert len(word_bytes) == 16

    def put_bit(buf: bytearray, idx: int, val: int) -> None:
        if val:
            buf[idx >> 3] |= 1 << (7 - (idx & 7))

    def get_bit(buf: bytes, idx: int) -> int:
        return (buf[idx >> 3] >> (7 - (idx & 7))) & 1

    b29 = bytearray(29)
    put_bit(b29, 0, 0)
    put_bit(b29, 1, 0)
    for i in range(112):
        put_bit(b29, 2 + i, get_bit(word_bytes, i))
    put_bit(b29, 114, 1)
    put_bit(b29, 115, 0)
    for i in range(16):
        put_bit(b29, 116 + i, get_bit(word_bytes, 112 + i))

    b30 = bytearray(30)
    put_bit(b30, 0, 0)
    put_bit(b30, 1, 0)
    for i in range(112):
        put_bit(b30, 2 + i, get_bit(word_bytes, i))
    put_bit(b30, 120, 1)
    put_bit(b30, 121, 0)
    for i in range(16):
        put_bit(b30, 122 + i, get_bit(word_bytes, 112 + i))

    b32_msb = bytearray(32)
    put_bit(b32_msb, 0, 0)
    put_bit(b32_msb, 1, 0)
    for i in range(112):
        put_bit(b32_msb, 2 + i, get_bit(word_bytes, i))
    put_bit(b32_msb, 128, 1)
    put_bit(b32_msb, 129, 0)
    for i in range(16):
        put_bit(b32_msb, 130 + i, get_bit(word_bytes, 112 + i))
    b32 = bytearray(32)
    for w in range(8):
        for k in range(4):
            b32[w * 4 + k] = b32_msb[w * 4 + 3 - k]

    return b29.hex().upper(), b30.hex().upper(), b32.hex().upper()


def _replay_fixture(csv_path: Path, clock_offset_s: float = 0.0) -> ov.OsnmaLiveVerifier:
    anchors = ov.load_euspa_trust_anchors()
    verifier = ov.OsnmaLiveVerifier(anchors, clock_offset_s=clock_offset_s)
    for line in csv_path.read_text(encoding="utf-8").splitlines():
        if not line or line.startswith("#"):
            continue
        ts_s, sv_s, hx = line.split(",")[:3]
        utc_s = datetime.fromisoformat(ts_s.replace("Z", "+00:00")).timestamp() if ts_s.endswith("Z") else int(ts_s) / 1000.0
        page = ov.parse_inav_page(int(sv_s), hx)
        if page is not None:
            verifier.ingest(page, utc_s)
    return verifier



def _fixture_inav_lines(header: str = "# TRISAT Android 2.5.3") -> tuple[list[str], str]:
    """A session log made of the REAL [INAV] pages of zedf9p_e1b_sfrbx_live.csv; returns the lines and the last time."""
    lines = [header]
    last_ts = ""
    for row in (FIXTURES_DIR / "zedf9p_e1b_sfrbx_live.csv").read_text(encoding="utf-8").splitlines():
        if not row or row.startswith("#"):
            continue
        ms_s, sv_s, hx = row.split(",")[:3]
        ts_iso = datetime.utcfromtimestamp(int(ms_s) / 1000.0).strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z"
        lines.append(f"{ts_iso} [INAV] E{int(sv_s):02d} GAL_E1 WT1 CRC OK {hx}")
        last_ts = ts_iso
    return lines, last_ts


class TestTrajectory(unittest.TestCase):
    def test_inav_word_from_29_30_32_byte_layouts(self):
        sample_word = bytes.fromhex("04AABBCCDDEEFF001122334455667788")
        h29, h30, h32 = _build_page_bytes_29_30_32(sample_word)
        self.assertEqual(trajectory.inav_word_from_page(h29), sample_word)
        self.assertEqual(trajectory.inav_word_from_page(h30), sample_word)
        self.assertEqual(trajectory.inav_word_from_page(h32), sample_word)
        self.assertIsNone(trajectory.inav_word_from_page("DEADBEEF"))

    def test_satellite_position_galileo_orbit_and_eccentric_e14(self):
        nominal = trajectory.GalileoEphemeris(
            svid=2, iod_nav=10, toe=400000.0, m0=0.5, e=0.0003, sqrt_a=5440.6,
            omega0=1.0, i0=math.radians(56.0), omega=0.2, idot=0.0, omega_dot=-5e-9,
            delta_n=3e-9, cuc=0.0, cus=0.0, crc=0.0, crs=0.0, cic=0.0, cis=0.0, healthy=True,
        )
        x, y, z = trajectory.satellite_position(nominal, 400300.0)
        r_km = math.sqrt(x * x + y * y + z * z) / 1000.0
        self.assertAlmostEqual(r_km, 29600.0, delta=60.0)

        ecc = trajectory.GalileoEphemeris(
            svid=14, iod_nav=11, toe=400000.0, m0=0.0, e=0.162, sqrt_a=5290.0,
            omega0=1.0, i0=math.radians(50.0), omega=0.2, idot=0.0, omega_dot=-5e-9,
            delta_n=3e-9, cuc=0.0, cus=0.0, crc=0.0, crs=0.0, cic=0.0, cis=0.0, healthy=False,
        )
        ex, ey, ez = trajectory.satellite_position(ecc, 400000.0)
        er_km = math.sqrt(ex * ex + ey * ey + ez * ez) / 1000.0
        self.assertTrue(22000.0 < er_km < 34000.0)

        rx = trajectory.geodetic_to_ecef(50.0, 14.4, 250.0)
        az, el = trajectory.azimuth_elevation(rx, 50.0, 14.4, (x, y, z))
        self.assertTrue(0.0 <= az < 360.0)
        self.assertTrue(-90.0 <= el <= 90.0)

    def test_fix_classification_rules(self):
        self.assertEqual(trajectory.classify_fix("FIX 50,14,200 · PDOP 3.2 · residual check passed", 3.2), "authenticated")
        self.assertEqual(trajectory.classify_fix("FIX 50,14,200 · approximate (weak signals) · PDOP 4.0", 4.0), "approximate")
        self.assertEqual(trajectory.classify_fix("FIX 50,14,200 · PDOP 12.5 · no redundancy", 12.5), "weak-geometry")
        self.assertEqual(trajectory.classify_fix("FIX 50,14,200 · PDOP 2.1 · residual check AMBIGUOUS · alternative fit 92.5 m away", 2.1), "ambiguous")
        self.assertEqual(trajectory.classify_fix("FIX 50,14,200 · PDOP 2.1 · no redundancy to check residuals", 2.1), "authenticated")
        self.assertEqual(trajectory.classify_fix("FIX 50,14,200 · PDOP 3.0 · residual check FAILED", 3.0), "inconsistent")
        # Apps log PDOP rounded up to hundredths (audit F09): 10.00 is the last green value
        self.assertEqual(trajectory.classify_fix("FIX 50,14,200 · PDOP 10.00 · residual check passed", 10.00), "authenticated")
        self.assertEqual(trajectory.classify_fix("FIX 50,14,200 · PDOP 10.01 · residual check passed", 10.01), "weak-geometry")

    def test_euspa_anchors_and_all_three_capture_fixtures(self):
        anchors = ov.load_euspa_trust_anchors()
        self.assertTrue(anchors.merkle_verified)
        self.assertEqual(anchors.public_key_id, 2)

        v1 = _replay_fixture(FIXTURES_DIR / "zedf9p_e1b_sfrbx_live.csv", clock_offset_s=-7.7)
        self.assertTrue(v1.has_verified_kroot)
        self.assertGreaterEqual(v1.verified_tesla_keys, 7)
        self.assertGreaterEqual(v1.verified_tags, 20)
        self.assertEqual(v1.failed_tags, 0)

        v2 = _replay_fixture(FIXTURES_DIR / "s22_zedf9p_inav_e18_dummy_tags.csv")
        self.assertTrue(v2.has_verified_kroot)
        self.assertEqual(v2.verified_tags, 51)
        self.assertEqual(v2.failed_tags, 0)
        self.assertNotIn(18, v2.sat_auth_history)

        v3 = _replay_fixture(FIXTURES_DIR / "s22_zedf9p_e1b_inav_slowmac.csv")
        self.assertTrue(v3.has_verified_kroot)
        self.assertEqual(v3.verified_tags, 97)
        self.assertEqual(v3.verified_slow_mac_tags, 17)
        self.assertEqual(v3.failed_tags, 0)

    def _replay_losing(self, lost, clock_offset_s: float = -7.7, tamper: bool = False, early=lambda svid, slot: False) -> ov.OsnmaLiveVerifier:
        """The ZED-F9P capture, warm start, without the pages for which lost(svid, page slot) is true; those of early(...) also arrive one page before."""
        anchors = ov.load_euspa_trust_anchors()
        rows = [r.split(",") for r in (FIXTURES_DIR / "zedf9p_e1b_sfrbx_live.csv").read_text().splitlines() if r and r[0] != "#"]
        pages = [(int(t) / 1000.0, ov.parse_inav_page(int(sv), hx)) for t, sv, hx in (r[:3] for r in rows)]
        full = ov.OsnmaLiveVerifier(anchors, clock_offset_s=-7.7)
        starts = [full.ingest(page, at) for at, page in pages]
        v = ov.OsnmaLiveVerifier(anchors, clock_offset_s=clock_offset_s)
        self.assertTrue(v.restore_dsm_kroot(full.active_dsm_kroot, pages[0][0]))
        for (at, page), start in zip(pages, starts):
            if start is not None and lost(page.svid, start % 30 // 2):
                continue
            if tamper and page.svid == 3 and page.word_type == 1:
                page = replace(page, data128=page.data128[:6] + bytes([page.data128[6] ^ 1]) + page.data128[7:])
            if start is not None and early(page.svid, start % 30 // 2):
                v.ingest(page, at - 2)
            v.ingest(page, at)
        return v

    @staticmethod
    def _slot_13_or_14(svid: int, slot: int) -> bool:
        """Both slots carry part of the key and no ephemeris word: each satellite loses one, so none is ever complete."""
        return slot == 13 + (3, 5, 13, 15, 23, 27).index(svid) % 2 if svid in (3, 5, 13, 15, 23, 27) else slot == 13

    def test_incomplete_subframes_authenticate_with_pieces_of_several_satellites(self):
        v = self._replay_losing(self._slot_13_or_14)
        self.assertEqual(v.assembled_subframes, 0)
        self.assertGreaterEqual(v.verified_tesla_keys, 5)
        self.assertGreater(v.verified_tags, 0)
        self.assertEqual((v.failed_tags, v.rejected_tesla_keys), (0, 0))

    def test_no_key_when_every_satellite_lacks_the_same_key_page(self):
        v = self._replay_losing(lambda svid, slot: slot == 12)
        self.assertEqual((v.verified_tesla_keys, v.verified_tags, v.failed_tags, v.rejected_tesla_keys), (0, 0, 0, 0))

    def test_incomplete_subframes_never_authenticate_tampered_data(self):
        v = self._replay_losing(self._slot_13_or_14, tamper=True)
        self.assertGreater(v.verified_tags, 0)
        self.assertNotIn(3, v.sat_auth_history)
        self.assertGreater(v.inconclusive_tags, 0)
        self.assertEqual(v.failed_tags, 0)
        # With complete subframes the same change is a failure
        self.assertGreater(self._replay_losing(lambda svid, slot: False, tamper=True).failed_tags, 0)

    def test_incomplete_subframes_replayed_late_are_not_authenticated(self):
        v = self._replay_losing(self._slot_13_or_14, clock_offset_s=600.0)
        self.assertEqual((v.verified_tesla_keys, v.verified_tags), (0, 0))

    def test_page_in_the_slot_of_a_lost_one_is_no_alarm(self):
        # Slot 11 (word type 3, which has no time of its own) also delivered at the time of the lost slot 10
        def replay():
            return self._replay_losing(lambda svid, slot: svid == 3 and slot == 10, early=lambda svid, slot: svid == 3 and slot == 11)

        v = replay()
        self.assertGreater(v.verified_tags, 0)
        self.assertEqual((v.failed_tags, v.rejected_tesla_keys), (0, 0))
        with mock.patch.object(ov, "_NOMINAL_SLOTS", {}):
            v = replay()
        self.assertGreater(v.failed_tags + v.rejected_tesla_keys, 0)

    def test_refuses_simulated_or_unverified_kroot(self):
        sim_log = (
            b"# TRISAT Android 2.5.2\n"
            b"2026-12-18T10:00:00.000Z [INAV-SIMULATED] E02 GAL_E1 WT1 CRC OK 00\n"
            b"2026-12-18T10:00:01.000Z [AUTH-PVT] FIX 50.0,14.4,200.0 \xc2\xb7 4 SVs E02,E10,E11,E25 \xc2\xb7 PDOP 3.0\n"
        )
        with self.assertRaises(ValueError):
            trajectory.parse_trajectory_log(sim_log)

        # App claims KrootVerified and AUTH-PVT FIX, but there are no [INAV] pages -> server MUST refuse
        lying_log = (
            "# TRISAT Android 2.5.2\n"
            "2026-12-18T10:00:00.000Z [OSNMA] KrootVerified: forged\n"
            "2026-12-18T10:00:01.000Z [AUTH-PVT] FIX 50.0,14.4,200.0 · 4 SVs E02,E10,E11,E25 · PDOP 3.0\n"
        ).encode("utf-8")
        with self.assertRaises(ValueError):
            trajectory.parse_trajectory_log(lying_log)

    def test_weak_signals_used_make_the_fix_approximate(self):
        """Audit F11: classify from the signals each fix used, not from the floor the app had selected."""
        lines, last_ts = _fixture_inav_lines()
        sats = "4 SVs E03,E05,E13,E27 · PDOP 3.2 · residual check passed"
        lines.append(f"{last_ts} [AUTH-PVT] FIX 50.1000,14.4000,250.0 · {sats} · min C/N0 30 dB-Hz")
        lines.append(f"{last_ts} [AUTH-PVT] FIX 50.1000,14.4000,250.0 · {sats} · min C/N0 30 dB-Hz · weak signals used: E05")
        # An older app: the floor only in its settings, so a fix below 35 dB-Hz cannot be shown green
        lines.append(f"{last_ts} [SYS] [AUTH-PVT] Weak-signal mode on: minimum E1 C/N0 30 dB-Hz")
        lines.append(f"{last_ts} [AUTH-PVT] FIX 50.1000,14.4000,250.0 · {sats}")
        ev = trajectory.parse_trajectory_log("\n".join(lines).encode("utf-8"), clock_offset_s=-7.7)
        self.assertEqual([f["cls"] for f in ev["fixes"]], ["authenticated", "approximate", "approximate"])
        self.assertEqual(ev["fixes"][1]["weak_svids"], ["E05"])
        self.assertEqual(ev["cno_floors_dbhz"], [30])
        self.assertEqual(ev["cno_floor_per_fix_count"], 2)
        self.assertEqual(ev["cno_floor_from_settings_count"], 1)
        self.assertEqual(ev["weak_signal_fix_count"], 1)
        text = certifier._cno_floor_text(ev)
        self.assertIn("Floor 30 dB-Hz", text)
        self.assertIn("1 fix(es) used signals below 35 dB-Hz", text)
        self.assertIn("1 fix(es) from an older app", text)
        self.assertIn("not recorded", certifier._cno_floor_text({}))

    def test_the_tag_age_limit_is_300_s_included(self):
        """Audit F07: the same position 299, 300 and 301 s after the oldest of its satellites' last tags."""
        lines, last_ts = _fixture_inav_lines()
        sats = "4 SVs E03,E05,E13,E27 · PDOP 3.2 · residual check passed"
        green = f"{last_ts} [AUTH-PVT] FIX 50.1000,14.4000,250.0 · {sats}"

        def stamp(utc_s: float) -> str:
            return datetime.utcfromtimestamp(round(utc_s, 3)).strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z"

        def parse(*extra: str) -> dict:
            return trajectory.parse_trajectory_log("\n".join(lines + [green, *extra]).encode("utf-8"), clock_offset_s=-7.7)

        seen = []
        real = ov.OsnmaLiveVerifier.last_sv_authentication_s
        with mock.patch.object(ov.OsnmaLiveVerifier, "last_sv_authentication_s",
                               lambda self, sv, utc_s: seen.append(real(self, sv, utc_s)) or seen[-1]):
            parse()
        oldest_s = min(seen)
        ev = parse(*(f"{stamp(oldest_s + age)} [AUTH-PVT] FIX 50.1000,14.4000,250.0 · {sats}" for age in (299, 300, 301)))
        self.assertEqual([f["cls"] for f in ev["fixes"][1:]], ["authenticated", "authenticated", "auth-earlier"])
        self.assertEqual(ev["auth_earlier_count"], 1)
        self.assertAlmostEqual(ev["auth_earlier_max_age_s"], 301, delta=0.2)
        self.assertEqual(ev["unauthenticated_count"], 0)

    def test_server_recomputes_from_real_inav_fixture_and_builds_pdf(self):
        # Build a synthetic session log using REAL [INAV] pages from zedf9p_e1b_sfrbx_live.csv
        lines, last_ts = _fixture_inav_lines()
        # Append an AUTH-PVT FIX at the end (using SVs authenticated in the capture: E03,E05,E13,E27)
        lines.append(f"{last_ts} [AUTH-PVT] FIX 50.1000,14.4000,250.0 · 4 SVs E03,E05,E13,E27 · PDOP 3.2 · residual check passed")
        # Audit F07: the same satellites 301 s later (last tag more than 300 s old, ephemeris still valid), and a
        # satellite with no verified tag at all, are kept apart from inconsistent ranges
        later = datetime.utcfromtimestamp(datetime.fromisoformat(last_ts.replace("Z", "+00:00")).timestamp() + 301)
        later_ts = later.strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z"
        lines.append(f"{later_ts} [AUTH-PVT] FIX 50.1000,14.4000,250.0 · 4 SVs E03,E05,E13,E27 · PDOP 3.2 · residual check passed")
        lines.append(f"{later_ts} [AUTH-PVT] FIX 50.1000,14.4000,250.0 · 4 SVs E03,E05,E13,E35 · PDOP 3.2 · residual check passed")
        raw = "\n".join(lines).encode("utf-8")

        ev = trajectory.parse_trajectory_log(raw, clock_offset_s=-7.7)
        self.assertTrue(ev["server_verified"])
        self.assertEqual(ev["log_sha256"], hashlib.sha256(raw).hexdigest())
        self.assertTrue(ev["kroot_verified"])
        self.assertGreaterEqual(ev["tags_authenticated"], 20)
        self.assertEqual(ev["auth_fix_count"], 1)
        # Four satellites: green, but counted as not cross-checked
        self.assertEqual(ev["auth_fix_unchecked_count"], 1)
        self.assertEqual(ev["auth_fix_cross_checked_count"], 0)
        self.assertIn("0 of 1 authenticated fixes cross-checked", certifier._redundancy_text(ev))
        self.assertEqual(ev["auth_fix_limited_check_count"], 0)
        # Audit F05: a fix with five satellites is counted apart, and the PDF and the page say what that means
        limited = certifier._redundancy_text({"auth_fix_count": 9, "auth_fix_unchecked_count": 2, "auth_fix_limited_check_count": 3})
        self.assertIn("4 of 9 authenticated fixes cross-checked (6+ satellites); 3 with 5 satellites, limited check", limited)
        self.assertIn("100 m can go unnoticed", limited)
        self.assertIn("not recorded", certifier._redundancy_text({"auth_fix_count": 3}))
        self.assertEqual([f["cls"] for f in ev["fixes"]], ["authenticated", "auth-earlier", "unauthenticated"])
        self.assertEqual(ev["auth_earlier_count"], 1)
        self.assertEqual(ev["unauthenticated_count"], 1)
        self.assertGreater(ev["auth_earlier_max_age_s"], 300)
        self.assertLess(ev["auth_earlier_max_age_s"], 4 * 3600)
        self.assertEqual(ev["server_overrides"], 2)
        self.assertIn("1 fix(es) used an ephemeris authenticated earlier", certifier._tag_age_text(ev))
        self.assertIn("1 fix(es) used a satellite with no verified tag", certifier._tag_age_text(ev))

        # A log without [CLOCK] lines (older apps) says so instead of looking like a good clock
        self.assertEqual(ev["log_clock"], {"recorded": False, "sources": [], "max_uncertainty_s": None, "max_offset_s": None, "jumps": 0})

        pdf = certifier.build_trajectory_pdf(ev, "TRAJTEST12345678", "https://trisat.jreyes13.net/verify/TRAJTEST12345678", "a" * 64)
        reader = PdfFileReader(io.BytesIO(pdf))
        self.assertEqual(len(reader.root["/Pages"]["/Kids"]), 1)
        # The QR and the printed address open the certificate's page
        links = [a.get_object()["/A"]["/URI"] for a in reader.root["/Pages"]["/Kids"][0]["/Annots"]]
        self.assertEqual(links, ["https://trisat.jreyes13.net/verify/TRAJTEST12345678"] * 2)
        # Every language, and evidence stored before the C/N0 per satellite was kept
        old = {k: v for k, v in ev.items() if k != "sv_cno_dbhz"}
        with_cno = {**ev, "sv_cno_dbhz": {"E03": {"median": 38.0, "min": 20.0, "max": 45.0, "epochs": 9}}}
        for lang in certifier.SUPPORTED_PDF_LANGS:
            for evidence in (old, with_cno):
                self.assertTrue(certifier.build_trajectory_pdf(evidence, "TRAJTEST12345678", "https://x/verify/T", "a" * 64, lang=lang).startswith(b"%PDF"))
        self.assertEqual(ev["kroot_source"], "broadcast_pages")
        self.assertEqual(ev["kroot_source_label"], "assembled from broadcast pages")

    def test_e1_cno_per_satellite_from_every_rawx_form(self):
        self.assertEqual(
            trajectory.e1_cno_from_rawx("PHONE WN 2449 TOW 1.0 · E36 sig 0 24449938.460 m 36.2 dB-Hz sigma 3.9 m · E02 sig 1 1.0 m 30.5 dB-Hz sigma 5.4 m"),
            [("E36", 36.2)])

        def block(gnss_id, svid, sig_id, cno):
            b = bytearray(32)
            b[20], b[21], b[22], b[26] = gnss_id, svid, sig_id, cno
            return bytes(b)

        # Galileo E1-B, Galileo E5b and GPS: only the first counts
        payload = bytes(11) + b"\x03" + bytes(4) + block(2, 11, 1, 41) + block(2, 11, 6, 44) + block(0, 5, 0, 47)
        body = b"\x02\x15" + len(payload).to_bytes(2, "little") + payload
        a = b = 0
        for byte in body:
            a = (a + byte) & 0xFF
            b = (b + a) & 0xFF
        frame = b"\xb5\x62" + body + bytes((a, b))
        self.assertEqual(trajectory.e1_cno_from_rawx(frame.hex()), [("E11", 41.0)])
        self.assertEqual(trajectory.e1_cno_from_rawx(payload.hex()), [("E11", 41.0)])
        for bad in (frame[:-1] + bytes(((b + 1) & 0xFF,)), frame[:-9], payload[:-1]):
            self.assertEqual(trajectory.e1_cno_from_rawx(bad.hex()), [])
        self.assertEqual(trajectory.e1_cno_from_rawx("SUMMARY WN 2449 TOW 1.000 · 3 measurements"), [])
        self.assertEqual(trajectory._cno_summary({"E11": [30.0, 41.0, 40.0]}),
                         {"E11": {"median": 40.0, "min": 30.0, "max": 41.0, "epochs": 3}})

    def test_the_certificate_texts_exist_in_every_language(self):
        import string
        english = certifier.TRAJECTORY_I18N["en"]
        fields = lambda text: {f for _, f, _, _ in string.Formatter().parse(text) if f}
        self.assertEqual(set(certifier.TRAJECTORY_I18N), set(certifier.SUPPORTED_PDF_LANGS))
        for lang, table in certifier.TRAJECTORY_I18N.items():
            self.assertEqual(set(table), set(english), lang)
            for key, text in table.items():
                self.assertEqual(fields(text), fields(english[key]), f"{lang} {key}")

    def test_the_map_scale_is_a_round_distance_that_fits(self):
        for limit, expected in ((1.4, 1), (99, 50), (100, 100), (1849, 1000), (499999, 200000)):
            self.assertEqual(certifier._round_scale_m(limit), expected)

    def test_the_log_clock_evidence_is_summarised(self):
        # Audit F18: sources, largest uncertainty and offset, and jumps, as the apps write them
        lines, last_ts = _fixture_inav_lines()
        lines[1:1] = [
            f"{lines[1].split()[0]} [CLOCK] {text}" for text in (
                "source device clock · offset unknown · uncertainty unknown · monotonic 1.000 s · keys checked against the device clock",
                "source network time · offset -7.700 s · uncertainty 0.045 s · monotonic 2.000 s · keys checked against the network time",
                "source network time · offset +0.300 s · uncertainty 0.120 s · monotonic 3.000 s · keys checked against the network time · JUMP +8.000 s",
            )
        ]
        lines.append(f"{last_ts} [AUTH-PVT] FIX 50.1000,14.4000,250.0 · 4 SVs E03,E05,E13,E27 · PDOP 3.2 · residual check passed")
        ev = trajectory.parse_trajectory_log("\n".join(lines).encode("utf-8"), clock_offset_s=-7.7)
        self.assertEqual(ev["log_clock"], {
            "recorded": True, "sources": ["device clock", "network time"],
            "max_uncertainty_s": 0.12, "max_offset_s": 7.7, "jumps": 1,
        })
        self.assertEqual(ev["auth_fix_count"], 1)

    def test_warm_start_osnma_dsm_kroot_line(self):
        # Extract the real 104-byte signed DSM-KROOT from zedf9p_e1b_sfrbx_live.csv
        v_ref = _replay_fixture(FIXTURES_DIR / "zedf9p_e1b_sfrbx_live.csv", clock_offset_s=-7.7)
        dsm = v_ref.active_dsm_kroot
        self.assertIsNotNone(dsm)
        dsm_hex = dsm.hex().upper()

        # Use last 2/3 of zedf9p_e1b_sfrbx_live.csv: broadcast DSM-KROOT is incomplete on its own
        rows = [r for r in (FIXTURES_DIR / "zedf9p_e1b_sfrbx_live.csv").read_text(encoding="utf-8").splitlines() if r and not r.startswith("#")]
        tail_rows = rows[len(rows) // 3 :]
        first_ms = int(tail_rows[0].split(",")[0])
        first_iso = datetime.utcfromtimestamp(first_ms / 1000.0).strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z"

        def build_log(dsm_line: str | None) -> bytes:
            lines = ["# TRISAT Android 2.5.3"]
            if dsm_line:
                lines.append(dsm_line)
            last_iso = first_iso
            for row in tail_rows:
                ms_s, sv_s, hx = row.split(",")[:3]
                ts_iso = datetime.utcfromtimestamp(int(ms_s) / 1000.0).strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3] + "Z"
                lines.append(f"{ts_iso} [INAV] E{int(sv_s):02d} GAL_E1 WT1 CRC OK {hx}")
                last_iso = ts_iso
            lines.append(f"{last_iso} [AUTH-PVT] FIX 50.1000,14.4000,250.0 · 4 SVs E03,E13,E23,E27 · PDOP 3.2 · residual check passed")
            return "\n".join(lines).encode("utf-8")

        # 1. Without [OSNMA-DSM] line -> broadcast pages alone are incomplete -> refused
        with self.assertRaises(ValueError):
            trajectory.parse_trajectory_log(build_log(None), clock_offset_s=-7.7)

        # 2. With valid [OSNMA-DSM] line -> accepted, verified by server, source = warm_start_log
        valid_line = f"{first_iso} [OSNMA-DSM] DSM-KROOT {dsm_hex} · saved by an earlier session, signature verified again with the local EUSPA key"
        ev = trajectory.parse_trajectory_log(build_log(valid_line), clock_offset_s=-7.7)
        self.assertTrue(ev["kroot_verified"])
        self.assertEqual(ev["kroot_source"], "warm_start_log")
        self.assertEqual(ev["kroot_source_label"], "signed message carried by the log (warm start), signature verified by the server")
        self.assertGreaterEqual(ev["auth_fix_count"], 1)

        # 3. Flipped byte in [OSNMA-DSM] hex -> rejected
        bad_dsm = bytearray(dsm)
        bad_dsm[20] ^= 0x01
        flipped_line = f"{first_iso} [OSNMA-DSM] DSM-KROOT {bytes(bad_dsm).hex().upper()} · tampered"
        with self.assertRaises(ValueError):
            trajectory.parse_trajectory_log(build_log(flipped_line), clock_offset_s=-7.7)

        # 4. Line older than 40 h -> rejected by restore_dsm_kroot
        anchors = ov.load_euspa_trust_anchors()
        v_old = ov.OsnmaLiveVerifier(anchors, clock_offset_s=-7.7)
        too_old_utc_s = (first_ms / 1000.0) + 41 * 3600
        self.assertFalse(v_old.restore_dsm_kroot(dsm, too_old_utc_s))
        self.assertEqual(v_old.kroot_rejected, 1)


if __name__ == "__main__":
    unittest.main()
