package com.example.myapplication

import com.example.myapplication.data.gnss.usb.NmeaGnssParser
import com.example.myapplication.data.nav.DistanceFormat
import com.example.myapplication.data.nav.Gpx
import com.example.myapplication.data.nav.NavMath
import com.example.myapplication.data.nav.Poi
import com.example.myapplication.data.nav.PointTrust
import com.example.myapplication.data.nav.SpeedUnit
import com.example.myapplication.data.nav.TrackPoint
import com.example.myapplication.ui.cockpit.parseCoordinates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.xml.parsers.DocumentBuilderFactory

class NavigationTest {

    @Test
    fun distanceAndBearing_matchKnownValues() {
        // One degree of latitude ≈ 111.2 km; one degree of longitude on the equator the same
        assertEquals(111_195.0, NavMath.distanceM(40.0, -3.0, 41.0, -3.0), 50.0)
        assertEquals(111_195.0, NavMath.distanceM(0.0, 10.0, 0.0, 11.0), 50.0)
        assertEquals(0.0, NavMath.bearingDeg(40.0, -3.0, 41.0, -3.0), 1e-6)
        assertEquals(90.0, NavMath.bearingDeg(0.0, 10.0, 0.0, 11.0), 1e-6)
        assertEquals(180.0, NavMath.bearingDeg(41.0, -3.0, 40.0, -3.0), 1e-6)
        assertEquals(270.0, NavMath.bearingDeg(0.0, 11.0, 0.0, 10.0), 1e-6)
    }

    @Test
    fun crossTrack_signTellsTheSide() {
        // Leg due north along 3°W; a point east of it is to the right
        val right = NavMath.crossTrackM(40.0, -3.0, 41.0, -3.0, 40.5, -2.99)
        val left = NavMath.crossTrackM(40.0, -3.0, 41.0, -3.0, 40.5, -3.01)
        assertTrue(right > 800 && right < 900)
        assertTrue(left < -800 && left > -900)
    }

    @Test
    fun relativeAngle_verticalAngle_eta() {
        assertEquals(-20.0, NavMath.relativeDeg(350.0, 10.0), 1e-9)
        assertEquals(20.0, NavMath.relativeDeg(10.0, 350.0), 1e-9)
        assertEquals(180.0, NavMath.relativeDeg(180.0, 0.0), 1e-9)
        // 3° glide: 52.4 m lower every km
        assertEquals(-3.0, NavMath.verticalAngleDeg(1000.0, -52.4), 0.01)
        assertEquals(500.0, NavMath.slantRangeM(300.0, 400.0), 1e-9)
        assertEquals(100.0, NavMath.etaSeconds(1000.0, 10.0)!!, 1e-9)
        assertNull(NavMath.etaSeconds(1000.0, 0.2))
    }

    @Test
    fun distanceFormat_followsTheSpeedUnit() {
        assertEquals("2.0 NM", DistanceFormat.format(3704.0, SpeedUnit.KT))
        assertEquals("1.50 km", DistanceFormat.format(1500.0, SpeedUnit.KMH))
        assertEquals("850 m", DistanceFormat.format(850.0, SpeedUnit.KMH))
        assertEquals("1 h 05 min", DistanceFormat.eta(3900.0))
        assertEquals("--:--", DistanceFormat.eta(null))
    }

    @Test
    fun gpxTrack_isWellFormedAndCarriesTheTrust() {
        val point = TrackPoint(
            timeMillis = 1_766_000_000_000L, latitude = 40.1234567, longitude = -3.7654321, altitudeM = 650.4,
            altitudeIsMsl = true, speedMps = 12.5, courseDeg = 87.0, horizontalAccuracyM = 3.2,
            trust = PointTrust.AUTHENTICATED, authenticatedOffsetM = 4.1
        )
        val xml = Gpx.header("test") + Gpx.trackStart("Route <A&B>", point.timeMillis) + Gpx.trackPoint(point) + Gpx.TRACK_END
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
            .parse(xml.byteInputStream())
        val pt = doc.getElementsByTagNameNS("http://www.topografix.com/GPX/1/1", "trkpt").item(0) as org.w3c.dom.Element
        assertEquals("40.1234567", pt.getAttribute("lat"))
        assertEquals("authenticated", doc.getElementsByTagNameNS(Gpx.TRISAT_NS, "osnma").item(0).textContent)
        assertEquals("msl", doc.getElementsByTagNameNS(Gpx.TRISAT_NS, "altRef").item(0).textContent)
        assertEquals("Route <A&B>", doc.getElementsByTagNameNS("*", "name").item(0).textContent)
    }

    @Test
    fun gpxWaypoints_roundTrip_andRoutePointsAreRead() {
        val pois = listOf(Poi("LEMD & tower", 40.4719, -3.5626, 610.0), Poi("Field", 40.0, -4.0))
        val back = Gpx.readWaypoints(Gpx.waypoints(pois, "test").byteInputStream())
        assertEquals(pois, back)
        val route = """<?xml version="1.0"?><gpx xmlns="http://www.topografix.com/GPX/1/1"><rte>
            <rtept lat="41.0" lon="2.0"><name>WP1</name></rtept><rtept lat="91" lon="2"/></rte></gpx>"""
        assertEquals(listOf(Poi("WP1", 41.0, 2.0)), Gpx.readWaypoints(route.byteInputStream()))
    }

    @Test(expected = Exception::class)
    fun gpxImport_refusesDoctypes() {
        val evil = """<?xml version="1.0"?><!DOCTYPE gpx [<!ENTITY x SYSTEM "file:///etc/passwd">]><gpx><wpt lat="1" lon="1"><name>&x;</name></wpt></gpx>"""
        Gpx.readWaypoints(evil.byteInputStream())
    }

    @Test
    fun nmeaRmc_givesSpeedAndCourse() {
        val parser = NmeaGnssParser()
        parser.parse(nmea("GNRMC,092750.00,A,4024.0000,N,00342.0000,W,10.0,087.5,201226,,,A,V"), 0L)
        val motion = assertNotNullAnd(parser.lastMotion)
        assertEquals(5.14444, motion.speedMps, 1e-4)
        assertEquals(87.5, motion.courseDeg!!, 1e-9)
        parser.parse(nmea("GNRMC,092751.00,V,,,,,,,201226,,,N,V"), 0L)
        assertNull(parser.lastMotion)
    }

    @Test
    fun coordinates_acceptOneOrTwoFields() {
        assertEquals(40.4168 to -3.7038, parseCoordinates("40.4168, -3.7038", ""))
        assertEquals(40.4168 to -3.7038, parseCoordinates("40.4168", "-3.7038"))
        assertNull(parseCoordinates("95", "0"))
        assertNull(parseCoordinates("abc", "1"))
    }

    private fun <T> assertNotNullAnd(v: T?): T {
        assertNotNull(v)
        return v!!
    }

    private fun nmea(body: String): String {
        var cs = 0
        body.forEach { cs = cs xor it.code }
        return "$" + body + "*" + String.format("%02X", cs)
    }
}
