package com.example.myapplication

import com.example.myapplication.data.gnss.engine.ClockJumpDetector
import com.example.myapplication.data.gnss.model.ClockDriftChange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClockJumpDetectorTest {
    private val second = 1_000_000_000L

    /** One value per second, straight lines between values recorded every 10 s. */
    private fun perSecond(every10s: List<Int>) = every10s.zipWithNext().flatMap { (a, b) -> List(10) { a + (b - a) * it / 10.0 } }

    private fun run(drift: List<Double?>, detector: ClockJumpDetector = ClockJumpDetector(), from: Long = 0, count: Int = 0): List<ClockDriftChange?> =
        drift.mapIndexed { i, d -> detector.add((from + i) * second, d, 1.0, count) }

    @Test
    fun recordedDrift_ofS22AndPixel6_givesNoWarning() {
        // Field logs of 2026-12-23
        val s22 = listOf(-2909, -2889, -2900, -2896, -2895, -2922, -2945, -2949, -2990, -3002, -2972, -2935, -2903, -2868, -2833, -2798, -2757, -2718, -2686, -2649, -2616)
        val pixel6 = listOf(48, 50, 51, 52, 52, 53, 52, 51, 54, 56, 56, 56, 55, 55, 54, 48, 43, 42, 45, 50, 55, 58, 60, 62, 64, 66, 67, 69, 71, 72, 74, 75, 76, 77, 79, 80, 81, 82, 84, 85, 85)
        for (recorded in listOf(s22, pixel6)) {
            val out = run(perSecond(recorded))
            assertTrue(out.none { it?.jumped == true })
            assertNotNull(out.last())
        }
    }

    @Test
    fun suddenChange_warnsForAMinute_andThenStops() {
        val out = run(List(30) { -2900.0 } + List(120) { -2500.0 })
        assertTrue(out.take(30).none { it?.jumped == true })
        assertTrue(out[33]!!.jumped)
        assertEquals(400.0, out[33]!!.nanosPerSecond, 0.01)
        assertTrue(out[80]!!.jumped)
        assertFalse(out.last()!!.jumped)
    }

    @Test
    fun oneWrongValue_isIgnored() {
        assertTrue(run(List(30) { 50.0 } + 5000.0 + List(30) { 50.0 }).none { it?.jumped == true })
    }

    @Test
    fun restartOrPause_startsAgain() {
        val detector = ClockJumpDetector()
        run(List(30) { 50.0 }, detector)
        // The receiver restarted its clock
        assertTrue(run(List(30) { 900.0 }, detector, from = 30, count = 1).none { it?.jumped == true })
        // The app was in the background for a minute
        val later = run(List(30) { 50.0 }, detector, from = 120, count = 1)
        assertNull(later.first())
        assertTrue(later.none { it?.jumped == true })
    }

    @Test
    fun missingOrUncertainDrift_isNotCompared() {
        assertTrue(run(List(30) { null }).all { it == null })
        val detector = ClockJumpDetector()
        assertTrue((0 until 30).map { detector.add(it * second, 50.0, 400.0, 0) }.all { it == null })
    }
}
