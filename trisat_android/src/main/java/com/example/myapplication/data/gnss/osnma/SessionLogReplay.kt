package com.example.myapplication.data.gnss.osnma

import com.example.myapplication.data.gnss.engine.GalileoINavBitParser
import com.example.myapplication.data.gnss.engine.ParsedGalileoINavPage
import com.example.myapplication.data.gnss.usb.NmeaGnssParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** One line of a TRISAT session log that a replay feeds back into a [LiveOsnmaSession]. */
sealed class ReplayEntry {
    abstract val atMillis: Long

    data class Inav(override val atMillis: Long, val page: ParsedGalileoINavPage, val hex: String) : ReplayEntry()

    /** The signed DSM-KROOT a warm start wrote in the log (`[OSNMA-DSM]`): verified again before use. */
    class DsmKroot(override val atMillis: Long, val dsm: ByteArray) : ReplayEntry()

    /** Pseudoranges: [external] is a u-blox UBX-RXM-RAWX frame, otherwise the phone's own measurements. */
    data class Rawx(override val atMillis: Long, val epoch: RawxEpoch, val external: Boolean) : ReplayEntry()

    /** NMEA from an external receiver: its GGA gives the reference position ("Δ receiver"). */
    data class Nmea(override val atMillis: Long, val sentence: String) : ReplayEntry()
}

/**
 * The forms a `[RAWX]` line takes across platforms (audit F28). Replayed: a whole UBX-RXM-RAWX frame (Windows, Android
 * USB, iPad/Mac), a bare RAWX payload in hex, and the phone's own `PHONE WN ...` text. Not replayable: an epoch summary
 * (`WN ... TOW ... · n measurements`, written by iPad/Mac when the frame was not kept), which has no pseudoranges.
 */
enum class RawxLineKind(val label: String) {
    FRAME("UBX frames"), PAYLOAD("RAWX payloads"), PHONE("phone epochs"), SUMMARY("summaries without ranges"), UNREADABLE("unreadable")
}

/** A session log read for replay: what can be fed back, in time order, and what was left out. */
data class ParsedSessionLog(
    val entries: List<ReplayEntry>,
    val header: String?,
    val galileoPages: Int,
    val rawxEpochs: Int,
    val nmeaLines: Int,
    /** `[INAV-SIMULATED]` pages: never replayed, so simulated data can never look authenticated. */
    val skippedSimulated: Int,
    /** `[INAV]` and `[RAWX]` lines that could not be read. */
    val unreadable: Int,
    /**
     * "session log · started" headers in the file. Logs written before audit F30 were opened in append mode, so two runs
     * started in the same second share one file: more than one header means the file mixes runs.
     */
    val sessionStarts: Int = 0,
    /**
     * Time of the last line with a valid UTC timestamp, of any category (`[SYS]`, `[OSNMA]`...). It can be later than
     * the last measurement: the replay's clock runs on to it, so the end state is the state when the log ended, not
     * when the last page arrived (audit F33).
     */
    val lastLineMillis: Long? = null,
    /** `[RAWX]` lines by form, replayed or not (audit F28). */
    val rawxKinds: Map<RawxLineKind, Int> = emptyMap(),
    /** Format version in the header (audit F28); 1 when the header has none. */
    val formatVersion: Int = 1,
    /** The latest `[CLOCK]` line (audit F18): what the recording device knew about its clock. */
    val clockText: String? = null,
    val clockJumps: Int = 0
) {
    /** Written by a later TRISAT: lines this version does not know are left out. */
    val isNewerFormat: Boolean get() = formatVersion > SessionLog.FORMAT

    /** A replay runs on the times in the log. It cannot show that they were right. */
    val clockNote: String
        get() = "The replay runs on the log's own clock, which it cannot check. " + when (clockText) {
            null -> "The log does not say how good that clock was."
            else -> "Recorded: " + clockText.substringBefore(" · monotonic") +
                if (clockJumps > 0) ". The clock was moved $clockJumps time(s) during the session." else "."
        }

    /** For the card: "412 UBX frames · 3 summaries without ranges (not replayable)". */
    val rawxKindsText: String
        get() = RawxLineKind.entries.mapNotNull { k ->
            rawxKinds[k]?.takeIf { it > 0 }?.let {
                "$it ${k.label}" + if (k == RawxLineKind.SUMMARY || k == RawxLineKind.UNREADABLE) " (not replayable)" else ""
            }
        }.joinToString(" · ")

    val mixesSessions: Boolean get() = sessionStarts > 1
    val startMillis: Long? get() = entries.firstOrNull()?.atMillis
    val lastMeasurementMillis: Long? get() = entries.lastOrNull()?.atMillis
    val endMillis: Long? get() = listOfNotNull(lastMeasurementMillis, lastLineMillis).maxOrNull()
    /** Log time after the last measurement in which nothing more was received. */
    val trailingSilenceMillis: Long get() = (endMillis ?: 0L) - (lastMeasurementMillis ?: endMillis ?: 0L)
    val durationMillis: Long get() = (endMillis ?: 0L) - (startMillis ?: 0L)
}

/**
 * Reads the session logs of every TRISAT platform (`UTC timestamp [CATEGORY] message`). Replayed: `[INAV]` Galileo E1
 * pages (Android 29-byte, 240-bit and u-blox SFRBX 32-byte layouts), `[RAWX]` epochs (the phone's `PHONE WN ...` text
 * or a u-blox RAWX frame in hex) and `[RX]` NMEA. Results (`[OSNMA]`, `[AUTH-PVT]`...) are not read: the replay
 * computes them again with the local public keys.
 */
object SessionLogParser {
    private val phoneMeasurement =
        Regex("""E(\d{1,2}) sig (\d+) (-?[\d.]+) m (-?[\d.]+) dB-Hz sigma (-?[\d.]+) m""")
    private val phoneHeader = Regex("""^PHONE WN (\d+) TOW (-?[\d.]+)""")
    private val formatInHeader = Regex(""" · format (\d+)""")
    private val rawxSummary = Regex("""^(SUMMARY )?WN \d+ TOW -?[\d.]+ · \d+ measurements""")

    fun parse(text: String): ParsedSessionLog {
        val withMillis = utcFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
        val withoutMillis = utcFormat("yyyy-MM-dd'T'HH:mm:ss'Z'")
        val entries = ArrayList<ReplayEntry>()
        var header: String? = null
        var pages = 0
        var epochs = 0
        var nmea = 0
        var simulated = 0
        var unreadable = 0
        var starts = 0
        var lastLine: Long? = null
        var format = 1
        var clockText: String? = null
        var clockJumps = 0
        val kinds = java.util.EnumMap<RawxLineKind, Int>(RawxLineKind::class.java)

        text.lineSequence().forEach { raw ->
            val line = raw.trimStart('\uFEFF').trimEnd('\r')
            if (line.startsWith("#")) {
                if (header == null) header = line.drop(1).trim()
                if (line.contains(" session log · started ")) starts++
                formatInHeader.find(line)?.let { format = maxOf(format, it.groupValues[1].toIntOrNull() ?: 1) }
                return@forEach
            }
            val space = line.indexOf(' ')
            if (space <= 0 || line.getOrNull(space + 1) != '[') return@forEach
            val close = line.indexOf(']', space + 2)
            if (close < 0) return@forEach
            val category = line.substring(space + 2, close)
            val message = line.substring(close + 1).trim()
            val stamp = line.substring(0, space)
            val at = (withMillis.parse(stamp, ParsePosition(0)) ?: withoutMillis.parse(stamp, ParsePosition(0)))?.time
                ?: return@forEach
            if (lastLine == null || at > lastLine!!) lastLine = at

            when (category) {
                "INAV" -> when (val entry = parseInav(at, message)) {
                    null -> unreadable++
                    else -> { entries += entry; pages++ }
                }
                "INAV-SIMULATED" -> simulated++
                "CLOCK" -> { clockText = message; if (" · JUMP " in message) clockJumps++ }
                "RAWX" -> {
                    val entry = parseRawx(at, message)
                    val kind = when {
                        entry == null && rawxSummary.containsMatchIn(message) -> RawxLineKind.SUMMARY
                        entry == null -> RawxLineKind.UNREADABLE
                        message.startsWith("PHONE") -> RawxLineKind.PHONE
                        message.startsWith("B562", ignoreCase = true) -> RawxLineKind.FRAME
                        else -> RawxLineKind.PAYLOAD
                    }
                    kinds[kind] = (kinds[kind] ?: 0) + 1
                    when {
                        entry != null -> { entries += entry; epochs++ }
                        kind == RawxLineKind.UNREADABLE -> unreadable++
                    }
                }
                "RX" -> if (message.startsWith("$")) { entries += ReplayEntry.Nmea(at, message); nmea++ }
                "OSNMA-DSM" -> message.removePrefix(LiveOsnmaSession.DSM_KROOT_PREFIX).substringBefore(' ')
                    .let(OsnmaHex::decode)?.let { entries += ReplayEntry.DsmKroot(at, it) } ?: unreadable++
            }
        }
        // Lines come from several threads: keep the log's own time order (stable sort)
        entries.sortBy { it.atMillis }
        return ParsedSessionLog(entries, header, pages, epochs, nmea, simulated, unreadable, starts, lastLine, kinds, format, clockText, clockJumps)
    }

    /** `E25 GAL_E1 WT1 CRC OK <hex>`; E5b pages carry no OSNMA and are left out. */
    internal fun parseInav(at: Long, message: String): ReplayEntry.Inav? {
        val f = message.split(' ').filter { it.isNotEmpty() }
        if (f.size < 6 || !f[0].startsWith("E") || f[1] != "GAL_E1") return null
        val svid = f[0].drop(1).toIntOrNull()?.takeIf { it in 1..36 } ?: return null
        val bytes = OsnmaHex.decode(f.last()) ?: return null
        val android = when (bytes.size) {
            32 -> GalileoINavBitParser.sfrbxWordsToAndroid228(bytes) ?: return null // u-blox SFRBX, iPad/Mac logs
            else -> bytes
        }
        val page = GalileoINavBitParser.parseAndroidNavMessage(svid, android) ?: return null
        return ReplayEntry.Inav(at, page, OsnmaHex.encode(android))
    }

    internal fun parseRawx(at: Long, message: String): ReplayEntry.Rawx? {
        phoneHeader.find(message)?.let { head ->
            val week = head.groupValues[1].toIntOrNull() ?: return null
            val tow = head.groupValues[2].toDoubleOrNull() ?: return null
            val measurements = phoneMeasurement.findAll(message).mapNotNull { m ->
                val (svid, sig, range, cno, sigma) = m.destructured
                RawxMeasurement(
                    gnssId = GalileoPvtSolver.GNSS_ID_GALILEO,
                    svId = svid.toIntOrNull() ?: return@mapNotNull null,
                    sigId = sig.toIntOrNull() ?: return@mapNotNull null,
                    pseudorangeM = range.toDoubleOrNull() ?: return@mapNotNull null,
                    cnoDbHz = cno.toDoubleOrNull() ?: return@mapNotNull null,
                    pseudorangeStdevM = sigma.toDoubleOrNull() ?: return@mapNotNull null,
                    pseudorangeValid = true
                )
            }.toList()
            return ReplayEntry.Rawx(at, RawxEpoch(tow, week, measurements, at), external = false)
        }
        val frame = OsnmaHex.decode(message) ?: return null
        // A bare RAWX payload (16-byte header, then 32 bytes per measurement): as some iPad/Mac relays wrote it
        if (frame.size >= 16 && (frame[0] != 0xB5.toByte() || frame[1] != 0x62.toByte()) &&
            frame.size == 16 + 32 * (frame[11].toInt() and 0xFF)
        ) {
            return UbxRawxParser.parsePayload(frame, at)?.let { ReplayEntry.Rawx(at, it, external = true) }
        }
        // A whole UBX frame: B5 62 02 15 <length LE> <payload> <checksum>
        if (frame.size < 8 || frame[0] != 0xB5.toByte() || frame[1] != 0x62.toByte() || frame[2] != 0x02.toByte() ||
            frame[3] != 0x15.toByte()
        ) return null
        val length = (frame[4].toInt() and 0xFF) or ((frame[5].toInt() and 0xFF) shl 8)
        if (frame.size < 6 + length) return null
        val epoch = UbxRawxParser.parsePayload(frame.copyOfRange(6, 6 + length), at) ?: return null
        return ReplayEntry.Rawx(at, epoch, external = true)
    }

    private fun utcFormat(pattern: String) =
        SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC"); isLenient = false }
}

data class ReplayUiState(
    val status: Status = Status.IDLE,
    val fileName: String? = null,
    val log: ParsedSessionLog? = null,
    val errorText: String? = null,
    /** Where playback starts, in milliseconds after the first line of the log. */
    val startOffsetMillis: Long = 0,
    val speed: Int = 16,
    /** Log time reached by the replay. */
    val logTimeMillis: Long? = null
) {
    enum class Status { IDLE, LOADING, READY, PLAYING, PAUSED, FINISHED }

    /** A replay is on screen (playing, paused or at its end) and replaces the live OSNMA state. */
    val isRunning: Boolean get() = status == Status.PLAYING || status == Status.PAUSED || status == Status.FINISHED

    val progress: Float
        get() {
            val l = log ?: return 0f
            val start = l.startMillis ?: return 0f
            val t = logTimeMillis ?: return 0f
            return if (l.durationMillis <= 0) 0f else ((t - start).toFloat() / l.durationMillis).coerceIn(0f, 1f)
        }

    companion object {
        val SPEEDS = listOf(1, 4, 16, 60)
    }
}

/**
 * Plays a session log back through its own [LiveOsnmaSession] ([LiveOsnmaSession.forReplay]) on the log's clock:
 * OSNMA verification, start lights and the authenticated position are computed again. The live session keeps running
 * untouched, nothing replayed is written to the session log, and the UI labels everything REPLAY.
 */
class SessionLogReplayer(private val live: LiveOsnmaSession, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(ReplayUiState())
    val state: StateFlow<ReplayUiState> = _state.asStateFlow()

    /** The replay's session while a replay is on screen; null otherwise. */
    private val _session = MutableStateFlow<LiveOsnmaSession?>(null)
    val session: StateFlow<LiveOsnmaSession?> = _session.asStateFlow()

    @Volatile
    private var logTime = 0L
    private var index = 0
    private var external: Boolean? = null
    private var nmea = NmeaGnssParser()
    private var reference: ReferencePosition? = null
    private var job: Job? = null

    fun load(fileName: String, read: () -> String) {
        if (_state.value.isRunning || _state.value.status == ReplayUiState.Status.LOADING) return
        // Audit F32: the previous log is released before the next one is read, so two are never held at once
        _state.value = ReplayUiState(status = ReplayUiState.Status.LOADING, speed = _state.value.speed)
        scope.launch(Dispatchers.Default) {
            val parsed = try {
                SessionLogParser.parse(read())
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    status = if (_state.value.log == null) ReplayUiState.Status.IDLE else ReplayUiState.Status.READY,
                    errorText = "Could not read $fileName: ${e.message}"
                )
                return@launch
            } catch (_: OutOfMemoryError) {
                // Phones with a small heap: the partly read log is already released, the live session goes on (audit F32)
                _state.value = ReplayUiState(
                    errorText = "$fileName is too large for this phone's memory. Open it in the web Log Analyzer instead.",
                    speed = _state.value.speed
                )
                return@launch
            }
            _state.value = if (parsed.galileoPages == 0 && parsed.rawxEpochs == 0) {
                ReplayUiState(
                    status = ReplayUiState.Status.IDLE,
                    errorText = "$fileName has no Galileo pages or pseudoranges to replay" +
                        if (parsed.skippedSimulated > 0) " (${parsed.skippedSimulated} simulated pages are never replayed)." else "."
                )
            } else {
                ReplayUiState(status = ReplayUiState.Status.READY, fileName = fileName, log = parsed, speed = _state.value.speed)
            }
        }
    }

    fun setSpeed(speed: Int) {
        _state.value = _state.value.copy(speed = speed)
    }

    fun setStartOffset(offsetMillis: Long) {
        if (_state.value.status != ReplayUiState.Status.READY) return
        val max = _state.value.log?.durationMillis ?: 0L
        _state.value = _state.value.copy(startOffsetMillis = offsetMillis.coerceIn(0L, max))
    }

    /** Starts the replay, or resumes it after a pause. */
    fun play() {
        val s = _state.value
        when (s.status) {
            ReplayUiState.Status.PAUSED -> {
                _state.value = s.copy(status = ReplayUiState.Status.PLAYING)
                startLoop()
            }
            ReplayUiState.Status.READY -> if (begin()) startLoop()
            else -> Unit
        }
    }

    /** Creates the replay's session at the chosen start; the loop is started by [play]. */
    internal fun begin(): Boolean {
        val s = _state.value
        if (s.status != ReplayUiState.Status.READY) return false
        val log = s.log ?: return false
        val start = (log.startMillis ?: return false) + s.startOffsetMillis
        logTime = start
        index = log.entries.indexOfFirst { it.atMillis >= start }.let { if (it < 0) log.entries.size else it }
        external = null
        nmea = NmeaGnssParser()
        reference = null
        _session.value = live.forReplay { logTime }.also { session ->
            // A warm start written before the chosen start still applies
            log.entries.take(index).lastOrNull { it is ReplayEntry.DsmKroot }
                ?.let { session.restoreLoggedDsmKroot((it as ReplayEntry.DsmKroot).dsm) }
        }
        _state.value = s.copy(status = ReplayUiState.Status.PLAYING, logTimeMillis = start)
        return true
    }

    /** For tests: a log already parsed, ready to play. */
    internal fun loadParsed(fileName: String, log: ParsedSessionLog) {
        if (_state.value.isRunning) return
        _state.value = ReplayUiState(status = ReplayUiState.Status.READY, fileName = fileName, log = log, speed = _state.value.speed)
    }

    fun pause() {
        if (_state.value.status != ReplayUiState.Status.PLAYING) return
        job?.cancel()
        _state.value = _state.value.copy(status = ReplayUiState.Status.PAUSED)
    }

    /** Ends the replay: the screens show the live session again. The loaded log stays ready to play. */
    fun stop() {
        job?.cancel()
        job = null
        _session.value?.log?.close()
        _session.value = null
        val s = _state.value
        _state.value = s.copy(
            status = if (s.log != null) ReplayUiState.Status.READY else ReplayUiState.Status.IDLE, logTimeMillis = null
        )
    }

    private fun startLoop() {
        job?.cancel()
        job = scope.launch(Dispatchers.Default) {
            var last = System.nanoTime()
            while (isActive) {
                delay(TICK_MS)
                val now = System.nanoTime()
                val elapsedMs = (now - last) / 1_000_000L
                last = now
                if (!advance(elapsedMs * _state.value.speed)) break
            }
        }
    }

    /**
     * Moves the log clock by [logMillis] and feeds every line up to it. False when the log has ended: at its last dated
     * line, not at its last measurement, so a silence at the end ages the state as it did live (audit F33).
     */
    internal fun advance(logMillis: Long): Boolean {
        val session = _session.value ?: return false
        val log = _state.value.log ?: return false
        val entries = log.entries
        val end = log.endMillis ?: logTime
        val target = minOf(logTime + logMillis, maxOf(end, logTime))
        while (index < entries.size && entries[index].atMillis <= target) {
            val entry = entries[index++]
            logTime = maxOf(logTime, entry.atMillis)
            feed(session, entry)
        }
        logTime = maxOf(logTime, target)
        val finished = index >= entries.size && logTime >= end
        session.tick(logTime)
        _state.value = _state.value.copy(
            logTimeMillis = logTime,
            status = if (finished) ReplayUiState.Status.FINISHED else _state.value.status
        )
        return !finished
    }

    private fun feed(session: LiveOsnmaSession, entry: ReplayEntry) {
        when (entry) {
            is ReplayEntry.Inav -> {
                if (external == null) selectReceiver(session, initialReceiverIsExternal())
                session.onInavPage(entry.page, entry.hex, entry.atMillis)
            }
            is ReplayEntry.Rawx -> {
                // A change of receiver in the log drops the signal, as it did live
                if (external != entry.external) selectReceiver(session, entry.external)
                session.onRawxEpoch(entry.epoch, if (entry.external) reference else null, "")
            }
            is ReplayEntry.DsmKroot -> session.restoreLoggedDsmKroot(entry.dsm)
            is ReplayEntry.Nmea -> if (nmea.parse(entry.sentence, entry.atMillis)) {
                reference = nmea.lastFix?.takeIf { it.quality > 0 }?.let {
                    ReferencePosition(it.latitude, it.longitude, it.altitudeMeters + (it.geoidSeparationMeters ?: 0.0))
                }
            }
        }
    }

    private fun selectReceiver(session: LiveOsnmaSession, isExternal: Boolean) {
        external = isExternal
        session.onReceiverChanged(
            if (isExternal) PvtProfile.EXTERNAL_RECEIVER else PvtProfile.PHONE,
            "replay, ${if (isExternal) "external receiver" else "phone"}"
        )
    }

    /** Before the first pseudorange: the receiver the log's first RAWX line comes from. */
    private fun initialReceiverIsExternal(): Boolean {
        val entries = _state.value.log?.entries ?: return false
        for (i in index until entries.size) {
            val e = entries[i]
            if (e is ReplayEntry.Rawx) return e.external
        }
        return entries.any { it is ReplayEntry.Nmea }
    }

    private companion object {
        const val TICK_MS = 100L
    }
}
