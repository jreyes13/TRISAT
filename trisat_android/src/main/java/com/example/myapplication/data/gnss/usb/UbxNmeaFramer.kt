package com.example.myapplication.data.gnss.usb

/** One complete message read from a u-blox receiver byte stream. */
sealed interface ReceiverFrame {
    /** NMEA sentence without CR/LF, checksum already verified. */
    data class Nmea(val sentence: String) : ReceiverFrame

    /** UBX message with a valid Fletcher checksum. */
    class Ubx(val msgClass: Int, val msgId: Int, val payload: ByteArray) : ReceiverFrame
}

/**
 * Splits a mixed u-blox USB byte stream (NMEA text interleaved with binary UBX) into complete,
 * checksum-valid frames. Chunks may be split anywhere; partial frames are kept until the rest
 * arrives. Corrupt or oversized frames are skipped one byte at a time so the framer resynchronises.
 * Kotlin counterpart of `trisat_hw/zed_f9p/f9p_stream.py`.
 */
class UbxNmeaFramer(
    private val maxUbxPayload: Int = 8192,
    private val maxNmeaLength: Int = 256
) {
    private var buffer = ByteArray(4096)
    private var size = 0

    fun feed(chunk: ByteArray, length: Int = chunk.size): List<ReceiverFrame> {
        append(chunk, length)
        val frames = mutableListOf<ReceiverFrame>()
        var pos = 0
        while (pos < size) {
            val b = buffer[pos].toInt() and 0xFF
            when {
                b == UBX_SYNC1 -> {
                    if (pos + 1 >= size) break
                    if ((buffer[pos + 1].toInt() and 0xFF) != UBX_SYNC2) { pos++; continue }
                    if (pos + 6 > size) break
                    val len = (buffer[pos + 4].toInt() and 0xFF) or ((buffer[pos + 5].toInt() and 0xFF) shl 8)
                    if (len > maxUbxPayload) { pos++; continue }
                    val total = 8 + len
                    if (pos + total > size) break
                    if (ubxChecksumValid(pos, len)) {
                        frames += ReceiverFrame.Ubx(
                            msgClass = buffer[pos + 2].toInt() and 0xFF,
                            msgId = buffer[pos + 3].toInt() and 0xFF,
                            payload = buffer.copyOfRange(pos + 6, pos + 6 + len)
                        )
                        pos += total
                    } else {
                        pos++
                    }
                }
                b == '$'.code -> {
                    val end = findNmeaEnd(pos)
                    when {
                        end == NMEA_INCOMPLETE -> {
                            if (size - pos >= maxNmeaLength) pos++ else break
                        }
                        end == NMEA_INVALID -> pos++
                        else -> {
                            val sentence = String(buffer, pos, end - pos, Charsets.US_ASCII).trimEnd('\r')
                            if (nmeaChecksumValid(sentence)) {
                                frames += ReceiverFrame.Nmea(sentence)
                                pos = end + 1
                            } else {
                                pos++
                            }
                        }
                    }
                }
                else -> pos++
            }
        }
        consume(pos)
        return frames
    }

    /** Index of the terminating '\n', NMEA_INCOMPLETE if more bytes are needed, NMEA_INVALID on a non-text byte. */
    private fun findNmeaEnd(start: Int): Int {
        val limit = minOf(size, start + maxNmeaLength)
        for (i in start + 1 until limit) {
            val c = buffer[i].toInt() and 0xFF
            if (c == '\n'.code) return i
            if (c == '\r'.code) continue
            if (c < 0x20 || c > 0x7E || c == '$'.code) return NMEA_INVALID
        }
        return if (limit - start >= maxNmeaLength) NMEA_INVALID else NMEA_INCOMPLETE
    }

    private fun ubxChecksumValid(pos: Int, len: Int): Boolean {
        var ckA = 0
        var ckB = 0
        for (i in pos + 2 until pos + 6 + len) {
            ckA = (ckA + (buffer[i].toInt() and 0xFF)) and 0xFF
            ckB = (ckB + ckA) and 0xFF
        }
        return ckA == (buffer[pos + 6 + len].toInt() and 0xFF) &&
            ckB == (buffer[pos + 7 + len].toInt() and 0xFF)
    }

    private fun append(chunk: ByteArray, length: Int) {
        if (length <= 0) return
        if (size + length > buffer.size) {
            buffer = buffer.copyOf(maxOf(buffer.size * 2, size + length))
        }
        System.arraycopy(chunk, 0, buffer, size, length)
        size += length
    }

    private fun consume(count: Int) {
        if (count <= 0) return
        System.arraycopy(buffer, count, buffer, 0, size - count)
        size -= count
    }

    companion object {
        const val UBX_SYNC1 = 0xB5
        const val UBX_SYNC2 = 0x62
        private const val NMEA_INCOMPLETE = -1
        private const val NMEA_INVALID = -2

        /** `$...*hh` with a matching XOR checksum. Sentences without a checksum are rejected. */
        fun nmeaChecksumValid(sentence: String): Boolean {
            val star = sentence.lastIndexOf('*')
            if (!sentence.startsWith("$") || star < 1 || star + 3 != sentence.length) return false
            val expected = sentence.substring(star + 1).toIntOrNull(16) ?: return false
            var sum = 0
            for (i in 1 until star) sum = sum xor sentence[i].code
            return sum == expected
        }
    }
}
