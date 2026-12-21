package com.example.myapplication

import com.example.myapplication.data.gnss.engine.GalileoINavBitParser
import com.example.myapplication.data.gnss.net.BridgeRegistration
import com.example.myapplication.data.gnss.net.GalinavSentence
import com.example.myapplication.data.gnss.net.RawxRelaySentence
import com.example.myapplication.data.gnss.net.UdpGnssReceiver
import com.example.myapplication.data.gnss.net.UdpSourceLock
import com.example.myapplication.data.gnss.osnma.UbxRawxParser
import com.example.myapplication.data.gnss.usb.UbxProtocol
import com.example.myapplication.data.gnss.usb.ReceiverFrame
import com.example.myapplication.data.gnss.usb.UbxNmeaFramer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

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

    /** A RAWX payload with [count] Galileo measurements, distinct per satellite. */
    private fun rawxPayload(count: Int): ByteArray {
        val p = ByteBuffer.allocate(16 + 32 * count).order(ByteOrder.LITTLE_ENDIAN)
        p.putDouble(0, 123_456.5).putShort(8, 2448).put(11, count.toByte())
        for (i in 0 until count) {
            val o = 16 + 32 * i
            p.putDouble(o, 2.3e7 + 1_000.0 * i).put(o + 20, 2).put(o + 21, (i + 1).toByte()).put(o + 22, 1)
                .put(o + 26, (30 + i).toByte()).put(o + 27, 4).put(o + 30, 1)
        }
        return p.array()
    }

    private fun relay(payload: ByteArray) = withChecksum("PTRSRAWX," + payload.joinToString("") { "%02X".format(it) })

    @Test
    fun rawxRelay_fullEpochPassesTheUdpFramerAndMatchesUsb() {
        // Audit F22: 22 measurements make a 1455-byte sentence; the 256-byte NMEA limit used to drop 4..22
        for (count in listOf(1, 4, 22)) {
            val payload = rawxPayload(count)
            val datagram = (relay(payload) + "\r\n").toByteArray(Charsets.US_ASCII)
            val frames = UdpGnssReceiver.udpFramer().feed(datagram)
            assertEquals("count $count", 1, frames.size)
            val viaWifi = RawxRelaySentence.payload((frames[0] as ReceiverFrame.Nmea).sentence)!!

            // The same payload over USB, as a UBX frame
            val usbFrame = UbxNmeaFramer().feed(UbxProtocol.build(UbxProtocol.CLASS_RXM, UbxProtocol.ID_RXM_RAWX, payload))
                .single() as ReceiverFrame.Ubx
            val usbEpoch = UbxRawxParser.parsePayload(usbFrame.payload, 7L)!!
            val wifiEpoch = UbxRawxParser.parsePayload(viaWifi, 7L)!!
            assertEquals(usbEpoch, wifiEpoch)
            assertEquals(count, wifiEpoch.measurements.size)
        }
        assertTrue(UbxNmeaFramer().feed((relay(rawxPayload(22)) + "\r\n").toByteArray(Charsets.US_ASCII)).isEmpty())
    }

    @Test
    fun rawxRelay_rejectsBadInput() {
        val good = relay(rawxPayload(2))
        assertNotNull(RawxRelaySentence.payload(good))
        assertNull(RawxRelaySentence.payload(good.replaceFirst("PTRSRAWX,", "PTRSRAWX,0"))) // checksum mismatch
        val hex = rawxPayload(2).joinToString("") { "%02X".format(it) }
        assertNull(RawxRelaySentence.payload(withChecksum("PTRSRAWX," + hex.dropLast(2)))) // one byte short
        assertNull(RawxRelaySentence.payload(withChecksum("PTRSRAWX," + hex + "00"))) // one byte too many
        assertNull(RawxRelaySentence.payload(withChecksum("PTRSRAWX," + hex.dropLast(1) + "Z"))) // not hex
        assertNull(RawxRelaySentence.payload(withChecksum("PTRSRAWX,0102"))) // shorter than the header
    }

    @Test
    fun bridgeRegistration_pingsEveryFiveSecondsAndIgnoresOtherClients() {
        // Audit F23: the ESP32 broadcasts only while no client is registered, so the phone registers too
        val r = BridgeRegistration(intervalMillis = 5_000)
        assertTrue(r.due(0))
        assertFalse(r.due(4_999))
        assertTrue(r.due(5_000))
        assertTrue(r.due(1_000)) // clock went back: send again rather than wait
        val ping = "TRISAT_PING\r\n".toByteArray(Charsets.US_ASCII)
        assertTrue(BridgeRegistration.isPing(ping, ping.size))
        val nmea = "\$GPGGA,1*00\r\n".toByteArray(Charsets.US_ASCII)
        assertFalse(BridgeRegistration.isPing(nmea, nmea.size))
    }
}
