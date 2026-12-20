package com.example.myapplication

import com.example.myapplication.data.gnss.engine.GalileoINavBitParser
import com.example.myapplication.data.gnss.model.ConstellationType
import com.example.myapplication.data.gnss.usb.NmeaGnssParser
import com.example.myapplication.data.gnss.usb.ReceiverFrame
import com.example.myapplication.data.gnss.usb.SfrbxDecoder
import com.example.myapplication.data.gnss.usb.UbxNmeaFramer
import com.example.myapplication.data.gnss.usb.UbxProtocol
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbGnssTest {

    private fun nmea(body: String): String {
        var sum = 0
        for (c in body) sum = sum xor c.code
        return "$" + body + "*" + "%02X".format(sum)
    }

    private val monVerPoll = byteArrayOf(0xB5.toByte(), 0x62, 0x0A, 0x04, 0x00, 0x00, 0x0E, 0x34)

    private fun galileoPage240(hkroot: Byte, mack: ByteArray): ByteArray =
        GalileoINavBitParser.buildFull240BitNominalPage(
            GalileoINavBitParser.buildWordType5(wn = 1300, tow = 345_690), hkroot, mack
        )

    private fun sfrbxPayload(svid: Int, sigId: Int, words: ByteArray, gnssId: Int = 2, numWords: Int = 8): ByteArray {
        val p = ByteArray(8 + words.size)
        p[0] = gnssId.toByte()
        p[1] = svid.toByte()
        p[2] = sigId.toByte()
        p[4] = numWords.toByte()
        p[6] = 2 // version
        System.arraycopy(words, 0, p, 8, words.size)
        return p
    }

    // ---------- UBX ----------

    @Test
    fun ubxBuild_matchesKnownMonVerPoll() {
        assertArrayEquals(monVerPoll, UbxProtocol.build(UbxProtocol.CLASS_MON, UbxProtocol.ID_MON_VER))
    }

    @Test
    fun valset_enablesSfrbxOnUsbInRamOnly() {
        val msg = UbxProtocol.valsetRamU1(listOf(UbxProtocol.KEY_UBX_RXM_SFRBX_USB to 1))
        val frame = UbxNmeaFramer().feed(msg).single() as ReceiverFrame.Ubx
        assertEquals(0x06, frame.msgClass)
        assertEquals(0x8A, frame.msgId)
        // version 0, layers RAM, reserved, key 0x20910234 little-endian, value 1
        assertArrayEquals(byteArrayOf(0, 1, 0, 0, 0x34, 0x02, 0x91.toByte(), 0x20, 1), frame.payload)
    }

    @Test
    fun usbConfiguration_isAllValidUbx() {
        val commands = UbxProtocol.usbReceiverConfiguration()
        val joined = commands.fold(ByteArray(0)) { acc, b -> acc + b }
        assertEquals(commands.size, UbxNmeaFramer().feed(joined).size)
    }

    @Test
    fun constellations_galileoOnlyAndReadback() {
        val set = (UbxNmeaFramer().feed(UbxProtocol.constellations(galileoOnly = true)).single() as ReceiverFrame.Ubx).payload
        assertEquals(1, set[1].toInt()) // RAM only
        // The receiver answers with the same key-value pairs, as version 1
        val answer = set.copyOf().also { it[0] = 1; it[1] = 0 }
        assertEquals(listOf("Galileo"), UbxProtocol.parseConstellations(answer))
        val all = (UbxNmeaFramer().feed(UbxProtocol.constellations(galileoOnly = false)).single() as ReceiverFrame.Ubx).payload
        assertEquals(6, UbxProtocol.parseConstellations(all.copyOf().also { it[0] = 1 })!!.size)
        assertNull(UbxProtocol.parseConstellations(set))
        val poll = (UbxNmeaFramer().feed(UbxProtocol.pollConstellations()).single() as ReceiverFrame.Ubx).payload
        assertEquals(4 + 6 * 4, poll.size)
        assertArrayEquals(byteArrayOf(0x21, 0x00, 0x31, 0x10), poll.copyOfRange(4, 8))
        assertArrayEquals(
            byteArrayOf(0xB5.toByte(), 0x62, 0x06, 0x04, 4, 0, 0xFF.toByte(), 0xFF.toByte(), 2, 0), UbxProtocol.coldStart().copyOf(10)
        )
    }

    // ---------- Framer ----------

    @Test
    fun framer_handlesEverySplitOfAMixedStream() {
        val gga = nmea("GNGGA,092750.000,4024.0000,N,00342.0000,W,1,08,1.03,650.0,M,51.0,M,,")
        val sfrbx = UbxProtocol.build(0x02, 0x13, sfrbxPayload(2, 1, ByteArray(32)))
        val traffic = "noise".toByteArray() + byteArrayOf(0xB5.toByte()) +
            (gga + "\r\n").toByteArray() + sfrbx + monVerPoll
        for (split in 0..traffic.size) {
            val framer = UbxNmeaFramer()
            val frames = framer.feed(traffic.copyOfRange(0, split)) + framer.feed(traffic.copyOfRange(split, traffic.size))
            assertEquals("split=$split", 3, frames.size)
            assertEquals(gga, (frames[0] as ReceiverFrame.Nmea).sentence)
            assertEquals(0x13, (frames[1] as ReceiverFrame.Ubx).msgId)
            assertEquals(0x04, (frames[2] as ReceiverFrame.Ubx).msgId)
        }
    }

    @Test
    fun framer_skipsBadChecksumsAndResynchronises() {
        val badUbx = monVerPoll.copyOf().also { it[7] = 0 }
        val badNmea = "\$GNTXT,01,01,02,Bad*00\r\n".toByteArray()
        val good = nmea("GNTXT,01,01,02,Good")
        val frames = UbxNmeaFramer().feed(badUbx + badNmea + (good + "\r\n").toByteArray() + monVerPoll)
        assertEquals(2, frames.size)
        assertEquals(good, (frames[0] as ReceiverFrame.Nmea).sentence)
        assertTrue(frames[1] is ReceiverFrame.Ubx)
    }

    @Test
    fun framer_dropsOversizedUbxLength() {
        val bogus = byteArrayOf(0xB5.toByte(), 0x62, 0x02, 0x13, 0xFF.toByte(), 0xFF.toByte())
        val frames = UbxNmeaFramer(maxUbxPayload = 1024).feed(bogus + monVerPoll)
        assertEquals(1, frames.size)
    }

    // ---------- SFRBX Galileo I/NAV ----------

    @Test
    fun sfrbx_oddHalfPageStartsAtWord4_likeRtklib() {
        val words = GalileoINavBitParser.buildUbxSfrbxWords(galileoPage240(0x82.toByte(), byteArrayOf(0x7B, 0xB2.toByte(), 0x38, 0xC8.toByte())))
        // Word 0 is little-endian; its most significant bit (byte 3, bit 7) is the even/odd flag = 0.
        assertEquals(0, (words[3].toInt() shr 7) and 1)
        // RTKLIB decode_enav: part2 = getbitu(buff, 128, 1) -> MSB of word 4 (byte 19) is the odd flag = 1.
        assertEquals(1, (words[19].toInt() shr 7) and 1)
        // Word type 5 sits in bits 29..24 of word 0.
        assertEquals(5, words[3].toInt() and 0x3F)
    }

    @Test
    fun sfrbx_decodesCrcValidOsnmaPage_throughAndroidPipeline() {
        val words = GalileoINavBitParser.buildUbxSfrbxWords(galileoPage240(0x82.toByte(), byteArrayOf(0x7B, 0xB2.toByte(), 0x38, 0xC8.toByte())))
        val page = SfrbxDecoder.decodeGalileo(sfrbxPayload(svid = 2, sigId = 1, words = words))
        assertNotNull(page)
        assertTrue(page!!.isE1)
        assertEquals(2, page.svid)

        val direct = GalileoINavBitParser.parseUbxSfrbx228(2, page.words)!!
        assertTrue(direct.crcValid)
        assertEquals("827BB238C8", direct.osnma40Hex)

        val android228 = GalileoINavBitParser.sfrbxWordsToAndroid228(page.words)!!
        assertEquals(29, android228.size)
        val viaAndroid = GalileoINavBitParser.parseAndroidNavMessage(2, android228)!!
        assertTrue(viaAndroid.crcValid)
        assertEquals(5, viaAndroid.wordType)
        assertEquals("827BB238C8", viaAndroid.osnma40Hex)
        assertEquals(1300, viaAndroid.decodedGst?.weekNumber)
    }

    @Test
    fun sfrbx_corruptedBitFailsCrc() {
        val words = GalileoINavBitParser.buildUbxSfrbxWords(galileoPage240(0x82.toByte(), byteArrayOf(1, 2, 3, 4)))
        words[10] = (words[10].toInt() xor 0x01).toByte()
        assertFalse(GalileoINavBitParser.parseUbxSfrbx228(2, words)!!.crcValid)
    }

    @Test
    fun sfrbx_rejectsNonGalileoShortAndE5bIsNotE1() {
        val words = ByteArray(32)
        assertNull(SfrbxDecoder.decodeGalileo(sfrbxPayload(3, 0, words, gnssId = 0))) // GPS
        assertNull(SfrbxDecoder.decodeGalileo(sfrbxPayload(3, 1, words, numWords = 9))) // inconsistent length
        assertNull(SfrbxDecoder.decodeGalileo(sfrbxPayload(40, 1, words))) // invalid svid
        assertNull(SfrbxDecoder.decodeGalileo(sfrbxPayload(3, 6, words))) // E5b-Q
        assertFalse(SfrbxDecoder.decodeGalileo(sfrbxPayload(3, 5, words))!!.isE1) // E5b-I: no OSNMA
    }

    // ---------- NMEA ----------

    @Test
    fun nmea_ggaGsvGsa_buildFixAndSatellites() {
        val parser = NmeaGnssParser()
        val now = 1_000_000L
        assertTrue(parser.parse(nmea("GNGGA,092750.000,4024.0000,N,00342.0000,W,1,08,1.03,650.0,M,51.0,M,,"), now))
        val fix = parser.lastFix!!
        assertEquals(40.4, fix.latitude, 1e-9)
        assertEquals(-3.7, fix.longitude, 1e-9)
        assertEquals(650.0, fix.altitudeMeters, 1e-9)
        assertEquals(8, fix.satellitesUsed)

        parser.parse(nmea("GAGSV,1,1,02,05,45,120,38,11,10,300,22,7"), now)
        parser.parse(nmea("GLGSV,1,1,01,70,30,200,31,1"), now)
        parser.parse(nmea("GNGSA,A,3,05,,,,,,,,,,,,1.8,1.0,1.5,3"), now)

        val sats = parser.satellites(now)
        val e05 = sats.single { it.constellation == ConstellationType.GALILEO && it.svid == 5 }
        assertEquals(38f, e05.cn0DbHz)
        assertTrue(e05.usedInFix)
        assertFalse(sats.single { it.constellation == ConstellationType.GALILEO && it.svid == 11 }.usedInFix)
        assertNotNull(sats.singleOrNull { it.constellation == ConstellationType.GLONASS && it.svid == 6 })

        // Satellites not reported again are dropped after the stale timeout.
        assertTrue(parser.satellites(now + 10_000).isEmpty())
    }

    @Test
    fun nmea_twoSignalsOfASatelliteAreKeptApart() {
        val parser = NmeaGnssParser()
        parser.parse(nmea("GAGSV,1,1,01,27,45,188,41,7"), 0L)
        parser.parse(nmea("GAGSV,1,1,01,27,45,188,38,2"), 0L)
        parser.parse(nmea("GAGSV,1,1,02,27,45,188,,15,66,057,,0"), 0L)
        parser.parse(nmea("GBGSV,1,1,01,19,36,120,15,B"), 0L)
        parser.parse(nmea("GNGSA,A,3,27,,,,,,,,,,,,1.8,1.0,1.5,3"), 0L)
        val sats = parser.satellites(0L)
        assertEquals(listOf(1575.42e6 to 41f, 1207.14e6 to 38f, 1207.14e6 to 15f), sats.map { it.carrierFrequencyHz to it.cn0DbHz })
        assertTrue(sats.filter { it.svid == 27 }.all { it.usedInFix })
    }

    @Test
    fun nmea_noFixGivesQualityZero() {
        val parser = NmeaGnssParser()
        parser.parse(nmea("GNGGA,,,,,,0,00,99.99,,,,,,"))
        assertEquals(0, parser.lastFix!!.quality)
    }
}
