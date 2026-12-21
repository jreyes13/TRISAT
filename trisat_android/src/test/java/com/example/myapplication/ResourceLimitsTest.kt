package com.example.myapplication

import com.example.myapplication.data.gnss.osnma.EuspaKeyFileStore
import com.example.myapplication.data.gnss.osnma.LiveOsnmaSession
import com.example.myapplication.data.gnss.osnma.ReplayUiState
import com.example.myapplication.data.gnss.osnma.SessionLog
import com.example.myapplication.data.gnss.osnma.SessionLogReplayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.Instant

/** Audit F31 and F32 with real limits. Both need preparation and are skipped without it (testdata/README.md). */
class ResourceLimitsTest {
    /** `TRISAT_FULL_DISK`: a folder on a small volume made for the test. */
    @Test
    fun fullDisk_stopsTheLogVisiblyAndANewFileContinues() {
        val path = System.getenv("TRISAT_FULL_DISK")
        assumeTrue("TRISAT_FULL_DISK not set", path != null)
        val volume = File(path!!)
        assumeTrue("refusing to fill a volume of ${volume.totalSpace} bytes", volume.totalSpace in 1 until (64L shl 20))
        val log = SessionLog(File(volume, "Android"))
        val line = "x".repeat(1000)
        for (round in 0 until 200) {
            if (log.lastError != null) break
            repeat(500) { log.write("SYS", line) }
            Thread.sleep(50)
        }
        assertNotNull("the disk never filled", log.lastError)
        assertNotNull(log.stoppedAtMillis)
        assertTrue(!log.isRecording)
        println("Full disk: ${log.lastError}, ${log.file.length()} bytes saved")
        assertTrue(log.file.delete()) // room again
        assertTrue(log.startNewFile())
        log.write("SYS", "after the disk had room again")
        log.close()
        assertTrue("after the disk had room again" in log.file.readText())
        log.file.delete()
    }

    /** `TRISAT_MEASURE_REPLAY=1`, in a JVM with the phone's heap limit: two imports of the largest log in a row. */
    @Test
    fun largestReplay_fitsInTheHeapTwice() {
        assumeTrue("TRISAT_MEASURE_REPLAY not set", System.getenv("TRISAT_MEASURE_REPLAY") != null)
        val dir = File(System.getProperty("java.io.tmpdir"), "trisat-replay-${System.nanoTime()}").apply { mkdirs() }
        try {
            val big = File(dir, "big.log")
            val pages = listOf("../testdata", "testdata").map { File(it, "osnma/s22_zedf9p_e1b_inav_slowmac.csv") }.first { it.isFile }
                .readLines().filter { it.isNotBlank() && it[0] != '#' }.map { it.split(',') }
            val rawx = "B5620215" + "00".repeat(4 + 16 + 32 * 30) // 30 measurements, as long as a real frame
            big.bufferedWriter().use { w ->
                var bytes = 0L
                var at = pages[0][0].toLong()
                var i = 0
                while (bytes < SessionLog.MAX_FILE_BYTES - 4_000) {
                    val p = pages[i++ % pages.size]
                    val stamp = Instant.ofEpochMilli(at).toString().let { if ('.' in it) it else it.dropLast(1) + ".000Z" }
                    val text = "$stamp [INAV] E${p[1].padStart(2, '0')} GAL_E1 WT1 CRC OK ${p[2]}\n" +
                        (if (i % 8 == 0) "$stamp [RAWX] $rawx\n" else "") +
                        "$stamp [RX] \$GNGSV,4,1,13,02,65,315,44,05,40,120,40,08,30,060,38,11,25,200,35,1*6F\n"
                    w.write(text)
                    bytes += text.length
                    at += 250
                }
            }
            val session = LiveOsnmaSession(EuspaKeyFileStore(File(dir, "euspa")), SessionLog(File(dir, "Logs")))
            val replayer = SessionLogReplayer(session, CoroutineScope(SupervisorJob()))
            val runtime = Runtime.getRuntime()
            println("${big.length() shr 20} MiB log, heap limit ${runtime.maxMemory() shr 20} MiB")
            repeat(2) { round ->
                replayer.load("big.log") { big.inputStream().use { SessionLog.readForReplay(it) } }
                val deadline = System.currentTimeMillis() + 60_000
                while (replayer.state.value.status == ReplayUiState.Status.LOADING && System.currentTimeMillis() < deadline) Thread.sleep(20)
                System.gc()
                val s = replayer.state.value
                println("import ${round + 1}: ${s.status}, ${s.log?.entries?.size} entries, ${(runtime.totalMemory() - runtime.freeMemory()) shr 20} MiB kept, ${s.errorText}")
                assertEquals(s.errorText, ReplayUiState.Status.READY, s.status)
            }
            session.log.close()
        } finally {
            dir.deleteRecursively()
        }
    }
}
