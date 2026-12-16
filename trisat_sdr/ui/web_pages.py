"""
Static informational HTML pages served by the TRISAT-SDR Web Server:
- /hardware   : Multiplatform Host, GNSS Receiver, BLE Bandwidth, and SDR Hardware Guide
- /osnma-keys : Public Galileo OSNMA Key Material (Merkle Tree & ECDSA Public Key) Guide
"""

SHARED_STYLES = """
  :root {
    --bg: #070b14;
    --card: #0f172a;
    --border: #1e293b;
    --cyan: #06b6d4;
    --green: #10b981;
    --amber: #f59e0b;
    --purple: #a855f7;
    --red: #ef4444;
    --text: #f1f5f9;
    --muted: #94a3b8;
  }
  * { box-sizing: border-box; margin: 0; padding: 0; }
  body {
    background: var(--bg);
    color: var(--text);
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, monospace;
    padding: 16px;
    line-height: 1.55;
  }
  header {
    display: flex;
    justify-content: space-between;
    align-items: center;
    flex-wrap: wrap;
    gap: 12px;
    padding: 14px 20px;
    background: linear-gradient(90deg, #0f172a, #0b2639);
    border: 1px solid var(--cyan);
    border-radius: 12px;
    margin-bottom: 16px;
  }
  .title-block h1 { font-size: 20px; letter-spacing: 0.5px; color: #38bdf8; }
  .title-block p { font-size: 12px; color: var(--muted); margin-top: 3px; }
  .nav-links { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; }
  .nav-link {
    text-decoration: none;
    color: var(--text);
    background: #1e293b;
    border: 1px solid #334155;
    padding: 6px 12px;
    border-radius: 8px;
    font-size: 12px;
    font-weight: 600;
  }
  .nav-link:hover { border-color: var(--cyan); color: #38bdf8; }
  .nav-link.active { background: rgba(6,182,212,0.2); border-color: var(--cyan); color: #22d3ee; }
  .grid-2 { display: grid; grid-template-columns: 1fr 1fr; gap: 16px; margin-bottom: 16px; }
  .grid-3 { display: grid; grid-template-columns: repeat(3, 1fr); gap: 16px; margin-bottom: 16px; }
  @media (max-width: 1050px) { .grid-2, .grid-3 { grid-template-columns: 1fr; } }
  .card {
    background: var(--card);
    border: 1px solid var(--border);
    border-radius: 12px;
    padding: 16px 18px;
    margin-bottom: 16px;
  }
  .grid-2 .card, .grid-3 .card { margin-bottom: 0; }
  .card h2 {
    font-size: 14px;
    text-transform: uppercase;
    color: #38bdf8;
    margin-bottom: 10px;
    display: flex;
    justify-content: space-between;
    align-items: center;
    gap: 8px;
  }
  .card h3 { font-size: 13px; color: #e2e8f0; margin: 10px 0 6px; }
  .card p, .card li { font-size: 12.5px; color: #cbd5e1; }
  .card ul, .card ol { padding-left: 18px; margin-top: 6px; }
  .card li { margin-bottom: 5px; }
  .badge {
    display: inline-block;
    padding: 3px 9px;
    border-radius: 999px;
    font-size: 10.5px;
    font-weight: 700;
  }
  .badge-green { background: rgba(16,185,129,0.2); color: #34d399; border: 1px solid #10b981; }
  .badge-cyan { background: rgba(6,182,212,0.2); color: #22d3ee; border: 1px solid #06b6d4; }
  .badge-amber { background: rgba(245,158,11,0.2); color: #fbbf24; border: 1px solid #f59e0b; }
  .badge-purple { background: rgba(168,85,247,0.2); color: #c084fc; border: 1px solid #a855f7; }
  .badge-red { background: rgba(239,68,68,0.2); color: #f87171; border: 1px solid #ef4444; }
  .cmd-line {
    background: #050811;
    border: 1px solid #1e293b;
    padding: 8px 10px;
    border-radius: 6px;
    font-size: 11.5px;
    color: #34d399;
    margin-top: 8px;
    overflow-x: auto;
    white-space: pre-wrap;
  }
  table { width: 100%; border-collapse: collapse; font-size: 12px; margin-top: 8px; }
  th, td { padding: 8px 10px; text-align: left; border-bottom: 1px solid #1e293b; vertical-align: top; }
  th { color: var(--muted); font-size: 11px; text-transform: uppercase; }
  a.ext { color: #38bdf8; text-decoration: none; }
  a.ext:hover { text-decoration: underline; }
"""


HARDWARE_HTML = f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0" />
<title>TRISAT | Hardware &amp; Platforms Architecture</title>
<style>{SHARED_STYLES}</style>
</head>
<body>

<header>
  <div class="title-block">
    <h1>🛰️ TRISAT — Hardware &amp; Multiplatform Architecture</h1>
    <p>Host Platforms (macOS · Windows · Linux · Android · iPadOS M-Series) · u-blox · ESP32 · Raspberry Pi · SDR Front-Ends</p>
  </div>
  <nav class="nav-links">
    <a class="nav-link" href="/">Live Cockpit</a>
    <a class="nav-link active" href="/hardware">Hardware &amp; Platforms</a>
    <a class="nav-link" href="/osnma-keys">OSNMA Keys (EUSPA)</a>
  </nav>
</header>

<div class="card">
  <h2><span>1. Host Platforms &amp; Direct USB GNSS Support</span><span class="badge badge-cyan">CROSS-PLATFORM</span></h2>
  <table>
    <thead>
      <tr>
        <th>Platform</th>
        <th>Direct USB GNSS</th>
        <th>Mechanism &amp; Notes</th>
      </tr>
    </thead>
    <tbody>
      <tr>
        <td><strong>macOS</strong></td>
        <td><span class="badge badge-green">NATIVE</span></td>
        <td>POSIX serial ports (<code>/dev/cu.usbmodem*</code>, <code>/dev/cu.usbserial*</code>) via <code>MacSerialPortManager.swift</code> or Python <code>f9p_bridge.py</code> &rarr; UDP <code>:9090</code>.</td>
      </tr>
      <tr>
        <td><strong>Windows</strong></td>
        <td><span class="badge badge-green">SUPPORTED</span></td>
        <td>USB CDC-ACM (<code>COMx</code>) via <code>trisat_hw/zed_f9p/f9p_bridge.py</code> (<code>pyserial</code>) &rarr; UDP <code>:9090</code>, plus <code>trisat_sdr</code> Web UI (<code>:8085</code>) and <code>trisat_win</code>.</td>
      </tr>
      <tr>
        <td><strong>GNU/Linux</strong></td>
        <td><span class="badge badge-green">NATIVE / BRIDGE</span></td>
        <td><code>/dev/ttyACM*</code> &amp; <code>/dev/ttyUSB*</code> (user in <code>dialout</code> group) via <code>f9p_bridge.py</code> or headless Raspberry Pi daemon &rarr; UDP <code>:9090</code> / Web UI <code>:8085</code>.</td>
      </tr>
      <tr>
        <td><strong>Android</strong></td>
        <td><span class="badge badge-cyan">HAL + USB OTG</span></td>
        <td>Native <code>trisat_android/</code> uses Android GNSS HAL (<code>TYPE_GAL_I</code>, AGC, RINEX). Roadmap: USB-C OTG Host API (<code>UsbManager</code> CDC-ACM) for external u-blox receivers. Check device HAL support in the <a class="ext" href="https://docs.google.com/spreadsheets/d/1jXtRCoEnnFNWj6_oFlVWflsf-b0jkfZpyhN-BXsv7uo/edit?gid=0#gid=0" target="_blank" rel="noopener">GPSTest Device Database</a> or install <a class="ext" href="https://github.com/barbeau/gpstest" target="_blank" rel="noopener">GPSTest</a>.</td>
      </tr>
      <tr>
        <td><strong>iPad (Apple Silicon M1/M2/M4+)</strong></td>
        <td><span class="badge badge-purple">USBDriverKit (.dext)</span></td>
        <td>Unlike iPhone, M-series iPads support iPadOS 16+ <code>USBDriverKit</code> extensions (<code>.dext</code> in C++ + <code>IOUserClient</code> Swift bridge) for direct USB-C u-blox reception, in addition to BLE &amp; Wi-Fi UDP.</td>
      </tr>
      <tr>
        <td><strong>iPhone (iOS)</strong></td>
        <td><span class="badge badge-red">BLOCKED BY APPLE</span></td>
        <td>iOS blocks generic USB CDC-ACM serial ports and does not support DriverKit (requires Apple MFi chip). iPhone connects wirelessly via <strong>ESP32 BLE NUS</strong> (<code>TRISAT-GNSS-BLE</code>) or <strong>Wi-Fi UDP :9090</strong>.</td>
      </tr>
    </tbody>
  </table>
</div>

<div class="grid-2">
  <div class="card">
    <h2><span>2. GNSS Receivers: Septentrio mosaic-H &amp; u-blox + ESP32</span><span class="badge badge-green">ACTIVE HARDWARE</span></h2>
    <p><strong>Septentrio mosaic-H Development Kit:</strong> Dual-antenna multi-band receiver with <strong>native firmware Galileo OSNMA</strong>, <strong>Galileo E6B HAS</strong>, <strong>AIM+ RF spectrum analyzer</strong>, and carrier-phase <strong>Heading / Attitude</strong> for Angle-of-Arrival spoofing detection. Exposes USB CDC-ACM serial + USB Ethernet (<code>CDC-ECM</code> at <code>192.168.3.1</code>) and <code>.sbf</code> captures for <code>trisat_sdr.replay_sbf</code>.</p>
    <p style="margin-top:8px;"><strong>u-blox ZED-F9P</strong> (multi-band E1/E5b/L1/L2 + raw <code>UBX-RXM-SFRBX</code>), alongside compatible <strong>NEO-M8N</strong> / <strong>MAX-M10S</strong> modules:</p>
    <ul>
      <li><strong>USB Direct:</strong> Plugged directly via USB-C into macOS, Windows, GNU/Linux, Android (OTG), or iPad M4 (<code>USBDriverKit</code>).</li>
      <li><strong>Wireless Pod (ESP32 DevKit):</strong> Wired via hardware SPI (<code>2 MHz: SCK 18, MISO 19, MOSI 23, CS 33</code>, ZED-F9P <code>D_SEL</code> closed) running <code>esp32_hybrid_bridge.ino</code>, exposing both <strong>Wi-Fi SoftAP UDP (:9090)</strong> (unthrottled <code>$GALINAV</code> + Galileo <code>$PTRSRAWX</code>) and <strong>Bluetooth Low Energy (Nordic UART Service)</strong>.</li>
    </ul>
    <h3>⚠️ Bluetooth Low Energy (BLE) Bandwidth Limitation</h3>
    <p>BLE is designed for low-power telemetry, not high-rate raw GNSS streams:</p>
    <ul>
      <li>Standard BLE GATT notifications use small payloads (20-byte ATT MTU chunks) and the ESP32 Bluedroid stack has a shallow notification queue (~5 packets).</li>
      <li>Unpaced dual-frequency GSV + full binary <code>UBX-RXM-SFRBX</code> bursts saturate the BLE buffer and drop packets on iOS.</li>
      <li><strong>TRISAT Solution:</strong> Over BLE, the ESP32 filters essential NMEA (<code>$GNGGA</code>, <code>$GAGSV</code>, <code>$GPGSV</code>) and paces Galileo I/NAV (<code>$GALINAV</code>) to <strong>1 frame every 1200 ms</strong> with 4 ms inter-chunk delays. Full unthrottled throughput is preserved over <strong>USB</strong> and <strong>Wi-Fi UDP :9090</strong>.</li>
    </ul>
  </div>

  <div class="card">
    <h2><span>3. Pending Field Node: Raspberry Pi 4 + Uputronics ZED-F9P HAT</span><span class="badge badge-amber">ROADMAP</span></h2>
    <p>A dedicated headless Linux field node combining a <strong>Raspberry Pi 4 Model B</strong> with the <strong>Uputronics Raspberry Pi ZED-F9P Expansion Board (Rev 1.3)</strong>:</p>
    <ul>
      <li><strong>GNSS Core:</strong> u-blox <code>ZED-F9P-02B-00</code> mounted directly on the 40-pin GPIO header with SMA active antenna connector and status LEDs (<code>POWER</code>, <code>GEOFENCE</code>, <code>TIMEPULSE</code>, <code>RTK STATUS</code>).</li>
      <li><strong>Role in TRISAT:</strong> Runs <code>f9p_bridge.py</code> + <code>trisat_sdr</code> headless on Linux, logs raw <code>.ubx</code> / RINEX / <code>.sbf</code> captures to microSD, and broadcasts real-time telemetry over Wi-Fi/Ethernet UDP <code>:9090</code> to iPhone, iPad, or laptop clients.</li>
    </ul>
    <h3>Recommended Completing Accessories</h3>
    <ul>
      <li><strong>Multi-Band Active GNSS Antenna (L1/L2/L5/E6) + Ground Plane:</strong> Required to feed E1+E5b/E6 into ZED-F9P, Septentrio, or SDRs.</li>
      <li><strong>DC-Block RF Splitter &amp; 10 MHz GPSDO/OCXO:</strong> Shares one rooftop antenna safely when Bias-T is active and locks Dual-HackRF carrier phase.</li>
      <li><strong>SAW Bandpass Filters (1575 / 1278 MHz) &amp; 20–30 dB Attenuators:</strong> Protects SDR front-ends from cellular/LTE out-of-band overload.</li>
    </ul>
  </div>
</div>

<div class="card" style="margin-top:16px;">
  <h2><span>4. Software-Defined Radio (SDR) Front-Ends (Active &amp; Planned)</span><span class="badge badge-purple">RF BASEBAND</span></h2>
  <div class="grid-3">
    <div class="card">
      <h3>RTL-SDR Blog V4</h3>
      <span class="badge badge-amber">ENTRY / L1-E1</span>
      <ul>
        <li><strong>Chipset:</strong> R828D tuner + RTL2832U, 1 PPM TCXO, software-selectable 4.5V Bias-T.</li>
        <li><strong>Scope:</strong> Covers <code>1575.42 MHz</code> (GPS L1 C/A &amp; Galileo E1 center).</li>
        <li><strong>Limit:</strong> ~2.4–3.2 MHz max bandwidth (narrower than full Galileo E1 CBOC subcarriers at &plusmn;6.138 MHz).</li>
      </ul>
    </div>
    <div class="card">
      <h3>ADALM-Pluto (PlutoSDR)</h3>
      <span class="badge badge-cyan">WIDEBAND / E1+E6</span>
      <ul>
        <li><strong>Chipset:</strong> Analog Devices AD9363 (70 MHz–6 GHz, 12-bit ADC).</li>
        <li><strong>Scope:</strong> Up to 20 MHz (56 MHz unlocked) instantaneous bandwidth &mdash; captures full Galileo E1 CBOC and E6 HAS cleanly.</li>
        <li><strong>Note:</strong> Needs external Bias-T for active GNSS antennas and a TCXO/GPSDO mod for long coherent integrations.</li>
      </ul>
    </div>
    <div class="card">
      <h3>HackRF One + PortaPack H2M</h3>
      <span class="badge badge-green">PRIMARY / PORTABLE</span>
      <ul>
        <li><strong>HackRF One:</strong> 1 MHz–6 GHz, up to 20 MS/s, built-in 3.3V Bias-T, <code>CLKOUT/CLKIN</code> 10 MHz sync for Dual-HackRF (E1 + E6/E5 AltBOC).</li>
        <li><strong>PortaPack H2M:</strong> Battery-powered touchscreen add-on for standalone field IQ capture (<code>.C8</code>) and RF spectrum sweeps without a laptop, ready for offline replay in <code>trisat_sdr</code>.</li>
      </ul>
    </div>
  </div>
</div>

</body>
</html>
"""


OSNMA_KEYS_HTML = f"""<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0" />
<title>TRISAT | Galileo OSNMA Keys &amp; EUSPA Guide</title>
<style>{SHARED_STYLES}</style>
</head>
<body>

<header>
  <div class="title-block">
    <h1>🔐 Galileo OSNMA — Cryptographic Keys &amp; EUSPA Material</h1>
    <p>Public Reference Guide: ECDSA Public Key, Merkle Tree XML, TESLA Key Chain &amp; Official EUSPA / GSC Download Workflow</p>
  </div>
  <nav class="nav-links">
    <a class="nav-link" href="/">Live Cockpit</a>
    <a class="nav-link" href="/hardware">Hardware &amp; Platforms</a>
    <a class="nav-link active" href="/osnma-keys">OSNMA Keys (EUSPA)</a>
  </nav>
</header>

<div class="grid-2">
  <div class="card">
    <h2><span>1. Why OSNMA Key Files Are Essential</span><span class="badge badge-cyan">ROOT OF TRUST</span></h2>
    <p><strong>Galileo OSNMA</strong> (<em>Open Service Navigation Message Authentication</em>) protects Galileo E1-B I/NAV navigation data against spoofing using a hybrid <strong>ECDSA + TESLA</strong> cryptographic architecture defined in the public Galileo OSNMA SIS ICD.</p>
    <p style="margin-top:8px;">A receiver cannot verify satellite authenticity from RF signals alone without an initial <strong>Root of Trust</strong> provisioned from outside the RF channel:</p>
    <ul>
      <li><strong>Without the Public Key / Merkle Tree:</strong> A spoofer could generate a fake TESLA key chain and sign a fake <code>DSM-KROOT</code> with their own private key, and the receiver would have no way to distinguish it from Galileo.</li>
      <li><strong>With Official EUSPA Material:</strong> The receiver anchors every 40-bit <code>MACK</code> tag back to the official European Union Agency for the Space Programme (<strong>EUSPA</strong>) cryptographic root.</li>
    </ul>
  </div>

  <div class="card">
    <h2><span>2. The Two Official Key Material Files</span><span class="badge badge-green">PUBLIC XML ARTIFACTS</span></h2>
    <h3>📄 1. OSNMA Public Key (<code>OSNMA_PublicKey_YYYYMMDD.xml</code> / <code>.pem</code>)</h3>
    <ul>
      <li>Contains the active <strong>ECDSA Public Key</strong> (P-256 or P-521), its <strong>Public Key ID (PKID)</strong>, and validity metadata.</li>
      <li><strong>Purpose:</strong> Verifies the ECDSA digital signature inside the satellite's <code>DSM-KROOT</code> message, authenticating the <strong>TESLA Root Key (K<sub>ROOT</sub>)</strong> and chain parameters (<code>MACLT</code>, <code>KS</code>, <code>TS</code>).</li>
    </ul>
    <h3>🌳 2. OSNMA Merkle Tree (<code>OSNMA_MerkleTree_YYYYMMDD.xml</code>)</h3>
    <ul>
      <li>Contains the <strong>Merkle Tree Root</strong> (long-term Root of Trust) and the tree's intermediate hash nodes for up to 16 public keys.</li>
      <li><strong>Purpose:</strong> Enables <strong>Over-The-Air (OTA) Public Key Renewal &amp; Revocation</strong> via <code>DSM-PKR</code>. If a public key rotates, the receiver validates the new key against the trusted Merkle Root using the broadcast authentication path.</li>
    </ul>
  </div>
</div>

<div class="card">
  <h2><span>3. End-to-End OSNMA Verification Chain</span><span class="badge badge-purple">ECDSA + TESLA</span></h2>
  <ol>
    <li><strong>Merkle Tree Root (Pre-installed):</strong> Validates any new ECDSA Public Key delivered via <code>DSM-PKR</code>.</li>
    <li><strong>ECDSA Public Key (PKID):</strong> Verifies the signature on <code>DSM-KROOT</code> broadcast in the <code>HKROOT</code> bits of Galileo I/NAV.</li>
    <li><strong>TESLA Root Key (K<sub>ROOT</sub>):</strong> Extracted from the verified <code>DSM-KROOT</code>; serves as the anchor for the time-delayed one-way hash chain.</li>
    <li><strong>TESLA Key Chain (K<sub>i</sub> &rarr; K<sub>0</sub>):</strong> Each subframe reveals a key <code>K<sub>i</sub></code> whose truncated SHA-256/SHA3 hash must match the previously verified key <code>K<sub>i-1</sub></code>.</li>
    <li><strong>40-Bit MACK Tags (ADKD=0, 4, 12):</strong> Once <code>K<sub>i</sub></code> is disclosed 30 seconds later, the receiver recomputes the HMAC-SHA-256 tag over the satellite's ephemeris/clock/timing bits and checks equality against the previously received <code>MACK</code> tag.</li>
  </ol>
</div>

<div class="card">
  <h2><span>4. How to Download Official Keys from EUSPA / GSC</span><span class="badge badge-amber">OFFICIAL PORTAL</span></h2>
  <ol>
    <li>Open the official <strong>European GNSS Service Centre (GSC)</strong> portal: <a class="ext" href="https://www.gsc-europa.eu/galileo/services/galileo-open-service-navigation-message-authentication-osnma" target="_blank" rel="noopener">gsc-europa.eu &rarr; Galileo OSNMA</a>.</li>
    <li>Create or sign in with a free public <strong>GSC User Portal</strong> account (required to access the OSNMA Information &amp; Key Material repository).</li>
    <li>Download the current <strong>Public Key XML</strong> and <strong>Merkle Tree XML</strong> matching the date of your GNSS observation/capture, along with the public <em>OSNMA SIS ICD</em> and <em>Receiver Guidelines</em>.</li>
    <li>Run offline verification in TRISAT against any recorded Septentrio <code>.sbf</code> capture:</li>
  </ol>
  <div class="cmd-line">python -m trisat_sdr.replay_sbf path/to/recording.sbf --merkle-tree path/to/OSNMA_MerkleTree.xml --public-key path/to/OSNMA_PublicKey.xml</div>
</div>

</body>
</html>
"""
