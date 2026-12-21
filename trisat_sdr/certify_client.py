"""Client for submitting TRISAT OS-NMA + PVT snapshots to trisat_web /api/v1/certify."""

from __future__ import annotations

from datetime import datetime, timezone
import json
import os
from typing import Any, Dict, List, Optional
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

# Galileo System Time (GST) epoch: 1999-08-22 00:00:00 UTC (18 leap seconds ahead of UTC as of 2017+)
_GST_EPOCH = datetime(1999, 8, 22, 0, 0, 0, tzinfo=timezone.utc)
_TAI_UTC_MINUS_19_LEAP_SECONDS = 18


class CertifierError(RuntimeError):
    """Raised when the certification request is rejected or the server is unreachable."""

    def __init__(self, message: str, status_code: Optional[int] = None) -> None:
        super().__init__(message)
        self.status_code = status_code


def utc_to_gst(dt: Optional[datetime] = None) -> tuple[int, int]:
    """Convert UTC datetime to Galileo System Time (week_number, time_of_week_s)."""
    now = dt or datetime.now(timezone.utc)
    total_s = int((now - _GST_EPOCH).total_seconds()) + _TAI_UTC_MINUS_19_LEAP_SECONDS
    wn = max(0, total_s // 604800)
    tow = max(0, total_s % 604800)
    return wn, tow


def build_certify_payload(
    snapshot: Dict[str, Any],
    session_id: Optional[str] = None,
    verify_base_url: Optional[str] = None,
) -> Dict[str, Any]:
    """Build a /api/v1/certify JSON payload from a TrisatSdrReceiver.get_status_snapshot() dict.

    Preserves honest data provenance: simulated snapshots never claim OS-NMA authentication.
    """
    pvt = snapshot.get("pvt")
    if not pvt or not pvt.get("valid_fix"):
        raise ValueError("Cannot certify position without a valid PVT fix.")

    osnma = snapshot.get("osnma") or {}
    source = snapshot.get("source", "simulated")
    is_simulated = source == "simulated" or osnma.get("status") == "simulated"

    auth_svids = [int(sv) for sv in (osnma.get("authenticated_svids") or [])]
    auth_sv_set = set(auth_svids)
    tesla_ok = bool(osnma.get("tesla_chain_verified")) and bool(osnma.get("dsm_kroot_ecdsa_verified"))

    if is_simulated:
        osnma_status = "SIMULATED"
        auth_count = 0
        tesla_ok = False
    elif len(auth_svids) >= 4 and tesla_ok:
        osnma_status = "AUTHENTICATED"
        auth_count = len(auth_svids)
    else:
        osnma_status = "UNVERIFIED"
        auth_count = len(auth_svids)

    satellites: List[Dict[str, Any]] = []
    for sat in pvt.get("satellites") or []:
        if sat.get("constellation") != "GALILEO":
            continue
        svid = int(sat.get("svid", 0))
        if svid <= 0:
            continue
        mac_verified = (not is_simulated) and (svid in auth_sv_set) and bool(sat.get("has_osnma"))
        satellites.append(
            {
                "prn": f"E{svid:02d}",
                "inav_iode": sat.get("inav_iode"),
                "mac_verified": mac_verified,
                "key_tow": sat.get("key_tow"),
                "cn0_dbhz": round(float(sat.get("cn0_dbhz", 0.0)), 2),
            }
        )

    wn_default, tow_default = utc_to_gst()
    gst_wn = int(pvt.get("gst_wn") if pvt.get("gst_wn") is not None else wn_default)
    gst_tow = int(pvt.get("gst_tow") if pvt.get("gst_tow") is not None else tow_default)

    sid = session_id or f"trisat_sdr_{datetime.now(timezone.utc).strftime('%Y%m%d_%H%M%S')}"
    payload: Dict[str, Any] = {
        "session_id": sid,
        "pvt": {
            "latitude": float(pvt["latitude_deg"]),
            "longitude": float(pvt["longitude_deg"]),
            "altitude_m": float(pvt["altitude_m"]) if pvt.get("altitude_m") is not None else None,
            "gst_wn": gst_wn,
            "gst_tow": gst_tow,
            "hdop": float(pvt["hdop"]) if pvt.get("hdop") is not None else None,
            "pdop": float(pvt["pdop"]) if pvt.get("pdop") is not None else None,
        },
        "osnma": {
            "status": osnma_status,
            "authenticated_sv_count": auth_count,
            "public_key_id": osnma.get("pkid"),
            "tesla_root_verified": tesla_ok,
            "satellites": satellites,
        },
        "anti_spoofing": {
            "server_vs_gst_delta_ms": osnma.get("server_vs_gst_delta_ms"),
            "clock_drift_consistent": not is_simulated,
        },
    }
    if verify_base_url:
        payload["verify_base_url"] = verify_base_url
    return payload


def submit_certification(
    snapshot: Dict[str, Any],
    certifier_url: Optional[str] = None,
    session_id: Optional[str] = None,
    verify_base_url: Optional[str] = None,
    timeout_s: float = 10.0,
    api_key: Optional[str] = None,
) -> Dict[str, Any]:
    """Send a TRISAT snapshot to trisat_web POST /api/v1/certify and return the issued certificate.

    The certifier only accepts declared positions with its operator key (TRISAT_CERTIFY_API_KEY, the same variable on
    both sides). Without a key the request is still sent, so that the certifier's own reason is reported.
    """
    base = (certifier_url or os.getenv("TRISAT_CERTIFIER_URL") or "http://127.0.0.1:8096").rstrip("/")
    payload = build_certify_payload(snapshot, session_id=session_id, verify_base_url=verify_base_url)
    body = json.dumps(payload).encode("utf-8")
    headers = {"Content-Type": "application/json"}
    key = api_key or os.getenv("TRISAT_CERTIFY_API_KEY")
    if key:
        headers["X-TRISAT-Key"] = key
    req = Request(
        f"{base}/api/v1/certify",
        data=body,
        headers=headers,
        method="POST",
    )
    try:
        with urlopen(req, timeout=timeout_s) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except HTTPError as exc:
        detail = exc.read().decode("utf-8", errors="replace")
        raise CertifierError(f"Certifier rejected request ({exc.code}): {detail}", status_code=exc.code) from exc
    except URLError as exc:
        raise CertifierError(f"Could not reach certifier at {base}: {exc.reason}", status_code=502) from exc
