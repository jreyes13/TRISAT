import React, { useCallback, useState } from 'react';
import { FileSearch, Upload, ShieldCheck, ShieldAlert, ShieldQuestion, Clock, Lock, Satellite, MapPin, AlertTriangle, Compass, EyeOff } from 'lucide-react';
import { analyzeFile, CONSTELLATION_ORDER, LogAnalysis, Stats } from './logAnalysis';
import { LogSkyplot, SessionTimelineChart, TrajectoryPlot } from './LogCharts';
import { SessionPlayback } from './SessionPlayback';

const fmtUtc = (ms: number | null) => (ms === null ? '--' : new Date(ms).toISOString().replace('T', ' ').replace(/\.\d+Z$/, 'Z'));

const fmtDuration = (ms: number) => {
  const s = Math.round(ms / 1000);
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const sec = s % 60;
  return h > 0 ? `${h} h ${m} min` : m > 0 ? `${m} min ${sec} s` : `${sec} s`;
};

const n1 = (v: number) => v.toFixed(1);

const Card: React.FC<{ title: string; icon: React.ReactNode; children: React.ReactNode; className?: string }> = ({
  title,
  icon,
  children,
  className = '',
}) => (
  <div className={`bg-slate-900/80 border border-slate-800 rounded-2xl p-5 space-y-3 ${className}`}>
    <h3 className="text-xs font-bold uppercase tracking-wider text-slate-300 flex items-center gap-2">
      {icon}
      <span>{title}</span>
    </h3>
    {children}
  </div>
);

const KeyValue: React.FC<{ rows: [string, React.ReactNode][] }> = ({ rows }) => (
  <table className="w-full text-xs">
    <tbody>
      {rows.map(([k, v]) => (
        <tr key={k} className="border-b border-slate-800/60 last:border-0">
          <td className="py-1.5 pr-3 text-slate-400 align-top">{k}</td>
          <td className="py-1.5 text-white font-mono text-right break-all">{v}</td>
        </tr>
      ))}
    </tbody>
  </table>
);

const Counts: React.FC<{ data: Record<string, number>; limit?: number; empty?: string }> = ({ data, limit = 12, empty = 'none' }) => {
  const entries = Object.entries(data).sort((a, b) => b[1] - a[1]);
  if (entries.length === 0) return <p className="text-xs text-slate-500">{empty}</p>;
  return (
    <KeyValue rows={entries.slice(0, limit).map(([k, v]) => [k, v.toLocaleString('en-US')] as [string, React.ReactNode])} />
  );
};

const statsRow = (label: string, s: Stats | null, unit: string): [string, React.ReactNode] => [
  label,
  s ? `mean ${n1(s.mean)} · median ${n1(s.median)} · p95 ${n1(s.p95)} · max ${n1(s.max)} ${unit}` : '--',
];

type Verdict = { tone: 'ok' | 'bad' | 'warn' | 'none'; title: string; text: string };

function verdictOf(a: LogAnalysis): Verdict {
  const k = a.osnmaKinds;
  const tagsOk = k.TagAuthenticated ?? 0;
  const tagsFailed = k.TagFailed ?? 0;
  const krootOk = k.KrootVerified ?? 0;
  if (a.inav.simulated > 0 && a.inav.simulated === a.inav.total)
    return { tone: 'warn', title: 'SIMULATED DATA', text: 'Every I/NAV page in this log comes from the simulator. Nothing here is authenticated.' };
  if (tagsFailed > 0)
    return {
      tone: 'bad',
      title: 'OSNMA TAG FAILURES',
      text: `${tagsFailed} tag(s) failed verification against a verified TESLA key (${tagsOk} authenticated). Check the failures below: this can mean tampered navigation data or a decoding problem.`,
    };
  if (tagsOk > 0 && krootOk > 0)
    return {
      tone: 'ok',
      title: 'AUTHENTICATED (OSNMA)',
      text: `DSM-KROOT verified with the local public key and ${tagsOk.toLocaleString('en-US')} tags authenticated, none failed.`,
    };
  if (a.inav.total > 0)
    return {
      tone: 'none',
      title: 'NOT AUTHENTICATED',
      text:
        krootOk === 0
          ? 'Galileo I/NAV pages were received but no DSM-KROOT was verified (missing OSNMA keys, too short a session, or an incomplete DSM).'
          : 'The KROOT was verified but no tag was authenticated yet.',
    };
  return { tone: 'none', title: 'NO GALILEO I/NAV', text: 'The log contains no Galileo I/NAV pages, so OSNMA could not run.' };
}

const verdictStyle: Record<Verdict['tone'], string> = {
  ok: 'border-emerald-500/40 bg-emerald-500/10 text-emerald-300',
  bad: 'border-rose-500/40 bg-rose-500/10 text-rose-300',
  warn: 'border-amber-500/40 bg-amber-500/10 text-amber-300',
  none: 'border-slate-700 bg-slate-800/40 text-slate-300',
};

export const LogAnalyzerPanel: React.FC = () => {
  const [result, setResult] = useState<LogAnalysis | null>(null);
  const [progress, setProgress] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [dragOver, setDragOver] = useState(false);

  const handleFile = useCallback(async (file: File | undefined) => {
    if (!file) return;
    setError(null);
    setResult(null);
    setProgress(0);
    try {
      const r = await analyzeFile(file, setProgress);
      if (r.totalLines - r.header.length - r.unparsedLines === 0)
        setError('No TRISAT log lines found. Expected lines like "2026-12-08T08:05:08.123Z [RX] $GNGGA,...".');
      else setResult(r);
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setProgress(null);
    }
  }, []);

  const a = result;
  const v = a ? verdictOf(a) : null;
  const start = a?.firstUtc ?? null;

  return (
    <div className="space-y-6">
      <div className="bg-slate-900/90 border border-slate-800 rounded-2xl p-6 lg:p-8 space-y-4">
        <div className="space-y-2 max-w-3xl">
          <h2 className="text-2xl font-extrabold text-white tracking-tight flex items-center gap-3">
            <FileSearch className="w-6 h-6 text-cyan-400" />
            Session Log Analyzer
          </h2>
          <p className="text-sm text-slate-300 leading-relaxed">
            Open a TRISAT session log (<code>YYYYMMDD_HHMMSS_TRISAT.log</code> from <code>Documents\TRISAT\Logs</code>) to see how
            long OSNMA took to authenticate, which satellites were authenticated, any tag failures and the quality of the
            OSNMA-authenticated position.
          </p>
          <p className="text-xs text-emerald-300/90 flex items-center gap-2">
            <Lock className="w-3.5 h-3.5" />
            The file is analysed in your browser and is never uploaded to the server.
          </p>
        </div>

        <label
          onDragOver={(e) => {
            e.preventDefault();
            setDragOver(true);
          }}
          onDragLeave={() => setDragOver(false)}
          onDrop={(e) => {
            e.preventDefault();
            setDragOver(false);
            void handleFile(e.dataTransfer.files[0]);
          }}
          className={`flex flex-col items-center justify-center gap-2 p-8 rounded-xl border-2 border-dashed cursor-pointer transition ${
            dragOver ? 'border-cyan-400 bg-cyan-500/10' : 'border-slate-700 hover:border-cyan-500/60 bg-slate-950/40'
          }`}
        >
          <Upload className="w-6 h-6 text-cyan-400" />
          <span className="text-sm text-white font-semibold">Drop a .log file here or click to choose one</span>
          <span className="text-[11px] text-slate-500">Large logs (hundreds of MB) are read in streaming mode.</span>
          <input type="file" accept=".log,.txt,text/plain" className="hidden" onChange={(e) => void handleFile(e.target.files?.[0])} />
        </label>

        {progress !== null && (
          <div className="h-2 rounded-full bg-slate-800 overflow-hidden">
            <div className="h-full bg-cyan-500 transition-all" style={{ width: `${Math.round(progress * 100)}%` }} />
          </div>
        )}
        {error && <p className="text-sm text-rose-300">{error}</p>}
      </div>

      {a && v && (
        <>
          <div className={`rounded-2xl border p-5 flex items-start gap-4 ${verdictStyle[v.tone]}`}>
            {v.tone === 'ok' ? (
              <ShieldCheck className="w-7 h-7 shrink-0" />
            ) : v.tone === 'bad' ? (
              <ShieldAlert className="w-7 h-7 shrink-0" />
            ) : (
              <ShieldQuestion className="w-7 h-7 shrink-0" />
            )}
            <div className="space-y-1">
              <p className="font-extrabold tracking-wide">{v.title}</p>
              <p className="text-sm">{v.text}</p>
              <p className="text-[11px] opacity-80">
                {a.fileName} · {a.totalLines.toLocaleString('en-US')} lines
                {a.firstUtc !== null && a.lastUtc !== null ? ` · ${fmtDuration(a.lastUtc - a.firstUtc)}` : ''}
                {a.header[0] ? ` · ${a.header[0]}` : ''}
              </p>
            </div>
          </div>

          {/* Session Story: App Start, Position Timing & Constellation Counts (Galileo first) */}
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-4 gap-4">
            <div className="bg-slate-900/80 border border-slate-800 rounded-2xl p-4 space-y-1">
              <p className="text-[11px] font-bold uppercase tracking-wider text-slate-400">App / Log Started</p>
              <p className="text-sm font-mono font-bold text-white">{fmtUtc(a.firstUtc)}</p>
              <p className="text-[11px] text-slate-400">
                {a.firstUtc !== null && a.lastUtc !== null
                  ? `Duration: ${fmtDuration(a.lastUtc - a.firstUtc)} (ended ${fmtUtc(a.lastUtc)})`
                  : 'Single timestamp'}
              </p>
            </div>

            <div className="bg-slate-900/80 border border-slate-800 rounded-2xl p-4 space-y-1">
              <p className="text-[11px] font-bold uppercase tracking-wider text-slate-400">First Receiver Fix (GGA)</p>
              <p className="text-sm font-mono font-bold text-white">
                {a.firstGga ? fmtUtc(a.firstGga.utc) : 'Not reached'}
              </p>
              <p className="text-[11px] text-slate-400">
                {a.firstGga && start !== null
                  ? `+${fmtDuration(a.firstGga.utc - start)} after start · ${a.firstGga.lat.toFixed(4)}, ${a.firstGga.lon.toFixed(4)}`
                  : 'No valid GGA fix in log'}
              </p>
            </div>

            <div className="bg-slate-900/80 border border-slate-800 rounded-2xl p-4 space-y-1">
              <p className="text-[11px] font-bold uppercase tracking-wider text-slate-400">Authenticated Galileo Fix</p>
              {(() => {
                const pvtMs = a.milestones.find((m) => m.label === 'First OSNMA-authenticated position')?.utc ?? null;
                return (
                  <>
                    <p className={`text-sm font-mono font-bold ${pvtMs !== null ? 'text-emerald-300' : 'text-slate-400'}`}>
                      {pvtMs !== null ? fmtUtc(pvtMs) : 'Not reached'}
                    </p>
                    <p className="text-[11px] text-slate-400">
                      {pvtMs !== null && start !== null
                        ? `+${fmtDuration(pvtMs - start)} after start · ${a.authPvt.fixes.toLocaleString('en-US')} fix(es)`
                        : Object.keys(a.authPvt.noFixReasons)[0]
                          ? `Top reason: ${Object.entries(a.authPvt.noFixReasons).sort((x, y) => y[1] - x[1])[0][0]}`
                          : 'Needs ≥ 4 OSNMA-verified SVs + RAWX'}
                    </p>
                    <p className="text-[11px] text-emerald-300/90 font-mono">
                      OSNMA live: {fmtDuration(a.durations.osnmaLiveMs)} · AUTH-PVT: {fmtDuration(a.durations.authPvtFixMs)}
                    </p>
                  </>
                );
              })()}
            </div>

            <div className="bg-slate-900/80 border border-slate-800 rounded-2xl p-4 space-y-1">
              <p className="text-[11px] font-bold uppercase tracking-wider text-slate-400">Observed Constellations</p>
              <p className="text-xs font-mono text-white leading-relaxed">
                <span className="text-cyan-300 font-bold">GAL {a.constellations.galileo.observedPrns.length}</span>
                {' · '}GPS {a.constellations.gps.observedPrns.length}
                {' · '}BDS {a.constellations.beidou.observedPrns.length}
                {' · '}GLO {a.constellations.glonass.observedPrns.length}
              </p>
              <p className="text-[11px] text-slate-400">
                Unique PRNs seen in NMEA GSV / I/NAV / OSNMA
              </p>
            </div>
          </div>

          {/* Interactive Horizontally-Scrollable Timeline */}
          <SessionTimelineChart series={a.timelineSeries} startUtc={a.firstUtc} />

          {/* Session playback: track over time and Galileo sky tracks from the log's own ephemerides */}
          {a.playback && <SessionPlayback pb={a.playback} />}

          {/* Trajectory Plot & Skyplot */}
          {(a.ggaPoints.length > 0 || a.authFixPoints.length > 0 || (a.skyComparison && a.skyComparison.expectedSvs.length > 0)) && (
            <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
              <TrajectoryPlot ggaPoints={a.ggaPoints} authFixPoints={a.authFixPoints} />
              <LogSkyplot sky={a.skyComparison} />
            </div>
          )}

          {/* Constellation Breakdown & Mission Planner Sky Comparison (Galileo first) */}
          <Card
            title="Constellations & Mission Planner Sky Comparison"
            icon={<Compass className="w-4 h-4 text-cyan-400" />}
          >
            {a.skyComparison ? (
              <p className="text-xs text-slate-400">
                Compared against SGP4 Mission Planner sky (bundled CelesTrak TLE cache,{' '}
                <span className="font-mono text-slate-300">{a.skyComparison.elevationMaskDeg}°</span> elevation mask) at{' '}
                <span className="font-mono text-slate-300">
                  {a.skyComparison.lat.toFixed(4)}, {a.skyComparison.lon.toFixed(4)}
                </span>{' '}
                and <span className="font-mono text-slate-300">{fmtUtc(a.skyComparison.refUtc)}</span>.
              </p>
            ) : (
              <p className="text-xs text-slate-400">
                No position fix (GGA or AUTH-PVT) found in this log, so Mission Planner sky comparison is unavailable.
              </p>
            )}

            <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-4 gap-4 pt-1">
              {CONSTELLATION_ORDER.map((c) => {
                const obs = a.constellations[c];
                const cmp = a.skyComparison?.byConstellation.find((x) => x.constellation === c);
                const labelMap = { galileo: 'Galileo (E)', gps: 'GPS (G)', beidou: 'BeiDou (C)', glonass: 'GLONASS (R)' };
                const isGal = c === 'galileo';
                return (
                  <div
                    key={c}
                    className={`rounded-xl border p-3.5 space-y-2 ${
                      isGal ? 'border-cyan-500/40 bg-cyan-950/20' : 'border-slate-800 bg-slate-950/50'
                    }`}
                  >
                    <div className="flex items-center justify-between">
                      <span className={`text-xs font-bold ${isGal ? 'text-cyan-300' : 'text-white'}`}>
                        {labelMap[c]}
                      </span>
                      <span className="text-[11px] font-mono text-slate-400">
                        {obs.observedPrns.length}
                        {cmp ? ` / ${cmp.expectedPrns.length} exp.` : ' seen'}
                      </span>
                    </div>

                    <div className="text-[11px] font-mono text-slate-300 break-words">
                      <span className="text-slate-500">Seen: </span>
                      {obs.observedPrns.length > 0 ? obs.observedPrns.join(' ') : 'none'}
                    </div>

                    {obs.maxInView !== null && (
                      <div className="text-[10px] text-slate-400">
                        Max simultaneous in GSV: <span className="font-mono text-slate-200">{obs.maxInView}</span>
                      </div>
                    )}

                    {cmp && (
                      <div className="pt-1 border-t border-slate-800/80">
                        {cmp.missingSvs.length === 0 ? (
                          <p className="text-[11px] text-emerald-400">All expected SVs observed.</p>
                        ) : (
                          <div className="space-y-1">
                            <p className="text-[11px] text-amber-300 flex items-center gap-1">
                              <EyeOff className="w-3 h-3 shrink-0" />
                              <span>Not seen ({cmp.missingSvs.length} — obstructed?):</span>
                            </p>
                            <div className="flex flex-wrap gap-1">
                              {cmp.missingSvs.map((m) => (
                                <span
                                  key={m.prn}
                                  className="px-1.5 py-0.5 rounded bg-slate-900 border border-slate-800 text-[10px] font-mono text-slate-300"
                                  title={`Expected at ${m.elevation.toFixed(0)}° elevation, ${m.azimuth.toFixed(0)}° azimuth`}
                                >
                                  {m.prn} ({m.elevation.toFixed(0)}°/{m.azimuth.toFixed(0)}°)
                                </span>
                              ))}
                            </div>
                          </div>
                        )}
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
          </Card>

          {/* Per-Satellite Galileo Authentication Status */}
          <Card title="Galileo Per-Satellite OSNMA Status" icon={<ShieldCheck className="w-4 h-4 text-emerald-400" />}>
            {(() => {
              const galCmp = a.skyComparison?.byConstellation.find((x) => x.constellation === 'galileo');
              const missingMap = new Map((galCmp?.missingSvs ?? []).map((m) => [m.prn, m]));
              const allGalPrns = Array.from(
                new Set([
                  ...a.constellations.galileo.observedPrns,
                  ...(galCmp?.expectedPrns ?? []),
                ])
              ).sort();

              if (allGalPrns.length === 0) {
                return <p className="text-xs text-slate-500">No Galileo satellites observed or expected.</p>;
              }

              return (
                <div className="overflow-x-auto">
                  <table className="w-full text-xs">
                    <thead>
                      <tr className="text-slate-500 text-left border-b border-slate-800">
                        <th className="pb-2 pr-3 font-medium">SV</th>
                        <th className="pb-2 pr-3 font-medium">Authentication Status</th>
                        <th className="pb-2 pr-3 font-medium text-right">I/NAV</th>
                        <th className="pb-2 pr-3 font-medium text-right">Tags OK / Fail</th>
                        <th className="pb-2 pr-3 font-medium text-right">Eph OK</th>
                        <th className="pb-2 pr-3 font-medium text-right">Max C/N0</th>
                        <th className="pb-2 font-medium text-right">Sky Note</th>
                      </tr>
                    </thead>
                    <tbody>
                      {allGalPrns.map((prn) => {
                        const sv = a.osnmaBySv[prn];
                        const miss = missingMap.get(prn);
                        let badge = 'TRACKED ONLY';
                        let badgeCls = 'bg-slate-800 text-slate-300 border-slate-700';
                        if (!sv && miss) {
                          badge = 'NOT SEEN (EXPECTED)';
                          badgeCls = 'bg-slate-900 text-slate-500 border-slate-800';
                        } else if (sv) {
                          if (sv.tagsOk > 0 && sv.tagsFail === 0) {
                            badge = 'AUTHENTICATED';
                            badgeCls = 'bg-emerald-500/15 text-emerald-300 border-emerald-500/30';
                          } else if (sv.tagsOk > 0 && sv.tagsFail > 0) {
                            badge = 'MIXED TAGS';
                            badgeCls = 'bg-amber-500/15 text-amber-300 border-amber-500/30';
                          } else if (sv.tagsFail > 0) {
                            badge = a.authenticatedSvs.length > 0 ? 'TAG FAILED (NOT IN SERVICE?)' : 'TAG FAILED';
                            badgeCls = 'bg-rose-500/15 text-rose-300 border-rose-500/30';
                          } else if (sv.inavPages > 0) {
                            badge = 'I/NAV ONLY';
                            badgeCls = 'bg-cyan-500/10 text-cyan-300 border-cyan-500/20';
                          }
                        }

                        return (
                          <tr key={prn} className="border-b border-slate-800/60 last:border-0">
                            <td className="py-1.5 pr-3 font-mono font-bold text-white">{prn}</td>
                            <td className="py-1.5 pr-3">
                              <span className={`px-2 py-0.5 rounded text-[10px] font-mono border ${badgeCls}`}>
                                {badge}
                              </span>
                            </td>
                            <td className="py-1.5 pr-3 font-mono text-right text-slate-300">
                              {sv?.inavPages ?? 0}
                            </td>
                            <td className="py-1.5 pr-3 font-mono text-right">
                              <span className="text-emerald-300">{sv?.tagsOk ?? 0}</span>
                              <span className="text-slate-600"> / </span>
                              <span className={(sv?.tagsFail ?? 0) > 0 ? 'text-rose-300 font-bold' : 'text-slate-400'}>
                                {sv?.tagsFail ?? 0}
                              </span>
                            </td>
                            <td className="py-1.5 pr-3 font-mono text-right text-slate-300">
                              {sv?.ephOk ?? 0}
                            </td>
                            <td className="py-1.5 pr-3 font-mono text-right text-slate-300">
                              {sv?.maxCn0 !== null && sv?.maxCn0 !== undefined ? `${sv.maxCn0} dB-Hz` : '--'}
                            </td>
                            <td className="py-1.5 font-mono text-right text-slate-400 text-[11px]">
                              {miss ? `Expected ${miss.elevation.toFixed(0)}° el / ${miss.azimuth.toFixed(0)}° az` : 'Observed'}
                            </td>
                          </tr>
                        );
                      })}
                    </tbody>
                  </table>
                </div>
              );
            })()}
          </Card>

          <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
            <Card title="Timeline" icon={<Clock className="w-4 h-4 text-cyan-400" />}>
              <table className="w-full text-xs">
                <thead>
                  <tr className="text-slate-500 text-left">
                    <th className="pb-2 font-medium">Milestone</th>
                    <th className="pb-2 font-medium">UTC</th>
                    <th className="pb-2 font-medium text-right">After start</th>
                  </tr>
                </thead>
                <tbody>
                  {a.milestones.map((m) => (
                    <tr key={m.label} className="border-t border-slate-800/60 align-top">
                      <td className="py-1.5 pr-2 text-slate-300">
                        {m.label}
                        {m.detail && <div className="text-[10px] text-slate-500 font-mono break-all">{m.detail}</div>}
                      </td>
                      <td className="py-1.5 pr-2 font-mono text-slate-400 whitespace-nowrap">{fmtUtc(m.utc)}</td>
                      <td className={`py-1.5 font-mono text-right whitespace-nowrap ${m.utc === null ? 'text-slate-600' : 'text-white'}`}>
                        {m.utc === null ? 'not reached' : start === null ? '--' : fmtDuration(m.utc - start)}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </Card>

            <Card title="OSNMA verification" icon={<ShieldCheck className="w-4 h-4 text-emerald-400" />}>
              <Counts data={a.osnmaKinds} empty="No OSNMA events in this log." />
              <div className="text-xs text-slate-400">
                Authenticated satellites ({a.authenticatedSvs.length}):{' '}
                <span className="font-mono text-emerald-300">{a.authenticatedSvs.join(' ') || 'none'}</span>
              </div>
              {a.krootRejections.length > 0 && (
                <div className="text-xs text-rose-300 space-y-1">
                  <p className="font-semibold">KROOT rejections</p>
                  {a.krootRejections.slice(0, 5).map((r, i) => (
                    <p key={i} className="font-mono text-[10px] break-all">{r}</p>
                  ))}
                </div>
              )}
            </Card>

            <Card title="Galileo I/NAV and receiver" icon={<Satellite className="w-4 h-4 text-amber-400" />}>
              <KeyValue
                rows={[
                  ['I/NAV pages', a.inav.total.toLocaleString('en-US')],
                  ['CRC OK / FAIL', `${a.inav.crcOk.toLocaleString('en-US')} / ${a.inav.crcFail.toLocaleString('en-US')}`],
                  ['Simulated pages', a.inav.simulated > 0 ? <span className="text-amber-300">{a.inav.simulated.toLocaleString('en-US')}</span> : '0'],
                  ['Bands', Object.entries(a.inav.byBand).map(([b, c]) => `${b} ${c}`).join(' · ') || '--'],
                  ['Satellites seen', Object.keys(a.inav.bySv).sort().join(' ') || '--'],
                  ['RAWX epochs', a.rawxEpochs.toLocaleString('en-US')],
                  ['NMEA sentences', Object.entries(a.nmeaTypes).sort((x, y) => y[1] - x[1]).slice(0, 8).map(([t, c]) => `${t} ${c}`).join(' · ') || '--'],
                  ['GGA fix quality', Object.entries(a.ggaQuality).map(([q, c]) => `q${q}: ${c}`).join(' · ') || '--'],
                  [
                    'Last receiver fix',
                    a.lastGga ? `${a.lastGga.lat.toFixed(6)}, ${a.lastGga.lon.toFixed(6)} · ${a.lastGga.alt} m · ${a.lastGga.sats} sats` : '--',
                  ],
                ]}
              />
            </Card>

            <Card title="OSNMA-authenticated position" icon={<MapPin className="w-4 h-4 text-cyan-400" />}>
              {a.authPvt.fixes === 0 ? (
                <>
                  <p className="text-xs text-slate-400">No authenticated fix in this log.</p>
                  <p className="text-[11px] text-slate-500">Reasons reported by the solver:</p>
                  <Counts data={a.authPvt.noFixReasons} empty="none (RAWX not logged or no AUTH-PVT lines)" />
                </>
              ) : (
                <>
                  <KeyValue
                    rows={[
                      ['Fixes', a.authPvt.fixes.toLocaleString('en-US')],
                      [
                        'Mean position',
                        a.authPvt.mean
                          ? `${a.authPvt.mean.lat.toFixed(7)}, ${a.authPvt.mean.lon.toFixed(7)} · h ${a.authPvt.mean.h.toFixed(1)} m`
                          : '--',
                      ],
                      statsRow('Spread around mean', a.authPvt.scatter, 'm'),
                      statsRow('Offset vs receiver (horiz.)', a.authPvt.horizontalOffset, 'm'),
                      statsRow('Offset vs receiver (|vert.|)', a.authPvt.verticalOffset, 'm'),
                      statsRow('Satellites used', a.authPvt.satCount, ''),
                      statsRow('PDOP', a.authPvt.pdop, ''),
                      statsRow('Residual RMS', a.authPvt.rms, 'm'),
                    ]}
                  />
                  <p className="text-[11px] text-slate-500">Mode / residual check</p>
                  <Counts data={{ ...a.authPvt.modes, ...a.authPvt.consistency }} />
                  {Object.keys(a.authPvt.excludedSvs).length > 0 && (
                    <>
                      <p className="text-[11px] text-slate-500">Satellites excluded as weak or inconsistent</p>
                      <Counts data={a.authPvt.excludedSvs} />
                    </>
                  )}
                  <p className="text-[10px] text-slate-500">
                    OSNMA authenticates the navigation data (ephemerides); the pseudoranges are the receiver's own measurements.
                  </p>
                </>
              )}
            </Card>

            <Card title="OSNMA status changes" icon={<Clock className="w-4 h-4 text-slate-400" />}>
              {a.statusTransitions.length === 0 ? (
                <p className="text-xs text-slate-500">No OSNMA-STATUS lines.</p>
              ) : (
                <div className="max-h-72 overflow-auto space-y-1">
                  {a.statusTransitions.slice(0, 200).map((t, i) => (
                    <div key={i} className="text-xs flex gap-3">
                      <span className="font-mono text-slate-500 whitespace-nowrap">{fmtUtc(t.utc)}</span>
                      <span className="text-white font-semibold">{t.status}</span>
                    </div>
                  ))}
                </div>
              )}
            </Card>

            <Card title={`Alerts (${a.alerts.length})`} icon={<AlertTriangle className="w-4 h-4 text-rose-400" />}>
              {a.alerts.length === 0 ? (
                <p className="text-xs text-slate-500">No tag failures, rejected keys or error lines.</p>
              ) : (
                <div className="max-h-72 overflow-auto space-y-1.5">
                  {a.alerts.map((al, i) => (
                    <div key={i} className="text-[11px]">
                      <span className="font-mono text-slate-500 mr-2">{fmtUtc(al.utc)}</span>
                      <span className="text-rose-200 break-all">{al.text}</span>
                    </div>
                  ))}
                </div>
              )}
            </Card>
          </div>

          <Card title="Line categories" icon={<FileSearch className="w-4 h-4 text-slate-400" />}>
            <Counts data={a.categories} limit={20} />
            {a.unparsedLines > 0 && <p className="text-[11px] text-slate-500">{a.unparsedLines} line(s) did not match the log format.</p>}
          </Card>
        </>
      )}
    </div>
  );
};
