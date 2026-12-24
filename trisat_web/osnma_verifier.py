"""Server-side Galileo OSNMA cryptographic verifier for TRISAT.

Ports EuspaTrustAnchors.kt and OsnmaLiveVerifier.kt (OSNMA SIS ICD v1.1, Receiver Guidelines v1.3):
  - Trust anchor: local Merkle Tree XML + Public Key XML (never an external server).
  - Verifies DSM-KROOT ECDSA P-256 signature + P_DK padding.
  - Verifies TESLA key chain one-way steps.
  - Verifies ADKD=0, ADKD=4, and ADKD=12 (slow MAC, S + 330 s) tags, plus dummy tags (COP=0).
  - Tracks per-satellite authentication windows and invalidates a satellite on TagFailed until re-verified.
"""

from __future__ import annotations

import hashlib
import hmac
import math
import xml.etree.ElementTree as ET
from collections import Counter
from collections.abc import Callable
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

from cryptography.exceptions import InvalidSignature
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.asymmetric.utils import encode_dss_signature

SECONDS_PER_WEEK = 604800
SUBFRAME_SECONDS = 30
SLOW_MAC_KEY_DELAY_SECONDS = 11 * SUBFRAME_SECONDS  # 330 s
AUTHENTICATION_VALIDITY_S = 300.0
# How long the apps keep using an ephemeris authenticated earlier (MAX_EPHEMERIS_AGE_SECONDS on every platform)
EPHEMERIS_VALIDITY_S = 4 * 3600.0
MAX_TESLA_SYNC_OFFSET_S = 30.0
MAX_SAVED_KROOT_AGE_S = 40 * 3600
NAV_WORD_HISTORY_S = 15 * 60
MAX_NAV_WORDS = 40
MACK_BITS = 480
NMAS_RESERVED = 0
NMAS_DONT_USE = 3
PAGES_PER_SUBFRAME = 15
MACK_PAGE_BITS = 32
# An incomplete subframe is used this long after its end, so its last pages can still arrive
INCOMPLETE_SETTLE_S = 4
# Page slots of the E1-B words in the 30 s subframe (Galileo OS SIS ICD, nominal I/NAV layout). WT0, WT5 and WT6 carry
# their own time.
_NOMINAL_SLOTS = {1: (10,), 2: (0,), 3: (11,), 4: (1,), 7: (3,), 8: (4,), 9: (3,), 10: (4,), 16: (7, 14), 17: (5,), 18: (5,), 19: (6,), 20: (6,)}

GPS_EPOCH_S = datetime(1980, 1, 6, 0, 0, 0, tzinfo=timezone.utc).timestamp()
GST_OFFSET_FROM_GPS_WEEK0 = 1024 * SECONDS_PER_WEEK  # GST week 0 = 1999-08-22 (GPS week 1024)
GPS_MINUS_UTC_S = 18

DEFAULT_EUSPA_DIR = Path(__file__).resolve().parent / "public" / "downloads" / "euspa"
PINNED_MERKLE_ROOT_HEX = "832E15EDE55655EAC6E399A539477B7C034CCE24C3C93FFC904ACD9BF842F04E"

CRC24Q_POLY = 0x1864CFB

_KEY_SIZE_TABLE = (96, 104, 112, 120, 128, 160, 192, 224, 256)
_TAG_SIZE_MAP = {5: 20, 6: 24, 7: 28, 8: 32, 9: 40}

_ADKD0_SEGMENTS = ((1, 6, 120, 30), (2, 6, 120, 30), (3, 6, 122, 30), (4, 6, 120, 30), (5, 6, 67, 30))
_ADKD4_SEGMENTS = ((6, 6, 99, 30), (10, 86, 42, 60))


def _bit(data: bytes, i: int) -> int:
    return (data[i >> 3] >> (7 - (i & 7))) & 1


def _read_u(data: bytes, offset: int, length: int) -> int:
    v = 0
    for i in range(length):
        v = (v << 1) | _bit(data, offset + i)
    return v


def _copy_bits(src: bytes, src_off: int, dst: bytearray, dst_off: int, length: int) -> None:
    for i in range(length):
        if _bit(src, src_off + i):
            d = dst_off + i
            dst[d >> 3] |= 1 << (7 - (d & 7))


def _crc24q(data: bytes) -> int:
    crc = 0
    for b in data:
        crc ^= b << 16
        for _ in range(8):
            crc <<= 1
            if crc & 0x1000000:
                crc ^= CRC24Q_POLY
    return crc & 0xFFFFFF


def utc_s_to_gst_total(utc_s: float) -> int:
    gps_s = (utc_s - GPS_EPOCH_S) + GPS_MINUS_UTC_S
    return int(round(gps_s - GST_OFFSET_FROM_GPS_WEEK0))


def gst_word(gst_total: int) -> int:
    wn = (gst_total // SECONDS_PER_WEEK) & 0xFFF
    tow = (gst_total % SECONDS_PER_WEEK) & 0xFFFFF
    return (wn << 20) | tow


def _format_gst(gst_total: int) -> str:
    wn = gst_total // SECONDS_PER_WEEK
    tow = gst_total % SECONDS_PER_WEEK
    return f"WN {wn} TOW {tow}"


def _dsm_kroot_gst(dsm: bytes) -> int:
    """GST of the KROOT: the key of the subframe before WN_K/TOWH_K."""
    return (((dsm[4] & 0x0F) << 8) | dsm[5]) * SECONDS_PER_WEEK + dsm[6] * 3600 - SUBFRAME_SECONDS


def _verify_p256(compressed_pk: bytes, message: bytes, sig_rs: bytes) -> bool:
    if len(compressed_pk) != 33 or len(sig_rs) != 64:
        return False
    try:
        pub = ec.EllipticCurvePublicKey.from_encoded_point(ec.SECP256R1(), compressed_pk)
        r = int.from_bytes(sig_rs[:32], "big")
        s = int.from_bytes(sig_rs[32:], "big")
        pub.verify(encode_dss_signature(r, s), message, ec.ECDSA(hashes.SHA256()))
        return True
    except (ValueError, InvalidSignature):
        return False


class BitWriter:
    """Packs bits MSB-first into a byte-aligned buffer."""

    def __init__(self) -> None:
        self._bits: list[int] = []

    def write_int(self, val: int, length: int) -> None:
        for i in range(length - 1, -1, -1):
            self._bits.append((val >> i) & 1)

    def write_bits(self, data: bytes, offset: int, length: int) -> None:
        for i in range(length):
            self._bits.append(_bit(data, offset + i))

    def to_bytes(self) -> bytes:
        n_bytes = (len(self._bits) + 7) // 8
        out = bytearray(n_bytes)
        for i, b in enumerate(self._bits):
            if b:
                out[i >> 3] |= 1 << (7 - (i & 7))
        return bytes(out)


@dataclass
class EuspaTrustAnchors:
    merkle_root_hex: str | None
    public_key_id: int
    public_key_type: str
    public_key_compressed_hex: str
    merkle_verified: bool


def load_euspa_trust_anchors(euspa_dir: Path | None = None, pinned_root: str | None = PINNED_MERKLE_ROOT_HEX) -> EuspaTrustAnchors:
    """Load and Merkle-verify local XML trust anchors."""
    folder = euspa_dir or DEFAULT_EUSPA_DIR
    merkle_files = sorted(folder.glob("*MerkleTree*.xml"))
    pk_files = sorted(folder.glob("*PublicKey*.xml"))
    if not pk_files and not merkle_files:
        raise FileNotFoundError(f"No key XML files found in {folder}")

    nodes: dict[tuple[int, int], str] = {}
    max_level = -1
    root_hex: str | None = None
    if merkle_files:
        tree_root = ET.fromstring(merkle_files[-1].read_bytes())
        for tn in tree_root.iter():
            if tn.tag.endswith("TreeNode"):
                j_el = next((c for c in tn if c.tag.endswith("j")), None)
                i_el = next((c for c in tn if c.tag.endswith("i")), None)
                x_el = next((c for c in tn if c.tag.endswith("x_ji") or c.tag.endswith("value")), None)
                if j_el is not None and i_el is not None and x_el is not None and x_el.text:
                    hx = x_el.text.strip().upper()
                    lv, idx = int(j_el.text.strip()), int(i_el.text.strip())
                    nodes[(lv, idx)] = hx
                    if lv > max_level or (lv == max_level and idx == 0):
                        max_level = lv
                        root_hex = hx

    if pinned_root and root_hex and root_hex != pinned_root.upper():
        raise ValueError(f"Merkle root {root_hex} does not match pinned root {pinned_root}")

    pk_root = ET.fromstring((pk_files[-1] if pk_files else merkle_files[-1]).read_bytes())
    pk_el = next((el for el in pk_root.iter() if el.tag.endswith("PublicKey")), pk_root)

    def _child_text(tag_suffix: str) -> str | None:
        for ch in pk_el:
            if ch.tag.endswith(tag_suffix) and ch.text:
                return ch.text.strip()
        return None

    pkid = int(_child_text("PKID") or "0")
    pk_type = _child_text("PKType") or "ECDSA P-256/SHA-256"
    point_hex = (_child_text("point") or "").upper()
    leaf_idx_s = _child_text("i")
    leaf_idx = int(leaf_idx_s) if leaf_idx_s is not None else None

    merkle_verified = False
    if nodes and max_level > 0 and leaf_idx is not None:
        npk = bytes.fromhex(point_hex)
        npkt = 3 if "P-521" in pk_type.upper() else 1
        cur = hashlib.sha256(bytes([((npkt & 0x0F) << 4) | (pkid & 0x0F)]) + npk).digest()
        idx = leaf_idx
        for lv in range(max_level):
            sib_hex = nodes.get((lv, idx ^ 1))
            if not sib_hex:
                raise ValueError("Missing Merkle sibling node")
            sib = bytes.fromhex(sib_hex)
            cur = hashlib.sha256((cur + sib) if (idx & 1) == 0 else (sib + cur)).digest()
            idx >>= 1
        if cur.hex().upper() != root_hex:
            raise ValueError("Public Key failed Merkle tree inclusion proof")
        merkle_verified = True

    return EuspaTrustAnchors(
        merkle_root_hex=root_hex,
        public_key_id=pkid,
        public_key_type=pk_type,
        public_key_compressed_hex=point_hex,
        merkle_verified=merkle_verified,
    )


@dataclass
class ParsedINavPage:
    svid: int
    word_type: int
    osnma40: bytes
    crc_valid: bool
    decoded_gst: int | None
    decoded_tow_only: int | None
    data128: bytes

    @property
    def has_nonzero_osnma(self) -> bool:
        return any(b != 0 for b in self.osnma40)


def parse_inav_page(svid: int, hex_str: str) -> ParsedINavPage | None:
    """Parse 29-, 30-, or 32-byte Galileo E1-B I/NAV page hex into word, OSNMA40, CRC, and GST."""
    s = hex_str.strip()
    if len(s) % 2 != 0:
        return None
    try:
        raw = bytes.fromhex(s)
    except ValueError:
        return None

    if len(raw) == 29:
        odd_off = 114
    elif len(raw) == 30:
        odd_off = 120
    elif len(raw) == 32:
        swapped = bytearray(32)
        for w in range(8):
            for k in range(4):
                swapped[w * 4 + k] = raw[w * 4 + 3 - k]
        raw = bytes(swapped)
        odd_off = 128
    else:
        return None

    even_flag = _bit(raw, 0)
    odd_flag = _bit(raw, odd_off)
    if _bit(raw, 1) != 0:
        return None

    data128 = bytearray(16)
    _copy_bits(raw, 2, data128, 0, 112)
    _copy_bits(raw, odd_off + 2, data128, 112, 16)
    data128_b = bytes(data128)

    osnma40 = bytearray(5)
    _copy_bits(raw, odd_off + 18, osnma40, 0, 40)

    if len(raw) == 29:
        # Android 29-byte GnssNavigationMessage omits tail/CRC; trust log CRC OK flag when length==29
        crc_valid = even_flag == 0 and odd_flag == 1
    else:
        crc_rx = _read_u(raw, odd_off + 82, 24)
        crc_in = bytearray(25)
        _copy_bits(raw, 0, crc_in, 4, 114)
        _copy_bits(raw, odd_off, crc_in, 118, 82)
        crc_valid = even_flag == 0 and odd_flag == 1 and crc_rx == _crc24q(bytes(crc_in))

    wt = _read_u(data128_b, 0, 6)
    decoded_gst: int | None = None
    decoded_tow_only: int | None = None
    if wt == 0 and _read_u(data128_b, 6, 2) == 2:
        wn = _read_u(data128_b, 96, 12)
        tow = _read_u(data128_b, 108, 20)
        if 0 <= tow < SECONDS_PER_WEEK:
            decoded_gst = wn * SECONDS_PER_WEEK + tow
            decoded_tow_only = tow
    elif wt == 5:
        wn = _read_u(data128_b, 73, 12)
        tow = _read_u(data128_b, 85, 20)
        if 0 <= tow < SECONDS_PER_WEEK:
            decoded_gst = wn * SECONDS_PER_WEEK + tow
            decoded_tow_only = tow
    elif wt == 6:
        tow = _read_u(data128_b, 105, 20)
        if 0 <= tow < SECONDS_PER_WEEK:
            decoded_tow_only = tow

    return ParsedINavPage(
        svid=svid,
        word_type=wt,
        osnma40=bytes(osnma40),
        crc_valid=crc_valid,
        decoded_gst=decoded_gst,
        decoded_tow_only=decoded_tow_only,
        data128=data128_b,
    )


class OsnmaLiveVerifier:
    """
    Python port of OsnmaLiveVerifier.kt for mandatory server-side verification.

    Subframes with missing pages are used under the rules of docs/OSNMA_PROFILE.md, "Incomplete subframes": a key put
    together with pages of several satellites counts only if it hashes to the verified chain, and a tag that does not
    match in such a subframe is inconclusive, never a failure.
    """

    def __init__(self, anchors: EuspaTrustAnchors, clock_offset_s: float = 0.0) -> None:
        self.anchors = anchors
        self.public_key = bytes.fromhex(anchors.public_key_compressed_hex)
        self.clock_offset_s = clock_offset_s

        self.has_verified_kroot = False
        self.kroot_from_pages = False
        self.kroot_from_warm_start = False
        self.kroot = b""
        self.alpha = b""
        self.kroot_gst = 0
        self.key_size_bits = 128
        self.tag_size_bits = 40
        self.mac_function = 0
        self.active_dsm_kroot: bytes | None = None
        # Verified DSM-KROOT of the next chain, not in force yet (chain renewal)
        self.next_dsm_kroot: bytes | None = None
        self.latest_subframe_start: int | None = None
        self._last_settled_header: int | None = None
        self.latest_nma_header: int | None = None
        self.last_verified_key_start: int | None = None
        self.last_verified_key = b""

        self.bcast_key_size_bits = 128
        self.bcast_tag_size_bits = 40
        self.bcast_mac_function = 0
        self.arrival_to_gst_offset_s: float | None = None

        self._subframes: dict[tuple[int, int], dict[str, Any]] = {}
        self._dsm_kroots: dict[int, tuple[bytearray, list[bool]]] = {}
        self._nav_words: dict[tuple[int, int], list[tuple[int, bytes]]] = {}
        self._disclosed_keys: dict[int, list[bytes]] = {}
        self._verified_keys: dict[int, bytes] = {}
        self._pending_tags: dict[int, list[dict[str, Any]]] = {}
        self._last_rejected_dsm: bytes | None = None
        self._latest_page_start: int | None = None
        # Last key put together from several satellites that did not verify, not to hash it again with every page
        self._last_unusable_key: bytes | None = None

        self.assembled_subframes = 0
        self.verified_tesla_keys = 0
        self.rejected_tesla_keys = 0
        self.verified_tags = 0
        self.verified_slow_mac_tags = 0
        self.failed_tags = 0
        self.inconclusive_tags = 0
        self.kroot_rejected = 0

        # Per-satellite authentication state & timeline events
        self._sat_last_auth_s: dict[int, float] = {}
        self._sat_invalidated_at_s: dict[int, float] = {}
        # True: tag verified; False: tag failed; None: everything before is discarded ("Don't use")
        self.sat_auth_history: dict[int, list[tuple[float, bool | None]]] = {}
        self.alerts: list[dict[str, Any]] = []

    @property
    def kroot_source(self) -> str:
        if self.kroot_from_pages:
            return "broadcast_pages"
        if self.kroot_from_warm_start:
            return "warm_start_log"
        return "none"

    @property
    def kroot_source_label(self) -> str:
        if self.kroot_from_pages:
            return "assembled from broadcast pages"
        if self.kroot_from_warm_start:
            return "signed message carried by the log (warm start), signature verified by the server"
        return "not verified"

    def restore_dsm_kroot(self, dsm: bytes, line_utc_s: float) -> bool:
        """Verify and activate a warm-start [OSNMA-DSM] DSM-KROOT message from the log."""
        if len(dsm) < 13:
            return False
        nb_code = (dsm[0] >> 4) & 0x0F
        expected = (nb_code + 6) if 1 <= nb_code <= 8 else 0
        if expected == 0 or len(dsm) != expected * 13:
            self.kroot_rejected += 1
            self.alerts.append({"kind": "KrootRejected", "prn": None, "adkd": None, "utc_s": line_utc_s, "message": "Warm-start [OSNMA-DSM] DSM-KROOT length/NB_DK invalid"})
            return False
        kroot_gst = _dsm_kroot_gst(dsm)
        line_gst = utc_s_to_gst_total(line_utc_s + self.clock_offset_s)
        age_s = line_gst - kroot_gst
        if age_s < 0 or age_s > MAX_SAVED_KROOT_AGE_S:
            self.kroot_rejected += 1
            self.alerts.append({"kind": "KrootRejected", "prn": None, "adkd": None, "utc_s": line_utc_s, "message": f"Warm-start DSM-KROOT age out of range ({age_s / 3600:.1f} h)"})
            return False
        if self.has_verified_kroot and dsm == self.active_dsm_kroot:
            return True
        return self._verify_and_activate_dsm_kroot(dsm, line_utc_s, source="warm_start")

    def is_sv_authenticated_at(self, svid: int, utc_s: float) -> bool:
        """Check whether `svid` was OSNMA-authenticated (ADKD=0) and not invalidated by TagFailed at `utc_s`."""
        hist = self.sat_auth_history.get(svid)
        if not hist:
            return False
        last_ok: float | None = None
        for t_s, state in hist:
            if t_s > utc_s:
                break
            if state:
                last_ok = t_s
            else:
                last_ok = None
        # Log times have milliseconds: without the rounding, 300.000 s can read as 300.0000002 s
        return last_ok is not None and round(utc_s - last_ok, 3) <= AUTHENTICATION_VALIDITY_S

    def last_sv_authentication_s(self, svid: int, utc_s: float) -> float | None:
        """Time of the last ADKD=0 success for `svid` at or before `utc_s`, or None if never or a TagFailed came after."""
        last_ok: float | None = None
        for t_s, state in self.sat_auth_history.get(svid, []):
            if t_s > utc_s:
                break
            last_ok = t_s if state else None
        return last_ok

    def is_sv_failed_at(self, svid: int, utc_s: float) -> bool:
        """Check whether `svid` is currently in a post-TagFailed invalidated state at `utc_s`."""
        hist = self.sat_auth_history.get(svid)
        if not hist:
            return False
        failed = False
        for t_s, state in hist:
            if t_s > utc_s:
                break
            failed = state is False
        return failed

    def _record_sv_state(self, svid: int, utc_s: float, state: bool | None) -> None:
        lst = self.sat_auth_history.setdefault(svid, [])
        lst.append((utc_s, state))

    def _resolve_page_start(self, page: ParsedINavPage, received_s: float) -> int | None:
        from_word: int | None = None
        if page.crc_valid:
            if page.decoded_gst is not None:
                t = page.decoded_gst
                from_word = t - 1 if (t % 2) == 1 else t
            elif page.decoded_tow_only is not None and self.arrival_to_gst_offset_s is not None:
                est = received_s + self.arrival_to_gst_offset_s
                wk = int(math.floor(est / SECONDS_PER_WEEK))
                cands = []
                for w in (wk - 1, wk, wk + 1):
                    t = w * SECONDS_PER_WEEK + page.decoded_tow_only
                    cands.append(t - 1 if (t % 2) == 1 else t)
                from_word = min(cands, key=lambda c: abs(c - est))
        if from_word is not None:
            self.arrival_to_gst_offset_s = from_word - received_s
            return from_word
        if self.arrival_to_gst_offset_s is None:
            return None
        return int(round((received_s + self.arrival_to_gst_offset_s) / 2.0) * 2)

    def ingest(self, page: ParsedINavPage, received_s: float) -> int | None:
        if not (1 <= page.svid <= 36):
            return None
        page_start = self._resolve_page_start(page, received_s)
        if page_start is None or not page.crc_valid:
            return page_start

        if 1 <= page.word_type <= 6 or page.word_type == 10:
            lst = self._nav_words.setdefault((page.svid, page.word_type), [])
            if lst and lst[-1][0] == page_start:
                lst.pop()
            lst.append((page_start, page.data128))
            while len(lst) > MAX_NAV_WORDS or lst[0][0] < page_start - NAV_WORD_HISTORY_S:
                lst.pop(0)

        if not page.has_nonzero_osnma:
            return page_start

        sf_start = page_start - (page_start % SUBFRAME_SECONDS)
        idx = (page_start % SUBFRAME_SECONDS) // 2
        placed_by_tw = page.decoded_gst is not None or page.decoded_tow_only is not None
        # A page delivered late could fill the slot of a lost one, and its OSNMA bits would then look like tampering
        if not placed_by_tw and idx not in _NOMINAL_SLOTS.get(page.word_type, (idx,)):
            return page_start
        buf = self._subframes.get((page.svid, sf_start))
        if buf is None:
            buf = {
                "svid": page.svid, "start": sf_start, "pages": [None] * 15, "conflicted": set(), "timely": [False] * 15,
                "dsm_collected": False, "processed": False, "incomplete_processed": False,
            }
            self._subframes[(page.svid, sf_start)] = buf

        old = buf["pages"][idx]
        if old is not None:
            if placed_by_tw:
                buf["conflicted"].discard(idx)
            elif old.osnma40 != page.osnma40 or old.crc_valid != page.crc_valid:
                buf["conflicted"].add(idx)
        buf["pages"][idx] = page
        # The time rule of a whole subframe for one page: never looser, since the page ends before its subframe does
        buf["timely"][idx] = self._time_acceptable(page_start + 2, received_s)

        if idx == 0:
            self.latest_nma_header = page.osnma40[0]
        if self.latest_subframe_start is None or sf_start > self.latest_subframe_start:
            self.latest_subframe_start = sf_start
            if self.next_dsm_kroot is not None and sf_start > _dsm_kroot_gst(self.next_dsm_kroot):
                self._activate_dsm_kroot(self.next_dsm_kroot, received_s, "pages")

        if all(p is not None for p in buf["pages"]) and not buf["dsm_collected"]:
            buf["dsm_collected"] = True
            self._collect_dsm_kroot(buf, received_s)

        for (sv, old_sf), old_buf in list(self._subframes.items()):
            if sv == page.svid and old_sf < sf_start and not old_buf["dsm_collected"]:
                old_buf["dsm_collected"] = True
                self._collect_dsm_kroot(old_buf, received_s)

        if all(p is not None for p in buf["pages"]) and not buf["processed"]:
            buf["processed"] = True
            self.assembled_subframes += 1
            self._process_subframe(buf, received_s)

        if self._latest_page_start is None or page_start > self._latest_page_start:
            self._latest_page_start = page_start
            settled = page_start - SUBFRAME_SECONDS - INCOMPLETE_SETTLE_S
            for other in list(self._subframes.values()):
                if other["start"] <= settled and not other["incomplete_processed"] and any(p is None for p in other["pages"]):
                    other["incomplete_processed"] = True
                    self._process_incomplete_subframe(other, received_s)
        if not buf["processed"] and idx in self._key_pages():
            self._try_assembled_key(sf_start, received_s)

        # Prune old state
        for k in [k for k in self._subframes if k[1] < sf_start - 300]:
            del self._subframes[k]
        thresh = sf_start - SLOW_MAC_KEY_DELAY_SECONDS - 2 * SUBFRAME_SECONDS
        for d in (self._pending_tags, self._disclosed_keys, self._verified_keys):
            for k in [k for k in d if k < thresh]:
                del d[k]
        return page_start

    def _collect_dsm_kroot(self, sf: dict[str, Any], received_s: float) -> None:
        def hk_byte(i: int) -> int | None:
            if i in sf["conflicted"] or sf["pages"][i] is None:
                return None
            return sf["pages"][i].osnma40[0]

        # Phones lose pages, so complete subframes can be rare: the same "Don't use" header in two settled subframes in a
        # row (any satellites) is enough. One alone could be a late page placed in the wrong slot.
        header = hk_byte(0)
        if header is not None:
            if header >> 6 == NMAS_DONT_USE and header == self._last_settled_header:
                self._discard_authentication(received_s)
            self._last_settled_header = header

        ids = hk_byte(1)
        if ids is None:
            return
        dsm_id = ids >> 4
        if dsm_id > 11:
            return
        block_start = (ids & 0x0F) * 13
        data, have = self._dsm_kroots.setdefault(dsm_id, (bytearray(16 * 13), [False] * (16 * 13)))
        changed = False
        for i in range(2, 15):
            b = hk_byte(i)
            if b is not None:
                pos = block_start + i - 2
                if not have[pos] or data[pos] != b:
                    data[pos] = b
                    have[pos] = True
                    changed = True
        if not changed:
            return
        if all(have[:3]):
            self.bcast_mac_function = data[1] & 0x03
            ks_c = (data[2] >> 4) & 0x0F
            ts_c = data[2] & 0x0F
            if 0 <= ks_c < len(_KEY_SIZE_TABLE):
                self.bcast_key_size_bits = _KEY_SIZE_TABLE[ks_c]
            if ts_c in _TAG_SIZE_MAP:
                self.bcast_tag_size_bits = _TAG_SIZE_MAP[ts_c]
        if have[0]:
            nb_code = (data[0] >> 4) & 0x0F
            expected = (nb_code + 6) if 1 <= nb_code <= 8 else 0
            if expected > 0 and all(have[: expected * 13]):
                dsm = bytes(data[: expected * 13])
                known = self.has_verified_kroot and dsm == self.active_dsm_kroot
                if not known and not (self.next_dsm_kroot and dsm == self.next_dsm_kroot):
                    self._verify_and_activate_dsm_kroot(dsm, received_s, source="pages")

    def _verify_and_activate_dsm_kroot(self, dsm: bytes, received_s: float, source: str = "pages") -> bool:
        pkid = dsm[0] & 0x0F
        if pkid != self.anchors.public_key_id:
            if dsm != self._last_rejected_dsm:
                self._last_rejected_dsm = dsm
                self.kroot_rejected += 1
                self.alerts.append({"kind": "KrootRejected", "prn": None, "adkd": None, "utc_s": received_s, "message": f"DSM-KROOT PKID {pkid} does not match local public key PKID {self.anchors.public_key_id}"})
            return False
        ks_code = (dsm[2] >> 4) & 0x0F
        ts_code = dsm[2] & 0x0F
        key_bits = _KEY_SIZE_TABLE[ks_code] if 0 <= ks_code < len(_KEY_SIZE_TABLE) else 0
        tag_bits = _TAG_SIZE_MAP.get(ts_code, 0)
        if key_bits == 0 or tag_bits == 0:
            return False
        kroot_off = 13
        ds_off = kroot_off + key_bits // 8
        pdk_off = ds_off + 64
        if pdk_off > len(dsm):
            return False
        signature = dsm[ds_off:pdk_off]
        signed = bytearray(dsm[:ds_off])
        seen_hdr = self.latest_nma_header if self.latest_nma_header is not None else 0x82
        hdr_ok = None
        for cand in dict.fromkeys([seen_hdr, 0x82, 0x92, 0xA2, 0xB2, 0x42, 0x80, 0x84]):
            signed[0] = cand
            if _verify_p256(self.public_key, bytes(signed), signature):
                hdr_ok = cand
                break
        if hdr_ok is None:
            if dsm != self._last_rejected_dsm:
                self._last_rejected_dsm = dsm
                self.kroot_rejected += 1
                self.alerts.append({"kind": "KrootRejected", "prn": None, "adkd": None, "utc_s": received_s, "message": "DSM-KROOT ECDSA P-256 signature failed against local public key"})
            return False

        self.latest_nma_header = hdr_ok
        expected_pdk = hashlib.sha256(bytes(signed) + signature).digest()
        padding = dsm[pdk_off:]
        if padding != expected_pdk[: len(padding)]:
            if dsm != self._last_rejected_dsm:
                self._last_rejected_dsm = dsm
                self.kroot_rejected += 1
                self.alerts.append({"kind": "KrootRejected", "prn": None, "adkd": None, "utc_s": received_s, "message": "DSM-KROOT P_DK padding mismatch"})
            return False

        kroot_gst = _dsm_kroot_gst(dsm)
        if hdr_ok >> 6 == NMAS_DONT_USE:
            # The chain of this message is ready for when the status is operational again
            self._discard_authentication(received_s)
        elif not self._is_same_chain(dsm):
            if self.active_dsm_kroot is not None and self.has_verified_kroot and kroot_gst < self.kroot_gst:
                if dsm != self._last_rejected_dsm:
                    self._last_rejected_dsm = dsm
                    self.kroot_rejected += 1
                    self.alerts.append({"kind": "KrootRejected", "prn": None, "adkd": None, "utc_s": received_s, "message": "DSM-KROOT of an earlier TESLA chain than the one in force"})
                return False
            if self.latest_subframe_start is not None and self.latest_subframe_start <= kroot_gst:
                # Table 2, end of chain: the current chain stays in use until the new one applies
                self.next_dsm_kroot = dsm
                return True
        self._activate_dsm_kroot(dsm, received_s, source)
        return True

    def _is_same_chain(self, dsm: bytes) -> bool:
        active = self.active_dsm_kroot
        return active is not None and (active[1] >> 6) == (dsm[1] >> 6) and active[7:13] == dsm[7:13]

    def _discard_authentication(self, received_s: float) -> None:
        """
        NMA status "Don't use" (Receiver Guidelines v1.3, Table 3): the chain or key in use may be compromised, so the
        verified keys, the waiting tags and every authentication until now stop counting.
        """
        self._verified_keys.clear()
        self._disclosed_keys.clear()
        self._pending_tags.clear()
        self.next_dsm_kroot = None
        trusted = [sv for sv, history in self.sat_auth_history.items() if history[-1][1]]
        if not trusted:
            return
        for svid in trusted:
            self._record_sv_state(svid, received_s, None)
        self.alerts.append({"kind": "OsnmaDontUse", "prn": None, "adkd": None, "utc_s": received_s, "message": "Galileo broadcasts the OSNMA status \"Don't use\": earlier authentications are discarded"})

    def _activate_dsm_kroot(self, dsm: bytes, received_s: float, source: str) -> None:
        """Puts a DSM-KROOT whose signature and padding were verified in force."""
        key_bits = _KEY_SIZE_TABLE[dsm[2] >> 4]
        kroot_off = 13
        ds_off = kroot_off + key_bits // 8
        same_chain = self._is_same_chain(dsm)
        if self.next_dsm_kroot == dsm:
            self.next_dsm_kroot = None
        self.active_dsm_kroot = dsm
        self.kroot = dsm[kroot_off:ds_off]
        self.alpha = dsm[7:kroot_off]
        self.kroot_gst = _dsm_kroot_gst(dsm)
        self.key_size_bits = key_bits
        self.tag_size_bits = _TAG_SIZE_MAP[dsm[2] & 0x0F]
        self.mac_function = dsm[1] & 0x03
        self.has_verified_kroot = True
        if source == "pages":
            self.kroot_from_pages = True
        elif source == "warm_start":
            self.kroot_from_warm_start = True

        if not same_chain:
            self._verified_keys.clear()
            # Keys disclosed before the new chain began belong to the old one
            for start in [t for t in self._disclosed_keys if t <= self.kroot_gst]:
                del self._disclosed_keys[start]
        self.last_verified_key_start = None
        for start, keys in sorted(self._disclosed_keys.items()):
            if start < self.kroot_gst or start in self._verified_keys:
                continue
            for k in keys:
                if self._try_verify_disclosed_key(start, k, received_s):
                    break
        self._last_unusable_key = None
        for start in sorted({sf["start"] for sf in self._subframes.values() if sf["start"] >= self.kroot_gst}):
            self._try_assembled_key(start, received_s)
        for sf_s in sorted(self._pending_tags.keys()):
            self._process_pending_tags(sf_s, received_s)

    def _tesla_step(self, key: bytes, gst_total: int) -> bytes:
        gw = gst_word(gst_total).to_bytes(4, "big")
        return hashlib.sha256(key + gw + self.alpha).digest()[: self.key_size_bits // 8]

    def _hash_down(self, key: bytes, from_s: int, to_s: int) -> bytes:
        cur = key
        t = from_s
        while t > to_s:
            t -= SUBFRAME_SECONDS
            cur = self._tesla_step(cur, t)
        return cur

    def _try_verify_disclosed_key(self, key_start: int, key: bytes, received_s: float, assembled: bool = False) -> bool:
        """`assembled`: put together from several satellites, so a mismatch is not evidence against the signal."""
        if not self.has_verified_kroot:
            return False
        last_s = self.last_verified_key_start
        if last_s is not None and key_start >= last_s and (key_start - last_s) // SUBFRAME_SECONDS <= 240:
            ok = self._hash_down(key, key_start, last_s) == self.last_verified_key
        else:
            steps = (key_start - self.kroot_gst) // SUBFRAME_SECONDS
            ok = 0 <= steps <= 5000 and key_start >= self.kroot_gst and self._hash_down(key, key_start, self.kroot_gst) == self.kroot

        if not ok and assembled:
            return False
        if not ok:
            self.rejected_tesla_keys += 1
            self.alerts.append({"kind": "TeslaKeyRejected", "prn": None, "adkd": None, "utc_s": received_s, "message": f"TESLA key rejected at {_format_gst(key_start)}"})
            return False

        self._verified_keys[key_start] = key
        self.verified_tesla_keys += 1
        if last_s is None or key_start > last_s:
            self.last_verified_key_start = key_start
            self.last_verified_key = key
        return True

    def _time_acceptable(self, end_gst: int, received_s: float) -> bool:
        """Loose time synchronisation (OSNMA SIS ICD v1.1 Section 6.6)."""
        return abs(end_gst - utc_s_to_gst_total(received_s + self.clock_offset_s)) <= MAX_TESLA_SYNC_OFFSET_S

    def _mack_layout(self) -> tuple[int, int, int] | None:
        """Number of tags, tag bits and key bits: from the verified KROOT, or from the broadcast one before that."""
        lt = self.tag_size_bits if self.has_verified_kroot else self.bcast_tag_size_bits
        lk = self.key_size_bits if self.has_verified_kroot else self.bcast_key_size_bits
        nt = (MACK_BITS - lk) // (lt + 16)
        return None if nt < 1 or nt * (lt + 16) + lk > MACK_BITS else (nt, lt, lk)

    @staticmethod
    def _parse_mack(mack_bytes: bytes, nt: int, lt: int, has: Callable[[int], bool] = lambda i: True) -> dict[str, Any]:
        """`has` says whether the pages of the tag with that index arrived."""
        tags = []
        for i in range(1, nt):
            if has(i):
                off = i * (lt + 16)
                info = _read_u(mack_bytes, off + lt, 16)
                tags.append((i, _read_u(mack_bytes, off, lt), (info >> 8) & 0xFF, (info >> 4) & 0x0F, info & 0x0F))
        return {"tag0": _read_u(mack_bytes, 0, lt) if has(0) else None, "cop0": _read_u(mack_bytes, lt + 12, 4), "tags": tags}

    @staticmethod
    def _osnma_of(sf: dict[str, Any], i: int) -> bytes | None:
        """The 40 OSNMA bits of a slot whose content is certain, or None."""
        return None if i in sf["conflicted"] or sf["pages"][i] is None else sf["pages"][i].osnma40

    def _mack_page(self, sf: dict[str, Any], i: int) -> bytes | None:
        """The 32 MACK bits of a slot that is certain and arrived in time, or None."""
        osnma = self._osnma_of(sf, i) if sf["timely"][i] else None
        return None if osnma is None else osnma[1:5]

    def _nmas_in(self, sf_start: int) -> set[int]:
        """The different NMA statuses received in a subframe, from any satellite."""
        headers = (self._osnma_of(sf, 0) for sf in self._subframes.values() if sf["start"] == sf_start)
        return {h[0] >> 6 for h in headers if h is not None}

    def _key_pages(self) -> range:
        """Pages that carry the TESLA key."""
        layout = self._mack_layout()
        if layout is None:
            return range(0)
        nt, lt, lk = layout
        return range(nt * (lt + 16) // MACK_PAGE_BITS, (nt * (lt + 16) + lk - 1) // MACK_PAGE_BITS + 1)

    def _try_assembled_key(self, sf_start: int, received_s: float) -> None:
        """
        Every satellite discloses the same key in a subframe, so its pieces can come from different ones (the most
        repeated value of each page). Used only if it hashes to the verified chain; otherwise nothing is reported, since a
        piece in the wrong slot gives a wrong key without any tampering.
        """
        if not self.has_verified_kroot or sf_start in self._verified_keys:
            return
        # The OSNMA status must be known, from this subframe or the one before, and allow using the MACK
        status = self._nmas_in(sf_start) or self._nmas_in(sf_start - SUBFRAME_SECONDS)
        layout = self._mack_layout()
        if not status or status & {NMAS_DONT_USE, NMAS_RESERVED} or layout is None:
            return
        nt, lt, lk = layout
        key_from = nt * (lt + 16)
        sources = [sf for sf in self._subframes.values() if sf["start"] == sf_start]
        bw = BitWriter()
        for i in self._key_pages():
            # Only the key bits are compared: the rest of the first and last page is different on each satellite
            start = max(key_from - i * MACK_PAGE_BITS, 0)
            length = min(key_from + lk - i * MACK_PAGE_BITS, MACK_PAGE_BITS) - start
            pieces = Counter(_read_u(m, start, length) for m in (self._mack_page(sf, i) for sf in sources) if m is not None)
            if not pieces:
                return
            bw.write_int(pieces.most_common(1)[0][0], length)
        key = bw.to_bytes()
        if key == self._last_unusable_key:
            return
        if self._try_verify_disclosed_key(sf_start, key, received_s, assembled=True):
            self._process_pending_tags_around(sf_start, received_s)
        else:
            self._last_unusable_key = key

    def _process_incomplete_subframe(self, sf: dict[str, Any], received_s: float) -> None:
        """Queues the tags of a subframe with missing pages: those whose own pages arrived in time."""
        own = self._osnma_of(sf, 0)
        status = {own[0] >> 6} if own is not None else self._nmas_in(sf["start"])
        layout = self._mack_layout()
        if len(status) != 1 or status & {NMAS_DONT_USE, NMAS_RESERVED} or layout is None:
            return
        nt, lt, _ = layout
        pages = [self._mack_page(sf, i) for i in range(PAGES_PER_SUBFRAME)]

        def has(i: int) -> bool:
            first = i * (lt + 16)
            return all(pages[k] is not None for k in range(first // MACK_PAGE_BITS, (first + lt + 15) // MACK_PAGE_BITS + 1))

        mack = self._parse_mack(b"".join(p or bytes(4) for p in pages), nt, lt, has)
        if mack["tag0"] is None and not mack["tags"]:
            return
        self._pending_tags.setdefault(sf["start"], []).append({
            "prn_a": sf["svid"], "sf_start": sf["start"], "nmas": status.pop(), "mack": mack, "time_ok": True,
            "auth_done": False, "slow_done": False, "incomplete": True, "verified": set(),
        })
        self._process_pending_tags(sf["start"], received_s)

    def _process_subframe(self, sf: dict[str, Any], received_s: float) -> None:
        hkroot = bytearray(15)
        mack_bytes = bytearray(60)
        for i in range(15):
            osnma = sf["pages"][i].osnma40
            hkroot[i] = osnma[0]
            mack_bytes[i * 4 : i * 4 + 4] = osnma[1:5]

        hdr = hkroot[0]
        self.latest_nma_header = hdr
        nmas = (hdr >> 6) & 0x03
        if nmas == NMAS_DONT_USE:
            # Acted on before a signature confirms it: after a key revocation the confirmation needs a key this
            # receiver may not have, and believing it can only take trust away
            self._discard_authentication(received_s)
            return
        if nmas == NMAS_RESERVED:
            return

        layout = self._mack_layout()
        if layout is None:
            return
        nt, lt, lk = layout
        key_bw = BitWriter()
        key_bw.write_bits(bytes(mack_bytes), nt * (lt + 16), lk)
        key = key_bw.to_bytes()
        if not any(key):
            return
        mack = self._parse_mack(bytes(mack_bytes), nt, lt)

        s = sf["start"]
        d_keys = self._disclosed_keys.setdefault(s, [])
        if key not in d_keys:
            d_keys.append(key)

        time_ok = self._time_acceptable(s + SUBFRAME_SECONDS, received_s)
        if self.has_verified_kroot and time_ok and s not in self._verified_keys:
            self._try_verify_disclosed_key(s, key, received_s)

        # A late page can complete a subframe already used as incomplete: its verified tags are not counted twice
        entries = self._pending_tags.setdefault(s, [])
        earlier = next((x for x in entries if x["prn_a"] == sf["svid"]), None)
        if earlier is not None:
            entries.remove(earlier)
        entries.append({
            "prn_a": sf["svid"],
            "sf_start": s,
            "nmas": nmas,
            "mack": mack,
            "time_ok": time_ok,
            "auth_done": False,
            "slow_done": False,
            "incomplete": False,
            "verified": earlier["verified"] if earlier is not None else set(),
        })
        self._process_pending_tags_around(s, received_s)

    def _process_pending_tags_around(self, s: int, received_s: float) -> None:
        """Tags that wait for the key disclosed in `s` (ADKD 0/4 and ADKD 12), and those sent in `s`."""
        self._process_pending_tags(s - SUBFRAME_SECONDS, received_s)
        self._process_pending_tags(s, received_s)
        self._process_pending_tags(s - SLOW_MAC_KEY_DELAY_SECONDS, received_s)

    def _process_pending_tags(self, sf_start: int, received_s: float) -> None:
        entries = self._pending_tags.get(sf_start)
        if not entries:
            return
        for slow in (False, True):
            key_start = sf_start + (SLOW_MAC_KEY_DELAY_SECONDS if slow else SUBFRAME_SECONDS)
            vkey = self._verified_keys.get(key_start)
            if vkey is None or self.mac_function != 0:
                continue
            for entry in entries:
                if slow and not any(t[3] == 12 for t in entry["mack"]["tags"]):
                    continue
                flag = "slow_done" if slow else "auth_done"
                if not entry["time_ok"] or entry[flag]:
                    continue
                entry[flag] = True
                if slow:
                    for t in entry["mack"]["tags"]:
                        if t[3] == 12:
                            self._verify_one_tag(entry, vkey, self.tag_size_bits, t, received_s)
                else:
                    if entry["mack"]["tag0"] is not None:
                        self._verify_one_tag(entry, vkey, self.tag_size_bits, (0, entry["mack"]["tag0"], entry["prn_a"], 0, entry["mack"]["cop0"]), received_s)
                    for t in entry["mack"]["tags"]:
                        if t[3] in (0, 4):
                            self._verify_one_tag(entry, vkey, self.tag_size_bits, t, received_s)

    def _verify_one_tag(self, entry: dict[str, Any], key: bytes, lt: int, tag: tuple[int, int, int, int, int], received_s: float) -> None:
        idx, tag_val, prn_d, adkd, cop = tag
        if not (1 <= prn_d <= 36) or idx in entry["verified"]:
            return
        bw = BitWriter()
        if idx != 0:
            bw.write_int(prn_d, 8)
        bw.write_int(entry["prn_a"], 8)
        bw.write_int(gst_word(entry["sf_start"]), 32)
        bw.write_int(idx + 1, 8)
        bw.write_int(entry["nmas"], 2)

        is_dummy = cop == 0
        segs = _ADKD4_SEGMENTS if adkd == 4 else _ADKD0_SEGMENTS
        fresh = True
        if is_dummy:
            for _, _, length, _ in segs:
                bw.write_int(0, length)
        else:
            for wt, from_bit, length, max_age in segs:
                words = self._nav_words.get((prn_d, wt))
                word = next((w for w in reversed(words) if w[0] < entry["sf_start"]), None) if words else None
                if word is None:
                    return
                if word[0] < entry["sf_start"] - max_age:
                    fresh = False
                bw.write_bits(word[1], from_bit, length)

        digest = hmac.new(key, bw.to_bytes(), hashlib.sha256).digest()
        match = _read_u(digest, 0, lt) == tag_val
        if is_dummy and match:
            return

        if match:
            entry["verified"].add(idx)
            self.verified_tags += 1
            if adkd == 12:
                self.verified_slow_mac_tags += 1
            if adkd == 0:
                self._record_sv_state(prn_d, received_s, True)
        elif fresh and not entry["incomplete"]:
            self.failed_tags += 1
            prn_str = f"E{prn_d:02d}"
            self._record_sv_state(prn_d, received_s, False)
            self.alerts.append({
                "kind": "TagFailed",
                "prn": prn_str,
                "adkd": adkd,
                "utc_s": received_s,
                "subframe": _format_gst(entry["sf_start"]),
                "message": f"TagFailed {prn_str} ADKD={adkd} Tag{idx} from E{entry['prn_a']:02d}",
            })
        else:
            self.inconclusive_tags += 1
