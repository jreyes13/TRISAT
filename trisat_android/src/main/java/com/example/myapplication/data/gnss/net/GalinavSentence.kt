package com.example.myapplication.data.gnss.net

import com.example.myapplication.data.gnss.usb.SfrbxGalileoPage
import com.example.myapplication.data.gnss.usb.UbxNmeaFramer

/**
 * Parser for the `$GALINAV,<svid>,<wordType>,<64 hex digits>*hh` sentence sent by the TRISAT ESP32
 * bridge (`trisat_hw/esp32/esp32_hybrid_bridge`). The hex digits are the 8 little-endian words of a
 * u-blox UBX-RXM-SFRBX Galileo E1 page, exactly as received; the firmware does not forward E5b.
 *
 * Sentences with extra fields (the form used by the TRISAT simulators and the Windows relay, which
 * append the OSNMA bits) are rejected, so simulated pages cannot enter the live pipeline here.
 */
object GalinavSentence {
    private const val HEAD = "\$GALINAV"
    private const val SFRBX_BYTES = 32
    private const val SIG_ID_E1B = 1

    fun isGalinav(sentence: String): Boolean = sentence.startsWith("$HEAD,")

    /** Returns null unless the checksum is valid and the sentence carries one complete E1 page. */
    fun parse(sentence: String): SfrbxGalileoPage? {
        if (!isGalinav(sentence) || !UbxNmeaFramer.nmeaChecksumValid(sentence)) return null
        val fields = sentence.substringBeforeLast('*').split(',')
        if (fields.size != 4) return null
        val svid = fields[1].toIntOrNull()?.takeIf { it in 1..36 } ?: return null
        val hex = fields[3]
        if (hex.length != SFRBX_BYTES * 2) return null
        val words = ByteArray(SFRBX_BYTES)
        for (i in words.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            words[i] = ((hi shl 4) or lo).toByte()
        }
        return SfrbxGalileoPage(svid, SIG_ID_E1B, words)
    }
}
