package com.example.myapplication.data.gnss.net

import com.example.myapplication.data.gnss.usb.UbxNmeaFramer

/**
 * `$PTRSRAWX,<hex UBX-RXM-RAWX payload>*HH`: the ESP32 bridge's Wi-Fi relay of the receiver's measurements
 * (Galileo only, up to 22 per epoch, about 1.5 KB per sentence). Same checks as the Apple app's
 * `UbxRawxParser.parseRelaySentence` and the desktop `TransportIntake.TryParseRawxRelay` (audit F22).
 */
object RawxRelaySentence {
    private const val HEAD = "\$PTRSRAWX,"
    private const val RAWX_HEADER = 16
    private const val RAWX_MEASUREMENT = 32

    /** Longest relay sentence: header, 255 measurements in hex, checksum. Used to size the UDP framer. */
    const val MAX_LENGTH = 16 + 2 * (RAWX_HEADER + RAWX_MEASUREMENT * 255) + 4

    fun isRelay(sentence: String): Boolean = sentence.startsWith(HEAD)

    /** The RAWX payload, or null unless the checksum is valid and the payload holds exactly the measurements its header announces. */
    fun payload(sentence: String): ByteArray? {
        if (!isRelay(sentence) || !UbxNmeaFramer.nmeaChecksumValid(sentence)) return null
        val hex = sentence.substring(HEAD.length, sentence.lastIndexOf('*'))
        if (hex.length % 2 != 0 || hex.length < RAWX_HEADER * 2) return null
        val bytes = ByteArray(hex.length / 2)
        for (i in bytes.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            bytes[i] = ((hi shl 4) or lo).toByte()
        }
        val count = bytes[11].toInt() and 0xFF
        return bytes.takeIf { it.size == RAWX_HEADER + RAWX_MEASUREMENT * count }
    }
}

/**
 * When to send the next `TRISAT_PING` to the ESP32 bridge. The bridge sends unicast to clients that pinged in the last
 * 15 s and broadcasts only while there are none, so a phone that never pings loses the stream as soon as an iPhone,
 * iPad or desktop registers (audit F23). Every 5 s leaves room for a lost ping.
 */
class BridgeRegistration(private val intervalMillis: Long = 5_000L) {
    private var lastSentMillis: Long? = null

    fun due(nowMillis: Long): Boolean {
        val last = lastSentMillis
        if (last != null && nowMillis - last < intervalMillis && nowMillis >= last) return false
        lastSentMillis = nowMillis
        return true
    }

    companion object {
        const val PING = "TRISAT_PING"

        /** A ping from another client on the same network: not telemetry, and not a sender to lock onto. */
        fun isPing(datagram: ByteArray, length: Int): Boolean =
            length <= PING.length + 4 && String(datagram, 0, length, Charsets.US_ASCII).trim() == PING
    }
}
