// Parser for TRISAT session logs (Android, iPhone / iPad / Mac, Windows and Linux apps).
// Line format: `2026-12-08T08:05:08.123Z [CATEGORY] message`; lines starting with `#` are headers.
// Everything runs in the browser: the log is never uploaded.

import { calculateSatellitesAtTime } from '../core/orbitMath';
import { ConstellationType } from '../types/gnss';
import {
  EphemerisCollector,
  PlaybackData,
  PlaybackFix,
  classifyFix,
  computeSkyTracks,
} from './playbackData';

export const CONSTELLATION_ORDER: ConstellationType[] = ['galileo', 'gps', 'beidou', 'glonass'];

export interface SvOsnmaSummary {
  prn: string;
  inavPages: number;
  tagsOk: number;
  tagsFail: number;
  ephOk: number;
  maxCn0: number | null;
}

export interface ConstellationSummary {
  constellation: ConstellationType;
  label: string;
  observedPrns: string[];
  maxInView: number | null;
  expectedPrns: string[];
  missingSvs: { prn: string; elevation: number; azimuth: number }[];
}

export interface ExpectedSvSky {
  prn: string;
  constellation: ConstellationType;
  elevation: number;
  azimuth: number;
  observed: boolean;
  authenticated: boolean;
}

export interface SkyComparison {
  refUtc: number;
  lat: number;
  lon: number;
  elevationMaskDeg: number;
  expectedSvs: ExpectedSvSky[];
  byConstellation: ConstellationSummary[];
}

export interface GgaTrackPoint {
  utc: number;
  lat: number;
  lon: number;
  alt: number;
  sats: number;
  quality: number;
}

export interface AuthFixPoint {
  utc: number;
  lat: number;
  lon: number;
  h: number;
  svs: number;
  mode: string;
  hOff: number | null;
}

export interface TimelineSample {
  utc: number;
  galGsvInView: number;
  galGsvStrong: number; // Galileo GSV SVs with C/N0 >= 35 dB-Hz
  galAuthSvs: number;   // authenticated SVs used in AUTH-PVT (or 0 if no fix)
  allSatsUsed: number;  // GGA sats used
  maxGalCn0: number | null;
  osnmaState: 0 | 1 | 2 | 3; // 0: no I/NAV, 1: I/NAV unverified, 2: AUTHENTICATED (LIVE), 3: AUTH-PVT FIX
}

export interface SessionDurations {
  totalMs: number;
  ggaFixMs: number;
  osnmaLiveMs: number;
  authPvtFixMs: number;
}

export interface Milestone {
  label: string;
  utc: number | null; // ms since epoch
  detail?: string;
}

export interface Stats {
  count: number;
  mean: number;
  median: number;
  p95: number;
  max: number;
}

export interface LogAnalysis {
  fileName: string;
  header: string[];
  totalLines: number;
  unparsedLines: number;
  firstUtc: number | null;
  lastUtc: number | null;
  categories: Record<string, number>;
  nmeaTypes: Record<string, number>;
  ggaQuality: Record<string, number>;
  firstGga: { utc: number; lat: number; lon: number; alt: number; sats: number; quality: number } | null;
  lastGga: { lat: number; lon: number; alt: number; sats: number; quality: number } | null;
  inav: { total: number; crcOk: number; crcFail: number; simulated: number; bySv: Record<string, number>; byBand: Record<string, number> };
  rawxEpochs: number;
  osnmaKinds: Record<string, number>;
  krootRejections: string[];
  tagFailures: { utc: number; message: string }[];
  authenticatedSvs: string[];
  osnmaBySv: Record<string, SvOsnmaSummary>;
  constellations: Record<ConstellationType, { observedPrns: string[]; maxInView: number | null }>;
  skyComparison: SkyComparison | null;
  statusTransitions: { utc: number; status: string; details: string }[];
  ggaPoints: GgaTrackPoint[];
  authFixPoints: AuthFixPoint[];
  timelineSeries: TimelineSample[];
  durations: SessionDurations;
  authPvt: {
    fixes: number;
    noFixReasons: Record<string, number>;
    consistency: Record<string, number>;
    modes: Record<string, number>;
    satCount: Stats | null;
    pdop: Stats | null;
    rms: Stats | null;
    horizontalOffset: Stats | null;
    verticalOffset: Stats | null;
    scatter: Stats | null; // horizontal distance of each fix from the mean fix
    mean: { lat: number; lon: number; h: number } | null;
    excludedSvs: Record<string, number>;
  };
  milestones: Milestone[];
  alerts: { utc: number | null; text: string }[];
  /** Time-tagged track and Galileo sky tracks for the session playback (null without any position). */
  playback: PlaybackData | null;
}

const LINE_RE = /^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?Z)\s+\[([A-Z0-9_-]+)\]\s?(.*)$/;

const inc = (rec: Record<string, number>, key: string, by = 1) => {
  rec[key] = (rec[key] ?? 0) + by;
};

export function computeStats(values: number[]): Stats | null {
  if (values.length === 0) return null;
  const sorted = [...values].sort((a, b) => a - b);
  const pick = (q: number) => sorted[Math.min(sorted.length - 1, Math.floor(q * (sorted.length - 1) + 0.5))];
  return {
    count: sorted.length,
    mean: sorted.reduce((s, v) => s + v, 0) / sorted.length,
    median: pick(0.5),
    p95: pick(0.95),
    max: sorted[sorted.length - 1],
  };
}

function nmeaLatLon(value: string, hemi: string): number | null {
  if (!value) return null;
  const dot = value.indexOf('.');
  const degLen = dot - 2;
  if (degLen < 1) return null;
  const deg = Number(value.slice(0, degLen));
  const min = Number(value.slice(degLen));
  if (!Number.isFinite(deg) || !Number.isFinite(min)) return null;
  const v = deg + min / 60;
  return hemi === 'S' || hemi === 'W' ? -v : v;
}

export class LogAnalyzer {
  private a: LogAnalysis;
  private fixes: { lat: number; lon: number; h: number }[] = [];
  private ggaTrack: GgaTrackPoint[] = [];
  private lastGgaSampleSec = -1;
  private authFixList: AuthFixPoint[] = [];
  private secMap = new Map<
    number,
    {
      galGsvInView: number;
      galGsvStrong: number;
      galAuthSvs: number;
      allSatsUsed: number;
      maxGalCn0: number | null;
      hasAuthFix: boolean;
    }
  >();
  private currentOsnmaTier: 0 | 1 | 2 = 0; // 0: none, 1: I/NAV received, 2: AUTHENTICATED
  private osnmaTierTransitions: { utc: number; tier: 0 | 1 | 2 }[] = [];
  private sats: number[] = [];
  private pdops: number[] = [];
  private rmss: number[] = [];
  private hOff: number[] = [];
  private vOff: number[] = [];
  private svSet = new Set<string>();
  private constelSets: Record<ConstellationType, Set<string>> = {
    galileo: new Set<string>(),
    gps: new Set<string>(),
    beidou: new Set<string>(),
    glonass: new Set<string>(),
  };
  private constelMaxInView: Record<ConstellationType, number | null> = {
    galileo: null,
    gps: null,
    beidou: null,
    glonass: null,
  };
  private osnmaBySvMap: Record<string, SvOsnmaSummary> = {};
  private lastStatus = '';
  private first: Record<string, { utc: number; detail?: string }> = {};
  private ephemerides = new EphemerisCollector();
  private inavTimes: Record<string, number[]> = {};
  private playbackFixes: PlaybackFix[] = [];
  private noFixEvents: { utc: number; text: string }[] = [];
  private ephAuthEvents: { utc: number; prn: string; toe: number }[] = [];

  constructor(fileName: string) {
    this.a = {
      fileName,
      header: [],
      totalLines: 0,
      unparsedLines: 0,
      firstUtc: null,
      lastUtc: null,
      categories: {},
      nmeaTypes: {},
      ggaQuality: {},
      firstGga: null,
      lastGga: null,
      inav: { total: 0, crcOk: 0, crcFail: 0, simulated: 0, bySv: {}, byBand: {} },
      rawxEpochs: 0,
      osnmaKinds: {},
      krootRejections: [],
      tagFailures: [],
      authenticatedSvs: [],
      osnmaBySv: {},
      constellations: {
        galileo: { observedPrns: [], maxInView: null },
        gps: { observedPrns: [], maxInView: null },
        beidou: { observedPrns: [], maxInView: null },
        glonass: { observedPrns: [], maxInView: null },
      },
      skyComparison: null,
      statusTransitions: [],
      ggaPoints: [],
      authFixPoints: [],
      timelineSeries: [],
      durations: { totalMs: 0, ggaFixMs: 0, osnmaLiveMs: 0, authPvtFixMs: 0 },
      authPvt: {
        fixes: 0,
        noFixReasons: {},
        consistency: {},
        modes: {},
        satCount: null,
        pdop: null,
        rms: null,
        horizontalOffset: null,
        verticalOffset: null,
        scatter: null,
        mean: null,
        excludedSvs: {},
      },
      milestones: [],
      alerts: [],
      playback: null,
    };
  }

  private ensureSec(utc: number) {
    const sec = Math.floor(utc / 1000);
    let b = this.secMap.get(sec);
    if (!b) {
      b = {
        galGsvInView: 0,
        galGsvStrong: 0,
        galAuthSvs: 0,
        allSatsUsed: 0,
        maxGalCn0: null,
        hasAuthFix: false,
      };
      this.secMap.set(sec, b);
    }
    return b;
  }

  private mark(key: string, utc: number, detail?: string) {
    if (!this.first[key]) this.first[key] = { utc, detail };
  }

  private alert(utc: number | null, text: string) {
    if (this.a.alerts.length < 200) this.a.alerts.push({ utc, text });
  }

  addLine(raw: string) {
    const line = raw.replace(/\r$/, '');
    if (!line.trim()) return;
    this.a.totalLines++;
    if (line.startsWith('#')) {
      if (this.a.header.length < 10) this.a.header.push(line.replace(/^#\s*/, ''));
      return;
    }
    const m = LINE_RE.exec(line);
    if (!m) {
      this.a.unparsedLines++;
      return;
    }
    const utc = Date.parse(m[1]);
    const cat = m[2];
    const msg = m[3];
    if (this.a.firstUtc === null || utc < this.a.firstUtc) this.a.firstUtc = utc;
    if (this.a.lastUtc === null || utc > this.a.lastUtc) this.a.lastUtc = utc;
    inc(this.a.categories, cat);

    switch (cat) {
      case 'RX':
        this.rx(utc, msg);
        break;
      case 'INAV':
      case 'INAV-SIMULATED':
        this.inav(utc, msg, cat === 'INAV-SIMULATED');
        break;
      case 'RAWX':
        this.a.rawxEpochs++;
        this.mark('rawx', utc);
        break;
      case 'OSNMA':
        this.osnma(utc, msg);
        break;
      case 'OSNMA-STATUS':
        this.status(utc, msg);
        break;
      case 'AUTH-PVT':
        this.authPvt(utc, msg);
        break;
      case 'SYS':
        if (/alert|fail|error|rejected|mismatch|tamper/i.test(msg)) this.alert(utc, msg);
        if (/Assisted OSNMA\] Connected/i.test(msg)) this.mark('assist', utc, msg);
        break;
    }
  }

  private ensureSv(prn: string): SvOsnmaSummary {
    if (!this.osnmaBySvMap[prn]) {
      this.osnmaBySvMap[prn] = { prn, inavPages: 0, tagsOk: 0, tagsFail: 0, ephOk: 0, maxCn0: null };
    }
    return this.osnmaBySvMap[prn];
  }

  private rx(utc: number, msg: string) {
    this.mark('rx', utc);
    const s = msg.trim();
    if (!s.startsWith('$')) return;
    const body = s.split('*')[0];
    const f = body.split(',');
    const type = f[0].slice(1);
    inc(this.a.nmeaTypes, type.length > 3 && !type.startsWith('P') ? type.slice(2) : type);
    if (type.endsWith('GGA') && f.length >= 10) {
      const q = Number(f[6]);
      inc(this.a.ggaQuality, String(Number.isFinite(q) ? q : '?'));
      const lat = nmeaLatLon(f[2], f[3]);
      const lon = nmeaLatLon(f[4], f[5]);
      if (q > 0 && lat !== null && lon !== null) {
        const gga = { lat, lon, alt: Number(f[9]), sats: Number(f[7]), quality: q };
        if (!this.a.firstGga) this.a.firstGga = { utc, ...gga };
        this.a.lastGga = gga;
        this.mark('gga', utc);
        const sec = Math.floor(utc / 1000);
        if (sec !== this.lastGgaSampleSec) {
          this.lastGgaSampleSec = sec;
          this.ggaTrack.push({ utc, ...gga });
        }
        const b = this.ensureSec(utc);
        if (Number.isFinite(gga.sats) && gga.sats > b.allSatsUsed) b.allSatsUsed = gga.sats;
      }
    } else if (type.endsWith('GSV') && f.length >= 4) {
      const talker = type.slice(0, 2);
      const constel: ConstellationType | null =
        talker === 'GA' ? 'galileo' :
        talker === 'GP' ? 'gps' :
        talker === 'GB' || talker === 'BD' ? 'beidou' :
        talker === 'GL' ? 'glonass' : null;
      if (!constel) return;
      const inView = Number(f[3]);
      if (Number.isFinite(inView) && inView >= 0) {
        const prev = this.constelMaxInView[constel];
        if (prev === null || inView > prev) this.constelMaxInView[constel] = inView;
        if (constel === 'galileo') {
          const b = this.ensureSec(utc);
          if (inView > b.galGsvInView) b.galGsvInView = inView;
        }
      }
      for (let i = 4; i + 3 < f.length; i += 4) {
        const svNum = Number(f[i]);
        if (!Number.isFinite(svNum) || svNum <= 0) continue;
        let prn = '';
        if (constel === 'galileo') prn = `E${String(svNum).padStart(2, '0')}`;
        else if (constel === 'gps') {
          if (svNum > 32) continue; // skip SBAS PRNs in GP talker
          prn = `G${String(svNum).padStart(2, '0')}`;
        } else if (constel === 'beidou') {
          prn = `C${String(svNum).padStart(2, '0')}`;
        } else if (constel === 'glonass') {
          const slot = svNum > 64 ? svNum - 64 : svNum;
          if (slot <= 0 || slot > 32) continue;
          prn = `R${String(slot).padStart(2, '0')}`;
        }
        if (!prn) continue;
        this.constelSets[constel].add(prn);
        if (constel === 'galileo') {
          const cn0 = Number(f[i + 3]);
          if (Number.isFinite(cn0) && cn0 > 0) {
            const sv = this.ensureSv(prn);
            if (sv.maxCn0 === null || cn0 > sv.maxCn0) sv.maxCn0 = cn0;
            const b = this.ensureSec(utc);
            if (cn0 >= 35) b.galGsvStrong += 1;
            if (b.maxGalCn0 === null || cn0 > b.maxGalCn0) b.maxGalCn0 = cn0;
          }
        }
      }
    }
  }

  private inav(utc: number, msg: string, simulated: boolean) {
    const io = this.a.inav;
    io.total++;
    if (simulated) io.simulated++;
    const m = /^E(\d{2})\s+(\S+)\s+WT(\d+)\s+CRC (OK|FAIL)/.exec(msg);
    if (!m) return;
    const prn = `E${m[1]}`;
    inc(io.bySv, prn);
    inc(io.byBand, m[2]);
    if (!simulated) {
      this.constelSets.galileo.add(prn);
      this.ensureSv(prn).inavPages++;
    }
    if (m[4] === 'OK') {
      io.crcOk++;
      if (!simulated) {
        (this.inavTimes[prn] ??= []).push(utc);
        const hex = msg.trim().split(/\s+/).pop() ?? '';
        this.ephemerides.addPage(Number(m[1]), hex);
      }
      if (!simulated && m[2].toUpperCase() === 'GAL_E1') this.mark('inav', utc, `${prn} WT${m[3]}`);
    } else io.crcFail++;
  }

  private osnma(utc: number, msg: string) {
    const kind = msg.split(':')[0].trim();
    inc(this.a.osnmaKinds, kind);
    switch (kind) {
      case 'KrootVerified':
        this.mark('kroot', utc, msg.slice(kind.length + 1).trim().split(' · ').slice(0, 2).join(' · '));
        break;
      case 'KrootRejected':
        if (this.a.krootRejections.length < 50) this.a.krootRejections.push(msg.slice(kind.length + 1).trim());
        this.alert(utc, msg);
        break;
      case 'TeslaKeyVerified':
        this.mark('tesla', utc);
        break;
      case 'TeslaKeyRejected':
        this.alert(utc, msg);
        break;
      case 'TagAuthenticated': {
        this.mark('tag', utc, msg.split(' · ')[1]);
        const sv = /·\s*(E\d{2})\s+ADKD/.exec(msg);
        if (sv) {
          this.svSet.add(sv[1]);
          this.constelSets.galileo.add(sv[1]);
          this.ensureSv(sv[1]).tagsOk++;
        }
        break;
      }
      case 'TagFailed': {
        if (this.a.tagFailures.length < 200) this.a.tagFailures.push({ utc, message: msg.slice(kind.length + 1).trim() });
        const sv = /\b(E\d{2})\b/.exec(msg);
        if (sv) {
          this.constelSets.galileo.add(sv[1]);
          this.ensureSv(sv[1]).tagsFail++;
        }
        this.alert(utc, msg);
        break;
      }
      case 'EphemerisAuthenticated': {
        this.mark('eph', utc, msg.split(' · ')[1]);
        const em = /\b(E\d{2}) IODnav \d+ toe (\d+)/.exec(msg);
        if (em) this.ephAuthEvents.push({ utc, prn: em[1], toe: Number(em[2]) });
        const sv = /\b(E\d{2})\b/.exec(msg);
        if (sv) {
          this.constelSets.galileo.add(sv[1]);
          this.ensureSv(sv[1]).ephOk++;
        }
        break;
      }
    }
  }

  private status(utc: number, msg: string) {
    const [status, ...rest] = msg.split(' · ');
    if (status === this.lastStatus) return;
    this.lastStatus = status;
    this.a.statusTransitions.push({ utc, status, details: rest.join(' · ') });
    const tier: 0 | 1 | 2 = /^AUTHENTICATED/i.test(status)
      ? 2
      : /I\/NAV RECEIVED/i.test(status)
        ? 1
        : 0;
    if (tier !== this.currentOsnmaTier || this.osnmaTierTransitions.length === 0) {
      this.currentOsnmaTier = tier;
      this.osnmaTierTransitions.push({ utc, tier });
    }
  }

  private authPvt(utc: number, msg: string) {
    const p = this.a.authPvt;
    if (msg.startsWith('NO FIX')) {
      const reason = msg.split(' · ')[1] ?? 'unknown';
      inc(p.noFixReasons, reason);
      this.noFixEvents.push({ utc, text: reason });
      return;
    }
    if (msg.startsWith('FIRST')) {
      this.mark('pvt', utc);
      return;
    }
    if (!msg.startsWith('FIX ')) return;
    const parts = msg.split(' · ');
    const [lat, lon, h] = parts[0].slice(4).split(',').map(Number);
    if (![lat, lon, h].every(Number.isFinite)) return;
    p.fixes++;
    this.mark('pvt', utc);
    this.fixes.push({ lat, lon, h });
    let svCount = 0;
    let hOffVal: number | null = null;
    for (const part of parts) {
      let mm: RegExpExecArray | null;
      if ((mm = /^(\d+) SVs/.exec(part))) {
        svCount = Number(mm[1]);
        this.sats.push(svCount);
      } else if ((mm = /^PDOP ([\d.]+)/.exec(part))) this.pdops.push(Number(mm[1]));
      else if ((mm = /^RMS ([\d.]+) m/.exec(part))) this.rmss.push(Number(mm[1]));
      else if ((mm = /^vs receiver: ([\d.]+) m horizontal, ([+-]?[\d.]+) m vertical/.exec(part))) {
        hOffVal = Number(mm[1]);
        this.hOff.push(hOffVal);
        this.vOff.push(Math.abs(Number(mm[2])));
      } else if ((mm = /excluded \(weak\/inconsistent\): (.+)$/.exec(part))) {
        mm[1].split(',').forEach((sv) => inc(p.excludedSvs, sv.trim()));
      }
    }
    // Labels from GnssPvtModels.cs: ModeLabel ("E1+E5b iono-free" / "E1 single-frequency, ...") and ConsistencyLabel.
    const mode = parts.find((x) => /^E1[ +]/.test(x)) ?? '';
    if (mode) inc(p.modes, mode);
    this.authFixList.push({ utc, lat, lon, h, svs: svCount, mode, hOff: hOffVal });
    const svList = /^\d+ SVs ([E\d,]+)/.exec(parts.find((x) => /^\d+ SVs/.test(x)) ?? '');
    const pdopMatch = /PDOP ([\d.]+)/.exec(msg);
    this.playbackFixes.push({
      utc,
      lat,
      lon,
      h,
      svids: svList ? svList[1].split(',') : [],
      cls: classifyFix(msg, pdopMatch ? Number(pdopMatch[1]) : null),
      hOff: hOffVal,
    });
    const b = this.ensureSec(utc);
    b.hasAuthFix = true;
    if (svCount > b.galAuthSvs) b.galAuthSvs = svCount;
    const cons = parts.find((x) => /residual check|no redundancy/.test(x));
    if (cons) {
      inc(p.consistency, cons);
      if (/FAILED/.test(cons)) this.alert(utc, `AUTH-PVT residual check FAILED · ${parts[0]}`);
    }
  }

  private buildPlayback(): PlaybackData | null {
    const a = this.a;
    if (a.firstUtc === null || a.lastUtc === null) return null;
    if (this.playbackFixes.length === 0 && this.ggaTrack.length === 0) return null;
    // One reference position is enough for azimuth/elevation: a few km of movement changes them by
    // less than a tenth of a degree for satellites 23 000 km away.
    const src = this.playbackFixes.length > 0
      ? this.playbackFixes.map((f) => ({ lat: f.lat, lon: f.lon, h: f.h }))
      : this.ggaTrack.map((g) => ({ lat: g.lat, lon: g.lon, h: g.alt }));
    const med = (v: number[]) => [...v].sort((x, y) => x - y)[Math.floor(v.length / 2)];
    const ref = { lat: med(src.map((x) => x.lat)), lon: med(src.map((x) => x.lon)), h: med(src.map((x) => x.h)) };
    return {
      startUtc: a.firstUtc,
      endUtc: a.lastUtc,
      fixes: this.playbackFixes,
      receiver: this.ggaTrack.map((g) => ({ utc: g.utc, lat: g.lat, lon: g.lon })),
      noFix: this.noFixEvents,
      osnmaStatus: a.statusTransitions.map((t) => ({ utc: t.utc, text: t.status })),
      ephAuth: this.ephAuthEvents,
      inavTimes: this.inavTimes,
      skyTracks: computeSkyTracks(this.ephemerides, ref, a.firstUtc, a.lastUtc, 10),
      skyReference: ref,
      ephemerisCount: this.ephemerides.count,
    };
  }

  finish(): LogAnalysis {
    const a = this.a;
    const p = a.authPvt;
    p.satCount = computeStats(this.sats);
    p.pdop = computeStats(this.pdops);
    p.rms = computeStats(this.rmss);
    p.horizontalOffset = computeStats(this.hOff);
    p.verticalOffset = computeStats(this.vOff);
    if (this.fixes.length > 0) {
      const n = this.fixes.length;
      const mean = {
        lat: this.fixes.reduce((s, f) => s + f.lat, 0) / n,
        lon: this.fixes.reduce((s, f) => s + f.lon, 0) / n,
        h: this.fixes.reduce((s, f) => s + f.h, 0) / n,
      };
      p.mean = mean;
      const mPerDegLat = 111_132.954;
      const mPerDegLon = 111_319.49 * Math.cos((mean.lat * Math.PI) / 180);
      p.scatter = computeStats(
        this.fixes.map((f) => Math.hypot((f.lat - mean.lat) * mPerDegLat, (f.lon - mean.lon) * mPerDegLon)),
      );
    }
    a.authenticatedSvs = [...this.svSet].sort();
    a.osnmaBySv = this.osnmaBySvMap;
    for (const c of CONSTELLATION_ORDER) {
      a.constellations[c] = {
        observedPrns: [...this.constelSets[c]].sort(),
        maxInView: this.constelMaxInView[c],
      };
    }

    // Compare observed satellites against Mission Planner SGP4 sky at the session's position and midpoint time
    const refPos = a.authPvt.mean ?? a.lastGga ?? a.firstGga;
    const refUtc =
      a.firstUtc !== null && a.lastUtc !== null
        ? Math.round((a.firstUtc + a.lastUtc) / 2)
        : a.firstUtc ?? a.firstGga?.utc ?? null;
    if (refPos && refUtc !== null) {
      const elevationMaskDeg = 10;
      const expectedAll = calculateSatellitesAtTime(
        refPos.lat,
        refPos.lon,
        new Date(refUtc),
        elevationMaskDeg,
        { galileo: true, gps: true, beidou: true, glonass: true }
      ).filter((s) => s.elevation >= elevationMaskDeg);

      const labels: Record<ConstellationType, string> = {
        galileo: 'Galileo',
        gps: 'GPS',
        beidou: 'BeiDou',
        glonass: 'GLONASS',
      };

      const expectedSvs: ExpectedSvSky[] = expectedAll.map((s) => ({
        prn: s.id,
        constellation: s.constellation,
        elevation: s.elevation,
        azimuth: s.azimuth,
        observed: this.constelSets[s.constellation].has(s.id),
        authenticated: this.svSet.has(s.id),
      }));

      a.skyComparison = {
        refUtc,
        lat: refPos.lat,
        lon: refPos.lon,
        elevationMaskDeg,
        expectedSvs,
        byConstellation: CONSTELLATION_ORDER.map((c) => {
          const observedSet = this.constelSets[c];
          const expectedForC = expectedAll.filter((s) => s.constellation === c);
          const missingSvs = expectedForC
            .filter((s) => !observedSet.has(s.id))
            .map((s) => ({ prn: s.id, elevation: s.elevation, azimuth: s.azimuth }))
            .sort((x, y) => y.elevation - x.elevation);
          return {
            constellation: c,
            label: labels[c],
            observedPrns: [...observedSet].sort(),
            maxInView: this.constelMaxInView[c],
            expectedPrns: expectedForC.map((s) => s.id).sort(),
            missingSvs,
          };
        }),
      };
    }

    // Downsample GGA track to at most ~2000 points for smooth browser rendering
    if (this.ggaTrack.length <= 2000) {
      a.ggaPoints = this.ggaTrack;
    } else {
      const step = Math.ceil(this.ggaTrack.length / 2000);
      a.ggaPoints = this.ggaTrack.filter((_, i) => i % step === 0 || i === this.ggaTrack.length - 1);
    }
    a.authFixPoints = this.authFixList;
    a.playback = this.buildPlayback();

    // Session durations
    const totalMs = a.firstUtc !== null && a.lastUtc !== null ? Math.max(0, a.lastUtc - a.firstUtc) : 0;
    const sumIntervals = (timestamps: number[], maxGapMs = 5000) => {
      if (timestamps.length === 0) return 0;
      let ms = 1000;
      for (let i = 1; i < timestamps.length; i++) {
        const dt = timestamps[i] - timestamps[i - 1];
        ms += dt > 0 && dt <= maxGapMs ? dt : 1000;
      }
      return ms;
    };
    let osnmaLiveMs = 0;
    if (a.lastUtc !== null) {
      for (let i = 0; i < this.osnmaTierTransitions.length; i++) {
        const cur = this.osnmaTierTransitions[i];
        if (cur.tier === 2) {
          const endUtc = i + 1 < this.osnmaTierTransitions.length ? this.osnmaTierTransitions[i + 1].utc : a.lastUtc;
          osnmaLiveMs += Math.max(0, endUtc - cur.utc);
        }
      }
    }
    a.durations = {
      totalMs,
      ggaFixMs: sumIntervals(this.ggaTrack.map((p) => p.utc)),
      osnmaLiveMs,
      authPvtFixMs: sumIntervals(this.authFixList.map((p) => p.utc)),
    };

    // Build timeline series (1-second resolution up to 3600s, adaptive step above)
    if (a.firstUtc !== null && a.lastUtc !== null) {
      const startSec = Math.floor(a.firstUtc / 1000);
      const endSec = Math.floor(a.lastUtc / 1000);
      const spanSec = Math.max(1, endSec - startSec + 1);
      const stepSec = spanSec <= 3600 ? 1 : Math.ceil(spanSec / 3600);
      const series: TimelineSample[] = [];
      let tIdx = 0;
      let curTier: 0 | 1 | 2 = 0;
      for (let sec = startSec; sec <= endSec; sec += stepSec) {
        const utc = sec * 1000;
        while (tIdx < this.osnmaTierTransitions.length && this.osnmaTierTransitions[tIdx].utc <= utc + stepSec * 1000 - 1) {
          curTier = this.osnmaTierTransitions[tIdx].tier;
          tIdx++;
        }
        let galGsvInView = 0;
        let galGsvStrong = 0;
        let galAuthSvs = 0;
        let allSatsUsed = 0;
        let maxGalCn0: number | null = null;
        let hasAuthFix = false;
        for (let s = sec; s < sec + stepSec; s++) {
          const b = this.secMap.get(s);
          if (!b) continue;
          if (b.galGsvInView > galGsvInView) galGsvInView = b.galGsvInView;
          if (b.galGsvStrong > galGsvStrong) galGsvStrong = b.galGsvStrong;
          if (b.galAuthSvs > galAuthSvs) galAuthSvs = b.galAuthSvs;
          if (b.allSatsUsed > allSatsUsed) allSatsUsed = b.allSatsUsed;
          if (b.maxGalCn0 !== null && (maxGalCn0 === null || b.maxGalCn0 > maxGalCn0)) maxGalCn0 = b.maxGalCn0;
          if (b.hasAuthFix) hasAuthFix = true;
        }
        const osnmaState: 0 | 1 | 2 | 3 = hasAuthFix ? 3 : curTier;
        series.push({ utc, galGsvInView, galGsvStrong, galAuthSvs, allSatsUsed, maxGalCn0, osnmaState });
      }
      a.timelineSeries = series;
    }

    const f = this.first;
    a.milestones = [
      { label: 'Log start', utc: a.firstUtc },
      { label: 'First receiver sentence', utc: f.rx?.utc ?? null },
      { label: 'First GGA position fix', utc: f.gga?.utc ?? null },
      { label: 'First live E1-B I/NAV page (CRC OK)', utc: f.inav?.utc ?? null, detail: f.inav?.detail },
      { label: 'Assisted OSNMA connected', utc: f.assist?.utc ?? null },
      { label: 'DSM-KROOT verified (ECDSA)', utc: f.kroot?.utc ?? null, detail: f.kroot?.detail },
      { label: 'First TESLA key verified', utc: f.tesla?.utc ?? null },
      { label: 'First tag authenticated', utc: f.tag?.utc ?? null, detail: f.tag?.detail },
      { label: 'First ephemeris authenticated', utc: f.eph?.utc ?? null, detail: f.eph?.detail },
      { label: 'First RAWX epoch', utc: f.rawx?.utc ?? null },
      { label: 'First OSNMA-authenticated position', utc: f.pvt?.utc ?? null },
      { label: 'Log end', utc: a.lastUtc },
    ];
    return a;
  }
}

export async function analyzeFile(file: File, onProgress?: (fraction: number) => void): Promise<LogAnalysis> {
  const analyzer = new LogAnalyzer(file.name);
  const reader = file.stream().pipeThrough(new TextDecoderStream()).getReader();
  let carry = '';
  let read = 0;
  let lastReport = 0;
  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;
    read += value.length;
    const chunk = carry + value;
    const lines = chunk.split('\n');
    carry = lines.pop() ?? '';
    for (const l of lines) analyzer.addLine(l);
    if (onProgress && read - lastReport > 2_000_000) {
      lastReport = read;
      onProgress(Math.min(1, read / Math.max(1, file.size)));
      await new Promise((r) => setTimeout(r, 0));
    }
  }
  if (carry) analyzer.addLine(carry);
  onProgress?.(1);
  return analyzer.finish();
}
