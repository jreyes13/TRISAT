// Data for the session playback: Galileo satellite tracks computed from the broadcast ephemerides
// in the log's own I/NAV pages, and the time-tagged position track. Everything runs in the browser.
//
// I/NAV page layouts accepted (hex payload of `[INAV] E25 GAL_E1 WT1 CRC OK <hex>`):
//  - 29 bytes: Android TYPE_GAL_I (even half-page bits 0-113, odd half-page from bit 114)
//  - 30 bytes: full 240-bit page with tails (odd half-page from bit 120)
//  - 32 bytes: raw UBX-RXM-SFRBX, 8 little-endian 32-bit words (odd half-page from bit 128 after the swap)
// Word decoding follows the Galileo OS SIS ICD (words 1-5) and GalileoAuthenticatedPvt.kt.

const PI_GAL = 3.1415926535898; // value prescribed by the Galileo OS SIS ICD
const MU = 3.986004418e14;
const OMEGA_EARTH = 7.2921151467e-5;
const WEEK_SECONDS = 604800;
const GPS_EPOCH_MS = Date.UTC(1980, 0, 6);
const GPS_MINUS_UTC_S = 18; // leap seconds since 2017-01-01 (GST is aligned with GPS time)
const MAX_EPHEMERIS_AGE_S = 4 * 3600;

export interface GalileoEphemeris {
  svid: number;
  iodNav: number;
  toe: number;
  m0: number;
  e: number;
  sqrtA: number;
  omega0: number;
  i0: number;
  omega: number;
  idot: number;
  omegaDot: number;
  deltaN: number;
  cuc: number;
  cus: number;
  crc: number;
  crs: number;
  cic: number;
  cis: number;
  healthy: boolean;
}

export interface SkyTrackPoint {
  utc: number;
  az: number;
  el: number;
}

export type FixClass = 'authenticated' | 'approximate' | 'weak-geometry' | 'ambiguous' | 'inconsistent';

export interface PlaybackFix {
  utc: number;
  lat: number;
  lon: number;
  h: number;
  svids: string[];
  cls: FixClass;
  hOff: number | null;
}

export interface PlaybackReceiverPoint {
  utc: number;
  lat: number;
  lon: number;
}

export interface PlaybackEvent {
  utc: number;
  text: string;
}

export interface EphemerisAuthEvent {
  utc: number;
  prn: string;
  toe: number;
}

export interface PlaybackData {
  startUtc: number;
  endUtc: number;
  fixes: PlaybackFix[];
  receiver: PlaybackReceiverPoint[];
  noFix: PlaybackEvent[];
  osnmaStatus: PlaybackEvent[];
  ephAuth: EphemerisAuthEvent[];
  /** Last time I/NAV pages of each satellite were received, sorted per PRN. */
  inavTimes: Record<string, number[]>;
  skyTracks: Record<string, SkyTrackPoint[]>;
  skyReference: { lat: number; lon: number; h: number } | null;
  ephemerisCount: number;
}

// ---------------------------------------------------------------- bits

function hexToBytes(hex: string): Uint8Array | null {
  if (hex.length % 2 !== 0 || !/^[0-9A-Fa-f]+$/.test(hex)) return null;
  const out = new Uint8Array(hex.length / 2);
  for (let i = 0; i < out.length; i++) out[i] = parseInt(hex.slice(i * 2, i * 2 + 2), 16);
  return out;
}

function bit(data: Uint8Array, i: number): number {
  return (data[i >> 3] >> (7 - (i & 7))) & 1;
}

function readU(data: Uint8Array, offset: number, len: number): number {
  let v = 0;
  for (let i = 0; i < len; i++) v = v * 2 + bit(data, offset + i);
  return v;
}

function readS(data: Uint8Array, offset: number, len: number, exponent: number): number {
  let v = readU(data, offset, len);
  if (v >= 2 ** (len - 1)) v -= 2 ** len;
  return v * 2 ** exponent;
}

/** Returns the 128-bit I/NAV word (16 bytes, MSB first), or null when the layout is unknown. */
export function inavWordFromPage(hex: string): Uint8Array | null {
  let bytes = hexToBytes(hex);
  if (!bytes) return null;
  let oddOffset: number;
  if (bytes.length === 29) oddOffset = 114;
  else if (bytes.length === 30) oddOffset = 120;
  else if (bytes.length === 32) {
    const swapped = new Uint8Array(32);
    for (let w = 0; w < 8; w++) for (let k = 0; k < 4; k++) swapped[w * 4 + k] = bytes[w * 4 + 3 - k];
    bytes = swapped;
    oddOffset = 128;
  } else return null;
  // Even/odd flags and nominal page type
  if (bit(bytes, 0) !== 0 || bit(bytes, oddOffset) !== 1 || bit(bytes, 1) !== 0) return null;
  const word = new Uint8Array(16);
  const put = (dst: number, src: number) => {
    if (bit(bytes!, src)) word[dst >> 3] |= 1 << (7 - (dst & 7));
  };
  for (let i = 0; i < 112; i++) put(i, 2 + i);
  for (let i = 0; i < 16; i++) put(112 + i, oddOffset + 2 + i);
  return word;
}

function decodeEphemeris(svid: number, w: Uint8Array[]): GalileoEphemeris | null {
  const [w1, w2, w3, w4, w5] = w;
  const iod = readU(w1, 6, 10);
  if (readU(w2, 6, 10) !== iod || readU(w3, 6, 10) !== iod || readU(w4, 6, 10) !== iod) return null;
  const wordSvid = readU(w4, 16, 6);
  if (wordSvid !== 0 && wordSvid !== svid) return null;
  return {
    svid,
    iodNav: iod,
    toe: readU(w1, 16, 14) * 60,
    m0: readS(w1, 30, 32, -31) * PI_GAL,
    e: readU(w1, 62, 32) * 2 ** -33,
    sqrtA: readU(w1, 94, 32) * 2 ** -19,
    omega0: readS(w2, 16, 32, -31) * PI_GAL,
    i0: readS(w2, 48, 32, -31) * PI_GAL,
    omega: readS(w2, 80, 32, -31) * PI_GAL,
    idot: readS(w2, 112, 14, -43) * PI_GAL,
    omegaDot: readS(w3, 16, 24, -43) * PI_GAL,
    deltaN: readS(w3, 40, 16, -43) * PI_GAL,
    cuc: readS(w3, 56, 16, -29),
    cus: readS(w3, 72, 16, -29),
    crc: readS(w3, 88, 16, -5),
    crs: readS(w3, 104, 16, -5),
    cic: readS(w4, 22, 16, -29),
    cis: readS(w4, 38, 16, -29),
    healthy: readU(w5, 67, 6) === 0,
  };
}

/** Collects words 1-5 per satellite and decodes each new ephemeris (IODnav) once. */
export class EphemerisCollector {
  private words = new Map<number, (Uint8Array | null)[]>();
  readonly ephemerides = new Map<number, GalileoEphemeris[]>();

  addPage(svid: number, hex: string) {
    const word = inavWordFromPage(hex);
    if (!word) return;
    const type = readU(word, 0, 6);
    if (type < 1 || type > 5) return;
    let slots = this.words.get(svid);
    if (!slots) {
      slots = [null, null, null, null, null];
      this.words.set(svid, slots);
    }
    slots[type - 1] = word;
    if (slots.some((s) => s === null)) return;
    const eph = decodeEphemeris(svid, slots as Uint8Array[]);
    if (!eph || eph.sqrtA < 5000) return;
    const list = this.ephemerides.get(svid) ?? [];
    if (!list.some((x) => x.iodNav === eph.iodNav && x.toe === eph.toe)) {
      list.push(eph);
      this.ephemerides.set(svid, list);
    }
  }

  get count(): number {
    let n = 0;
    this.ephemerides.forEach((l) => (n += l.length));
    return n;
  }
}

// ---------------------------------------------------------------- orbit and geometry

export function utcToGstTow(utcMs: number): number {
  const gps = (utcMs - GPS_EPOCH_MS) / 1000 + GPS_MINUS_UTC_S;
  return ((gps % WEEK_SECONDS) + WEEK_SECONDS) % WEEK_SECONDS;
}

function weekWrap(dt: number): number {
  if (dt > WEEK_SECONDS / 2) return dt - WEEK_SECONDS;
  if (dt < -WEEK_SECONDS / 2) return dt + WEEK_SECONDS;
  return dt;
}

/** Satellite ECEF position (m) at GST time of week `tow`, Galileo OS SIS ICD §5.1.1. */
export function satellitePosition(eph: GalileoEphemeris, tow: number): [number, number, number] {
  const A = eph.sqrtA * eph.sqrtA;
  const tk = weekWrap(tow - eph.toe);
  const n = Math.sqrt(MU / (A * A * A)) + eph.deltaN;
  const M = eph.m0 + n * tk;
  let E = M;
  for (let k = 0; k < 12; k++) E = M + eph.e * Math.sin(E);
  const v = Math.atan2(Math.sqrt(1 - eph.e * eph.e) * Math.sin(E), Math.cos(E) - eph.e);
  const phi = v + eph.omega;
  const s2 = Math.sin(2 * phi);
  const c2 = Math.cos(2 * phi);
  const u = phi + eph.cus * s2 + eph.cuc * c2;
  const r = A * (1 - eph.e * Math.cos(E)) + eph.crs * s2 + eph.crc * c2;
  const i = eph.i0 + eph.cis * s2 + eph.cic * c2 + eph.idot * tk;
  const xp = r * Math.cos(u);
  const yp = r * Math.sin(u);
  const Om = eph.omega0 + (eph.omegaDot - OMEGA_EARTH) * tk - OMEGA_EARTH * eph.toe;
  return [
    xp * Math.cos(Om) - yp * Math.cos(i) * Math.sin(Om),
    xp * Math.sin(Om) + yp * Math.cos(i) * Math.cos(Om),
    yp * Math.sin(i),
  ];
}

export function geodeticToEcef(latDeg: number, lonDeg: number, h: number): [number, number, number] {
  const a = 6378137;
  const f = 1 / 298.257223563;
  const e2 = f * (2 - f);
  const lat = (latDeg * Math.PI) / 180;
  const lon = (lonDeg * Math.PI) / 180;
  const N = a / Math.sqrt(1 - e2 * Math.sin(lat) ** 2);
  return [
    (N + h) * Math.cos(lat) * Math.cos(lon),
    (N + h) * Math.cos(lat) * Math.sin(lon),
    (N * (1 - e2) + h) * Math.sin(lat),
  ];
}

export function azimuthElevation(
  rx: [number, number, number],
  latDeg: number,
  lonDeg: number,
  sat: [number, number, number],
): { az: number; el: number } {
  const lat = (latDeg * Math.PI) / 180;
  const lon = (lonDeg * Math.PI) / 180;
  const dx = sat[0] - rx[0];
  const dy = sat[1] - rx[1];
  const dz = sat[2] - rx[2];
  const e = -Math.sin(lon) * dx + Math.cos(lon) * dy;
  const n = -Math.sin(lat) * Math.cos(lon) * dx - Math.sin(lat) * Math.sin(lon) * dy + Math.cos(lat) * dz;
  const u = Math.cos(lat) * Math.cos(lon) * dx + Math.cos(lat) * Math.sin(lon) * dy + Math.sin(lat) * dz;
  const az = ((Math.atan2(e, n) * 180) / Math.PI + 360) % 360;
  const el = (Math.atan2(u, Math.hypot(e, n)) * 180) / Math.PI;
  return { az, el };
}

/** Ephemeris whose toe is closest to `tow`, if it is within the 4 h validity used by the apps. */
function pickEphemeris(list: GalileoEphemeris[], tow: number): GalileoEphemeris | null {
  let best: GalileoEphemeris | null = null;
  let bestDt = Infinity;
  for (const eph of list) {
    const dt = Math.abs(weekWrap(tow - eph.toe));
    if (dt < bestDt) {
      best = eph;
      bestDt = dt;
    }
  }
  return best && bestDt <= MAX_EPHEMERIS_AGE_S ? best : null;
}

/** Azimuth/elevation of every Galileo satellite with a decoded ephemeris, sampled every `stepS` seconds. */
export function computeSkyTracks(
  collector: EphemerisCollector,
  ref: { lat: number; lon: number; h: number },
  startUtc: number,
  endUtc: number,
  stepS = 10,
): Record<string, SkyTrackPoint[]> {
  const rx = geodeticToEcef(ref.lat, ref.lon, ref.h);
  const out: Record<string, SkyTrackPoint[]> = {};
  collector.ephemerides.forEach((list, svid) => {
    const prn = `E${String(svid).padStart(2, '0')}`;
    const pts: SkyTrackPoint[] = [];
    for (let t = startUtc; t <= endUtc + 1; t += stepS * 1000) {
      const tow = utcToGstTow(t);
      const eph = pickEphemeris(list, tow);
      if (!eph) continue;
      const { az, el } = azimuthElevation(rx, ref.lat, ref.lon, satellitePosition(eph, tow));
      if (el >= -2) pts.push({ utc: t, az, el });
    }
    if (pts.length > 0) out[prn] = pts;
  });
  return out;
}

/** Fix class with the same rules as PositionTrust.kt (green only when not approximate, PDOP <= 10, residuals not failed or ambiguous). */
export function classifyFix(message: string, pdop: number | null): FixClass {
  if (/residual check FAILED/i.test(message)) return 'inconsistent';
  if (/residual check AMBIGUOUS/i.test(message)) return 'ambiguous';
  if (/approximate/i.test(message)) return 'approximate';
  if (pdop !== null && pdop > 10) return 'weak-geometry';
  return 'authenticated';
}

/** Index of the last element with utc <= t (binary search), or -1. */
export function lastIndexAtOrBefore<T extends { utc: number }>(list: T[], t: number): number {
  let lo = 0;
  let hi = list.length - 1;
  let ans = -1;
  while (lo <= hi) {
    const mid = (lo + hi) >> 1;
    if (list[mid].utc <= t) {
      ans = mid;
      lo = mid + 1;
    } else hi = mid - 1;
  }
  return ans;
}
