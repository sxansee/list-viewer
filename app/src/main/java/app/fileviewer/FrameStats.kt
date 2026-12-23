package app.fileviewer

/*
 * How long the frames of the interface took, counted for the About dialog and the bug report: the numbers say whether a complaint about stuttering is about the
 * app being slow, and how slow. The counting itself knows nothing about Android (FrameWatch.kt feeds it), so the tests run it directly.
 */

/** A frame longer than this is a stutter that the eye sees. */
private const val SLOW_FRAME_NS = 50_000_000L

/** A frame longer than this is a freeze (what Android itself calls one). */
private const val FROZEN_FRAME_NS = 700_000_000L

/** The longest time that has its own step in the table of times, in milliseconds; longer frames share the last step. */
private const val TABLE_MS = 200

/**
 * What the counter has to say: how many [frames] were drawn, how many came [late] (past their time), how many were [slow] (over 50 ms) or [frozen] (over
 * 700 ms), the [longestMs], and the times that half, 9 of 10 and 99 of 100 of the frames stayed under, in milliseconds.
 */
class FrameSnapshot(
    val frames: Long,
    val late: Long,
    val slow: Long,
    val frozen: Long,
    val longestMs: Long,
    val p50: Long,
    val p90: Long,
    val p99: Long
) {
    /** The part of the frames that came late, in per cent. */
    val latePercent: Double get() = if (frames == 0L) 0.0 else late * 100.0 / frames
}

/** The counter. It may be fed from one thread and read from another. */
class FrameStats {
    private val table = LongArray(TABLE_MS + 1)
    private var frames = 0L
    private var late = 0L
    private var slow = 0L
    private var frozen = 0L
    private var longest = 0L

    /** Takes a frame that took [totalNs]; [deadlineNs] is the time it had (0 or less when that is not known: then no frame counts as late). */
    @Synchronized
    fun add(totalNs: Long, deadlineNs: Long) {
        if (totalNs < 0L) return
        frames++
        if (deadlineNs > 0L && totalNs > deadlineNs) late++
        if (totalNs > SLOW_FRAME_NS) slow++
        if (totalNs > FROZEN_FRAME_NS) frozen++
        if (totalNs > longest) longest = totalNs
        table[minOf(TABLE_MS.toLong(), totalNs / 1_000_000L).toInt()]++
    }

    /** Starts the count again. */
    @Synchronized
    fun reset() {
        table.fill(0L)
        frames = 0L
        late = 0L
        slow = 0L
        frozen = 0L
        longest = 0L
    }

    @Synchronized
    fun snapshot(): FrameSnapshot {
        val longestMs = longest / 1_000_000L
        return FrameSnapshot(frames, late, slow, frozen, longestMs, under(50L, longestMs), under(90L, longestMs), under(99L, longestMs))
    }

    /** The smallest whole number of milliseconds that [percent] of the frames took at most (rounded down, as the table is). */
    private fun under(percent: Long, longestMs: Long): Long {
        if (frames == 0L) return 0L
        val wanted = (frames * percent + 99L) / 100L
        var seen = 0L
        for (ms in 0..TABLE_MS) {
            seen += table[ms]
            // The last step holds every longer frame: the longest is the honest answer there.
            if (seen >= wanted) return if (ms == TABLE_MS) longestMs else ms.toLong()
        }
        return longestMs
    }
}

/** The line of the bug report about the frames; in English, like the rest of the report. [refreshHz] is the rate of the screen (0 when it is not known). */
fun frameReportLine(s: FrameSnapshot, refreshHz: Float): String {
    if (s.frames == 0L) return "Frames: none counted"
    val tenths = (s.late * 1000L + s.frames / 2L) / s.frames
    val rate = if (refreshHz > 0f) ", screen " + Math.round(refreshHz) + " Hz" else ""
    return "Frames: " + s.frames + ", late " + (tenths / 10L) + "." + (tenths % 10L) + "%, over 50 ms: " + s.slow + ", frozen: " + s.frozen +
        ", longest " + s.longestMs + " ms, p50 " + s.p50 + " ms, p90 " + s.p90 + " ms, p99 " + s.p99 + " ms" + rate
}
