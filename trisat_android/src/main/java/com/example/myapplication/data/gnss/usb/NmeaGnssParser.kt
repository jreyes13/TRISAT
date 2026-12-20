package com.example.myapplication.data.gnss.usb

import com.example.myapplication.data.gnss.model.ConstellationType

/** Position from a GGA sentence. */
data class NmeaFix(
    val latitude: Double,
    val longitude: Double,
    val altitudeMeters: Double,
    /** GGA quality: 0 none, 1 GNSS, 2 DGNSS, 4 RTK fixed, 5 RTK float, 6 dead reckoning. */
    val quality: Int,
    val satellitesUsed: Int,
    val hdop: Double?,
    /** Geoid height above the WGS-84 ellipsoid: ellipsoidal height = altitude + this. */
    val geoidSeparationMeters: Double? = null
)

/** Ground speed and course over ground from an RMC sentence; the course is null when the receiver leaves it empty. */
data class NmeaMotion(val speedMps: Double, val courseDeg: Double?)

/** One signal of a satellite from GSV (E1 and E5b are two entries), with the used-in-fix flag from GSA. */
data class NmeaSatellite(
    val constellation: ConstellationType,
    val svid: Int,
    val elevationDegrees: Float,
    val azimuthDegrees: Float,
    val cn0DbHz: Float,
    val usedInFix: Boolean,
    /** Carrier of this signal, 0 when the sentence has no signal ID. */
    val carrierFrequencyHz: Double = 0.0
)

/**
 * Minimal NMEA 0183 v4.10 reader for u-blox receivers: GGA (position), GSV (satellites, C/N0),
 * GSA (satellites used in the fix). Satellites not reported for [staleAfterMillis] are dropped.
 */
class NmeaGnssParser(private val staleAfterMillis: Long = 3_000L) {

    private data class Key(val constellation: ConstellationType, val svid: Int, val frequencyHz: Double)
    private data class Seen(val sat: NmeaSatellite, val atMillis: Long)

    private val satellites = LinkedHashMap<Key, Seen>()
    private val usedInFix = HashMap<ConstellationType, Set<Int>>()

    var lastFix: NmeaFix? = null
        private set

    /** From the latest valid RMC sentence, null when the receiver sends none or has no fix. */
    var lastMotion: NmeaMotion? = null
        private set

    /** Returns true when the sentence changed the position or the satellite list. */
    fun parse(sentence: String, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val body = sentence.substringBefore('*')
        val fields = body.split(',')
        val head = fields.firstOrNull() ?: return false
        if (head.length < 6 || !head.startsWith("$")) return false
        val talker = head.substring(1, 3)
        return when (head.substring(3)) {
            "GGA" -> parseGga(fields)
            "GSV" -> parseGsv(talker, fields, nowMillis)
            "GSA" -> parseGsa(talker, fields)
            "RMC" -> parseRmc(fields)
            else -> false
        }
    }

    fun satellites(nowMillis: Long = System.currentTimeMillis()): List<NmeaSatellite> {
        satellites.entries.removeAll { nowMillis - it.value.atMillis > staleAfterMillis }
        return satellites.values.map { seen ->
            val used = usedInFix[seen.sat.constellation]?.contains(seen.sat.svid) == true
            seen.sat.copy(usedInFix = used)
        }
    }

    fun reset() {
        satellites.clear()
        usedInFix.clear()
        lastFix = null
        lastMotion = null
    }

    // $xxRMC,time,status,lat,N,lon,E,speed knots,course deg,date,...
    private fun parseRmc(f: List<String>): Boolean {
        if (f.size < 9) return false
        lastMotion = if (f[2] == "A") {
            f[7].toDoubleOrNull()?.let { knots -> NmeaMotion(knots * 0.514444, f[8].toDoubleOrNull()) }
        } else null
        return false
    }

    private fun parseGga(f: List<String>): Boolean {
        if (f.size < 10) return false
        val quality = f[6].toIntOrNull() ?: 0
        val lat = parseCoordinate(f[2], f[3])
        val lon = parseCoordinate(f[4], f[5])
        lastFix = if (quality > 0 && lat != null && lon != null) {
            NmeaFix(
                latitude = lat,
                longitude = lon,
                altitudeMeters = f[9].toDoubleOrNull() ?: 0.0,
                quality = quality,
                satellitesUsed = f[7].toIntOrNull() ?: 0,
                hdop = f[8].toDoubleOrNull(),
                geoidSeparationMeters = f.getOrNull(11)?.toDoubleOrNull()
            )
        } else {
            NmeaFix(0.0, 0.0, 0.0, 0, f[7].toIntOrNull() ?: 0, null)
        }
        return true
    }

    private fun parseGsv(talker: String, f: List<String>, nowMillis: Long): Boolean {
        val constellation = constellationForTalker(talker) ?: return false
        // $xxGSV,numMsg,msgNum,numSV,{svid,elev,az,cno}x1..4[,signalId]
        var changed = false
        // NMEA 4.10 and later end with the signal ID, after the groups of four fields
        val signalId = if ((f.size - 4) % 4 == 1) f.last().trim().toIntOrNull(16) else null
        var i = 4
        while (i + 3 < f.size) {
            val nmeaSvid = f[i].toIntOrNull()
            if (nmeaSvid != null) {
                val (constel, svid) = mapSvid(constellation, nmeaSvid)
                val cn0 = f[i + 3].toFloatOrNull()
                if (cn0 != null && cn0 > 0f) {
                    val frequency = signalFrequencyHz(constel, signalId)
                    val key = Key(constel, svid, frequency)
                    satellites[key] = Seen(
                        NmeaSatellite(
                            constellation = constel,
                            svid = svid,
                            elevationDegrees = f[i + 1].toFloatOrNull() ?: 0f,
                            azimuthDegrees = f[i + 2].toFloatOrNull() ?: 0f,
                            cn0DbHz = maxOf(cn0, satellites[key]?.takeIf { nowMillis - it.atMillis < 500 }?.sat?.cn0DbHz ?: 0f),
                            usedInFix = false,
                            carrierFrequencyHz = frequency
                        ),
                        nowMillis
                    )
                    changed = true
                }
            }
            i += 4
        }
        return changed
    }

    private fun parseGsa(talker: String, f: List<String>): Boolean {
        if (f.size < 17) return false
        // NMEA 4.10: field 18 is the GNSS system ID; older receivers use the talker ID.
        val constellation = f.getOrNull(18)?.toIntOrNull()?.let { systemIdToConstellation(it) }
            ?: constellationForTalker(talker)
            ?: return false
        val used = (3..14).mapNotNull { f.getOrNull(it)?.toIntOrNull() }
            .map { mapSvid(constellation, it).second }
            .toSet()
        usedInFix[constellation] = used
        return true
    }

    companion object {
        fun parseCoordinate(value: String, hemisphere: String): Double? {
            val raw = value.toDoubleOrNull() ?: return null
            val degrees = (raw / 100).toInt()
            val decimal = degrees + (raw - degrees * 100) / 60.0
            return when (hemisphere) {
                "S", "W" -> -decimal
                "N", "E" -> decimal
                else -> null
            }
        }

        fun constellationForTalker(talker: String): ConstellationType? = when (talker) {
            "GP" -> ConstellationType.GPS
            "GL" -> ConstellationType.GLONASS
            "GA" -> ConstellationType.GALILEO
            "GB", "BD" -> ConstellationType.BEIDOU
            "GQ", "QZ" -> ConstellationType.QZSS
            else -> null
        }

        private fun systemIdToConstellation(id: Int): ConstellationType? = when (id) {
            1 -> ConstellationType.GPS
            2 -> ConstellationType.GLONASS
            3 -> ConstellationType.GALILEO
            4 -> ConstellationType.BEIDOU
            5 -> ConstellationType.QZSS
            else -> null
        }

        /** Signal identifiers of NMEA 4.11, u-blox F9 interface description, section 1.5.4. */
        internal fun signalFrequencyHz(constellation: ConstellationType, signalId: Int?): Double = 1e6 * when (constellation) {
            ConstellationType.GALILEO -> when (signalId) { 7 -> 1575.42; 2 -> 1207.14; 1 -> 1176.45; else -> 0.0 }
            ConstellationType.GPS, ConstellationType.QZSS, ConstellationType.SBAS ->
                when (signalId) { 1 -> 1575.42; 5, 6 -> 1227.60; 7, 8 -> 1176.45; else -> 0.0 }
            ConstellationType.GLONASS -> when (signalId) { 1 -> 1602.0; 3 -> 1246.0; else -> 0.0 }
            ConstellationType.BEIDOU -> when (signalId) { 1 -> 1561.098; 3 -> 1575.42; 5 -> 1176.45; 0xB -> 1207.14; else -> 0.0 }
            else -> 0.0
        }

        /** u-blox NMEA numbering: GLONASS 65-96, SBAS 33-64 under the GP talker. */
        fun mapSvid(constellation: ConstellationType, nmeaSvid: Int): Pair<ConstellationType, Int> = when {
            constellation == ConstellationType.GLONASS && nmeaSvid in 65..96 -> constellation to nmeaSvid - 64
            constellation == ConstellationType.GPS && nmeaSvid in 33..64 -> ConstellationType.SBAS to nmeaSvid + 87
            else -> constellation to nmeaSvid
        }
    }
}
