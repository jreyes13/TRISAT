package com.example.myapplication.data.gnss.usb

/** UBX message building and the configuration TRISAT sends to a u-blox receiver over USB. */
object UbxProtocol {

    const val CLASS_RXM = 0x02
    const val ID_RXM_SFRBX = 0x13
    const val ID_RXM_RAWX = 0x15
    const val CLASS_MON = 0x0A
    const val ID_MON_VER = 0x04
    const val CLASS_ACK = 0x05
    const val CLASS_CFG = 0x06
    const val ID_CFG_VALGET = 0x8B

    fun build(msgClass: Int, msgId: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArray(8 + payload.size)
        out[0] = 0xB5.toByte()
        out[1] = 0x62
        out[2] = msgClass.toByte()
        out[3] = msgId.toByte()
        out[4] = (payload.size and 0xFF).toByte()
        out[5] = ((payload.size shr 8) and 0xFF).toByte()
        System.arraycopy(payload, 0, out, 6, payload.size)
        var ckA = 0
        var ckB = 0
        for (i in 2 until 6 + payload.size) {
            ckA = (ckA + (out[i].toInt() and 0xFF)) and 0xFF
            ckB = (ckB + ckA) and 0xFF
        }
        out[6 + payload.size] = ckA.toByte()
        out[7 + payload.size] = ckB.toByte()
        return out
    }

    /** UBX-CFG-VALSET (generation 9+: ZED-F9P, M10) writing 1-byte values to the RAM layer only. */
    fun valsetRamU1(items: List<Pair<Long, Int>>): ByteArray {
        val payload = ByteArray(4 + items.size * 5)
        payload[0] = 0x00 // version
        payload[1] = 0x01 // layers: RAM (not saved: unplugging restores the user's configuration)
        var o = 4
        for ((key, value) in items) {
            payload[o] = (key and 0xFF).toByte()
            payload[o + 1] = ((key shr 8) and 0xFF).toByte()
            payload[o + 2] = ((key shr 16) and 0xFF).toByte()
            payload[o + 3] = ((key shr 24) and 0xFF).toByte()
            payload[o + 4] = value.toByte()
            o += 5
        }
        return build(0x06, 0x8A, payload)
    }

    /** Legacy UBX-CFG-MSG, 3-byte form: sets the rate on the port the command arrives on (M8 and F9P). */
    fun legacyCfgMsgCurrentPort(msgClass: Int, msgId: Int, rate: Int = 1): ByteArray =
        build(0x06, 0x01, byteArrayOf(msgClass.toByte(), msgId.toByte(), rate.toByte()))

    // CFG-MSGOUT-*_USB keys (u-blox F9 interface description).
    const val KEY_NMEA_GGA_USB = 0x209100BDL
    const val KEY_NMEA_RMC_USB = 0x209100AEL
    const val KEY_NMEA_GSA_USB = 0x209100C2L
    const val KEY_NMEA_GSV_USB = 0x209100C7L
    const val KEY_NMEA_GST_USB = 0x209100D6L
    const val KEY_UBX_RXM_SFRBX_USB = 0x20910234L
    const val KEY_UBX_RXM_RAWX_USB = 0x209102A7L

    /**
     * Commands sent once after the USB port opens: poll the firmware version, enable NMEA
     * GGA/RMC/GSA/GSV/GST, UBX-RXM-SFRBX and UBX-RXM-RAWX on USB with CFG-VALSET (RAM only), then the legacy
     * CFG-MSG form for receivers that predate CFG-VALSET (M8). A receiver NAKs what it does not know.
     */
    fun usbReceiverConfiguration(): List<ByteArray> = listOf(
        build(CLASS_MON, ID_MON_VER),
        valsetRamU1(
            listOf(
                KEY_NMEA_GGA_USB to 1,
                KEY_NMEA_RMC_USB to 1,
                KEY_NMEA_GSA_USB to 1,
                KEY_NMEA_GSV_USB to 1,
                KEY_NMEA_GST_USB to 1,
                KEY_UBX_RXM_SFRBX_USB to 1
            )
        ),
        // Separate message: receivers without raw measurements reject a CFG-VALSET with an unknown key as a whole.
        valsetRamU1(listOf(KEY_UBX_RXM_RAWX_USB to 1)),
        legacyCfgMsgCurrentPort(0xF0, 0x00), // GGA
        legacyCfgMsgCurrentPort(0xF0, 0x04), // RMC
        legacyCfgMsgCurrentPort(0xF0, 0x02), // GSA
        legacyCfgMsgCurrentPort(0xF0, 0x03), // GSV
        legacyCfgMsgCurrentPort(CLASS_RXM, ID_RXM_SFRBX),
        legacyCfgMsgCurrentPort(CLASS_RXM, ID_RXM_RAWX)
    )

    // CFG-SIGNAL-*_ENA keys (u-blox F9 HPG 1.32 interface description, section 6.9.23).
    private val CONSTELLATION_KEYS = linkedMapOf(
        0x10310021L to "Galileo", 0x1031001FL to "GPS", 0x10310025L to "GLONASS",
        0x10310022L to "BeiDou", 0x10310024L to "QZSS", 0x10310020L to "SBAS"
    )

    /**
     * Galileo only, or every constellation as in the factory configuration. RAM only: unplugging the receiver
     * restores its own configuration. A change restarts the GNSS subsystem: wait 0.5 s before the next command.
     */
    fun constellations(galileoOnly: Boolean): ByteArray =
        valsetRamU1(CONSTELLATION_KEYS.map { (key, name) -> key to if (!galileoOnly || name == "Galileo") 1 else 0 })

    /** UBX-CFG-VALGET: asks for the constellations enabled in RAM. */
    fun pollConstellations(): ByteArray =
        build(CLASS_CFG, ID_CFG_VALGET, ByteArray(4) + CONSTELLATION_KEYS.keys.flatMap { key -> (0..3).map { (key shr (8 * it)).toByte() } })

    /** Enabled constellations from the UBX-CFG-VALGET answer to [pollConstellations], null for anything else. */
    fun parseConstellations(payload: ByteArray): List<String>? {
        if (payload.size != 4 + 5 * CONSTELLATION_KEYS.size || payload[0].toInt() != 1) return null
        return (4 until payload.size step 5).mapNotNull { o ->
            val key = (0..3).sumOf { (payload[o + it].toLong() and 0xFF) shl (8 * it) }
            val name = CONSTELLATION_KEYS[key] ?: return null
            name.takeIf { payload[o + 4].toInt() != 0 }
        }
    }

    /** UBX-CFG-RST: cold start (0xFFFF) of the GNSS part only (0x02). USB and the RAM configuration are kept. Not acknowledged. */
    fun coldStart(): ByteArray = build(CLASS_CFG, 0x04, byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0x02, 0x00))

    /** Firmware/hardware strings from a UBX-MON-VER payload (30-byte swVersion, 10-byte hwVersion, 30-byte extensions). */
    fun parseMonVer(payload: ByteArray): String? {
        if (payload.size < 40) return null
        fun field(offset: Int, len: Int) =
            String(payload, offset, len, Charsets.US_ASCII).trimEnd('\u0000').trim()
        val parts = mutableListOf(field(0, 30), "HW " + field(30, 10))
        var o = 40
        while (o + 30 <= payload.size) {
            val ext = field(o, 30)
            if (ext.startsWith("MOD=") || ext.startsWith("FWVER=") || ext.startsWith("PROTVER=")) parts += ext
            o += 30
        }
        return parts.filter { it.isNotBlank() }.joinToString(" · ")
    }
}

/** A Galileo I/NAV page carried by UBX-RXM-SFRBX. */
class SfrbxGalileoPage(
    val svid: Int,
    /** u-blox signal ID: 0 = E1-C (or reserved on M8), 1 = E1-B, 5 = E5b-I. */
    val sigId: Int,
    /** 8 little-endian 32-bit words, as received. */
    val words: ByteArray
) {
    /** OSNMA is only broadcast on E1-B; E5b-I pages carry no OSNMA. */
    val isE1: Boolean get() = sigId == 0 || sigId == 1
}

object SfrbxDecoder {
    private const val GNSS_ID_GALILEO = 2

    /**
     * Decodes a UBX-RXM-SFRBX payload: gnssId, svId, sigId, freqId, numWords, chn, version, reserved,
     * then numWords 32-bit words. Returns null for anything that is not a complete Galileo I/NAV page.
     */
    fun decodeGalileo(payload: ByteArray): SfrbxGalileoPage? {
        if (payload.size < 8) return null
        val gnssId = payload[0].toInt() and 0xFF
        val svid = payload[1].toInt() and 0xFF
        val sigId = payload[2].toInt() and 0xFF
        val numWords = payload[4].toInt() and 0xFF
        if (gnssId != GNSS_ID_GALILEO || svid !in 1..36 || numWords != 8) return null
        if (payload.size < 8 + numWords * 4) return null
        if (sigId != 0 && sigId != 1 && sigId != 5) return null
        return SfrbxGalileoPage(svid, sigId, payload.copyOfRange(8, 8 + 32))
    }
}
