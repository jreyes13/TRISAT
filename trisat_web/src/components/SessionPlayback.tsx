import React, { useEffect, useMemo, useRef, useState } from 'react';
import { Lock, Map as MapIcon, Maximize2, Minus, Pause, Play, PlayCircle, Plus, RotateCcw } from 'lucide-react';
import { FixClass, PlaybackData, PlaybackFix, lastIndexAtOrBefore, utcToGstTow } from './playbackData';

const COLORS: Record<FixClass | 'receiver' | 'none', string> = {
  authenticated: '#10b981',
  approximate: '#f59e0b',
  'weak-geometry': '#f59e0b',
  ambiguous: '#f59e0b',
  inconsistent: '#ef4444',
  receiver: '#38bdf8',
  none: '#64748b',
};

const CLASS_LABEL: Record<FixClass, string> = {
  authenticated: 'Authenticated position',
  approximate: 'Authenticated data · approximate (weak signals)',
  'weak-geometry': 'Authenticated data · weak geometry (PDOP > 10)',
  ambiguous: 'Authenticated data · ambiguous (another satellite set also fits)',
  inconsistent: 'Not authenticated · ranges inconsistent',
};

const SPEEDS = [1, 10, 30, 60];
const FIX_HOLD_MS = 5_000; // a fix is "current" for this long (fixes arrive once per second)
const SEGMENT_GAP_MS = 15_000; // longer gaps break the track
const TRACKED_WINDOW_MS = 60_000;
const EPH_VALID_S = 4 * 3600;

const fmtUtc = (ms: number) => new Date(ms).toISOString().slice(11, 19) + 'Z';
const fmtElapsed = (ms: number) => {
  const s = Math.max(0, Math.round(ms / 1000));
  return `+${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
};

// ------------------------------------------------------------------ Web Mercator

const TILE = 256;
const worldX = (lon: number, z: number) => ((lon + 180) / 360) * TILE * 2 ** z;
const worldY = (lat: number, z: number) => {
  const r = (lat * Math.PI) / 180;
  return ((1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2) * TILE * 2 ** z;
};
const lonOf = (x: number, z: number) => (x / (TILE * 2 ** z)) * 360 - 180;
const latOf = (y: number, z: number) => (Math.atan(Math.sinh(Math.PI * (1 - (2 * y) / (TILE * 2 ** z)))) * 180) / Math.PI;
const MIN_ZOOM = 3;
const MAX_ZOOM = 19;

/** What the map shows: tile zoom level and the centre. */
interface MapView {
  z: number;
  lat: number;
  lon: number;
}
const metersPerPixel = (lat: number, z: number) => (156543.03392 * Math.cos((lat * Math.PI) / 180)) / 2 ** z;

interface Run {
  start: number;
  end: number;
  color: string;
}

function mergeRuns(items: { utc: number; color: string }[], holdMs: number): Run[] {
  const runs: Run[] = [];
  for (const it of items) {
    const last = runs[runs.length - 1];
    if (last && last.color === it.color && it.utc - last.end <= holdMs) last.end = it.utc + 1000;
    else runs.push({ start: it.utc, end: it.utc + 1000, color: it.color });
  }
  return runs;
}

const LockGlyph: React.FC<{ x: number; y: number; color: string }> = ({ x, y, color }) => (
  <g transform={`translate(${x}, ${y})`}>
    <path d="M -2.6 0 V -2.2 A 2.6 2.6 0 0 1 2.6 -2.2 V 0" fill="none" stroke={color} strokeWidth="1.3" />
    <rect x={-3.6} y={-0.4} width={7.2} height={5.6} rx={1} fill={color} />
  </g>
);

export const SessionPlayback: React.FC<{ pb: PlaybackData }> = ({ pb }) => {
  const duration = Math.max(1000, pb.endUtc - pb.startUtc);
  const [t, setT] = useState(pb.startUtc);
  const [playing, setPlaying] = useState(false);
  const [speed, setSpeed] = useState(30);
  const [showTiles, setShowTiles] = useState(true);
  const rafRef = useRef<number | null>(null);
  const lastFrame = useRef<number | null>(null);

  useEffect(() => {
    setT(pb.startUtc);
    setPlaying(false);
  }, [pb]);

  useEffect(() => {
    if (!playing) {
      lastFrame.current = null;
      return;
    }
    const step = (now: number) => {
      const prev = lastFrame.current ?? now;
      lastFrame.current = now;
      setT((cur) => {
        const next = cur + (now - prev) * speed;
        if (next >= pb.endUtc) {
          setPlaying(false);
          return pb.endUtc;
        }
        return next;
      });
      rafRef.current = requestAnimationFrame(step);
    };
    rafRef.current = requestAnimationFrame(step);
    return () => {
      if (rafRef.current !== null) cancelAnimationFrame(rafRef.current);
    };
  }, [playing, speed, pb.endUtc]);

  // ---------------------------------------------------------------- map geometry
  const W = 640;
  const H = 420;
  /** The view that frames the whole track; the user can zoom and pan from it. */
  const fitView = useMemo((): MapView | null => {
    const pts = [...pb.fixes.map((f) => [f.lat, f.lon]), ...pb.receiver.map((r) => [r.lat, r.lon])];
    if (pts.length === 0) return null;
    let minLat = Infinity, maxLat = -Infinity, minLon = Infinity, maxLon = -Infinity;
    for (const [la, lo] of pts) {
      minLat = Math.min(minLat, la);
      maxLat = Math.max(maxLat, la);
      minLon = Math.min(minLon, lo);
      maxLon = Math.max(maxLon, lo);
    }
    let z = 18;
    while (z > MIN_ZOOM) {
      const w = worldX(maxLon, z) - worldX(minLon, z);
      const h = worldY(minLat, z) - worldY(maxLat, z);
      if (w <= W * 0.82 && h <= H * 0.82) break;
      z--;
    }
    const cx = (worldX(minLon, z) + worldX(maxLon, z)) / 2;
    const cy = (worldY(minLat, z) + worldY(maxLat, z)) / 2;
    return { z, lat: latOf(cy, z), lon: lonOf(cx, z) };
  }, [pb]);
  const [userView, setUserView] = useState<MapView | null>(null);
  useEffect(() => setUserView(null), [pb]);
  const view = userView ?? fitView;

  const map = useMemo(() => {
    if (!view) return null;
    const { z } = view;
    const ox = worldX(view.lon, z) - W / 2;
    const oy = worldY(view.lat, z) - H / 2;
    const px = (lat: number, lon: number) => ({ x: worldX(lon, z) - ox, y: worldY(lat, z) - oy });
    const tiles: { key: string; x: number; y: number; url: string }[] = [];
    const n = 2 ** z;
    for (let tx = Math.floor(ox / TILE); tx <= Math.floor((ox + W) / TILE); tx++) {
      for (let ty = Math.floor(oy / TILE); ty <= Math.floor((oy + H) / TILE); ty++) {
        if (ty < 0 || ty >= n) continue;
        const wx = ((tx % n) + n) % n;
        tiles.push({ key: `${z}/${tx}/${ty}`, x: tx * TILE - ox, y: ty * TILE - oy, url: `https://tile.openstreetmap.org/${z}/${wx}/${ty}.png` });
      }
    }
    const mpp = metersPerPixel(view.lat, z);
    const nice = [1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000, 50000, 100000, 200000, 500000];
    const barM = nice.find((m) => m / mpp >= 70) ?? 500000;
    return { px, tiles, barM, barPx: barM / mpp, ox, oy, z };
  }, [view]);

  // ---------------------------------------------------------------- zoom and pan
  const mapSvgRef = useRef<SVGSVGElement | null>(null);
  const toViewBox = (clientX: number, clientY: number) => {
    const rect = mapSvgRef.current?.getBoundingClientRect();
    if (!rect || rect.width === 0) return { x: W / 2, y: H / 2, k: 1 };
    const k = W / rect.width;
    return { x: (clientX - rect.left) * k, y: (clientY - rect.top) * k, k };
  };
  /** Zooms by [steps] levels keeping the point (sx, sy) of the map where it is. */
  const zoomAt = (steps: number, sx = W / 2, sy = H / 2) => {
    if (!map || !view) return;
    const z2 = Math.min(MAX_ZOOM, Math.max(MIN_ZOOM, view.z + steps));
    if (z2 === view.z) return;
    const f = 2 ** (z2 - view.z);
    const px = (map.ox + sx) * f;
    const py = (map.oy + sy) * f;
    const cx = px - (sx - W / 2);
    const cy = py - (sy - H / 2);
    setUserView({ z: z2, lat: latOf(cy, z2), lon: lonOf(cx, z2) });
  };
  const panBy = (dx: number, dy: number) => {
    if (!view) return;
    const cx = worldX(view.lon, view.z) - dx;
    const cy = Math.min(TILE * 2 ** view.z, Math.max(0, worldY(view.lat, view.z) - dy));
    setUserView({ z: view.z, lat: latOf(cy, view.z), lon: lonOf(cx, view.z) });
  };
  // Mouse wheel: a non-passive listener, so the page does not scroll while zooming the map
  const wheelAcc = useRef(0);
  const zoomAtRef = useRef(zoomAt);
  zoomAtRef.current = zoomAt;
  useEffect(() => {
    const el = mapSvgRef.current;
    if (!el) return;
    const onWheel = (e: WheelEvent) => {
      e.preventDefault();
      wheelAcc.current += e.deltaY;
      if (Math.abs(wheelAcc.current) < 60) return;
      const rect = el.getBoundingClientRect();
      const k = W / rect.width;
      zoomAtRef.current(wheelAcc.current < 0 ? 1 : -1, (e.clientX - rect.left) * k, (e.clientY - rect.top) * k);
      wheelAcc.current = 0;
    };
    el.addEventListener('wheel', onWheel, { passive: false });
    return () => el.removeEventListener('wheel', onWheel);
  }, [map !== null]);
  // Drag with one pointer, pinch with two
  const pointers = useRef(new Map<number, { x: number; y: number }>());
  const pinchStart = useRef<number | null>(null);
  const [dragging, setDragging] = useState(false);
  const onPointerDown = (e: React.PointerEvent<SVGSVGElement>) => {
    e.currentTarget.setPointerCapture(e.pointerId);
    pointers.current.set(e.pointerId, { x: e.clientX, y: e.clientY });
    if (pointers.current.size === 2) {
      const [a, b] = [...pointers.current.values()];
      pinchStart.current = Math.hypot(a.x - b.x, a.y - b.y);
    }
    setDragging(true);
  };
  const onPointerMove = (e: React.PointerEvent<SVGSVGElement>) => {
    const prev = pointers.current.get(e.pointerId);
    if (!prev) return;
    pointers.current.set(e.pointerId, { x: e.clientX, y: e.clientY });
    if (pointers.current.size === 1) {
      const { k } = toViewBox(e.clientX, e.clientY);
      panBy((e.clientX - prev.x) * k, (e.clientY - prev.y) * k);
    } else if (pointers.current.size === 2 && pinchStart.current) {
      const [a, b] = [...pointers.current.values()];
      const d = Math.hypot(a.x - b.x, a.y - b.y);
      const ratio = d / pinchStart.current;
      if (ratio > 1.6 || ratio < 0.625) {
        const mid = toViewBox((a.x + b.x) / 2, (a.y + b.y) / 2);
        zoomAt(ratio > 1 ? 1 : -1, mid.x, mid.y);
        pinchStart.current = d;
      }
    }
  };
  const onPointerUp = (e: React.PointerEvent<SVGSVGElement>) => {
    pointers.current.delete(e.pointerId);
    if (pointers.current.size < 2) pinchStart.current = null;
    if (pointers.current.size === 0) setDragging(false);
  };

  const fixXY = useMemo(() => (map ? pb.fixes.map((f) => ({ ...f, ...map.px(f.lat, f.lon) })) : []), [map, pb]);
  const rxXY = useMemo(() => (map ? pb.receiver.map((r) => ({ ...r, ...map.px(r.lat, r.lon) })) : []), [map, pb]);

  const fixSegments = useMemo(() => {
    const segs: { x1: number; y1: number; x2: number; y2: number; color: string; utc: number }[] = [];
    for (let i = 1; i < fixXY.length; i++) {
      const a = fixXY[i - 1];
      const b = fixXY[i];
      if (b.utc - a.utc > SEGMENT_GAP_MS) continue;
      segs.push({ x1: a.x, y1: a.y, x2: b.x, y2: b.y, color: COLORS[b.cls], utc: b.utc });
    }
    return segs;
  }, [fixXY]);

  const rxPath = (upTo: number | null) => {
    let d = '';
    let prev: number | null = null;
    for (const p of rxXY) {
      if (upTo !== null && p.utc > upTo) break;
      d += `${prev === null || p.utc - prev > SEGMENT_GAP_MS ? 'M' : 'L'}${p.x.toFixed(1)},${p.y.toFixed(1)}`;
      prev = p.utc;
    }
    return d;
  };

  // ---------------------------------------------------------------- state at t
  const fixIdx = lastIndexAtOrBefore(pb.fixes, t);
  const lastFix: PlaybackFix | null = fixIdx >= 0 ? pb.fixes[fixIdx] : null;
  const fixActive = lastFix !== null && t - lastFix.utc <= FIX_HOLD_MS;
  let ball: { x: number; y: number } | null = null;
  if (fixIdx >= 0 && fixXY[fixIdx]) {
    const a = fixXY[fixIdx];
    const b = fixXY[fixIdx + 1];
    if (fixActive && b && b.utc - a.utc <= SEGMENT_GAP_MS) {
      const f = Math.min(1, Math.max(0, (t - a.utc) / (b.utc - a.utc)));
      ball = { x: a.x + (b.x - a.x) * f, y: a.y + (b.y - a.y) * f };
    } else ball = { x: a.x, y: a.y };
  }
  const rxIdx = lastIndexAtOrBefore(pb.receiver, t);
  const rxActive = rxIdx >= 0 && t - pb.receiver[rxIdx].utc <= FIX_HOLD_MS;
  const rxBall = rxIdx >= 0 && rxXY[rxIdx] ? rxXY[rxIdx] : null;

  const noFixIdx = lastIndexAtOrBefore(pb.noFix, t);
  const noFixReason = !fixActive && noFixIdx >= 0 && t - pb.noFix[noFixIdx].utc <= 30_000 ? pb.noFix[noFixIdx].text : null;
  const statusIdx = lastIndexAtOrBefore(pb.osnmaStatus, t);
  const osnmaStatus = statusIdx >= 0 ? pb.osnmaStatus[statusIdx].text : 'No OSNMA status yet';

  const towNow = utcToGstTow(t);
  const usedNow = new Set(fixActive && lastFix ? lastFix.svids : []);
  const authEphNow = new Set<string>();
  for (const e of pb.ephAuth) {
    if (e.utc > t) break;
    let dt = Math.abs(towNow - e.toe);
    if (dt > 302400) dt = 604800 - dt;
    if (dt <= EPH_VALID_S) authEphNow.add(e.prn);
  }
  const trackedNow = (prn: string) => {
    const times = pb.inavTimes[prn];
    if (!times) return false;
    let lo = 0;
    let hi = times.length - 1;
    let ans = -1;
    while (lo <= hi) {
      const mid = (lo + hi) >> 1;
      if (times[mid] <= t) {
        ans = mid;
        lo = mid + 1;
      } else hi = mid - 1;
    }
    return ans >= 0 && t - times[ans] <= TRACKED_WINDOW_MS;
  };

  // ---------------------------------------------------------------- timeline runs
  const runs = useMemo(() => {
    const pos = mergeRuns(pb.fixes.map((f) => ({ utc: f.utc, color: COLORS[f.cls] })), FIX_HOLD_MS);
    const rx = mergeRuns(pb.receiver.map((r) => ({ utc: r.utc, color: COLORS.receiver })), FIX_HOLD_MS);
    const osnma: Run[] = pb.osnmaStatus.map((s, i) => ({
      start: s.utc,
      end: pb.osnmaStatus[i + 1]?.utc ?? pb.endUtc,
      color: /^AUTHENTICATED/i.test(s.text) ? COLORS.authenticated : /I\/NAV RECEIVED/i.test(s.text) ? COLORS.approximate : '#334155',
    }));
    return { pos, rx, osnma };
  }, [pb]);

  const timelineRef = useRef<SVGSVGElement | null>(null);
  const seekFromEvent = (clientX: number) => {
    const el = timelineRef.current;
    if (!el) return;
    const rect = el.getBoundingClientRect();
    const f = Math.min(1, Math.max(0, (clientX - rect.left) / rect.width));
    setT(pb.startUtc + f * duration);
  };

  // ---------------------------------------------------------------- skyplot
  const S = 340;
  const C = S / 2;
  const R = 140;
  const skyXY = (el: number, az: number) => {
    const r = ((90 - Math.max(0, Math.min(90, el))) / 90) * R;
    const a = (az * Math.PI) / 180;
    return { x: C + r * Math.sin(a), y: C - r * Math.cos(a) };
  };
  const skyPrns = Object.keys(pb.skyTracks).sort();

  const TL_W = 1000;
  const xOf = (utc: number) => ((utc - pb.startUtc) / duration) * TL_W;
  const hasRx = pb.receiver.length > 0;
  const rows = [
    { label: 'Galileo OSNMA position', runs: runs.pos },
    { label: 'OSNMA status', runs: runs.osnma },
    ...(hasRx ? [{ label: 'Receiver position (not authenticated)', runs: runs.rx }] : []),
  ];

  return (
    <div className="bg-slate-900/80 border border-slate-800 rounded-2xl p-5 space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="text-xs font-bold uppercase tracking-wider text-slate-300 flex items-center gap-2">
          <PlayCircle className="w-4 h-4 text-cyan-400" />
          <span>Session Playback · Track &amp; Galileo Sky</span>
        </h3>
        <div className="flex flex-wrap items-center gap-1.5 text-[11px] font-mono">
          <button
            type="button"
            onClick={() => {
              if (t >= pb.endUtc) setT(pb.startUtc);
              setPlaying((p) => !p);
            }}
            className="px-2.5 py-1 rounded border border-cyan-500/60 text-cyan-200 hover:bg-cyan-500/10 flex items-center gap-1.5"
          >
            {playing ? <Pause className="w-3.5 h-3.5" /> : <Play className="w-3.5 h-3.5" />}
            {playing ? 'Pause' : 'Play'}
          </button>
          <button
            type="button"
            onClick={() => {
              setPlaying(false);
              setT(pb.startUtc);
            }}
            className="px-2 py-1 rounded border border-slate-700 text-slate-300 hover:border-cyan-400"
            title="Back to the start"
          >
            <RotateCcw className="w-3.5 h-3.5" />
          </button>
          {SPEEDS.map((s) => (
            <button
              key={s}
              type="button"
              onClick={() => setSpeed(s)}
              className={`px-2 py-1 rounded border ${speed === s ? 'border-cyan-400 text-cyan-200 bg-cyan-500/10' : 'border-slate-700 text-slate-400 hover:border-slate-500'}`}
            >
              ×{s}
            </button>
          ))}
          <button
            type="button"
            onClick={() => setShowTiles((v) => !v)}
            className={`px-2 py-1 rounded border flex items-center gap-1 ${showTiles ? 'border-slate-500 text-slate-200' : 'border-slate-700 text-slate-500'}`}
            title="OpenStreetMap background (the tile server sees the map area)"
          >
            <MapIcon className="w-3.5 h-3.5" /> Map
          </button>
        </div>
      </div>

      {/* Status at the current time */}
      <div className="grid grid-cols-1 md:grid-cols-3 gap-2 text-[11px]">
        <div className="rounded-lg bg-slate-950/60 border border-slate-800 px-3 py-2 font-mono">
          <div className="text-white text-sm font-bold">{fmtUtc(t)}</div>
          <div className="text-slate-400">
            {fmtElapsed(t - pb.startUtc)} of {fmtElapsed(duration)}
          </div>
        </div>
        <div className="rounded-lg bg-slate-950/60 border border-slate-800 px-3 py-2">
          {fixActive && lastFix ? (
            <>
              <div className="font-bold" style={{ color: COLORS[lastFix.cls] }}>
                {CLASS_LABEL[lastFix.cls]}
              </div>
              <div className="font-mono text-slate-300">
                {lastFix.svids.length} Galileo SVs {lastFix.svids.join(',')}
                {lastFix.hOff !== null ? ` · Δ receiver ${lastFix.hOff.toFixed(1)} m` : ''}
              </div>
            </>
          ) : (
            <>
              <div className="font-bold text-slate-300">No authenticated position</div>
              <div className="text-slate-400">{noFixReason ?? (rxActive ? 'Receiver position only (not authenticated)' : 'No position in the log at this time')}</div>
            </>
          )}
        </div>
        <div className="rounded-lg bg-slate-950/60 border border-slate-800 px-3 py-2">
          <div className="text-slate-400 uppercase tracking-wider text-[10px] font-bold">OSNMA</div>
          <div className={`font-mono ${/^AUTHENTICATED/i.test(osnmaStatus) ? 'text-emerald-300' : 'text-slate-200'}`}>{osnmaStatus}</div>
        </div>
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-[minmax(0,1.5fr)_minmax(0,1fr)] gap-4 items-center">
        {/* Map */}
        <div className="rounded-xl bg-slate-950/70 border border-slate-800/80 overflow-hidden relative">
          {map ? (
            <>
            <svg
              ref={mapSvgRef}
              viewBox={`0 0 ${W} ${H}`}
              className={`w-full h-auto block select-none ${dragging ? 'cursor-grabbing' : 'cursor-grab'}`}
              style={{ touchAction: 'none' }}
              onPointerDown={onPointerDown}
              onPointerMove={onPointerMove}
              onPointerUp={onPointerUp}
              onPointerCancel={onPointerUp}
              onDoubleClick={(e) => {
                const p = toViewBox(e.clientX, e.clientY);
                zoomAt(e.shiftKey ? -1 : 1, p.x, p.y);
              }}
            >
              <rect x={0} y={0} width={W} height={H} fill="#0b1220" />
              {showTiles &&
                map.tiles.map((tl) => (
                  <image key={tl.key} href={tl.url} x={tl.x} y={tl.y} width={TILE} height={TILE} style={{ filter: 'grayscale(0.6) brightness(0.55) contrast(1.1)' }} />
                ))}
              {/* Receiver track (not authenticated) */}
              {hasRx && (
                <>
                  <path d={rxPath(null)} fill="none" stroke={COLORS.receiver} strokeWidth="1.5" strokeOpacity="0.25" />
                  <path d={rxPath(t)} fill="none" stroke={COLORS.receiver} strokeWidth="2" strokeOpacity="0.9" />
                </>
              )}
              {/* Authenticated Galileo track */}
              {fixSegments.map((s, i) => (
                <line key={i} x1={s.x1} y1={s.y1} x2={s.x2} y2={s.y2} stroke={s.color} strokeWidth={3} strokeLinecap="round" strokeOpacity={s.utc <= t ? 0.95 : 0.22} />
              ))}
              {fixXY.map((f, i) =>
                i > 0 && f.utc - fixXY[i - 1].utc <= SEGMENT_GAP_MS ? null : (
                  <circle key={`p${i}`} cx={f.x} cy={f.y} r={2.5} fill={COLORS[f.cls]} fillOpacity={f.utc <= t ? 0.95 : 0.25} />
                ),
              )}
              {rxBall && (
                <circle cx={rxBall.x} cy={rxBall.y} r={5} fill={rxActive ? COLORS.receiver : 'none'} stroke={COLORS.receiver} strokeWidth="1.5" />
              )}
              {ball && (
                <g>
                  {fixActive && lastFix && <circle cx={ball.x} cy={ball.y} r={13} fill={COLORS[lastFix.cls]} fillOpacity="0.22" />}
                  <circle
                    cx={ball.x}
                    cy={ball.y}
                    r={7}
                    fill={fixActive && lastFix ? COLORS[lastFix.cls] : '#0f172a'}
                    stroke={fixActive && lastFix ? '#f8fafc' : COLORS.none}
                    strokeWidth="2"
                  />
                </g>
              )}
              {/* Scale bar */}
              <g transform={`translate(14, ${H - 16})`}>
                <rect x={-6} y={-16} width={map.barPx + 12} height={22} rx={4} fill="#020617" fillOpacity="0.7" />
                <line x1={0} y1={0} x2={map.barPx} y2={0} stroke="#e2e8f0" strokeWidth="2" />
                <text x={map.barPx / 2} y={-5} textAnchor="middle" fill="#e2e8f0" fontSize="10" fontFamily="monospace">
                  {map.barM >= 1000 ? `${map.barM / 1000} km` : `${map.barM} m`}
                </text>
              </g>
              {showTiles && (
                <text x={W - 6} y={H - 6} textAnchor="end" fill="#cbd5e1" fontSize="9" fontFamily="sans-serif">
                  © OpenStreetMap contributors
                </text>
              )}
            </svg>
            {/* Zoom controls */}
            <div className="absolute top-2 right-2 flex flex-col gap-1">
              {[
                { icon: <Plus className="w-4 h-4" />, title: 'Zoom in (mouse wheel, double click or pinch)', onClick: () => zoomAt(1), disabled: map.z >= MAX_ZOOM },
                { icon: <Minus className="w-4 h-4" />, title: 'Zoom out (mouse wheel, Shift + double click or pinch)', onClick: () => zoomAt(-1), disabled: map.z <= MIN_ZOOM },
                { icon: <Maximize2 className="w-3.5 h-3.5" />, title: 'Show the whole track', onClick: () => setUserView(null), disabled: userView === null },
              ].map((b, i) => (
                <button
                  key={i}
                  type="button"
                  title={b.title}
                  aria-label={b.title}
                  onClick={b.onClick}
                  disabled={b.disabled}
                  className="w-8 h-8 flex items-center justify-center rounded-md bg-slate-950/80 border border-slate-700 text-slate-200 hover:border-cyan-400 hover:text-cyan-200 disabled:opacity-40 disabled:hover:border-slate-700 disabled:hover:text-slate-200"
                >
                  {b.icon}
                </button>
              ))}
            </div>
            </>
          ) : (
            <p className="p-6 text-sm text-slate-400">No position in this log.</p>
          )}
        </div>

        {/* Skyplot */}
        <div className="rounded-xl bg-slate-950/70 border border-slate-800/80 overflow-hidden">
          {skyPrns.length > 0 ? (
            <svg viewBox={`0 0 ${S} ${S}`} className="w-full max-w-[380px] mx-auto h-auto block">
              {[0, 30, 60].map((el) => (
                <circle key={el} cx={C} cy={C} r={((90 - el) / 90) * R} fill="none" stroke={el === 0 ? '#334155' : '#1e293b'} />
              ))}
              <circle cx={C} cy={C} r={(80 / 90) * R} fill="none" stroke="#475569" strokeDasharray="3 3" />
              <line x1={C - R} y1={C} x2={C + R} y2={C} stroke="#1e293b" />
              <line x1={C} y1={C - R} x2={C} y2={C + R} stroke="#1e293b" />
              {[
                { l: 'N', x: C, y: C - R - 8 },
                { l: 'S', x: C, y: C + R + 15 },
                { l: 'E', x: C + R + 10, y: C + 4 },
                { l: 'W', x: C - R - 11, y: C + 4 },
              ].map((c) => (
                <text key={c.l} x={c.x} y={c.y} textAnchor="middle" fill="#94a3b8" fontSize="11" fontWeight="bold" fontFamily="monospace">
                  {c.l}
                </text>
              ))}
              {skyPrns.map((prn) => {
                const track = pb.skyTracks[prn];
                const full = track.filter((p) => p.el >= 0).map((p) => skyXY(p.el, p.az));
                const pastPts = track.filter((p) => p.utc <= t && p.el >= 0).map((p) => skyXY(p.el, p.az));
                const k = lastIndexAtOrBefore(track, t);
                const cur = k >= 0 ? track[k] : null;
                const used = usedNow.has(prn);
                const authEph = authEphNow.has(prn);
                const tracked = trackedNow(prn);
                const color = used || authEph ? COLORS.authenticated : tracked ? '#22d3ee' : COLORS.none;
                return (
                  <g key={prn}>
                    <polyline points={full.map((p) => `${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(' ')} fill="none" stroke="#475569" strokeWidth="1" strokeDasharray="2 3" strokeOpacity="0.6" />
                    <polyline points={pastPts.map((p) => `${p.x.toFixed(1)},${p.y.toFixed(1)}`).join(' ')} fill="none" stroke={color} strokeWidth="2" strokeOpacity="0.75" />
                    {cur && cur.el >= 0 && (() => {
                      const p = skyXY(cur.el, cur.az);
                      return (
                        <g>
                          <circle cx={p.x} cy={p.y} r={7} fill={used ? COLORS.authenticated : tracked ? '#0e7490' : '#0f172a'} stroke={color} strokeWidth={used ? 1.2 : 2} />
                          {(used || authEph) && <LockGlyph x={p.x} y={p.y - 1} color={used ? '#022c22' : COLORS.authenticated} />}
                          <text x={p.x + 10} y={p.y + 4} fill={used || authEph ? '#6ee7b7' : tracked ? '#a5f3fc' : '#94a3b8'} fontSize="10" fontFamily="monospace">
                            {prn}
                          </text>
                        </g>
                      );
                    })()}
                  </g>
                );
              })}
            </svg>
          ) : (
            <p className="p-6 text-sm text-slate-400">No Galileo ephemeris could be decoded from the I/NAV pages of this log.</p>
          )}
        </div>
      </div>

      {/* Timeline */}
      <div className="space-y-1">
        <svg
          ref={timelineRef}
          viewBox={`0 0 ${TL_W} ${rows.length * 16 + 6}`}
          preserveAspectRatio="none"
          className="w-full h-auto block cursor-pointer select-none rounded bg-slate-950/70 border border-slate-800"
          onMouseDown={(e) => {
            setPlaying(false);
            seekFromEvent(e.clientX);
          }}
          onMouseMove={(e) => {
            if (e.buttons === 1) seekFromEvent(e.clientX);
          }}
        >
          {rows.map((row, r) => (
            <g key={row.label}>
              {row.runs.map((run, i) => (
                <rect key={i} x={xOf(run.start)} y={r * 16 + 4} width={Math.max(1, xOf(run.end) - xOf(run.start))} height={11} fill={run.color} fillOpacity="0.85" />
              ))}
            </g>
          ))}
          <line x1={xOf(t)} y1={0} x2={xOf(t)} y2={rows.length * 16 + 6} stroke="#f8fafc" strokeWidth="2" />
        </svg>
        <input
          type="range"
          min={0}
          max={duration}
          step={1000}
          value={t - pb.startUtc}
          onChange={(e) => {
            setPlaying(false);
            setT(pb.startUtc + Number(e.target.value));
          }}
          className="w-full accent-cyan-400"
          aria-label="Playback time"
        />
        <div className="flex flex-wrap gap-x-4 gap-y-1 text-[10px] text-slate-400">
          {rows.map((row, r) => (
            <span key={row.label}>
              Row {r + 1}: {row.label}
            </span>
          ))}
        </div>
      </div>

      {/* Legend and provenance */}
      <div className="flex flex-wrap gap-x-4 gap-y-1 text-[11px] text-slate-300">
        <span className="flex items-center gap-1.5"><span className="w-3 h-1 rounded inline-block" style={{ background: COLORS.authenticated }} /> Authenticated position</span>
        <span className="flex items-center gap-1.5"><span className="w-3 h-1 rounded inline-block" style={{ background: COLORS.approximate }} /> Authenticated data, approximate or weak geometry</span>
        <span className="flex items-center gap-1.5"><span className="w-3 h-1 rounded inline-block" style={{ background: COLORS.inconsistent }} /> Ranges inconsistent</span>
        {hasRx && <span className="flex items-center gap-1.5"><span className="w-3 h-1 rounded inline-block" style={{ background: COLORS.receiver }} /> Receiver position, not authenticated</span>}
        <span className="flex items-center gap-1.5"><Lock className="w-3 h-3 text-emerald-400" /> Satellite with OSNMA-authenticated ephemeris (filled: used in the position now)</span>
        <span className="flex items-center gap-1.5"><span className="w-2.5 h-2.5 rounded-full inline-block bg-cyan-700 border border-cyan-300" /> I/NAV received, not authenticated</span>
        <span className="flex items-center gap-1.5"><span className="w-2.5 h-2.5 rounded-full inline-block border border-slate-500" /> Predicted from the broadcast ephemeris</span>
      </div>
      <p className="text-[11px] text-slate-400 leading-relaxed">
        The authenticated position is computed only from Galileo satellites whose navigation data OSNMA authenticated; the pseudoranges
        themselves are not cryptographically protected, so it is a position computed from authenticated navigation data. Gaps and weak
        stretches are shown as they are in the log. Satellite tracks: Galileo only, computed in the browser from the {pb.ephemerisCount}{' '}
        broadcast ephemeris set(s) decoded from this log's I/NAV pages (dashed: whole session; solid: up to the current time; dashed ring:
        10° elevation mask). Zoom the map with the + / − buttons, the mouse wheel, a double click or a pinch, and drag it to move.{showTiles ? ' Map background from tile.openstreetmap.org, which sees the map area; the log itself is never uploaded.' : ''}
      </p>
    </div>
  );
};
