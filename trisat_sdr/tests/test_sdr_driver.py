"""IQ source selection: synthetic samples only on explicit request (audit F06) and
sequential IQ file reads without skipped or repeated samples (audit F21)."""

import os
import struct
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

from trisat_sdr.config import ReceiverConfig, SdrChannelConfig
from trisat_sdr.drivers.sdr_driver import IqFileEnd, SdrStreamSource, SdrUnavailableError


class IqSourceSelectionTests(unittest.TestCase):
    def test_default_configuration_is_the_explicit_simulator(self):
        cfg = ReceiverConfig()
        self.assertEqual(cfg.primary_sdr.driver, "simulator")
        self.assertEqual(cfg.secondary_sdr.driver, "simulator")

    def test_hardware_drivers_never_synthesize(self):
        for driver in ("auto", "hackrf", "soapysdr", "rtlsdr"):
            source = SdrStreamSource(SdrChannelConfig(driver=driver))
            with mock.patch.object(SdrStreamSource, "_synthesize_composite_iq") as synth:
                with self.assertRaises(SdrUnavailableError):
                    source.read_iq_samples(64)
                synth.assert_not_called()
            self.assertEqual(source.iq_source, "unavailable")

    def test_missing_file_never_synthesizes(self):
        for path in (None, "/nonexistent/capture.bin"):
            source = SdrStreamSource(SdrChannelConfig(driver="file", iq_file_path=path))
            with mock.patch.object(SdrStreamSource, "_synthesize_composite_iq") as synth:
                with self.assertRaises(SdrUnavailableError):
                    source.read_iq_samples(64)
                synth.assert_not_called()

    def test_simulator_is_labelled_simulated(self):
        source = SdrStreamSource(SdrChannelConfig(driver="simulator", sample_rate_hz=2.046e6))
        self.assertEqual(source.iq_source, "simulated")
        self.assertEqual(len(source.read_iq_samples(256)), 256)


class IqFileReadTests(unittest.TestCase):
    FORMATS = {
        "int8": (lambda k: struct.pack("bb", (k % 200) - 100, -((k % 200) - 100)), lambda c: round(c.real * 128)),
        "uint8": (lambda k: bytes([k % 256, 255 - k % 256]), lambda c: round(c.real * 127.5 + 127.5)),
        "int16": (lambda k: struct.pack("<hh", k - 500, 500 - k), lambda c: round(c.real * 32768)),
        "float32": (lambda k: struct.pack("<ff", float(k), -float(k)), lambda c: round(c.real)),
    }

    def _expected(self, fmt, k):
        return {"int8": (k % 200) - 100, "uint8": k % 256, "int16": k - 500, "float32": k}[fmt]

    def test_with_repeat_reads_every_sample_in_order_and_starts_again(self):
        pairs = 1000
        for fmt, (pack, decode) in self.FORMATS.items():
            with self.subTest(fmt=fmt), tempfile.TemporaryDirectory() as tmp:
                path = os.path.join(tmp, "capture.bin")
                with open(path, "wb") as f:
                    for k in range(pairs):
                        f.write(pack(k))
                source = SdrStreamSource(SdrChannelConfig(driver="file", iq_file_path=path, iq_format=fmt, iq_repeat=True))
                self.assertEqual(source.iq_source, "file")
                got = []
                for size in (1024, 512, 300, 512):  # mixed block sizes, as in the receiver
                    block = source.read_iq_samples(size)
                    self.assertEqual(len(block), size)
                    got.extend(decode(c) for c in block)
                want = [self._expected(fmt, k % pairs) for k in range(len(got))]
                self.assertEqual(got, want)
                self.assertEqual(source.file_repeats, 2)

    def _numbered_file(self, tmp, fmt, count, extra=b""):
        """count IQ pairs numbered from 1."""
        pack = {
            "int8": lambda k: struct.pack("bb", k, -k), "uint8": lambda k: bytes([k, 255 - k]),
            "int16": lambda k: struct.pack("<hh", k, -k), "float32": lambda k: struct.pack("<ff", k, -k),
        }[fmt]
        path = os.path.join(tmp, f"{fmt}.bin")
        with open(path, "wb") as f:
            f.write(b"".join(pack(k) for k in range(1, count + 1)) + extra)
        return path

    def test_eight_pairs_in_four_blocks_then_the_end(self):
        """The audit's check: 1 to 8 in the four formats, then the end of the file, never sample 1 again."""
        for fmt, (_, decode) in self.FORMATS.items():
            with self.subTest(fmt=fmt), tempfile.TemporaryDirectory() as tmp:
                source = SdrStreamSource(SdrChannelConfig(
                    driver="file", iq_file_path=self._numbered_file(tmp, fmt, 8, extra=b"\x01"), iq_format=fmt))
                got = [decode(c) for _ in range(4) for c in source.read_iq_samples(2)]
                self.assertEqual(got, list(range(1, 9)))
                for _ in range(2):
                    with self.assertRaises(IqFileEnd):
                        source.read_iq_samples(2)
                self.assertEqual(source.file_repeats, 0)

    def test_a_short_last_block_is_not_padded(self):
        with tempfile.TemporaryDirectory() as tmp:
            source = SdrStreamSource(SdrChannelConfig(driver="file", iq_file_path=self._numbered_file(tmp, "int8", 5)))
            source.read_iq_samples(4)
            with self.assertRaisesRegex(IqFileEnd, "4 samples read, 1 left"):
                source.read_iq_samples(4)

    def test_the_program_stops_at_the_end_unless_told_to_repeat(self):
        """The command itself: a file with samples for three epochs, with and without --iq-repeat."""
        root = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "capture.bin")
            with open(path, "wb") as f:
                f.write(bytes((k * 7) % 251 for k in range(2 * (1024 + 3 * 512))))
            for extra, epochs, finished in (([], 3, True), (["--iq-repeat"], 5, False)):
                with self.subTest(extra=extra):
                    run = subprocess.run(
                        [sys.executable, "-m", "trisat_sdr.main", "--driver", "file", "--iq-file", path, "--single-sdr",
                         "--headless", "--epochs", "5", "--udp-port", "59005", "--tcp-port", "0", *extra],
                        cwd=root, capture_output=True, text=True, timeout=60)
                    self.assertEqual(run.returncode, 0, run.stderr)
                    self.assertEqual("Finished: end of IQ file" in run.stdout, finished, run.stdout)
                    self.assertEqual(f"[Epoch {epochs:04d}]" in run.stdout, True, run.stdout)
                    self.assertNotIn(f"[Epoch {epochs + 1:04d}]", run.stdout)


if __name__ == "__main__":
    unittest.main()
