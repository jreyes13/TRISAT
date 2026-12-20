import React from 'react';
import {
  Cpu,
  Laptop,
  Smartphone,
  Tablet,
  Radio,
  KeyRound,
  Download,
  ExternalLink,
  AlertTriangle,
  CheckCircle2,
  Antenna,
  ShieldCheck,
} from 'lucide-react';

interface HardwareAndKeysProps {
  onOpenDownloads: () => void;
}

export const HardwareAndKeys: React.FC<HardwareAndKeysProps> = ({ onOpenDownloads }) => {
  return (
    <div className="space-y-6">
      {/* Hero Banner */}
      <div className="bg-slate-900/90 border border-slate-800 rounded-2xl p-6 lg:p-8 backdrop-blur-xl relative overflow-hidden">
        <div className="absolute -right-16 -top-16 w-64 h-64 bg-cyan-500/10 rounded-full blur-3xl pointer-events-none" />
        <div className="relative z-10 space-y-2 max-w-4xl">
          <h2 className="text-2xl lg:text-3xl font-extrabold text-white tracking-tight">
            Hardware, Platforms &amp; OSNMA Keys
          </h2>
          <p className="text-sm text-slate-300 leading-relaxed">
            Supported host operating systems, physical GNSS receivers (u-blox ZED-F9P, Septentrio mosaic-H), wireless
            bridges, pending SDR hardware, and the public EUSPA Galileo OSNMA trust-anchor workflow.
          </p>
        </div>
      </div>

      {/* Section 1: Host Platforms & Direct USB Matrix */}
      <div className="bg-slate-900/80 border border-slate-800 rounded-2xl p-6 space-y-4">
        <h3 className="text-sm font-bold uppercase tracking-wider text-cyan-400 flex items-center gap-2">
          <Laptop className="w-4 h-4" />
          <span>1. Host Platforms &amp; Direct USB GNSS Support</span>
        </h3>

        <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-4 text-xs">
          <div className="p-4 bg-slate-950/80 rounded-xl border border-slate-800 space-y-1.5">
            <div className="flex items-center justify-between">
              <strong className="text-white text-sm">macOS</strong>
              <span className="px-2 py-0.5 rounded-full text-[10px] font-mono font-bold bg-emerald-500/15 text-emerald-300 border border-emerald-500/30">
                NATIVE USB
              </span>
            </div>
            <p className="text-slate-400">
              Reads POSIX serial ports (<code>/dev/cu.usbmodem*</code>, <code>/dev/cu.usbserial*</code>) directly via{' '}
              <code>MacSerialPortManager.swift</code> or Python <code>f9p_bridge.py</code> &rarr; UDP <code>:9090</code>.
            </p>
          </div>

          <div className="p-4 bg-slate-950/80 rounded-xl border border-slate-800 space-y-1.5">
            <div className="flex items-center justify-between">
              <strong className="text-white text-sm">Windows</strong>
              <span className="px-2 py-0.5 rounded-full text-[10px] font-mono font-bold bg-emerald-500/15 text-emerald-300 border border-emerald-500/30">
                NATIVE / BRIDGE
              </span>
            </div>
            <p className="text-slate-400">
              Native <code>trisat_win</code> desktop app + <code>f9p_bridge.py</code> over USB CDC-ACM (<code>COMx</code>)
              for u-blox / Septentrio and live OSNMA verification against local EUSPA XML keys.
            </p>
          </div>

          <div className="p-4 bg-slate-950/80 rounded-xl border border-slate-800 space-y-1.5">
            <div className="flex items-center justify-between">
              <strong className="text-white text-sm">GNU/Linux</strong>
              <span className="px-2 py-0.5 rounded-full text-[10px] font-mono font-bold bg-emerald-500/15 text-emerald-300 border border-emerald-500/30">
                NATIVE / BRIDGE
              </span>
            </div>
            <p className="text-slate-400">
              Direct <code>/dev/ttyACM*</code> &amp; <code>/dev/ttyUSB*</code> access via <code>trisat_linux</code>,{' '}
              <code>f9p_bridge.py</code>, and <code>trisat_sdr</code> Web Cockpit (<code>:8085</code>).
            </p>
          </div>

          <div className="p-4 bg-slate-950/80 rounded-xl border border-slate-800 space-y-2">
            <div className="flex items-center justify-between">
              <strong className="text-white text-sm flex items-center gap-1.5">
                <Smartphone className="w-3.5 h-3.5 text-emerald-400" /> Android
              </strong>
              <span className="px-2 py-0.5 rounded-full text-[10px] font-mono font-bold bg-cyan-500/15 text-cyan-300 border border-cyan-500/30">
                HAL + USB-C OTG
              </span>
            </div>
            <p className="text-slate-400">
              <code>trisat_android/</code> reads internal GNSS HAL (<code>TYPE_GAL_I</code>, AGC, RINEX) and external
              u-blox receivers over USB-C OTG (<code>UsbManager</code>). With the EUSPA keys loaded it
              verifies OSNMA on the device (ECDSA, TESLA chain, ADKD 0/4/12 tags); otherwise the strongest status is{' '}
              <code>BITWISE_VERIFIED</code>.
            </p>
            <div className="flex flex-wrap gap-2 pt-1">
              <a
                href="https://github.com/barbeau/gpstest"
                target="_blank"
                rel="noopener noreferrer"
                className="inline-flex items-center gap-1 text-[11px] font-semibold text-cyan-400 hover:underline"
              >
                <span>GPSTest Tool</span>
                <ExternalLink className="w-3 h-3" />
              </a>
              <span className="text-slate-600">·</span>
              <a
                href="https://docs.google.com/spreadsheets/d/1jXtRCoEnnFNWj6_oFlVWflsf-b0jkfZpyhN-BXsv7uo/edit?gid=0#gid=0"
                target="_blank"
                rel="noopener noreferrer"
                className="inline-flex items-center gap-1 text-[11px] font-semibold text-cyan-400 hover:underline"
              >
                <span>HAL Compatibility DB</span>
                <ExternalLink className="w-3 h-3" />
              </a>
            </div>
          </div>

          <div className="p-4 bg-slate-950/80 rounded-xl border border-purple-500/30 space-y-1.5">
            <div className="flex items-center justify-between">
              <strong className="text-white text-sm flex items-center gap-1.5">
                <Tablet className="w-3.5 h-3.5 text-purple-400" /> iPad (M1 / M2 / M4+)
              </strong>
              <span className="px-2 py-0.5 rounded-full text-[10px] font-mono font-bold bg-purple-500/15 text-purple-300 border border-purple-500/30">
                USBDriverKit (.dext)
              </span>
            </div>
            <p className="text-slate-400">
              Apple Silicon M-series iPads support iPadOS 16+ <code>USBDriverKit</code>. TRISAT includes{' '}
              <code>TRISATUbloxDriver.dext</code> + <code>IpadUsbGnssManager.swift</code> for direct USB-C ZED-F9P
              reception (requires paid Apple Developer account &amp; Xcode build; no App Store build).
            </p>
          </div>

          <div className="p-4 bg-slate-950/80 rounded-xl border border-rose-500/30 space-y-1.5">
            <div className="flex items-center justify-between">
              <strong className="text-white text-sm flex items-center gap-1.5">
                <Smartphone className="w-3.5 h-3.5 text-rose-400" /> iPhone (iOS)
              </strong>
              <span className="px-2 py-0.5 rounded-full text-[10px] font-mono font-bold bg-rose-500/15 text-rose-300 border border-rose-500/30">
                NO USB SERIAL
              </span>
            </div>
            <p className="text-slate-400">
              iOS blocks generic USB CDC-ACM serial ports and does not support DriverKit (requires Apple MFi). iPhone
              connects wirelessly via <strong>ESP32 BLE NUS</strong> (<code>TRISAT-GNSS-BLE</code>) or{' '}
              <strong>Wi-Fi UDP :9090</strong>.
            </p>
          </div>
        </div>
      </div>

      {/* Section 2: Active GNSS Hardware & BLE Bandwidth */}
      <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
        <div className="bg-slate-900/80 border border-slate-800 rounded-2xl p-6 space-y-4">
          <h3 className="text-sm font-bold uppercase tracking-wider text-emerald-400 flex items-center gap-2">
            <Radio className="w-4 h-4" />
            <span>2. GNSS Receivers: Septentrio mosaic-H &amp; u-blox ZED-F9P</span>
          </h3>

          <div className="p-3.5 bg-slate-950/80 rounded-xl border border-cyan-500/30 space-y-1.5 text-xs">
            <div className="flex items-center justify-between">
              <strong className="text-cyan-300">Septentrio mosaic-H Development Kit</strong>
              <span className="px-2 py-0.5 rounded text-[10px] font-mono bg-cyan-500/15 text-cyan-300">
                DUAL-ANTENNA · E6 HAS
              </span>
            </div>
            <p className="text-slate-400">
              Industrial-grade multi-band receiver with <strong>native firmware Galileo OSNMA</strong>,{' '}
              <strong>Galileo E6B HAS</strong> reception, <strong>AIM+ RF spectrum analyzer</strong>, and dual-antenna
              carrier-phase <strong>Heading / Attitude</strong> for Angle-of-Arrival spoofing checks. Exposes both USB
              CDC-ACM serial and USB Ethernet (<code>CDC-ECM</code> at <code>192.168.3.1</code>). Recorded{' '}
              <code>.sbf</code> captures replay offline in <code>trisat_sdr.replay_sbf</code>.
            </p>
          </div>

          <div className="p-3.5 bg-slate-950/80 rounded-xl border border-slate-800 space-y-1.5 text-xs">
            <div className="flex items-center justify-between">
              <strong className="text-emerald-300">u-blox ZED-F9P (+ ESP32 / Arduino Bridge)</strong>
              <span className="px-2 py-0.5 rounded text-[10px] font-mono bg-emerald-500/15 text-emerald-300">
                E1/E5b · L1/L2
              </span>
            </div>
            <p className="text-slate-400">
              Used standalone over USB-C (macOS, Windows, Linux, Android OTG, iPad M4 DriverKit) or wired to an{' '}
              <strong>ESP32 DevKit</strong> (<code>SPI @ 2 MHz: SCK 18, MISO 19, MOSI 23, CS 33</code>) running{' '}
              <code>esp32_hybrid_bridge.ino</code> for simultaneous Wi-Fi SoftAP UDP (<code>:9090</code>, unthrottled{' '}
              <code>$GALINAV</code> + Galileo <code>$PTRSRAWX</code> with <code>TRISAT_PING</code> unicast) and BLE NUS.
            </p>
          </div>

          <div className="p-3.5 bg-amber-500/10 rounded-xl border border-amber-500/30 space-y-1 text-xs">
            <strong className="text-amber-300 flex items-center gap-1.5">
              <AlertTriangle className="w-3.5 h-3.5" />
              <span>Bluetooth Low Energy (BLE) Bandwidth Limitation</span>
            </strong>
            <p className="text-slate-300">
              BLE uses small GATT notifications (20-byte ATT MTU chunks) and a shallow ESP32 Bluedroid queue (~5
              packets). Bursting full dual-frequency GSV + <code>UBX-RXM-SFRBX</code> + <code>RAWX</code> saturates BLE
              and drops packets on iOS. Therefore, over BLE TRISAT filters NMEA and paces <code>$GALINAV</code> to{' '}
              <strong>1 frame / 1200 ms</strong> (~1 in 5 I/NAV pages, without <code>RAWX</code>). Use{' '}
              <strong>USB-C</strong> or <strong>Wi-Fi UDP :9090</strong> for complete unthrottled OSNMA &amp; RAWX.
            </p>
          </div>
        </div>

        {/* Section 3: Pending Field Node & SDR Roadmap */}
        <div className="bg-slate-900/80 border border-slate-800 rounded-2xl p-6 space-y-4">
          <h3 className="text-sm font-bold uppercase tracking-wider text-purple-400 flex items-center gap-2">
            <Cpu className="w-4 h-4" />
            <span>3. Pending Field Node &amp; SDR Hardware</span>
          </h3>

          <ul className="space-y-2.5 text-xs text-slate-300">
            <li className="p-3 bg-slate-950/80 rounded-xl border border-slate-800">
              <strong className="text-white block">Raspberry Pi 4 + Uputronics ZED-F9P HAT (Rev 1.3)</strong>
              Headless Linux field node mounting a <code>ZED-F9P-02B-00</code> on the 40-pin GPIO header with SMA
              antenna connector. Runs <code>f9p_bridge.py</code> / <code>trisat_sdr</code>, logs <code>.ubx</code> /{' '}
              <code>.sbf</code> captures, and broadcasts UDP <code>:9090</code> over Wi-Fi/Ethernet.
            </li>
            <li className="p-3 bg-slate-950/80 rounded-xl border border-slate-800">
              <strong className="text-white block">RTL-SDR Blog V4</strong>
              Entry-level <code>R828D</code> + 1 PPM TCXO + 4.5V Bias-T dongle for <code>1575.42 MHz</code> (GPS L1 C/A
              &amp; Galileo E1 center; ~2.4–3.2 MHz max bandwidth). Also supported in iPadOS via <code>rtl_tcp</code>{' '}
              interference monitor (<code>RtlSdrInterferenceMonitor.swift</code>, tested against a simulated server).
            </li>
            <li className="p-3 bg-slate-950/80 rounded-xl border border-slate-800">
              <strong className="text-white block">ADALM-Pluto (PlutoSDR)</strong>
              <code>AD9363</code> transceiver (70 MHz–6 GHz, up to 20/56 MHz bandwidth) capable of capturing wide Galileo
              E1 CBOC (&plusmn;6.138 MHz) and E6 HAS signals (requires external Bias-T).
            </li>
            <li className="p-3 bg-slate-950/80 rounded-xl border border-slate-800">
              <strong className="text-white block">HackRF One + PortaPack H2M</strong>
              1 MHz–6 GHz, 20 MS/s wideband SDR with 10 MHz <code>CLKOUT/CLKIN</code> sync for Dual-HackRF (E1 + E6/E5
              AltBOC). Paired with the <strong>PortaPack H2M</strong> expansion board, it records standalone battery
              <code>.C8</code> IQ captures in the field without a laptop.
            </li>
            <li className="p-3 bg-slate-950/80 rounded-xl border border-cyan-500/20">
              <strong className="text-cyan-300 flex items-center gap-1.5 mb-0.5">
                <Antenna className="w-3.5 h-3.5" /> Recommended Completing Accessories
              </strong>
              Multi-band active GNSS antenna (L1/L2/L5/E6) + ground plane, DC-block RF splitter, 10 MHz GPSDO/OCXO
              clock reference, and SAW bandpass filters (1575 / 1278 MHz) + 20–30 dB attenuators.
            </li>
          </ul>
        </div>
      </div>

      {/* Section 4: Galileo OSNMA Keys & EUSPA Guide */}
      <div className="bg-slate-900/80 border border-slate-800 rounded-2xl p-6 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <h3 className="text-sm font-bold uppercase tracking-wider text-cyan-400 flex items-center gap-2">
            <KeyRound className="w-4 h-4" />
            <span>4. Galileo OSNMA Keys &amp; Official EUSPA Trust Material (Public Info)</span>
          </h3>
          <button
            onClick={onOpenDownloads}
            className="inline-flex items-center gap-2 px-3.5 py-1.5 rounded-lg bg-emerald-500/15 hover:bg-emerald-500/25 text-emerald-300 border border-emerald-500/30 text-xs font-semibold transition cursor-pointer"
          >
            <Download className="w-3.5 h-3.5" />
            <span>Open EUSPA Mirror in Downloads</span>
          </button>
        </div>

        <p className="text-xs text-slate-300 leading-relaxed">
          Galileo OSNMA authenticates E1-B I/NAV navigation data using a hybrid <strong>ECDSA + TESLA</strong> scheme
          defined in the public OSNMA SIS ICD. A receiver cannot trust RF navigation bits alone without an out-of-band{' '}
          <strong>Root of Trust</strong> from <strong>EUSPA</strong> (<em>European GNSS Service Centre — GSC</em>):
        </p>

        <div className="grid grid-cols-1 md:grid-cols-2 gap-4 text-xs">
          <div className="p-4 bg-slate-950/80 rounded-xl border border-slate-800 space-y-1.5">
            <strong className="text-white block">1. ECDSA Public Key XML (<code>OSNMA_PublicKey_*.xml</code>)</strong>
            <p className="text-slate-400">
              Contains the active ECDSA public key (P-256 / P-521) and <code>PKID</code>. Used to verify the signature
              inside <code>DSM-KROOT</code> and extract the authenticated <strong>TESLA Root Key (K_ROOT)</strong>.
            </p>
          </div>
          <div className="p-4 bg-slate-950/80 rounded-xl border border-slate-800 space-y-1.5">
            <strong className="text-white block">2. Merkle Tree XML (<code>OSNMA_MerkleTree_*.xml</code>)</strong>
            <p className="text-slate-400">
              Contains the trusted <strong>Merkle Root</strong> and intermediate hash nodes. Enables Over-The-Air
              public-key renewal/revocation (<code>DSM-PKR</code>) so rotated public keys verify against the pinned root.
            </p>
          </div>
        </div>

        <div className="p-4 bg-slate-950/80 rounded-xl border border-slate-800 space-y-2 text-xs">
          <strong className="text-emerald-300 flex items-center gap-1.5">
            <ShieldCheck className="w-4 h-4" />
            <span>How to Download from EUSPA / GSC &amp; Verify in TRISAT</span>
          </strong>
          <ol className="list-decimal list-inside space-y-1 text-slate-300">
            <li>
              Visit the official{' '}
              <a
                href="https://www.gsc-europa.eu/galileo/services/galileo-open-service-navigation-message-authentication-osnma/galileo-osnma-idd"
                target="_blank"
                rel="noopener noreferrer"
                className="text-cyan-400 hover:underline inline-flex items-center gap-1"
              >
                <span>European GNSS Service Centre (GSC) OSNMA Portal</span>
                <ExternalLink className="w-3 h-3" />
              </a>{' '}
              and sign in with a free GSC User Portal account.
            </li>
            <li>
              Download both the <strong>Public Key XML</strong> and <strong>Merkle Tree XML</strong> matching your
              observation date (on Android, iPhone, iPad and Mac, the TRISAT app can also fetch them from{' '}
              <em>Settings → OSNMA Trust Anchors</em> and accepts them only if they match the Merkle root built into the
              app; they are not offered as open web downloads).
            </li>
            <li>
              In every TRISAT version (Android, iPhone, iPad, Mac, Windows, Linux), the local EUSPA XML files are the
              sole trust anchor. Offline replay with the SDR engine:
            </li>
          </ol>
          <pre className="p-2.5 rounded-lg bg-slate-900 border border-slate-800 text-[11px] text-emerald-300 overflow-x-auto">
            python -m trisat_sdr.replay_sbf recording.sbf --merkle-tree OSNMA_MerkleTree.xml --public-key OSNMA_PublicKey.xml
          </pre>
        </div>
      </div>
    </div>
  );
};
