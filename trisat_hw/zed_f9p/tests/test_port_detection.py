import unittest
from types import SimpleNamespace
from unittest.mock import patch

from serial.tools import list_ports

from trisat_hw.zed_f9p import f9p_bridge, f9p_factory_reset


def port(device, vid=None, description="", manufacturer=""):
    return SimpleNamespace(device=device, vid=vid, description=description, manufacturer=manufacturer)


SXBLUE_FTDI = port("/dev/ttyUSB0", vid=0x0403, description="FT230X Basic UART")
UBLOX_F9P = port("COM7", vid=0x1546, description="u-blox GNSS receiver")


class TestBridgePortDetection(unittest.TestCase):
    def test_explicit_port_wins(self):
        self.assertEqual(f9p_bridge.find_f9p_port("COM5"), "COM5")

    def test_prefers_ublox_vendor_id(self):
        with patch.object(list_ports, "comports", return_value=[SXBLUE_FTDI, UBLOX_F9P]):
            self.assertEqual(f9p_bridge.find_f9p_port(), "COM7")

    def test_never_guesses_a_generic_usb_uart(self):
        with patch.object(list_ports, "comports", return_value=[SXBLUE_FTDI]), \
             patch.object(f9p_bridge.glob, "glob", side_effect=lambda p: ["/dev/ttyUSB0"] if "ttyUSB" in p else []), \
             patch("builtins.print"):
            self.assertIsNone(f9p_bridge.find_f9p_port())

    def test_falls_back_to_cdc_acm_node(self):
        with patch.object(list_ports, "comports", return_value=[]), \
             patch.object(f9p_bridge.glob, "glob", side_effect=lambda p: ["/dev/ttyACM0"] if "ttyACM" in p else []), \
             patch("builtins.print"):
            self.assertEqual(f9p_bridge.find_f9p_port(), "/dev/ttyACM0")


class TestFactoryResetPortDetection(unittest.TestCase):
    def test_requires_ublox_vendor_id_without_explicit_port(self):
        with patch.object(f9p_factory_reset.list_ports, "comports", return_value=[SXBLUE_FTDI]):
            self.assertIsNone(f9p_factory_reset.find_port())

    def test_accepts_ublox_vendor_id(self):
        with patch.object(f9p_factory_reset.list_ports, "comports", return_value=[SXBLUE_FTDI, UBLOX_F9P]):
            self.assertEqual(f9p_factory_reset.find_port(), "COM7")

    def test_exits_before_opening_any_port_when_nothing_matches(self):
        with patch.object(f9p_factory_reset.list_ports, "comports", return_value=[]), \
             patch.object(f9p_factory_reset.serial, "Serial") as serial_open, \
             patch("builtins.print"):
            with self.assertRaises(SystemExit):
                f9p_factory_reset.main([])
            serial_open.assert_not_called()


if __name__ == "__main__":
    unittest.main()
