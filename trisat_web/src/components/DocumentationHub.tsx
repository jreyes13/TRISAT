import React from 'react';
import { BookOpen, Cpu, ShieldCheck, ExternalLink, Compass, Lock, FileText } from 'lucide-react';
import { HardwareAndKeys } from './HardwareAndKeys';

interface DocumentationHubProps {
  onOpenDownloads: () => void;
}

const GITHUB_DOCS_BASE = 'https://github.com/jreyes13/TRISAT/blob/main/docs';

const DOC_GUIDES = [
  {
    title: 'User Manual',
    file: 'USER_MANUAL.md',
    desc: 'Complete guide to TRISAT desktop & mobile apps, receiver setup, OSNMA status meanings, HAS PPP, and log formats.',
  },
  {
    title: 'OSNMA Keys & EUSPA Guide',
    file: 'OSNMA_KEYS_GUIDE.md',
    desc: 'How local EUSPA Public Key and Merkle Tree XML files work, PKID rotation, and why remote servers are never trust anchors.',
  },
  {
    title: 'Multiplatform USB Architecture',
    file: 'MULTIPLATFORM_USB_ARCHITECTURE.md',
    desc: 'Serial, USB-C OTG, DriverKit, BLE bridge constraints (1 frame / 1200 ms, no RAWX over BLE), and hardware roadmap.',
  },
  {
    title: 'iPadOS USB-C DriverKit & RTL-SDR',
    file: 'USB_DRIVERKIT_IPADOS.md',
    desc: 'M-series iPad USB-C connection to u-blox ZED-F9P, paid Apple Developer signing, weak-signal 30 dB-Hz mode, and RF monitor.',
  },
  {
    title: 'iPad & iPhone Guide',
    file: 'IPAD_IPHONE_GUIDE.md',
    desc: 'Wi-Fi UDP relay from Windows/Python bridge, BLE limitations, and EUSPA key download verification on iOS.',
  },
  {
    title: 'Local SDR Web Server Guide',
    file: 'WEB_SERVER_GUIDE.md',
    desc: 'Running the local Python SDR telemetry dashboard on port 8085.',
  },
];

export const DocumentationHub: React.FC<DocumentationHubProps> = ({ onOpenDownloads }) => {
  return (
    <div className="space-y-8">
      {/* Header */}
      <div className="bg-slate-900/75 border border-slate-800 rounded-2xl p-6 space-y-2">
        <div className="flex items-center gap-2 text-cyan-400 text-xs font-mono uppercase tracking-wider">
          <BookOpen className="w-4 h-4" />
          <span>Documentation · Algorithms · Hardware</span>
        </div>
        <h2 className="text-2xl font-extrabold text-white">TRISAT Technical Documentation</h2>
        <p className="text-sm text-slate-300 leading-relaxed max-w-3xl">
          Overview of the cryptographic verification pipeline, Galileo-only authenticated PVT solver,
          supported GNSS receivers, and links to the full technical manuals in the GitHub repository.
        </p>
      </div>

      {/* Algorithms & Verification Pipeline */}
      <div className="grid grid-cols-1 md:grid-cols-3 gap-5">
        <div className="bg-slate-900/75 border border-slate-800 rounded-2xl p-5 space-y-2.5">
          <div className="flex items-center gap-2 text-emerald-400 text-xs font-bold uppercase tracking-wider">
            <Lock className="w-4 h-4" />
            <span>1. OSNMA Cryptographic Chain</span>
          </div>
          <p className="text-xs text-slate-300 leading-relaxed">
            <strong>DSM-KROOT</strong> is verified with <strong>ECDSA P-256</strong> against the local EUSPA
            Public Key XML (itself checked against the pinned Merkle Root). Each subsequent{' '}
            <strong>TESLA key</strong> is verified by SHA-256 hash chaining back to KROOT before any
            navigation tag is accepted: ADKD 0 / 4 with the next key, and the delayed ADKD 12 tags with the key
            disclosed 330 s later, which a replay delayed by a few minutes cannot forge.
          </p>
        </div>

        <div className="bg-slate-900/75 border border-slate-800 rounded-2xl p-5 space-y-2.5">
          <div className="flex items-center gap-2 text-cyan-400 text-xs font-bold uppercase tracking-wider">
            <Compass className="w-4 h-4" />
            <span>2. Authenticated Galileo PVT</span>
          </div>
          <p className="text-xs text-slate-300 leading-relaxed">
            Uses only <strong>OSNMA-authenticated Galileo ephemerides</strong> combined with{' '}
            <strong>UBX-RXM-RAWX</strong> pseudoranges (E1+E5b iono-free when dual-band is available,
            or E1 single-frequency). Requires at least 4 authenticated satellites with C/N0 ≥ 35 dB-Hz
            and runs residual consistency checks. Weaker signals are optional on iPad/iOS (30 dB-Hz); Android uses them
            by default (from 20 dB-Hz, adjustable up to 35) but marks that position as approximate.
          </p>
        </div>

        <div className="bg-slate-900/75 border border-slate-800 rounded-2xl p-5 space-y-2.5">
          <div className="flex items-center gap-2 text-amber-400 text-xs font-bold uppercase tracking-wider">
            <ShieldCheck className="w-4 h-4" />
            <span>3. Honest Provenance &amp; Android</span>
          </div>
          <p className="text-xs text-slate-300 leading-relaxed">
            Windows, Linux, macOS, iPadOS/iOS and <strong>Android</strong> verify OSNMA locally with the EUSPA
            keys. Without them, Android only compares 40 bits with Assisted OSNMA (<code>BITWISE_VERIFIED</code>).
            OSNMA protects the navigation data, not the pseudoranges: the position is computed from authenticated
            data, it is not an authenticated measurement.
          </p>
        </div>
      </div>

      {/* GitHub Repository Manuals */}
      <div className="bg-slate-900/75 border border-slate-800 rounded-2xl p-6 space-y-4">
        <div className="flex items-center justify-between flex-wrap gap-2">
          <h3 className="text-sm font-bold uppercase tracking-wider text-white flex items-center gap-2">
            <FileText className="w-4 h-4 text-cyan-400" />
            <span>Repository Guides (GitHub <code>docs/</code>)</span>
          </h3>
          <a
            href="https://github.com/jreyes13/TRISAT/tree/main/docs"
            target="_blank"
            rel="noopener noreferrer"
            className="text-xs font-mono text-cyan-400 hover:underline inline-flex items-center gap-1"
          >
            <span>Browse all docs on GitHub</span>
            <ExternalLink className="w-3.5 h-3.5" />
          </a>
        </div>

        <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-4">
          {DOC_GUIDES.map((doc) => (
            <a
              key={doc.file}
              href={`${GITHUB_DOCS_BASE}/${doc.file}`}
              target="_blank"
              rel="noopener noreferrer"
              className="block p-4 rounded-xl bg-slate-950/60 border border-slate-800 hover:border-cyan-500/40 transition space-y-1.5 group"
            >
              <div className="flex items-center justify-between gap-2">
                <span className="text-xs font-bold text-white group-hover:text-cyan-300 transition">
                  {doc.title}
                </span>
                <ExternalLink className="w-3.5 h-3.5 text-slate-500 group-hover:text-cyan-400 shrink-0" />
              </div>
              <p className="text-[11px] text-slate-400 leading-relaxed">{doc.desc}</p>
              <p className="text-[10px] font-mono text-slate-500">{doc.file}</p>
            </a>
          ))}
        </div>
      </div>

      {/* Hardware & OSNMA Keys Section */}
      <div className="space-y-3">
        <div className="flex items-center gap-2 text-xs font-mono uppercase tracking-wider text-slate-400 px-1">
          <Cpu className="w-4 h-4 text-amber-400" />
          <span>Hardware Compatibility &amp; Trust Anchors</span>
        </div>
        <HardwareAndKeys onOpenDownloads={onOpenDownloads} />
      </div>
    </div>
  );
};
