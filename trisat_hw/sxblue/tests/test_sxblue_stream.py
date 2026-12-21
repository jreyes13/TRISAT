"""Tests for the SXblue FTDI and stream handling (audit F26). No receiver or pyusb needed."""

from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from sxblue_stream import (  # noqa: E402
    SxblueStreamSplitter,
    bin_checksum,
    strip_ftdi_status,
)

STATUS = b"\x01\x60"


def bin_message(block_id: int, data: bytes, checksum: int | None = None) -> bytes:
    checksum = bin_checksum(data) if checksum is None else checksum
    return (b"$BIN" + block_id.to_bytes(2, "little") + len(data).to_bytes(2, "little") + data
            + checksum.to_bytes(2, "little") + b"\r\n")


class FtdiStatusTests(unittest.TestCase):
    def test_a_status_only_packet_carries_no_data(self):
        self.assertEqual(strip_ftdi_status(STATUS), b"")

    def test_a_short_read_is_never_kept_as_data(self):
        self.assertEqual(strip_ftdi_status(b"\x01"), b"")
        self.assertEqual(strip_ftdi_status(b""), b"")

    def test_the_status_bytes_of_every_packet_are_dropped(self):
        first = STATUS + bytes(range(62))
        second = STATUS + b"$GPGGA"
        self.assertEqual(strip_ftdi_status(first + second), bytes(range(62)) + b"$GPGGA")


class SplitterTests(unittest.TestCase):
    def test_nmea_sentences_split_across_packets(self):
        s = SxblueStreamSplitter()
        self.assertEqual(s.feed(b"$GPGGA,1,2"), [])
        items = s.feed(b",3*00\r\n$GPRMC,4*00\r\n")
        self.assertEqual([(i.kind, i.text) for i in items], [("nmea", "$GPGGA,1,2,3*00"), ("nmea", "$GPRMC,4*00")])
        self.assertEqual(s.pending, 0)

    def test_a_bin_message_with_a_line_feed_inside_stays_whole(self):
        data = b"\x01\x0a\x02\x0a\x03"
        message = bin_message(94, data)
        items = SxblueStreamSplitter().feed(message + b"$GPGGA*00\r\n")
        self.assertEqual([i.kind for i in items], ["bin", "nmea"])
        self.assertEqual(items[0].data, message)
        self.assertTrue(items[0].checksum_ok)

    def test_a_partial_bin_message_waits_for_the_rest(self):
        message = bin_message(95, bytes(range(40)))
        s = SxblueStreamSplitter()
        self.assertEqual(s.feed(message[:2]), [])
        self.assertEqual(s.feed(message[2:6]), [])
        self.assertEqual(s.feed(message[6:30]), [])
        items = s.feed(message[30:])
        self.assertEqual(len(items), 1)
        self.assertEqual(items[0].data, message)

    def test_a_bad_checksum_is_reported_not_hidden(self):
        message = bin_message(94, b"\x10\x20", checksum=0x1234)
        items = SxblueStreamSplitter().feed(message)
        self.assertEqual(items[0].kind, "bin")
        self.assertFalse(items[0].checksum_ok)

    def test_a_broken_bin_frame_resynchronises_on_the_next_sentence(self):
        broken = b"$BIN" + (94).to_bytes(2, "little") + (3).to_bytes(2, "little") + b"\x01\x02\x03" + b"\x06\x00XX"
        items = SxblueStreamSplitter().feed(broken + b"$GPGGA*00\r\n")
        self.assertEqual(items[-1].kind, "nmea")
        self.assertEqual(items[-1].text, "$GPGGA*00")
        self.assertTrue(all(i.kind == "raw" for i in items[:-1]))

    def test_an_absurd_bin_length_is_noise(self):
        bogus = b"$BIN" + (94).to_bytes(2, "little") + (60000).to_bytes(2, "little")
        items = SxblueStreamSplitter().feed(bogus + b"$GPGGA*00\r\n")
        self.assertEqual([i.kind for i in items], ["raw", "nmea"])

    def test_noise_before_a_sentence_is_kept_apart_and_blank_lines_dropped(self):
        items = SxblueStreamSplitter().feed(b"\xff\xfe\r\n\r\n$GPGGA*00\r\n")
        self.assertEqual([(i.kind, i.data) for i in items], [("raw", b"\xff\xfe\r\n\r\n"), ("nmea", b"$GPGGA*00")])

    def test_a_dollar_line_with_binary_bytes_is_not_nmea(self):
        items = SxblueStreamSplitter().feed(b"$GP\x00GA\r\n$GPGGA*00\r\n")
        self.assertEqual([i.kind for i in items], ["raw", "nmea"])

    def test_ftdi_reads_end_to_end(self):
        message = bin_message(94, b"\x0a" * 10)
        stream = b"$GPGGA*00\r\n" + message
        reads = [STATUS + stream[i:i + 62] for i in range(0, len(stream), 62)] + [STATUS]
        s = SxblueStreamSplitter()
        items = [item for read in reads for item in s.feed(strip_ftdi_status(read))]
        self.assertEqual([i.kind for i in items], ["nmea", "bin"])
        self.assertEqual(items[1].data, message)


if __name__ == "__main__":
    unittest.main()
