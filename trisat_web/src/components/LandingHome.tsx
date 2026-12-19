import React from 'react';
import {
  Compass,
  FileSearch,
  Radio,
  ShieldAlert,
  Download,
  BookOpen,
  ShieldCheck,
  Satellite,
  Layers,
  Lock,
} from 'lucide-react';
import { ActiveTab } from './Navbar';

interface LandingHomeProps {
  onSelectTab: (tab: ActiveTab) => void;
}

export const LandingHome: React.FC<LandingHomeProps> = ({ onSelectTab }) => {
  return (
    <div className="space-y-12 py-4">
      {/* Hero Section */}
      <section className="text-center max-w-4xl mx-auto space-y-5 pt-2">
        <div className="flex flex-col items-center justify-center">
          <div className="relative group">
            <div className="absolute -inset-3 bg-gradient-to-r from-[#BA9857] via-[#17576B] to-[#819B7E] rounded-full blur-2xl opacity-35 group-hover:opacity-65 transition duration-500" />
            <img
              src="./trisat_logo.png"
              alt="TRISAT Official Triquetra Logo"
              className="relative h-24 sm:h-28 w-auto mx-auto object-contain drop-shadow-[0_15px_30px_rgba(23,87,107,0.5)] transition-transform duration-300 group-hover:scale-105"
            />
          </div>
        </div>

        <div className="inline-flex items-center gap-2 px-3.5 py-1 rounded-full bg-cyan-950/60 border border-cyan-500/30 text-cyan-300 text-xs font-mono">
          <Lock className="w-3.5 h-3.5 text-[#BA9857]" />
          <span>Signal Processing &amp; PNT Engineering · Galileo OSNMA</span>
        </div>

        <h1 className="text-4xl sm:text-5xl font-black tracking-tight text-white font-mono">
          <span className="text-[#BA9857]">TRI</span>
          <span className="text-cyan-400">SAT</span>
        </h1>

        <p className="text-lg sm:text-xl text-cyan-400 font-mono">
          Tri-band Real-time Integrity &amp; Satellite Authentication Terminal
        </p>

        <p className="text-slate-400 leading-relaxed text-sm sm:text-base max-w-2xl mx-auto">
          Multiplatform GNSS laboratory for signal processing and PNT engineering: real-time raw
          measurement analysis, cryptographic Galileo OSNMA verification against local EUSPA trust
          anchors, Galileo HAS PPP, and RF anti-spoofing diagnostics.
        </p>
      </section>

      {/* Primary Workspace Cards (Single clean entry point, no duplicate buttons) */}
      <section className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-5 max-w-6xl mx-auto">
        <button
          onClick={() => onSelectTab('logs')}
          className="text-left bg-slate-900/80 hover:bg-slate-900 border border-cyan-500/40 hover:border-cyan-400 rounded-2xl p-6 transition-all group cursor-pointer shadow-lg shadow-cyan-950/20"
        >
          <div className="flex items-center justify-between mb-3">
            <div className="w-10 h-10 rounded-xl bg-cyan-500/15 text-cyan-400 flex items-center justify-center">
              <FileSearch className="w-5 h-5" />
            </div>
            <span className="text-[10px] font-mono px-2 py-0.5 rounded bg-cyan-500/15 text-cyan-300 border border-cyan-500/30">
              UPLOAD .LOG · CLIENT-SIDE
            </span>
          </div>
          <h3 className="text-base font-bold text-white group-hover:text-cyan-300 transition">
            Upload &amp; Analyze Session Log
          </h3>
          <p className="text-xs text-slate-400 mt-1.5 leading-relaxed">
            Drop an Android, iPhone, iPad, Mac, Windows or Linux session log to inspect startup, fix timing,
            constellation counts (Galileo first), Mission Planner sky comparison, and per-SV OSNMA
            authentication.
          </p>
        </button>

        <button
          onClick={() => onSelectTab('planner')}
          className="text-left bg-slate-900/75 hover:bg-slate-900 border border-slate-800 hover:border-blue-500/40 rounded-2xl p-6 transition-all group cursor-pointer"
        >
          <div className="flex items-center justify-between mb-3">
            <div className="w-10 h-10 rounded-xl bg-blue-500/10 text-blue-400 flex items-center justify-center">
              <Compass className="w-5 h-5" />
            </div>
            <span className="text-[10px] font-mono px-2 py-0.5 rounded bg-blue-500/10 text-blue-300 border border-blue-500/20">
              SGP4 · TLE
            </span>
          </div>
          <h3 className="text-base font-bold text-white group-hover:text-blue-300 transition">
            Mission Planner &amp; Skyplot
          </h3>
          <p className="text-xs text-slate-400 mt-1.5 leading-relaxed">
            24-hour multi-constellation visibility forecast, DOP windows, and OSNMA / HAS satellite
            pass planning using CelesTrak TLEs and Vallado SGP4 propagation.
          </p>
        </button>

        <button
          onClick={() => onSelectTab('hardware')}
          className="text-left bg-slate-900/75 hover:bg-slate-900 border border-slate-800 hover:border-amber-500/40 rounded-2xl p-6 transition-all group cursor-pointer"
        >
          <div className="flex items-center justify-between mb-3">
            <div className="w-10 h-10 rounded-xl bg-amber-500/10 text-amber-400 flex items-center justify-center">
              <BookOpen className="w-5 h-5" />
            </div>
            <span className="text-[10px] font-mono px-2 py-0.5 rounded bg-amber-500/10 text-amber-300 border border-amber-500/20">
              DOCS · ALGORITHMS · HW
            </span>
          </div>
          <h3 className="text-base font-bold text-white group-hover:text-amber-300 transition">
            Documentation &amp; Hardware
          </h3>
          <p className="text-xs text-slate-400 mt-1.5 leading-relaxed">
            OSNMA cryptographic chain, Galileo PVT solver, supported receivers (ZED-F9P, mosaic-H,
            SDR, iPad DriverKit), EUSPA trust model, and links to full GitHub manuals.
          </p>
        </button>

        <button
          onClick={() => onSelectTab('downloads')}
          className="text-left bg-slate-900/75 hover:bg-slate-900 border border-slate-800 hover:border-emerald-500/40 rounded-2xl p-6 transition-all group cursor-pointer"
        >
          <div className="flex items-center justify-between mb-3">
            <div className="w-10 h-10 rounded-xl bg-emerald-500/10 text-emerald-400 flex items-center justify-center">
              <Download className="w-5 h-5" />
            </div>
            <span className="text-[10px] font-mono px-2 py-0.5 rounded bg-emerald-500/10 text-emerald-300 border border-emerald-500/20">
              APK · WIN · GSC INFO
            </span>
          </div>
          <h3 className="text-base font-bold text-white group-hover:text-emerald-300 transition">
            Downloads &amp; Releases
          </h3>
          <p className="text-xs text-slate-400 mt-1.5 leading-relaxed">
            Android APK, portable Windows build, and instructions for loading official EUSPA/GSC
            OSNMA Public Key &amp; Merkle Tree files.
          </p>
        </button>

        <button
          onClick={() => onSelectTab('cockpit')}
          className="text-left bg-slate-900/75 hover:bg-slate-900 border border-slate-800 hover:border-cyan-500/30 rounded-2xl p-6 transition-all group cursor-pointer"
        >
          <div className="flex items-center justify-between mb-3">
            <div className="w-10 h-10 rounded-xl bg-cyan-500/10 text-cyan-400 flex items-center justify-center">
              <Radio className="w-5 h-5" />
            </div>
            <span className="text-[10px] font-mono px-2 py-0.5 rounded bg-amber-500/10 text-amber-300 border border-amber-500/20">
              SIMULATED DEMO
            </span>
          </div>
          <h3 className="text-base font-bold text-white group-hover:text-cyan-300 transition">
            Signal &amp; I/NAV Cockpit (Demo)
          </h3>
          <p className="text-xs text-slate-400 mt-1.5 leading-relaxed">
            Interactive demonstration of Galileo E1/E5/E6 RF spectrum and live I/NAV subframe
            decoding using simulated satellite telemetry.
          </p>
        </button>

        <button
          onClick={() => onSelectTab('threats')}
          className="text-left bg-slate-900/75 hover:bg-slate-900 border border-slate-800 hover:border-rose-500/30 rounded-2xl p-6 transition-all group cursor-pointer"
        >
          <div className="flex items-center justify-between mb-3">
            <div className="w-10 h-10 rounded-xl bg-rose-500/10 text-rose-400 flex items-center justify-center">
              <ShieldAlert className="w-5 h-5" />
            </div>
            <span className="text-[10px] font-mono px-2 py-0.5 rounded bg-amber-500/10 text-amber-300 border border-amber-500/20">
              SIMULATED DEMO
            </span>
          </div>
          <h3 className="text-base font-bold text-white group-hover:text-rose-300 transition">
            Anti-Spoofing Lab (Demo)
          </h3>
          <p className="text-xs text-slate-400 mt-1.5 leading-relaxed">
            Inject simulated RF jamming, spoofing, meaconing, or MAC tampering to observe how C/N0,
            RF health score, and OSNMA integrity indicators react.
          </p>
        </button>
      </section>

      {/* The Triad Architecture */}
      <section className="max-w-6xl mx-auto space-y-6">
        <div className="text-center">
          <h2 className="text-xl font-bold text-white tracking-wide">The Triad Architecture</h2>
          <p className="text-slate-400 text-xs mt-1">
            Multiples of 3 engineered for PNT integrity
          </p>
        </div>

        <div className="grid grid-cols-1 md:grid-cols-3 gap-5">
          <div className="bg-slate-900/65 border border-slate-800 rounded-2xl p-6 space-y-3">
            <div className="w-9 h-9 rounded-xl bg-cyan-500/10 text-cyan-400 flex items-center justify-center">
              <Satellite className="w-5 h-5" />
            </div>
            <h3 className="text-base font-bold text-white">Tri-Band Galileo</h3>
            <p className="text-xs text-slate-400 leading-relaxed">
              Multi-frequency reception and navigation message processing across European GNSS bands.
            </p>
            <ul className="text-xs font-mono text-slate-300 space-y-1.5 pt-1">
              <li>
                <span className="text-cyan-400">●</span> <strong>E1</strong> (1575.42 MHz) — I/NAV
                &amp; OSNMA
              </li>
              <li>
                <span className="text-cyan-400">●</span> <strong>E5</strong> (1191.795 MHz) —
                AltBOC / E5b
              </li>
              <li>
                <span className="text-cyan-400">●</span> <strong>E6</strong> (1278.75 MHz) — High
                Accuracy HAS
              </li>
            </ul>
          </div>

          <div className="bg-slate-900/65 border border-slate-800 rounded-2xl p-6 space-y-3">
            <div className="w-9 h-9 rounded-xl bg-emerald-500/10 text-emerald-400 flex items-center justify-center">
              <ShieldCheck className="w-5 h-5" />
            </div>
            <h3 className="text-base font-bold text-white">OSNMA Trust Model</h3>
            <p className="text-xs text-slate-400 leading-relaxed">
              Trust anchors (EUSPA Public Key &amp; Merkle Root) live locally. Remote Assisted OSNMA
              servers are never trust anchors: every DSM-KROOT is cryptographically verified.
            </p>
          </div>

          <div className="bg-slate-900/65 border border-slate-800 rounded-2xl p-6 space-y-3">
            <div className="w-9 h-9 rounded-xl bg-purple-500/10 text-purple-400 flex items-center justify-center">
              <Layers className="w-5 h-5" />
            </div>
            <h3 className="text-base font-bold text-white">Multiplatform Clients</h3>
            <p className="text-xs text-slate-400 leading-relaxed">
              Native clients for Windows, Linux, macOS, iPadOS (USB-C DriverKit + RTL-SDR monitor),
              iOS, and Android (on-device OSNMA verification, u-blox over USB-C).
            </p>
          </div>
        </div>
      </section>
    </div>
  );
};
