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

/** App callback time, separate from both the measurement epoch and the time of writing. */
data class ReceiptTiming(
    val input: Input,
    val wallMillis: Long,
    val elapsedNanos: Long,
    val gnssClockUncertaintyNanos: Double? = null
) {
    enum class Input { PHONE, USB, UDP }
}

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
    private val enabled: Boolean = true
) {

    val file = File(directory, local("yyyyMMdd_HHmmss").format(Date(startMillis)) + "_TRISAT.log")

    @Volatile
    var lastError: String? = null
        private set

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
            out = FileOutputStream(file, true).buffered()
            if (file.length() == 0L) out?.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())) // UTF-8 BOM, as on Windows
            val start = Date(startMillis)
            val zone = local("Z").format(start).let { it.take(3) + ":" + it.drop(3) }
            emit("# TRISAT Android session log · started ${local(LOCAL_TIME).format(start)} local ($zone) · timestamps below are UTC · $CLOCK_HEADER\n")
            out?.flush()
        }
        // At most two seconds are lost if the app is killed
        writer.scheduleWithFixedDelay({ guarded { out?.flush() } }, FLUSH_SECONDS, FLUSH_SECONDS, TimeUnit.SECONDS)
    }

    fun write(category: String, message: String, atMillis: Long = System.currentTimeMillis()) {
        execute { emit("${utc.format(Date(atMillis))} [$category] $message\n") }
    }

    /** Keep the measurement and its optional timing record adjacent even with concurrent writers. */
    internal fun writeMeasurement(category: String, message: String, atMillis: Long, receipt: ReceiptTiming?) {
        if (receipt == null) return write(category, message, atMillis)
        execute {
            val stamp = utc.format(Date(atMillis))
            val uncertainty = receipt.gnssClockUncertaintyNanos?.takeIf {
                category == "RAWX" && receipt.input == ReceiptTiming.Input.PHONE && it.isFinite() && it >= 0
            }
            emit("$stamp [$category] $message\n")
            emit("$stamp [TIMING] $category input=${receipt.input} callbackUnixMs=${receipt.wallMillis} " +
                "elapsedRealtimeNs=${receipt.elapsedNanos} gnssClockUncertaintyNs=${uncertainty ?: "unknown"}\n")
        }
    }

    fun close() {
        execute {
            emit("# session closed ${local(LOCAL_TIME).format(Date())} local\n")
            out?.close()
            out = null
        }
        writer.shutdown()
    }

    /** Saved sessions, newest first. */
    fun savedLogs(): List<File> =
        directory.listFiles { f -> f.name.endsWith("_TRISAT.log") }?.sortedByDescending { it.name }.orEmpty()

    /** Copies a saved log, first writing out everything logged so far. Blocking: call it from an IO thread. */
    fun copyTo(log: File, target: OutputStream) {
        if (!writer.isShutdown) writer.submit { out?.flush() }.get(5, TimeUnit.SECONDS)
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
            try {
                out?.close()
            } catch (_: IOException) {
            }
            out = null
        }
    }

    private fun emit(line: String) {
        out?.write(line.toByteArray(Charsets.UTF_8))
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
        internal const val CLOCK_HEADER = "source=android_wall utcUncertaintyMs=unknown"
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
