import React, { useMemo, useState } from 'react';
import { Activity, Compass, MapPin, ZoomIn, ZoomOut } from 'lucide-react';
import { AuthFixPoint, GgaTrackPoint, SkyComparison, TimelineSample } from './logAnalysis';

const fmtUtcTime = (ms: number) => new Date(ms).toISOString().slice(11, 19) + 'Z';

const fmtOffset = (ms: number) => {
  const s = Math.max(0, Math.round(ms / 1000));
  const m = Math.floor(s / 60);
  const sec = s % 60;
  return `+${m}:${String(sec).padStart(2, '0')}`;
};

const STATE_META: Record<0 | 1 | 2 | 3, { label: string; color: string }> = {
  0: { label: 'No I/NAV', color: '#475569' },
  1: { label: 'I/NAV Unverified', color: '#f59e0b' },
  2: { label: 'OSNMA Live (No PVT Fix)', color: '#06b6d4' },
  3: { label: 'AUTH-PVT Fix Active', color: '#10b981' },
};

/**
 * Horizontally scrollable & zoomable time-series chart with an X-axis time slider.
 */
export const SessionTimelineChart: React.FC<{
  series: TimelineSample[];
  startUtc: number | null;
}> = ({ series, startUtc }) => {
  const [windowSec, setWindowSec] = useState<number>(0); // 0 = fit full session
  const [panFraction, setPanFraction] = useState<number>(0);
  const [hoverIdx, setHoverIdx] = useState<number | null>(null);

  const totalSpanSec = useMemo(() => {
    if (series.length < 2) return 0;
    return Math.max(1, Math.round((series[series.length - 1].utc - series[0].utc) / 1000));
  }, [series]);

  const effectiveWindowSec = windowSec === 0 || windowSec >= totalSpanSec ? totalSpanSec : windowSec;

  const visibleRange = useMemo(() => {
    if (series.length === 0) return { startIdx: 0, endIdx: 0, startMs: 0, endMs: 1 };
    const t0 = series[0].utc;
    const t1 = series[series.length - 1].utc;
    if (effectiveWindowSec >= totalSpanSec || totalSpanSec === 0) {
      return { startIdx: 0, endIdx: series.length - 1, startMs: t0, endMs: Math.max(t0 + 1000, t1) };
    }
    const maxOffsetMs = (totalSpanSec - effectiveWindowSec) * 1000;
    const winStartMs = t0 + panFraction * maxOffsetMs;
    const winEndMs = winStartMs + effectiveWindowSec * 1000;
    let sIdx = 0;
    let eIdx = series.length - 1;
    for (let i = 0; i < series.length; i++) {
      if (series[i].utc >= winStartMs) {
        sIdx = Math.max(0, i - 1);
        break;
      }
    }
    for (let i = sIdx; i < series.length; i++) {
      if (series[i].utc > winEndMs) {
        eIdx = i;
        break;
      }
    }
    return { startIdx: sIdx, endIdx: eIdx, startMs: winStartMs, endMs: winEndMs };
  }, [series, effectiveWindowSec, totalSpanSec, panFraction]);

  if (series.length < 2) {
    return null;
  }

  const W = 900;
  const H = 230;
  const padL = 38;
  const padR = 40;
  const padT = 26;
  const padB = 30;
  const plotW = W - padL - padR;
  const plotH = H - padT - padB;

  const maxSats = Math.max(
    6,
    ...series.map((s) => Math.max(s.galGsvInView, s.galAuthSvs, s.galGsvStrong))
  );
  const ySat = (v: number) => padT + plotH - (Math.min(v, maxSats) / maxSats) * plotH;
  const yCn0 = (v: number) => padT + plotH - (Math.max(0, Math.min(55, v)) / 55) * plotH;
  const xOf = (utc: number) =>
    padL + ((utc - visibleRange.startMs) / Math.max(1, visibleRange.endMs - visibleRange.startMs)) * plotW;

  const visible = series.slice(visibleRange.startIdx, visibleRange.endIdx + 1);

  const buildPath = (getter: (s: TimelineSample) => number | null) => {
    let d = '';
    for (const s of visible) {
      const val = getter(s);
      if (val === null) continue;
      const x = xOf(s.utc).toFixed(1);
      const y = (getter === cn0Getter ? yCn0(val) : ySat(val)).toFixed(1);
      d += d ? ` L ${x} ${y}` : `M ${x} ${y}`;
    }
    return d;
  };
  const cn0Getter = (s: TimelineSample) => s.maxGalCn0;

  const gsvPath = buildPath((s) => s.galGsvInView);
  const strongPath = buildPath((s) => s.galGsvStrong);
  const authPath = buildPath((s) => s.galAuthSvs);
  const cn0Path = buildPath(cn0Getter);

  const authArea =
    visible.length > 0
      ? `${authPath} L ${xOf(visible[visible.length - 1].utc).toFixed(1)} ${(padT + plotH).toFixed(1)} L ${xOf(visible[0].utc).toFixed(1)} ${(padT + plotH).toFixed(1)} Z`
      : '';

  // X-axis tick labels (5 ticks)
  const ticks = [0, 0.25, 0.5, 0.75, 1].map((f) => {
    const utc = visibleRange.startMs + f * (visibleRange.endMs - visibleRange.startMs);
    return { x: padL + f * plotW, utc };
  });

  const hovered = hoverIdx !== null && visible[hoverIdx] ? visible[hoverIdx] : null;
  const presets: { label: string; sec: number }[] = [
    { label: 'Full', sec: 0 },
    { label: '10 min', sec: 600 },
    { label: '5 min', sec: 300 },
    { label: '2 min', sec: 120 },
    { label: '1 min', sec: 60 },
  ];

  return (
    <div className="bg-slate-900/80 border border-slate-800 rounded-2xl p-5 space-y-3">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h3 className="text-xs font-bold uppercase tracking-wider text-slate-300 flex items-center gap-2">
          <Activity className="w-4 h-4 text-cyan-400" />
          <span>Session Timeline (Satellites, C/N0 &amp; OSNMA State)</span>
        </h3>
        <div className="flex flex-wrap items-center gap-1.5">
          {presets.map((p) => {
            const disabled = p.sec > 0 && p.sec >= totalSpanSec;
            const active = (p.sec === 0 && effectiveWindowSec === totalSpanSec) || windowSec === p.sec;
            return (
              <button
                key={p.label}
                type="button"
                disabled={disabled}
                onClick={() => {
                  setWindowSec(p.sec);
                  if (p.sec === 0) setPanFraction(0);
                }}
                className={`px-2 py-1 rounded text-[11px] font-mono transition ${
                  active
                    ? 'bg-cyan-500/20 text-cyan-300 border border-cyan-500/40'
                    : disabled
                      ? 'text-slate-600 border border-slate-800/60 cursor-not-allowed'
                      : 'text-slate-300 border border-slate-700 hover:border-cyan-500/40'
                }`}
              >
                {p.label}
              </button>
            );
          })}
        </div>
      </div>

      {/* Legend */}
      <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-[11px] text-slate-300">
        <span className="flex items-center gap-1.5">
          <span className="w-3 h-0.5 bg-cyan-400 inline-block" /> Galileo in GSV
        </span>
        <span className="flex items-center gap-1.5">
          <span className="w-3 h-0.5 bg-amber-400 inline-block" /> Galileo ≥ 35 dB-Hz
        </span>
        <span className="flex items-center gap-1.5">
          <span className="w-3 h-2 bg-emerald-500/40 border border-emerald-400 inline-block rounded-xs" /> AUTH-PVT SVs
        </span>
        <span className="flex items-center gap-1.5">
          <span className="w-3 h-0.5 bg-fuchsia-400 inline-block" /> Max Gal C/N0 (dB-Hz)
        </span>
        <span className="flex items-center gap-1.5">
          <span className="w-3 h-1.5 bg-emerald-500 inline-block rounded-xs" /> State bar (top)
        </span>
      </div>

      {/* SVG Plot */}
      <div className="relative w-full overflow-hidden rounded-xl bg-slate-950/70 border border-slate-800/80">
        <svg
          viewBox={`0 0 ${W} ${H}`}
          className="w-full h-auto block select-none"
          onMouseLeave={() => setHoverIdx(null)}
          onMouseMove={(e) => {
            const rect = e.currentTarget.getBoundingClientRect();
            const relX = ((e.clientX - rect.left) / rect.width) * W;
            const frac = Math.max(0, Math.min(1, (relX - padL) / plotW));
            const targetUtc = visibleRange.startMs + frac * (visibleRange.endMs - visibleRange.startMs);
            let best = 0;
            let bestDist = Infinity;
            for (let i = 0; i < visible.length; i++) {
              const d = Math.abs(visible[i].utc - targetUtc);
              if (d < bestDist) {
                bestDist = d;
                best = i;
              }
            }
            setHoverIdx(best);
          }}
        >
          <defs>
            <clipPath id="timeline-clip">
              <rect x={padL} y={padT - 12} width={plotW} height={plotH + 14} />
            </clipPath>
          </defs>

          {/* Horizontal grid + Y-axis labels (Satellites left, C/N0 right) */}
          {[0, 2, 4, 6, 8, 10, 12].filter((v) => v <= maxSats).map((v) => (
            <g key={v}>
              <line x1={padL} y1={ySat(v)} x2={padL + plotW} y2={ySat(v)} stroke="#1e293b" strokeWidth="1" />
              <text x={padL - 6} y={ySat(v) + 3} textAnchor="end" fill="#94a3b8" fontSize="9" fontFamily="monospace">
                {v}
              </text>
            </g>
          ))}
          <line
            x1={padL}
            y1={ySat(4)}
            x2={padL + plotW}
            y2={ySat(4)}
            stroke="#10b981"
            strokeOpacity="0.45"
            strokeDasharray="4 4"
          />

          {[20, 35, 50].map((c) => (
            <text
              key={c}
              x={padL + plotW + 6}
              y={yCn0(c) + 3}
              textAnchor="start"
              fill="#e879f9"
              fontSize="9"
              fontFamily="monospace"
            >
              {c}
            </text>
          ))}

          {/* Top OSNMA state strip */}
          <g clipPath="url(#timeline-clip)">
            {visible.map((s, i) => {
              const x1 = xOf(s.utc);
              const x2 = i + 1 < visible.length ? xOf(visible[i + 1].utc) : padL + plotW;
              return (
                <rect
                  key={s.utc}
                  x={x1}
                  y={8}
                  width={Math.max(1.5, x2 - x1)}
                  height={9}
                  fill={STATE_META[s.osnmaState].color}
                />
              );
            })}

            {authArea && <path d={authArea} fill="#10b981" fillOpacity="0.22" />}
            {gsvPath && <path d={gsvPath} fill="none" stroke="#22d3ee" strokeWidth="1.75" />}
            {strongPath && <path d={strongPath} fill="none" stroke="#fbbf24" strokeWidth="1.5" />}
            {authPath && <path d={authPath} fill="none" stroke="#10b981" strokeWidth="2" />}
            {cn0Path && <path d={cn0Path} fill="none" stroke="#e879f9" strokeWidth="1.3" strokeOpacity="0.85" />}

            {hovered && (
              <line
                x1={xOf(hovered.utc)}
                y1={8}
                x2={xOf(hovered.utc)}
                y2={padT + plotH}
                stroke="#f8fafc"
                strokeWidth="1"
                strokeDasharray="3 3"
              />
            )}
          </g>

          {/* X-axis ticks */}
          {ticks.map((t, i) => (
            <g key={i}>
              <line x1={t.x} y1={padT + plotH} x2={t.x} y2={padT + plotH + 4} stroke="#475569" />
              <text
                x={t.x}
                y={H - 8}
                textAnchor={i === 0 ? 'start' : i === ticks.length - 1 ? 'end' : 'middle'}
                fill="#94a3b8"
                fontSize="9.5"
                fontFamily="monospace"
              >
                {fmtUtcTime(t.utc)}
              </text>
            </g>
          ))}
        </svg>

        {hovered && (
          <div className="px-3 py-2 border-t border-slate-800 bg-slate-900/90 text-[11px] font-mono flex flex-wrap items-center gap-x-4 gap-y-1">
            <span className="text-white font-bold">
              {fmtUtcTime(hovered.utc)}
              {startUtc !== null ? ` (${fmtOffset(hovered.utc - startUtc)})` : ''}
            </span>
            <span style={{ color: STATE_META[hovered.osnmaState].color }}>
              ● {STATE_META[hovered.osnmaState].label}
            </span>
            <span className="text-cyan-300">Gal GSV: {hovered.galGsvInView}</span>
            <span className="text-amber-300">≥35 dB-Hz: {hovered.galGsvStrong}</span>
            <span className="text-emerald-300">AUTH-PVT SVs: {hovered.galAuthSvs}</span>
            <span className="text-fuchsia-300">
              Max C/N0: {hovered.maxGalCn0 !== null ? `${hovered.maxGalCn0} dB-Hz` : '--'}
            </span>
          </div>
        )}
      </div>

      {/* Horizontal X-axis scroll slider */}
      {effectiveWindowSec < totalSpanSec && (
        <div className="flex items-center gap-3 pt-1">
          <span className="text-[11px] font-mono text-slate-400 whitespace-nowrap">
            Scroll X ({fmtUtcTime(visibleRange.startMs)} → {fmtUtcTime(visibleRange.endMs)})
          </span>
          <input
            type="range"
            min={0}
            max={1000}
            value={Math.round(panFraction * 1000)}
            onChange={(e) => setPanFraction(Number(e.target.value) / 1000)}
            className="w-full accent-cyan-400 cursor-pointer"
          />
        </div>
      )}
    </div>
  );
};

/**
 * 2D local-meter scatter/trajectory plot: Receiver $GNGGA track + AUTH-PVT fixes.
 */
export const TrajectoryPlot: React.FC<{
  ggaPoints: GgaTrackPoint[];
  authFixPoints: AuthFixPoint[];
}> = ({ ggaPoints, authFixPoints }) => {
  const [zoomAuthOnly, setZoomAuthOnly] = useState(false);
  const [hoveredAuth, setHoveredAuth] = useState<AuthFixPoint | null>(null);

  const hasAuth = authFixPoints.length > 0;
  const hasGga = ggaPoints.length > 0;

  const proj = useMemo(() => {
    const base = zoomAuthOnly && hasAuth ? authFixPoints : [...ggaPoints, ...authFixPoints];
    if (base.length === 0) return null;
    const refLat = base.reduce((s, p) => s + p.lat, 0) / base.length;
    const refLon = base.reduce((s, p) => s + p.lon, 0) / base.length;
    const mLat = 111_132.954;
    const mLon = 111_319.49 * Math.cos((refLat * Math.PI) / 180);
    const toXY = (lat: number, lon: number) => ({
      x: (lon - refLon) * mLon,
      y: (lat - refLat) * mLat,
    });
    const ggaXY = ggaPoints.map((p) => ({ ...p, ...toXY(p.lat, p.lon) }));
    const authXY = authFixPoints.map((p) => ({ ...p, ...toXY(p.lat, p.lon) }));
    const scope = zoomAuthOnly && hasAuth ? authXY : [...ggaXY, ...authXY];
    let minX = Infinity, maxX = -Infinity, minY = Infinity, maxY = -Infinity;
    for (const p of scope) {
      if (p.x < minX) minX = p.x;
      if (p.x > maxX) maxX = p.x;
      if (p.y < minY) minY = p.y;
      if (p.y > maxY) maxY = p.y;
    }
    const span = Math.max(10, maxX - minX, maxY - minY);
    const cx = (minX + maxX) / 2;
    const cy = (minY + maxY) / 2;
    return { ggaXY, authXY, cx, cy, halfSpan: span * 0.58 };
  }, [ggaPoints, authFixPoints, zoomAuthOnly, hasAuth]);

  if (!hasGga && !hasAuth || !proj) return null;

  const S = 380;
  const pad = 26;
  const inner = S - pad * 2;
  const sx = (x: number) => pad + ((x - (proj.cx - proj.halfSpan)) / (proj.halfSpan * 2)) * inner;
  const sy = (y: number) => S - pad - ((y - (proj.cy - proj.halfSpan)) / (proj.halfSpan * 2)) * inner;

  const ggaPolyline = proj.ggaXY.map((p) => `${sx(p.x).toFixed(1)},${sy(p.y).toFixed(1)}`).join(' ');
  const fullMeters = proj.halfSpan * 2;
  const rawBar = fullMeters * 0.25;
  const niceSteps = [1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000];
  const barMeters = niceSteps.find((v) => v >= rawBar) ?? Math.round(rawBar);
  const barPx = (barMeters / fullMeters) * inner;

  return (
    <div className="bg-slate-900/80 border border-slate-800 rounded-2xl p-5 space-y-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="text-xs font-bold uppercase tracking-wider text-slate-300 flex items-center gap-2">
          <MapPin className="w-4 h-4 text-cyan-400" />
          <span>Position Track &amp; AUTH-PVT Scatter</span>
        </h3>
        {hasAuth && hasGga && (
          <button
            type="button"
            onClick={() => setZoomAuthOnly((v) => !v)}
            className="px-2.5 py-1 rounded text-[11px] font-mono border border-slate-700 text-slate-200 hover:border-cyan-400 flex items-center gap-1.5"
          >
            {zoomAuthOnly ? <ZoomOut className="w-3.5 h-3.5" /> : <ZoomIn className="w-3.5 h-3.5" />}
            {zoomAuthOnly ? 'Show full GGA track' : 'Zoom on AUTH-PVT'}
          </button>
        )}
      </div>

      <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-[11px] text-slate-300">
        <span className="flex items-center gap-1.5">
          <span className="w-3 h-0.5 bg-sky-400 inline-block" /> Receiver GGA ({ggaPoints.length})
        </span>
        <span className="flex items-center gap-1.5">
          <span className="w-2.5 h-2.5 rounded-full bg-emerald-400 inline-block" /> AUTH-PVT E1+E5b ({authFixPoints.filter((p) => p.mode.includes('iono-free')).length})
        </span>
        <span className="flex items-center gap-1.5">
          <span className="w-2.5 h-2.5 rounded-full bg-amber-400 inline-block" /> AUTH-PVT E1 ({authFixPoints.filter((p) => !p.mode.includes('iono-free')).length})
        </span>
      </div>

      <div className="rounded-xl bg-slate-950/70 border border-slate-800/80 overflow-hidden">
        <svg viewBox={`0 0 ${S} ${S}`} className="w-full max-w-[420px] mx-auto h-auto block">
          {/* Grid */}
          {[0.25, 0.5, 0.75].map((f) => (
            <g key={f}>
              <line x1={pad + f * inner} y1={pad} x2={pad + f * inner} y2={S - pad} stroke="#1e293b" strokeWidth="1" />
              <line x1={pad} y1={pad + f * inner} x2={S - pad} y2={pad + f * inner} stroke="#1e293b" strokeWidth="1" />
            </g>
          ))}
          <rect x={pad} y={pad} width={inner} height={inner} fill="none" stroke="#334155" strokeWidth="1" />

          {/* N indicator */}
          <text x={S - pad - 4} y={pad + 14} textAnchor="end" fill="#64748b" fontSize="10" fontFamily="monospace">
            N ↑
          </text>

          {/* GGA track */}
          {ggaPolyline && <polyline points={ggaPolyline} fill="none" stroke="#38bdf8" strokeWidth="1.5" strokeOpacity="0.7" />}
          {proj.ggaXY.length > 0 && (
            <>
              <circle cx={sx(proj.ggaXY[0].x)} cy={sy(proj.ggaXY[0].y)} r="4" fill="#38bdf8" stroke="#0f172a" strokeWidth="1" />
              <circle
                cx={sx(proj.ggaXY[proj.ggaXY.length - 1].x)}
                cy={sy(proj.ggaXY[proj.ggaXY.length - 1].y)}
                r="4"
                fill="#f43f5e"
                stroke="#0f172a"
                strokeWidth="1"
              />
            </>
          )}

          {/* AUTH-PVT points */}
          {proj.authXY.map((p, i) => (
            <circle
              key={i}
              cx={sx(p.x)}
              cy={sy(p.y)}
              r={hoveredAuth === p ? 5 : 3}
              fill={p.mode.includes('iono-free') ? '#10b981' : '#fbbf24'}
              fillOpacity="0.9"
              stroke="#020617"
              strokeWidth="0.6"
              className="cursor-pointer"
              onMouseEnter={() => setHoveredAuth(p)}
            />
          ))}

          {/* Scale bar */}
          <g transform={`translate(${pad + 8}, ${S - pad - 12})`}>
            <line x1={0} y1={0} x2={barPx} y2={0} stroke="#cbd5e1" strokeWidth="2" />
            <line x1={0} y1={-3} x2={0} y2={3} stroke="#cbd5e1" strokeWidth="1.5" />
            <line x1={barPx} y1={-3} x2={barPx} y2={3} stroke="#cbd5e1" strokeWidth="1.5" />
            <text x={barPx / 2} y={-5} textAnchor="middle" fill="#cbd5e1" fontSize="9.5" fontFamily="monospace">
              {barMeters} m
            </text>
          </g>
        </svg>

        {hoveredAuth && (
          <div className="px-3 py-1.5 border-t border-slate-800 bg-slate-900/90 text-[11px] font-mono text-slate-200 flex flex-wrap gap-x-3">
            <span className="text-emerald-300 font-bold">{fmtUtcTime(hoveredAuth.utc)}</span>
            <span>
              {hoveredAuth.lat.toFixed(6)}, {hoveredAuth.lon.toFixed(6)}
            </span>
            <span>{hoveredAuth.svs} SVs</span>
            <span>{hoveredAuth.mode}</span>
            {hoveredAuth.hOff !== null && <span>Δ {hoveredAuth.hOff.toFixed(1)} m</span>}
          </div>
        )}
      </div>
    </div>
  );
};

/**
 * Polar skyplot showing SGP4 expected satellites vs observed & OSNMA-authenticated SVs.
 */
export const LogSkyplot: React.FC<{ sky: SkyComparison | null }> = ({ sky }) => {
  const [galOnly, setGalOnly] = useState(true);
  if (!sky || sky.expectedSvs.length === 0) return null;

  const svs = galOnly ? sky.expectedSvs.filter((s) => s.constellation === 'galileo') : sky.expectedSvs;
  const S = 380;
  const cx = S / 2;
  const cy = S / 2;
  const R = 148;

  const pos = (el: number, az: number) => {
    const r = ((90 - Math.max(0, Math.min(90, el))) / 90) * R;
    const rad = (az * Math.PI) / 180;
    return { x: cx + r * Math.sin(rad), y: cy - r * Math.cos(rad) };
  };

  return (
    <div className="bg-slate-900/80 border border-slate-800 rounded-2xl p-5 space-y-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="text-xs font-bold uppercase tracking-wider text-slate-300 flex items-center gap-2">
          <Compass className="w-4 h-4 text-cyan-400" />
          <span>Skyplot (Expected vs Tracked)</span>
        </h3>
        <button
          type="button"
          onClick={() => setGalOnly((v) => !v)}
          className="px-2.5 py-1 rounded text-[11px] font-mono border border-slate-700 text-slate-200 hover:border-cyan-400"
        >
          {galOnly ? 'Show all constellations' : 'Galileo only'}
        </button>
      </div>

      <div className="flex flex-wrap items-center gap-x-4 gap-y-1 text-[11px] text-slate-300">
        <span className="flex items-center gap-1.5">
          <span className="w-2.5 h-2.5 rounded-full bg-emerald-400 inline-block" /> Authenticated
        </span>
        <span className="flex items-center gap-1.5">
          <span className="w-2.5 h-2.5 rounded-full bg-cyan-400 inline-block" /> Tracked
        </span>
        <span className="flex items-center gap-1.5">
          <span className="w-2.5 h-2.5 rounded-full border-2 border-amber-400 inline-block" /> Expected, not seen
        </span>
      </div>

      <div className="rounded-xl bg-slate-950/70 border border-slate-800/80 overflow-hidden">
        <svg viewBox={`0 0 ${S} ${S}`} className="w-full max-w-[380px] mx-auto h-auto block">
          {[0, 30, 60].map((el) => (
            <circle
              key={el}
              cx={cx}
              cy={cy}
              r={((90 - el) / 90) * R}
              fill="none"
              stroke={el === 0 ? '#334155' : '#1e293b'}
              strokeWidth="1"
            />
          ))}
          <line x1={cx - R} y1={cy} x2={cx + R} y2={cy} stroke="#1e293b" />
          <line x1={cx} y1={cy - R} x2={cx} y2={cy + R} stroke="#1e293b" />

          {[
            { l: 'N', x: cx, y: cy - R - 10 },
            { l: 'S', x: cx, y: cy + R + 16 },
            { l: 'E', x: cx + R + 12, y: cy + 4 },
            { l: 'W', x: cx - R - 14, y: cy + 4 },
          ].map((c) => (
            <text key={c.l} x={c.x} y={c.y} textAnchor="middle" fill="#94a3b8" fontSize="11" fontWeight="bold" fontFamily="monospace">
              {c.l}
            </text>
          ))}

          {svs.map((s) => {
            const { x, y } = pos(s.elevation, s.azimuth);
            const isGal = s.constellation === 'galileo';
            const fill = s.authenticated ? '#10b981' : s.observed ? (isGal ? '#22d3ee' : '#64748b') : 'none';
            const stroke = !s.observed ? '#f59e0b' : '#020617';
            return (
              <g key={s.prn}>
                <circle
                  cx={x}
                  cy={y}
                  r={isGal ? 6 : 4}
                  fill={fill}
                  stroke={stroke}
                  strokeWidth={!s.observed ? 1.8 : 1}
                  strokeDasharray={!s.observed ? '2 1.5' : undefined}
                />
                <text
                  x={x + 8}
                  y={y + 3}
                  fill={!s.observed ? '#fbbf24' : s.authenticated ? '#6ee7b7' : '#cbd5e1'}
                  fontSize={isGal ? '10' : '8.5'}
                  fontFamily="monospace"
                >
                  {s.prn}
                </text>
              </g>
            );
          })}
        </svg>
      </div>
    </div>
  );
};
