package com.example.myapplication

import com.example.myapplication.data.gnss.model.ConstellationType
import com.example.myapplication.data.gnss.tle.GnssSatelliteNumbers
import com.example.myapplication.data.gnss.tle.Sgp4DeepSpace
import com.example.myapplication.data.gnss.tle.Sgp4OrbitPropagator
import com.example.myapplication.data.gnss.tle.TleData
import com.example.myapplication.data.gnss.tle.TleDownloader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.IEEErem
import kotlin.math.cos

/** Predicted sky against `testdata/tle`, whose answers come from satellite.js, the library of the website. */
class TleTest {
    private fun rows(name: String) = listOf("../testdata/tle", "testdata/tle").map { File(it, name) }.first { it.isFile }
        .readLines().drop(1).map { it.split(",") }

    private val sets = rows("tle_set.csv").map { it[1].toIntOrNull() to TleData(it[2], it[0], it[3], it[4]) }
    private val cases = rows("tle_cases.csv").map { row -> row.map { it.toDouble() } }

    @Test
    fun positionsAndAnglesMatchTheReference() {
        val orbits = sets.associate { it.second.orbit!!.catalogNumber to it.second.orbit!! }
        assertEquals(378, cases.size)
        for (c in cases) {
            val orbit = orbits.getValue(c[0].toInt())
            val r = orbit.position(c[1].toLong())!!
            for (k in 0..2) assertEquals("$c", c[5 + k], r[k], 0.01)
            val look = orbit.lookAngles(c[1].toLong(), c[2], c[3], c[4])!!
            assertEquals("$c", c[9], look.elevation, 1e-4)
            assertEquals("$c", 0.0, (look.azimuth - c[8]).IEEErem(360.0) * cos(Math.toRadians(c[9])), 1e-4)
        }
    }

    @Test
    fun numbersAreTheOnesReceiversUse() {
        for ((number, tle) in sets) assertEquals(tle.name, number, tle.number)
        assertNull(GnssSatelliteNumbers.number("GSAT0999 (GALILEO 99)", "GALILEO"))
    }

    @Test
    fun damagedOrForeignElementSetsAreRefused() {
        val tle = sets[0].second
        assertNotNull(Sgp4DeepSpace.parse(tle.line1, tle.line2))
        assertNull(Sgp4DeepSpace.parse(tle.line1, tle.line2.replace("56.9", "57.9")))
        assertNull(Sgp4DeepSpace.parse(tle.line1, sets[1].second.line2))
        assertNull(Sgp4DeepSpace.parse("", ""))
        // The International Space Station: a near-Earth orbit, outside this model
        assertNull(
            Sgp4DeepSpace.parse(
                "1 25544U 98067A   08264.51782528 -.00002182  00000-0 -11606-4 0  2927",
                "2 25544  51.6416 247.4627 0006703 130.5360 325.0288 15.72125391563537"
            )
        )
    }

    /** The whole sky for one place and time, and nothing at all without element sets. */
    @Test
    fun skyplotShowsEverySatelliteAboveTheMask() {
        val numbered = sets.filter { it.first != null }.map { it.second.orbit!!.catalogNumber }.toSet()
        val expected = cases.filter { it[2] == -35.0 && it[9] >= 10 && it[0].toInt() in numbered }
        val sky = Sgp4OrbitPropagator.propagateToSkyplot(sets.map { it.second }, expected[0][1].toLong(), -35.0, -60.0)
        assertEquals(expected.size, sky.size)
        assertTrue(sky.size > 24)
        assertFalse(sky.any { it.constellation == ConstellationType.GALILEO && it.usedInFix && it.svid in GnssSatelliteNumbers.galileoOutOfService })
        assertTrue(Sgp4OrbitPropagator.propagateToSkyplot(emptyList(), 0L, -35.0, -60.0).isEmpty())
    }

    @Test
    fun parserReadsCelestrakTextAndTheCacheSurvivesARestart() {
        val galileo = sets.map { it.second }.filter { it.constellation == "GALILEO" }
        val text = galileo.joinToString("\r\n") { "${it.name}  \r\n${it.line1}\r\n${it.line2}" }
        assertEquals(galileo.map { it.number }, TleDownloader.parse(text, "GALILEO").map { it.number })
        assertEquals(galileo.size - 1, TleDownloader.parse(text.replace(galileo[0].line1, galileo[0].line1.dropLast(1) + "x"), "GALILEO").size)
        assertTrue(TleDownloader.parse("GP data has not updated since your last successful download", "GALILEO").isEmpty())

        val file = File.createTempFile("tle", ".txt")
        try {
            assertTrue(TleDownloader(file).parsedTles.value.isEmpty())
            assertEquals(TleDownloader.NO_DATA_TEXT, TleDownloader(file).downloadStatusText.value)
            file.writeText(galileo.joinToString("") { "${it.constellation}\n${it.name}\n${it.line1}\n${it.line2}\n" })
            assertEquals(galileo.size, TleDownloader(file).galileoCount.value)
        } finally {
            file.delete()
        }
    }
}
