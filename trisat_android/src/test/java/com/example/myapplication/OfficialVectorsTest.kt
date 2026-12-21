package com.example.myapplication

import com.example.myapplication.data.gnss.engine.GalileoINavBitParser
import com.example.myapplication.data.gnss.osnma.EuspaKeyException
import com.example.myapplication.data.gnss.osnma.EuspaOsnmaXmlLoader
import com.example.myapplication.data.gnss.osnma.EuspaTrustAnchors
import com.example.myapplication.data.gnss.osnma.OsnmaHex
import com.example.myapplication.data.gnss.osnma.OsnmaLiveEventKind
import com.example.myapplication.data.gnss.osnma.OsnmaLiveVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

/**
 * The official OSNMA test vectors (Receiver Guidelines v1.3, Annex B; audit F19). They belong to EUSPA/GSC and are not
 * in the repository: without docs/EUSPA/test_vectors the test is skipped. Their keys are test keys, loaded here only.
 * The same cases and limits as trisat_web/tests/test_official_vectors.py.
 */
class OfficialVectorsTest {
    private val root = listOf("../docs/EUSPA/test_vectors", "docs/EUSPA/test_vectors").map(::File).firstOrNull { it.isDirectory }

    /** [silent]: seconds from the start in which the status is "Don't use" (or OSNMA is off). */
    private class Case(val folder: String, val tree: Int, val pkid: Int, val keys: Int, val tags: Int, val silent: IntRange? = null, val nextPkid: Int? = null)

    private val cases = listOf(
        Case("configuration_1", 1, 1, 119, 12_000),
        Case("configuration_2", 2, 2, 119, 11_000),
        Case("eoc_step1", 2, 7, 119, 13_000), // the next chain's KROOT arrives while this one is in force
        Case("eoc_step2", 2, 7, 119, 13_000), // the chain changes at 1800 s
        Case("crev_step1", 2, 7, 59, 6_000, 1830..3600),
        Case("crev_step2", 2, 7, 60, 6_000, 0..1800),
        Case("crev_step3", 2, 7, 119, 13_000),
        Case("npk_step1", 2, 7, 119, 12_000),
        Case("npk_step2", 2, 7, 119, 13_000),
        Case("npk_step2", 2, 8, 73, 8_000), // the new key signs from 1800 s only
        Case("npk_step2", 2, 7, 119, 13_000, nextPkid = 8), // the user loads the new key file at 1800 s (audit F20)
        Case("npk_step3", 2, 8, 119, 13_000),
        Case("pkrev_step1", 2, 8, 59, 6_000, 1830..3600),
        Case("nmt_step2", 3, 1, 73, 8_000),
        Case("nmt_step3", 3, 1, 119, 12_000),
        Case("oam_step1", 3, 1, 59, 6_000, 1830..3600),
        Case("oam_step2", 3, 1, 0, 0, 0..3600),
    )

    @Test
    fun officialVectors_verifyWithoutFailures() {
        assumeTrue("official vectors not in docs/EUSPA/test_vectors", root != null)
        cases.parallelStream().forEach { run(it) }
    }

    /**
     * PKID 9 signs the other three vectors (pkrev_step2, pkrev_step3, nmt_step1) with ECDSA P-521, which TRISAT does not
     * implement: the key is refused when it is loaded, so nothing can be authenticated with it.
     */
    @Test
    fun p521Key_isRefused() {
        assumeTrue("official vectors not in docs/EUSPA/test_vectors", root != null)
        val error = assertThrows(EuspaKeyException::class.java) { anchors(2, 9) }
        assertTrue(error.message, error.message!!.contains("P-256"))
    }

    private fun anchors(tree: Int, pkid: Int): EuspaTrustAnchors {
        fun xml(kind: String) = File(root, "cryptographic_material/Merkle_tree_$tree/$kind").listFiles()!!
            .first { it.name.endsWith("PKID_$pkid.xml") }.readBytes()
        return EuspaOsnmaXmlLoader.load(xml("MerkleTree"), xml("PublicKey"))
    }

    private fun run(c: Case) {
        val name = "${c.folder} tree ${c.tree} PKID ${c.pkid}"
        val verifier = OsnmaLiveVerifier()
        verifier.applyTrustAnchors(anchors(c.tree, c.pkid))
        val file = File(root, "osnma_test_vectors/${c.folder}").listFiles()!!.first { it.extension == "csv" }
        // The file name gives the GST of the first page; reception is one second into each page, on a clock set to GST
        val format = DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd_MMM_yyyy_'GST'_HH_mm_ss").toFormatter(Locale.ENGLISH)
        val start = (LocalDateTime.parse(file.nameWithoutExtension, format).toEpochSecond(ZoneOffset.UTC) - 18 + 1) * 1000
        val satellites = file.readLines().drop(1).filter { it.isNotBlank() }.map { val f = it.split(','); f[0].toInt() to f[2].trim() }
        for (i in 0 until satellites[0].second.length / 60) {
            val at = start + 2000L * i
            if (i == 900 && c.nextPkid != null) verifier.applyTrustAnchors(anchors(c.tree, c.nextPkid), at)
            for ((svid, bits) in satellites) {
                val page = GalileoINavBitParser.parseFull240Bit(svid, OsnmaHex.decode(bits.substring(60 * i, 60 * i + 60))!!) ?: continue
                assertTrue("$name CRC", page.crcValid)
                verifier.ingest(page, at)
            }
            val s = 2 * i + 2
            if (s % 30 != 0) continue
            val count = verifier.summary(true, at).authenticatedSvids.size
            if (c.silent != null && s in c.silent) {
                assertEquals("$name at $s s", 0, count)
                assertTrue("$name at $s s", verifier.authenticatedEphemerides().isEmpty())
            } else if (c.folder.startsWith("eoc") && s >= 300) {
                assertTrue("$name at $s s: $count, the chain renewal must not interrupt authentication", count >= 20)
            }
        }
        val events = verifier.drainEvents()
        val sum = verifier.summary(true, start + 3_600_000)
        assertEquals("$name failed tags", 0, sum.failedTags)
        assertEquals("$name rejected keys", 0, events.count { it.kind == OsnmaLiveEventKind.TESLA_KEY_REJECTED })
        assertEquals("$name keys", c.keys, sum.verifiedTeslaKeys)
        if (c.nextPkid != null) assertTrue(name, events.any { it.kind == OsnmaLiveEventKind.KROOT_VERIFIED && "PKID ${c.nextPkid})" in it.message })
        assertTrue("$name tags ${sum.verifiedTags}", if (c.tags == 0) sum.verifiedTags == 0 else sum.verifiedTags >= c.tags)
    }
}
