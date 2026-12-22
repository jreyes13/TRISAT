"""Bounded, offset-zero input for an offline E1-B acquisition search."""

from struct import Struct
from typing import List, Optional

_FORMATS = {
    "int8": (Struct("<bb"), 0, 128),
    "uint8": (Struct("<BB"), 127.5, 127.5),
    "int16": (Struct("<hh"), 0, 32768),
    "float32": (Struct("<ff"), 0, 1),
}


def read_window(path: Optional[str], fmt: str, count: int) -> List[complex]:
    if not path or count <= 0:
        raise ValueError("A capture path and positive window size are required.")
    if fmt.lower() not in _FORMATS:
        raise ValueError(f"Unsupported IQ capture format: {fmt}")
    pair, bias, scale = _FORMATS[fmt.lower()]
    with open(path, "rb") as stream:
        raw = stream.read(pair.size * count)
    if len(raw) != pair.size * count:
        return []
    return [complex((i - bias) / scale, (q - bias) / scale) for i, q in pair.iter_unpack(raw)]
