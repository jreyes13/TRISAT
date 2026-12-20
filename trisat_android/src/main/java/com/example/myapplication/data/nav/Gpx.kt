package com.example.myapplication.data.nav

import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** A point of interest: a GPX waypoint. Height above mean sea level, when known. */
data class Poi(val name: String, val latitude: Double, val longitude: Double, val altitudeM: Double? = null) {
    val id: String get() = String.format(Locale.US, "%s@%.6f,%.6f", name, latitude, longitude)
}

/**
 * How far one recorded point can be trusted. The position itself is always the receiver's; the
 * OSNMA state tells whether an authenticated Galileo position confirmed it at that moment.
 */
enum class PointTrust(val gpxValue: String) {
    AUTHENTICATED("authenticated"),
    CAUTION("caution"),
    ALERT("alert"),
    NOT_AUTHENTICATED("not-authenticated"),
    SIMULATED("simulated");
}

data class TrackPoint(
    val timeMillis: Long,
    val latitude: Double,
    val longitude: Double,
    /** Height above mean sea level when known, else above the ellipsoid (then [altitudeIsMsl] is false). */
    val altitudeM: Double?,
    val altitudeIsMsl: Boolean,
    val speedMps: Double?,
    val courseDeg: Double?,
    val horizontalAccuracyM: Double?,
    val trust: PointTrust,
    /** Distance to the OSNMA-authenticated Galileo position at that moment, if there was one. */
    val authenticatedOffsetM: Double?
)

/**
 * GPX 1.1 writer and waypoint reader. Points carry TRISAT extensions (`trisat:osnma`, `trisat:authOffsetM`,
 * `trisat:altRef`, `trisat:hAccM`) so another tool can tell authenticated stretches from the rest.
 */
object Gpx {
    const val TRISAT_NS = "https://trisat.jreyes13.net/gpx/1"

    private fun iso(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(millis))

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun f(v: Double, digits: Int) = String.format(Locale.US, "%.${digits}f", v)

    fun header(creatorVersion: String): String =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<gpx version=\"1.1\" creator=\"TRISAT Android $creatorVersion\" xmlns=\"http://www.topografix.com/GPX/1/1\" " +
            "xmlns:trisat=\"$TRISAT_NS\">\n"

    fun trackStart(name: String, startMillis: Long): String =
        "  <metadata><name>${esc(name)}</name><time>${iso(startMillis)}</time>" +
            "<desc>Positions from the GNSS receiver. trisat:osnma tells whether an OSNMA-authenticated Galileo position " +
            "confirmed each point; pseudoranges are never cryptographically protected.</desc></metadata>\n" +
            "  <trk><name>${esc(name)}</name><trkseg>\n"

    fun trackPoint(p: TrackPoint): String = buildString {
        append("    <trkpt lat=\"${f(p.latitude, 7)}\" lon=\"${f(p.longitude, 7)}\">")
        p.altitudeM?.let { append("<ele>${f(it, 1)}</ele>") }
        append("<time>${iso(p.timeMillis)}</time>")
        append("<extensions><trisat:osnma>${p.trust.gpxValue}</trisat:osnma>")
        p.authenticatedOffsetM?.let { append("<trisat:authOffsetM>${f(it, 1)}</trisat:authOffsetM>") }
        if (p.altitudeM != null) append("<trisat:altRef>${if (p.altitudeIsMsl) "msl" else "ellipsoid"}</trisat:altRef>")
        p.speedMps?.let { append("<trisat:speedMps>${f(it, 2)}</trisat:speedMps>") }
        p.courseDeg?.let { append("<trisat:courseDeg>${f(it, 1)}</trisat:courseDeg>") }
        p.horizontalAccuracyM?.let { append("<trisat:hAccM>${f(it, 1)}</trisat:hAccM>") }
        append("</extensions></trkpt>\n")
    }

    const val TRACK_END = "  </trkseg></trk>\n</gpx>\n"

    fun waypoints(pois: List<Poi>, creatorVersion: String): String = buildString {
        append(header(creatorVersion))
        pois.forEach { p ->
            append("  <wpt lat=\"${f(p.latitude, 7)}\" lon=\"${f(p.longitude, 7)}\">")
            p.altitudeM?.let { append("<ele>${f(it, 1)}</ele>") }
            append("<name>${esc(p.name)}</name></wpt>\n")
        }
        append("</gpx>\n")
    }

    /** Waypoints (`wpt`) of a GPX file; route points (`rtept`) too, so a planned route can be imported. */
    fun readWaypoints(input: InputStream): List<Poi> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            // No external entities or DTDs from an imported file
            setFeatureSafely("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeatureSafely("http://xml.org/sax/features/external-general-entities", false)
            isExpandEntityReferences = false
        }
        val doc = factory.newDocumentBuilder().parse(input)
        val out = ArrayList<Poi>()
        for (tag in listOf("wpt", "rtept")) {
            val nodes = doc.getElementsByTagNameNS("*", tag)
            for (i in 0 until nodes.length) {
                val e = nodes.item(i) as Element
                val lat = e.getAttribute("lat").toDoubleOrNull() ?: continue
                val lon = e.getAttribute("lon").toDoubleOrNull() ?: continue
                if (lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
                val name = child(e, "name")?.trim()?.takeIf { it.isNotEmpty() } ?: "WPT ${out.size + 1}"
                out += Poi(name, lat, lon, child(e, "ele")?.trim()?.toDoubleOrNull())
            }
        }
        return out
    }

    private fun child(e: Element, name: String): String? {
        val list = e.getElementsByTagNameNS("*", name)
        return if (list.length > 0) list.item(0).textContent else null
    }

    private fun DocumentBuilderFactory.setFeatureSafely(feature: String, value: Boolean) {
        try {
            setFeature(feature, value)
        } catch (_: Exception) {
        }
    }
}
