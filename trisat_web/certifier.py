"""TRISAT Certification Engine: Full-page A4 report with logo, map, skyplot, QR (CSV), multi-language (EN/ES/FR/IT/CS), and PDF signing."""

from __future__ import annotations

import hashlib
import io
import json
import math
import os
import secrets
import textwrap
import urllib.request
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import qrcode
from reportlab.lib.utils import simpleSplit
from PIL import Image, ImageDraw, ImageFont
from reportlab.lib import colors
from reportlab.lib.pagesizes import A4
from reportlab.lib.utils import ImageReader
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen import canvas

from trajectory_i18n import TRAJECTORY_I18N

BASE_DIR = Path(__file__).resolve().parent
LOGO_PATH = BASE_DIR / "static" / "trisat_logo.png"
STAMP_ICON_PATH = BASE_DIR / "static" / "app_icon.png"

SUPPORTED_PDF_LANGS = ("en", "es", "fr", "it", "cs")


def _init_fonts() -> tuple[str, str, str]:
    """Register UTF-8 TrueType fonts (for Czech/EU diacritics) on Linux/macOS, with Helvetica fallback."""
    candidates = [
        (
            "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
            "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
            "/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf",
        ),
        (
            "/System/Library/Fonts/Supplemental/Arial.ttf",
            "/System/Library/Fonts/Supplemental/Arial Bold.ttf",
            "/System/Library/Fonts/Supplemental/Courier New.ttf",
        ),
    ]
    for reg, bold, mono in candidates:
        if Path(reg).exists() and Path(bold).exists():
            if "TrisatSans" not in pdfmetrics.getRegisteredFontNames():
                pdfmetrics.registerFont(TTFont("TrisatSans", reg))
                pdfmetrics.registerFont(TTFont("TrisatSans-Bold", bold))
                if Path(mono).exists():
                    pdfmetrics.registerFont(TTFont("TrisatMono", mono))
            return ("TrisatSans", "TrisatSans-Bold", "TrisatMono" if Path(mono).exists() else "Courier")
    return ("Helvetica", "Helvetica-Bold", "Courier")


FONT_REG, FONT_BOLD, FONT_MONO = _init_fonts()

PDF_I18N: dict[str, dict[str, str]] = {
    "en": {
        "title": "Authenticated Position Certificate",
        "subtitle": "Galileo OS-NMA Cryptographic Verification & Evidence Report",
        "badge_auth": "OS-NMA AUTHENTICATED",
        "scan_verify": "Scan QR to verify",
        "sec_summary": "1. Verification Summary & PVT",
        "csv": "CSV Code",
        "session": "Session ID",
        "issued": "Issued (UTC)",
        "osnma": "OS-NMA",
        "tesla": "TESLA / PKID",
        "coords": "Lat / Lon",
        "alt": "Altitude",
        "gst": "GST (WN / TOW)",
        "dop": "HDOP / PDOP",
        "est_err": "Est. Error (95%)",
        "sec_map": "2. Position Map & Estimated Error",
        "sec_sky": "3. Galileo Skyplot & C/N0",
        "sky_note_nominal": "Nominal sky distribution (az/el not logged)",
        "sky_note_live": "Green = OS-NMA authenticated SV",
        "sec_sats": "4. Authenticated Galileo Satellites & OS-NMA Evidence",
        "col_prn": "PRN",
        "col_iode": "IODE",
        "col_mac": "MAC Tag",
        "col_ktow": "Key TOW (s)",
        "col_cn0": "C/N0 (dB-Hz)",
        "col_elaz": "El / Az",
        "yes": "VERIFIED",
        "no": "UNVERIFIED",
        "anti_delta": "GST vs Server Delta",
        "anti_drift": "Clock Drift Consistent",
        "footer_hash": "Evidence SHA-256:",
        "footer_url": "Verify online at:",
        "footer_legal": "TRISAT is the authoritative source of truth for CSV verification. When the PDF is signed, the signature protects its integrity.",
        "title_declared": "Declared Position Record",
        "subtitle_declared": "Position declared by the client · not re-verified by the server",
        "badge_declared": "DECLARED BY CLIENT",
        "title_demo": "DEMO — NOT A CERTIFICATE",
        "subtitle_demo": "Sample data for testing the verification flow only",
        "badge_demo": "DEMO · SAMPLE DATA",
        "draft_label": "UNSIGNED DRAFT",
        "draft_note": "Unsigned draft: no signing certificate was configured when this file was made.",
        "watermark_demo": "DEMO",
        "footer_demo": "Demonstration document with invented sample data. It is not signed and certifies nothing.",
    },
    "es": {
        "title": "Certificado de Posición Autenticada",
        "subtitle": "Verificación Criptográfica Galileo OS-NMA e Informe de Evidencia",
        "badge_auth": "OS-NMA AUTENTICADO",
        "scan_verify": "Escanea el QR para verificar",
        "sec_summary": "1. Resumen de Verificación y PVT",
        "csv": "Código CSV",
        "session": "Sesión",
        "issued": "Emisión (UTC)",
        "osnma": "Estado OS-NMA",
        "tesla": "TESLA / PKID",
        "coords": "Lat / Lon",
        "alt": "Altitud",
        "gst": "GST (WN / TOW)",
        "dop": "HDOP / PDOP",
        "est_err": "Error Est. (95%)",
        "sec_map": "2. Mapa de Posición y Error Estimado",
        "sec_sky": "3. Skyplot Galileo y C/N0",
        "sky_note_nominal": "Distribución nominal (az/el no registrada)",
        "sky_note_live": "Verde = Satélite autenticado OS-NMA",
        "sec_sats": "4. Satélites Galileo Autenticados y Evidencia OS-NMA",
        "col_prn": "PRN",
        "col_iode": "IODE",
        "col_mac": "Etiqueta MAC",
        "col_ktow": "Key TOW (s)",
        "col_cn0": "C/N0 (dB-Hz)",
        "col_elaz": "El / Az",
        "yes": "VERIFICADO",
        "no": "NO VERIF.",
        "anti_delta": "Delta GST vs Servidor",
        "anti_drift": "Deriva de Reloj Consistente",
        "footer_hash": "SHA-256 Evidencia:",
        "footer_url": "Verificar online en:",
        "footer_legal": "TRISAT es la fuente autoritativa para la verificación CSV. Si el PDF está firmado, la firma protege su integridad.",
        "title_declared": "Registro de posición declarada",
        "subtitle_declared": "Posición declarada por el cliente · no verificada de nuevo por el servidor",
        "badge_declared": "DECLARADA POR EL CLIENTE",
        "title_demo": "DEMO — NO ES UN CERTIFICADO",
        "subtitle_demo": "Datos de ejemplo solo para probar la verificación",
        "badge_demo": "DEMO · DATOS DE EJEMPLO",
        "draft_label": "BORRADOR SIN FIRMA",
        "draft_note": "Borrador sin firma: no había certificado de firma configurado al crear este archivo.",
        "watermark_demo": "DEMO",
        "footer_demo": "Documento de demostración con datos de ejemplo inventados. No está firmado y no certifica nada.",
    },
    "fr": {
        "title": "Certificat de Position Authentifiée",
        "subtitle": "Vérification Cryptographique Galileo OS-NMA & Rapport de Preuve",
        "badge_auth": "OS-NMA AUTHENTIFIÉ",
        "scan_verify": "Scanner le QR pour vérifier",
        "sec_summary": "1. Résumé de Vérification & PVT",
        "csv": "Code CSV",
        "session": "Session",
        "issued": "Émis (UTC)",
        "osnma": "Statut OS-NMA",
        "tesla": "TESLA / PKID",
        "coords": "Lat / Lon",
        "alt": "Altitude",
        "gst": "GST (WN / TOW)",
        "dop": "HDOP / PDOP",
        "est_err": "Erreur Est. (95%)",
        "sec_map": "2. Carte de Position & Erreur Estimée",
        "sec_sky": "3. Skyplot Galileo & C/N0",
        "sky_note_nominal": "Distribution nominale (az/él non enregistrés)",
        "sky_note_live": "Vert = Satellite authentifié OS-NMA",
        "sec_sats": "4. Satellites Galileo Authentifiés & Preuves OS-NMA",
        "col_prn": "PRN",
        "col_iode": "IODE",
        "col_mac": "Balise MAC",
        "col_ktow": "Key TOW (s)",
        "col_cn0": "C/N0 (dB-Hz)",
        "col_elaz": "Él / Az",
        "yes": "VÉRIFIÉ",
        "no": "NON VÉRIF.",
        "anti_delta": "Delta GST vs Serveur",
        "anti_drift": "Dérive d'Horloge Cohérente",
        "footer_hash": "SHA-256 Preuve :",
        "footer_url": "Vérifier en ligne :",
        "footer_legal": "TRISAT est la source de vérité pour la vérification CSV. Si le PDF est signé, la signature protège son intégrité.",
        "title_declared": "Relevé de position déclarée",
        "subtitle_declared": "Position déclarée par le client · non revérifiée par le serveur",
        "badge_declared": "DÉCLARÉE PAR LE CLIENT",
        "title_demo": "DÉMO — CE N’EST PAS UN CERTIFICAT",
        "subtitle_demo": "Données d’exemple pour tester la vérification uniquement",
        "badge_demo": "DÉMO · DONNÉES D’EXEMPLE",
        "draft_label": "BROUILLON NON SIGNÉ",
        "draft_note": "Brouillon non signé : aucun certificat de signature n’était configuré à la création de ce fichier.",
        "watermark_demo": "DÉMO",
        "footer_demo": "Document de démonstration avec des données d’exemple inventées. Il n’est pas signé et ne certifie rien.",
    },
    "it": {
        "title": "Certificato di Posizione Autenticata",
        "subtitle": "Verifica Crittografica Galileo OS-NMA & Rapporto di Prova",
        "badge_auth": "OS-NMA AUTENTICATO",
        "scan_verify": "Scansiona il QR per verificare",
        "sec_summary": "1. Riepilogo Verifica & PVT",
        "csv": "Codice CSV",
        "session": "Sessione",
        "issued": "Emesso (UTC)",
        "osnma": "Stato OS-NMA",
        "tesla": "TESLA / PKID",
        "coords": "Lat / Lon",
        "alt": "Altitudine",
        "gst": "GST (WN / TOW)",
        "dop": "HDOP / PDOP",
        "est_err": "Errore St. (95%)",
        "sec_map": "2. Mappa di Posizione & Errore Stimato",
        "sec_sky": "3. Skyplot Galileo & C/N0",
        "sky_note_nominal": "Distribuzione nominale (az/el non registrati)",
        "sky_note_live": "Verde = Satellite autenticato OS-NMA",
        "sec_sats": "4. Satelliti Galileo Autenticati & Prove OS-NMA",
        "col_prn": "PRN",
        "col_iode": "IODE",
        "col_mac": "Tag MAC",
        "col_ktow": "Key TOW (s)",
        "col_cn0": "C/N0 (dB-Hz)",
        "col_elaz": "El / Az",
        "yes": "VERIFICATO",
        "no": "NON VERIF.",
        "anti_delta": "Delta GST vs Server",
        "anti_drift": "Deriva Orologio Coerente",
        "footer_hash": "SHA-256 Prova:",
        "footer_url": "Verifica online su:",
        "footer_legal": "TRISAT è la fonte autorevole per la verifica CSV. Se il PDF è firmato, la firma ne protegge l'integrità.",
        "title_declared": "Registro di posizione dichiarata",
        "subtitle_declared": "Posizione dichiarata dal client · non riverificata dal server",
        "badge_declared": "DICHIARATA DAL CLIENT",
        "title_demo": "DEMO — NON È UN CERTIFICATO",
        "subtitle_demo": "Dati di esempio solo per provare la verifica",
        "badge_demo": "DEMO · DATI DI ESEMPIO",
        "draft_label": "BOZZA NON FIRMATA",
        "draft_note": "Bozza non firmata: nessun certificato di firma era configurato alla creazione di questo file.",
        "watermark_demo": "DEMO",
        "footer_demo": "Documento dimostrativo con dati di esempio inventati. Non è firmato e non certifica nulla.",
    },
    "cs": {
        "title": "Certifikát autentizované polohy",
        "subtitle": "Kryptografické ověření Galileo OS-NMA a důkazní protokol",
        "badge_auth": "OS-NMA OVĚŘENO",
        "scan_verify": "Naskenujte QR pro ověření",
        "sec_summary": "1. Souhrn ověření a PVT",
        "csv": "Kód CSV",
        "session": "Relace",
        "issued": "Vydáno (UTC)",
        "osnma": "Stav OS-NMA",
        "tesla": "TESLA / PKID",
        "coords": "Šířka / Délka",
        "alt": "Nadmořská výška",
        "gst": "GST (WN / TOW)",
        "dop": "HDOP / PDOP",
        "est_err": "Odhad. chyba (95%)",
        "sec_map": "2. Mapa polohy a odhadovaná chyba",
        "sec_sky": "3. Skyplot Galileo a C/N0",
        "sky_note_nominal": "Nominální rozložení (az/el neuloženo)",
        "sky_note_live": "Zelená = družice ověřená OS-NMA",
        "sec_sats": "4. Ověřené družice Galileo a důkazy OS-NMA",
        "col_prn": "PRN",
        "col_iode": "IODE",
        "col_mac": "Značka MAC",
        "col_ktow": "Key TOW (s)",
        "col_cn0": "C/N0 (dB-Hz)",
        "col_elaz": "El / Az",
        "yes": "OVĚŘENO",
        "no": "NEOVĚŘ.",
        "anti_delta": "Rozdíl GST vs Server",
        "anti_drift": "Konzistence chodu hodin",
        "footer_hash": "SHA-256 důkazu:",
        "footer_url": "Ověřit online na:",
        "footer_legal": "TRISAT je autoritativním zdrojem pro ověření CSV. Je-li PDF podepsáno, podpis chrání jeho integritu.",
        "title_declared": "Záznam deklarované polohy",
        "subtitle_declared": "Poloha deklarovaná klientem · server ji znovu neověřil",
        "badge_declared": "DEKLAROVÁNO KLIENTEM",
        "title_demo": "DEMO — NENÍ TO CERTIFIKÁT",
        "subtitle_demo": "Ukázková data pouze pro vyzkoušení ověření",
        "badge_demo": "DEMO · UKÁZKOVÁ DATA",
        "draft_label": "NEPODEPSANÝ KONCEPT",
        "draft_note": "Nepodepsaný koncept: při vytvoření souboru nebyl nastaven podpisový certifikát.",
        "watermark_demo": "DEMO",
        "footer_demo": "Ukázkový dokument s vymyšlenými daty. Není podepsán a nic neosvědčuje.",
    },
}


def normalize_pdf_lang(lang: str | None) -> str:
    code = (lang or "en").strip().lower()[:2]
    return code if code in SUPPORTED_PDF_LANGS else "en"


def generate_csv_code(length: int = 16) -> str:
    """Generate a high-entropy alphanumeric Secure Verification Code (CSV)."""
    alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    return "".join(secrets.choice(alphabet) for _ in range(length))


def canonical_sha256(data: dict[str, Any]) -> str:
    """Compute deterministic SHA-256 over canonical JSON."""
    encoded = json.dumps(data, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
    return hashlib.sha256(encoded).hexdigest()


# Audit F16: asking a tile server for the map would tell it where the certified position is.
# The PDF map is drawn on a plain grid unless the operator sets TRISAT_MAP_TILES=osm.
MAP_TILES_ENV = "TRISAT_MAP_TILES"


def map_tiles_enabled() -> bool:
    return os.getenv(MAP_TILES_ENV, "").strip().lower() == "osm"


def _fetch_osm_tile(zoom: int, tx: int, ty: int) -> "Image.Image | None":
    if not map_tiles_enabled():
        return None
    url = f"https://tile.openstreetmap.org/{zoom}/{tx}/{ty}.png"
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "TRISAT-Certifier/1.0 (+https://trisat.jreyes13.net)"})
        with urllib.request.urlopen(req, timeout=2.5) as resp:
            return Image.open(io.BytesIO(resp.read())).convert("RGBA")
    except Exception:
        return None


def _deg2num(lat_deg: float, lon_deg: float, zoom: int) -> tuple[float, float]:
    lat_rad = math.radians(max(-85.0, min(85.0, lat_deg)))
    n = 2.0 ** zoom
    xtile = (lon_deg + 180.0) / 360.0 * n
    ytile = (1.0 - math.asinh(math.tan(lat_rad)) / math.pi) / 2.0 * n
    return xtile, ytile


def _render_map_image(
    lat: float,
    lon: float,
    error_radius_m: float,
    width_px: int = 520,
    height_px: int = 340,
    zoom: int = 17,
) -> tuple[bytes, bool]:
    """Fetch a 3x3 OSM tile neighborhood centered on (lat, lon), draw error circle & pin, or fallback to vector grid."""
    xf, yf = _deg2num(lat, lon, zoom)
    cx_tile, cy_tile = int(math.floor(xf)), int(math.floor(yf))
    px_in_center_tile_x = (xf - cx_tile) * 256
    px_in_center_tile_y = (yf - cy_tile) * 256

    mosaic = Image.new("RGBA", (768, 768), (226, 232, 240, 255))
    fetched_any = False
    n_tiles = 2 ** zoom

    for dx in (-1, 0, 1):
        for dy in (-1, 0, 1):
            tx = (cx_tile + dx) % n_tiles
            ty = cy_tile + dy
            if ty < 0 or ty >= n_tiles:
                continue
            tile_img = _fetch_osm_tile(zoom, tx, ty)
            if tile_img is not None:
                mosaic.paste(tile_img, ((dx + 1) * 256, (dy + 1) * 256))
                fetched_any = True

    center_x = 256 + px_in_center_tile_x
    center_y = 256 + px_in_center_tile_y

    if not fetched_any:
        # Clean cartographic grid fallback
        mosaic = Image.new("RGBA", (768, 768), (241, 245, 249, 255))
        draw_bg = ImageDraw.Draw(mosaic)
        for gx in range(0, 768, 32):
            draw_bg.line([(gx, 0), (gx, 768)], fill=(203, 213, 225, 255), width=1)
        for gy in range(0, 768, 32):
            draw_bg.line([(0, gy), (768, gy)], fill=(203, 213, 225, 255), width=1)

    left = int(round(center_x - width_px / 2))
    top = int(round(center_y - height_px / 2))
    cropped = mosaic.crop((left, top, left + width_px, top + height_px)).convert("RGBA")

    overlay = Image.new("RGBA", cropped.size, (0, 0, 0, 0))
    draw = ImageDraw.Draw(overlay)

    # Meters per pixel at this latitude and zoom
    meters_per_px = 156543.03392 * math.cos(math.radians(lat)) / (2 ** zoom)
    radius_px = max(10, min(int(round(error_radius_m / max(0.05, meters_per_px))), 120))
    mx, my = width_px // 2, height_px // 2

    # Translucent error circle
    draw.ellipse(
        [mx - radius_px, my - radius_px, mx + radius_px, my + radius_px],
        fill=(14, 165, 233, 55),
        outline=(2, 132, 199, 220),
        width=3,
    )
    # Crosshair + center marker
    draw.line([(mx - 12, my), (mx + 12, my)], fill=(15, 23, 42, 230), width=2)
    draw.line([(mx, my - 12), (mx, my + 12)], fill=(15, 23, 42, 230), width=2)
    draw.ellipse([mx - 6, my - 6, mx + 6, my + 6], fill=(16, 185, 129, 255), outline=(255, 255, 255, 255), width=2)

    # Scale bar (bottom left)
    scale_m = 50 if meters_per_px * 80 >= 40 else 20
    scale_px = max(24, int(round(scale_m / max(0.05, meters_per_px))))
    draw.rectangle([12, height_px - 32, 24 + scale_px + 42, height_px - 10], fill=(15, 23, 42, 185))
    draw.line([(18, height_px - 18), (18 + scale_px, height_px - 18)], fill=(255, 255, 255, 255), width=3)
    draw.text((22 + scale_px, height_px - 26), f"{scale_m} m", fill=(255, 255, 255, 255))

    # Error badge (top left)
    badge_txt = f"±{error_radius_m:.1f} m (est.)"
    draw.rectangle([10, 10, 125, 30], fill=(15, 23, 42, 195))
    draw.text((16, 14), badge_txt, fill=(56, 189, 248, 255))

    if fetched_any:
        draw.rectangle([width_px - 120, height_px - 22, width_px - 6, height_px - 6], fill=(255, 255, 255, 200))
        draw.text((width_px - 114, height_px - 20), "© OpenStreetMap" if map_tiles_enabled() else "Plain grid", fill=(30, 41, 59, 255))

    combined = Image.alpha_composite(cropped, overlay).convert("RGB")
    out = io.BytesIO()
    combined.save(out, format="PNG")
    return out.getvalue(), fetched_any


def _draw_skyplot(
    c: canvas.Canvas,
    cx: float,
    cy: float,
    radius: float,
    satellites: list[dict[str, Any]],
    note_nominal: str,
    note_live: str,
) -> None:
    """Draw a polar Galileo constellation skyplot."""
    c.saveState()
    c.setStrokeColor(colors.HexColor("#CBD5E1"))
    c.setFillColor(colors.HexColor("#F8FAFC"))
    c.circle(cx, cy, radius, stroke=1, fill=1)
    c.circle(cx, cy, radius * (2.0 / 3.0), stroke=1, fill=0)
    c.circle(cx, cy, radius * (1.0 / 3.0), stroke=1, fill=0)
    c.line(cx - radius, cy, cx + radius, cy)
    c.line(cx, cy - radius, cx, cy + radius)

    c.setFont(FONT_BOLD, 7)
    c.setFillColor(colors.HexColor("#64748B"))
    c.drawCentredString(cx, cy + radius + 4, "N")
    c.drawCentredString(cx, cy - radius - 9, "S")
    c.drawString(cx + radius + 4, cy - 2, "E")
    c.drawRightString(cx - radius - 4, cy - 2, "W")

    has_real_elaz = any(sv.get("elevation_deg") is not None and sv.get("azimuth_deg") is not None for sv in satellites)
    n = max(1, len(satellites))
    for idx, sv in enumerate(satellites[:12]):
        if sv.get("elevation_deg") is not None and sv.get("azimuth_deg") is not None:
            el = max(0.0, min(90.0, float(sv["elevation_deg"])))
            az = math.radians(float(sv["azimuth_deg"]))
        else:
            # Deterministic nominal ring placement when only PRN is logged
            el = 38.0 + (idx % 3) * 14.0
            az = math.radians((idx * (360.0 / n)) + 25.0)
        r = radius * (1.0 - el / 90.0)
        sx = cx + r * math.sin(az)
        sy = cy + r * math.cos(az)
        is_auth = bool(sv.get("mac_verified"))
        c.setFillColor(colors.HexColor("#10B981") if is_auth else colors.HexColor("#94A3B8"))
        c.setStrokeColor(colors.white)
        c.circle(sx, sy, 6.5, stroke=1, fill=1)
        c.setFillColor(colors.HexColor("#0F172A"))
        c.setFont(FONT_BOLD, 6.5)
        c.drawCentredString(sx, sy + 8.5, str(sv.get("prn", "")))

    c.setFont(FONT_REG, 6.5)
    c.setFillColor(colors.HexColor("#64748B"))
    c.drawCentredString(cx, cy - radius - 19, note_live if has_real_elaz else note_nominal)
    c.restoreState()


def _draw_cn0_bars(c: canvas.Canvas, x: float, y: float, width: float, height: float, satellites: list[dict[str, Any]]) -> None:
    """Draw a compact C/N0 bar strip for up to 8 satellites."""
    sats = [s for s in satellites if s.get("cn0_dbhz") is not None][:8]
    if not sats:
        return
    c.saveState()
    bar_w = min(20.0, (width - 12) / len(sats) - 4)
    step = (width - 12) / len(sats)
    for i, sv in enumerate(sats):
        cn0 = max(0.0, min(55.0, float(sv["cn0_dbhz"])))
        bh = (cn0 / 55.0) * (height - 16)
        bx = x + 6 + i * step
        c.setFillColor(colors.HexColor("#10B981") if sv.get("mac_verified") else colors.HexColor("#64748B"))
        c.rect(bx, y + 10, bar_w, bh, fill=1, stroke=0)
        c.setFillColor(colors.HexColor("#0F172A"))
        c.setFont(FONT_REG, 6)
        c.drawCentredString(bx + bar_w / 2, y + 2, str(sv.get("prn", "")))
        c.drawCentredString(bx + bar_w / 2, y + 12 + bh, f"{cn0:.0f}")
    c.restoreState()


# Left, bottom, right and top of the signature frame, in points. The shape is that of the stamp image (372x136).
SIGNATURE_BOX = (411, 28, 561, 83)


def _draw_signature_frame(c: canvas.Canvas) -> None:
    x0, y0, x1, y1 = SIGNATURE_BOX
    c.roundRect(x0, y0, x1 - x0, y1 - y0, 4, fill=1, stroke=1)


def _draw_draft_label(c: canvas.Canvas, tr: dict[str, str]) -> None:
    """Audit F03: written in the empty signature frame, so a file without a signature says so itself."""
    x0, y0, x1, y1 = SIGNATURE_BOX
    middle = (x0 + x1) / 2
    c.setFillColor(colors.HexColor("#B45309"))
    c.setFont(FONT_BOLD, 10)
    c.drawCentredString(middle, y1 - 16, tr["draft_label"])
    c.setFont(FONT_REG, 6)
    for i, line in enumerate(simpleSplit(tr["draft_note"], FONT_REG, 6, x1 - x0 - 12)):
        c.drawCentredString(middle, y1 - 27 - 7.6 * i, line)


def build_certificate_pdf(
    evidence: dict[str, Any],
    csv_code: str,
    verify_url: str,
    evidence_sha256: str,
    lang: str = "en",
    draft: bool = False,
) -> bytes:
    """Render a full-page A4 certificate PDF with TRISAT logo, map, skyplot, QR (CSV), and OS-NMA evidence."""
    tr = PDF_I18N[normalize_pdf_lang(lang)]

    qr = qrcode.QRCode(version=None, error_correction=qrcode.constants.ERROR_CORRECT_M, box_size=8, border=2)
    qr.add_data(verify_url)
    qr.make(fit=True)
    qr_img = qr.make_image(fill_color="#0B132B", back_color="white")
    qr_buf = io.BytesIO()
    qr_img.save(qr_buf, format="PNG")
    qr_buf.seek(0)

    pvt = evidence.get("pvt", {})
    osnma = evidence.get("osnma", {})
    anti = evidence.get("anti_spoofing", {})
    sats = osnma.get("satellites", [])
    issued_at = evidence.get("issued_at_utc") or datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")

    lat = float(pvt.get("latitude", 0.0))
    lon = float(pvt.get("longitude", 0.0))
    hdop = pvt.get("hdop")
    est_error_m = float(pvt.get("horizontal_error_m") or max(2.5, (float(hdop) if hdop else 1.5) * 2.5))

    rows_to_show = sats[:9]
    table_h = 68.0 + max(1, len(rows_to_show)) * 15.0
    table_bottom = 110.0
    table_top = table_bottom + table_h

    vis_bottom = table_top + 10.0
    vis_top = 592.0
    vis_h = vis_top - vis_bottom

    map_box_w = 252.0
    map_box_h = max(160.0, vis_h - 34.0)
    map_px_h = int(round(520.0 * (map_box_h / map_box_w)))
    map_png, _ = _render_map_image(lat, lon, est_error_m, width_px=520, height_px=map_px_h)

    pdf_buf = io.BytesIO()
    c = canvas.Canvas(pdf_buf, pagesize=A4)
    width, height = A4  # 595.27 x 841.89

    # 1. Header banner (y = 752..842)
    c.setFillColor(colors.HexColor("#0B132B"))
    c.rect(0, height - 90, width, 90, fill=1, stroke=0)

    if LOGO_PATH.exists():
        c.drawImage(
            ImageReader(str(LOGO_PATH)),
            34,
            height - 62,
            width=112,
            height=35,
            preserveAspectRatio=True,
            mask="auto",
        )

    text_x = 158
    # A single position is always declared by the client: the server never received the
    # measurements. A demo carries invented data and must never read as a certificate.
    is_demo = bool(evidence.get("demo"))
    mode = "demo" if is_demo else "declared"
    c.setFillColor(colors.white)
    c.setFont(FONT_BOLD, 15.5)
    c.drawString(text_x, height - 38, tr[f"title_{mode}"])
    c.setFont(FONT_REG, 9)
    c.setFillColor(colors.HexColor("#94A3B8"))
    c.drawString(text_x, height - 54, tr[f"subtitle_{mode}"])

    # Status pill in header
    c.setFillColor(colors.HexColor("#F59E0B" if is_demo else "#94A3B8"))
    c.roundRect(text_x, height - 76, 138, 16, 4, fill=1, stroke=0)
    c.setFillColor(colors.HexColor("#0F172A"))
    c.setFont(FONT_BOLD, 7.5)
    c.drawCentredString(text_x + 69, height - 71, tr[f"badge_{mode}"])

    c.setFillColor(colors.HexColor("#38BDF8"))
    c.setFont(FONT_BOLD, 9)
    c.drawString(text_x + 148, height - 71, f"CSV: {csv_code}")

    # 2. Top row: Summary + PVT card (left) & QR card (right) (y = 602..740)
    c.setFillColor(colors.HexColor("#F8FAFC"))
    c.setStrokeColor(colors.HexColor("#CBD5E1"))
    c.roundRect(34, 602, 382, 138, 6, fill=1, stroke=1)
    c.roundRect(426, 602, 135, 138, 6, fill=1, stroke=1)

    # QR Code inside right card
    qr_size = 98
    c.drawImage(ImageReader(qr_buf), 444.5, 634, width=qr_size, height=qr_size)
    c.linkURL(verify_url, (444.5, 634, 444.5 + qr_size, 634 + qr_size))
    c.setFillColor(colors.HexColor("#0F172A"))
    c.setFont(FONT_BOLD, 7.5)
    c.drawCentredString(493.5, 622, f"CSV: {csv_code}")
    c.setFont(FONT_REG, 6.5)
    c.setFillColor(colors.HexColor("#64748B"))
    c.drawCentredString(493.5, 611, tr["scan_verify"])

    # Summary + PVT inside left card
    c.setFillColor(colors.HexColor("#0F172A"))
    c.setFont(FONT_BOLD, 10.5)
    c.drawString(46, 722, tr["sec_summary"])

    left_rows = [
        (tr["session"], str(evidence.get("session_id", "-"))[:26]),
        (tr["issued"], issued_at),
        (tr["osnma"], f"{osnma.get('status', '-')} ({osnma.get('authenticated_sv_count', 0)} SVs)"),
        (tr["tesla"], f"Valid={osnma.get('tesla_root_verified', False)} | PKID {osnma.get('public_key_id', '-')}"),
        (tr["coords"], f"{lat:.6f}, {lon:.6f}"),
        (tr["alt"], f"{pvt.get('altitude_m', '-')} m"),
        (tr["gst"], f"WN {pvt.get('gst_wn', '-')} / {pvt.get('gst_tow', '-')} s"),
        (tr["dop"], f"{pvt.get('hdop', '-')} / {pvt.get('pdop', '-')}  ({tr['est_err']}: ±{est_error_m:.1f} m)"),
    ]
    ry = 706
    for lbl, val in left_rows:
        c.setFont(FONT_BOLD, 7.8)
        c.setFillColor(colors.HexColor("#475569"))
        c.drawString(46, ry, f"{lbl}:")
        c.setFont(FONT_REG, 7.8)
        c.setFillColor(colors.HexColor("#0F172A"))
        c.drawString(148, ry, val)
        ry -= 13.5

    # 3. Middle visual row: Expanded Map (left) + Expanded Skyplot & C/N0 (right)
    c.setFillColor(colors.white)
    c.setStrokeColor(colors.HexColor("#CBD5E1"))
    c.roundRect(34, vis_bottom, 272, vis_h, 6, fill=1, stroke=1)
    c.roundRect(316, vis_bottom, 245, vis_h, 6, fill=1, stroke=1)

    c.setFillColor(colors.HexColor("#0F172A"))
    c.setFont(FONT_BOLD, 10)
    c.drawString(46, vis_top - 16, tr["sec_map"])
    c.drawImage(ImageReader(io.BytesIO(map_png)), 44, vis_bottom + 10, width=map_box_w, height=map_box_h)

    c.setFillColor(colors.HexColor("#0F172A"))
    c.setFont(FONT_BOLD, 10)
    c.drawString(328, vis_top - 16, tr["sec_sky"])
    has_cn0 = any(s.get("cn0_dbhz") is not None for s in sats)
    if has_cn0:
        sky_area_bottom = vis_bottom + 54.0
        sky_area_top = vis_top - 24.0
        sky_r = min(80.0, (sky_area_top - sky_area_bottom - 26.0) / 2.0)
        sky_cy = (sky_area_bottom + sky_area_top + 10.0) / 2.0
    else:
        sky_area_bottom = vis_bottom + 18.0
        sky_area_top = vis_top - 24.0
        sky_r = min(86.0, (sky_area_top - sky_area_bottom - 24.0) / 2.0)
        sky_cy = (sky_area_bottom + sky_area_top + 8.0) / 2.0
    _draw_skyplot(c, 438.5, sky_cy, sky_r, sats, tr["sky_note_nominal"], tr["sky_note_live"])
    if has_cn0:
        _draw_cn0_bars(c, 324, vis_bottom + 6, 229, 44, sats)

    # 4. Compact Satellites & OS-NMA Evidence table (dynamic height)
    c.setFillColor(colors.white)
    c.setStrokeColor(colors.HexColor("#CBD5E1"))
    c.roundRect(34, table_bottom, 527, table_h, 6, fill=1, stroke=1)

    c.setFillColor(colors.HexColor("#0F172A"))
    c.setFont(FONT_BOLD, 10)
    c.drawString(46, table_top - 16, tr["sec_sats"])

    ty = table_top - 36
    c.setFillColor(colors.HexColor("#E2E8F0"))
    c.rect(44, ty - 4, 507, 15, fill=1, stroke=0)
    c.setFillColor(colors.HexColor("#0F172A"))
    c.setFont(FONT_BOLD, 7.8)
    c.drawString(52, ty, tr["col_prn"])
    c.drawString(110, ty, tr["col_iode"])
    c.drawString(175, ty, tr["col_mac"])
    c.drawString(275, ty, tr["col_ktow"])
    c.drawString(365, ty, tr["col_cn0"])
    c.drawString(455, ty, tr["col_elaz"])
    ty -= 16

    c.setFont(FONT_REG, 7.8)
    for sv in rows_to_show:
        c.setFillColor(colors.HexColor("#0F172A"))
        c.drawString(52, ty, str(sv.get("prn", "-")))
        c.drawString(110, ty, str(sv.get("inav_iode", "-")))
        c.setFillColor(colors.HexColor("#059669") if sv.get("mac_verified") else colors.HexColor("#DC2626"))
        c.setFont(FONT_BOLD, 7.8)
        c.drawString(175, ty, tr["yes"] if sv.get("mac_verified") else tr["no"])
        c.setFont(FONT_REG, 7.8)
        c.setFillColor(colors.HexColor("#0F172A"))
        c.drawString(275, ty, str(sv.get("key_tow", "-")))
        c.drawString(365, ty, str(sv.get("cn0_dbhz", "-")))
        el = sv.get("elevation_deg")
        az = sv.get("azimuth_deg")
        c.drawString(455, ty, f"{el:.0f}° / {az:.0f}°" if el is not None and az is not None else "-")
        ty -= 15.0

    # Anti-spoofing strip at bottom of table box
    c.setStrokeColor(colors.HexColor("#E2E8F0"))
    c.line(44, table_bottom + 20, 551, table_bottom + 20)
    c.setFont(FONT_BOLD, 7.5)
    c.setFillColor(colors.HexColor("#475569"))
    c.drawString(48, table_bottom + 7, f"{tr['anti_delta']}: {anti.get('server_vs_gst_delta_ms', '-')} ms")
    c.drawString(260, table_bottom + 7, f"{tr['anti_drift']}: {anti.get('clock_drift_consistent', True)}")

    # 5. Cryptographic footer (left x=34..362; right x=375..561 reserved for the visible signature)
    c.setStrokeColor(colors.HexColor("#CBD5E1"))
    c.line(34, 102, width - 34, 102)
    c.setFont(FONT_BOLD, 8)
    c.setFillColor(colors.HexColor("#0F172A"))
    c.drawString(34, 88, tr["footer_hash"])
    c.setFont(FONT_MONO, 7.0)
    c.drawString(34, 77, evidence_sha256)
    c.setFont(FONT_REG, 7.2)
    c.setFillColor(colors.HexColor("#475569"))
    c.drawString(34, 63, tr["footer_url"])
    c.setFont(FONT_MONO, 6.8)
    c.drawString(34, 53, verify_url.split("#")[0][:62])
    c.setFont(FONT_REG, 6.6)
    ly = 40
    for line in textwrap.wrap(tr["footer_demo" if is_demo else "footer_legal"], width=68)[:2]:
        c.drawString(34, ly, line)
        ly -= 9

    # Reserved frame on bottom-right for the visible signature
    c.setFillColor(colors.HexColor("#F8FAFC"))
    c.setStrokeColor(colors.HexColor("#94A3B8"))
    _draw_signature_frame(c)
    if draft:
        _draw_draft_label(c, tr)

    if is_demo:
        c.saveState()
        c.setFillColor(colors.Color(0.96, 0.62, 0.04, alpha=0.22))
        c.setFont(FONT_BOLD, 120)
        c.translate(width / 2, height / 2)
        c.rotate(35)
        c.drawCentredString(0, -40, tr["watermark_demo"])
        c.restoreState()

    c.showPage()
    c.save()
    return pdf_buf.getvalue()


def _redundancy_text(evidence: dict, tr: dict[str, str] = TRAJECTORY_I18N["en"]) -> str:
    """How many green fixes had satellites to spare for the residual test: none with four, a weak test with five (F05)."""
    total = evidence.get("auth_fix_count")
    unchecked = evidence.get("auth_fix_unchecked_count")
    if total is None or unchecked is None:
        return tr["not_recorded"]
    limited = evidence.get("auth_fix_limited_check_count")
    if limited is None:
        return tr["red_basic"].format(checked=total - unchecked, total=total, four=unchecked)
    return tr["red_full"].format(checked=total - unchecked - limited, total=total, five=limited, four=unchecked)


def _tag_age_text(evidence: dict, tr: dict[str, str] = TRAJECTORY_I18N["en"]) -> str:
    """Fixes the apps showed green from an ephemeris authenticated earlier, which the certificate keeps amber (F07)."""
    earlier = evidence.get("auth_earlier_count")
    if earlier is None:
        return tr["not_recorded"]
    unauth = int(evidence.get("unauthenticated_count", 0))
    text = tr["age"].format(window=int(evidence.get("auth_window_s", 300)), n=earlier,
                            oldest=_fmt_duration(evidence.get("auth_earlier_max_age_s", 0)))
    return text + (tr["age_unauth"].format(n=unauth) if unauth else "")


def _cno_floor_text(evidence: dict, tr: dict[str, str] = TRAJECTORY_I18N["en"]) -> str:
    """C/N0 floor the app applied and the fixes that used weak signals, from the log itself (audit F11)."""
    if "cno_floors_dbhz" not in evidence:
        return tr["not_recorded"]
    strong = int(evidence.get("strong_cno_dbhz", 35))
    floors = evidence.get("cno_floors_dbhz") or []
    parts = [tr["floor_v"].format(floor=("/".join(str(f) for f in floors) + " dB-Hz") if floors else tr["floor_unknown"])]
    if evidence.get("cno_floor_per_fix_count"):
        parts.append(tr["floor_weak"].format(n=evidence.get("weak_signal_fix_count", 0), strong=strong))
    if evidence.get("cno_floor_from_settings_count"):
        parts.append(tr["floor_old"].format(n=evidence["cno_floor_from_settings_count"])
                     + (tr["floor_old_amber"].format(strong=strong) if floors and min(floors) < strong else ""))
    return "; ".join(parts)


def _fmt_duration(seconds: float) -> str:
    s = max(0, int(round(seconds)))
    m, sec = divmod(s, 60)
    h, m = divmod(m, 60)
    if h > 0:
        return f"{h}h {m:02d}m {sec:02d}s"
    return f"{m}m {sec:02d}s"


def _map_font(size: int) -> "ImageFont.FreeTypeFont | ImageFont.ImageFont":
    for path in ("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", "/System/Library/Fonts/Supplemental/Arial Bold.ttf"):
        if Path(path).exists():
            return ImageFont.truetype(path, size)
    return ImageFont.load_default(size)


def _round_scale_m(limit_m: float) -> int:
    """The largest of 1, 2, 5, 10, 20, 50... metres that is not above the limit."""
    best = 1
    for exponent in range(8):
        for digit in (1, 2, 5):
            if digit * 10 ** exponent <= limit_m:
                best = digit * 10 ** exponent
    return best


def _render_trajectory_map_image(
    fixes: list[dict[str, Any]],
    receiver_track: list[dict[str, Any]],
    width_px: int = 560,
    height_px: int = 430,
    grid_label: str = TRAJECTORY_I18N["en"]["grid"],
) -> bytes:
    """Render an OSM map (or grid fallback) with coloured trajectory segments, breaking at >15 s gaps."""
    all_pts = [(f["lat"], f["lon"]) for f in fixes] + [(g["lat"], g["lon"]) for g in receiver_track]
    lats = [p[0] for p in all_pts]
    lons = [p[1] for p in all_pts]
    min_lat, max_lat = min(lats), max(lats)
    min_lon, max_lon = min(lons), max(lons)
    c_lat = (min_lat + max_lat) / 2.0
    c_lon = (min_lon + max_lon) / 2.0

    # The closest zoom level where the whole track fits with ~20% margin, however long it is
    chosen_zoom = 2
    for z in range(17, 1, -1):
        x1, y1 = _deg2num(max_lat, min_lon, z)
        x2, y2 = _deg2num(min_lat, max_lon, z)
        span_x = abs(x2 - x1) * 256.0
        span_y = abs(y2 - y1) * 256.0
        if span_x <= width_px * 0.78 and span_y <= height_px * 0.78:
            chosen_zoom = z
            break

    cx_f, cy_f = _deg2num(c_lat, c_lon, chosen_zoom)
    cx_px_world = cx_f * 256.0
    cy_px_world = cy_f * 256.0
    top_left_x = cx_px_world - width_px / 2.0
    top_left_y = cy_px_world - height_px / 2.0

    tx_min = int(math.floor(top_left_x / 256.0))
    tx_max = int(math.floor((top_left_x + width_px) / 256.0))
    ty_min = int(math.floor(top_left_y / 256.0))
    ty_max = int(math.floor((top_left_y + height_px) / 256.0))

    canvas_img = Image.new("RGBA", (width_px, height_px), (241, 245, 249, 255))
    fetched_any = False
    n_tiles = 2 ** chosen_zoom
    for tx in range(tx_min, tx_max + 1):
        for ty in range(ty_min, ty_max + 1):
            if ty < 0 or ty >= n_tiles:
                continue
            tile = _fetch_osm_tile(chosen_zoom, tx % n_tiles, ty)
            if tile is not None:
                ox = int(round(tx * 256.0 - top_left_x))
                oy = int(round(ty * 256.0 - top_left_y))
                canvas_img.paste(tile, (ox, oy))
                fetched_any = True

    if not fetched_any:
        bg_draw = ImageDraw.Draw(canvas_img)
        for gx in range(0, width_px, 32):
            bg_draw.line([(gx, 0), (gx, height_px)], fill=(203, 213, 225, 255), width=1)
        for gy in range(0, height_px, 32):
            bg_draw.line([(0, gy), (width_px, gy)], fill=(203, 213, 225, 255), width=1)

    overlay = Image.new("RGBA", (width_px, height_px), (0, 0, 0, 0))
    draw = ImageDraw.Draw(overlay)

    def to_px(lat_v: float, lon_v: float) -> tuple[int, int]:
        xf, yf = _deg2num(lat_v, lon_v, chosen_zoom)
        return int(round(xf * 256.0 - top_left_x)), int(round(yf * 256.0 - top_left_y))

    # 1. Blue receiver GGA track (not authenticated), break at gaps > 15 s
    for i in range(1, len(receiver_track)):
        p0, p1 = receiver_track[i - 1], receiver_track[i]
        pt0, pt1 = to_px(p0["lat"], p0["lon"]), to_px(p1["lat"], p1["lon"])
        if p1["utc_s"] - p0["utc_s"] <= 15.0:
            draw.line([pt0, pt1], fill=(59, 130, 246, 210), width=3)

    # 2. OSNMA PVT track coloured per PositionTrust.kt, break at gaps > 15 s
    cls_rgb = {
        "authenticated": (16, 185, 129, 255),
        "approximate": (245, 158, 11, 255),
        "weak-geometry": (245, 158, 11, 255),
        "ambiguous": (245, 158, 11, 255),
        "auth-earlier": (245, 158, 11, 255),
        "unauthenticated": (239, 68, 68, 255),
        "inconsistent": (239, 68, 68, 255),
    }
    for i in range(len(fixes)):
        f1 = fixes[i]
        pt1 = to_px(f1["lat"], f1["lon"])
        col = cls_rgb.get(f1["cls"], (100, 116, 139, 255))
        if i > 0:
            f0 = fixes[i - 1]
            pt0 = to_px(f0["lat"], f0["lon"])
            if f1["utc_s"] - f0["utc_s"] <= 15.0:
                draw.line([pt0, pt1], fill=col, width=4)
            else:
                # Visual gap indicator (short dashed ticks)
                dx, dy = pt1[0] - pt0[0], pt1[1] - pt0[1]
                steps = max(4, int(math.hypot(dx, dy) / 10))
                for s in range(0, steps, 2):
                    a = (int(pt0[0] + dx * s / steps), int(pt0[1] + dy * s / steps))
                    b = (int(pt0[0] + dx * min(s + 1, steps) / steps), int(pt0[1] + dy * min(s + 1, steps) / steps))
                    draw.line([a, b], fill=(51, 65, 85, 255), width=3)
        draw.ellipse([pt1[0] - 2, pt1[1] - 2, pt1[0] + 2, pt1[1] + 2], fill=col)

    # Start (A) and end (B) markers, in dark blue: the class colours are only for the fixes
    if fixes:
        first, last = to_px(fixes[0]["lat"], fixes[0]["lon"]), to_px(fixes[-1]["lat"], fixes[-1]["lon"])
        apart = math.hypot(last[0] - first[0], last[1] - first[1]) > 16
        # In one place, a single marker with both letters: B would hide A
        for (px, py), letter in ((first, "A"), (last, "B")) if apart else ((last, "AB"),):
            draw.ellipse([px - 11, py - 11, px + 11, py + 11], fill=(15, 23, 42, 255), outline=(255, 255, 255, 255), width=2)
            draw.text((px, py), letter, fill=(255, 255, 255, 255), font=_map_font(14 if apart else 11), anchor="mm")

    # Scale bar: the longest round distance that takes up to a quarter of the map
    meters_per_px = 156543.03392 * math.cos(math.radians(c_lat)) / (2 ** chosen_zoom)
    scale_m = _round_scale_m(meters_per_px * width_px / 4)
    scale_px = int(round(scale_m / meters_per_px))
    label = f"{scale_m // 1000} km" if scale_m >= 1000 else f"{scale_m} m"
    font = _map_font(14)
    box_w = int(max(scale_px, draw.textlength(label, font=font))) + 20
    draw.rectangle([10, height_px - 46, 10 + box_w, height_px - 10], fill=(255, 255, 255, 225))
    draw.line([(20, height_px - 18), (20 + scale_px, height_px - 18)], fill=(15, 23, 42, 255), width=4)
    draw.text((20, height_px - 43), label, fill=(15, 23, 42, 255), font=font)

    # Attribution
    note = "© OpenStreetMap contributors" if fetched_any else grid_label
    font = _map_font(12)
    note_w = int(draw.textlength(note, font=font))
    draw.rectangle([width_px - note_w - 12, height_px - 20, width_px, height_px], fill=(255, 255, 255, 225))
    draw.text((width_px - note_w - 6, height_px - 18), note, fill=(30, 41, 59, 255), font=font)

    combined = Image.alpha_composite(canvas_img, overlay).convert("RGB")
    out = io.BytesIO()
    combined.save(out, format="PNG")
    return out.getvalue()


def _draw_trajectory_skyplot(
    c: canvas.Canvas,
    cx: float,
    cy: float,
    radius: float,
    sky_tracks: dict[str, list[dict[str, float]]],
    auth_svs_used: list[str],
) -> None:
    """Draw polar Galileo skyplot with broadcast-ephemeris tracks; green = used in authenticated fixes."""
    c.saveState()
    c.setStrokeColor(colors.HexColor("#CBD5E1"))
    c.setFillColor(colors.HexColor("#F8FAFC"))
    c.circle(cx, cy, radius, stroke=1, fill=1)
    c.circle(cx, cy, radius * (2.0 / 3.0), stroke=1, fill=0)
    c.circle(cx, cy, radius * (1.0 / 3.0), stroke=1, fill=0)
    c.line(cx - radius, cy, cx + radius, cy)
    c.line(cx, cy - radius, cx, cy + radius)

    c.setFont(FONT_BOLD, 7)
    c.setFillColor(colors.HexColor("#64748B"))
    c.drawCentredString(cx, cy + radius + 4, "N")
    c.drawCentredString(cx, cy - radius - 9, "S")
    c.drawString(cx + radius + 4, cy - 2, "E")
    c.drawRightString(cx - radius - 4, cy - 2, "W")

    used_set = set(auth_svs_used)
    for prn, pts in sorted(sky_tracks.items()):
        if not pts:
            continue
        is_used = prn in used_set
        col = colors.HexColor("#10B981") if is_used else colors.HexColor("#94A3B8")
        c.setStrokeColor(col)
        c.setLineWidth(1.6 if is_used else 1.0)
        p = c.beginPath()
        last_xy = None
        for idx, pt in enumerate(pts):
            el = max(0.0, min(90.0, float(pt["el"])))
            az = math.radians(float(pt["az"]))
            r = radius * (1.0 - el / 90.0)
            sx = cx + r * math.sin(az)
            sy = cy + r * math.cos(az)
            if idx == 0:
                p.moveTo(sx, sy)
            else:
                p.lineTo(sx, sy)
            last_xy = (sx, sy)
        c.drawPath(p, stroke=1, fill=0)
        if last_xy is not None:
            c.setFillColor(col)
            c.setStrokeColor(colors.white)
            c.circle(last_xy[0], last_xy[1], 4.2 if is_used else 3.0, stroke=1, fill=1)
            c.setFillColor(colors.HexColor("#0F172A") if is_used else colors.HexColor("#64748B"))
            c.setFont(FONT_BOLD if is_used else FONT_REG, 6.2)
            c.drawCentredString(last_xy[0], last_xy[1] + 6.0, prn)
    c.restoreState()


MAX_CNO_BARS = 14


def _draw_cno_bars(
    c: canvas.Canvas,
    x: float,
    y: float,
    w: float,
    h: float,
    evidence: dict[str, Any],
    tr: dict[str, str],
) -> None:
    """E1 C/N0 per satellite: a bar up to the median and a line from the lowest to the highest value of the session."""
    stats = evidence.get("sv_cno_dbhz") or {}
    c.saveState()
    c.setFillColor(colors.HexColor("#334155"))
    if not stats:
        c.setFont(FONT_REG, 6.5)
        c.drawCentredString(x + w / 2, y + h / 2, tr["cn0_none"])
        c.restoreState()
        return
    used = set(evidence.get("authenticated_svs_used", []))
    # Satellites used in authenticated fixes first, so that they are never the ones left out
    chosen = sorted(stats, key=lambda prn: (prn not in used, -stats[prn]["median"]))[:MAX_CNO_BARS]
    title = tr["cn0_title"]
    if len(chosen) < len(stats):
        title += " · " + tr["cn0_more"].format(shown=len(chosen), total=len(stats))
    _draw_fitted(c, x, y + h - 6, title, FONT_BOLD, 6.5, w)
    base, top = y + 9, y + h - 21
    slot = w / max(8, len(chosen))
    for i, prn in enumerate(chosen):
        s = stats[prn]
        cx = x + slot * (i + 0.5)

        def at(value: float) -> float:
            return base + (top - base) * max(0.0, min(1.0, value / 55.0))

        bar_w = min(12.0, slot * 0.62)
        c.setFillColor(colors.HexColor("#10B981" if prn in used else "#94A3B8"))
        c.rect(cx - bar_w / 2, base, bar_w, at(s["median"]) - base, fill=1, stroke=0)
        c.setStrokeColor(colors.HexColor("#0F172A"))
        c.setLineWidth(0.7)
        c.line(cx, at(s["min"]), cx, at(s["max"]))
        c.setFillColor(colors.HexColor("#0F172A"))
        c.setFont(FONT_BOLD, 6.2)
        c.drawCentredString(cx, at(s["max"]) + 2.5, f"{s['median']:.0f}")
        c.setFont(FONT_REG, 5.8)
        c.drawCentredString(cx, y + 1.5, prn)
    c.restoreState()


def _draw_fitted(c: canvas.Canvas, x: float, y: float, text: str, font: str, size: float, max_w: float) -> None:
    """One line of text, in smaller type when it would not fit: translations differ in length."""
    size = min(size, size * max_w / max(1.0, pdfmetrics.stringWidth(text, font, size)))
    c.setFont(font, size)
    c.drawString(x, y, text)


def _draw_timeline_bar(
    c: canvas.Canvas,
    x: float,
    y: float,
    w: float,
    evidence: dict[str, Any],
    tr: dict[str, str] = TRAJECTORY_I18N["en"],
) -> None:
    """Draw 2-row timeline bar: Position classes (top) and OSNMA status (bottom)."""
    start_s = float(evidence.get("start_s", 0.0))
    end_s = float(evidence.get("end_s", 1.0))
    span = max(1.0, end_s - start_s)

    c.saveState()
    # Row 1: Position (y+14, h=9)
    c.setFont(FONT_BOLD, 6.5)
    c.setFillColor(colors.HexColor("#475569"))
    _draw_fitted(c, x, y + 16, tr["row_pos"], FONT_BOLD, 6.5, 32)
    bar_x = x + 36
    bar_w = w - 36
    c.setFillColor(colors.HexColor("#E2E8F0"))
    c.rect(bar_x, y + 14, bar_w, 9, fill=1, stroke=0)

    cls_hex = {
        "authenticated": "#10B981",
        "approximate": "#F59E0B",
        "weak-geometry": "#F59E0B",
        "ambiguous": "#F59E0B",
        "auth-earlier": "#F59E0B",
        "unauthenticated": "#EF4444",
        "inconsistent": "#EF4444",
    }
    fixes = evidence.get("fixes", [])
    for idx, f in enumerate(fixes):
        t0 = float(f["utc_s"])
        t1 = float(fixes[idx + 1]["utc_s"]) if idx + 1 < len(fixes) else t0 + 1.0
        t1 = min(t1, t0 + 15.0)
        rx = bar_x + ((t0 - start_s) / span) * bar_w
        rw = max(1.0, ((t1 - t0) / span) * bar_w)
        c.setFillColor(colors.HexColor(cls_hex.get(f["cls"], "#94A3B8")))
        c.rect(rx, y + 14, rw, 9, fill=1, stroke=0)

    # Row 2: OSNMA status (y+2, h=9)
    c.setFillColor(colors.HexColor("#475569"))
    _draw_fitted(c, x, y + 4, tr["row_osnma"], FONT_BOLD, 6.5, 32)
    c.setFillColor(colors.HexColor("#E2E8F0"))
    c.rect(bar_x, y + 2, bar_w, 9, fill=1, stroke=0)
    trans = evidence.get("osnma_transitions", [])
    tier_hex = {0: "#CBD5E1", 1: "#38BDF8", 2: "#10B981"}
    for idx, step in enumerate(trans):
        t0 = float(step["utc_s"])
        t1 = float(trans[idx + 1]["utc_s"]) if idx + 1 < len(trans) else end_s
        rx = bar_x + ((t0 - start_s) / span) * bar_w
        rw = max(1.0, ((t1 - t0) / span) * bar_w)
        c.setFillColor(colors.HexColor(tier_hex.get(int(step["tier"]), "#CBD5E1")))
        c.rect(rx, y + 2, rw, 9, fill=1, stroke=0)
    c.restoreState()


def build_trajectory_pdf(
    evidence: dict[str, Any],
    csv_code: str,
    verify_url: str,
    evidence_sha256: str,
    lang: str = "en",
    draft: bool = False,
) -> bytes:
    """Render a 1-page A4 Trajectory Certificate PDF from a parsed TRISAT session log."""
    qr = qrcode.QRCode(version=None, error_correction=qrcode.constants.ERROR_CORRECT_M, box_size=8, border=2)
    qr.add_data(verify_url)
    qr.make(fit=True)
    qr_img = qr.make_image(fill_color="#0B132B", back_color="white")
    qr_buf = io.BytesIO()
    qr_img.save(qr_buf, format="PNG")
    qr_buf.seek(0)

    tr = TRAJECTORY_I18N[normalize_pdf_lang(lang)]
    fixes = evidence.get("fixes", [])
    rx_track = evidence.get("receiver_track", [])

    pdf_buf = io.BytesIO()
    c = canvas.Canvas(pdf_buf, pagesize=A4)
    width, height = A4

    # A page without its own white paper turns black where a viewer or converter shows transparency as black
    c.setFillColor(colors.white)
    c.rect(0, 0, width, height, fill=1, stroke=0)

    # 1. Header
    c.setFillColor(colors.HexColor("#0B132B"))
    c.rect(0, height - 84, width, 84, fill=1, stroke=0)
    if LOGO_PATH.exists():
        c.drawImage(ImageReader(str(LOGO_PATH)), 34, height - 58, width=108, height=34, preserveAspectRatio=True, mask="auto")

    is_stationary = evidence.get("session_mode") == "STATIONARY"
    tx = 152
    c.setFillColor(colors.white)
    _draw_fitted(c, tx, height - 35, tr["title_static" if is_stationary else "title"], FONT_BOLD, 14.5, width - tx - 34)
    c.setFont(FONT_REG, 8.5)
    c.setFillColor(colors.HexColor("#94A3B8"))
    c.drawString(tx, height - 50, tr["subtitle"])

    c.setFillColor(colors.HexColor("#10B981"))
    c.roundRect(tx, height - 71, 148, 15, 4, fill=1, stroke=0)
    c.setFillColor(colors.HexColor("#042F2E"))
    c.setFont(FONT_BOLD, 7.2)
    c.drawCentredString(tx + 74, height - 66, tr["badge_static" if is_stationary else "badge"])
    c.setFillColor(colors.HexColor("#38BDF8"))
    c.setFont(FONT_BOLD, 8.8)
    c.drawString(tx + 158, height - 66, f"CSV: {csv_code}")

    # 2. Summary (left) + QR (right). The text decides the height of the cards; the map below takes the rest.
    alerts = evidence.get("alerts", [])
    has_prominent = bool(evidence.get("prominent_warning"))
    server_overrides = int(evidence.get("server_overrides", 0))
    notices = []
    if alerts:
        first_al = alerts[0]
        kind = " ".join(str(v) for v in (
            first_al.get("kind"), first_al.get("prn"),
            f"ADKD={first_al['adkd']}" if first_al.get("adkd") is not None else None) if v)
        notices.append(tr["alert"].format(
            n=len(alerts), kind=kind, utc=first_al.get("utc", ""),
            used=tr["alert_used" if first_al.get("used_in_position") else "alert_unused"]))
    if server_overrides > 0:
        notices.append(tr["override"].format(n=server_overrides))

    first_after = evidence.get("first_auth_fix_after_s")
    sv_str = ", ".join(evidence.get("authenticated_svs_used", [])) or "-"
    kroot_txt = {
        "assembled from broadcast pages": tr["kroot_pages"],
        "signed message carried by the log (warm start), signature verified by the server": tr["kroot_warm"],
        "not verified": tr["kroot_none"],
    }
    kroot_src = evidence.get("kroot_source_label") or "assembled from broadcast pages"
    dur = _fmt_duration
    sum_rows = [
        (tr["window"], f"{evidence.get('start_utc', '-')}  →  {evidence.get('end_utc', '-')} ({dur(evidence.get('duration_s', 0))})"),
        (tr["times"], tr["times_v"].format(auth=dur(evidence.get("auth_fix_s", 0)), approx=dur(evidence.get("approx_fix_s", 0)), none=dur(evidence.get("no_fix_s", 0)))),
        (tr["first"], tr["first_v"].format(t=dur(first_after)) if first_after is not None else "-"),
        (tr["redundancy"], _redundancy_text(evidence, tr)),
        (tr["tag_age"], _tag_age_text(evidence, tr)),
        (tr["floor"], _cno_floor_text(evidence, tr)),
        (tr["svs"], tr["svs_v"].format(svs=sv_str, n=evidence.get("ephemeris_count", 0))),
        ("DSM-KROOT", f"PKID {evidence.get('kroot_pkid', '-')} · {kroot_txt.get(kroot_src, kroot_src)}"),
        (tr["events"], tr["events_v"].format(
            ok=evidence.get("tags_authenticated", 0), failed=evidence.get("tags_failed", 0),
            kroot=evidence.get("kroot_rejected", 0), tesla=evidence.get("tesla_keys_rejected", 0))),
        (tr["app"], f"{evidence.get('platform', '-')} (v{evidence.get('app_version', '-')})"),
        (tr["log_hash"], str(evidence.get("log_sha256", "-"))),
    ]
    laid_out = []
    for lbl, val in sum_rows:
        font, size = (FONT_MONO, 6.6) if lbl == tr["log_hash"] else (FONT_REG, 6.8)
        # The width of the card decides the lines: nothing about trust may be cut off
        laid_out.append((lbl, font, size, simpleSplit(val, font, size, 292)))
    notice_lines = [line for text in notices for line in simpleSplit(text, FONT_BOLD, 6.6, 358)]
    notice_h = len(notice_lines) * 8.6 + 8 if notice_lines else 0
    rows_h = sum(10.9 + 8.6 * (len(lines) - 1) for *_, lines in laid_out)
    card_h = max(150, 30 + rows_h + (notice_h + 8 if notice_h else 0))
    card_top = 746
    card_y = card_top - card_h

    c.setFillColor(colors.HexColor("#F8FAFC"))
    c.setStrokeColor(colors.HexColor("#CBD5E1"))
    c.roundRect(34, card_y, 392, card_h, 6, fill=1, stroke=1)
    c.roundRect(436, card_y, 125, card_h, 6, fill=1, stroke=1)
    # The QR and its two lines are 125 points high, centred in the card. The QR links to the address it holds.
    qr_base = card_y + (card_h - 125) / 2
    c.drawImage(ImageReader(qr_buf), 449.5, qr_base + 27, width=98, height=98)
    c.linkURL(verify_url, (449.5, qr_base, 547.5, qr_base + 125))
    c.setFillColor(colors.HexColor("#0F172A"))
    c.setFont(FONT_BOLD, 7.2)
    c.drawCentredString(498.5, qr_base + 13, f"CSV: {csv_code}")
    c.setFont(FONT_REG, 6.2)
    c.setFillColor(colors.HexColor("#64748B"))
    c.drawCentredString(498.5, qr_base + 1, tr["scan"])

    c.setFillColor(colors.HexColor("#0F172A"))
    c.setFont(FONT_BOLD, 9.8)
    c.drawString(44, 730, tr["sec_summary"])
    ry = 716.0
    for lbl, font, size, lines in laid_out:
        c.setFillColor(colors.HexColor("#475569"))
        _draw_fitted(c, 44, ry, f"{lbl}:", FONT_BOLD, 7.2, 79)
        c.setFont(font, size)
        c.setFillColor(colors.HexColor("#0F172A"))
        for n, line in enumerate(lines):
            if n:
                ry -= 8.6
            c.drawString(126, ry, line)
        ry -= 10.9

    if notice_lines:
        c.setFillColor(colors.HexColor("#FEF2F2" if has_prominent else "#FFFBEB"))
        c.setStrokeColor(colors.HexColor("#EF4444" if has_prominent else "#F59E0B"))
        c.roundRect(44, card_y + 8, 372, notice_h, 3, fill=1, stroke=1)
        c.setFillColor(colors.HexColor("#B91C1C" if has_prominent else "#92400E"))
        c.setFont(FONT_BOLD, 6.6)
        for n, line in enumerate(notice_lines):
            c.drawString(51, card_y + notice_h - 2.5 - 8.6 * n, line)

    # 3. Map (left) + Skyplot and C/N0 (right), from the summary down to the timeline
    map_x, map_y, map_w = 34, 150, 294
    map_top = card_y - 10
    map_h = map_top - map_y
    legend_h, title_h = 44, 24
    img_h = map_h - legend_h - title_h
    map_png = _render_trajectory_map_image(
        fixes, rx_track, width_px=600, height_px=int(round(600 * img_h / map_w)), grid_label=tr["grid"])
    c.setFillColor(colors.white)
    c.setStrokeColor(colors.HexColor("#CBD5E1"))
    c.roundRect(map_x, map_y, map_w, map_h, 6, fill=1, stroke=1)
    c.roundRect(338, map_y, 223, map_h, 6, fill=1, stroke=1)
    c.setFillColor(colors.HexColor("#0F172A"))
    _draw_fitted(c, 44, map_top - 16, tr["sec_map_static" if is_stationary else "sec_map"], FONT_BOLD, 9.8, map_w - 20)
    # The image has the shape of the space it gets, so it covers the card from side to side
    c.drawImage(ImageReader(io.BytesIO(map_png)), map_x, map_y + legend_h, width=map_w, height=img_h)
    c.rect(map_x, map_y + legend_h, map_w, img_h, fill=0, stroke=1)

    legend = [
        ("line", "#10B981", tr["leg_auth"]), ("line", "#F59E0B", tr["leg_approx"]),
        ("line", "#EF4444", tr["leg_bad"]), ("line", "#3B82F6", tr["leg_rx"]),
        ("ends", "#0F172A", tr["leg_ends"]), ("gap", "#334155", tr["leg_gap"]),
    ]
    for i, (shape, hex_c, text) in enumerate(legend):
        lx, ly = map_x + 8 + (i % 2) * 138, map_y + 33 - (i // 2) * 12.5
        c.setStrokeColor(colors.HexColor(hex_c))
        c.setFillColor(colors.HexColor(hex_c))
        if shape == "ends":
            for dx, letter in ((3.6, "A"), (12.4, "B")):
                c.setFillColor(colors.HexColor(hex_c))
                c.circle(lx + dx, ly + 2.3, 4, fill=1, stroke=0)
                c.setFillColor(colors.white)
                c.setFont(FONT_BOLD, 5.4)
                c.drawCentredString(lx + dx, ly + 0.4, letter)
        else:
            c.saveState()
            c.setLineWidth(1.2 if shape == "gap" else 3.2)
            if shape == "gap":
                c.setDash(3, 2)
            c.line(lx, ly + 2.3, lx + 16, ly + 2.3)
            c.restoreState()
        c.setFillColor(colors.HexColor("#0F172A"))
        _draw_fitted(c, lx + 20, ly, text, FONT_REG, 7, 112)

    c.setFillColor(colors.HexColor("#0F172A"))
    c.setFont(FONT_BOLD, 9.8)
    c.drawString(348, map_top - 16, tr["sec_sky"])
    cno_h = 96
    sky_top, sky_bottom = map_top - 24, map_y + 8 + cno_h + 14
    radius = min(91.0, (sky_top - sky_bottom - 26) / 2)
    _draw_trajectory_skyplot(c, 449.5, (sky_top + sky_bottom) / 2, radius, evidence.get("sky_tracks", {}), evidence.get("authenticated_svs_used", []))
    c.setFillColor(colors.HexColor("#475569"))
    note_w = pdfmetrics.stringWidth(tr["sky_note"], FONT_REG, 6.5)
    _draw_fitted(c, 449.5 - min(note_w, 207) / 2, map_y + 8 + cno_h + 5, tr["sky_note"], FONT_REG, 6.5, 207)
    _draw_cno_bars(c, 346, map_y + 6, 207, cno_h, evidence, tr)

    # 4. Timeline bar (y = 98..142)
    c.setFillColor(colors.white)
    c.setStrokeColor(colors.HexColor("#CBD5E1"))
    c.roundRect(34, 98, 527, 44, 6, fill=1, stroke=1)
    c.setFillColor(colors.HexColor("#0F172A"))
    c.setFont(FONT_BOLD, 8.5)
    c.drawString(44, 130, tr["sec_time"])
    _draw_timeline_bar(c, 44, 102, 507, evidence, tr)

    # 5. Footer: Honest wording, provenance (left) & signature (right), side by side (y = 28..90)
    c.setStrokeColor(colors.HexColor("#CBD5E1"))
    c.line(34, 90, width - 34, 90)
    c.setFont(FONT_BOLD, 7.2)
    c.setFillColor(colors.HexColor("#0F172A"))
    c.drawString(34, 77, tr["evidence"])
    c.setFont(FONT_MONO, 6.6)
    c.drawString(34 + pdfmetrics.stringWidth(tr["evidence"], FONT_BOLD, 7.2) + 5, 77, evidence_sha256)
    c.setFillColor(colors.HexColor("#334155"))
    c.setFont(FONT_REG, 6.5)
    ly = 66.0
    for line in simpleSplit(tr["legal"], FONT_REG, 6.5, SIGNATURE_BOX[0] - 34 - 10):
        c.drawString(34, ly, line)
        ly -= 8.6
    c.setFont(FONT_MONO, 6.5)
    c.setFillColor(colors.HexColor("#475569"))
    c.drawString(34, 29, verify_url.split("#")[0][:62])
    c.linkURL(verify_url, (34, 26, 290, 37))

    c.setFillColor(colors.HexColor("#F8FAFC"))
    c.setStrokeColor(colors.HexColor("#94A3B8"))
    _draw_signature_frame(c)
    if draft:
        _draw_draft_label(c, PDF_I18N[normalize_pdf_lang(lang)])

    c.showPage()
    c.save()
    return pdf_buf.getvalue()


def _build_trisat_stamp_image() -> Image.Image | None:
    """Create a 372x136 transparent-style stamp image with the full TRISAT logo recolored for light backgrounds."""
    if not LOGO_PATH.exists():
        return None
    logo = Image.open(LOGO_PATH).convert("RGBA")
    logo.thumbnail((290, 86), Image.Resampling.LANCZOS)
    # Recolor bright/white logo pixels to dark navy (#0F172A) so the full logo is crisp on a light stamp
    px = logo.load()
    for y in range(logo.height):
        for x in range(logo.width):
            r, g, b, a = px[x, y]
            if a > 0 and r > 200 and g > 200 and b > 200:
                px[x, y] = (15, 23, 42, a)
    card = Image.new("RGBA", (372, 136), (248, 250, 252, 255))
    card.paste(logo, ((372 - logo.width) // 2, (136 - logo.height) // 2 - 8), logo)
    return card.convert("RGB")


# Audit F15: the signature is described from what the file shows, never as a PAdES Baseline profile or a qualified
# eIDAS seal: that needs an independent validator (for example EU DSS) and a qualified certificate.
SIGNATURE_NOT_VALIDATED = (
    "Profile, certificate chain and revocation not checked by an independent validator; "
    "not a qualified eIDAS seal unless such a check shows it."
)


def pdf_signature_subfilters(pdf_bytes: bytes) -> list[str]:
    """/SubFilter values of the signatures in a PDF, read from the file itself."""
    import re

    return [m.decode("ascii") for m in re.findall(rb"/SubFilter\s*/([A-Za-z0-9.]+)", pdf_bytes)]


def describe_signature(sig_info: dict[str, Any], pdf_bytes: bytes | None = None) -> str:
    """Plain description of what the PDF signature shows, from the stored file when it is available."""
    mode = str(sig_info.get("mode", ""))
    if sig_info.get("signed") is None:
        return "Unknown: stored before signature details were kept for each language"
    if not sig_info.get("signed"):
        if mode == "DEMO_UNSIGNED":
            return "Not signed (demo)"
        return "Not signed (no signing certificate was configured when this file was made)"
    subfilters = pdf_signature_subfilters(pdf_bytes) if pdf_bytes else []
    subfilter = subfilters[-1] if subfilters else str(sig_info.get("subfilter", "")).lstrip("/") or "format not recorded"
    timestamp = "with an RFC 3161 timestamp" if (sig_info.get("tsa_url") or mode.endswith("TSA")) else "no timestamp"
    return f"Signed PDF ({subfilter}, {timestamp}). {SIGNATURE_NOT_VALIDATED}"


def signer_configured(p12_path: str | None) -> bool:
    return bool(p12_path) and Path(p12_path).exists()


def sign_pdf_pades(
    pdf_bytes: bytes,
    p12_path: str | None = None,
    p12_passphrase: str | None = None,
    tsa_url: str | None = None,
) -> tuple[bytes, dict[str, Any]]:
    """Sign the PDF with a PKCS#12 (.p12/.pfx) certificate and an optional RFC 3161 TSA.

    The CMS signature uses /SubFilter /ETSI.CAdES.detached, the PAdES form, aiming at PAdES B-B (B-T with a
    timestamp). The profile is a target, not a result: it is recorded as not validated (audit F15).
    """
    if not signer_configured(p12_path):
        return pdf_bytes, {
            "signed": False,
            "mode": "UNSIGNED_PREVIEW",
            "detail": "No signing certificate configured (TRISAT_P12_PATH).",
        }

    from pyhanko import stamp
    from pyhanko.pdf_utils import images, text
    from pyhanko.pdf_utils.incremental_writer import IncrementalPdfFileWriter
    from pyhanko.sign import fields, signers, timestamps

    pass_bytes = p12_passphrase.encode("utf-8") if p12_passphrase else None
    signer = signers.SimpleSigner.load_pkcs12(pfx_file=p12_path, passphrase=pass_bytes)
    if signer is None:  # pyhanko logs the cause and returns None: never fall through to an unsigned file
        raise RuntimeError("The signing certificate in TRISAT_P12_PATH could not be loaded.")
    timestamper = timestamps.HTTPTimeStamper(tsa_url) if tsa_url else None

    out_buf = io.BytesIO()
    writer = IncrementalPdfFileWriter(io.BytesIO(pdf_bytes))
    fields.append_signature_field(writer, fields.SigFieldSpec("TRISAT_Signature", box=SIGNATURE_BOX))
    meta = signers.PdfSignatureMetadata(
        field_name="TRISAT_Signature",
        subfilter=fields.SigSeedSubFilter.PADES,
        reason="TRISAT Galileo OS-NMA Authenticated Position Certificate",
        location="TRISAT Web Certification Engine",
    )
    stamp_pil = _build_trisat_stamp_image()
    bg_img = images.PdfImage(stamp_pil) if stamp_pil is not None else None
    pdf_signer = signers.PdfSigner(
        meta,
        signer=signer,
        timestamper=timestamper,
        stamp_style=stamp.TextStampStyle(
            stamp_text="\n\n\nTRISAT DIGITAL SIGNATURE · %(ts)s",
            background=bg_img,
            background_opacity=0.25,
            border_width=1,
            text_box_style=text.TextBoxStyle(font_size=7),
        ),
    )
    pdf_signer.sign_pdf(writer, output=out_buf)

    return out_buf.getvalue(), {
        "signed": True,
        "mode": "PDF_SIGNED_TSA" if timestamper else "PDF_SIGNED",
        "subfilter": "ETSI.CAdES.detached",
        "target_profile": "PAdES-B-T" if timestamper else "PAdES-B-B",
        "profile_validated": False,
        "signer": signer.signing_cert.subject.human_friendly,
        "tsa_url": tsa_url or None,
    }
