package com.example.myapplication

import com.example.myapplication.data.rf.RfInterferenceClassifier
import com.example.myapplication.data.rf.RfLevel
import com.example.myapplication.data.rf.RfMeasurement
import com.example.myapplication.data.rf.RfMonitorSettings
import com.example.myapplication.data.rf.RfSpectrumAnalyzer
import com.example.myapplication.data.rf.RtlSdrInterferenceMonitor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.util.Collections
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

class RtlSdrMonitorTest {

    /** Interleaved unsigned 8-bit I/Q: Gaussian-ish noise plus an optional complex tone (cycles per sample). */
    private fun iq(samples: Int, noise: Double, tone: Double = 0.0, toneFreq: Double = 0.1, seed: Int = 1): ByteArray {
        val rnd = Random(seed)
        val out = ByteArray(samples * 2)
        for (n in 0 until samples) {
            val nI = (rnd.nextDouble() + rnd.nextDouble() + rnd.nextDouble() - 1.5) * noise
            val nQ = (rnd.nextDouble() + rnd.nextDouble() + rnd.nextDouble() - 1.5) * noise
            val i = nI + tone * cos(2 * PI * toneFreq * n)
            val q = nQ + tone * sin(2 * PI * toneFreq * n)
            out[2 * n] = (127.5 + i * 127.5).roundToInt().coerceIn(0, 255).toByte()
            out[2 * n + 1] = (127.5 + q * 127.5).roundToInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    private fun measure(data: ByteArray, chunk: Int = data.size): RfMeasurement {
        var now = 0L
        val analyzer = RfSpectrumAnalyzer { now }
        var offset = 0
        while (offset < data.size) {
            val n = minOf(chunk, data.size - offset)
            analyzer.process(data.copyOfRange(offset, offset + n))
            offset += n
        }
        now = 1000L
        return analyzer.process(ByteArray(0)) ?: error("no measurement after one second")
    }

    @Test
    fun fftPutsAToneInItsBin() {
        val n = 64
        val re = DoubleArray(n) { cos(2 * PI * 5 * it / n) }
        val im = DoubleArray(n) { sin(2 * PI * 5 * it / n) }
        RfSpectrumAnalyzer.fft(re, im)
        val mags = DoubleArray(n) { re[it] * re[it] + im[it] * im[it] }
        assertEquals(5, mags.indices.maxByOrNull { mags[it] })
        assertEquals(n.toDouble(), kotlin.math.sqrt(mags[5]), 1e-9)
    }

    @Test
    fun narrowbandToneRaisesPeakToMedian() {
        // Fed in 16 kB reads like the socket stream, so about 50 spectra are averaged per second.
        val clean = measure(iq(400_000, noise = 0.2), chunk = 16_384)
        val jammed = measure(iq(400_000, noise = 0.2, tone = 0.3), chunk = 16_384)
        assertTrue("clean peak ${clean.peakToMedianDb}", clean.peakToMedianDb < 6.0)
        assertTrue("jammed peak ${jammed.peakToMedianDb}", jammed.peakToMedianDb - clean.peakToMedianDb > 12.0)
        assertTrue(jammed.powerDb > clean.powerDb)
        assertEquals(128, jammed.spectrumDb.size)
    }

    @Test
    fun oddChunksGiveTheSamePower() {
        val data = iq(100_000, noise = 0.3)
        val whole = measure(data)
        val odd = measure(data, chunk = 4097)
        assertEquals(whole.powerDb, odd.powerDb, 1e-9)
    }

    @Test
    fun clippingCountsSaturatedBytes() {
        val data = ByteArray(40_000) { if (it % 100 == 0) 0 else if (it % 100 == 1) 255.toByte() else 127 }
        assertEquals(2.0, measure(data).clippingPercent, 1e-9)
    }

    private fun m(power: Double, peak: Double = 3.0, clip: Double = 0.0) =
        RfMeasurement(power, peak, clip, FloatArray(0), 2.048e6)

    @Test
    fun classifierLearnsThenRatesAndLogsOnlyChanges() {
        val c = RfInterferenceClassifier(baselineSeconds = 5)
        repeat(4) { assertEquals(RfLevel.LEARNING, c.classify(m(-20.0)).level) }
        val learned = c.classify(m(-20.0))
        assertEquals(RfLevel.LEARNING, learned.level)
        assertTrue(learned.logLine!!.startsWith("[RF] Baseline learned"))
        assertEquals(-20.0, c.baselineDb!!, 1e-9)

        val clean = c.classify(m(-19.0))
        assertEquals(RfLevel.CLEAN, clean.level)
        assertNotNull(clean.logLine)
        assertNull(c.classify(m(-19.5)).logLine)

        assertEquals(RfLevel.ELEVATED, c.classify(m(-16.0)).level)
        val alert = c.classify(m(-13.0))
        assertEquals(RfLevel.INTERFERENCE, alert.level)
        assertTrue(alert.logLine!!.startsWith("[RF] Interference alert"))
        assertEquals(RfLevel.INTERFERENCE, c.classify(m(-20.0, peak = 15.5)).level)
        assertEquals(RfLevel.ELEVATED, c.classify(m(-20.0, clip = 0.6)).level)
    }

    @Test
    fun rtlTcpCommandsAndHeader() {
        val cfg = RtlSdrInterferenceMonitor.configuration(RfMonitorSettings(gainTenthsDb = 400, biasTee = true))
        assertEquals(35, cfg.size)
        assertArrayEquals(byteArrayOf(0x02, 0x00, 0x1F, 0x40, 0x00), cfg.copyOfRange(0, 5)) // 2 048 000
        assertArrayEquals(byteArrayOf(0x01, 0x5D, 0xE7.toByte(), 0x00, 0x60), cfg.copyOfRange(5, 10)) // 1 575 420 000
        assertArrayEquals(byteArrayOf(0x04, 0, 0, 0x01, 0x90.toByte()), cfg.copyOfRange(25, 30)) // 40.0 dB
        assertArrayEquals(byteArrayOf(0x0E, 0, 0, 0, 1), cfg.copyOfRange(30, 35))
        val header = "RTL0".toByteArray() + byteArrayOf(0, 0, 0, 5, 0, 0, 0, 29)
        assertEquals(5L, RtlSdrInterferenceMonitor.parseHeader(header))
        assertNull(RtlSdrInterferenceMonitor.parseHeader(ByteArray(12)))
    }

    /** End to end against a fake rtl_tcp server on localhost: header, configuration, streaming, log lines. */
    @Test
    fun connectsToAFakeRtlTcpServer() {
        val server = ServerSocket(0)
        val received = ByteArray(35)
        val serverThread = Thread {
            server.accept().use { client ->
                val out = client.getOutputStream()
                out.write("RTL0".toByteArray() + byteArrayOf(0, 0, 0, 5, 0, 0, 0, 29))
                out.flush()
                val input = client.getInputStream()
                var got = 0
                while (got < received.size) {
                    val n = input.read(received, got, received.size - got)
                    if (n < 0) break
                    got += n
                }
                val block = iq(65_536, noise = 0.2)
                val deadline = System.currentTimeMillis() + 2_600
                runCatching {
                    while (System.currentTimeMillis() < deadline) {
                        out.write(block)
                        Thread.sleep(20)
                    }
                }
            }
        }
        serverThread.start()
        val logs = Collections.synchronizedList(mutableListOf<String>())
        val monitor = RtlSdrInterferenceMonitor { logs += it }
        monitor.updateSettings { it.copy(host = "127.0.0.1", port = server.localPort) }
        monitor.connect()
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && monitor.state.value.spectrumDb.isEmpty()) Thread.sleep(50)
        val state = monitor.state.value
        monitor.disconnect()
        serverThread.join(5_000)
        server.close()

        assertTrue(state.isConnected)
        assertEquals("R820T/R820T2", state.tunerName)
        assertEquals(RfLevel.LEARNING, state.level)
        assertEquals(128, state.spectrumDb.size)
        assertArrayEquals(RtlSdrInterferenceMonitor.configuration(RfMonitorSettings(port = server.localPort)), received)
        assertTrue(logs.any { it.startsWith("[RF] RTL-SDR connected via rtl_tcp 127.0.0.1:") })
        assertTrue(logs.any { it == "[RF] RTL-SDR disconnected by the user" })
    }
}
