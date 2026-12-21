package com.example.myapplication.data.gnss.osnma

import com.example.myapplication.data.gnss.engine.ParsedGalileoINavPage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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

/**
 * Per-session text log in the format shared by every TRISAT platform (`SessionLogWriter.swift`,
 * `Trisat.Core/Services/SessionLogWriter.cs`), read by the web Log Analyzer.
 *
 * One file per run, `YYYYMMDD_HHMMSS_TRISAT.log` after the local start time. Each line is
 * `UTC timestamp [CATEGORY] message`. Writing never throws: on an error the log disables itself.
 */
class SessionLog(
    private val directory: File,
    startMillis: Long = System.currentTimeMillis(),
    private val enabled: Boolean = true,
    private val openOutput: (File) -> OutputStream = { FileOutputStream(it, true).buffered() }
) {

    val file = File(directory, local("yyyyMMdd_HHmmss").format(Date(startMillis)) + "_TRISAT.log")

    data class Recording(val file: File, val lastFlushMillis: Long? = null, val error: String? = null)
    enum class CopyStatus { SNAPSHOT, CLOSED, INCOMPLETE }

    private val _recording = MutableStateFlow(Recording(file))
    val recording = _recording.asStateFlow()
    val lastError: String? get() = recording.value.error
    private var pendingData = false

    private val writer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "trisat-session-log").apply { isDaemon = true } }
    private var out: OutputStream? = null // only touched on the writer thread
    private val utc = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    init {
        if (enabled) initialise(startMillis)
    }

    private fun initialise(startMillis: Long) {
        execute {
            directory.mkdirs()
            deleteOldLogs()
            out = openOutput(file)
            if (file.length() == 0L) out?.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())) // UTF-8 BOM, as on Windows
            val start = Date(startMillis)
            val zone = local("Z").format(start).let { it.take(3) + ":" + it.drop(3) }
            emit("# TRISAT Android session log · started ${local(LOCAL_TIME).format(start)} local ($zone) · timestamps below are UTC\n")
            out?.flush()
        }
        // At most two seconds are lost if the app is killed
        writer.scheduleWithFixedDelay({ guarded { flushData() } }, FLUSH_SECONDS, FLUSH_SECONDS, TimeUnit.SECONDS)
    }

    fun write(category: String, message: String, atMillis: Long = System.currentTimeMillis()) {
        execute { emit("${utc.format(Date(atMillis))} [$category] $message\n") }
    }

    fun close() {
        execute {
            emit("# session closed ${local(LOCAL_TIME).format(Date())} local\n")
            flushData()
            out?.close()
            out = null
        }
        writer.shutdown()
    }

    /** Saved sessions, newest first. */
    fun savedLogs(): List<File> =
        directory.listFiles { f -> f.name.endsWith("_TRISAT.log") }?.sortedByDescending { it.name }.orEmpty()

    /** Freeze the byte count on the writer thread. Never block recording on the export destination. */
    fun copyTo(log: File, target: OutputStream): CopyStatus {
        val active = log == file && !writer.isShutdown
        val size = if (active) {
            writer.submit<Long> {
                guarded { flushData() }
                log.length()
            }.get(5, TimeUnit.SECONDS)
        } else {
            if (log == file && !writer.awaitTermination(5, TimeUnit.SECONDS)) throw IOException("Log is still closing")
            log.length()
        }
        if (size == 0L) throw IOException("No recorded data to copy")
        log.inputStream().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            var remaining = size
            while (remaining > 0) {
                val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                if (count < 0) throw IOException("Session log was truncated during export")
                target.write(buffer, 0, count)
                remaining -= count
            }
            if (log == file && lastError != null) return CopyStatus.INCOMPLETE
            if (active) return CopyStatus.SNAPSHOT

            // An interrupted session can outlive the writer that knew why it stopped.
            input.channel.position((size - 64).coerceAtLeast(0))
            val tail = input.bufferedReader().readText()
            return if (tail.endsWith("\n") && tail.trimEnd().substringAfterLast('\n').startsWith("# session closed ")) {
                CopyStatus.CLOSED
            } else CopyStatus.INCOMPLETE
        }
    }

    private fun flushData() {
        if (!pendingData) return
        out?.flush() ?: return
        pendingData = false
        _recording.value = recording.value.copy(lastFlushMillis = System.currentTimeMillis())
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
            _recording.value = recording.value.copy(error = e.message?.takeIf { it.isNotBlank() } ?: "Write failed")
            try {
                out?.close()
            } catch (_: IOException) {
            }
            out = null
        }
    }

    private fun emit(line: String) {
        out?.write(line.toByteArray(Charsets.UTF_8))
        if (!line.startsWith("#")) pendingData = true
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
        private const val FLUSH_SECONDS = 2L
        private const val MAX_TOTAL_BYTES = 200L * 1024 * 1024
        private const val LOCAL_TIME = "yyyy-MM-dd HH:mm:ss"

        /** Writes nothing and creates no file: used by a session log replay, whose data must not look live. */
        fun disabled() = SessionLog(File("replay-not-logged"), enabled = false)

        private fun local(format: String) = SimpleDateFormat(format, Locale.US)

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
