"""The official OSNMA test vectors (Receiver Guidelines v1.3, Annex B) through the web certifier's verifier (audit F19).

The vectors belong to EUSPA/GSC and are not in the repository: put them in docs/EUSPA/test_vectors (git-ignored). The
tests are skipped without them. Their keys are test keys: they are loaded here only, never as production anchors.

    cd trisat_web && .venv/bin/python -m unittest tests.test_official_vectors -v
"""

import csv
import shutil
import sys
import tempfile
import unittest
from concurrent.futures import ProcessPoolExecutor
from datetime import datetime, timezone
from pathlib import Path

WEB_DIR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(WEB_DIR))

import osnma_verifier as ov  # noqa: E402

VECTORS = WEB_DIR.parent / "docs" / "EUSPA" / "test_vectors"
PAGE_HEX = 60  # 240 bits: one 2-second I/NAV page

# (folder, Merkle tree, PKID), expected keys and least tags verified, seconds from the start in which OSNMA is
# "Don't use" (or silent), and chain in force at the end. Guidelines v1.3 Annex B, tables 9 to 12 and section B.4.
P256_CASES = {
    ("configuration_1", 1, 1): (119, 12_000, None, 3),
    ("configuration_2", 2, 2): (119, 11_000, None, 0),
    ("eoc_step1", 2, 7): (119, 13_000, None, 3),        # the next chain's KROOT arrives while this one is in force
    ("eoc_step2", 2, 7): (119, 13_000, None, 0),        # the chain changes at 1800 s
    ("crev_step1", 2, 7): (59, 6_000, (1830, 3600), 1),
    ("crev_step2", 2, 7): (60, 6_000, (0, 1800), 1),
    ("crev_step3", 2, 7): (119, 13_000, None, 1),
    ("npk_step1", 2, 7): (119, 12_000, None, 1),
    ("npk_step2", 2, 7): (119, 13_000, None, 1),
    ("npk_step2", 2, 8): (73, 8_000, None, 1),          # the new key signs from 1800 s only
    ("npk_step3", 2, 8): (119, 13_000, None, 1),
    ("pkrev_step1", 2, 8): (59, 6_000, (1830, 3600), 1),
    ("nmt_step2", 3, 1): (73, 8_000, None, 2),
    ("nmt_step3", 3, 1): (119, 12_000, None, 2),
    ("oam_step1", 3, 1): (59, 6_000, (1830, 3600), 2),
    ("oam_step2", 3, 1): (0, 0, (0, 3600), 2),
}
# PKID 9 is an ECDSA P-521 key, which TRISAT does not implement: nothing may be authenticated with it
P521_CASES = [("pkrev_step1", 2, 9), ("pkrev_step2", 2, 9), ("pkrev_step3", 2, 9), ("nmt_step1", 2, 9), ("nmt_step2", 2, 9)]


def anchors(tree: int, pkid: int) -> ov.EuspaTrustAnchors:
    folder = VECTORS / "cryptographic_material" / f"Merkle_tree_{tree}"
    with tempfile.TemporaryDirectory() as tmp:
        for kind in ("PublicKey", "MerkleTree"):
            shutil.copy(next((folder / kind).glob(f"*PKID_{pkid}.xml")), Path(tmp) / f"{kind}.xml")
        return ov.load_euspa_trust_anchors(Path(tmp), pinned_root=None)


def run_vector(case: tuple) -> dict:
    name, tree, pkid = case
    path = next((VECTORS / "osnma_test_vectors" / name).glob("*.csv"))
    # The file name gives the GST of the first page; reception is one second into each page, on a clock set to GST
    gst = datetime.strptime(path.stem, "%d_%b_%Y_GST_%H_%M_%S").replace(tzinfo=timezone.utc).timestamp()
    start = gst - ov.GPS_MINUS_UTC_S + 1
    csv.field_size_limit(10**8)
    with open(path, newline="", encoding="ascii") as f:
        rows = [(int(r["SVID"]), r["NavBitsHEX"]) for r in csv.DictReader(f)]
    verifier = ov.OsnmaLiveVerifier(anchors(tree, pkid))
    bad_crc = 0
    authenticated = {}  # seconds from the start -> satellites authenticated then
    for i in range(len(rows[0][1]) // PAGE_HEX):
        at = start + 2 * i
        for svid, bits in rows:
            page = ov.parse_inav_page(svid, bits[PAGE_HEX * i : PAGE_HEX * (i + 1)])
            if page is None:
                continue
            bad_crc += not page.crc_valid
            verifier.ingest(page, at)
        if i % 15 == 14:
            authenticated[2 * i + 2] = sum(verifier.is_sv_authenticated_at(sv, at) for sv, _ in rows)
    return {
        "satellites": len(rows), "bad_crc": bad_crc, "keys": verifier.verified_tesla_keys,
        "rejected_keys": verifier.rejected_tesla_keys, "tags": verifier.verified_tags,
        "slow": verifier.verified_slow_mac_tags, "failed": verifier.failed_tags, "authenticated": authenticated,
        "chain": verifier.active_dsm_kroot[1] >> 6 if verifier.active_dsm_kroot else None,
    }


@unittest.skipUnless((VECTORS / "osnma_test_vectors").is_dir(), "official vectors not in docs/EUSPA/test_vectors")
class OfficialVectorTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cases = [*P256_CASES, *P521_CASES]
        with ProcessPoolExecutor() as pool:
            cls.results = dict(zip(cases, pool.map(run_vector, cases)))

    def test_the_eighteen_vectors_are_covered(self):
        folders = {p.name for p in (VECTORS / "osnma_test_vectors").iterdir() if p.is_dir()}
        self.assertEqual(folders, {case[0] for case in self.results})
        self.assertEqual(len(folders), 18)

    def test_no_vector_gives_an_authentication_failure(self):
        for case, r in self.results.items():
            with self.subTest(case=case):
                self.assertEqual((r["bad_crc"], r["failed"], r["rejected_keys"]), (0, 0, 0))

    def test_p256_vectors_authenticate_with_the_right_chain(self):
        for case, (keys, tags, _, chain) in P256_CASES.items():
            with self.subTest(case=case):
                r = self.results[case]
                self.assertEqual((r["keys"], r["chain"]), (keys, chain))
                self.assertGreaterEqual(r["tags"], tags)
                self.assertGreaterEqual(r["slow"], tags // 6)

    def test_nothing_is_authenticated_while_the_status_is_dont_use(self):
        for case, (_, _, silent, _) in P256_CASES.items():
            r = self.results[case]
            for at, count in r["authenticated"].items():
                with self.subTest(case=case, at=at):
                    if silent and silent[0] <= at <= silent[1]:
                        self.assertEqual(count, 0)
                    elif case[0].startswith("eoc") and at >= 300:
                        self.assertGreaterEqual(count, 20, "the chain renewal must not interrupt authentication")

    def test_an_unsupported_key_never_authenticates(self):
        for case in P521_CASES:
            with self.subTest(case=case):
                r = self.results[case]
                self.assertEqual((r["keys"], r["tags"], max(r["authenticated"].values())), (0, 0, 0))


if __name__ == "__main__":
    unittest.main()
