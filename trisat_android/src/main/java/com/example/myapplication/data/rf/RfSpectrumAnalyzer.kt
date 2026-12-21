package com.example.myapplication.data.rf

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** One second of RTL-SDR statistics (uncalibrated, relative dB). */
data class RfMeasurement(
    val powerDb: Double,
    val peakToMedianDb: Double,
    val clippingPercent: Double,
    /** Averaged power spectrum, DC-centred, 128 display points (dB). */
    val spectrumDb: FloatArray,
    val samplesPerSecond: Double
)

/**
 * Turns the rtl_tcp byte stream (interleaved unsigned 8-bit I/Q, offset 127.5) into one [RfMeasurement]
 * per second: mean power, spectral peak-to-median ratio (inner 80 % of the band, without the RTL-SDR DC
 * spike) and the share of clipped ADC samples. Same method as `RtlSdrInterferenceMonitor.swift` on iPad.
 * Not thread-safe: feed it from one thread.
 */
class RfSpectrumAnalyzer(private val clock: () -> Long = System::currentTimeMillis) {
    private var windowStart = clock()
    private var sumPower = 0.0
    private var sampleCount = 0L
    private var clippedBytes = 0L
    private var byteCount = 0L
    private val spectrumAccumulator = DoubleArray(FFT_SIZE)
    private var spectrumCount = 0
    private var pendingByte: Int = -1

    private val window = DoubleArray(FFT_SIZE) { 0.5 - 0.5 * cos(2 * PI * it / FFT_SIZE) }
    private val re = DoubleArray(FFT_SIZE)
    private val im = DoubleArray(FFT_SIZE)
    // Scratch buffer of normalised samples (I0, Q0, I1, Q1, ...)
    private var floats = DoubleArray(0)

    /** Consumes raw sample bytes; returns a measurement each time a one-second window closes. */
    fun process(raw: ByteArray, length: Int = raw.size): RfMeasurement? {
        byteCount += length
        val total = length + if (pendingByte >= 0) 1 else 0
        val even = total - total % 2
        if (floats.size < even) floats = DoubleArray(even)
        var idx = 0
        if (pendingByte >= 0 && even > 0) {
            floats[idx++] = (pendingByte - 127.5) / 127.5
        }
        var i = 0
        while (i < length) {
            val b = raw[i].toInt() and 0xFF
            if (b == 0 || b == 255) clippedBytes++
            if (idx < even) floats[idx++] = (b - 127.5) / 127.5 else pendingByte = b
            i++
        }
        if (total % 2 == 0) pendingByte = -1
        val n = even / 2
        if (n > 0) {
            var power = 0.0
            for (k in 0 until even) power += floats[k] * floats[k]
            sumPower += power
            sampleCount += n
            // A few FFTs per chunk are enough for a stable one-second average.
            var offset = 0
            var done = 0
            while (offset + 2 * FFT_SIZE <= even && done < 4) {
                accumulateSpectrum(offset)
                offset += 2 * FFT_SIZE * 8
                done++
            }
        }
        return if (clock() - windowStart >= 1000) emit() else null
    }

    private fun accumulateSpectrum(start: Int) {
        for (k in 0 until FFT_SIZE) {
            re[k] = floats[start + 2 * k] * window[k]
            im[k] = floats[start + 2 * k + 1] * window[k]
        }
        fft(re, im)
        for (k in 0 until FFT_SIZE) spectrumAccumulator[k] += re[k] * re[k] + im[k] * im[k]
        spectrumCount++
    }

    private fun emit(): RfMeasurement? {
        val now = clock()
        val elapsed = max(now - windowStart, 1L) / 1000.0
        try {
            if (sampleCount == 0L || spectrumCount == 0) return null
            val power = 10 * log10(max(sumPower / sampleCount, 1e-12))
            // FFT-shift so the centre frequency is in the middle.
            val shifted = DoubleArray(FFT_SIZE)
            for (k in 0 until FFT_SIZE) {
                shifted[(k + FFT_SIZE / 2) % FFT_SIZE] = max(spectrumAccumulator[k] / spectrumCount, 1e-12)
            }
            val lo = FFT_SIZE / 10
            val hi = FFT_SIZE - FFT_SIZE / 10
            val dc = FFT_SIZE / 2
            val inner = (lo until hi).filter { abs(it - dc) > 3 }.map { shifted[it] }.sorted()
            val median = if (inner.isEmpty()) 1.0 else inner[inner.size / 2]
            val peak = inner.lastOrNull() ?: median
            val display = FloatArray(FFT_SIZE / 8) { g ->
                var m = Double.NEGATIVE_INFINITY
                for (k in g * 8 until min(g * 8 + 8, FFT_SIZE)) m = max(m, 10 * log10(shifted[k]))
                m.toFloat()
            }
            return RfMeasurement(
                powerDb = power,
                peakToMedianDb = 10 * log10(peak / median),
                clippingPercent = if (byteCount > 0) 100.0 * clippedBytes / byteCount else 0.0,
                spectrumDb = display,
                samplesPerSecond = sampleCount / elapsed
            )
        } finally {
            windowStart = now
            sumPower = 0.0
            sampleCount = 0
            clippedBytes = 0
            byteCount = 0
            spectrumAccumulator.fill(0.0)
            spectrumCount = 0
        }
    }

    companion object {
        const val FFT_SIZE = 1024

        /** In-place iterative radix-2 FFT (size must be a power of two). */
        fun fft(re: DoubleArray, im: DoubleArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) {
                    var t = re[i]; re[i] = re[j]; re[j] = t
                    t = im[i]; im[i] = im[j]; im[j] = t
                }
            }
            var len = 2
            while (len <= n) {
                val ang = -2 * PI / len
                val wRe = cos(ang)
                val wIm = sin(ang)
                var s = 0
                while (s < n) {
                    var curRe = 1.0
                    var curIm = 0.0
                    for (k in 0 until len / 2) {
                        val aRe = re[s + k]; val aIm = im[s + k]
                        val bRe = re[s + k + len / 2] * curRe - im[s + k + len / 2] * curIm
                        val bIm = re[s + k + len / 2] * curIm + im[s + k + len / 2] * curRe
                        re[s + k] = aRe + bRe; im[s + k] = aIm + bIm
                        re[s + k + len / 2] = aRe - bRe; im[s + k + len / 2] = aIm - bIm
                        val nRe = curRe * wRe - curIm * wIm
                        curIm = curRe * wIm + curIm * wRe
                        curRe = nRe
                    }
                    s += len
                }
                len = len shl 1
            }
        }
    }
}
