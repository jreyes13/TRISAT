package com.example.myapplication.data.rf

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale

/** rtl_tcp connection settings. Gain is in tenths of a dB (rtl_tcp convention). */
data class RfMonitorSettings(
    val host: String = "127.0.0.1",
    val port: Int = 1234,
    val centerHz: Long = 1_575_420_000L,
    val sampleRate: Long = 2_048_000L,
    val gainTenthsDb: Int = 400,
    val biasTee: Boolean = false,
    val ppm: Int = 0
)

data class RfMonitorState(
    val settings: RfMonitorSettings = RfMonitorSettings(),
    val isConnected: Boolean = false,
    val statusText: String = "RTL-SDR not connected.",
    val tunerName: String = "",
    val level: RfLevel = RfLevel.OFF,
    val levelDetail: String = "",
    val powerDb: Double? = null,
    val riseDb: Double? = null,
    val narrowbandExcessDb: Double? = null,
    val clippingPercent: Double? = null,
    val spectrumDb: FloatArray = FloatArray(0),
    val samplesPerSecond: Double = 0.0
)

/**
 * RF interference monitor for the Galileo E1 / GPS L1 band with an RTL-SDR, through an rtl_tcp server.
 *
 * On Android the RTL-SDR is opened by the "SDR driver" app (rtl_tcp_andro), which serves rtl_tcp on
 * 127.0.0.1:1234; any `rtl_tcp -a 0.0.0.0` server on the LAN works too. TRISAT tunes it to 1575.42 MHz
 * with a fixed gain (AGC off, so power changes are visible) and reports, once per second, wideband power
 * rise, narrowband peaks and ADC clipping against a learned baseline. It does not decode Galileo and
 * never feeds the position or the OSNMA status: it is an independent RF watchdog.
 */
class RtlSdrInterferenceMonitor(private val onLog: (String) -> Unit = {}) {
    private val _state = MutableStateFlow(RfMonitorState())
    val state: StateFlow<RfMonitorState> = _state.asStateFlow()

    private val classifier = RfInterferenceClassifier()
    @Volatile private var worker: Thread? = null
    @Volatile private var socket: Socket? = null

    fun updateSettings(transform: (RfMonitorSettings) -> RfMonitorSettings) {
        _state.update { it.copy(settings = transform(it.settings)) }
    }

    @Synchronized
    fun connect() {
        disconnect(quiet = true)
        val settings = _state.value.settings
        classifier.reset()
        _state.update {
            it.copy(statusText = "Connecting to rtl_tcp at ${settings.host}:${settings.port}…", tunerName = "")
        }
        val thread = Thread({ run(settings) }, "trisat-rtl-tcp")
        worker = thread
        thread.isDaemon = true
        thread.start()
    }

    @Synchronized
    fun disconnect(quiet: Boolean = false) {
        val wasConnected = _state.value.isConnected
        worker?.interrupt()
        worker = null
        runCatching { socket?.close() }
        socket = null
        if (wasConnected && !quiet) onLog("[RF] RTL-SDR disconnected by the user")
        _state.update {
            it.copy(
                isConnected = false,
                level = RfLevel.OFF,
                statusText = if (quiet) it.statusText else "RTL-SDR not connected."
            )
        }
    }

    /** Forgets the baseline and learns it again (only while the band is known to be clean). */
    fun resetBaseline() {
        classifier.reset()
        _state.update {
            it.copy(
                riseDb = null, narrowbandExcessDb = null,
                level = if (it.isConnected) RfLevel.LEARNING else it.level
            )
        }
    }

    private fun run(settings: RfMonitorSettings) {
        val me = Thread.currentThread()
        val s = Socket()
        socket = s
        try {
            s.connect(InetSocketAddress(settings.host, settings.port), 5000)
            s.soTimeout = 5000
            s.receiveBufferSize = 512 * 1024
            if (worker !== me) return
            val input = s.getInputStream()
            sendConfiguration(s.getOutputStream(), settings)
            val header = readHeader(input)
            val tuner = header?.let { TUNERS[it] ?: "tuner type $it" }
            _state.update {
                it.copy(
                    isConnected = true,
                    level = RfLevel.LEARNING,
                    tunerName = tuner ?: "",
                    statusText = if (tuner != null) "Streaming 1575.42 MHz from the RTL-SDR ($tuner)."
                    else "Connected, but the server did not send an rtl_tcp header."
                )
            }
            onLog(
                String.format(
                    Locale.US, "[RF] RTL-SDR connected via rtl_tcp %s:%d, %.2f MHz, gain %.1f dB, AGC off",
                    settings.host, settings.port, settings.centerHz / 1e6, settings.gainTenthsDb / 10.0
                )
            )
            val analyzer = RfSpectrumAnalyzer()
            val buffer = ByteArray(256 * 1024)
            while (worker === me) {
                val n = input.read(buffer)
                if (n < 0) throw java.io.EOFException("rtl_tcp server closed the stream.")
                if (n == 0) continue
                analyzer.process(buffer, n)?.let { apply(it) }
            }
        } catch (e: Exception) {
            if (worker === me) {
                val wasConnected = _state.value.isConnected
                val text = when {
                    !wasConnected -> "rtl_tcp connection failed: ${e.message}. Is the SDR driver app (or rtl_tcp) running?"
                    e is java.io.EOFException -> e.message ?: "rtl_tcp stream ended."
                    else -> "rtl_tcp stream ended: ${e.message}"
                }
                _state.update { it.copy(isConnected = false, level = RfLevel.OFF, statusText = text) }
                if (wasConnected) onLog("[RF] RTL-SDR disconnected: $text")
            }
        } finally {
            runCatching { s.close() }
        }
    }

    private fun apply(m: RfMeasurement) {
        val c = classifier.classify(m)
        c.logLine?.let(onLog)
        _state.update {
            if (!it.isConnected) it else it.copy(
                level = c.level,
                levelDetail = c.detail,
                powerDb = m.powerDb,
                riseDb = c.riseDb,
                narrowbandExcessDb = c.narrowbandExcessDb,
                clippingPercent = m.clippingPercent,
                spectrumDb = m.spectrumDb,
                samplesPerSecond = m.samplesPerSecond
            )
        }
    }

    companion object {
        private val TUNERS = mapOf(1L to "E4000", 2L to "FC0012", 3L to "FC0013", 4L to "FC2580", 5L to "R820T/R820T2", 6L to "R828D")

        /** rtl_tcp command: 1-byte opcode + 4-byte big-endian parameter. */
        fun command(op: Int, value: Long): ByteArray = byteArrayOf(
            op.toByte(),
            (value shr 24 and 0xFF).toByte(), (value shr 16 and 0xFF).toByte(),
            (value shr 8 and 0xFF).toByte(), (value and 0xFF).toByte()
        )

        fun configuration(settings: RfMonitorSettings): ByteArray =
            command(0x02, settings.sampleRate) +           // sample rate
                command(0x01, settings.centerHz) +         // centre frequency
                command(0x05, settings.ppm.toLong() and 0xFFFFFFFFL) + // frequency correction (ppm)
                command(0x08, 0) +                         // RTL2832 digital AGC off
                command(0x03, 1) +                         // tuner gain mode: manual
                command(0x04, settings.gainTenthsDb.toLong()) + // tuner gain (tenths of dB)
                command(0x0E, if (settings.biasTee) 1 else 0)  // bias tee (active antenna power)

        /** Parses the 12-byte rtl_tcp header ("RTL0", tuner type, gain count); null if it is not one. */
        fun parseHeader(h: ByteArray): Long? {
            if (h.size < 12 || String(h, 0, 4, Charsets.US_ASCII) != "RTL0") return null
            return ((h[4].toLong() and 0xFF) shl 24) or ((h[5].toLong() and 0xFF) shl 16) or
                ((h[6].toLong() and 0xFF) shl 8) or (h[7].toLong() and 0xFF)
        }

        private fun sendConfiguration(out: OutputStream, settings: RfMonitorSettings) {
            out.write(configuration(settings))
            out.flush()
        }

        private fun readHeader(input: InputStream): Long? {
            val h = ByteArray(12)
            var got = 0
            while (got < 12) {
                val n = input.read(h, got, 12 - got)
                if (n < 0) throw java.io.EOFException("rtl_tcp server closed the stream.")
                got += n
            }
            return parseHeader(h)
        }
    }
}
