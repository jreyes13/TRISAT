"""
sxblue_stream.py
----------------
Byte handling shared by the SXblue scripts, kept free of pyusb so it can be unit tested (audit F26).

Two steps:

1. strip_ftdi_status: an FTDI USB IN packet starts with 2 modem status bytes, and a read longer than the endpoint's
   max packet size carries those 2 bytes again at the start of every packet. A packet with only the 2 status bytes
   carries no data at all (the old code forwarded those 2 bytes as data).
2. SxblueStreamSplitter: cuts the byte stream into NMEA sentences and $BIN binary messages. A $BIN message is framed
   by its length field, not by line feeds, because its binary payload can contain 0x0A (the old code split on LF
   first and cut such messages in two).

The $BIN layout assumed here is the Hemisphere GNSS one used by the SXblue firmware:
"$BIN", block id (uint16 LE), data length (uint16 LE), data, checksum (uint16 LE, sum of the data bytes), CR LF.
It has not yet been confirmed against a real SXblue receiver: the splitter checks the CR LF framing and reports the
checksum result, but it forwards a message whatever the checksum says, because the consumers validate.
"""

from __future__ import annotations

from dataclasses import dataclass

FTDI_STATUS_BYTES = 2
FTDI_DEFAULT_PACKET_SIZE = 64

BIN_SYNC = b"$BIN"
BIN_HEADER_SIZE = 8          # "$BIN" + block id + data length
BIN_TRAILER_SIZE = 4         # checksum + CR LF
BIN_MAX_DATA_LENGTH = 1024   # longer length fields are treated as corrupt and the splitter resynchronises
MAX_NMEA_LENGTH = 256        # a "$" line longer than this without LF is treated as noise


def strip_ftdi_status(raw: bytes, packet_size: int = FTDI_DEFAULT_PACKET_SIZE) -> bytes:
    """Return the data bytes of one FTDI read, dropping the 2 status bytes at the start of every packet."""
    if packet_size <= FTDI_STATUS_BYTES:
        raise ValueError("packet_size must be larger than the FTDI status bytes")
    data = bytearray()
    for start in range(0, len(raw), packet_size):
        data += raw[start + FTDI_STATUS_BYTES:start + packet_size]
    return bytes(data)


@dataclass(frozen=True)
class StreamItem:
    """kind is "nmea" (text, no line ending), "bin" (whole $BIN message) or "raw" (bytes that matched neither)."""

    kind: str
    data: bytes
    checksum_ok: bool | None = None  # $BIN only

    @property
    def text(self) -> str:
        return self.data.decode("ascii", errors="replace")


def bin_checksum(data: bytes) -> int:
    return sum(data) & 0xFFFF


class SxblueStreamSplitter:
    """Feed it data bytes (after strip_ftdi_status); it returns every complete item. Partial input is kept."""

    def __init__(self) -> None:
        self._buffer = bytearray()

    @property
    def pending(self) -> int:
        return len(self._buffer)

    def feed(self, data: bytes) -> list[StreamItem]:
        self._buffer += data
        items: list[StreamItem] = []
        while self._buffer:
            item, consumed = self._next()
            if consumed == 0:
                break  # wait for more bytes
            del self._buffer[:consumed]
            if item is not None:
                items.append(item)
        return items

    def _next(self) -> tuple[StreamItem | None, int]:
        buf = self._buffer
        if buf[0] != ord("$"):
            return self._noise_until_next_dollar(start=0)

        if len(buf) < len(BIN_SYNC) and BIN_SYNC.startswith(bytes(buf)):
            return None, 0  # could still become "$BIN"
        if buf.startswith(BIN_SYNC):
            return self._bin()
        return self._nmea()

    def _bin(self) -> tuple[StreamItem | None, int]:
        buf = self._buffer
        if len(buf) < BIN_HEADER_SIZE:
            return None, 0
        length = int.from_bytes(buf[6:8], "little")
        if length > BIN_MAX_DATA_LENGTH:
            return self._noise_until_next_dollar(start=1)
        total = BIN_HEADER_SIZE + length + BIN_TRAILER_SIZE
        if len(buf) < total:
            return None, 0
        message = bytes(buf[:total])
        if message[-2:] != b"\r\n":
            return self._noise_until_next_dollar(start=1)
        data = message[BIN_HEADER_SIZE:BIN_HEADER_SIZE + length]
        checksum = int.from_bytes(message[BIN_HEADER_SIZE + length:BIN_HEADER_SIZE + length + 2], "little")
        return StreamItem("bin", message, checksum_ok=checksum == bin_checksum(data)), total

    def _nmea(self) -> tuple[StreamItem | None, int]:
        buf = self._buffer
        end = buf.find(b"\n")
        if end < 0:
            if len(buf) > MAX_NMEA_LENGTH:
                return self._noise_until_next_dollar(start=1)
            return None, 0
        line = bytes(buf[:end]).rstrip(b"\r")
        if end > MAX_NMEA_LENGTH or any(b < 32 or b > 126 for b in line):
            return self._noise_until_next_dollar(start=1)
        return StreamItem("nmea", line), end + 1

    def _noise_until_next_dollar(self, start: int) -> tuple[StreamItem | None, int]:
        buf = self._buffer
        nxt = buf.find(b"$", start)
        end = len(buf) if nxt < 0 else nxt
        noise = bytes(buf[:end])
        if noise.strip(b"\r\n") == b"":
            return None, end
        return StreamItem("raw", noise), end
