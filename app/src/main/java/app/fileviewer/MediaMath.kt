package app.fileviewer

import java.util.Locale
import kotlin.math.abs

/*
 * The small calculations behind the audio screen: how a moment is written, which speed comes next, where a jump lands.
 * They know nothing about Android, so the unit tests (app/src/test) run them directly.
 */

/** The speeds the audio screen goes through when its speed button is pressed. */
val SPEEDS: List<Float> = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

/** How far the two skip buttons jump, in milliseconds. */
const val SKIP_MS = 10_000L

/** The speed after [current] in [SPEEDS], and the first one again after the last. A speed that is not in the list becomes normal speed. */
fun nextSpeed(current: Float): Float {
    val i = SPEEDS.indexOfFirst { abs(it - current) < 0.01f }
    return if (i < 0) 1f else SPEEDS[(i + 1) % SPEEDS.size]
}

/** A speed as it is written on the button: "1×", "1.25×". */
fun speedLabel(speed: Float): String {
    val whole = speed.toInt()
    val text = if (abs(speed - whole) < 0.005f) {
        whole.toString()
    } else {
        String.format(Locale.US, "%.2f", speed).trimEnd('0').trimEnd('.')
    }
    return text + "×"
}

/** A moment of a recording as "3:07", or "1:02:09" when it is an hour or more into it. Negative values count as zero. */
fun formatClock(ms: Long): String {
    val total = ms.coerceAtLeast(0L) / 1000L
    val h = total / 3600L
    val m = (total % 3600L) / 60L
    val s = total % 60L
    return if (h > 0L) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}

/**
 * Where a jump of [delta] milliseconds from [position] lands: never before the start, and never after the end when
 * the length ([duration]) is known (zero or less means it is not).
 */
fun seekBy(position: Long, delta: Long, duration: Long): Long {
    val top = if (duration > 0L) duration else Long.MAX_VALUE
    return (position + delta).coerceIn(0L, top)
}

/**
 * Where playback is to be remembered: the moment it is at, or the start when it is within the last three seconds
 * (a recording that was heard to the end starts over next time). [total] is the length, zero or less when unknown.
 */
fun restingPlace(at: Long, total: Long): Long =
    if (total > 0L && at >= total - 3000L) 0L else at.coerceAtLeast(0L)

/** A piece that fails this far into it (or later) is tried once from its beginning before the failure is reported. */
const val RETRY_AFTER_MS = 1000L

/**
 * Whether a piece that has failed at [position] is to be started again from its beginning. That is done for one kind of
 * failure only: the player asked for a place that the file does not have ([positionOutOfRange]). RepairingDataSource
 * already turns such a place into the end of the piece when it has seen how long the file is; this is for the place that
 * it could not judge. Nothing else is repeated (a piece that cannot be decoded would only fail again, and a hiccup in the
 * middle of a long recording must not throw the listener back to its start), and a piece gets one such try at a time
 * ([alreadyTried]).
 */
fun retryFromStart(position: Long, alreadyTried: Boolean, positionOutOfRange: Boolean): Boolean =
    positionOutOfRange && !alreadyTried && position >= RETRY_AFTER_MS

/**
 * The small print of the error screen: what the player said ([details], null when it said nothing), the build that is
 * installed ([build]) and what the repair of MP3 headers found ([repair], empty when it has not looked at a file), one per line.
 */
fun failureNote(details: String?, build: String, repair: String): String =
    listOfNotNull(details, build, repair.takeIf { it.isNotEmpty() }).joinToString("\n")

/** The longest text of a failure that the error screen shows. */
private const val FAILURE_TEXT_MAX = 240

/**
 * The technical side of a player failure for the error screen, short enough to read out or copy into a message:
 * the name and the number of the error, then the kind of the cause that lies deepest and its words.
 */
fun describeFailure(codeName: String, code: Int, cause: Throwable?): String {
    val text = StringBuilder(codeName).append(" (").append(code).append(')')
    var root = cause
    var steps = 0
    // At most ten steps down, which also ends a chain of causes that leads back to itself.
    while (root?.cause != null && steps < 10) {
        root = root.cause
        steps++
    }
    if (root != null) {
        text.append("; ").append(root.javaClass.simpleName)
        val words = root.message?.trim().orEmpty()
        if (words.isNotEmpty()) text.append(": ").append(words.replace('\n', ' '))
    }
    return if (text.length <= FAILURE_TEXT_MAX) text.toString() else text.substring(0, FAILURE_TEXT_MAX - 1) + "…"
}
