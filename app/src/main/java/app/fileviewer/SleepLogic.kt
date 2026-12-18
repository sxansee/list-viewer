package app.fileviewer

/*
 * The timer of sleep: the music stops by itself after a time the person chose, or when the song that plays now has ended. For the last seconds of
 * a timer the music gets quieter, so that it does not stop with a jolt. Here is only the arithmetic and the state; the Android part (the
 * handler that ticks, the volume of the player, the pause at the end of a song) is in SleepTimer.kt. Like the rest of the logic of the music
 * part this knows nothing about Android, so the tests run it directly.
 */

/** The lengths the timer offers, in minutes. */
val SLEEP_MINUTES: List<Int> = listOf(10, 15, 30, 45, 60, 90)

/** How long before the end of the timer the music begins to get quieter. */
const val SLEEP_FADE_MS = 12_000L

/** The longest a timer can run; adding minutes to a running one stops here. */
const val SLEEP_MAX_MINUTES = 12 * 60

/** How many minutes the button "more" adds to a running timer. */
const val SLEEP_ADD_MINUTES = 10

/** How often the timer looks at the clock: every second, and during the fade four times a second, so that the volume goes down smoothly. */
const val SLEEP_TICK_MS = 1000L
const val SLEEP_FADE_TICK_MS = 250L

private const val MINUTE_MS = 60_000L

enum class SleepKind {
    /** No timer. */
    OFF,

    /** The music stops when the time that was set has passed. */
    TIMER,

    /** The music stops when the song that plays now has ended. */
    END_OF_SONG
}

/** What the timer asks for at a moment: the volume to set (1 is the volume as it is), and whether the music has to stop now. */
class SleepStep(val gain: Float, val stop: Boolean) {
    companion object {
        val NOTHING = SleepStep(1f, false)
    }
}

/** How loud the music is when [remainingMs] of the timer are left: as it is until the last [fadeMs], then going down to silence, slowly at first. */
fun sleepGain(remainingMs: Long, fadeMs: Long = SLEEP_FADE_MS): Float {
    if (fadeMs <= 0L || remainingMs >= fadeMs) return 1f
    if (remainingMs <= 0L) return 0f
    val x = remainingMs.toFloat() / fadeMs.toFloat()
    return x * x
}

/** The time that is left as it is shown, "9:59" or "1:30:00"; a part of a second counts as the whole second, so that the clock never shows 0:00 while the music plays. */
fun formatRemaining(remainingMs: Long): String = formatClock(remainingMs.coerceAtLeast(0L) + 999L)

/** How long to wait before the timer looks at the clock again: every second, but not past the moment the fade begins, and often during the fade. */
fun sleepTickDelay(remainingMs: Long): Long {
    if (remainingMs <= SLEEP_FADE_MS) return minOf(SLEEP_FADE_TICK_MS, maxOf(remainingMs, 1L))
    return minOf(SLEEP_TICK_MS, remainingMs - SLEEP_FADE_MS)
}

/**
 * The state of the timer. [now] is a clock that only goes forward and goes on while the phone sleeps (on Android, the elapsed real time).
 * One timer at a time: starting another replaces the first.
 */
class SleepState(private val now: () -> Long) {
    var kind: SleepKind = SleepKind.OFF
        private set

    private var endAt = 0L

    /** Starts a timer of [minutes] (from one minute to [SLEEP_MAX_MINUTES]) from now. */
    fun startTimer(minutes: Int) {
        endAt = now() + minutes.coerceIn(1, SLEEP_MAX_MINUTES) * MINUTE_MS
        kind = SleepKind.TIMER
    }

    /** Makes a running timer longer by [minutes], up to the longest there can be. With no timer running this starts one of that length. */
    fun addMinutes(minutes: Int) {
        if (kind != SleepKind.TIMER) {
            startTimer(minutes)
            return
        }
        val t = now()
        val limit = t + SLEEP_MAX_MINUTES * MINUTE_MS
        endAt = minOf(maxOf(endAt, t) + minutes.coerceAtLeast(0) * MINUTE_MS, limit)
    }

    /** The music is to stop when the song that plays now ends. */
    fun startEndOfSong() {
        kind = SleepKind.END_OF_SONG
        endAt = 0L
    }

    fun cancel() {
        kind = SleepKind.OFF
        endAt = 0L
    }

    /** How long a running timer still has to go; zero when no timer runs, and for the end of a song, which has no time. */
    fun remainingMs(): Long = if (kind == SleepKind.TIMER) (endAt - now()).coerceAtLeast(0L) else 0L

    /**
     * What is to be done now. When the time is up the answer says to stop, and the timer is over: the next call finds no timer. The end of a song is
     * not decided here (the player stops at the end of the song by itself), so there is nothing to do for it.
     */
    fun step(): SleepStep {
        if (kind != SleepKind.TIMER) return SleepStep.NOTHING
        val left = remainingMs()
        if (left <= 0L) {
            cancel()
            return SleepStep(0f, true)
        }
        return SleepStep(sleepGain(left), false)
    }
}
