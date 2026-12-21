"""Checks EUSPA OSNMA key files against EUSPA's own certificates, apart from the pinned hashes (audit F20).

The XML files that TRISAT trusts (public key, Merkle tree) match each other, but that alone does not say who published
them. The GSC also publishes a certificate, a revocation list and a signature for each file, issued by the EUSPA PKI:

    OSNMA_PublicKey_*.xml     the .crt it names must hold the same key
    OSNMA_MerkleTree_*.xml    the .p256 file is its ECDSA P-256 signature with the key of the .crt
    *.crt, *.crl              issued by EUSPA OSNMA ICA < EUSPA GALILEO SCA < EUSPA ROOT CA

    python euspa_material.py FOLDER --ca FOLDER_WITH_CA_CERTIFICATES [--at 2026-01-31]

It only reads and reports: it never changes the files the apps trust. The root's SHA-256 is printed, to compare it by
hand with a copy obtained some other way.
"""

from __future__ import annotations

import argparse
import hashlib
import re
import sys
import xml.etree.ElementTree as ET
from datetime import datetime, timezone
from pathlib import Path

from cryptography import x509
from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.asymmetric.utils import encode_dss_signature


class MaterialError(ValueError):
    """The material does not prove what it should."""


def _pem_or_der(path: Path, pem, der):
    data = path.read_bytes()
    # pki.euspa.europa.eu serves its files as PEM inside a <certificate> or <crl> tag
    block = re.search(rb"-----BEGIN ([A-Z0-9 ]+)-----.*?-----END \1-----", data, re.S)
    if block and data.lstrip().startswith((b"<", b"-----BEGIN")):
        return pem(block.group(0) + b"\n")
    return der(data)


def load_certificate(path: Path) -> x509.Certificate:
    return _pem_or_der(path, x509.load_pem_x509_certificate, x509.load_der_x509_certificate)


def _name(cert: x509.Certificate) -> str:
    return cert.subject.get_attributes_for_oid(x509.NameOID.COMMON_NAME)[0].value


def _is_authority(cert: x509.Certificate) -> bool:
    try:
        return cert.extensions.get_extension_for_class(x509.BasicConstraints).value.ca
    except x509.ExtensionNotFound:
        return False


def _verify_signed_by(issuer: x509.Certificate, signature: bytes, body: bytes, algorithm: hashes.HashAlgorithm, what: str) -> None:
    try:
        issuer.public_key().verify(signature, body, ec.ECDSA(algorithm))
    except InvalidSignature:
        raise MaterialError(f"{what} is not signed by {_name(issuer)}") from None


def verify_chain(cert: x509.Certificate, authorities: list[x509.Certificate], at: datetime) -> list[str]:
    """Names from the certificate up to the self-signed root; raises when a link, a date or a CA flag is wrong."""
    names = [_name(cert)]
    while True:
        if not cert.not_valid_before.replace(tzinfo=timezone.utc) <= at <= cert.not_valid_after.replace(tzinfo=timezone.utc):
            raise MaterialError(f"certificate {_name(cert)} is not valid on {at:%Y-%m-%d}")
        issuer = next((c for c in authorities if c.subject == cert.issuer), None)
        if issuer is None:
            raise MaterialError(f"certificate of {cert.issuer.rfc4514_string()} is missing")
        _verify_signed_by(issuer, cert.signature, cert.tbs_certificate_bytes, cert.signature_hash_algorithm, f"certificate {_name(cert)}")
        if not _is_authority(issuer):
            raise MaterialError(f"{_name(issuer)} is not a certificate authority")
        if issuer.subject == cert.subject:
            return names
        names.append(_name(issuer))
        cert = issuer
        if len(names) > 8:
            raise MaterialError("certificate chain too long")


def verify_not_revoked(cert: x509.Certificate, crl_path: Path, authorities: list[x509.Certificate]) -> str:
    crl = _pem_or_der(crl_path, x509.load_pem_x509_crl, x509.load_der_x509_crl)
    issuer = next((c for c in authorities if c.subject == crl.issuer), None)
    if issuer is None or crl.issuer != cert.issuer:
        raise MaterialError(f"{crl_path.name} is not from the issuer of {_name(cert)}")
    _verify_signed_by(issuer, crl.signature, crl.tbs_certlist_bytes, crl.signature_hash_algorithm, crl_path.name)
    entry = crl.get_revoked_certificate_by_serial_number(cert.serial_number)
    if entry is not None:
        raise MaterialError(f"certificate {_name(cert)} was revoked on {entry.revocation_date:%Y-%m-%d}")
    return f"not in the revocation list of {crl.last_update:%Y-%m-%d}"


def _xml_text(root: ET.Element, tag: str) -> str | None:
    el = next((e for e in root.iter() if e.tag.split("}")[-1] == tag), None)
    return el.text.strip() if el is not None and el.text else None


def _check_md5(path: Path) -> None:
    md5 = path.with_name(path.name + ".md5")
    if md5.is_file() and md5.read_text(encoding="ascii").split()[0].upper() != hashlib.md5(path.read_bytes()).hexdigest().upper():
        raise MaterialError(f"{path.name} does not match its .md5 (damaged download)")


def check_public_key(xml_path: Path, authorities: list[x509.Certificate], at: datetime) -> str:
    _check_md5(xml_path)
    root = ET.fromstring(xml_path.read_bytes())
    point, crt_name, crl_name = (_xml_text(root, t) for t in ("point", "Certificate", "CRL"))
    crt_path = xml_path.with_name(crt_name or xml_path.stem + ".crt")
    if not crt_path.is_file():
        raise MaterialError(f"certificate {crt_path.name} is missing")
    cert = load_certificate(crt_path)
    held = cert.public_key().public_bytes(serialization.Encoding.X962, serialization.PublicFormat.CompressedPoint)
    if held.hex().upper() != (point or "").upper():
        raise MaterialError(f"the key in {xml_path.name} is not the one certified by {crt_path.name}")
    names = verify_chain(cert, authorities, at)
    crl_path = xml_path.with_name(crl_name) if crl_name else None
    revoked = verify_not_revoked(cert, crl_path, authorities) if crl_path and crl_path.is_file() else "REVOCATION NOT CHECKED (no .crl)"
    return f"PKID {_xml_text(root, 'PKID')} key certified by {' < '.join(names)}; {revoked}"


def check_merkle_tree(xml_path: Path, authorities: list[x509.Certificate], at: datetime) -> str:
    _check_md5(xml_path)
    crt_path = xml_path.with_suffix(".crt")
    signature_path = xml_path.with_name(xml_path.name + ".p256")
    for path in (crt_path, signature_path):
        if not path.is_file():
            raise MaterialError(f"{path.name} is missing")
    cert = load_certificate(crt_path)
    raw = bytes.fromhex(signature_path.read_text(encoding="ascii").strip())
    if len(raw) != 64:
        raise MaterialError(f"{signature_path.name} is not a P-256 signature")
    signature = encode_dss_signature(int.from_bytes(raw[:32], "big"), int.from_bytes(raw[32:], "big"))
    _verify_signed_by(cert, signature, xml_path.read_bytes(), hashes.SHA256(), xml_path.name)
    names = verify_chain(cert, authorities, at)
    return f"signed by {' < '.join(names)}"


def check_folder(folder: Path, ca_folder: Path, at: datetime) -> tuple[list[str], list[str]]:
    """(proved, problems), one line per XML file."""
    authorities = [c for c in (load_certificate(p) for p in sorted(ca_folder.glob("*.crt"))) if _is_authority(c)]
    proved, problems = [], []
    for path in sorted(folder.rglob("*.xml")):
        check = check_public_key if "PublicKey" in path.name else check_merkle_tree if "MerkleTree" in path.name else None
        if check is None:
            continue
        try:
            proved.append(f"{path.name}: {check(path, authorities, at)}")
        except ValueError as exc:
            problems.append(f"{path.name}: {exc}")
    return proved, problems


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("folder", type=Path, help="folder with the XML files and their .crt, .crl and .p256")
    parser.add_argument("--ca", type=Path, required=True, help="folder with the EUSPA root, SCA and ICA certificates")
    parser.add_argument("--at", type=lambda s: datetime.fromisoformat(s).replace(tzinfo=timezone.utc), default=datetime.now(timezone.utc),
                        help="date for which the certificates must be valid (default: today)")
    args = parser.parse_args()
    for path in sorted(args.ca.glob("*.crt")):
        cert = load_certificate(path)
        if cert.issuer == cert.subject:
            print(f"Root in use: {_name(cert)}, SHA-256 {cert.fingerprint(hashes.SHA256()).hex()}")
    proved, problems = check_folder(args.folder, args.ca, args.at)
    for line in proved:
        print(f"OK       {line}")
    for line in problems:
        print(f"PROBLEM  {line}")
    if not proved and not problems:
        print("No OSNMA_PublicKey or OSNMA_MerkleTree XML files found")
    return 0 if proved and not problems else 1


if __name__ == "__main__":
    sys.exit(main())
