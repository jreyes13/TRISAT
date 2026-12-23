package com.example.myapplication

import com.example.myapplication.data.gnss.engine.AssistedOsnmaClient
import com.example.myapplication.data.gnss.engine.AssistedOsnmaUiState
import com.example.myapplication.data.gnss.engine.GalileoINavBitParser
import com.example.myapplication.data.gnss.engine.GstTime
import com.example.myapplication.data.gnss.engine.OsnmaVerificationEngine
import com.example.myapplication.data.gnss.model.GalileoInavMessage
import com.example.myapplication.data.gnss.model.OsnmaStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistedOsnmaTest {

    @Test
    fun testGalileoINav240BitParser_DecodesCrc24qOsnmaAndGst() {
        val wt5 = GalileoINavBitParser.buildWordType5(wn = 1248, tow = 345660)
        val page = GalileoINavBitParser.buildFull240BitNominalPage(
            data128 = wt5,
            hkrootByte = 0x82.toByte(),
            mack4 = byteArrayOf(0x7B, 0xB2.toByte(), 0x38, 0xC8.toByte())
        )

        val parsed = GalileoINavBitParser.parseFull240Bit(svid = 2, data = page)
        assertNotNull(parsed)
        assertTrue(parsed!!.crcValid)
        assertEquals(5, parsed.wordType)
        assertEquals("82", parsed.hkrootHex)
        assertEquals("7BB238C8", parsed.mackHex)
        assertEquals("827BB238C8", parsed.osnma40Hex)
        assertEquals(GstTime(1248, 345660), parsed.decodedGst)

        // Flip 1 bit -> CRC-24Q must fail
        val tampered = page.copyOf()
        tampered[12] = (tampered[12].toInt() xor 0x01).toByte()
        val parsedBad = GalileoINavBitParser.parseFull240Bit(svid = 2, data = tampered)
        assertNotNull(parsedBad)
        assertFalse(parsedBad!!.crcValid)
    }

    @Test
    fun testAndroid228BitLayout_29Bytes_DecodesOsnmaAndCrc() {
        val wt5 = GalileoINavBitParser.buildWordType5(wn = 1248, tow = 345660)
        val page240 = GalileoINavBitParser.buildFull240BitNominalPage(
            data128 = wt5,
            hkrootByte = 0x82.toByte(),
            mack4 = byteArrayOf(0x7B, 0xB2.toByte(), 0x38, 0xC8.toByte())
        )
        val android29 = GalileoINavBitParser.toAndroid228(page240)
        assertEquals(29, android29.size)

        // Documented Android TYPE_GAL_I format (228 bits / 29 bytes) must parse
        val parsed = GalileoINavBitParser.parseAndroidNavMessage(svid = 2, data = android29)
        assertNotNull(parsed)
        assertTrue(parsed!!.crcValid)
        assertEquals(5, parsed.wordType)
        assertEquals("827BB238C8", parsed.osnma40Hex)
        assertTrue(parsed.hasNonZeroOsnma)
        assertEquals(GstTime(1248, 345660), parsed.decodedGst)

        // 30-byte full pages still route to the 240-bit layout
        val parsed240 = GalileoINavBitParser.parseAndroidNavMessage(svid = 2, data = page240)
        assertNotNull(parsed240)
        assertTrue(parsed240!!.crcValid)
        assertEquals("827BB238C8", parsed240.osnma40Hex)

        // A flipped OSNMA bit breaks CRC-24Q in the 29-byte layout
        val tampered = android29.copyOf()
        tampered[18] = (tampered[18].toInt() xor 0x10).toByte()
        assertFalse(GalileoINavBitParser.parseAndroidNavMessage(2, tampered)!!.crcValid)

        // Too short -> not parsed
        assertEquals(null, GalileoINavBitParser.parseAndroidNavMessage(2, ByteArray(20)))
    }

    /** 82 pages of E28 as a Pixel 6 (Broadcom BCM4776) delivered them: the 4 spare bits come first. */
    @Test
    fun pixel6Pages_withSpareBitsFirst_areAllReadCorrectly() {
        val pages = javaClass.getResource("/pixel6_inav_right_aligned.txt")!!.readText().trim().lines().map { it.split(' ') }
        assertEquals(82, pages.size)
        var asDelivered = 0
        for ((sv, hex) in pages) {
            val svid = sv.drop(1).toInt()
            val data = com.example.myapplication.data.gnss.osnma.OsnmaHex.decode(hex)!!
            if (GalileoINavBitParser.parseAndroid228(svid, data)!!.crcValid) asDelivered++
            val page = GalileoINavBitParser.parseAndroidNavMessage(svid, data)!!
            assertTrue(hex, page.crcValid)
            assertTrue("word type ${page.wordType}", page.wordType in 0..10 || page.wordType in 16..20)
            // Aligning is final: doing it twice changes nothing
            val aligned = GalileoINavBitParser.alignAndroid228(data)
            assertTrue(aligned.contentEquals(GalileoINavBitParser.alignAndroid228(aligned)))
        }
        // Two of them pass the CRC in the wrong place too, so the CRC cannot choose the layout
        assertEquals(2, asDelivered)
    }

    @Test
    fun documentedLayout_isLeftUntouched() {
        for (tow in 345600..345900 step 2) {
            val page = GalileoINavBitParser.toAndroid228(
                GalileoINavBitParser.buildFull240BitNominalPage(
                    data128 = GalileoINavBitParser.buildWordType5(wn = 1248, tow = tow),
                    hkrootByte = 0x82.toByte(), mack4 = byteArrayOf(0x7B, 0xB2.toByte(), 0x38, 0xC8.toByte())
                )
            )
            assertTrue(page.contentEquals(GalileoINavBitParser.alignAndroid228(page)))
        }
    }

    @Test
    fun phoneClockAndSpeedLines_sayWhatIsUnknown() {
        val log = com.example.myapplication.data.gnss.osnma.SessionLog
        assertEquals("drift -412.5 ns/s · uncertainty 3.0 ns/s · discontinuities 2", log.phoneClockLine(-412.5, 3.0, 2))
        assertEquals("drift not reported · uncertainty unknown · discontinuities 0", log.phoneClockLine(null, null, 0))
        assertEquals("speed 1.80 m/s · uncertainty unknown · position accuracy 29.0 m", log.phoneSpeedLine(1.8f, null, 29f))
    }

    @Test
    fun testOsnmaVerificationEngine_AssistedBitwiseAndSpoofingTransitions() {
        val engine = OsnmaVerificationEngine()
        val sampleMsg = GalileoInavMessage(
            svid = 2,
            type = 6,
            typeName = "GAL_I",
            submessageId = 5,
            messageId = 0,
            status = 1,
            rawBytes = byteArrayOf(0x01, 0x02, 0x03),
            hexData = "010203"
        )

        // Without Assisted OSNMA results -> remains UNAUTHENTICATED
        assertEquals(OsnmaStatus.UNAUTHENTICATED, engine.verifyOsnma(listOf(sampleMsg)))

        val now = 1_000_000L

        // With a recent Bitwise match -> BITWISE_VERIFIED
        val matchedState = AssistedOsnmaUiState(
            isConnected = true, matchedCount = 3, mismatchCount = 0, lastMatchAtMillis = now - 2_000L
        )
        assertEquals(OsnmaStatus.BITWISE_VERIFIED, engine.verifyOsnma(listOf(sampleMsg), matchedState, now))

        // A stale match no longer vouches for the live signal
        val staleState = matchedState.copy(lastMatchAtMillis = now - 60_000L)
        assertEquals(OsnmaStatus.UNAUTHENTICATED, engine.verifyOsnma(listOf(sampleMsg), staleState, now))

        // Results from a disconnected session are ignored
        val disconnectedState = matchedState.copy(isConnected = false)
        assertEquals(OsnmaStatus.UNAUTHENTICATED, engine.verifyOsnma(listOf(sampleMsg), disconnectedState, now))

        // With Bitwise mismatch -> FAILED
        val spoofedState = matchedState.copy(mismatchCount = 1)
        assertEquals(OsnmaStatus.FAILED, engine.verifyOsnma(listOf(sampleMsg), spoofedState, now))

        // With GST time-spoofing -> FAILED
        val timeSpoofState = matchedState.copy(isTimeSpoofingSuspected = true)
        assertEquals(OsnmaStatus.FAILED, engine.verifyOsnma(listOf(sampleMsg), timeSpoofState, now))
    }

    @Test
    fun testBitwiseResponse_RecomputedLocallyNotTrustedFromServer() {
        // Exact reference -> match
        val ok = AssistedOsnmaClient.evaluateBitwiseResponse(
            svid = 2, gstSeconds = 345691L, osnma40Hex = "827BB238C8",
            responseSvid = 2, responseGstSeconds = 345690L,
            hasReference = true, referenceOsnmaHex = "827BB238C8"
        )
        assertTrue(ok.hasReference)
        assertTrue(ok.matched)
        assertEquals(40, ok.matchingBits)

        // One differing bit -> mismatch, even if the server claimed otherwise
        val bad = AssistedOsnmaClient.evaluateBitwiseResponse(
            svid = 2, gstSeconds = 345690L, osnma40Hex = "827BB238C9",
            responseSvid = 2, responseGstSeconds = 345690L,
            hasReference = true, referenceOsnmaHex = "827BB238C8"
        )
        assertTrue(bad.hasReference)
        assertFalse(bad.matched)
        assertEquals(39, bad.matchingBits)

        // Response for another satellite or epoch -> not counted
        val wrongSv = AssistedOsnmaClient.evaluateBitwiseResponse(
            svid = 2, gstSeconds = 345690L, osnma40Hex = "827BB238C8",
            responseSvid = 11, responseGstSeconds = 345690L,
            hasReference = true, referenceOsnmaHex = "827BB238C8"
        )
        assertFalse(wrongSv.hasReference)
        val wrongGst = AssistedOsnmaClient.evaluateBitwiseResponse(
            svid = 2, gstSeconds = 345690L, osnma40Hex = "827BB238C8",
            responseSvid = 2, responseGstSeconds = 345630L,
            hasReference = true, referenceOsnmaHex = "827BB238C8"
        )
        assertFalse(wrongGst.hasReference)

        // Malformed reference -> not counted
        val malformed = AssistedOsnmaClient.evaluateBitwiseResponse(
            svid = 2, gstSeconds = 345690L, osnma40Hex = "827BB238C8",
            responseSvid = 2, responseGstSeconds = 345690L,
            hasReference = true, referenceOsnmaHex = "XYZ"
        )
        assertFalse(malformed.hasReference)
    }
}
