package com.example.myapplication

import com.example.myapplication.data.gnss.engine.GalileoINavBitParser
import com.example.myapplication.data.gnss.net.GalinavSentence
import com.example.myapplication.data.gnss.net.UdpSourceLock
import com.example.myapplication.data.gnss.usb.ReceiverFrame
import com.example.myapplication.data.gnss.usb.UbxNmeaFramer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UdpGnssTest {

    private fun withChecksum(body: String): String {
        val sum = body.fold(0) { acc, c -> acc xor c.code }
        return "$%s*%02X".format(body, sum)
    }

    private val words = ByteArray(32) { (it * 7 + 3).toByte() }
    private val hex = words.joinToString("") { "%02X".format(it) }

    @Test
    fun galinav_esp32SentenceKeepsTheSfrbxWords() {
        val page = GalinavSentence.parse(withChecksum("GALINAV,11,4,$hex"))!!
        assertEquals(11, page.svid)
        assertTrue(page.isE1)
        assertArrayEquals(words, page.words)
        assertNotNull(GalileoINavBitParser.sfrbxWordsToAndroid228(page.words))
    }

    @Test
    fun galinav_datagramPassesTheFramerWhole() {
        val datagram = (withChecksum("GALINAV,11,4,$hex") + "\n").toByteArray(Charsets.US_ASCII)
        val frames = UbxNmeaFramer().feed(datagram)
        assertEquals(1, frames.size)
        assertNotNull(GalinavSentence.parse((frames[0] as ReceiverFrame.Nmea).sentence))
    }

    @Test
    fun galinav_rejectsBadInput() {
        val good = withChecksum("GALINAV,11,4,$hex")
        assertNull(GalinavSentence.parse(good.replaceFirst("11", "12"))) // checksum mismatch
        assertNull(GalinavSentence.parse(withChecksum("GALINAV,40,4,$hex"))) // invalid svid
        assertNull(GalinavSentence.parse(withChecksum("GALINAV,11,4,${hex.dropLast(2)}"))) // short page
        assertNull(GalinavSentence.parse(withChecksum("GALINAV,11,4,${hex.dropLast(1)}Z"))) // not hex
        // Simulator / relay form with the OSNMA bits appended.
        assertNull(GalinavSentence.parse(withChecksum("GALINAV,11,4,$hex,827BB238C8")))
    }

    @Test
    fun sourceLock_ignoresSecondSenderUntilTheFirstGoesSilent() {
        val lock = UdpSourceLock(timeoutMillis = 5_000)
        assertTrue(lock.accept("192.168.4.1", 0))
        assertFalse(lock.accept("192.168.4.2", 1_000))
        assertTrue(lock.accept("192.168.4.1", 4_000))
        assertFalse(lock.expire(9_000))
        assertTrue(lock.expire(9_001))
        assertTrue(lock.accept("192.168.4.2", 9_002))
    }
}
