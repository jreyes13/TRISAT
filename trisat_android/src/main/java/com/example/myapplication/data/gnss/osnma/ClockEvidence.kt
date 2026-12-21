package com.example.myapplication.data.gnss.osnma

import android.os.Build
import android.os.SystemClock
import java.util.Locale

/**
 * `[CLOCK]` lines of the session log (audit F18): what is known about the clock that stamps the other lines. OSNMA
 * rejects keys that arrive too late, so its result is worth no more than this clock; without a record, a log cannot
 * show how good it was. One line when data starts, one a minute, and one at once when the clock is moved. The same text
 * on every platform; "unknown" is written when nothing measured it. A replay writes none: it runs on the log's clock.
 *
 * The monotonic time never jumps, so the reception time of each line can be checked against its neighbours.
 */
class ClockEvidence(
    private val wallMillis: () -> Long,
    private val monotonicMillis: () -> Long,
    private val network: () -> Reference?
) {
    /** An independent time and how far it is from the device clock (positive: the device clock is slow). */
    class Reference(val source: String, val offsetMillis: Long, val uncertaintyMillis: Long?)

    private var lastWall = 0L
    private var lastMonotonic: Long? = null

    /** The next line and its time, or null while none is due. */
    fun next(): Pair<Long, String>? {
        val wall = wallMillis()
        val monotonic = monotonicMillis()
        val previous = lastMonotonic
        val jump = if (previous == null) 0L else (wall - lastWall) - (monotonic - previous)
        val jumped = jump >= JUMP_MILLIS || jump <= -JUMP_MILLIS
        if (previous != null && !jumped && monotonic - previous < INTERVAL_MILLIS) return null
        lastWall = wall
        lastMonotonic = monotonic
        val reference = network()
        return wall to buildString {
            append("source ").append(reference?.source ?: "device clock")
            append(" · offset ").append(reference?.let { String.format(Locale.US, "%+.3f s", it.offsetMillis / 1000.0) } ?: "unknown")
            append(" · uncertainty ").append(reference?.uncertaintyMillis?.let { String.format(Locale.US, "%.3f s", it / 1000.0) } ?: "unknown")
            append(String.format(Locale.US, " · monotonic %.3f s", monotonic / 1000.0))
            append(" · keys checked against the device clock")
            if (jumped) append(String.format(Locale.US, " · JUMP %+.3f s", jump / 1000.0))
        }
    }

    companion object {
        const val INTERVAL_MILLIS = 60_000L
        const val JUMP_MILLIS = 500L

        /** Android 13 and later keep the time of their own network time server apart from the clock on screen. */
        fun device() = ClockEvidence(System::currentTimeMillis, SystemClock::elapsedRealtime) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) null else try {
                val networkTime = SystemClock.currentNetworkTimeClock().millis()
                Reference("Android network time", networkTime - System.currentTimeMillis(), null)
            } catch (_: java.time.DateTimeException) {
                null // no network time since the phone started
            }
        }
    }
}
