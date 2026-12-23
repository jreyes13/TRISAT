package com.example.myapplication.data.gnss.engine

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Assisted OSNMA (remote GST and 40-bit bitwise cross-check) is switched off for now: the card is hidden
 * and the app never contacts the server. The client code stays so it can be switched back on here.
 */
object AssistedOsnmaFeature {
    val ENABLED = false
}

/**
 * Galileo System Time (GST: Week Number since 1999-08-22 00:00:00 UTC + Time of Week in seconds).
 */
data class GstTime(
    val weekNumber: Int,
    val towSeconds: Int
) {
    val totalSeconds: Long
        get() = weekNumber.toLong() * SECONDS_PER_WEEK + towSeconds.toLong()

    val formatted: String
        get() = String.format(Locale.US, "WN %d · TOW %06ds", weekNumber, towSeconds)

    companion object {
        const val SECONDS_PER_WEEK = 604_800
        const val DEFAULT_LEAP_SECONDS = 18
        const val GALILEO_EPOCH_UNIX_SECONDS = 935_280_000L // 1999-08-22T00:00:00Z

        fun fromUtcMillis(utcMillis: Long, leapSeconds: Int = DEFAULT_LEAP_SECONDS): GstTime {
            val elapsedSec = (utcMillis / 1000L) - GALILEO_EPOCH_UNIX_SECONDS + leapSeconds
            if (elapsedSec < 0L) return GstTime(0, 0)
            val wn = (elapsedSec / SECONDS_PER_WEEK).toInt()
            val tow = (elapsedSec % SECONDS_PER_WEEK).toInt()
            return GstTime(wn, tow)
        }

        fun fromTotalSeconds(totalSeconds: Long): GstTime {
            if (totalSeconds < 0L) return GstTime(0, 0)
            return GstTime(
                weekNumber = (totalSeconds / SECONDS_PER_WEEK).toInt(),
                towSeconds = (totalSeconds % SECONDS_PER_WEEK).toInt()
            )
        }
    }
}

data class ParsedGalileoINavPage(
    val svid: Int,
    val wordType: Int,
    val hkrootHex: String,
    val mackHex: String,
    val osnma40Hex: String,
    val crcValid: Boolean,
    val decodedGst: GstTime?,
    val decodedTowOnly: Int?,
    /** The 128-bit I/NAV word (even part data + odd part data), MSB first. */
    val data128: ByteArray
) {
    val hasNonZeroOsnma: Boolean
        get() = osnma40Hex != "0000000000"
}

/**
 * Clean-room bit-exact Galileo E1-B I/NAV nominal page parser per Galileo OS SIS ICD v2.1.
 * Supports Android GnssNavigationMessage TYPE_GAL_I (228 bits in 29 bytes), full 240-bit pages and UBX-RXM-SFRBX.
 */
object GalileoINavBitParser {
    private const val CRC24Q_POLY = 0x1864CFB

    fun computeCrc24q(bytes: ByteArray): Int {
        var crc = 0
        for (b in bytes) {
            crc = crc xor ((b.toInt() and 0xFF) shl 16)
            for (i in 0 until 8) {
                crc = crc shl 1
                if ((crc and 0x1000000) != 0) {
                    crc = crc xor CRC24Q_POLY
                }
            }
        }
        return crc and 0xFFFFFF
    }

    fun parseFull240Bit(svid: Int, data: ByteArray): ParsedGalileoINavPage? {
        if (svid !in 1..36 || data.size < 30) return null
        return parseLayout(svid, data, oddOffsetBits = 120)
    }

    /**
     * Android GnssNavigationMessage TYPE_GAL_I format: even + odd page parts, 2 x 114 = 228 bits
     * (sync & tail excluded) packed MSB first into 29 bytes (bits B229-B232 are padding).
     */
    fun parseAndroid228(svid: Int, data: ByteArray): ParsedGalileoINavPage? {
        if (svid !in 1..36 || data.size < 29) return null
        return parseLayout(svid, data, oddOffsetBits = 114)
    }

    /**
     * Picks the layout from the payload length: 29 bytes is the documented Android format;
     * 30+ bytes is treated as a full 240-bit page including tail bits (some vendors / bridges).
     */
    fun parseAndroidNavMessage(svid: Int, data: ByteArray): ParsedGalileoINavPage? = when {
        data.size == 29 -> parseAndroid228(svid, alignAndroid228(data))
        data.size >= 30 -> parseFull240Bit(svid, data)
        else -> null
    }

    /**
     * The 228 bits of a TYPE_GAL_I page leave 4 spare bits in 29 bytes. The documented place is the end, but the
     * Broadcom BCM4776 (Pixel 6) puts them at the start. Such a page is moved to the documented layout.
     *
     * The spare bits tell the two apart, not the CRC: about one shifted page in 16 also passes the CRC-24Q read in
     * the wrong place. The documented layout always ends in 4 zero bits. A shifted page starts with them and ends
     * with the page's secondary synchronisation pattern (04, 2B or 2F), which is never zero there.
     */
    fun alignAndroid228(data: ByteArray): ByteArray {
        if (data.size != 29) return data
        val shifted = (data[0].toInt() and 0xF0) == 0 && (data[28].toInt() and 0x0F) != 0
        if (!shifted) return data
        val out = ByteArray(29)
        copyBits(data, 4, out, 0, 228)
        return out
    }

    /** Packs a 240-bit page (with tails) into the 29-byte Android TYPE_GAL_I layout. */
    fun toAndroid228(page240: ByteArray): ByteArray {
        require(page240.size >= 30) { "page240 must be at least 30 bytes" }
        val out = ByteArray(29)
        copyBits(page240, 0, out, 0, 114)
        copyBits(page240, 120, out, 114, 114)
        return out
    }

    /** Odd half-page offset in a UBX-RXM-SFRBX Galileo I/NAV payload: u-blox puts it in word 4 (RTKLIB decode_enav). */
    const val UBX_SFRBX_ODD_OFFSET_BITS = 128

    /**
     * UBX-RXM-SFRBX Galileo I/NAV payload: 8 little-endian 32-bit words. After swapping each word to
     * MSB first, the even half-page is in words 0-3 and the odd half-page starts at bit 128 (word 4).
     */
    fun parseUbxSfrbx228(svid: Int, data: ByteArray): ParsedGalileoINavPage? {
        if (svid !in 1..36 || data.size < 32) return null
        val msb = ByteArray(32)
        for (w in 0 until 8) {
            val base = w * 4
            msb[base + 0] = data[base + 3]
            msb[base + 1] = data[base + 2]
            msb[base + 2] = data[base + 1]
            msb[base + 3] = data[base + 0]
        }
        return parseLayout(svid, msb, oddOffsetBits = UBX_SFRBX_ODD_OFFSET_BITS)
    }

    /**
     * Repacks UBX-RXM-SFRBX Galileo words (8 little-endian 32-bit words) into the 29-byte Android
     * TYPE_GAL_I layout (even 114 bits + odd 114 bits, MSB first), so USB receivers and the phone's
     * own GNSS chip go through the same [parseAndroidNavMessage] pipeline.
     */
    fun sfrbxWordsToAndroid228(words: ByteArray): ByteArray? {
        if (words.size < 32) return null
        val msb = sfrbxWordsToMsb(words)
        val out = ByteArray(29)
        copyBits(msb, 0, out, 0, 114)
        copyBits(msb, UBX_SFRBX_ODD_OFFSET_BITS, out, 114, 114)
        return out
    }

    /** Builds UBX-RXM-SFRBX Galileo words (8 little-endian 32-bit words) from a 240-bit page. Test helper. */
    fun buildUbxSfrbxWords(page240: ByteArray): ByteArray {
        require(page240.size >= 30) { "page240 must be at least 30 bytes" }
        val msb = ByteArray(32)
        copyBits(page240, 0, msb, 0, 120)
        copyBits(page240, 120, msb, UBX_SFRBX_ODD_OFFSET_BITS, 120)
        return sfrbxWordsToMsb(msb) // the word byte swap is its own inverse
    }

    private fun sfrbxWordsToMsb(words: ByteArray): ByteArray {
        val msb = ByteArray(32)
        for (w in 0 until 8) {
            val base = w * 4
            msb[base + 0] = words[base + 3]
            msb[base + 1] = words[base + 2]
            msb[base + 2] = words[base + 1]
            msb[base + 3] = words[base + 0]
        }
        return msb
    }

    fun buildFull240BitNominalPage(
        data128: ByteArray,
        hkrootByte: Byte,
        mack4: ByteArray,
        sar22: Int = 0,
        sspByte: Byte = 0x04
    ): ByteArray {
        require(data128.size == 16) { "data128 must be 16 bytes" }
        require(mack4.size == 4) { "mack4 must be 4 bytes" }

        val page = ByteArray(30)
        copyBits(data128, 0, page, 2, 112)
        setBit(page, 120, 1)
        copyBits(data128, 112, page, 122, 16)

        val osnma = ByteArray(5)
        osnma[0] = hkrootByte
        System.arraycopy(mack4, 0, osnma, 1, 4)
        copyBits(osnma, 0, page, 138, 40)
        writeBits(page, 178, 22, sar22.toLong())

        val crcInput = ByteArray(25)
        copyBits(page, 0, crcInput, 4, 114)
        copyBits(page, 120, crcInput, 118, 82)
        val crc = computeCrc24q(crcInput)

        writeBits(page, 202, 24, crc.toLong())
        writeBits(page, 226, 8, (sspByte.toInt() and 0xFF).toLong())
        return page
    }

    fun buildWordType5(wn: Int, tow: Int): ByteArray {
        val word = ByteArray(16)
        writeBits(word, 0, 6, 5L)
        writeBits(word, 73, 12, (wn and 0xFFF).toLong())
        writeBits(word, 85, 20, (tow and 0xFFFFF).toLong())
        return word
    }

    private fun parseLayout(svid: Int, bits: ByteArray, oddOffsetBits: Int): ParsedGalileoINavPage {
        val evenFlag = getBit(bits, 0)
        val oddFlag = getBit(bits, oddOffsetBits)

        val data128 = ByteArray(16)
        copyBits(bits, 2, data128, 0, 112)
        copyBits(bits, oddOffsetBits + 2, data128, 112, 16)

        val wordType = readBits(data128, 0, 6).toInt()

        val osnma40 = ByteArray(5)
        copyBits(bits, oddOffsetBits + 18, osnma40, 0, 40)

        val crcReceived = readBits(bits, oddOffsetBits + 82, 24).toInt()

        val crcInput = ByteArray(25)
        copyBits(bits, 0, crcInput, 4, 114)
        copyBits(bits, oddOffsetBits, crcInput, 118, 82)
        val crcComputed = computeCrc24q(crcInput)

        val crcValid = evenFlag == 0 && oddFlag == 1 && crcReceived == crcComputed
        val (gst, towOnly) = decodeGstFromWord(wordType, data128)

        val hkHex = String.format(Locale.US, "%02X", osnma40[0].toInt() and 0xFF)
        val mackHex = (1..4).joinToString("") { idx ->
            String.format(Locale.US, "%02X", osnma40[idx].toInt() and 0xFF)
        }
        return ParsedGalileoINavPage(
            svid = svid,
            wordType = wordType,
            hkrootHex = hkHex,
            mackHex = mackHex,
            osnma40Hex = hkHex + mackHex,
            crcValid = crcValid,
            decodedGst = gst,
            decodedTowOnly = towOnly,
            data128 = data128
        )
    }

    private fun decodeGstFromWord(wordType: Int, data128: ByteArray): Pair<GstTime?, Int?> {
        return when (wordType) {
            0 -> {
                val timeFlag = readBits(data128, 6, 2).toInt()
                if (timeFlag == 2) {
                    val wn = readBits(data128, 96, 12).toInt()
                    val tow = readBits(data128, 108, 20).toInt()
                    if (tow in 0 until GstTime.SECONDS_PER_WEEK) Pair(GstTime(wn, tow), tow) else Pair(null, null)
                } else Pair(null, null)
            }
            5 -> {
                val wn = readBits(data128, 73, 12).toInt()
                val tow = readBits(data128, 85, 20).toInt()
                if (tow in 0 until GstTime.SECONDS_PER_WEEK) Pair(GstTime(wn, tow), tow) else Pair(null, null)
            }
            6 -> {
                val tow = readBits(data128, 105, 20).toInt()
                if (tow in 0 until GstTime.SECONDS_PER_WEEK) Pair(null, tow) else Pair(null, null)
            }
            else -> Pair(null, null)
        }
    }

    private fun getBit(data: ByteArray, index: Int): Int =
        ((data[index ushr 3].toInt() ushr (7 - (index and 7))) and 1)

    private fun setBit(data: ByteArray, index: Int, value: Int) {
        val byteIdx = index ushr 3
        val mask = 1 shl (7 - (index and 7))
        data[byteIdx] = if (value != 0) {
            (data[byteIdx].toInt() or mask).toByte()
        } else {
            (data[byteIdx].toInt() and mask.inv()).toByte()
        }
    }

    private fun copyBits(src: ByteArray, srcOff: Int, dst: ByteArray, dstOff: Int, len: Int) {
        for (i in 0 until len) setBit(dst, dstOff + i, getBit(src, srcOff + i))
    }

    private fun readBits(data: ByteArray, offset: Int, len: Int): Long {
        var v = 0L
        for (i in 0 until len) v = (v shl 1) or getBit(data, offset + i).toLong()
        return v
    }

    private fun writeBits(data: ByteArray, offset: Int, len: Int, value: Long) {
        for (i in 0 until len) {
            val bit = ((value ushr (len - 1 - i)) and 1L).toInt()
            setBit(data, offset + i, bit)
        }
    }
}

data class AssistedOsnmaGstResponse(
    val weekNumber: Int,
    val towSeconds: Int,
    val totalSeconds: Long,
    val utcIso: String,
    val clockSource: String,
    val isNetworkSynced: Boolean
)

data class AssistedOsnmaBitwiseResult(
    val svid: Int,
    val gstSeconds: Long,
    val hasReference: Boolean,
    val matched: Boolean,
    val matchingBits: Int,
    val totalBits: Int,
    val localOsnmaHex: String,
    val referenceOsnmaHex: String?,
    val reason: String
)

data class AssistedOsnmaUiState(
    val serverUrl: String = "http://192.168.137.1:8095",
    val isConnected: Boolean = false,
    val statusText: String = "Disconnected",
    val gstBanner: String = "Independent GST: Unsynced",
    val bitwiseBanner: String = "Bitwise Cross-Check: Standby",
    val matchedCount: Int = 0,
    val mismatchCount: Int = 0,
    val isTimeSpoofingSuspected: Boolean = false,
    val lastReason: String? = null,
    /** Wall-clock time (ms) of the most recent 40/40 bitwise match, 0 if none this session. */
    val lastMatchAtMillis: Long = 0L
)

/**
 * Lightweight open-source HTTP JSON client for TRISAT Assisted OSNMA
 * (independent GST sync, fast KROOT bootstrap, and 2-second 40-bit Bitwise cross-check).
 */
class AssistedOsnmaClient(private val timeoutMs: Int = 4000) {

    fun fetchGst(baseUrl: String): AssistedOsnmaGstResponse {
        val body = httpGet("${normalize(baseUrl)}/api/osnma/gst")
        val obj = JSONObject(body)
        return AssistedOsnmaGstResponse(
            weekNumber = obj.optInt("weekNumber"),
            towSeconds = obj.optInt("towSeconds"),
            totalSeconds = obj.optLong("totalSeconds"),
            utcIso = obj.optString("utcIso"),
            clockSource = obj.optString("clockSource", "Assisted OSNMA"),
            isNetworkSynced = obj.optBoolean("isNetworkSynced", false)
        )
    }

    fun checkBitwise(baseUrl: String, svid: Int, gstSeconds: Long, osnma40Hex: String): AssistedOsnmaBitwiseResult {
        val reqJson = JSONObject().apply {
            put("svid", svid)
            put("gstSeconds", gstSeconds)
            put("osnmaHex", osnma40Hex)
        }.toString()
        val body = httpPost("${normalize(baseUrl)}/api/osnma/bitwise-check", reqJson)
        val obj = JSONObject(body)
        return evaluateBitwiseResponse(
            svid = svid,
            gstSeconds = gstSeconds,
            osnma40Hex = osnma40Hex,
            responseSvid = if (obj.has("svid")) obj.optInt("svid") else null,
            responseGstSeconds = if (obj.has("gstSeconds")) obj.optLong("gstSeconds") else null,
            hasReference = obj.optBoolean("hasReference", false),
            referenceOsnmaHex = obj.optString("referenceOsnmaHex", ""),
            serverReason = obj.optString("reason", "")
        )
    }

    companion object {
        /**
         * Builds the bitwise result from the server response without trusting the server's own
         * "matched" verdict: the response must echo the requested SVID and GST, and the 40-bit
         * comparison is recomputed locally against the returned reference bits.
         */
        fun evaluateBitwiseResponse(
            svid: Int,
            gstSeconds: Long,
            osnma40Hex: String,
            responseSvid: Int?,
            responseGstSeconds: Long?,
            hasReference: Boolean,
            referenceOsnmaHex: String?,
            serverReason: String = ""
        ): AssistedOsnmaBitwiseResult {
            val localHex = osnma40Hex.trim().uppercase()
            fun noReference(reason: String) = AssistedOsnmaBitwiseResult(
                svid = svid,
                gstSeconds = gstSeconds,
                hasReference = false,
                matched = false,
                matchingBits = 0,
                totalBits = 40,
                localOsnmaHex = localHex,
                referenceOsnmaHex = null,
                reason = reason
            )

            if (responseSvid != null && responseSvid != svid) {
                return noReference("Server response SVID does not match the request")
            }
            // The server aligns GST to the 2-second page boundary before looking up the reference.
            if (responseGstSeconds != null && responseGstSeconds != (gstSeconds / 2) * 2) {
                return noReference("Server response GST does not match the request")
            }
            if (!hasReference) {
                return noReference(serverReason.ifBlank { "No reference epoch on server" })
            }

            val refHex = (referenceOsnmaHex ?: "").trim().uppercase()
            val refBytes = hexToBytesOrNull(refHex)
            val localBytes = hexToBytesOrNull(localHex)
            if (refBytes == null || localBytes == null || refBytes.size != 5 || localBytes.size != 5) {
                return noReference("Reference or local OSNMA field is not 40 bits of hex")
            }

            var diffBits = 0
            for (i in 0 until 5) {
                diffBits += Integer.bitCount((refBytes[i].toInt() xor localBytes[i].toInt()) and 0xFF)
            }
            val matchingBits = 40 - diffBits
            val matched = diffBits == 0
            return AssistedOsnmaBitwiseResult(
                svid = svid,
                gstSeconds = gstSeconds,
                hasReference = true,
                matched = matched,
                matchingBits = matchingBits,
                totalBits = 40,
                localOsnmaHex = localHex,
                referenceOsnmaHex = refHex,
                reason = if (matched) "40/40 bits match reference" else "$diffBits of 40 bits differ from reference"
            )
        }

        private fun hexToBytesOrNull(hex: String): ByteArray? {
            if (hex.isEmpty() || hex.length % 2 != 0) return null
            return try {
                ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
            } catch (_: NumberFormatException) {
                null
            }
        }
    }

    private fun normalize(baseUrl: String): String = baseUrl.trim().trimEnd('/')

    private fun httpGet(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            return BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPost(urlStr: String, jsonBody: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(jsonBody) }
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            return BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
