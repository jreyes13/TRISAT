package com.example.myapplication.data.rf

import java.util.Locale

enum class RfLevel(val label: String) {
    OFF("OFF"),
    LEARNING("LEARNING BASELINE"),
    CLEAN("CLEAN"),
    ELEVATED("ELEVATED"),
    INTERFERENCE("INTERFERENCE")
}

/** Result of classifying one measurement against the learned baseline. */
data class RfClassification(
    val level: RfLevel,
    val detail: String,
    val riseDb: Double?,
    val narrowbandExcessDb: Double?,
    /** Session-log line when the level changed or the baseline was learned; null otherwise. */
    val logLine: String?
)

/**
 * Learns a clean-band baseline for [baselineSeconds] measurements, then rates each second as clean,
 * elevated or interference. The thresholds are heuristics on uncalibrated, relative dB, the same as the
 * iPad monitor. The result is an RF warning only: it never authenticates or rejects navigation data.
 */
class RfInterferenceClassifier(private val baselineSeconds: Int = BASELINE_SECONDS) {
    private val learningPower = mutableListOf<Double>()
    private val learningPeak = mutableListOf<Double>()
    var baselineDb: Double? = null
        private set
    private var baselinePeakDb: Double? = null
    private var lastLogged = RfLevel.OFF

    fun reset() {
        learningPower.clear()
        learningPeak.clear()
        baselineDb = null
        baselinePeakDb = null
        lastLogged = RfLevel.OFF
    }

    fun classify(m: RfMeasurement): RfClassification {
        val base = baselineDb
        val basePeak = baselinePeakDb
        if (base == null || basePeak == null) {
            learningPower += m.powerDb
            learningPeak += m.peakToMedianDb
            var log: String? = null
            if (learningPower.size >= baselineSeconds) {
                baselineDb = median(learningPower)
                baselinePeakDb = median(learningPeak)
                log = String.format(
                    Locale.US, "[RF] Baseline learned: power %.1f dB (relative), peak-to-median %.1f dB",
                    baselineDb, baselinePeakDb
                )
            }
            return RfClassification(
                RfLevel.LEARNING,
                "Learning the clean-band baseline: ${learningPower.size}/$baselineSeconds s. Keep known interference sources off.",
                null, null, log
            )
        }
        val rise = m.powerDb - base
        val narrow = m.peakToMedianDb - basePeak
        val level = when {
            rise >= INTERFERENCE_RISE_DB || narrow >= INTERFERENCE_NARROWBAND_DB ||
                m.clippingPercent >= INTERFERENCE_CLIPPING_PERCENT -> RfLevel.INTERFERENCE
            rise >= ELEVATED_RISE_DB || narrow >= ELEVATED_NARROWBAND_DB ||
                m.clippingPercent >= ELEVATED_CLIPPING_PERCENT -> RfLevel.ELEVATED
            else -> RfLevel.CLEAN
        }
        val detail = String.format(
            Locale.US, "Wideband %+.1f dB vs baseline · narrowband peak %+.1f dB · clipping %.2f %%",
            rise, narrow, m.clippingPercent
        )
        var log: String? = null
        if (level != lastLogged) {
            lastLogged = level
            val word = when (level) {
                RfLevel.INTERFERENCE -> "Interference alert"
                RfLevel.ELEVATED -> "RF level elevated"
                else -> "RF band clean"
            }
            log = "[RF] $word: $detail"
        }
        return RfClassification(level, detail, rise, narrow, log)
    }

    companion object {
        const val ELEVATED_RISE_DB = 3.0
        const val INTERFERENCE_RISE_DB = 6.0
        const val ELEVATED_NARROWBAND_DB = 6.0
        const val INTERFERENCE_NARROWBAND_DB = 12.0
        const val ELEVATED_CLIPPING_PERCENT = 0.5
        const val INTERFERENCE_CLIPPING_PERCENT = 2.0
        const val BASELINE_SECONDS = 20

        fun median(values: List<Double>): Double {
            val s = values.sorted()
            if (s.isEmpty()) return 0.0
            return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
        }
    }
}
