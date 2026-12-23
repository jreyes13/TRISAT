"""TRISAT session log parser, Galileo I/NAV ephemeris decoder, and trajectory summary builder.

Ports the reference parsing and orbit math from:
  - trisat_web/src/components/playbackData.ts
  - trisat_web/src/components/logAnalysis.ts
"""

from __future__ import annotations

import hashlib
import math
import re
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path
from statistics import median
from typing import Any

from osnma_verifier import AUTHENTICATION_VALIDITY_S, EPHEMERIS_VALIDITY_S, EuspaTrustAnchors, OsnmaLiveVerifier, load_euspa_trust_anchors, parse_inav_page

PI_GAL = 3.1415926535898  # Galileo OS SIS ICD prescribed pi
MU = 3.986004418e14
OMEGA_EARTH = 7.2921151467e-5
WEEK_SECONDS = 604800
GPS_EPOCH_S = datetime(1980, 1, 6, 0, 0, 0, tzinfo=timezone.utc).timestamp()
GPS_MINUS_UTC_S = 18
MAX_EPHEMERIS_AGE_S = 4 * 3600
GAP_BREAK_S = 15.0

LINE_RE = re.compile(r"^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?Z)\s+\[([A-Z0-9_-]+)\]\s?(.*)$")
INAV_RE = re.compile(r"^E(\d{2})\s+(\S+)\s+WT(\d+)\s+CRC (OK|FAIL)")


def _parse_iso_utc(ts: str) -> float:
    return datetime.fromisoformat(ts.replace("Z", "+00:00")).timestamp()


def _bit(data: bytes, i: int) -> int:
    return (data[i >> 3] >> (7 - (i & 7))) & 1


def _read_u(data: bytes, offset: int, length: int) -> int:
    v = 0
    for i in range(length):
        v = (v << 1) | _bit(data, offset + i)
    return v


def _read_s(data: bytes, offset: int, length: int, exponent: int) -> float:
    v = _read_u(data, offset, length)
    if v >= (1 << (length - 1)):
        v -= 1 << length
    return float(v) * (2.0 ** exponent)


def inav_word_from_page(hex_str: str) -> bytes | None:
    """Extract the 128-bit I/NAV word (16 bytes, MSB first) from 29-, 30-, or 32-byte layouts."""
    s = hex_str.strip()
    if len(s) % 2 != 0 or not re.fullmatch(r"[0-9A-Fa-f]+", s):
        return None
    raw = bytes.fromhex(s)
    if len(raw) == 29:
        odd_offset = 114
    elif len(raw) == 30:
        odd_offset = 120
    elif len(raw) == 32:
        swapped = bytearray(32)
        for w in range(8):
            for k in range(4):
                swapped[w * 4 + k] = raw[w * 4 + 3 - k]
        raw = bytes(swapped)
        odd_offset = 128
    else:
        return None

    if _bit(raw, 0) != 0 or _bit(raw, odd_offset) != 1 or _bit(raw, 1) != 0:
        return None

    word = bytearray(16)
    for i in range(112):
        if _bit(raw, 2 + i):
            word[i >> 3] |= 1 << (7 - (i & 7))
    for i in range(16):
        if _bit(raw, odd_offset + 2 + i):
            dst = 112 + i
            word[dst >> 3] |= 1 << (7 - (dst & 7))
    return bytes(word)


@dataclass
class GalileoEphemeris:
    svid: int
    iod_nav: int
    toe: float
    m0: float
    e: float
    sqrt_a: float
    omega0: float
    i0: float
    omega: float
    idot: float
    omega_dot: float
    delta_n: float
    cuc: float
    cus: float
    crc: float
    crs: float
    cic: float
    cis: float
    healthy: bool


def decode_ephemeris(svid: int, words: list[bytes]) -> GalileoEphemeris | None:
    w1, w2, w3, w4, w5 = words
    iod = _read_u(w1, 6, 10)
    if _read_u(w2, 6, 10) != iod or _read_u(w3, 6, 10) != iod or _read_u(w4, 6, 10) != iod:
        return None
    word_svid = _read_u(w4, 16, 6)
    if word_svid != 0 and word_svid != svid:
        return None
    return GalileoEphemeris(
        svid=svid,
        iod_nav=iod,
        toe=float(_read_u(w1, 16, 14) * 60),
        m0=_read_s(w1, 30, 32, -31) * PI_GAL,
        e=_read_u(w1, 62, 32) * (2.0 ** -33),
        sqrt_a=_read_u(w1, 94, 32) * (2.0 ** -19),
        omega0=_read_s(w2, 16, 32, -31) * PI_GAL,
        i0=_read_s(w2, 48, 32, -31) * PI_GAL,
        omega=_read_s(w2, 80, 32, -31) * PI_GAL,
        idot=_read_s(w2, 112, 14, -43) * PI_GAL,
        omega_dot=_read_s(w3, 16, 24, -43) * PI_GAL,
        delta_n=_read_s(w3, 40, 16, -43) * PI_GAL,
        cuc=_read_s(w3, 56, 16, -29),
        cus=_read_s(w3, 72, 16, -29),
        crc=_read_s(w3, 88, 16, -5),
        crs=_read_s(w3, 104, 16, -5),
        cic=_read_s(w4, 22, 16, -29),
        cis=_read_s(w4, 38, 16, -29),
        healthy=_read_u(w5, 67, 6) == 0,
    )


class EphemerisCollector:
    """Collects I/NAV words 1-5 per Galileo satellite and decodes each unique IODnav."""

    def __init__(self) -> None:
        self._words: dict[int, list[bytes | None]] = {}
        self.ephemerides: dict[int, list[GalileoEphemeris]] = {}

    def add_page(self, svid: int, hex_str: str) -> None:
        word = inav_word_from_page(hex_str)
        if not word:
            return
        wtype = _read_u(word, 0, 6)
        if wtype < 1 or wtype > 5:
            return
        slots = self._words.setdefault(svid, [None, None, None, None, None])
        slots[wtype - 1] = word
        if any(s is None for s in slots):
            return
        eph = decode_ephemeris(svid, [s for s in slots if s is not None])
        if not eph or eph.sqrt_a < 5000:
            return
        lst = self.ephemerides.setdefault(svid, [])
        if not any(x.iod_nav == eph.iod_nav and x.toe == eph.toe for x in lst):
            lst.append(eph)

    @property
    def count(self) -> int:
        return sum(len(v) for v in self.ephemerides.values())


def utc_to_gst_tow(utc_s: float) -> float:
    gps_s = (utc_s - GPS_EPOCH_S) + GPS_MINUS_UTC_S
    return gps_s % WEEK_SECONDS


def _week_wrap(dt: float) -> float:
    if dt > WEEK_SECONDS / 2:
        return dt - WEEK_SECONDS
    if dt < -WEEK_SECONDS / 2:
        return dt + WEEK_SECONDS
    return dt


def satellite_position(eph: GalileoEphemeris, tow: float) -> tuple[float, float, float]:
    """Galileo ECEF position (m) at GST time of week `tow`, Galileo OS SIS ICD §5.1.1."""
    a = eph.sqrt_a * eph.sqrt_a
    tk = _week_wrap(tow - eph.toe)
    n = math.sqrt(MU / (a * a * a)) + eph.delta_n
    m = eph.m0 + n * tk
    ecc_anom = m
    for _ in range(12):
        ecc_anom = m + eph.e * math.sin(ecc_anom)
    v = math.atan2(math.sqrt(1.0 - eph.e * eph.e) * math.sin(ecc_anom), math.cos(ecc_anom) - eph.e)
    phi = v + eph.omega
    s2 = math.sin(2.0 * phi)
    c2 = math.cos(2.0 * phi)
    u = phi + eph.cus * s2 + eph.cuc * c2
    r = a * (1.0 - eph.e * math.cos(ecc_anom)) + eph.crs * s2 + eph.crc * c2
    inc = eph.i0 + eph.cis * s2 + eph.cic * c2 + eph.idot * tk
    xp = r * math.cos(u)
    yp = r * math.sin(u)
    om = eph.omega0 + (eph.omega_dot - OMEGA_EARTH) * tk - OMEGA_EARTH * eph.toe
    return (
        xp * math.cos(om) - yp * math.cos(inc) * math.sin(om),
        xp * math.sin(om) + yp * math.cos(inc) * math.cos(om),
        yp * math.sin(inc),
    )


def geodetic_to_ecef(lat_deg: float, lon_deg: float, h: float) -> tuple[float, float, float]:
    a = 6378137.0
    f = 1.0 / 298.257223563
    e2 = f * (2.0 - f)
    lat = math.radians(lat_deg)
    lon = math.radians(lon_deg)
    n = a / math.sqrt(1.0 - e2 * (math.sin(lat) ** 2))
    return (
        (n + h) * math.cos(lat) * math.cos(lon),
        (n + h) * math.cos(lat) * math.sin(lon),
        (n * (1.0 - e2) + h) * math.sin(lat),
    )


def azimuth_elevation(
    rx: tuple[float, float, float],
    lat_deg: float,
    lon_deg: float,
    sat: tuple[float, float, float],
) -> tuple[float, float]:
    lat = math.radians(lat_deg)
    lon = math.radians(lon_deg)
    dx, dy, dz = sat[0] - rx[0], sat[1] - rx[1], sat[2] - rx[2]
    e = -math.sin(lon) * dx + math.cos(lon) * dy
    n = -math.sin(lat) * math.cos(lon) * dx - math.sin(lat) * math.sin(lon) * dy + math.cos(lat) * dz
    u = math.cos(lat) * math.cos(lon) * dx + math.cos(lat) * math.sin(lon) * dy + math.sin(lat) * dz
    az = (math.degrees(math.atan2(e, n)) + 360.0) % 360.0
    el = math.degrees(math.atan2(u, math.hypot(e, n)))
    return az, el


def _pick_ephemeris(lst: list[GalileoEphemeris], tow: float) -> GalileoEphemeris | None:
    best: GalileoEphemeris | None = None
    best_dt = float("inf")
    for eph in lst:
        dt = abs(_week_wrap(tow - eph.toe))
        if dt < best_dt:
            best = eph
            best_dt = dt
    return best if (best is not None and best_dt <= MAX_EPHEMERIS_AGE_S) else None


def compute_sky_tracks(
    collector: EphemerisCollector,
    ref_lat: float,
    ref_lon: float,
    ref_h: float,
    start_s: float,
    end_s: float,
    step_s: float = 15.0,
) -> dict[str, list[dict[str, float]]]:
    rx = geodetic_to_ecef(ref_lat, ref_lon, ref_h)
    out: dict[str, list[dict[str, float]]] = {}
    for svid, lst in sorted(collector.ephemerides.items()):
        prn = f"E{svid:02d}"
        pts: list[dict[str, float]] = []
        t = start_s
        while t <= end_s + 0.5:
            tow = utc_to_gst_tow(t)
            eph = _pick_ephemeris(lst, tow)
            if eph is not None:
                az, el = azimuth_elevation(rx, ref_lat, ref_lon, satellite_position(eph, tow))
                if el >= -2.0:
                    pts.append({"utc_s": round(t, 1), "az": round(az, 1), "el": round(el, 1)})
            t += step_s
        if pts:
            out[prn] = pts
    return out


# Audit F11: signals below this are weak; a fix that used one is approximate, whatever floor the app had selected
STRONG_CNO_DBHZ = 35
CNO_FLOOR_RE = re.compile(r"min C/N0 (\d+) dB-Hz")
WEAK_SVS_RE = re.compile(r"weak signals used: ([E\d,]+)")
SETTINGS_FLOOR_RE = re.compile(r"minimum E1 C/N0[^\d]{0,40}(\d+) dB-Hz", re.IGNORECASE)


PHONE_CNO_RE = re.compile(r"\bE(\d{1,2}) sig 0 [\d.]+ m ([\d.]+) dB-Hz")


def e1_cno_from_rawx(msg: str) -> list[tuple[str, float]]:
    """Galileo E1 C/N0 of one [RAWX] line: the phone's text, a UBX-RXM-RAWX frame or its bare payload in hex."""
    if msg.startswith("PHONE "):
        return [(f"E{int(sv):02d}", float(cno)) for sv, cno in PHONE_CNO_RE.findall(msg)]
    hex_part = msg.strip()
    if len(hex_part) % 2 or not re.fullmatch(r"[0-9A-Fa-f]{32,}", hex_part):
        return []
    data = bytes.fromhex(hex_part)
    if data[:4] == b"\xb5\x62\x02\x15":
        size = int.from_bytes(data[4:6], "little")
        if len(data) != size + 8:
            return []
        ck_a = ck_b = 0
        for byte in data[2:-2]:
            ck_a = (ck_a + byte) & 0xFF
            ck_b = (ck_b + ck_a) & 0xFF
        if data[-2:] != bytes((ck_a, ck_b)):
            return []
        data = data[6:-2]
    if len(data) < 16 or len(data) != 16 + 32 * data[11]:
        return []
    out = []
    for k in range(16, len(data), 32):
        gnss_id, svid, sig_id, cno = data[k + 20], data[k + 21], data[k + 22], data[k + 26]
        if gnss_id == 2 and sig_id in (0, 1) and 1 <= svid <= 36 and cno > 0:
            out.append((f"E{svid:02d}", float(cno)))
    return out


def _cno_summary(samples: dict[str, list[float]]) -> dict[str, dict[str, float]]:
    """Per satellite: median, lowest and highest E1 C/N0 of the session, as the receiver reported them."""
    return {
        prn: {"median": round(median(v), 1), "min": round(min(v), 1), "max": round(max(v), 1), "epochs": len(v)}
        for prn, v in sorted(samples.items())
    }


def classify_fix(message: str, pdop: float | None) -> str:
    """Classify fix per PositionTrust.kt rules."""
    if re.search(r"residual check FAILED", message, re.IGNORECASE):
        return "inconsistent"
    # Another set of satellites also passed the residual test with a position far away (apps from 2026-12-21)
    if re.search(r"residual check AMBIGUOUS", message, re.IGNORECASE):
        return "ambiguous"
    if re.search(r"approximate", message, re.IGNORECASE) or WEAK_SVS_RE.search(message):
        return "approximate"
    if pdop is not None and pdop > 10.0:
        return "weak-geometry"
    return "authenticated"


def _nmea_lat_lon(value: str, hemi: str) -> float | None:
    if not value or "." not in value:
        return None
    dot = value.index(".")
    deg_len = dot - 2
    if deg_len < 1:
        return None
    try:
        deg = float(value[:deg_len])
        minutes = float(value[deg_len:])
    except ValueError:
        return None
    v = deg + minutes / 60.0
    return -v if hemi in ("S", "W") else v


def _detect_platform_and_version(headers: list[str]) -> tuple[str, str]:
    joined = " | ".join(headers)
    platform = "Unknown"
    for p in ("Android", "iPadOS", "iOS", "macOS", "Windows", "Linux"):
        if re.search(rf"\b{p}\b", joined, re.IGNORECASE):
            platform = p
            break
    ver_m = re.search(r"\bv?(\d+\.\d+(?:\.\d+)?)\b", joined)
    version = ver_m.group(1) if ver_m else "-"
    return platform, version


def parse_trajectory_log(
    raw_bytes: bytes,
    anchors: EuspaTrustAnchors | None = None,
    clock_offset_s: float = 0.0,
) -> dict[str, Any]:
    """Parse a raw TRISAT session log and mandatorily re-verify OSNMA + fix classes on the server."""
    log_sha256 = hashlib.sha256(raw_bytes).hexdigest()
    text = raw_bytes.decode("utf-8-sig", errors="replace")

    trust_anchors = anchors or load_euspa_trust_anchors()
    verifier = OsnmaLiveVerifier(trust_anchors, clock_offset_s=clock_offset_s)

    headers: list[str] = []
    start_s: float | None = None
    end_s: float | None = None

    collector = EphemerisCollector()
    inav_simulated = 0
    inav_crc_ok = 0

    app_kroot_verified = False
    app_tags_authenticated = 0
    app_tags_failed = 0
    app_kroot_rejected = 0
    app_tesla_keys_rejected = 0

    # Audit F18: what the app wrote about the clock that stamped the log ([CLOCK] lines, apps from 2026-12-22)
    clock: dict[str, Any] = {"recorded": False, "sources": [], "max_uncertainty_s": None, "max_offset_s": None, "jumps": 0}

    cno_samples: dict[str, list[float]] = {}
    raw_fixes: list[dict[str, Any]] = []
    settings_floor: int | None = None
    gga_points: list[dict[str, Any]] = []
    last_gga_sec = -1

    osnma_transitions: list[dict[str, Any]] = []
    last_osnma_tier = -1
    svs_used_in_any_fix: set[str] = set()

    for raw_line in text.splitlines():
        line = raw_line.rstrip("\r")
        if not line.strip():
            continue
        if line.startswith("#"):
            if len(headers) < 10:
                headers.append(line.lstrip("# ").strip())
            continue
        m = LINE_RE.match(line)
        if not m:
            continue
        utc_s = _parse_iso_utc(m.group(1))
        cat = m.group(2)
        msg = m.group(3)
        if start_s is None or utc_s < start_s:
            start_s = utc_s
        if end_s is None or utc_s > end_s:
            end_s = utc_s

        floor_m = SETTINGS_FLOOR_RE.search(msg)
        if floor_m and not msg.startswith("FIX "):
            settings_floor = int(floor_m.group(1))  # older apps report the floor only when it is set

        if cat == "INAV-SIMULATED":
            inav_simulated += 1
        elif cat == "INAV":
            im = INAV_RE.match(msg)
            if im and im.group(4) == "OK":
                inav_crc_ok += 1
                svid = int(im.group(1))
                hex_part = msg.strip().split()[-1]
                collector.add_page(svid, hex_part)
                page = parse_inav_page(svid, hex_part)
                if page is not None:
                    verifier.ingest(page, utc_s)
        elif cat == "RAWX":
            for prn, cno in e1_cno_from_rawx(msg):
                cno_samples.setdefault(prn, []).append(cno)
        elif cat == "RX":
            s = msg.strip()
            if s.startswith("$"):
                f = s.split("*")[0].split(",")
                if len(f) >= 10 and f[0].endswith("GGA"):
                    try:
                        q = int(f[6])
                    except ValueError:
                        q = 0
                    lat = _nmea_lat_lon(f[2], f[3])
                    lon = _nmea_lat_lon(f[4], f[5])
                    if q > 0 and lat is not None and lon is not None:
                        sec = int(utc_s)
                        if sec != last_gga_sec:
                            last_gga_sec = sec
                            try:
                                alt = float(f[9]) if f[9] else 0.0
                            except ValueError:
                                alt = 0.0
                            gga_points.append({"utc_s": round(utc_s, 3), "lat": lat, "lon": lon, "alt": alt})
        elif cat == "CLOCK":
            clock["recorded"] = True
            source = msg.split(" · ")[0].removeprefix("source ").strip()
            if source not in clock["sources"]:
                clock["sources"].append(source)
            for key, pattern in (("max_uncertainty_s", r"uncertainty ([\d.]+) s"), ("max_offset_s", r"offset [+-]([\d.]+) s")):
                value = re.search(pattern, msg)
                if value:
                    clock[key] = max(clock[key] or 0.0, float(value.group(1)))
            if " · JUMP " in msg:
                clock["jumps"] += 1
        elif cat == "OSNMA-DSM":
            if msg.startswith("DSM-KROOT "):
                hex_part = msg[len("DSM-KROOT "):].split()[0]
                if len(hex_part) % 2 == 0:
                    try:
                        dsm_bytes = bytes.fromhex(hex_part)
                    except ValueError:
                        dsm_bytes = None
                    if dsm_bytes is not None:
                        verifier.restore_dsm_kroot(dsm_bytes, utc_s)
        elif cat == "OSNMA":
            kind = msg.split(":", 1)[0].strip()
            if kind == "KrootVerified":
                app_kroot_verified = True
            elif kind == "KrootRejected":
                app_kroot_rejected += 1
            elif kind == "TeslaKeyRejected":
                app_tesla_keys_rejected += 1
            elif kind == "TagAuthenticated":
                app_tags_authenticated += 1
            elif kind == "TagFailed":
                app_tags_failed += 1
        elif cat == "OSNMA-STATUS":
            st_head = msg.split(" · ")[0].strip()
            tier = 2 if st_head.upper().startswith("AUTHENTICATED") else (1 if "I/NAV RECEIVED" in st_head.upper() else 0)
            if tier != last_osnma_tier:
                last_osnma_tier = tier
                osnma_transitions.append({"utc_s": round(utc_s, 3), "tier": tier})
        elif cat == "AUTH-PVT":
            if msg.startswith("FIX "):
                parts = msg.split(" · ")
                coords = parts[0][4:].split(",")
                if len(coords) >= 3:
                    try:
                        lat, lon, h = float(coords[0]), float(coords[1]), float(coords[2])
                    except ValueError:
                        continue
                    pdop_m = re.search(r"PDOP ([\d.]+)", msg)
                    pdop = float(pdop_m.group(1)) if pdop_m else None
                    sv_m = re.search(r"\b\d+ SVs ([E\d,]+)", msg)
                    svids = sv_m.group(1).split(",") if sv_m else []
                    svs_used_in_any_fix.update(svids)
                    # Audit F11: C/N0 floor and weak satellites of this fix (apps from 2026-12-21). Older logs give
                    # only the floor in the settings; below the strong floor they cannot show which fixes used a
                    # weak signal, so all of them are counted as approximate.
                    fix_floor_m = CNO_FLOOR_RE.search(msg)
                    weak_m = WEAK_SVS_RE.search(msg)
                    if fix_floor_m:
                        cno_floor, floor_source = int(fix_floor_m.group(1)), "fix"
                    else:
                        cno_floor, floor_source = settings_floor, ("settings" if settings_floor is not None else None)
                    weak_svids = weak_m.group(1).split(",") if weak_m else []
                    app_cls = classify_fix(msg, pdop)
                    if (floor_source == "settings" and cno_floor < STRONG_CNO_DBHZ
                            and app_cls in ("authenticated", "weak-geometry")):
                        app_cls = "approximate"
                    raw_fixes.append({
                        "utc_s": round(utc_s, 3),
                        "lat": lat,
                        "lon": lon,
                        "h": h,
                        "pdop": pdop,
                        "svids": svids,
                        "app_cls": app_cls,
                        "cno_floor": cno_floor,
                        "cno_floor_source": floor_source,
                        "weak_svids": weak_svids,
                    })

    if start_s is None or end_s is None:
        raise ValueError("Log contains no valid timestamped TRISAT records.")
    if inav_simulated > 0:
        raise ValueError("Log contains INAV-SIMULATED data and cannot be certified.")
    if not verifier.has_verified_kroot:
        raise ValueError("No DSM-KROOT could be cryptographically verified from [INAV] pages with the local EUSPA Public Key.")

    # Server recomputes every fix class independently using its own OSNMA verification
    auth_fixes: list[dict[str, Any]] = []
    auth_svs_used: set[str] = set()
    first_auth_fix_s: float | None = None
    server_overrides = 0
    auth_earlier_max_age_s = 0.0

    for rf in raw_fixes:
        utc_s = rf["utc_s"]
        app_cls = rf["app_cls"]
        sv_nums = [int(s[1:]) for s in rf["svids"] if len(s) >= 2 and s[1:].isdigit()]
        any_sv_failed = any(verifier.is_sv_failed_at(sv, utc_s) for sv in sv_nums)
        all_sv_auth = bool(sv_nums) and all(verifier.is_sv_authenticated_at(sv, utc_s) for sv in sv_nums)
        last_auth = [verifier.last_sv_authentication_s(sv, utc_s) for sv in sv_nums]
        tag_age_s = None if (not sv_nums or None in last_auth) else max(utc_s - t for t in last_auth)

        # Audit F07: three different reasons for not counting a fix as green, kept apart
        if app_cls == "inconsistent" or any_sv_failed:
            cls = "inconsistent"  # the ranges did not agree, or a tag failed
        elif app_cls in ("approximate", "weak-geometry", "ambiguous"):
            cls = app_cls
        elif all_sv_auth:
            cls = "authenticated"
        elif tag_age_s is not None and tag_age_s <= EPHEMERIS_VALIDITY_S:
            # The apps use an ephemeris authenticated earlier while it is valid; the certificate asks for a tag
            # within AUTHENTICATION_VALIDITY_S of the fix, so it shows these as amber with the age of the oldest tag.
            cls = "auth-earlier"
            auth_earlier_max_age_s = max(auth_earlier_max_age_s, tag_age_s)
        else:
            cls = "unauthenticated"  # a satellite had no successful tag the server could find

        if cls != app_cls:
            server_overrides += 1

        if cls == "authenticated":
            if first_auth_fix_s is None:
                first_auth_fix_s = utc_s
            auth_svs_used.update(rf["svids"])

        auth_fixes.append({
            "utc_s": utc_s,
            "lat": rf["lat"],
            "lon": rf["lon"],
            "h": rf["h"],
            "pdop": rf["pdop"],
            "svids": rf["svids"],
            "cls": cls,
            "cno_floor": rf["cno_floor"],
            "weak_svids": rf["weak_svids"],
        })

    auth_green_count = sum(1 for f in auth_fixes if f["cls"] == "authenticated")
    # Counted by the server from the satellites each fix used: with four, no satellite was left to cross-check the
    # ranges (no residual test), even though the navigation data was authenticated.
    auth_unchecked_count = sum(1 for f in auth_fixes if f["cls"] == "authenticated" and len(f["svids"]) <= 4)
    # Audit F05: with five there is one satellite to spare, and a 100 m error in one range can still pass the test
    auth_limited_count = sum(1 for f in auth_fixes if f["cls"] == "authenticated" and len(f["svids"]) == 5)
    if auth_green_count == 0:
        raise ValueError("Log contains no server-verified authenticated Galileo OS-NMA fix.")

    # Enrich alerts with UTC timestamp and whether the satellite was used in any position
    detailed_alerts: list[dict[str, Any]] = []
    failed_svs_set: set[str] = set()
    failed_used_in_pos = False
    for al in verifier.alerts:
        prn = al.get("prn")
        used = bool(prn and prn in svs_used_in_any_fix)
        if al["kind"] == "TagFailed" and prn:
            failed_svs_set.add(prn)
            if used:
                failed_used_in_pos = True
        detailed_alerts.append({
            "kind": al["kind"],
            "prn": prn,
            "adkd": al.get("adkd"),
            "utc": datetime.fromtimestamp(al["utc_s"], tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
            "used_in_position": used,
            "message": al["message"],
        })

    prominent_warning = (
        failed_used_in_pos
        or len(failed_svs_set) >= 2
        or verifier.kroot_rejected > 0
        or verifier.rejected_tesla_keys > 0
    )

    # Compute time breakdown across fixes
    duration_s = max(0.0, end_s - start_s)
    auth_fix_s = 0.0
    approx_fix_s = 0.0
    inconsistent_s = 0.0
    unauthenticated_s = 0.0
    for idx, f in enumerate(auth_fixes):
        dt = (auth_fixes[idx + 1]["utc_s"] - f["utc_s"]) if idx + 1 < len(auth_fixes) else 1.0
        dt = min(max(dt, 0.0), GAP_BREAK_S)
        if f["cls"] == "authenticated":
            auth_fix_s += dt
        elif f["cls"] in ("approximate", "weak-geometry", "ambiguous", "auth-earlier"):
            approx_fix_s += dt
        elif f["cls"] == "inconsistent":
            inconsistent_s += dt
        elif f["cls"] == "unauthenticated":
            unauthenticated_s += dt
    no_fix_s = max(0.0, duration_s - auth_fix_s - approx_fix_s - inconsistent_s - unauthenticated_s)

    green_pts = [f for f in auth_fixes if f["cls"] == "authenticated"]
    lats = sorted(f["lat"] for f in green_pts)
    lons = sorted(f["lon"] for f in green_pts)
    hs = sorted(f["h"] for f in green_pts)
    mid = len(green_pts) // 2
    ref_lat, ref_lon, ref_h = lats[mid], lons[mid], hs[mid]

    # Auto-detect stationary point cloud (<= 25 m spread from median) vs moving trajectory
    cos_lat = math.cos(math.radians(ref_lat))
    max_spread_m = 0.0
    for f in auth_fixes:
        dlat_m = (f["lat"] - ref_lat) * 111320.0
        dlon_m = (f["lon"] - ref_lon) * 111320.0 * cos_lat
        d = math.hypot(dlat_m, dlon_m)
        if d > max_spread_m:
            max_spread_m = d
    session_mode = "STATIONARY" if max_spread_m <= 25.0 else "TRAJECTORY"

    sky_tracks = compute_sky_tracks(collector, ref_lat, ref_lon, ref_h, start_s, end_s, step_s=15.0)
    platform, app_version = _detect_platform_and_version(headers)

    return {
        "kind": "TRAJECTORY",
        "session_mode": session_mode,
        "max_spread_m": round(max_spread_m, 1),
        "log_sha256": log_sha256,
        "server_verified": True,
        "server_overrides": server_overrides,
        "app_cross_check": {
            "app_kroot_verified": app_kroot_verified,
            "app_tags_authenticated": app_tags_authenticated,
            "app_tags_failed": app_tags_failed,
            "app_kroot_rejected": app_kroot_rejected,
            "app_tesla_keys_rejected": app_tesla_keys_rejected,
        },
        "platform": platform,
        "app_version": app_version,
        "header": headers[0] if headers else "",
        "start_utc": datetime.fromtimestamp(start_s, tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "end_utc": datetime.fromtimestamp(end_s, tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "start_s": start_s,
        "end_s": end_s,
        "duration_s": round(duration_s, 1),
        "auth_fix_s": round(auth_fix_s, 1),
        "approx_fix_s": round(approx_fix_s, 1),
        "inconsistent_s": round(inconsistent_s, 1),
        "unauthenticated_s": round(unauthenticated_s, 1),
        "auth_window_s": AUTHENTICATION_VALIDITY_S,
        "auth_earlier_count": sum(1 for f in auth_fixes if f["cls"] == "auth-earlier"),
        "auth_earlier_max_age_s": round(auth_earlier_max_age_s, 1),
        "unauthenticated_count": sum(1 for f in auth_fixes if f["cls"] == "unauthenticated"),
        "no_fix_s": round(no_fix_s, 1),
        "strong_cno_dbhz": STRONG_CNO_DBHZ,
        "cno_floors_dbhz": sorted({f["cno_floor"] for f in raw_fixes if f["cno_floor"] is not None}),
        "cno_floor_per_fix_count": sum(1 for f in raw_fixes if f["cno_floor_source"] == "fix"),
        "cno_floor_from_settings_count": sum(1 for f in raw_fixes if f["cno_floor_source"] == "settings"),
        "cno_floor_unknown_count": sum(1 for f in raw_fixes if f["cno_floor_source"] is None),
        "weak_signal_fix_count": sum(1 for f in raw_fixes if f["weak_svids"]),
        "first_auth_fix_after_s": round(max(0.0, first_auth_fix_s - start_s), 1) if first_auth_fix_s is not None else None,
        "auth_fix_count": auth_green_count,
        "auth_fix_unchecked_count": auth_unchecked_count,
        "auth_fix_limited_check_count": auth_limited_count,
        "auth_fix_cross_checked_count": auth_green_count - auth_unchecked_count,
        "total_auth_pvt_count": len(auth_fixes),
        "gga_count": len(gga_points),
        "authenticated_svs_used": sorted(auth_svs_used),
        "kroot_verified": verifier.has_verified_kroot,
        "kroot_pkid": trust_anchors.public_key_id,
        "kroot_source": verifier.kroot_source,
        "kroot_source_label": verifier.kroot_source_label,
        "merkle_root_hex": trust_anchors.merkle_root_hex,
        "tags_authenticated": verifier.verified_tags,
        "slow_mac_tags_authenticated": verifier.verified_slow_mac_tags,
        "tags_failed": verifier.failed_tags,
        "kroot_rejected": verifier.kroot_rejected,
        "log_clock": clock,
        "tesla_keys_rejected": verifier.rejected_tesla_keys,
        "alerts": detailed_alerts,
        "prominent_warning": prominent_warning,
        "inav_crc_ok": inav_crc_ok,
        "ephemeris_count": collector.count,
        "ref_lat": ref_lat,
        "ref_lon": ref_lon,
        "ref_h": ref_h,
        "fixes": auth_fixes,
        "receiver_track": gga_points,
        "osnma_transitions": osnma_transitions,
        "sky_tracks": sky_tracks,
        "sv_cno_dbhz": _cno_summary(cno_samples),
    }
