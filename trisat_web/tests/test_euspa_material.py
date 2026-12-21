"""euspa_material.py: EUSPA key files against their certificates (audit F20), with a throwaway PKI made here and, when
docs/EUSPA/test_vectors is present, with the real EUSPA test-phase PKI."""

import sys
import tempfile
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.asymmetric.utils import decode_dss_signature

WEB_DIR = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(WEB_DIR))

import euspa_material as em  # noqa: E402

AT = datetime(2026, 6, 1, tzinfo=timezone.utc)
OFFICIAL = WEB_DIR.parent / "docs" / "EUSPA" / "test_vectors" / "cryptographic_material"


def name(cn):
    return x509.Name([x509.NameAttribute(x509.NameOID.COMMON_NAME, cn)])


def certificate(cn, key, issuer_cn, issuer_key, ca, serial, days=400):
    return (x509.CertificateBuilder().subject_name(name(cn)).issuer_name(name(issuer_cn)).public_key(key.public_key())
            .serial_number(serial).not_valid_before(AT - timedelta(days=30)).not_valid_after(AT + timedelta(days=days))
            .add_extension(x509.BasicConstraints(ca=ca, path_length=None), critical=True).sign(issuer_key, hashes.SHA256()))


class ThrowawayPkiTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.folder, self.ca = Path(self._tmp.name) / "keys", Path(self._tmp.name) / "ca"
        self.folder.mkdir()
        self.ca.mkdir()
        self.keys = {n: ec.generate_private_key(ec.SECP256R1()) for n in ("ROOT", "ICA", "KEY", "TREE")}
        self._write(self.ca / "root.crt", certificate("ROOT", self.keys["ROOT"], "ROOT", self.keys["ROOT"], True, 1))
        self._write(self.ca / "ica.crt", certificate("ICA", self.keys["ICA"], "ROOT", self.keys["ROOT"], True, 2))
        self._write(self.folder / "OSNMA_PublicKey_X.crt", certificate("KEY", self.keys["KEY"], "ICA", self.keys["ICA"], False, 3))
        self._write(self.folder / "OSNMA_MerkleTree_X.crt", certificate("TREE", self.keys["TREE"], "ICA", self.keys["ICA"], False, 4))
        self._revoke()
        self._public_key_xml(self.keys["KEY"])
        tree = self.folder / "OSNMA_MerkleTree_X.xml"
        tree.write_text("<signalData><MerkleTree/></signalData>", encoding="utf-8")
        r, s = decode_dss_signature(self.keys["TREE"].sign(tree.read_bytes(), ec.ECDSA(hashes.SHA256())))
        (self.folder / "OSNMA_MerkleTree_X.xml.p256").write_text(f"{r:064X}{s:064X}", encoding="ascii")

    @staticmethod
    def _write(path, cert):
        path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))

    def _revoke(self, *serials):
        crl = x509.CertificateRevocationListBuilder().issuer_name(name("ICA")).last_update(AT).next_update(AT + timedelta(days=30))
        for serial in serials:
            crl = crl.add_revoked_certificate(x509.RevokedCertificateBuilder().serial_number(serial).revocation_date(AT).build())
        (self.folder / "OSNMA_PublicKeyCRL_X.crl").write_bytes(crl.sign(self.keys["ICA"], hashes.SHA256()).public_bytes(serialization.Encoding.PEM))

    def _public_key_xml(self, key):
        point = key.public_key().public_bytes(serialization.Encoding.X962, serialization.PublicFormat.CompressedPoint).hex().upper()
        (self.folder / "OSNMA_PublicKey_X.xml").write_text(
            f"<signalData><PublicKey><PKID>2</PKID><point>{point}</point><Certificate>OSNMA_PublicKey_X.crt</Certificate>"
            "<CRL>OSNMA_PublicKeyCRL_X.crl</CRL></PublicKey></signalData>", encoding="utf-8")

    def _problems(self, at=AT):
        return " | ".join(em.check_folder(self.folder, self.ca, at)[1])

    def test_files_wrapped_in_a_tag_like_those_of_the_euspa_site_are_read(self):
        for path, tag in ((self.ca / "root.crt", b"certificate"), (self.folder / "OSNMA_PublicKeyCRL_X.crl", b"crl")):
            path.write_bytes(b"    <" + tag + b">" + path.read_bytes().strip().replace(b"\n", b"\r\n") + b"</" + tag + b">")
        self.assertEqual("", self._problems())
        self._revoke(3)
        crl = self.folder / "OSNMA_PublicKeyCRL_X.crl"
        crl.write_bytes(b"<crl>" + crl.read_bytes() + b"</crl>")
        self.assertIn("revoked", self._problems().lower())

    def test_genuine_material_is_proved(self):
        proved, problems = em.check_folder(self.folder, self.ca, AT)
        self.assertEqual(problems, [])
        self.assertIn("signed by TREE < ICA < ROOT", proved[0])
        self.assertIn("PKID 2 key certified by KEY < ICA < ROOT; not in the revocation list", proved[1])

    def test_another_key_in_the_xml(self):
        self._public_key_xml(self.keys["TREE"])
        self.assertIn("is not the one certified", self._problems())

    def test_a_modified_merkle_tree(self):
        path = self.folder / "OSNMA_MerkleTree_X.xml"
        path.write_text(path.read_text(encoding="utf-8") + " ", encoding="utf-8")
        self.assertIn("OSNMA_MerkleTree_X.xml is not signed by TREE", self._problems())

    def test_a_certificate_from_an_impostor_with_the_same_names(self):
        fake = ec.generate_private_key(ec.SECP256R1())
        self._write(self.folder / "OSNMA_PublicKey_X.crt", certificate("KEY", self.keys["KEY"], "ICA", fake, False, 3))
        self.assertIn("certificate KEY is not signed by ICA", self._problems())

    def test_revoked_expired_or_missing(self):
        self._revoke(3)
        self.assertIn("was revoked", self._problems())
        self.assertIn("is not valid on", self._problems(AT + timedelta(days=500)))
        (self.ca / "root.crt").unlink()
        self.assertIn("is missing", self._problems())

    def test_a_damaged_download(self):
        (self.folder / "OSNMA_PublicKey_X.xml.md5").write_text("0" * 32, encoding="ascii")
        self.assertIn("damaged download", self._problems())


@unittest.skipUnless(OFFICIAL.is_dir(), "official test material not in docs/EUSPA/test_vectors")
class TestPhasePkiTests(unittest.TestCase):
    def test_the_test_phase_key_goes_up_to_the_euspa_root(self):
        ca = OFFICIAL / "Merkle_tree_1" / "PublicKey"
        proved, problems = em.check_folder(ca, ca, datetime(2023, 10, 8, tzinfo=timezone.utc))
        self.assertEqual(problems, [])
        self.assertIn("EUSPA OSNMA EE PKR < EUSPA OSNMA ICA < EUSPA GALILEO SCA < EUSPA ROOT CA", proved[0])


if __name__ == "__main__":
    unittest.main()
