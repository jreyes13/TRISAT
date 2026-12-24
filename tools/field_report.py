#!/usr/bin/env python3
"""Field-test report from TRISAT session logs: one HTML page, a CSV and a notes file per test.

    python3 tools/field_report.py --lang es --name 2026-12-24_1358 S22=log1 "Pixel 6=log2"

Logs of the same test go in one report, so the devices can be compared. The output folder is
field_logs/reports/<name>/ (git-ignored):

    report.html   charts, figures and the automatic findings
    summary.csv   one row per log
    notes.md      written once as a template and never overwritten: place, antenna, sky, conclusions

The report has no coordinates. It repeats the OSNMA results the app wrote in the log; it does not verify them again.
The "difference" is against the receiver's own position, not against a surveyed point, so it is not an absolute error.
Only the Python standard library is used.
"""
import argparse
import csv
import hashlib
import html
import math
import re
import statistics as st
import sys
from collections import Counter, defaultdict
from datetime import datetime, timezone
from pathlib import Path

GPS_EPOCH = 315964800
LEAP_SECONDS = 18
GST_WEEK_OFFSET = 1024  # Galileo week = GPS week - 1024
WEEK = 604800
PAGES = 15  # E1-B pages of one satellite in a 30 s subframe
LINE = re.compile(r"(\d{4}-\d\d-\d\dT[\d:.]+)Z \[([A-Z-]+)\] (.*)")

TEXT = {
    "title": ("Field test", "Prueba de campo"),
    "made": ("Generated from the session logs. No coordinates are included.",
             "Generado a partir de los registros de sesión. No incluye coordenadas."),
    "found": ("What happened", "Qué ha pasado"),
    "figures": ("Figures", "Cifras"),
    "pages_t": ("Galileo pages received per satellite", "Páginas Galileo recibidas por satélite"),
    "pages_d": ("Each column is a 30 s subframe. Up to app version 2.7.4, TRISAT verifies a satellite's tags only in the darkest cells (15 of 15).",
                "Cada columna es un subframe de 30 s. Hasta la versión 2.7.4 de la app, TRISAT solo verifica las etiquetas de un satélite en las casillas más oscuras (15 de 15)."),
    "yield_t": ("Pages received by signal strength", "Páginas recibidas según la fuerza de la señal"),
    "yield_d": ("Share of the expected E1 pages, by C/N0.", "Porcentaje de las páginas E1 esperadas, según el C/N0."),
    "position": ("Position", "Posición"),
    "fix": ("fix from authenticated data", "posición con datos autenticados"),
    "nofix": ("no authenticated fix", "sin posición autenticada"),
    "notes": ("Notes and conclusions", "Notas y conclusiones"),
    "table": ("Show as a table", "Ver como tabla"),
    "cno": ("C/N0 (dB-Hz)", "C/N0 (dB-Hz)"),
    "pages": ("pages", "páginas"),
    "none": ("none", "ninguna"),
    "device": ("Device", "Dispositivo"),
    "start_utc": ("Start (UTC)", "Inicio (UTC)"),
    "minutes": ("Duration (min)", "Duración (min)"),
    "version": ("App version", "Versión de la app"),
    "start_kind": ("Start", "Arranque"),
    "cold": ("cold", "en frío"),
    "warm": ("warm (saved DSM-KROOT)", "en caliente (DSM-KROOT guardado)"),
    "first_page_s": ("First page (s)", "Primera página (s)"),
    "kroot_s": ("DSM-KROOT verified (s)", "DSM-KROOT verificado (s)"),
    "first_auth_s": ("First authenticated data (s)", "Primeros datos autenticados (s)"),
    "first_fix_s": ("First authenticated fix (s)", "Primera posición autenticada (s)"),
    "fixes": ("Authenticated fixes", "Posiciones autenticadas"),
    "coverage_pct": ("Epochs with a fix after the first one (%)", "Épocas con posición desde la primera (%)"),
    "tags_ok": ("Tags authenticated", "Etiquetas autenticadas"),
    "tags_failed": ("Tags failed", "Etiquetas fallidas"),
    "keys": ("TESLA keys verified", "Claves TESLA verificadas"),
    "subframes": ("Complete subframes", "Subframes completos"),
    "cno_median": ("Median C/N0 (dB-Hz)", "C/N0 mediano (dB-Hz)"),
    "diff_p50_m": ("Horizontal difference from the receiver, median (m)", "Diferencia horizontal con el receptor, mediana (m)"),
    "diff_p95_m": ("Same, 95th percentile (m)", "Ídem, percentil 95 (m)"),
    "diff_max_m": ("Same, maximum (m)", "Ídem, máximo (m)"),
    "four_sat_pct": ("Fixes with 4 satellites, no redundancy (%)", "Posiciones con 4 satélites, sin redundancia (%)"),
    "clock_s": ("Phone clock minus satellite time (s)", "Reloj del teléfono menos hora del satélite (s)"),
    "sha256": ("Log SHA-256", "SHA-256 del registro"),
    "f_failed": ("{n} OSNMA tag(s) FAILED. Look at this first: it can be tampering or a decoding fault.",
                 "{n} etiqueta(s) OSNMA FALLIDAS. Es lo primero que hay que mirar: puede ser manipulación o un fallo de lectura."),
    "f_clean": ("All {n} conclusive OSNMA tags matched; none failed.",
                "Las {n} etiquetas OSNMA concluyentes son correctas; ninguna falla."),
    "f_nopages": ("No Galileo navigation page was received.", "No se recibió ninguna página de navegación Galileo."),
    "f_gap": ("Nothing was recorded for {m} min from {h} UTC. The log does not say why; an app in the background or a phone that went to sleep does this.",
              "No se grabó nada durante {m} min desde las {h} UTC. El registro no dice por qué; pasa cuando la app queda en segundo plano o el teléfono se duerme."),
    "f_cold": ("The DSM-KROOT took {m} min (cold start). Before it nothing can be authenticated.",
               "El DSM-KROOT tardó {m} min (arranque en frío). Antes no se puede autenticar nada."),
    "f_nokroot": ("The DSM-KROOT was never completed, so nothing could be authenticated.",
                  "El DSM-KROOT no llegó a completarse, así que no se pudo autenticar nada."),
    "f_subframes": ("Only {n} of {t} satellite subframes were complete ({p} %). Up to app version 2.7.4, one lost page discards the tags of that satellite for 30 s.",
                    "Solo {n} de {t} subframes de satélite llegaron completos ({p} %). Hasta la versión 2.7.4 de la app, una página perdida descarta las etiquetas de ese satélite durante 30 s."),
    "f_weak": ("{p} % of the signal samples are below 30 dB-Hz, where this log has {y} % of the expected pages (above: {z} %).",
               "El {p} % de las muestras de señal están por debajo de 30 dB-Hz, donde este registro tiene el {y} % de las páginas esperadas (por encima: {z} %)."),
    "f_nofix": ("There was no authenticated fix. Last reason in the log: “{r}”.",
                "No hubo posición autenticada. Último motivo en el registro: «{r}»."),
    "f_four": ("{p} % of the fixes use only 4 satellites: the residual check cannot detect a wrong one.",
               "El {p} % de las posiciones usan solo 4 satélites: no hay redundancia para detectar uno erróneo."),
    "f_clock": ("The phone clock is {s} s away from satellite time. OSNMA accepts up to 30 s.",
                "El reloj del teléfono está a {s} s de la hora del satélite. OSNMA admite hasta 30 s."),
    "f_open": ("The log has no closing line: the app was stopped, or was still recording when it was copied.",
               "El registro no tiene línea de cierre: la app se detuvo, o seguía grabando al copiarlo."),
    "f_version": ("The log does not say the app version or the phone model.",
                  "El registro no dice la versión de la app ni el modelo de teléfono."),
    "f_pair": ("Same instants, same satellites: {a} received {d} dB more than {b} (median).",
               "Mismos instantes y mismos satélites: {a} recibió {d} dB más que {b} (mediana)."),
}

NOTES = {
    "en": """## Conditions

- Purpose of the test:
- Place and view of the sky (no address or coordinates):
- Position of the phones (hand, balcony, roof, car):
- App version and phone model:
- Weather and anything unusual:

## Conclusions

- 
""",
    "es": """## Condiciones

- Objetivo de la prueba:
- Lugar y vista del cielo (sin dirección ni coordenadas):
- Colocación de los teléfonos (mano, balcón, azotea, coche):
- Versión de la app y modelo de teléfono:
- Tiempo y cualquier cosa rara:

## Conclusiones

- 
""",
}


def percentile(values, q):
    v = sorted(values)
    return v[min(len(v) - 1, int(len(v) * q))] if v else None


def _bits(data, start, length):
    return int.from_bytes(data, "big") >> (len(data) * 8 - start - length) & ((1 << length) - 1)


def _wt5_page_start(page_hex):
    """GST page start from the time word WT5 (WN bits 73-84, TOW bits 85-104). None for other layouts."""
    raw = bytes.fromhex(page_hex)
    odd = {29: 114, 30: 120}.get(len(raw))
    if odd is None:
        return None
    word = (_bits(raw, 2, 112) << 16) | _bits(raw, odd + 2, 16)
    week, tow = word >> (128 - 85) & 0xFFF, word >> (128 - 105) & 0xFFFFF
    return week * WEEK + tow - tow % 2


class Session:
    """What one log says, already reduced to the figures of the report."""

    def __init__(self, path, name):
        self.path, self.name = Path(path), name
        raw = self.path.read_bytes()
        self.sha256 = hashlib.sha256(raw).hexdigest()
        lines = raw.decode("utf-8-sig", errors="replace").splitlines()
        self.closed = any(l.startswith("# session closed") for l in lines)
        header = " ".join(l for l in lines[:5] if l.startswith("#"))
        found = re.search(r"\bv(\d+\.\d+\.\d+)", header)
        self.version = found[1] if found else None
        self.events = []
        for l in lines:
            m = LINE.match(l)
            if m:
                t = datetime.fromisoformat(m[1]).replace(tzinfo=timezone.utc).timestamp()
                self.events.append((t, m[2], m[3]))
        if not self.events:
            raise ValueError(f"{path}: no TRISAT log lines")
        self.start, self.end = self.events[0][0], self.events[-1][0]
        self._read()

    def _read(self):
        pages, self.cno, self.epochs, clock = [], defaultdict(dict), [], []
        self.osnma, self.fixes, self.reason, self.kroot, self.warm = Counter(), [], None, None, False
        self.first_auth = None
        for t, tag, msg in self.events:
            if tag == "INAV":
                m = re.match(r"E(\d+) \S+ WT(\d+) CRC OK ([0-9A-Fa-f]+)", msg)
                if m:
                    pages.append((t, int(m[1]), int(m[2]), m[3]))
            elif tag == "RAWX":
                sats = re.findall(r"E(\d+) sig 0 \S+ m (\S+) dB-Hz", msg)
                if sats:
                    self.epochs.append(t)
                for s, c in sats:
                    self.cno[int(s)][int(t)] = float(c)
                m = re.match(r"PHONE WN (\d+) TOW (\S+)", msg)
                if m:
                    clock.append(t + LEAP_SECONDS - GPS_EPOCH - int(m[1]) * WEEK - float(m[2]))
            elif tag == "OSNMA":
                kind = msg.split(":")[0]
                self.osnma[kind] += 1
                if kind == "KrootVerified" and self.kroot is None:
                    self.kroot = t
                if kind == "TagAuthenticated" and self.first_auth is None:
                    self.first_auth = t
            elif tag == "SYS" and "warm start" in msg:
                self.warm = True
            elif tag == "AUTH-PVT":
                if msg.startswith("FIX "):
                    sv = re.search(r"(\d+) SVs", msg)
                    d = re.search(r"vs receiver: (\S+) m horizontal", msg)
                    self.fixes.append((t, int(sv[1]) if sv else None, float(d[1]) if d else None))
                elif msg.startswith("NO FIX"):
                    self.reason = msg.split(" · ")[1] if " · " in msg else msg
        self.clock = st.median(clock) if clock else None
        self.first_page = pages[0][0] if pages else None
        self.page_count = len(pages)
        # GST of the pages: from the time words; without one, from the UTC of the log
        offsets = [g - t for t, _, w, h in pages if w == 5 and (g := _wt5_page_start(h)) is not None]
        self.to_gst = st.median(offsets) if offsets else LEAP_SECONDS - GPS_EPOCH - GST_WEEK_OFFSET * WEEK
        slots = defaultdict(set)
        for t, s, _, _ in pages:
            g = round((t + self.to_gst) / 2) * 2
            slots[s, g // 30].add(g % 30 // 2)
        self.subframes = {k: len(v) for k, v in slots.items()}
        # Pages against signal: each satellite with a C/N0 sample at an expected page time
        self.page_yield = defaultdict(lambda: [0, 0])
        if pages:
            for s, samples in self.cno.items():
                got = {round((t + self.to_gst) / 2) for t, sv, _, _ in pages if sv == s}
                first = round((pages[0][0] + self.to_gst) / 2)
                for k in range(first, round((pages[-1][0] + self.to_gst) / 2) + 1):
                    at = int(k * 2 - self.to_gst)
                    c = samples.get(at, samples.get(at + 1))
                    if c is not None:
                        b = self.page_yield[int(min(max(c, 15), 49) // 5 * 5)]
                        b[0] += 1
                        b[1] += k in got

    def after(self, t):
        return None if t is None else round(t - self.start)

    @property
    def complete(self):
        return sum(n == PAGES for n in self.subframes.values())

    def yield_pct(self, bins):
        n = sum(self.page_yield[b][0] for b in list(self.page_yield) if bins(b))
        return round(100 * sum(self.page_yield[b][1] for b in list(self.page_yield) if bins(b)) / n) if n else 0

    def figures(self, lang):
        all_cno = [c for s in self.cno.values() for c in s.values()]
        diffs = [d for _, _, d in self.fixes if d is not None]
        since = sum(t >= self.fixes[0][0] - 1 for t in self.epochs) if self.fixes else 0
        four = sum(n == 4 for _, n, _ in self.fixes)
        r = lambda v, d=1: None if v is None else round(v, d)
        return {
            "device": self.name,
            "start_utc": datetime.fromtimestamp(self.start, timezone.utc).strftime("%Y-%m-%d %H:%M:%S"),
            "minutes": r((self.end - self.start) / 60),
            "version": self.version,
            "start_kind": tr("warm" if self.warm else "cold", lang),
            "first_page_s": self.after(self.first_page),
            "kroot_s": self.after(self.kroot) if self.kroot is None or not self.warm else 0,
            "first_auth_s": self.after(self.first_auth),
            "first_fix_s": self.after(self.fixes[0][0]) if self.fixes else None,
            "fixes": len(self.fixes),
            "coverage_pct": min(100, round(100 * len(self.fixes) / since)) if since else None,
            "tags_ok": self.osnma["TagAuthenticated"],
            "tags_failed": self.osnma["TagFailed"],
            "keys": self.osnma["TeslaKeyVerified"],
            "subframes": f"{self.complete} / {len(self.subframes)}",
            "cno_median": r(st.median(all_cno)) if all_cno else None,
            "diff_p50_m": r(percentile(diffs, .5)), "diff_p95_m": r(percentile(diffs, .95)),
            "diff_max_m": r(max(diffs)) if diffs else None,
            "four_sat_pct": round(100 * four / len(self.fixes)) if self.fixes else None,
            "clock_s": r(self.clock),
            "sha256": self.sha256,
        }

    def findings(self, lang):
        """(level, text) from fixed rules, each one tied to a figure of the log."""
        out = []
        add = lambda level, key, **kw: out.append((level, tr(key, lang).format(**kw)))
        failed, ok = self.osnma["TagFailed"], self.osnma["TagAuthenticated"]
        if failed:
            add("critical", "f_failed", n=failed)
        elif ok:
            add("good", "f_clean", n=ok)
        for a, b in zip(self.events, self.events[1:]):
            if b[0] - a[0] > 60:
                add("warning", "f_gap", m=round((b[0] - a[0]) / 60), h=datetime.fromtimestamp(a[0], timezone.utc).strftime("%H:%M"))
        if not self.page_count:
            add("warning", "f_nopages")
        elif self.kroot is None:
            add("warning", "f_nokroot")
        elif not self.warm:
            add("info", "f_cold", m=round((self.kroot - self.start) / 60, 1))
        if self.reason and not self.fixes:
            add("warning", "f_nofix", r=self.reason)
        if self.subframes and self.complete < len(self.subframes) / 2:
            add("warning", "f_subframes", n=self.complete, t=len(self.subframes), p=round(100 * self.complete / len(self.subframes)))
        cno = [c for s in self.cno.values() for c in s.values()]
        if cno and self.page_yield:
            weak = round(100 * sum(c < 30 for c in cno) / len(cno))
            if weak >= 25:
                add("warning", "f_weak", p=weak, y=self.yield_pct(lambda b: b < 30), z=self.yield_pct(lambda b: b >= 30))
        four = sum(n == 4 for _, n, _ in self.fixes)
        if self.fixes and four / len(self.fixes) >= .1:
            add("info", "f_four", p=round(100 * four / len(self.fixes)))
        if self.clock is not None and abs(self.clock) >= 1:
            add("info", "f_clock", s=f"{self.clock:+.1f}")
        if not self.closed:
            add("info", "f_open")
        if self.version is None:
            add("info", "f_version")
        return out


def tr(key, lang):
    return TEXT[key][1 if lang == "es" else 0]


def compare(sessions, lang):
    """Signal of two devices at the same second (corrected with satellite time) on the same satellites."""
    out = []
    for i, a in enumerate(sessions):
        for b in sessions[i + 1:]:
            shift = round((b.clock or 0) - (a.clock or 0))
            d = [c - b.cno[s][t + shift] for s in a.cno if s in b.cno for t, c in a.cno[s].items() if t + shift in b.cno[s]]
            if len(d) >= 60:
                m = st.median(d)
                hi, lo = (a, b) if m >= 0 else (b, a)
                out.append(("info", tr("f_pair", lang).format(a=hi.name, b=lo.name, d=round(abs(m), 1))))
    return out


# ---------- HTML ----------

CSS = """
:root{--page:#f9f9f9;--card:#fff;--ink:#191919;--ink2:#666;--line:#e7e7e7;--axis:#c2c2c2;--s1:#257de0;--s2:#f47230;--s3:#00b894;
--c1:#cce3fd;--c2:#84b9f3;--c3:#338ced;--c4:#0f4a96;--good:#0aac23;--warning:#fbb315;--critical:#dc3c3d;color-scheme:light dark}
@media(prefers-color-scheme:dark){:root{--page:#0b0b0b;--card:#191919;--ink:#efefef;--ink2:#9c9c9c;--line:#303030;--axis:#474747;
--s1:#338ced;--s2:#e76624;--s3:#00a888;--c1:#0e3d7e;--c2:#1757ac;--c3:#338ced;--c4:#b6d5f8}}
*{box-sizing:border-box}body{margin:0;background:var(--page);color:var(--ink);font:16px/1.5 system-ui,sans-serif}
main{max-width:980px;margin:0 auto;padding:32px 20px 64px}h1{font-size:28px;line-height:1.2;margin:0 0 4px}
h2{font-size:20px;margin:40px 0 4px}h3{font-size:16px;margin:20px 0 6px}p{margin:4px 0 12px;max-width:70ch}.sub{color:var(--ink2);font-size:14px}
.scroll{overflow-x:auto}table{border-collapse:collapse;width:100%;font-size:14px}th,td{text-align:left;padding:7px 10px;border-bottom:1px solid var(--line);vertical-align:top}
th{font-weight:500;color:var(--ink2)}td{font-variant-numeric:tabular-nums;overflow-wrap:anywhere}thead th{color:var(--ink);font-weight:600}
ul.f{list-style:none;padding:0;margin:0}ul.f li{padding:5px 0 5px 28px;position:relative;max-width:80ch}ul.f b{position:absolute;left:0;width:18px;text-align:center}
.good b{color:var(--good)}.warning b{color:#b87900}.critical b{color:var(--critical)}.info b{color:var(--ink2)}
svg{display:block;width:100%;height:auto}svg text{fill:var(--ink2);font:12px system-ui,sans-serif}svg .v{fill:var(--ink)}
.legend{display:flex;flex-wrap:wrap;gap:4px 16px;font-size:13px;color:var(--ink2);margin:6px 0}.legend i{display:inline-block;width:12px;height:12px;border-radius:2px;margin-right:6px;vertical-align:-1px}
rect[tabindex]:hover,rect[tabindex]:focus{stroke:var(--ink);stroke-width:1.5;outline:none}
#tip{position:fixed;pointer-events:none;background:var(--ink);color:var(--card);font-size:13px;padding:4px 8px;border-radius:4px;display:none;z-index:9}
details{margin:8px 0;font-size:14px}summary{cursor:pointer;color:var(--ink2)}.notes{white-space:normal}@media print{details{display:none}}
"""
JS = """const T=document.getElementById('tip');const show=(e,x,y)=>{T.textContent=e.dataset.t;T.style.display='block';
T.style.left=Math.max(4,Math.min(x+12,innerWidth-T.offsetWidth-8))+'px';T.style.top=Math.max(4,y-34)+'px'};
document.querySelectorAll('[data-t]').forEach(e=>{e.addEventListener('pointermove',v=>show(e,v.clientX,v.clientY));
e.addEventListener('focus',()=>{const r=e.getBoundingClientRect();show(e,r.x,r.y)});
['pointerleave','blur'].forEach(n=>e.addEventListener(n,()=>T.style.display='none'))});"""
esc = lambda v: html.escape(str(v))


def heatmap(s, lang):
    first, last = int((s.start + s.to_gst) // 30), int((s.end + s.to_gst) // 30)
    sats = sorted({k[0] for k in s.subframes})
    step = max(1, math.ceil((last - first + 1) / 130))  # long sessions: several subframes per column, their mean
    cols = (last - first) // step + 1
    left, w, row = 74, 900, 18
    cw = (w - left) / max(cols, 30)
    clock = lambda c: datetime.fromtimestamp((first + c * step) * 30 - s.to_gst, timezone.utc)
    out, rail = [], len(sats) * row + 8
    for y, sat in enumerate(sats):
        out.append(f'<text x="0" y="{y * row + 13}">E{sat:02d}</text>')
        for c in range(cols):
            n = sum(s.subframes.get((sat, first + c * step + k), 0) for k in range(step)) / step
            if n:
                level = 4 if n == PAGES else 3 if n >= 10 else 2 if n >= 5 else 1
                out.append(f'<rect x="{left + c * cw:.1f}" y="{y * row}" width="{max(cw - 1, .8):.1f}" height="{row - 2}" rx="1.5" fill="var(--c{level})" '
                           f'data-t="E{sat:02d} · {clock(c):%H:%M:%S} UTC · {n:.0f}/15 {tr("pages", lang)}"/>')
    fixed = {(int((t + s.to_gst) // 30) - first) // step for t, _, _ in s.fixes}
    out.append(f'<text x="0" y="{rail + 13}">{tr("position", lang)}</text>')
    for c in range(cols):
        good = c in fixed
        out.append(f'<rect x="{left + c * cw:.1f}" y="{rail}" width="{max(cw - 1, .8):.1f}" height="{row - 4}" rx="1.5" fill="var(--{"good" if good else "line"})" '
                   f'data-t="{clock(c):%H:%M:%S} UTC · {tr("fix" if good else "nofix", lang)}"/>')
    for c in range(0, cols, max(1, round(cols / 6))):
        out.append(f'<text x="{left + c * cw:.1f}" y="{rail + 32}">{clock(c):%H:%M}</text>')
    return f'<svg viewBox="0 0 {w} {rail + 38}" role="img" aria-label="{esc(tr("pages_t", lang))}, {esc(s.name)}">{"".join(out)}</svg>'


def yield_chart(sessions, lang):
    bins = list(range(15, 50, 5))
    w, h, left, top = 900, 210, 44, 14
    group, n = (w - left) / len(bins), len(sessions)
    bw = min(28, (group - 20) / n - 2)
    out = []
    for v in (0, 50, 100):
        y = top + h - h * v / 100
        out.append(f'<line x1="{left}" x2="{w}" y1="{y}" y2="{y}" stroke="var(--{"axis" if v == 0 else "line"})"/><text x="0" y="{y + 4}">{v} %</text>')
    for i, b in enumerate(bins):
        mid = left + group * (i + .5)
        label = f"{b}–{b + 5}" if 15 < b < 45 else ("&lt; 20" if b == 15 else "≥ 45")
        out.append(f'<text x="{mid:.0f}" y="{top + h + 18}" text-anchor="middle">{label}</text>')
        for k, s in enumerate(sessions):
            total, got = s.page_yield.get(b, (0, 0))
            if total < 10:
                continue
            p = 100 * got / total
            x, bar = mid - n * (bw + 2) / 2 + k * (bw + 2), max(h * p / 100, 1)
            out.append(f'<rect x="{x:.1f}" y="{top + h - bar:.1f}" width="{bw:.1f}" height="{bar:.1f}" rx="{min(4, bar / 2):.1f}" fill="var(--s{k % 3 + 1})" tabindex="0" '
                       f'data-t="{esc(s.name)} · {label} dB-Hz · {p:.0f} % ({got}/{total})"/>')
    out.append(f'<text x="{(w + left) / 2}" y="{top + h + 38}" text-anchor="middle">{tr("cno", lang)}</text>')
    return f'<svg viewBox="0 0 {w} {top + h + 44}" role="img" aria-label="{esc(tr("yield_t", lang))}">{"".join(out)}</svg>'


def yield_table(sessions, lang):
    rows = "".join(f"<tr><th>{'&lt; 20' if b == 15 else '≥ 45' if b == 45 else f'{b}–{b + 5}'}</th>" + "".join(
        f"<td>{f'{100 * v[1] / v[0]:.0f} % ({v[1]}/{v[0]})' if (v := s.page_yield.get(b, (0, 0)))[0] else '–'}</td>" for s in sessions) + "</tr>"
        for b in range(15, 50, 5))
    head = "".join(f"<th>{esc(s.name)}</th>" for s in sessions)
    return f'<details><summary>{tr("table", lang)}</summary><div class="scroll"><table><thead><tr><th>dB-Hz</th>{head}</tr></thead>{rows}</table></div></details>'


def notes_html(text):
    out, open_list = [], False
    for l in text.splitlines():
        item = l.startswith("- ")
        if open_list and not item:
            out.append("</ul>")
        if item and not open_list:
            out.append("<ul>")
        open_list = item
        body = re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", esc(l[2:] if item else l.lstrip("# ")))
        if item and body.strip():
            out.append(f"<li>{body}</li>")
        elif l.startswith("#"):
            out.append(f"<h3>{body}</h3>")
        elif body.strip() and not item:
            out.append(f"<p>{body}</p>")
    return "".join(out) + ("</ul>" if open_list else "")


def render(name, sessions, notes, lang):
    icon = {"good": "✓", "warning": "!", "critical": "✕", "info": "·"}
    items = lambda f: '<ul class="f">' + "".join(f'<li class="{lv}"><b aria-hidden="true">{icon[lv]}</b>{esc(t)}</li>' for lv, t in f) + "</ul>"
    figs = [s.figures(lang) for s in sessions]
    table = "".join(f"<tr><th>{tr(k, lang)}</th>" + "".join(f"<td>{esc('–' if f[k] is None else f[k])}</td>" for f in figs) + "</tr>"
                    for k in figs[0] if k != "device")
    found = "".join(f"<h3>{esc(s.name)}</h3>{items(s.findings(lang))}" for s in sessions)
    both = compare(sessions, lang)
    scale = "".join(f'<span><i style="background:var(--{c})"></i>{t}</span>' for c, t in
                    (("c1", "1–4"), ("c2", "5–9"), ("c3", "10–14"), ("c4", f"15 {tr('pages', lang)}"), ("good", tr("fix", lang)), ("line", tr("nofix", lang))))
    maps = "".join(f"<h3>{esc(s.name)}</h3>{heatmap(s, lang)}" for s in sessions if s.subframes)
    legend = "".join(f'<span><i style="background:var(--s{k % 3 + 1})"></i>{esc(s.name)}</span>' for k, s in enumerate(sessions)) if len(sessions) > 1 else ""
    charts = "" if not maps else (
        f'<h2>{tr("pages_t", lang)}</h2><p class="sub">{tr("pages_d", lang)}</p><div class="legend">{scale}</div>{maps}'
        f'<h2>{tr("yield_t", lang)}</h2><p class="sub">{tr("yield_d", lang)}</p><div class="legend">{legend}</div>'
        f'{yield_chart(sessions, lang)}{yield_table(sessions, lang)}')
    return (f'<!DOCTYPE html><html lang="{lang}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">'
            f'<title>TRISAT · {esc(name)}</title><style>{CSS}</style></head><body><main><h1>{tr("title", lang)} · {esc(name)}</h1>'
            f'<p class="sub">{tr("made", lang)}</p><h2>{tr("notes", lang)}</h2><div class="notes">{notes_html(notes)}</div>'
            f'<h2>{tr("found", lang)}</h2>{found}{items(both) if both else ""}{charts}'
            f'<h2>{tr("figures", lang)}</h2><div class="scroll"><table><thead><tr><th></th>{"".join(f"<th>{esc(s.name)}</th>" for s in sessions)}</tr></thead>{table}</table></div>'
            f'</main><div id="tip" role="status"></div><script>{JS}</script></body></html>')


def main(argv=None):
    p = argparse.ArgumentParser(description="Field-test report from TRISAT session logs.")
    p.add_argument("logs", nargs="+", metavar="DEVICE=LOG", help="up to three logs of the same test")
    p.add_argument("--name", required=True, help="name of the test, for example 2026-12-24_1358")
    p.add_argument("--lang", choices=("en", "es"), default="en")
    p.add_argument("--out", type=Path, default=Path(__file__).resolve().parent.parent / "field_logs" / "reports")
    a = p.parse_args(argv)
    if len(a.logs) > 3:
        p.error("at most three logs per report")
    if not re.fullmatch(r"[\w.-]+", a.name):
        p.error("--name: letters, digits, '.', '-' and '_' only")
    sessions = []
    for item in a.logs:
        device, sep, path = item.partition("=")
        sessions.append(Session(path if sep else item, device if sep else Path(item).stem))
    folder = a.out / a.name
    folder.mkdir(parents=True, exist_ok=True)
    notes = folder / "notes.md"
    if not notes.exists():
        notes.write_text(NOTES[a.lang], encoding="utf-8")
    (folder / "report.html").write_text(render(a.name, sessions, notes.read_text(encoding="utf-8"), a.lang), encoding="utf-8")
    with open(folder / "summary.csv", "w", newline="", encoding="utf-8") as f:
        rows = [s.figures("en") for s in sessions]
        w = csv.DictWriter(f, rows[0].keys())
        w.writeheader()
        w.writerows(rows)
    print(folder / "report.html")


if __name__ == "__main__":
    sys.exit(main())
