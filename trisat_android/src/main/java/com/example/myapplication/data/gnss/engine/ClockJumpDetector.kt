package com.example.myapplication.data.gnss.engine

import com.example.myapplication.data.gnss.model.ClockDriftChange
import kotlin.math.abs

/**
 * Looks for sudden changes of the receiver's clock drift. A constant drift says nothing: it depends on the crystal of
 * each phone (measured on 2026-12-23: about -2900 ns/s on a Galaxy S22, +75 ns/s on a Pixel 6). False signals that take
 * over the receiver can change it at once, while a crystal changes slowly with its temperature.
 *
 * The median of the last 3 values is compared with the median of the values from 5 to 20 seconds before. The limit
 * comes from the largest natural change measured on those two phones, 48 ns/s in 10 s, with a wide margin. It has not
 * been tested against real false signals: a smaller or a gradual change is not noticed.
 */
class ClockJumpDetector {
    private class Sample(val atNanos: Long, val drift: Double)

    private val samples = ArrayDeque<Sample>()
    private var discontinuities: Int? = null
    private var jumpAtNanos: Long? = null
    private var jumpChange = 0.0

    /** Adds one epoch; [atNanos] is a monotonic time. Null until there are enough values to compare. */
    fun add(atNanos: Long, driftNsPerS: Double?, uncertaintyNsPerS: Double?, discontinuityCount: Int): ClockDriftChange? {
        // A restarted receiver clock, or a pause, has nothing to be compared with
        if (discontinuities != discontinuityCount || samples.lastOrNull()?.let { atNanos - it.atNanos > MAX_GAP_NANOS || atNanos < it.atNanos } == true) {
            samples.clear()
        }
        discontinuities = discontinuityCount
        if (driftNsPerS != null && (uncertaintyNsPerS ?: 0.0) <= MAX_UNCERTAINTY_NS_PER_S) samples.addLast(Sample(atNanos, driftNsPerS))
        while (samples.isNotEmpty() && atNanos - samples.first().atNanos > OLDEST_NANOS) samples.removeFirst()

        val before = samples.filter { atNanos - it.atNanos >= RECENT_NANOS }
        val change = if (before.size >= MIN_BEFORE && samples.size - before.size >= RECENT_COUNT) {
            median(samples.takeLast(RECENT_COUNT).map { it.drift }) - median(before.map { it.drift })
        } else null

        if (change != null && abs(change) > LIMIT_NS_PER_S) {
            if (jumpAtNanos == null || abs(change) > abs(jumpChange)) jumpChange = change
            jumpAtNanos = atNanos
        }
        val held = jumpAtNanos?.let { atNanos - it in 0..HOLD_NANOS } == true
        if (!held) jumpAtNanos = null
        return when {
            held -> ClockDriftChange(jumpChange, jumped = true)
            change != null -> ClockDriftChange(change, jumped = false)
            else -> null
        }
    }

    private fun median(values: List<Double>): Double = values.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

    companion object {
        const val LIMIT_NS_PER_S = 250.0
        private const val SECOND = 1_000_000_000L
        private const val RECENT_NANOS = 5 * SECOND
        private const val OLDEST_NANOS = 20 * SECOND
        private const val MAX_GAP_NANOS = 10 * SECOND
        /** The warning stays this long after the last jump, so that it can be read. */
        private const val HOLD_NANOS = 60 * SECOND
        private const val RECENT_COUNT = 3
        private const val MIN_BEFORE = 5
        private const val MAX_UNCERTAINTY_NS_PER_S = 50.0
    }
}
