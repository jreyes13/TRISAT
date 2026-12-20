package com.example.myapplication

import com.example.myapplication.data.gnss.model.ConstellationType
import com.example.myapplication.data.gnss.model.SatelliteDetail
import com.example.myapplication.ui.components.bandLabel
import com.example.myapplication.ui.components.signalsBySatellite
import org.junit.Assert.assertEquals
import org.junit.Test

class SignalStrengthTest {
    private fun sat(constellation: ConstellationType, svid: Int, mhz: Double) =
        SatelliteDetail(svid, constellation, 40f, 45f, 90f, mhz * 1e6, hasCarrierFrequency = true)

    @Test
    fun onlyTheSelectedConstellation_oneEntryPerSatellite() {
        val sats = listOf(
            sat(ConstellationType.GALILEO, 12, 1176.45), sat(ConstellationType.GPS, 5, 1575.42),
            sat(ConstellationType.GALILEO, 5, 1575.42), sat(ConstellationType.GALILEO, 12, 1575.42)
        )
        val bars = signalsBySatellite(sats, ConstellationType.GALILEO)
        assertEquals(listOf(5, 12), bars.map { it.first().svid })
        // Without a filter: every constellation, Galileo first
        assertEquals(listOf("E05", "E12", "G05"), signalsBySatellite(sats, null).map { it.first().formattedSvid })
        assertEquals(listOf("E1", "E5a"), bars[1].map { bandLabel(it.constellation, it.carrierFrequencyMhz) })
    }

    @Test
    fun bandLabels() {
        assertEquals("E5b", bandLabel(ConstellationType.GALILEO, 1207.14))
        assertEquals("E6", bandLabel(ConstellationType.GALILEO, 1278.75))
        assertEquals("L2", bandLabel(ConstellationType.GPS, 1227.6))
        assertEquals("G2", bandLabel(ConstellationType.GLONASS, 1246.0))
        assertEquals("B1", bandLabel(ConstellationType.BEIDOU, 1561.098))
        assertEquals("", bandLabel(ConstellationType.GPS, 0.0))
    }
}
