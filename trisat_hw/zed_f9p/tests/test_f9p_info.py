import unittest

from trisat_hw.zed_f9p import f9p_info


def build_sfrbx_words(word_type=5, osnma=0x827BB238C8, corrupt=False):
    """Galileo I/NAV page in u-blox SFRBX layout: even half at bit 0, odd half at bit 128."""
    odd = f9p_info.SFRBX_ODD_OFFSET_BITS
    bits = 0

    def put(value, offset, length):
        nonlocal bits
        bits |= (value & ((1 << length) - 1)) << (256 - offset - length)

    put(0, 0, 1)                 # even
    put(word_type, 2, 6)         # word type (first 6 data bits)
    put(0x123456789ABC, 8, 48)   # some even-page data
    put(1, odd, 1)               # odd
    put(0xBEEF, odd + 2, 16)     # data_j
    put(osnma, odd + 18, 40)
    crc_input = (f9p_info.get_bits(bits, 0, 114) << 82) | f9p_info.get_bits(bits, odd, 82)
    put(f9p_info.crc24q(crc_input.to_bytes(25, "big")), odd + 82, 24)
    if corrupt:
        bits ^= 1 << 200
    raw = bits.to_bytes(32, "big")
    return b"".join(raw[i:i + 4][::-1] for i in range(0, 32, 4))  # each word little-endian


class TestF9pInfo(unittest.TestCase):
    def test_crc24q_check_value(self):
        self.assertEqual(f9p_info.crc24q(b"123456789"), 0xCDE703)

    def test_decodes_valid_page(self):
        ok, wt, osnma = f9p_info.decode_galileo_sfrbx(build_sfrbx_words())
        self.assertTrue(ok)
        self.assertEqual(wt, 5)
        self.assertEqual(osnma, "827BB238C8")

    def test_odd_flag_is_msb_of_word4(self):
        words = build_sfrbx_words()
        self.assertEqual(words[19] >> 7, 1)  # word 4, little-endian, most significant byte
        self.assertEqual(words[3] >> 7, 0)
        self.assertEqual(words[3] & 0x3F, 5)  # word type in bits 29..24 of word 0

    def test_corrupted_page_fails_crc(self):
        ok, _, _ = f9p_info.decode_galileo_sfrbx(build_sfrbx_words(corrupt=True))
        self.assertFalse(ok)

    def test_valget_parsing(self):
        payload = bytes([1, 0, 0, 0]) + (0x10310021).to_bytes(4, "little") + b"\x01" \
            + (0x20910234).to_bytes(4, "little") + b"\x00"
        self.assertEqual(f9p_info.parse_valget(payload), {0x10310021: 1, 0x20910234: 0})


if __name__ == "__main__":
    unittest.main()
