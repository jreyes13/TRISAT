"""
Hardware SDR Driver & Multi-Band RF Baseband IQ Synthesizer for TRISAT-SDR.
Supports:
  1. Dual-HackRF One (via SoapySDR, libhackrf, or hackrf_transfer CLI) with:
       - Device selection by serial number (-d <serial>)
       - Hardware clock synchronization (Master CLKOUT -> Slave CLKIN)
       - Bias-T 3.3V antenna power (-b 1) for active L1/E1/E5/E6 GNSS antennas
       - LNA (0..40 dB) and Baseband VGA (0..62 dB) gain control
  2. RTL-SDR / PlutoSDR / USRP (via SoapySDR / pyrtlsdr)
  3. Recorded Raw IQ Binary Files (int8, uint8, int16, float32)
  4. Real-Time Multi-Constellation GNSS Baseband IQ Signal Generator (for live testing)

Live capture (items 1 and 2) is not implemented yet: only the "file" and "simulator"
drivers deliver samples, and every other driver raises SdrUnavailableError.
"""

import cmath
import math
import os
import random
import shutil
import struct
import subprocess
from dataclasses import dataclass
from typing import Dict, List, Optional, Tuple

from ..config import GNSS_BANDS, SdrChannelConfig
from ..dsp.codes import HAS_NUMPY, np, sample_code_waveform


class SdrUnavailableError(RuntimeError):
    """The selected SDR source cannot deliver samples. Never answered with synthetic data."""


class IqFileEnd(Exception):
    """The recorded IQ file has no complete block left, and repeating it was not asked for (audit F21)."""


@dataclass
class DetectedSdrDevice:
    """Information about a discovered physical or virtual SDR device."""
    index: int
    driver: str
    label: str
    serial: str
    clock_source: str
    supports_bias_tee: bool
    supports_clkout: bool


def discover_sdr_devices() -> List[DetectedSdrDevice]:
    """
    Probes the host OS (macOS, Linux, Windows) for connected HackRF, SoapySDR, or RTL-SDR devices.
    Always includes virtual Dual-HackRF Simulator channels as fallback.
    """
    devices: List[DetectedSdrDevice] = []

    # 1. Check hackrf_info CLI if installed
    hackrf_bin = shutil.which("hackrf_info")
    if hackrf_bin:
        try:
            proc = subprocess.run(
                [hackrf_bin],
                capture_output=True,
                text=True,
                timeout=2.5,
                check=False,
            )
            serials: List[str] = []
            for line in proc.stdout.splitlines():
                if "Serial number:" in line:
                    serials.append(line.split(":", 1)[1].strip())
            for idx, ser in enumerate(serials):
                devices.append(
                    DetectedSdrDevice(
                        index=idx,
                        driver="hackrf",
                        label=f"Great Scott Gadgets HackRF One #{idx} ({ser[-8:]})",
                        serial=ser,
                        clock_source="CLKOUT Master" if idx == 0 else "CLKIN Slave (10 MHz)",
                        supports_bias_tee=True,
                        supports_clkout=True,
                    )
                )
        except Exception:
            pass

    # 2. Check SoapySDR Python bindings if available
    if not devices:
        try:
            import SoapySDR  # type: ignore
            results = SoapySDR.Device.enumerate()
            for idx, res in enumerate(results):
                drv = res["driver"] if "driver" in res else "soapysdr"
                ser = res["serial"] if "serial" in res else f"SOAPY-{idx:02d}"
                lbl = res["label"] if "label" in res else f"SoapySDR ({drv} #{idx})"
                devices.append(
                    DetectedSdrDevice(
                        index=idx,
                        driver="soapysdr",
                        label=lbl,
                        serial=ser,
                        clock_source="Internal / External Ref",
                        supports_bias_tee=True,
                        supports_clkout=(drv == "hackrf"),
                    )
                )
        except Exception:
            pass

    # 3. Always provide Dual-HackRF Simulated Hardware channels if fewer than 2 physical SDRs found
    if len(devices) == 0:
        devices.append(
            DetectedSdrDevice(
                index=0,
                driver="simulator",
                label="HackRF One #0 [MASTER - E1/L1 1575.42 MHz] (Sim/Ready)",
                serial="0000000000000000a06063c825419c5f",
                clock_source="Internal TCXO -> CLKOUT ON (10 MHz)",
                supports_bias_tee=True,
                supports_clkout=True,
            )
        )
        devices.append(
            DetectedSdrDevice(
                index=1,
                driver="simulator",
                label="HackRF One #1 [SLAVE - E6 HAS / E5 1278.75 MHz] (Sim/Ready)",
                serial="0000000000000000b17063c829834d2a",
                clock_source="External CLKIN Synced (from HackRF #0)",
                supports_bias_tee=True,
                supports_clkout=True,
            )
        )
    elif len(devices) == 1:
        devices.append(
            DetectedSdrDevice(
                index=1,
                driver="simulator",
                label="HackRF One #1 [SLAVE - E6 HAS / E5] (Virtual Companion)",
                serial="0000000000000000b17063c829834d2a",
                clock_source="External CLKIN Synced",
                supports_bias_tee=True,
                supports_clkout=True,
            )
        )

    return devices


# Simulated satellite constellation parameters per band for realistic baseband synthesis
SIMULATED_SATELLITES: Dict[str, List[Tuple[str, int, float, int, float]]] = {
    # (constellation, svid, doppler_hz, code_delay_samples, cn0_dbhz)
    "GAL_E1": [
        ("GALILEO", 2,  -1250.0, 48, 46.5),
        ("GALILEO", 11,   750.0, 112, 48.2),
        ("GALILEO", 19, -2250.0, 185, 44.0),
        ("GALILEO", 24,  1500.0, 230, 47.1),
        ("GALILEO", 31,  -500.0, 310, 45.4),
        ("GALILEO", 36,  2000.0, 390, 43.8),
    ],
    "GPS_L1": [
        ("GPS", 3,   1000.0, 64, 45.8),
        ("GPS", 14, -1750.0, 140, 44.2),
        ("GPS", 22,   500.0, 215, 47.0),
    ],
    "GAL_E6": [
        ("GALILEO", 2,  -1015.0, 52, 45.9),
        ("GALILEO", 11,   609.0, 118, 47.6),
        ("GALILEO", 19, -1826.0, 192, 43.5),
        ("GALILEO", 24,  1218.0, 240, 46.4),
    ],
    "GAL_E5A": [
        ("GALILEO", 2,   -933.0, 45, 48.0),
        ("GALILEO", 11,   560.0, 108, 49.3),
        ("GALILEO", 24,  1120.0, 220, 47.8),
        ("GALILEO", 31,  -373.0, 295, 46.2),
    ],
    "GAL_E5B": [
        ("GALILEO", 2,   -957.0, 46, 47.5),
        ("GALILEO", 11,   574.0, 110, 48.9),
        ("GALILEO", 19, -1724.0, 180, 44.8),
        ("GALILEO", 24,  1149.0, 224, 47.4),
    ],
    "GAL_E5_ALTBOC": [
        ("GALILEO", 2,   -945.0, 46, 50.8),
        ("GALILEO", 11,   567.0, 109, 51.9),
        ("GALILEO", 19, -1702.0, 182, 48.2),
        ("GALILEO", 24,  1135.0, 222, 50.4),
    ],
}


class SdrStreamSource:
    """
    Unified IQ stream reader for a single SDR channel (HackRF #0 or HackRF #1).
    Reads a recorded IQ file (driver "file") or, only when driver "simulator" is chosen,
    synthesizes multi-satellite baseband IQ with PRN codes + CBOC/AltBOC/BPSK + Doppler + AWGN.
    Live capture from HackRF/SoapySDR/RTL-SDR is not implemented and raises SdrUnavailableError.
    """

    def __init__(self, config: SdrChannelConfig):
        self.config = config
        self.band_spec = GNSS_BANDS.get(config.band_id, GNSS_BANDS["GAL_E1"])
        self._replica_cache: Dict[Tuple[str, int, int], List[float]] = {}
        self._block_count = 0
        self._file_pair_pos = 0
        self.file_repeats = 0

    def get_hackrf_cli_command(self) -> List[str]:
        """
        Returns the exact `hackrf_transfer` command line for this channel,
        including serial selection, center frequency, sample rate, LNA/VGA gain,
        and Bias-T antenna power.
        """
        cmd = [
            "hackrf_transfer",
            "-r", "-",
            "-f", str(int(self.band_spec.center_freq_hz)),
            "-s", str(int(self.config.sample_rate_hz)),
            "-l", str(int(self.config.lna_gain_db)),
            "-g", str(int(self.config.vga_gain_db)),
            "-a", "1" if self.config.rf_amp_enable else "0",
            "-b", "1" if self.config.bias_tee_enable else "0",
        ]
        if self.config.device_serial:
            cmd.extend(["-d", self.config.device_serial])
        if self.config.clkout_enable:
            cmd.extend(["-C", "1"])
        return cmd

    def read_iq_samples(self, num_samples: int = 1024) -> List[complex]:
        """
        Reads a block of complex baseband IQ samples from the configured source.

        Only driver "simulator" synthesizes samples. Driver "file" reads the IQ file
        sequentially and raises IqFileEnd at its end, or starts it again with iq_repeat. Live capture (auto, hackrf, soapysdr, rtlsdr)
        is not implemented: those drivers raise SdrUnavailableError instead of quietly
        handing out synthetic samples.
        """
        self._block_count += 1
        if self.iq_source == "simulated":
            return self._synthesize_composite_iq(num_samples)
        if self.iq_source == "file":
            return self._read_from_iq_file(num_samples)
        raise SdrUnavailableError(self.unavailable_reason())

    @property
    def iq_source(self) -> str:
        """Where the samples come from: "simulated", "file" or "unavailable"."""
        driver = (self.config.driver or "").lower()
        if driver == "simulator":
            return "simulated"
        if driver == "file" and self.config.iq_file_path and os.path.isfile(self.config.iq_file_path):
            return "file"
        return "unavailable"

    def unavailable_reason(self) -> str:
        driver = (self.config.driver or "").lower()
        if driver == "file":
            return f"IQ file not found: {self.config.iq_file_path or '(no path given)'}"
        return (
            f"SDR channel {self.config.channel_index}: live capture with driver '{driver}' is not "
            "implemented. Use driver 'file' with a recorded IQ file, or 'simulator' for synthetic samples."
        )

    _BYTES_PER_IQ = {"int8": 2, "uint8": 2, "int16": 4, "float32": 8}

    def _read_from_iq_file(self, num_samples: int) -> List[complex]:
        """
        Reads the next num_samples IQ pairs in file order. At the end it starts again only with iq_repeat: joining the
        last sample to the first is a jump in time, so it must be asked for. A last block that is too short is not
        padded or handed out: IqFileEnd says how many samples were left.
        """
        fmt = self.config.iq_format.lower()
        if fmt not in self._BYTES_PER_IQ:
            raise SdrUnavailableError(f"Unsupported IQ format: {self.config.iq_format}")
        bytes_per_iq = self._BYTES_PER_IQ[fmt]
        path = self.config.iq_file_path  # type: ignore[assignment]
        file_pairs = os.path.getsize(path) // bytes_per_iq
        if file_pairs == 0:
            raise SdrUnavailableError(f"IQ file holds no complete sample: {path}")

        left = file_pairs - self._file_pair_pos
        if left < num_samples and not self.config.iq_repeat:
            raise IqFileEnd(f"end of IQ file: {path} ({self._file_pair_pos} samples read, {left} left, less than one block)")

        raw = bytearray()
        wanted = num_samples
        with open(path, "rb") as f:
            while wanted > 0:
                pos = self._file_pair_pos % file_pairs
                take = min(wanted, file_pairs - pos)
                f.seek(pos * bytes_per_iq)
                raw += f.read(take * bytes_per_iq)
                self._file_pair_pos = pos + take
                wanted -= take
                if wanted > 0:
                    self.file_repeats += 1

        samples: List[complex] = []
        if fmt == "int8":
            for i in range(0, len(raw), 2):
                iv, qv = struct.unpack_from("bb", raw, i)
                samples.append(complex(iv / 128.0, qv / 128.0))
        elif fmt == "uint8":
            for i in range(0, len(raw), 2):
                samples.append(complex((raw[i] - 127.5) / 127.5, (raw[i + 1] - 127.5) / 127.5))
        elif fmt == "int16":
            for i in range(0, len(raw), 4):
                iv, qv = struct.unpack_from("<hh", raw, i)
                samples.append(complex(iv / 32768.0, qv / 32768.0))
        else:
            for i in range(0, len(raw), 8):
                iv, qv = struct.unpack_from("<ff", raw, i)
                samples.append(complex(iv, qv))
        return samples

    def _get_cached_code(self, band_id: str, svid: int, num_samples: int) -> List[float]:
        key = (band_id, svid, num_samples)
        if key not in self._replica_cache:
            dur_ms = (num_samples / self.config.sample_rate_hz) * 1e3
            self._replica_cache[key] = sample_code_waveform(
                band_id, svid, self.config.sample_rate_hz, duration_ms=dur_ms
            )
        return self._replica_cache[key]

    def _synthesize_composite_iq(self, num_samples: int) -> List[complex]:
        band_id = self.config.band_id
        sat_list = list(SIMULATED_SATELLITES.get(band_id, SIMULATED_SATELLITES["GAL_E1"]))
        if band_id == "GAL_E1":
            # Also include shared-band GPS L1 C/A signals at 1575.42 MHz!
            sat_list.extend(SIMULATED_SATELLITES["GPS_L1"])

        fs = self.config.sample_rate_hz
        if HAS_NUMPY:
            n_idx = np.arange(num_samples, dtype=np.float32)
            noise = (
                np.random.normal(0.0, 0.35, num_samples)
                + 1j * np.random.normal(0.0, 0.35, num_samples)
            ).astype(np.complex64)
            composite = noise
            for const, svid, doppler_hz, delay_samp, cn0 in sat_list:
                s_band = "GPS_L1" if const == "GPS" else band_id
                code = np.array(self._get_cached_code(s_band, svid, num_samples), dtype=np.float32)
                shifted = np.roll(code, delay_samp % num_samples)
                amp = 0.65 * (10.0 ** ((cn0 - 45.0) / 40.0))
                carrier = np.exp(1j * (2.0 * math.pi * doppler_hz / fs) * n_idx)
                composite = composite + amp * shifted * carrier
            return [complex(float(c.real), float(c.imag)) for c in composite]
        else:
            composite_py = [
                complex(random.gauss(0.0, 0.35), random.gauss(0.0, 0.35))
                for _ in range(num_samples)
            ]
            for const, svid, doppler_hz, delay_samp, cn0 in sat_list:
                s_band = "GPS_L1" if const == "GPS" else band_id
                code = self._get_cached_code(s_band, svid, num_samples)
                amp = 0.65 * (10.0 ** ((cn0 - 45.0) / 40.0))
                w = 2.0 * math.pi * doppler_hz / fs
                for n in range(num_samples):
                    c_val = code[(n - delay_samp) % num_samples] * amp
                    phase = w * n
                    composite_py[n] += complex(c_val * math.cos(phase), c_val * math.sin(phase))
            return composite_py

    def compute_power_spectrum_db(self, iq_samples: List[complex], num_bins: int = 64) -> List[float]:
        """Computes a compact RF power spectral density (PSD in dBFS) for UI spectrum display."""
        n = min(len(iq_samples), 256)
        if n < 16:
            return [-60.0] * num_bins

        if HAS_NUMPY:
            arr = np.array(iq_samples[:n], dtype=np.complex64)
            window = np.hanning(n)
            spec = np.fft.fftshift(np.fft.fft(arr * window))
            pwr = (np.abs(spec) ** 2) / (n * n)
            pwr_db = 10.0 * np.log10(np.maximum(pwr, 1e-9))
            indices = np.linspace(0, n - 1, num_bins, dtype=int)
            return [round(float(pwr_db[i]), 1) for i in indices]
        else:
            from ..dsp.acquisition import _radix2_fft
            p2 = 1
            while (p2 << 1) <= n:
                p2 <<= 1
            windowed = [
                iq_samples[i] * (0.5 - 0.5 * math.cos(2.0 * math.pi * i / max(1, p2 - 1)))
                for i in range(p2)
            ]
            spec = _radix2_fft(windowed, inverse=False)
            half = p2 // 2
            shifted = spec[half:] + spec[:half]
            pwr_db = [
                round(10.0 * math.log10(max((c.real * c.real + c.imag * c.imag) / (p2 * p2), 1e-9)), 1)
                for c in shifted
            ]
            step = max(1, len(pwr_db) // num_bins)
            return pwr_db[::step][:num_bins]
