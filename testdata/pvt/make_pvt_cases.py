"""Writes pvt_cases.csv: position cases with their expected answer, for every TRISAT engine (audit F05, F08, F10).

    python3 testdata/pvt/make_pvt_cases.py            rewrites the file
    python3 testdata/pvt/make_pvt_cases.py --check    exits with an error if the file would change

Standard library only and written apart from the engines (Kotlin, C#, Swift), so it is a second opinion, not a copy of
one of them. The orbits are the real ones of osnma/s22_zedf9p_e1b_inav_slowmac.csv; the receiver places and the
ranges are synthetic, and in some cases one range is pushed by 100 m on purpose.
"""

from __future__ import annotations

import itertools
import math
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
CAPTURE = HERE.parent / "osnma" / "s22_zedf9p_e1b_inav_slowmac.csv"
OUT = HERE / "pvt_cases.csv"

C = 299_792_458.0
MU = 3.986004418e14
OMEGA_E = 7.2921151467e-5
F_REL = -4.442807309e-10
PI = 3.1415926535898
WEEK = 1424 + 1024
# The last issue of data OSNMA authenticated for each satellite in that capture (newer ones were received, not verified)
IODNAV = {5: 56, 13: 56, 15: 50, 21: 56, 27: 56, 34: 56}
PLACE = (30.0, 40.0, 250.0)
CLOCK_BIAS_M = 12_345.6
SIGMA_M = 0.5
MASK_DEG = 10.0
CHI2 = {1: 10.83, 2: 13.82}  # false-alarm probability 0.1 %
G1, G5 = 1575.42e6 ** 2, 1207.14e6 ** 2
K1, K5 = G1 / (G1 - G5), G5 / (G1 - G5)


# ---------- broadcast orbits (OS SIS ICD, I/NAV words 1 to 5) ----------

def words_of(page_hex: str) -> bytes:
    """The 128-bit data word of a 29-byte Android page: 112 bits from bit 2 and 16 bits from bit 116."""
    bits = bin(int("1" + page_hex, 16))[3:]
    return int(bits[2:114] + bits[116:132], 2).to_bytes(16, "big")


def field(word: bytes, first: int, length: int, scale: int = 0, signed: bool = False) -> float:
    raw = (int.from_bytes(word, "big") >> (128 - first - length)) & ((1 << length) - 1)
    if signed and raw >> (length - 1):
        raw -= 1 << length
    return raw * 2.0 ** scale


def load_orbits() -> dict[int, dict]:
    seen: dict[int, dict[int, dict[int, bytes]]] = {}
    orbits: dict[int, dict] = {}
    for line in CAPTURE.read_text(encoding="utf-8").splitlines():
        if not line or line[0] == "#":
            continue
        _, sv, page = line.split(",")[:3]
        w = words_of(page)
        kind = int(field(w, 0, 6))
        if not 1 <= kind <= 5:
            continue
        svid = int(sv)
        if kind == 5:
            for by_kind in seen.get(svid, {}).values():
                by_kind[5] = w
        else:
            seen.setdefault(svid, {}).setdefault(int(field(w, 6, 10)), {})[kind] = w
        for iod, k in seen.get(svid, {}).items():
            if len(k) < 5 or iod != IODNAV.get(svid):
                continue
            w1, w2, w3, w4, w5 = (k[i] for i in range(1, 6))
            orbits[svid] = dict(
                iod=iod, toe=field(w1, 16, 14) * 60, m0=field(w1, 30, 32, -31, True) * PI, e=field(w1, 62, 32, -33),
                sqrt_a=field(w1, 94, 32, -19), omega0=field(w2, 16, 32, -31, True) * PI, i0=field(w2, 48, 32, -31, True) * PI,
                omega=field(w2, 80, 32, -31, True) * PI, idot=field(w2, 112, 14, -43, True) * PI,
                omega_dot=field(w3, 16, 24, -43, True) * PI, dn=field(w3, 40, 16, -43, True) * PI,
                cuc=field(w3, 56, 16, -29, True), cus=field(w3, 72, 16, -29, True), crc=field(w3, 88, 16, -5, True),
                crs=field(w3, 104, 16, -5, True), cic=field(w4, 22, 16, -29, True), cis=field(w4, 38, 16, -29, True),
                toc=field(w4, 54, 14) * 60, af0=field(w4, 68, 31, -34, True), af1=field(w4, 99, 21, -46, True),
                af2=field(w4, 120, 6, -59, True), bgd=field(w5, 57, 10, -32, True),
            )
    return orbits


def sat_state(o: dict, t: float, dual: bool) -> tuple[list[float], float]:
    """Earth-fixed position (m) and clock offset (m) at GST second of week t."""
    tk = t - o["toe"]
    a = o["sqrt_a"] ** 2
    m = o["m0"] + (math.sqrt(MU / a ** 3) + o["dn"]) * tk
    ek = m
    for _ in range(40):
        ek = m + o["e"] * math.sin(ek)
    nu = 2 * math.atan2(math.sqrt(1 + o["e"]) * math.sin(ek / 2), math.sqrt(1 - o["e"]) * math.cos(ek / 2))
    phi = nu + o["omega"]
    s2, c2 = math.sin(2 * phi), math.cos(2 * phi)
    u = phi + o["cus"] * s2 + o["cuc"] * c2
    r = a * (1 - o["e"] * math.cos(ek)) + o["crs"] * s2 + o["crc"] * c2
    inc = o["i0"] + o["cis"] * s2 + o["cic"] * c2 + o["idot"] * tk
    node = o["omega0"] + (o["omega_dot"] - OMEGA_E) * tk - OMEGA_E * o["toe"]
    x, y = r * math.cos(u), r * math.sin(u)
    pos = [x * math.cos(node) - y * math.cos(inc) * math.sin(node),
           x * math.sin(node) + y * math.cos(inc) * math.cos(node), y * math.sin(inc)]
    dt = t - o["toc"]
    clock = o["af0"] + o["af1"] * dt + o["af2"] * dt * dt + F_REL * o["e"] * o["sqrt_a"] * math.sin(ek)
    return pos, C * (clock - (0.0 if dual else o["bgd"]))


# ---------- geometry ----------

def ecef(lat: float, lon: float, h: float) -> list[float]:
    la, lo = math.radians(lat), math.radians(lon)
    e2 = 0.0066943799901413165
    n = 6_378_137.0 / math.sqrt(1 - e2 * math.sin(la) ** 2)
    return [(n + h) * math.cos(la) * math.cos(lo), (n + h) * math.cos(la) * math.sin(lo), (n * (1 - e2) + h) * math.sin(la)]


def geodetic(p: list[float]) -> tuple[float, float, float]:
    e2 = 0.0066943799901413165
    rho = math.hypot(p[0], p[1])
    la = math.atan2(p[2], rho * (1 - e2))
    h = 0.0
    for _ in range(12):
        n = 6_378_137.0 / math.sqrt(1 - e2 * math.sin(la) ** 2)
        h = rho / math.cos(la) - n
        la = math.atan2(p[2], rho * (1 - e2 * n / (n + h)))
    return la, math.atan2(p[1], p[0]), h


def seen_from(x: list[float], sat: list[float]) -> tuple[float, list[float], float]:
    """Range, unit vector and elevation, with the satellite turned by the Earth's rotation during the flight."""
    ang = OMEGA_E * math.dist(sat, x) / C
    p = [math.cos(ang) * sat[0] + math.sin(ang) * sat[1], -math.sin(ang) * sat[0] + math.cos(ang) * sat[1], sat[2]]
    rho = math.dist(p, x)
    unit = [(p[i] - x[i]) / rho for i in range(3)]
    la, lo, _ = geodetic(x)
    up = [math.cos(la) * math.cos(lo), math.cos(la) * math.sin(lo), math.sin(la)]
    return rho, unit, math.asin(sum(a * b for a, b in zip(unit, up)))


def tropo(el: float, h: float) -> float:
    h = min(max(h, -500.0), 9000.0)  # the standard atmosphere is not used outside this range
    return 2.3 * math.exp(-0.116e-3 * h) * 1.001 / math.sqrt(0.002001 + math.sin(el) ** 2)


def invert4(m: list[list[float]]) -> list[list[float]]:
    a = [row[:] + [1.0 if i == j else 0.0 for j in range(4)] for i, row in enumerate(m)]
    for c in range(4):
        p = max(range(c, 4), key=lambda r: abs(a[r][c]))
        a[c], a[p] = a[p], a[c]
        a[c] = [v / a[c][c] for v in a[c]]
        for r in range(4):
            if r != c:
                a[r] = [v - a[r][c] * w for v, w in zip(a[r], a[c])]
    return [row[4:] for row in a]


def pdop(x: list[float], sats: list[list[float]]) -> float:
    rows = [[-u for u in seen_from(x, s)[1]] + [1.0] for s in sats]
    q = invert4([[sum(r[i] * r[j] for r in rows) for j in range(4)] for i in range(4)])
    return math.sqrt(q[0][0] + q[1][1] + q[2][2])


# ---------- synthetic ranges and the expected answer ----------

def synth(orbits: dict, place: tuple, t_rx: float, dual: bool) -> dict[int, float]:
    x = ecef(*place)
    out = {}
    for sv, o in sorted(orbits.items()):
        rng = 2.3e7
        el = 0.0
        for _ in range(12):
            t = t_rx - rng / C
            t -= sat_state(o, t, dual)[1] / C
            pos, clk = sat_state(o, t, dual)
            rho, _, el = seen_from(x, pos)
            rng = rho + CLOCK_BIAS_M - clk + tropo(el, place[2])
        if math.degrees(el) >= MASK_DEG:
            out[sv] = rng
    return out


def least_squares(orbits: dict, ranges: dict[int, float], t_rx: float, dual: bool, start: list[float]):
    x, b = start[:], 0.0
    states = {}
    for sv, rng in ranges.items():
        t = t_rx - rng / C
        t -= sat_state(orbits[sv], t, dual)[1] / C
        states[sv] = sat_state(orbits[sv], t, dual)
    sigma_range = SIGMA_M * (math.hypot(K1, K5) if dual else 1.0)
    for _ in range(12):
        n = [[0.0] * 4 for _ in range(4)]
        y = [0.0] * 4
        resid = {}
        for sv, rng in ranges.items():
            pos, clk = states[sv]
            rho, unit, el = seen_from(x, pos)
            s = math.hypot(sigma_range, 0.5 / max(math.sin(el), 0.1))
            v = rng - (rho + b - clk + tropo(el, geodetic(x)[2]))
            h = [-unit[0], -unit[1], -unit[2], 1.0]
            resid[sv] = v / s
            for i in range(4):
                y[i] += h[i] * v / s ** 2
                for j in range(4):
                    n[i][j] += h[i] * h[j] / s ** 2
        q = invert4(n)
        dx = [sum(q[i][j] * y[j] for j in range(4)) for i in range(4)]
        x = [x[i] + dx[i] for i in range(3)]
        b += dx[3]
    return x, resid, [states[sv][0] for sv in ranges]


def expected(orbits: dict, ranges: dict[int, float], place: tuple, t_rx: float, dual: bool) -> dict:
    """What an engine must answer. Same rules as docs/OSNMA_PROFILE.md: chi-square, one exclusion per round, 50 m, 10, 20."""
    truth = ecef(*place)
    chi = lambda r: sum(v * v for v in r.values())
    kept = dict(ranges)
    dropped: list[int] = []
    x, resid, sats = least_squares(orbits, kept, t_rx, dual, truth)
    while len(kept) >= 6 and chi(resid) > CHI2[len(kept) - 4]:
        worst = max(resid, key=lambda k: abs(resid[k]))
        dropped.append(worst)
        del kept[worst]
        x, resid, sats = least_squares(orbits, kept, t_rx, dual, truth)
    dof = len(kept) - 4
    state = "unchecked" if dof == 0 else ("passed" if chi(resid) <= CHI2[dof] else "failed")
    if state == "passed" and dropped:
        for other in itertools.combinations(ranges, len(dropped)):
            if set(other) == set(dropped):
                continue
            alt_x, alt_r, _ = least_squares(orbits, {k: v for k, v in ranges.items() if k not in other}, t_rx, dual, truth)
            if chi(alt_r) <= CHI2[dof] and math.dist(alt_x, x) > 50.0:
                state = "ambiguous"
    dop = pdop(x, sats)
    if dop > 20.0:
        level = "none"
    elif state in ("failed", "ambiguous") or dop > 10.0:
        level = "amber"
    else:
        level = "green"
    return dict(used="+".join(str(s) for s in sorted(kept)), pdop=dop, state=state, level=level, error=math.dist(x, truth))


def main() -> None:
    orbits = load_orbits()
    t_rx = max(o["toe"] for o in orbits.values()) + 600
    rows = []

    def add(name: str, place: tuple, dual: bool, svids, push: tuple[int, float] | None = None,
            at: float = t_rx) -> None:
        full = synth(orbits, place, at, dual)
        ranges = {sv: full[sv] + (push[1] if push and push[0] == sv else 0.0) for sv in svids}
        want = expected(orbits, ranges, place, at, dual)
        meas = "+".join(f"{sv}:{rng:.4f}" for sv, rng in ranges.items())
        rows.append(f"{name},{place[0]},{place[1]},{place[2]},{at:.1f},{WEEK},{'dual' if dual else 'e1'},{meas},"
                    f"{want['used']},{want['pdop']:.4f},{want['state']},{want['level']},{want['error']:.2f}")

    svids = sorted(synth(orbits, PLACE, t_rx, False))
    add("control_e1", PLACE, False, svids)
    add("control_dual", PLACE, True, svids)
    quads = list(itertools.combinations(svids, 4))
    for n, quad in enumerate(quads):
        add(f"clean4_{n:02d}", PLACE, False, quad)
        add(f"clean4_dual_{n:02d}", PLACE, True, quad)
    # Both sides of the limits 10 (green to amber) and 20 (no coordinates): the time is moved until the PDOP is there
    def quad_pdop(at: float, quad: tuple) -> float:
        ranges = synth(orbits, PLACE, at, False)
        if any(sv not in ranges for sv in quad):
            return math.nan
        return pdop(ecef(*PLACE), [sat_state(orbits[sv], at - ranges[sv] / C, False)[0] for sv in quad])

    def crossing(limit: float) -> tuple[float, float, tuple]:
        for quad in quads:
            for at in range(int(t_rx) - 12_000, int(t_rx) + 12_000, 600):
                a, b = quad_pdop(at, quad), quad_pdop(at + 600, quad)
                if min(a, b) < limit - 0.02 and limit + 0.02 < max(a, b) < 2 * limit:
                    return (at, at + 600, quad) if a < b else (at + 600, at, quad)
        raise SystemExit(f"no geometry crosses PDOP {limit}")

    for limit in (10.0, 20.0):
        low, high, quad = crossing(limit)
        for side, target in (("below", limit - 0.01), ("above", limit + 0.01)):
            a, b = low, high
            for _ in range(40):
                mid = (a + b) / 2
                a, b = (mid, b) if quad_pdop(mid, quad) < target else (a, mid)
            add(f"limit{limit:.0f}_{side}", PLACE, False, quad, at=round(b, 1))
    # The audit's sweep: every set of 4, 5 and 6 satellites, one range pushed by +100 or -100 m in turn (192 cases)
    n = 0
    for size, signs in ((4, 2), (5, 2), (6, 2)):
        for subset in itertools.combinations(svids, size):
            for sv in subset:
                for sign in (100.0, -100.0)[:signs]:
                    add(f"push{size}_{n:03d}", PLACE, False, subset, (sv, sign))
                    n += 1
    header = [
        "# TRISAT shared position cases, written by make_pvt_cases.py (do not edit by hand). Real Galileo orbits from",
        "# osnma/s22_zedf9p_e1b_inav_slowmac.csv; receiver places and ranges are SYNTHETIC. push*: one range moved by 100 m.",
        "# Every range: C/N0 40 dB-Hz, sigma 0.5 m; dual gives the same range on E1 and E5b (no ionosphere).",
        "# pdop is geometric (no weights). level: green, amber (failed, ambiguous or PDOP > 10), none (PDOP > 20: no fix).",
        "case,lat,lon,height_m,rcv_tow,gps_week,mode,svid:range_m,used,pdop,state,level,error_m",
    ]
    text = "\n".join(header + rows) + "\n"
    if "--check" in sys.argv:
        if OUT.read_text(encoding="utf-8") != text:
            sys.exit("pvt_cases.csv is not what make_pvt_cases.py writes")
        return
    OUT.write_text(text, encoding="utf-8")
    print(f"{len(rows)} cases, {n} with a pushed range")


if __name__ == "__main__":
    main()
