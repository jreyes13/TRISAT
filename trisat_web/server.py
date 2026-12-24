"""TRISAT Certification & Verification Web Server."""

from __future__ import annotations

import hashlib
import hmac
import json
import logging
import math
import os
import secrets
import sqlite3
import time
from datetime import datetime, timezone
from pathlib import Path
from urllib.parse import urlsplit
from typing import Any, Callable

from fastapi import FastAPI, File, Form, Header, HTTPException, Request, UploadFile
from fastapi.responses import FileResponse, HTMLResponse, Response
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field

from certifier import (
    build_certificate_pdf,
    build_trajectory_pdf,
    canonical_sha256,
    describe_signature,
    generate_csv_code,
    normalize_pdf_lang,
    sign_pdf_pades,
    signer_configured,
)
from trajectory import parse_trajectory_log

BASE_DIR = Path(__file__).resolve().parent
STATIC_DIR = BASE_DIR / "static"
DATA_DIR = Path(os.getenv("TRISAT_DATA_DIR") or BASE_DIR)
STORAGE_DIR = DATA_DIR / "issued_pdfs"
DB_PATH = DATA_DIR / "trisat_certs.db"
# Audit F32: the largest session log a trajectory certificate reads, the size at which the apps start a new log part
MAX_TRAJECTORY_LOG_BYTES = 64 * 1024 * 1024

# Single-position issuance trusts coordinates and satellite counts declared by the
# client: the server cannot re-verify them. It stays disabled unless the operator
# sets this key, and every such certificate is labelled as a declared position.
CERTIFY_API_KEY_ENV = "TRISAT_CERTIFY_API_KEY"

DEMO_STATUS = "DEMO"
DEMO_SESSION_PREFIX = "trisat_demo_"
POSITION_SOURCE_DECLARED = "declared_by_client"
POSITION_SOURCE_DECLARED_LABEL = (
    "Position and satellite list declared by the submitting client. "
    "The server did not receive measurements and did not recompute or re-verify them."
)
POSITION_SOURCE_TRAJECTORY = "log_coordinates_navigation_reverified"
POSITION_SOURCE_TRAJECTORY_LABEL = (
    "Coordinates as written in the submitted session log. The server re-verified the OSNMA "
    "navigation data from the log's I/NAV pages; it did not recompute the positions from measurements."
)

STORAGE_DIR.mkdir(parents=True, exist_ok=True)

# Audit F13/F14: every PDF variant (code, language, demo label) is registered once with the hash, date and
# signature details of that exact file. Lookups give those registered values and check the stored copy against them.
PDF_RENDERER_VERSION = "2026-12-24a"

# Audit F16: the QR of a certificate carries its code and an access token after '#', which browsers never send to a
# server by themselves. The page sends the token in this header to get the exact position and the PDF. The code alone
# gives the reduced view.
ACCESS_HEADER = "X-TRISAT-Access"
# Audit F29: proves possession of the log after a lost upload answer. log_sha256 cannot: /verify shows it.
LOG_PROOF_PREFIX = b"TRISAT-log-holder\n"

# Audit F02: a file in the storage folder without a database row, older than this, is what an interrupted issue left.
ORPHAN_DIR_NAME = "orphans"
ORPHAN_MIN_AGE_S = 600


def get_db() -> sqlite3.Connection:
    conn = sqlite3.connect(DB_PATH)
    conn.row_factory = sqlite3.Row
    return conn


def init_db() -> None:
    with get_db() as conn:
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS certificates (
                csv_code TEXT PRIMARY KEY,
                session_id TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT 'VALID',
                osnma_status TEXT NOT NULL,
                auth_sv_count INTEGER NOT NULL,
                latitude REAL NOT NULL,
                longitude REAL NOT NULL,
                altitude_m REAL,
                gst_wn INTEGER NOT NULL,
                gst_tow INTEGER NOT NULL,
                evidence_json TEXT NOT NULL,
                evidence_sha256 TEXT NOT NULL,
                pdf_sha256 TEXT NOT NULL,
                signature_info TEXT NOT NULL,
                issued_at_utc TEXT NOT NULL
            )
            """
        )
        # hash_source: "issued" when the hash was taken as the file was made; "first_lookup" for a file stored
        # before this registry existed whose issue hash was not kept (its date is the file's modification time).
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS pdf_variants (
                csv_code TEXT NOT NULL,
                variant TEXT NOT NULL,
                lang TEXT NOT NULL,
                renderer_version TEXT NOT NULL,
                pdf_sha256 TEXT NOT NULL,
                signature_info TEXT NOT NULL,
                created_at_utc TEXT NOT NULL,
                hash_source TEXT NOT NULL,
                PRIMARY KEY (csv_code, variant)
            )
            """
        )
        # Columns added on 2026-12-21; NULL in older rows
        existing = {r["name"] for r in conn.execute("PRAGMA table_info(certificates)")}
        for column in ("access_token", "log_proof", "revoked_at_utc", "revocation_reason"):
            if column not in existing:
                conn.execute(f"ALTER TABLE certificates ADD COLUMN {column} TEXT")


def quarantine_orphan_files(now_s: float | None = None) -> list[str]:
    """Move files that no certificate row refers to into `orphans/` (audit F02); nothing is deleted.

    Issuing writes the file and the rows as one step, but a process killed in between can still leave a file.
    Recent files are left alone: another worker may be issuing them right now.
    """
    now = time.time() if now_s is None else now_s
    with get_db() as conn:
        codes = {r["csv_code"] for r in conn.execute("SELECT csv_code FROM certificates")}
    moved = []
    for path in sorted(STORAGE_DIR.iterdir()):
        if not path.is_file() or now - path.stat().st_mtime < ORPHAN_MIN_AGE_S:
            continue
        code = path.name.split(".")[0].split("_")[0]
        known = code in codes and not path.name.endswith(".part")
        if known or not (path.suffix in (".pdf", ".part") or path.name.endswith(".sig.json")):
            continue
        folder = STORAGE_DIR / ORPHAN_DIR_NAME
        folder.mkdir(exist_ok=True)
        os.replace(path, folder / path.name)
        moved.append(path.name)
    if moved:
        logging.getLogger("trisat.certifier").warning("Moved %d file(s) without a certificate to %s/: %s",
                                                      len(moved), ORPHAN_DIR_NAME, ", ".join(moved))
    return moved


init_db()
quarantine_orphan_files()
app = FastAPI(title="TRISAT Web Certification & Verification Portal")


@app.middleware("http")
async def _no_store_for_api(request: Request, call_next: Callable[..., Any]) -> Response:
    """The same address answers with more detail when the access header is right: no cache may keep an answer."""
    response = await call_next(request)
    if request.url.path.startswith("/api/"):
        response.headers["Cache-Control"] = "no-store"
    return response


class SatelliteEvidence(BaseModel):
    prn: str
    inav_iode: int | None = None
    mac_verified: bool = True
    key_tow: int | None = None
    cn0_dbhz: float | None = None
    elevation_deg: float | None = None
    azimuth_deg: float | None = None


class PvtData(BaseModel):
    latitude: float
    longitude: float
    altitude_m: float | None = None
    gst_wn: int
    gst_tow: int
    hdop: float | None = None
    pdop: float | None = None
    horizontal_error_m: float | None = None


class OsnmaData(BaseModel):
    status: str = "AUTHENTICATED"
    authenticated_sv_count: int = Field(..., ge=0)
    public_key_id: int | str | None = None
    tesla_root_verified: bool = True
    satellites: list[SatelliteEvidence] = Field(default_factory=list)


class AntiSpoofingData(BaseModel):
    server_vs_gst_delta_ms: int | None = None
    clock_drift_consistent: bool = True


class CertifyRequest(BaseModel):
    session_id: str
    verify_base_url: str | None = None
    lang: str = "en"
    pvt: PvtData
    osnma: OsnmaData
    anti_spoofing: AntiSpoofingData = Field(default_factory=AntiSpoofingData)


def _is_demo(evidence: dict[str, Any], session_id: str | None = None) -> bool:
    """Demo records, including ones issued before the explicit flag existed."""
    sid = session_id if session_id is not None else str(evidence.get("session_id", ""))
    return bool(evidence.get("demo")) or sid.startswith(DEMO_SESSION_PREFIX)


def _render_and_sign_pdf(
    evidence: dict[str, Any],
    csv_code: str,
    verify_url: str,
    evidence_sha256: str,
    lang: str,
) -> tuple[bytes, dict[str, Any], str]:
    # Audit F03: without a signer the file itself says that it is an unsigned draft
    draft = not _is_demo(evidence) and not signer_configured(os.getenv("TRISAT_P12_PATH"))
    if evidence.get("kind") == "TRAJECTORY":
        raw_pdf = build_trajectory_pdf(evidence, csv_code, verify_url, evidence_sha256, lang=lang, draft=draft)
    else:
        raw_pdf = build_certificate_pdf(evidence, csv_code, verify_url, evidence_sha256, lang=lang, draft=draft)
    if _is_demo(evidence):
        # A demo never goes near the production signer.
        sig_info = {
            "signed": False,
            "mode": "DEMO_UNSIGNED",
            "detail": "Demonstration document with sample data. Not signed and not a certificate.",
        }
        return raw_pdf, sig_info, hashlib.sha256(raw_pdf).hexdigest()
    signed_pdf, sig_info = sign_pdf_pades(
        raw_pdf,
        p12_path=os.getenv("TRISAT_P12_PATH"),
        p12_passphrase=os.getenv("TRISAT_P12_PASS"),
        tsa_url=os.getenv("TRISAT_TSA_URL"),
    )
    pdf_sha256 = hashlib.sha256(signed_pdf).hexdigest()
    return signed_pdf, sig_info, pdf_sha256


def _sig_sidecar(pdf_path: Path) -> Path:
    """Signature details next to a language file (2026-12-18 to 2026-12-21); read only for older files."""
    return pdf_path.with_suffix(".sig.json")


def _utc_now() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def _variant_key(lang: str, demo: bool) -> str:
    return f"{lang}_demo" if demo else lang


def _variant_path(code: str, variant: str) -> Path:
    return STORAGE_DIR / f"{code}_{variant}.pdf"


def _insert_variant(
    conn: sqlite3.Connection,
    code: str,
    variant: str,
    lang: str,
    pdf_sha256: str,
    sig_info: dict[str, Any],
    created_at_utc: str,
    hash_source: str,
    renderer_version: str = PDF_RENDERER_VERSION,
) -> None:
    """Record a variant once; a later call for the same variant never changes what was recorded."""
    conn.execute(
        """
        INSERT OR IGNORE INTO pdf_variants (
            csv_code, variant, lang, renderer_version, pdf_sha256, signature_info, created_at_utc, hash_source
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
        """,
        (code, variant, lang, renderer_version, pdf_sha256, json.dumps(sig_info), created_at_utc, hash_source),
    )


def _register_variant(*args: Any) -> None:
    with get_db() as conn:
        _insert_variant(conn, *args)


def _store_file_and_rows(path: Path, pdf_bytes: bytes, insert_rows: Callable[[sqlite3.Connection], None]) -> bool:
    """Audit F02: the file and its rows appear together, or neither does. False when the file already exists.

    The bytes go to a `.part` file first; the final name is only taken inside the open transaction, and a failure
    before the commit removes the file again.
    """
    part = path.with_name(f"{path.name}.{secrets.token_hex(4)}.part")
    linked = False
    conn = get_db()
    try:
        with open(part, "xb") as fh:
            fh.write(pdf_bytes)
            fh.flush()
            os.fsync(fh.fileno())
        with conn:
            insert_rows(conn)
            try:
                os.link(part, path)  # unlike a rename, never replaces an existing file
            except FileExistsError:
                conn.rollback()
                return False
            linked = True
        return True
    except BaseException:
        if linked:
            path.unlink(missing_ok=True)
        raise
    finally:
        conn.close()
        part.unlink(missing_ok=True)


def _store_new_variant(code: str, variant: str, lang: str, pdf_bytes: bytes, sig_info: dict[str, Any],
                       created_at_utc: str) -> bool:
    """Write and register a freshly made file; False when another request already wrote this variant."""
    digest = hashlib.sha256(pdf_bytes).hexdigest()
    return _store_file_and_rows(
        _variant_path(code, variant), pdf_bytes,
        lambda conn: _insert_variant(conn, code, variant, lang, digest, sig_info, created_at_utc, "issued"),
    )


def _store_certificate(columns: dict[str, Any], variant: str, lang: str, pdf_bytes: bytes,
                       sig_info: dict[str, Any]) -> None:
    """Store a new certificate: its row, the row of its first PDF variant and the file, as one step."""
    code = columns["csv_code"]

    def insert_rows(conn: sqlite3.Connection) -> None:
        names = ", ".join(columns)
        marks = ", ".join("?" for _ in columns)
        conn.execute(f"INSERT INTO certificates ({names}) VALUES ({marks})", tuple(columns.values()))
        _insert_variant(conn, code, variant, lang, columns["pdf_sha256"], sig_info, columns["issued_at_utc"], "issued")

    if not _store_file_and_rows(_variant_path(code, variant), pdf_bytes, insert_rows):
        raise HTTPException(status_code=500, detail="The certificate could not be stored. Try again.")


PUBLIC_VERIFY_HOST = "trisat.jreyes13.net"


def _checked_verify_base(value: str | None, base_url: str) -> str | None:
    """The address in the QR of a signed PDF: this server's or the public one, never one chosen by who uploads."""
    if not value:
        return None
    try:
        url = urlsplit(value.strip())
        own = urlsplit(base_url)
        allowed = (url.scheme == "https" and url.netloc.lower() == PUBLIC_VERIFY_HOST) or (
            url.scheme in ("http", "https") and url.netloc.lower() == own.netloc.lower())
    except ValueError:
        allowed = False
    if not allowed or url.query or url.fragment:
        raise HTTPException(status_code=422, detail="verify_base_url must be an address of this certifier.")
    return value.strip()


def _access_url(verify_url: str, token: str | None) -> str:
    """The address in the QR: the token travels after '#', so it reaches no server or proxy log."""
    return f"{verify_url}#k={token}" if token else verify_url


def _has_access(row: sqlite3.Row, token: str | None) -> bool:
    stored = row["access_token"]
    return bool(stored and token) and hmac.compare_digest(stored.encode("utf-8"), str(token).encode("utf-8"))


def _variant_view(vrow: sqlite3.Row) -> dict[str, Any]:
    path = _variant_path(vrow["csv_code"], vrow["variant"])
    data = path.read_bytes() if path.exists() else None
    stored = hashlib.sha256(data).hexdigest() if data is not None else None
    integrity = "MISSING" if stored is None else ("MATCH" if stored == vrow["pdf_sha256"] else "MISMATCH")
    sig_info = json.loads(vrow["signature_info"])
    return {
        "path": path,
        "variant": vrow["variant"],
        "lang": vrow["lang"],
        "pdf_sha256": vrow["pdf_sha256"],
        "stored_sha256": stored,
        "integrity": integrity,
        "signature": sig_info,
        "signature_label": describe_signature(sig_info, data if integrity == "MATCH" else None),
        "created_at_utc": vrow["created_at_utc"],
        "hash_source": vrow["hash_source"],
        "renderer_version": vrow["renderer_version"],
    }


def _get_or_create_variant(row: sqlite3.Row, lang: str, base_url: str) -> dict[str, Any]:
    code = row["csv_code"]
    norm_lang = normalize_pdf_lang(lang)
    evidence = json.loads(row["evidence_json"])
    demo = _is_demo(evidence, row["session_id"])
    if demo:
        # Demos issued before the DEMO label existed still have unlabelled PDFs on disk:
        # their variants are separate, freshly labelled, unsigned demo files.
        evidence["demo"] = True
    variant = _variant_key(norm_lang, demo)
    path = _variant_path(code, variant)

    for _ in range(2):
        with get_db() as conn:
            vrow = conn.execute(
                "SELECT * FROM pdf_variants WHERE csv_code = ? AND variant = ?", (code, variant)
            ).fetchone()
        if vrow is not None:
            return _variant_view(vrow)
        if path.exists():
            # A file stored before the registry existed: keep the issue hash when it is the issued file
            data = path.read_bytes()
            digest = hashlib.sha256(data).hexdigest()
            if digest == row["pdf_sha256"]:
                _register_variant(code, variant, norm_lang, digest, json.loads(row["signature_info"]),
                                  row["issued_at_utc"], "issued", "before-2026-12-21")
            else:
                sidecar = _sig_sidecar(path)
                sig_info = (
                    json.loads(sidecar.read_text(encoding="utf-8"))
                    if sidecar.exists()
                    else {"signed": None, "mode": "UNKNOWN"}
                )
                mtime = datetime.fromtimestamp(path.stat().st_mtime, timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
                _register_variant(code, variant, norm_lang, digest, sig_info, mtime, "first_lookup", "before-2026-12-21")
            continue
        verify_root = (evidence.get("verify_base_url") or f"{base_url.rstrip('/')}/verify").rstrip("/")
        pdf_bytes, sig_info, _ = _render_and_sign_pdf(
            evidence, code, _access_url(f"{verify_root}/{code}", row["access_token"]), row["evidence_sha256"], norm_lang
        )
        _store_new_variant(code, variant, norm_lang, pdf_bytes, sig_info, _utc_now())
    raise HTTPException(status_code=500, detail="The PDF variant could not be registered.")


def _variant_summaries(code: str) -> list[dict[str, Any]]:
    """Every registered variant of a code, so a file in another language is recognised, not reported as altered."""
    with get_db() as conn:
        rows = conn.execute(
            "SELECT variant, lang, pdf_sha256, created_at_utc, hash_source, signature_info FROM pdf_variants "
            "WHERE csv_code = ? ORDER BY created_at_utc, variant",
            (code,),
        ).fetchall()
    return [
        {
            "variant": r["variant"],
            "lang": r["lang"],
            "pdf_sha256": r["pdf_sha256"],
            "created_at_utc": r["created_at_utc"],
            "hash_source": r["hash_source"],
            "signed": json.loads(r["signature_info"]).get("signed"),
        }
        for r in rows
    ]


def _variant_fields(row: sqlite3.Row, v: dict[str, Any]) -> dict[str, Any]:
    """Fields of the verify response that describe the PDF variant served for this lookup."""
    variants = _variant_summaries(row["csv_code"])
    return {
        # The SHA-256 of the file made at issue stays the reference even when that file is no longer stored
        # (files issued before 2026-12-19 were lost on the server): a copy kept by its holder can still be checked.
        "issued_pdf_sha256": row["pdf_sha256"],
        "issued_pdf_stored": any(v["pdf_sha256"] == row["pdf_sha256"] for v in variants),
        "pdf_sha256": v["pdf_sha256"],
        "pdf_lang": v["lang"],
        "pdf_variant": {
            "variant": v["variant"],
            "lang": v["lang"],
            "created_at_utc": v["created_at_utc"],
            "hash_source": v["hash_source"],
            "renderer_version": v["renderer_version"],
            "stored_copy": v["integrity"],
        },
        "pdf_variants": variants,
        "signature": v["signature"],
        "signature_label": v["signature_label"],
        "pdf_url": f"/api/v1/certificates/{row['csv_code']}/pdf?lang={v['lang']}",
    }


def _issue_certificate(req: CertifyRequest, base_url: str, demo: bool = False) -> dict[str, Any]:
    if req.osnma.authenticated_sv_count < 4:
        raise HTTPException(
            status_code=422,
            detail="At least 4 OS-NMA authenticated Galileo satellites are required for a certified 3D position.",
        )

    csv_code = generate_csv_code()
    issued_at = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    req.verify_base_url = _checked_verify_base(req.verify_base_url, base_url)
    verify_root = (req.verify_base_url or f"{base_url.rstrip('/')}/verify").rstrip("/")
    verify_url = f"{verify_root}/{csv_code}"
    norm_lang = normalize_pdf_lang(req.lang)

    evidence = req.model_dump()
    evidence["issued_at_utc"] = issued_at
    evidence["position_source"] = POSITION_SOURCE_DECLARED
    if demo:
        evidence["demo"] = True
    status = DEMO_STATUS if demo else "VALID"
    evidence_sha256 = canonical_sha256(evidence)

    token = None if demo else secrets.token_urlsafe(16)
    signed_pdf, sig_info, pdf_sha256 = _render_and_sign_pdf(
        evidence, csv_code, _access_url(verify_url, token), evidence_sha256, norm_lang
    )
    _store_certificate(
        {
            "csv_code": csv_code,
            "session_id": req.session_id,
            "status": status,
            "osnma_status": req.osnma.status,
            "auth_sv_count": req.osnma.authenticated_sv_count,
            "latitude": req.pvt.latitude,
            "longitude": req.pvt.longitude,
            "altitude_m": req.pvt.altitude_m,
            "gst_wn": req.pvt.gst_wn,
            "gst_tow": req.pvt.gst_tow,
            "evidence_json": json.dumps(evidence),
            "evidence_sha256": evidence_sha256,
            "pdf_sha256": pdf_sha256,
            "signature_info": json.dumps(sig_info),
            "issued_at_utc": issued_at,
            "access_token": token,
        },
        _variant_key(norm_lang, _is_demo(evidence)), norm_lang, signed_pdf, sig_info,
    )

    return {
        "csv_code": csv_code,
        "status": status,
        "document_state": _document_state(demo, sig_info),
        "demo": demo,
        "position_source": POSITION_SOURCE_DECLARED,
        "verify_url": verify_url,
        "access_token": token,
        "access_url": _access_url(verify_url, token),
        "pdf_url": f"/api/v1/certificates/{csv_code}/pdf?lang={norm_lang}",
        "evidence_sha256": evidence_sha256,
        "pdf_sha256": pdf_sha256,
        "signature": sig_info,
        "issued_at_utc": issued_at,
    }


def _require_certify_key(provided: str | None) -> None:
    expected = os.getenv(CERTIFY_API_KEY_ENV)
    if not expected:
        raise HTTPException(
            status_code=403,
            detail=(
                "Single-position certificates are disabled on this server: it cannot re-verify a "
                "position declared by the client. Submit a session log for a trajectory certificate instead."
            ),
        )
    if not provided or not hmac.compare_digest(provided.encode("utf-8"), expected.encode("utf-8")):
        raise HTTPException(status_code=401, detail="Missing or wrong X-TRISAT-Key header.")


@app.post("/api/v1/certify", status_code=201)
def certify(
    req: CertifyRequest,
    request: Request,
    x_trisat_key: str | None = Header(None),
) -> dict[str, Any]:
    _require_certify_key(x_trisat_key)
    if req.session_id.startswith(DEMO_SESSION_PREFIX):
        raise HTTPException(status_code=422, detail=f"session_id may not start with '{DEMO_SESSION_PREFIX}'.")
    return _issue_certificate(req, str(request.base_url))


@app.post("/api/v1/certify-trajectory", status_code=201)
def certify_trajectory(
    request: Request,
    file: UploadFile = File(...),
    lang: str = Form("en"),
    verify_base_url: str | None = Form(None),
) -> dict[str, Any]:
    verify_base_url = _checked_verify_base(verify_base_url, str(request.base_url))
    raw_bytes = file.file.read(MAX_TRAJECTORY_LOG_BYTES + 1)
    if len(raw_bytes) > MAX_TRAJECTORY_LOG_BYTES:
        raise HTTPException(
            status_code=413,
            detail=f"The log is larger than {MAX_TRAJECTORY_LOG_BYTES // (1024 * 1024)} MiB. "
            "Certify one part of it (the apps split long sessions into parts).",
        )
    try:
        evidence = parse_trajectory_log(raw_bytes)
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from exc

    csv_code = generate_csv_code()
    issued_at = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    base_url = str(request.base_url)
    verify_root = (verify_base_url or f"{base_url.rstrip('/')}/verify").rstrip("/")
    verify_url = f"{verify_root}/{csv_code}"
    norm_lang = normalize_pdf_lang(lang)

    evidence["issued_at_utc"] = issued_at
    evidence["position_source"] = POSITION_SOURCE_TRAJECTORY
    if verify_base_url:
        evidence["verify_base_url"] = verify_base_url
    evidence_sha256 = canonical_sha256(evidence)

    token = secrets.token_urlsafe(16)
    signed_pdf, sig_info, pdf_sha256 = _render_and_sign_pdf(
        evidence, csv_code, _access_url(verify_url, token), evidence_sha256, norm_lang
    )
    _store_certificate(
        {
            "csv_code": csv_code,
            "session_id": f"trajectory_{evidence['start_utc']}",
            "status": "VALID",
            "osnma_status": "TRAJECTORY_AUTH",
            "auth_sv_count": len(evidence.get("authenticated_svs_used", [])),
            "latitude": evidence["ref_lat"],
            "longitude": evidence["ref_lon"],
            "altitude_m": evidence["ref_h"],
            "gst_wn": 0,
            "gst_tow": int(evidence["start_s"]),
            "evidence_json": json.dumps(evidence),
            "evidence_sha256": evidence_sha256,
            "pdf_sha256": pdf_sha256,
            "signature_info": json.dumps(sig_info),
            "issued_at_utc": issued_at,
            "access_token": token,
            "log_proof": hashlib.sha256(LOG_PROOF_PREFIX + raw_bytes).hexdigest(),
        },
        _variant_key(norm_lang, False), norm_lang, signed_pdf, sig_info,
    )

    return {
        "csv_code": csv_code,
        "kind": "TRAJECTORY",
        "status": "VALID",
        "document_state": _document_state(False, sig_info),
        "verify_url": verify_url,
        "access_token": token,
        "access_url": _access_url(verify_url, token),
        "pdf_url": f"/api/v1/certificates/{csv_code}/pdf?lang={norm_lang}",
        "log_sha256": evidence["log_sha256"],
        "evidence_sha256": evidence_sha256,
        "pdf_sha256": pdf_sha256,
        "signature": sig_info,
        "issued_at_utc": issued_at,
    }


@app.get("/api/v1/certificates/by-log/{log_sha256}")
def certificates_for_log(
    log_sha256: str, x_trisat_log_proof: str | None = Header(default=None)
) -> dict[str, Any]:
    """Trajectory certificates already issued for a log, by the SHA-256 of its bytes (audit F29).

    After an upload whose answer was lost, the page asks this before offering to upload again, so a
    connection cut does not silently issue a second certificate. The access token is only added when the header
    X-TRISAT-Log-Proof is SHA-256("TRISAT-log-holder\\n" + log bytes): the log's plain hash is public on /verify.
    """
    digest = log_sha256.strip().lower()
    if len(digest) != 64 or any(c not in "0123456789abcdef" for c in digest):
        raise HTTPException(status_code=422, detail="Expected a SHA-256 in hexadecimal.")
    with get_db() as conn:
        rows = conn.execute(
            "SELECT csv_code, issued_at_utc, status, access_token, log_proof FROM certificates "
            "WHERE json_extract(evidence_json, '$.kind') = 'TRAJECTORY' "
            "AND json_extract(evidence_json, '$.log_sha256') = ? ORDER BY issued_at_utc",
            (digest,),
        ).fetchall()
    proof = (x_trisat_log_proof or "").strip().lower().encode("utf-8")
    found = []
    for r in rows:
        item = {"csv_code": r["csv_code"], "issued_at_utc": r["issued_at_utc"], "status": r["status"]}
        if r["access_token"] and r["log_proof"] and hmac.compare_digest(r["log_proof"].encode("utf-8"), proof):
            item["access_token"] = r["access_token"]
        found.append(item)
    return {"log_sha256": digest, "certificates": found}


@app.post("/api/v1/demo-certify", status_code=201)
def demo_certify(request: Request) -> dict[str, Any]:
    """Generate a DEMO document with sample data, to try the QR and SHA-256 verification flow.

    It is stored with status DEMO, is never signed and never shows as a valid certificate.
    """
    sample = CertifyRequest(
        session_id=f"{DEMO_SESSION_PREFIX}{datetime.now(timezone.utc).strftime('%Y%m%d_%H%M%S')}",
        pvt=PvtData(
            latitude=40.416775,
            longitude=-3.703790,
            altitude_m=650.2,
            gst_wn=1401,
            gst_tow=465514,
            hdop=0.9,
            pdop=1.5,
        ),
        osnma=OsnmaData(
            status="AUTHENTICATED",
            authenticated_sv_count=5,
            public_key_id=1,
            tesla_root_verified=True,
            satellites=[
                SatelliteEvidence(prn="E04", inav_iode=42, mac_verified=True, key_tow=465510, cn0_dbhz=44.2, elevation_deg=62, azimuth_deg=45),
                SatelliteEvidence(prn="E09", inav_iode=42, mac_verified=True, key_tow=465510, cn0_dbhz=41.8, elevation_deg=48, azimuth_deg=135),
                SatelliteEvidence(prn="E11", inav_iode=43, mac_verified=True, key_tow=465510, cn0_dbhz=39.6, elevation_deg=35, azimuth_deg=220),
                SatelliteEvidence(prn="E24", inav_iode=42, mac_verified=True, key_tow=465510, cn0_dbhz=42.1, elevation_deg=54, azimuth_deg=305),
                SatelliteEvidence(prn="E31", inav_iode=42, mac_verified=True, key_tow=465510, cn0_dbhz=38.4, elevation_deg=28, azimuth_deg=175),
            ],
        ),
        anti_spoofing=AntiSpoofingData(server_vs_gst_delta_ms=1180, clock_drift_consistent=True),
    )
    return _issue_certificate(sample, str(request.base_url), demo=True)


def _document_state(demo: bool, sig_info: dict[str, Any]) -> str:
    """Audit F03: `status` is the registry's (VALID, REVOKED, DEMO); this says what kind of document the PDF is."""
    if demo:
        return "demo"
    return {True: "issued", False: "draft"}.get(sig_info.get("signed"), "unknown")


def _revocation_fields(row: sqlite3.Row) -> dict[str, Any]:
    """Audit F14: when and why; both None for a certificate that is not revoked."""
    return {"revoked_at_utc": row["revoked_at_utc"], "revocation_reason": row["revocation_reason"]}


def _record_status(row: sqlite3.Row, evidence: dict[str, Any]) -> str:
    return DEMO_STATUS if _is_demo(evidence, row["session_id"]) else row["status"]


# Audit F16: /verify is reachable by anyone who has the code, so it shows a reduced location.
# The exact coordinates, the track and the session identifier stay in the PDF, which the holder already has.
PUBLIC_COORD_DECIMALS = 2  # about 1.1 km in latitude
PUBLIC_ALTITUDE_STEP_M = 100
PUBLIC_LOCATION_NOTE = (
    "Location rounded to about 1 km because the page was opened with the code only; the QR of the PDF gives the exact "
    "position."
)
FULL_LOCATION_NOTE = "Exact position, shown because the page was opened with the certificate's QR or access link."


def _public_position(lat: Any, lon: Any, alt: Any) -> dict[str, Any]:
    def rnd(v: Any) -> Any:
        return round(float(v), PUBLIC_COORD_DECIMALS) if isinstance(v, (int, float)) else None

    return {
        "latitude": rnd(lat),
        "longitude": rnd(lon),
        "altitude_m": (
            int(round(float(alt) / PUBLIC_ALTITUDE_STEP_M) * PUBLIC_ALTITUDE_STEP_M)
            if isinstance(alt, (int, float))
            else None
        ),
        "location_detail": "reduced",
        "location_precision_m": 1100,
        "location_note": PUBLIC_LOCATION_NOTE,
    }


def _location_fields(row: sqlite3.Row, full: bool) -> dict[str, Any]:
    if not full:
        return _public_position(row["latitude"], row["longitude"], row["altitude_m"])
    return {
        "latitude": row["latitude"],
        "longitude": row["longitude"],
        "altitude_m": row["altitude_m"],
        "location_detail": "full",
        "location_precision_m": None,
        "location_note": FULL_LOCATION_NOTE,
        "session_id": row["session_id"],
    }


def _public_track_summary(fixes: list[dict[str, Any]]) -> dict[str, Any]:
    """How far the track extends, without its points."""
    pts = [(f["lat"], f["lon"]) for f in fixes if isinstance(f.get("lat"), (int, float)) and isinstance(f.get("lon"), (int, float))]
    if not pts:
        return {"fix_count": 0, "extent_m": None}
    lat0 = sum(p[0] for p in pts) / len(pts)
    dy = (max(p[0] for p in pts) - min(p[0] for p in pts)) * 111_320.0
    dx = (max(p[1] for p in pts) - min(p[1] for p in pts)) * 111_320.0 * math.cos(math.radians(lat0))
    extent = math.hypot(dx, dy)
    return {"fix_count": len(pts), "extent_m": int(round(extent / 100.0) * 100)}


def _track_points(fixes: list[dict[str, Any]], limit: int = 1000) -> list[dict[str, Any]]:
    """The track for the map, thinned evenly to `limit` points; the PDF and the log have all of them."""
    step = max(1, math.ceil(len(fixes) / limit))
    return [{"lat": f["lat"], "lon": f["lon"], "cls": f.get("cls")} for f in fixes[::step]]


@app.get("/api/v1/verify/{csv_code}")
def verify_csv(
    csv_code: str, request: Request, lang: str = "en", x_trisat_access: str | None = Header(default=None)
) -> dict[str, Any]:
    code = csv_code.strip().upper()
    with get_db() as conn:
        row = conn.execute("SELECT * FROM certificates WHERE csv_code = ?", (code,)).fetchone()
    if not row:
        raise HTTPException(status_code=404, detail="Certificate CSV not found in TRISAT registry.")

    variant = _get_or_create_variant(row, lang, str(request.base_url))
    evidence = json.loads(row["evidence_json"])
    pvt = evidence.get("pvt", {})
    osnma = evidence.get("osnma", {})
    demo = _is_demo(evidence, row["session_id"])
    full = demo or _has_access(row, x_trisat_access)
    common = {
        "document_state": _document_state(demo, variant["signature"]),
        **_revocation_fields(row),
        # Whether this lookup may download the PDF, and whether a token was sent that is not the right one
        "pdf_access": full,
        "access_token_rejected": bool(x_trisat_access) and not full,
    }

    if evidence.get("kind") == "TRAJECTORY":
        return {
            "csv_code": row["csv_code"],
            "kind": "TRAJECTORY",
            "status": row["status"],
            "demo": False,
            **common,
            "position_source": POSITION_SOURCE_TRAJECTORY,
            "position_source_label": POSITION_SOURCE_TRAJECTORY_LABEL,
            "osnma_status": row["osnma_status"],
            "auth_sv_count": row["auth_sv_count"],
            **_location_fields(row, full),
            "track_summary": _public_track_summary(evidence.get("fixes", [])),
            **({"track": _track_points(evidence.get("fixes", []))} if full else {}),
            "log_sha256": evidence.get("log_sha256"),
            "platform": evidence.get("platform"),
            "app_version": evidence.get("app_version"),
            "start_utc": evidence.get("start_utc"),
            "end_utc": evidence.get("end_utc"),
            "duration_s": evidence.get("duration_s"),
            "auth_fix_s": evidence.get("auth_fix_s"),
            "approx_fix_s": evidence.get("approx_fix_s"),
            "inconsistent_s": evidence.get("inconsistent_s"),
            # None for certificates issued before 2026-12-21 (audit F07)
            "unauthenticated_s": evidence.get("unauthenticated_s"),
            "auth_window_s": evidence.get("auth_window_s"),
            "auth_earlier_count": evidence.get("auth_earlier_count"),
            "auth_earlier_max_age_s": evidence.get("auth_earlier_max_age_s"),
            "unauthenticated_count": evidence.get("unauthenticated_count"),
            "strong_cno_dbhz": evidence.get("strong_cno_dbhz"),
            "cno_floors_dbhz": evidence.get("cno_floors_dbhz"),
            "cno_floor_per_fix_count": evidence.get("cno_floor_per_fix_count"),
            "cno_floor_from_settings_count": evidence.get("cno_floor_from_settings_count"),
            "weak_signal_fix_count": evidence.get("weak_signal_fix_count"),
            "no_fix_s": evidence.get("no_fix_s"),
            "first_auth_fix_after_s": evidence.get("first_auth_fix_after_s"),
            "auth_fix_count": evidence.get("auth_fix_count"),
            # None for certificates issued before 2026-12-21
            "auth_fix_unchecked_count": evidence.get("auth_fix_unchecked_count"),
            "auth_fix_limited_check_count": evidence.get("auth_fix_limited_check_count"),
            "auth_fix_cross_checked_count": evidence.get("auth_fix_cross_checked_count"),
            "authenticated_svs_used": evidence.get("authenticated_svs_used", []),
            "kroot_verified": evidence.get("kroot_verified"),
            "kroot_pkid": evidence.get("kroot_pkid"),
            "kroot_source": evidence.get("kroot_source", "broadcast_pages"),
            "kroot_source_label": evidence.get("kroot_source_label", "assembled from broadcast pages"),
            "tags_authenticated": evidence.get("tags_authenticated"),
            "slow_mac_tags_authenticated": evidence.get("slow_mac_tags_authenticated", 0),
            "tags_failed": evidence.get("tags_failed"),
            "kroot_rejected": evidence.get("kroot_rejected"),
            "tesla_keys_rejected": evidence.get("tesla_keys_rejected"),
            "server_verified": evidence.get("server_verified", True),
            "server_overrides": evidence.get("server_overrides", 0),
            "alerts": evidence.get("alerts", []),
            "prominent_warning": evidence.get("prominent_warning", False),
            "ephemeris_count": evidence.get("ephemeris_count"),
            "osnma_transitions": evidence.get("osnma_transitions", []),
            "sky_tracks": evidence.get("sky_tracks", {}),
            "evidence_sha256": row["evidence_sha256"],
            "issued_at_utc": row["issued_at_utc"],
            **_variant_fields(row, variant),
        }

    return {
        "csv_code": row["csv_code"],
        "kind": "SINGLE_POSITION",
        "status": _record_status(row, evidence),
        "demo": demo,
        **common,
        "position_source": POSITION_SOURCE_DECLARED,
        "position_source_label": POSITION_SOURCE_DECLARED_LABEL,
        "osnma_status": row["osnma_status"],
        "auth_sv_count": row["auth_sv_count"],
        **_location_fields(row, full),
        "hdop": pvt.get("hdop"),
        "pdop": pvt.get("pdop"),
        "horizontal_error_m": pvt.get("horizontal_error_m"),
        "gst_wn": row["gst_wn"],
        "gst_tow": row["gst_tow"],
        "satellites": osnma.get("satellites", []),
        "evidence_sha256": row["evidence_sha256"],
        "issued_at_utc": row["issued_at_utc"],
        **_variant_fields(row, variant),
    }


@app.get("/api/v1/certificates/{csv_code}/pdf")
def download_pdf(
    csv_code: str, request: Request, lang: str = "en", x_trisat_access: str | None = Header(default=None)
) -> Response:
    code = csv_code.strip().upper()
    with get_db() as conn:
        row = conn.execute("SELECT * FROM certificates WHERE csv_code = ?", (code,)).fetchone()
    if not row:
        raise HTTPException(status_code=404, detail="Certificate PDF not found.")
    if row["status"] == "REVOKED":
        raise HTTPException(
            status_code=410,
            detail=f"This certificate was revoked on {row['revoked_at_utc'] or 'an unrecorded date'}: "
            f"{row['revocation_reason'] or 'no reason recorded'}. Its PDF is no longer served.",
        )
    if not _is_demo(json.loads(row["evidence_json"]), row["session_id"]) and not _has_access(row, x_trisat_access):
        # Audit F16: the PDF has the exact position and track, so the code alone does not give it
        raise HTTPException(
            status_code=403,
            detail="The PDF needs the certificate's access link: open the page with the QR of the PDF. "
            "If the certificate has no such QR (issued before 2026-12-21), ask the issuer for an access link.",
        )
    variant = _get_or_create_variant(row, lang, str(request.base_url))
    if variant["integrity"] != "MATCH":
        # Audit F14: never serve a stored copy that is not the file registered for this variant
        raise HTTPException(
            status_code=409,
            detail="The stored PDF does not match the SHA-256 registered when it was made, so it is not served. "
            "Contact the issuer.",
        )
    return FileResponse(
        variant["path"],
        media_type="application/pdf",
        filename=f"TRISAT_{code}_{variant['lang']}.pdf",
    )


app.mount("/verify/assets", StaticFiles(directory=str(STATIC_DIR)), name="verify-assets")
app.mount("/pricing/assets", StaticFiles(directory=str(STATIC_DIR)), name="pricing-assets")


@app.get("/verify", response_class=HTMLResponse)
@app.get("/verify/{csv_code}", response_class=HTMLResponse)
def verify_page(csv_code: str | None = None) -> HTMLResponse:
    return HTMLResponse((STATIC_DIR / "index.html").read_text(encoding="utf-8"))


@app.get("/pricing", response_class=HTMLResponse)
@app.get("/pricing/", response_class=HTMLResponse)
def pricing_page() -> HTMLResponse:
    return HTMLResponse((STATIC_DIR / "pricing.html").read_text(encoding="utf-8"))


app.mount("/", StaticFiles(directory=str(STATIC_DIR), html=True), name="static")
