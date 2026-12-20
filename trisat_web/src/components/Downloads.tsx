import React, { useEffect, useState } from 'react';
import { Download, Smartphone, ShieldCheck, CheckCircle2, Monitor, KeyRound, Cloud, FileCode, ExternalLink, Apple } from 'lucide-react';

// Binaries are not tracked in git. trisat_web/scripts/stage-downloads.ps1 builds them, copies them into
// public/downloads/ and writes release-info.json (size and SHA-256), which this page reads at runtime.
interface ReleaseEntry {
  url: string;
  fileName: string;
  version: string;
  bytes: number;
  sha256: string;
  builtAt: string;
}

interface ReleaseInfo {
  android: ReleaseEntry | null;
  windows: ReleaseEntry | null;
}

const ANDROID_MIRROR = 'https://drive.google.com/file/d/1jjjgb-XtwdVf9qXxyHrRuI1HG-qJ_dW9/view?usp=drivesdk';

const formatSize = (bytes: number) => `${(bytes / (1024 * 1024)).toFixed(1)} MB`;

const RELEASES = {
  euspa: {
    merkleTree: {
      url: '/downloads/euspa/OSNMA_MerkleTree_20251210100000_newPKID_2.xml',
      fileName: 'OSNMA_MerkleTree_20251210100000_newPKID_2.xml',
      sha256: 'ed6092f600058ca382ecac4fa92047bc96500235e3318d617ebf40c4e5b0638f',
    },
    publicKey: {
      url: '/downloads/euspa/OSNMA_PublicKey_20251210100000_newPKID_2.xml',
      fileName: 'OSNMA_PublicKey_20251210100000_newPKID_2.xml',
      sha256: 'a6fe581c01bc4c825353eae517e21f1595a30b4931944f659586726857cde59a',
    },
    merkleRoot: '832E15EDE55655EAC6E399A539477B7C034CCE24C3C93FFC904ACD9BF842F04E',
  },
};

const Checksum: React.FC<{ value: string }> = ({ value }) => (
  <div className="p-2 bg-slate-950 rounded-lg border border-slate-800 font-mono text-[10px] text-cyan-300 break-all select-all">
    SHA-256 {value}
  </div>
);

const Step: React.FC<{ n: number; title: string; children: React.ReactNode }> = ({ n, title, children }) => (
  <li className="flex gap-3">
    <span className="w-5 h-5 rounded-full bg-cyan-500/20 text-cyan-400 font-bold flex items-center justify-center shrink-0 text-[11px]">{n}</span>
    <div>
      <strong className="text-white block">{title}</strong>
      {children}
    </div>
  </li>
);

const primaryButton =
  'flex items-center justify-center gap-2.5 px-5 py-2.5 rounded-xl bg-cyan-500 hover:bg-cyan-400 text-slate-950 font-bold text-sm transition shadow-lg shadow-cyan-500/25';
const secondaryButton =
  'flex items-center justify-center gap-2 px-4 py-2.5 rounded-xl bg-slate-800 hover:bg-slate-700 text-white font-semibold text-sm border border-slate-700 transition';

export const Downloads: React.FC = () => {
  const { euspa } = RELEASES;
  const [info, setInfo] = useState<ReleaseInfo | null>(null);
  const [infoError, setInfoError] = useState(false);

  useEffect(() => {
    fetch('/downloads/release-info.json', { cache: 'no-store' })
      .then((r) => (r.ok ? r.json() : Promise.reject(new Error(String(r.status)))))
      .then((j: ReleaseInfo) => setInfo(j))
      .catch(() => setInfoError(true));
  }, []);

  // Fallback: the v2.5.0 APK already published on the server before release-info.json existed.
  const android: ReleaseEntry = info?.android ?? {
    url: '/downloads/TRISAT-v2.5-debug.apk',
    fileName: 'TRISAT-v2.5-debug.apk',
    version: '2.5.0',
    bytes: 0,
    sha256: 'a492a284e7da0d28d4b6b33ba7ed22a3aa0adb9388ac10aedcb89e3cc8af0dae',
    builtAt: '',
  };
  const windows = info?.windows ?? null;
  const sizeText = (e: ReleaseEntry) => (e.bytes > 0 ? `, ${formatSize(e.bytes)}` : '');

  return (
    <div className="space-y-6">
      <div className="bg-slate-900/90 border border-slate-800 rounded-2xl p-6 lg:p-8 backdrop-blur-xl relative overflow-hidden">
        <div className="absolute -right-16 -top-16 w-64 h-64 bg-cyan-500/10 rounded-full blur-3xl pointer-events-none" />
        <div className="relative z-10 space-y-2 max-w-3xl">
          <h2 className="text-2xl lg:text-3xl font-extrabold text-white tracking-tight">Downloads</h2>
          <p className="text-sm text-slate-300 leading-relaxed">
            TRISAT for Android and Windows. iPhone, iPad and Mac builds are compiled from source in Xcode (see{' '}
            <code>docs/IPAD_IPHONE_GUIDE.md</code>) and Linux with .NET (<code>trisat_linux/</code>). Every version
            verifies OSNMA with the EUSPA trust files explained below.
          </p>
        </div>
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
        {/* Android */}
        <div className="bg-slate-900/80 border border-slate-800 rounded-2xl p-6 space-y-4">
          <h3 className="text-sm font-bold uppercase tracking-wider text-emerald-400 flex items-center gap-2">
            <Smartphone className="w-4 h-4" />
            <span>Android APK · v{android.version}</span>
          </h3>
          <p className="text-xs text-slate-300">
            Android 9 to 15 (API 28+), debug sideload build{sizeText(android)}. With the EUSPA keys
            loaded it verifies OSNMA on the device and computes a Galileo position from authenticated navigation data. Use a
            u-blox ZED-F9P over USB-C OTG; with the phone&apos;s own chip it depends on the model.
          </p>
          <div className="flex flex-wrap gap-3">
            <a href={android.url} download={android.fileName} className={primaryButton}>
              <Download className="w-4 h-4" />
              <span>Download APK</span>
            </a>
            <a href={ANDROID_MIRROR} target="_blank" rel="noopener noreferrer" className={secondaryButton}>
              <Cloud className="w-4 h-4 text-cyan-400" />
              <span>Google Drive mirror (older build)</span>
              <ExternalLink className="w-3 h-3 text-slate-400" />
            </a>
          </div>
          <Checksum value={android.sha256} />
          <ol className="space-y-2 text-xs text-slate-300">
            <Step n={1} title="Download">Open this page on the phone and tap Download APK.</Step>
            <Step n={2} title="Allow the source">When Android asks, allow installs from your browser.</Step>
            <Step n={3} title="Install and grant location">
              Tap Install, then grant Precise Location so the app receives raw GNSS measurements. Installing over an older debug
              build keeps your data; if Android refuses, uninstall the old one first.
            </Step>
          </ol>
        </div>

        {/* Windows */}
        <div className="bg-slate-900/80 border border-slate-800 rounded-2xl p-6 space-y-4">
          <h3 className="text-sm font-bold uppercase tracking-wider text-cyan-400 flex items-center gap-2">
            <Monitor className="w-4 h-4" />
            <span>Windows 10/11{windows ? ` · v${windows.version}` : ''}</span>
          </h3>
          <p className="text-xs text-slate-300">
            Portable x64 build{windows ? sizeText(windows) : ''}. Self-contained: no .NET install needed. Connects to a u-blox
            ZED-F9P over USB, verifies OSNMA live with the EUSPA keys and relays the stream to phones over Wi-Fi.
          </p>
          {windows ? (
            <>
              <div className="flex flex-wrap gap-3">
                <a href={windows.url} download={windows.fileName} className={primaryButton}>
                  <Download className="w-4 h-4" />
                  <span>Download for Windows (ZIP)</span>
                </a>
              </div>
              <Checksum value={windows.sha256} />
            </>
          ) : (
            <p className="text-xs text-amber-300">
              {info || infoError ? 'The Windows build is not published on this server yet.' : 'Loading release list…'}
            </p>
          )}
          <ol className="space-y-2 text-xs text-slate-300">
            <Step n={1} title="Extract">Right-click the ZIP, choose Extract All, and pick a folder such as Documents\TRISAT.</Step>
            <Step n={2} title="Run TRISAT.exe">
              The build is not code-signed, so SmartScreen may warn: choose More info, then Run anyway.
            </Step>
            <Step n={3} title="Load the public key">
              Download the two EUSPA XML files from the GSC portal (see below) and load them in the OSNMA panel; the app
              checks the public key against the Merkle tree.
            </Step>
          </ol>
        </div>
      </div>

      {/* EUSPA trust files */}
      <div className="bg-slate-900/80 border border-slate-800 rounded-2xl p-6 space-y-4">
        <h3 className="text-sm font-bold uppercase tracking-wider text-amber-400 flex items-center gap-2">
          <KeyRound className="w-4 h-4" />
          <span>OSNMA public key files (PKID 2, applicable from 2025-12-10)</span>
        </h3>
        <p className="text-xs text-slate-300 leading-relaxed">
          OSNMA needs two public files from EUSPA: the <code>OSNMA_PublicKey_*.xml</code> and the{' '}
          <code>OSNMA_MerkleTree_*.xml</code>. The originals are on the{' '}
          <a
            className="text-cyan-400 underline"
            href="https://www.gsc-europa.eu/galileo/services/galileo-open-service-navigation-message-authentication-osnma/galileo-osnma-idd"
            target="_blank"
            rel="noopener noreferrer"
          >
            official EUSPA / GSC Galileo OSNMA portal
          </a>
          . This page does not offer them as downloads; how each TRISAT version gets them:
        </p>
        <div className="grid grid-cols-1 md:grid-cols-2 gap-4 text-xs text-slate-300">
          <div className="p-3 rounded-xl bg-slate-950/60 border border-slate-800 space-y-1">
            <strong className="text-white flex items-center gap-2">
              <Smartphone className="w-4 h-4" /> <Apple className="w-4 h-4" /> Android, iPhone, iPad and Mac
            </strong>
            <p>
              <em>Settings → OSNMA Trust Anchors → Download from trisat.jreyes13.net</em> fetches them in one tap, or{' '}
              <em>Select key files (XML)</em> loads the files from the GSC portal. Either way the app recomputes the
              Merkle root from the public key and accepts the files only if it matches the root built into the app,
              so a tampered server cannot slip in a false key.
            </p>
          </div>
          <div className="p-3 rounded-xl bg-slate-950/60 border border-slate-800 space-y-1">
            <strong className="text-white flex items-center gap-2"><Monitor className="w-4 h-4" /> Windows and Linux</strong>
            <p>
              Download both files from the GSC portal and load them in the OSNMA panel with{' '}
              <em>Load Public Key Files</em>. The app checks that the public key is a leaf of the Merkle tree in the
              file; it has no root built in, so use only the files from the GSC portal.
            </p>
          </div>
          <div className="p-3 rounded-xl bg-slate-950/60 border border-slate-800 space-y-1">
            <strong className="text-white flex items-center gap-2"><FileCode className="w-4 h-4" /> SDR engine (offline replay)</strong>
            <p>
              Pass the GSC files on the command line:{' '}
              <code>--merkle-tree OSNMA_MerkleTree.xml --public-key OSNMA_PublicKey.xml</code>.
            </p>
          </div>
          <div className="p-3 rounded-xl bg-slate-950/60 border border-slate-800 space-y-1">
            <strong className="text-white flex items-center gap-2"><ShieldCheck className="w-4 h-4" /> When the keys are renewed</strong>
            <p>
              A new public key under the same Merkle root is accepted by every version as soon as its files are
              loaded (on Android and Apple, the button fetches it once this site is updated). A new Merkle root needs
              a new app build on Android and Apple.
            </p>
          </div>
        </div>
        <div className="text-[11px] text-slate-400 font-mono break-all">Merkle root built into the Android and Apple apps: {euspa.merkleRoot}</div>
      </div>

      <div className="text-[11px] text-slate-500 flex items-center gap-2">
        <CheckCircle2 className="w-3.5 h-3.5" />
        <FileCode className="w-3.5 h-3.5" />
        <span>Check a download with <code>Get-FileHash &lt;file&gt;</code> (Windows PowerShell) or <code>shasum -a 256 &lt;file&gt;</code> (macOS, Linux) and compare it with the SHA-256 shown.</span>
      </div>
    </div>
  );
};
