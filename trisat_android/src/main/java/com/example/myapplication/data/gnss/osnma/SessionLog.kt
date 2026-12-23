package com.example.myapplication.data.gnss.osnma

import com.example.myapplication.data.gnss.engine.ParsedGalileoINavPage
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Per-session text log in the format shared by every TRISAT platform (`SessionLogWriter.swift`,
 * `Trisat.Core/Services/SessionLogWriter.cs`), read by the web Log Analyzer.
 *
 * One file per run, `YYYYMMDD_HHMMSS_TRISAT.log` after the local start time, created exclusively (a second run
 * in the same second gets `YYYYMMDD_HHMMSS_2_TRISAT.log`), with a session id in its header. Each line is
 * `UTC timestamp [CATEGORY] message`. Writing never throws: on an error the log disables itself.
 */
class SessionLog(
    private val directory: File,
    startMillis: Long = System.currentTimeMillis(),
    private val enabled: Boolean = true,
    /** Lines waiting for the writer thread; past this, new lines are dropped and counted (audit F32). */
    private val maxPendingLines: Int = MAX_PENDING_LINES,
    /** A file that reaches this size is closed and the session continues in the next part (audit F32). */
    private val maxFileBytes: Long = MAX_FILE_BYTES
) {

    private val baseName = local("yyyyMMdd_HHmmss").format(Date(startMillis))

    /** Becomes `…_2_TRISAT.log`, `…_3_…` if a session started in the same second already has the name (audit F30). */
    @Volatile
    var file: File = File(directory, "${baseName}_TRISAT.log")
        private set

    /** Written in the header, so a file always says which run it belongs to. */
    val sessionId: String = java.util.UUID.randomUUID().toString().take(8)

    @Volatile
    var lastError: String? = null
        private set

    /** When data last reached the file (audit F31: the screen shows it, so a stopped log is visible). */
    @Volatile
    var lastSavedMillis: Long? = null
        private set

    @Volatile
    var stoppedAtMillis: Long? = null
        private set

    val isRecording: Boolean get() = enabled && lastError == null && !writer.isShutdown

    private val writer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "trisat-session-log").apply { isDaemon = true } }
    private var out: OutputStream? = null // only touched on the writer thread
    private var fileBytes = 0L // only touched on the writer thread
    private var part = 1 // only touched on the writer thread
    private val pendingLines = AtomicInteger()
    private val droppedLines = AtomicLong()
    private var droppedReported = 0L // only touched on the writer thread

    /** Lines dropped because the writer could not keep up (each drop is also written to the log as `[LOG-DROPPED]`). */
    val droppedLineCount: Long get() = droppedLines.get()
    private val utc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    init {
        if (enabled) initialise(startMillis)
    }

    private fun initialise(startMillis: Long) {
        // The name is reserved before the constructor returns, so `file` never changes under a caller.
        try {
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("cannot create ${directory.path}")
            file = createExclusively()
        } catch (e: IOException) {
            lastError = e.message ?: "cannot create the log file"
            stoppedAtMillis = System.currentTimeMillis()
        }
        execute {
            deleteOldLogs()
            out = FileOutputStream(file, false).buffered()
            out?.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())) // UTF-8 BOM, as on Windows
            val start = Date(startMillis)
            val zone = local("Z").format(start).let { it.take(3) + ":" + it.drop(3) }
            emit("# TRISAT Android session log · started ${local(LOCAL_TIME).format(start)} local ($zone) · timestamps below are UTC · session $sessionId · format $FORMAT\n")
            flushNow()
        }
        // At most two seconds are lost if the app is killed
        writer.scheduleWithFixedDelay({ guarded { flushNow() } }, FLUSH_SECONDS, FLUSH_SECONDS, TimeUnit.SECONDS)
    }

    fun write(category: String, message: String, atMillis: Long = System.currentTimeMillis()) {
        if (!enabled || writer.isShutdown || lastError != null) return
        // Audit F32: a bounded queue, so a writer that falls behind cannot hold an unbounded backlog in memory
        if (pendingLines.incrementAndGet() > maxPendingLines) {
            pendingLines.decrementAndGet()
            droppedLines.incrementAndGet()
            return
        }
        writer.execute {
            pendingLines.decrementAndGet()
            guarded {
                reportDrops(atMillis)
                emit("${utc.format(Date(atMillis))} [$category] $message\n")
                if (fileBytes >= maxFileBytes) nextPart()
            }
        }
    }

    /** Writes how many lines were dropped since the last report, so a gap in the log is never silent. */
    private fun reportDrops(atMillis: Long) {
        val dropped = droppedLines.get()
        if (dropped == droppedReported) return
        emit("${utc.format(Date(atMillis))} [LOG-DROPPED] ${dropped - droppedReported} lines dropped: the log writer fell behind\n")
        droppedReported = dropped
    }

    /** Closes a full file and goes on in `…_2_TRISAT.log`, same session id, so no single file outgrows a replay. */
    private fun nextPart() {
        part++
        emit("# continued in the next file (part $part)\n")
        out?.flush()
        out?.close()
        file = createExclusively()
        out = FileOutputStream(file, false).buffered()
        fileBytes = 0
        out?.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
        val now = Date()
        val zone = local("Z").format(now).let { it.take(3) + ":" + it.drop(3) }
        emit("# TRISAT Android session log · started ${local(LOCAL_TIME).format(now)} local ($zone) · timestamps below are UTC · session $sessionId · format $FORMAT (part $part)\n")
        flushNow()
    }

    /** Test hook: holds the writer thread until [release] counts down. */
    internal fun holdWriterForTest(release: java.util.concurrent.CountDownLatch) {
        writer.execute { release.await(10, TimeUnit.SECONDS) }
    }

    fun close() {
        execute {
            emit("# session closed ${local(LOCAL_TIME).format(Date())} local\n")
            flushNow()
            out?.close()
            out = null
        }
        writer.shutdown()
    }

    /**
     * After a write error: clears it and continues in a new file (`…_2_TRISAT.log` if needed), whose header says it
     * continues an interrupted session. Returns false if the log is closed or disabled.
     */
    fun startNewFile(): Boolean {
        if (!enabled || writer.isShutdown) return false
        // Cleared here and not on the writer thread: a line written right after this call must reach the new file
        lastError = null
        stoppedAtMillis = null
        writer.execute {
            try {
                out?.close()
            } catch (_: IOException) {
            }
            out = null
            guarded {
                if (!directory.isDirectory && !directory.mkdirs()) throw IOException("cannot create ${directory.path}")
                file = createExclusively()
                out = FileOutputStream(file, false).buffered()
                fileBytes = 0
                out?.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                val now = Date()
                val zone = local("Z").format(now).let { it.take(3) + ":" + it.drop(3) }
                emit("# TRISAT Android session log · started ${local(LOCAL_TIME).format(now)} local ($zone) · timestamps below are UTC · session $sessionId · format $FORMAT (new file after a write error)\n")
                flushNow()
            }
        }
        return true
    }

    /** One line for the screen: where the log goes and when data last reached it, or why it stopped. */
    fun statusText(): String {
        val saved = lastSavedMillis?.let { "last saved ${local("HH:mm:ss").format(Date(it))}" } ?: "nothing saved yet"
        val error = lastError
        val drops = droppedLines.get().let { if (it > 0) " · $it lines dropped (writer behind)" else "" }
        return when {
            !enabled -> "Not recording (replay)"
            error != null -> "STOPPED${stoppedAtMillis?.let { " at ${local("HH:mm:ss").format(Date(it))}" } ?: ""}: $error · $saved · ${file.name} is incomplete"
            writer.isShutdown -> "Closed · ${file.name} · $saved"
            else -> "Recording to ${file.name} · $saved$drops"
        }
    }

    private fun createExclusively(): File {
        for (n in 1..99) {
            val candidate = File(directory, if (n == 1) "${baseName}_TRISAT.log" else "${baseName}_${n}_TRISAT.log")
            if (candidate.createNewFile()) return candidate
        }
        throw IOException("no free log file name for $baseName")
    }

    private fun flushNow() {
        val o = out ?: return
        o.flush()
        lastSavedMillis = System.currentTimeMillis()
    }

    /** Saved sessions, newest first. */
    fun savedLogs(): List<File> =
        directory.listFiles { f -> f.name.endsWith("_TRISAT.log") }
            ?.sortedWith(compareByDescending<File> { it.name.take(15) }.thenByDescending { sequenceOf(it) })
            .orEmpty()

    /** Copies a saved log, first writing out everything logged so far. Blocking: call it from an IO thread. */
    fun copyTo(log: File, target: OutputStream) {
        if (!writer.isShutdown) writer.submit { guarded { flushNow() } }.get(5, TimeUnit.SECONDS)
        log.inputStream().use { it.copyTo(target) }
    }

    private fun execute(action: () -> Unit) {
        if (!enabled || writer.isShutdown || lastError != null) return
        writer.execute { guarded(action) }
    }

    private fun guarded(action: () -> Unit) {
        if (lastError != null) return
        try {
            action()
        } catch (e: IOException) {
            lastError = e.message ?: "write error"
            stoppedAtMillis = System.currentTimeMillis()
            try {
                out?.close()
            } catch (_: IOException) {
            }
            out = null
        }
    }

    private fun emit(line: String) {
        val bytes = line.toByteArray(Charsets.UTF_8)
        out?.write(bytes)
        fileBytes += bytes.size
    }

    /** The logs are in the app's private storage, so old sessions must not pile up unseen. */
    private fun deleteOldLogs() {
        var total = 0L
        savedLogs().forEach { f ->
            total += f.length()
            if (total > MAX_TOTAL_BYTES) f.delete()
        }
    }

    companion object {
        /**
         * Version of the line formats, in the header (audit F28). 2: `[RAWX]` is a UBX frame or a RAWX payload in hex,
         * `PHONE WN ...` text, or `SUMMARY WN ...` without ranges; `[CLOCK]` lines. Files without it are version 1.
         */
        const val FORMAT = 2

        private const val FLUSH_SECONDS = 2L
        private const val MAX_TOTAL_BYTES = 200L * 1024 * 1024
        /** About 10 hours of a ZED-F9P session with RAWX; also the largest file a replay reads (audit F32). */
        const val MAX_FILE_BYTES = 64L * 1024 * 1024
        private const val MAX_PENDING_LINES = 20_000

        /**
         * Reads a log for a replay, refusing one larger than [maxBytes] before it fills the memory (audit F32).
         * A file cut by the session-size limit is in parts: each part replays on its own.
         */
        fun tooLargeForReplay(maxBytes: Long = MAX_FILE_BYTES) = IOException(
            "the file is larger than ${maxBytes / (1024 * 1024)} MiB, the most a replay reads on the phone; " +
                "open it in the web Log Analyzer instead"
        )

        fun readForReplay(input: java.io.InputStream, maxBytes: Long = MAX_FILE_BYTES): String {
            val buffer = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                if (buffer.size() + n > maxBytes) throw tooLargeForReplay(maxBytes)
                buffer.write(chunk, 0, n)
            }
            return buffer.toString(Charsets.UTF_8.name())
        }
        private const val LOCAL_TIME = "yyyy-MM-dd HH:mm:ss"

        /** Writes nothing and creates no file: used by a session log replay, whose data must not look live. */
        fun disabled() = SessionLog(File("replay-not-logged"), enabled = false)

        /** 1 for `YYYYMMDD_HHMMSS_TRISAT.log`, n for `YYYYMMDD_HHMMSS_n_TRISAT.log` (a run started in the same second). */
        private fun sequenceOf(f: File): Int = f.name.drop(16).substringBefore("_TRISAT.log").toIntOrNull() ?: 1

        private fun local(format: String) = SimpleDateFormat(format, Locale.US)

        fun phoneClockLine(driftNsPerS: Double?, uncertaintyNsPerS: Double?, discontinuities: Int, jumpNsPerS: Double? = null): String =
            (if (driftNsPerS == null) "drift not reported" else String.format(Locale.US, "drift %+.1f ns/s", driftNsPerS)) +
                (if (uncertaintyNsPerS == null) " · uncertainty unknown" else String.format(Locale.US, " · uncertainty %.1f ns/s", uncertaintyNsPerS)) +
                " · discontinuities $discontinuities" +
                (if (jumpNsPerS == null) "" else String.format(Locale.US, " · DRIFT JUMP %+.1f ns/s", jumpNsPerS))

        fun phoneSpeedLine(speedMps: Float, speedAccuracyMps: Float?, accuracyM: Float): String =
            String.format(Locale.US, "speed %.2f m/s", speedMps) +
                (if (speedAccuracyMps == null) " · uncertainty unknown" else String.format(Locale.US, " · uncertainty %.2f m/s", speedAccuracyMps)) +
                String.format(Locale.US, " · position accuracy %.1f m", accuracyM)

        fun inavLine(page: ParsedGalileoINavPage, payloadHex: String): String = String.format(
            Locale.US, "E%02d GAL_E1 WT%d %s %s", page.svid, page.wordType, if (page.crcValid) "CRC OK" else "CRC FAIL", payloadHex
        )

        /**
         * C/N0 floor applied to this fix and the used satellites below the strong-signal floor, so the server can
         * classify the fix from what was used, not from the option selected (audit F11). Same text on iOS and Windows.
         */
        fun cnoText(fix: AuthenticatedPositionFix): String =
            (if (fix.minCnoDbHz > 0) " · min C/N0 ${fix.minCnoDbHz} dB-Hz" else "") +
                if (fix.weakSvids.isEmpty()) "" else " · weak signals used: " + GalileoPvtSolver.formatSvids(fix.weakSvids)

        fun fixLine(fix: AuthenticatedPositionFix): String {
            val excluded = (if (fix.excludedSvids.isEmpty()) "" else
                " · excluded (weak/inconsistent): " + GalileoPvtSolver.formatSvids(fix.excludedSvids)) +
                (if (fix.faultExcludedSvids.isEmpty()) "" else
                    " · removed by the residual test: " + GalileoPvtSolver.formatSvids(fix.faultExcludedSvids))
            val offset = if (fix.horizontalOffsetToReceiverM == null || fix.verticalOffsetToReceiverM == null) "" else String.format(
                Locale.US, " · vs receiver: %.1f m horizontal, %+.1f m vertical",
                fix.horizontalOffsetToReceiverM, fix.verticalOffsetToReceiverM
            )
            return String.format(
                Locale.US,
                "FIX %.7f,%.7f,%.2f · %s · %d SVs %s%s · %s · PDOP %s HDOP %.2f VDOP %.2f · RMS %.2f m · %s%s",
                fix.latitudeDeg, fix.longitudeDeg, fix.heightM, fix.gst.formatted, fix.usedSvids.size,
                GalileoPvtSolver.formatSvids(fix.usedSvids), excluded, fix.mode.label, PositionTrust.logPdop(fix.pdop), fix.hdop, fix.vdop,
                fix.residualRmsM, fix.consistency.label, offset
            ) + (fix.alternativeSeparationM?.let { String.format(Locale.US, " · alternative fit %.1f m away", it) } ?: "") +
                cnoText(fix) + if (fix.approximate) " · approximate (weak signals)" else ""
        }
    }
}
