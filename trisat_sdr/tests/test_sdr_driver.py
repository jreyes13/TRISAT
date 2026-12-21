"""IQ source selection: synthetic samples only on explicit request (audit F06) and
sequential IQ file reads without skipped or repeated samples (audit F21)."""

import os
import struct
import tempfile
import unittest
from unittest import mock

from trisat_sdr.config import ReceiverConfig, SdrChannelConfig
from trisat_sdr.drivers.sdr_driver import SdrStreamSource, SdrUnavailableError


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

    def test_reads_every_sample_once_in_order_and_wraps(self):
        pairs = 1000
        for fmt, (pack, decode) in self.FORMATS.items():
            with self.subTest(fmt=fmt), tempfile.TemporaryDirectory() as tmp:
                path = os.path.join(tmp, "capture.bin")
                with open(path, "wb") as f:
                    for k in range(pairs):
                        f.write(pack(k))
                source = SdrStreamSource(SdrChannelConfig(driver="file", iq_file_path=path, iq_format=fmt))
                self.assertEqual(source.iq_source, "file")
                got = []
                for size in (1024, 512, 300, 512):  # mixed block sizes, as in the receiver
                    block = source.read_iq_samples(size)
                    self.assertEqual(len(block), size)
                    got.extend(decode(c) for c in block)
                want = [self._expected(fmt, k % pairs) for k in range(len(got))]
                self.assertEqual(got, want)


if __name__ == "__main__":
    unittest.main()
