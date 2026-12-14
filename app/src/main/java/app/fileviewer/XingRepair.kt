package app.fileviewer

import kotlin.math.max
import kotlin.math.roundToLong

/*
 * Many MP3 files start their audio with a "Xing" or "Info" frame: it holds no sound, only the number of frames and of bytes
 * that follow, so that a player can tell the length and jump to a moment without reading the whole file. A file that was cut
 * or joined after that frame was written keeps the old numbers. The player of the app (ExoPlayer) believes them: it shows the
 * longer time and, when the bar is moved into the part that is not there, asks for bytes past the end of the file, which ends
 * the playback with an error ("position out of range"). Other players ignore the numbers, so the file plays there.
 *
 * Here such frames are found and the bytes that would make their numbers true are worked out. The file itself is never
 * written: the patches are put into the bytes while the player reads them (see RepairingDataSource). The code knows nothing
 * about Android, so the unit tests (app/src/test) run it directly.
 */

/** Reads a stream from any place: up to [length] bytes from [position], fewer at the end, none beyond it. */
fun interface StreamReader {
    fun read(position: Long, length: Int): ByteArray
}

/** Bytes that stand in for the ones at [offset] (counted from the start of the stream) while the stream is read. */
class StreamPatch(val offset: Long, val bytes: ByteArray) {
    /** The place after the last byte that is replaced. */
    val end: Long get() = offset + bytes.size
}

/** How many bytes after the tags at the head are searched for the frame; the real ones sit in the first few hundred. */
private const val SEARCH_BYTES = 64 * 1024

private const val ID3_HEADER = 10

/** A file with more tags than this at its head is not looked at any further. */
private const val MAX_TAGS = 8

/** The frame count and the byte count (4 bytes each) sit right behind the marker and the flags (4 bytes each). */
private const val NUMBERS_AT = 8

/** Both numbers are present when both of the lowest two flag bits are set. */
private const val HAS_FRAMES_AND_BYTES = 3L

/**
 * Where the audio starts: behind the ID3v2 tags at the head of the stream, or 0 when there are none. Each tag has a
 * header with a size written in 4 bytes of 7 bits; a tag that does not fit into the stream is not one.
 */
internal fun audioStartOf(reader: StreamReader, total: Long): Long {
    var at = 0L
    repeat(MAX_TAGS) {
        val h = reader.read(at, ID3_HEADER)
        if (h.size < ID3_HEADER || h[0] != 'I'.code.toByte() || h[1] != 'D'.code.toByte() || h[2] != '3'.code.toByte()) return at
        var size = 0L
        for (i in 6..9) {
            val b = h[i].toInt() and 0xFF
            if (b >= 0x80) return at
            size = (size shl 7) or b.toLong()
        }
        // A tag of version 2.4 may end with a footer of the same length as the header.
        val footer = if (h[3].toInt() == 4 && (h[5].toInt() and 0x10) != 0) ID3_HEADER else 0
        val next = at + ID3_HEADER + size + footer
        if (next > total) return at
        at = next
    }
    return at
}

/**
 * Where the marker sits inside a Layer III frame with the header [b1] [b2] [b3] (the byte before them is 0xFF): 36 bytes
 * from the start of an MPEG 1 stereo frame, 21 for MPEG 1 mono and MPEG 2 or 2.5 stereo, 13 for MPEG 2 or 2.5 mono. -1 when
 * the bytes are no header of such a frame.
 */
internal fun markerPlace(b1: Int, b2: Int, b3: Int): Int {
    if (b1 and 0xE0 != 0xE0) return -1
    val version = (b1 shr 3) and 3
    if (version == 1) return -1
    // Layer III is 01; the Xing and Info frames exist for nothing else.
    if ((b1 shr 1) and 3 != 1) return -1
    val bitrate = (b2 shr 4) and 15
    if (bitrate == 0 || bitrate == 15) return -1
    if ((b2 shr 2) and 3 == 3) return -1
    val mono = (b3 shr 6) and 3 == 3
    val mpeg1 = version == 3
    return when {
        mpeg1 && !mono -> 36
        mpeg1 || !mono -> 21
        else -> 13
    }
}

private val INFO = "Info".toByteArray(Charsets.US_ASCII)
private val XING = "Xing".toByteArray(Charsets.US_ASCII)

private fun hasAt(w: ByteArray, at: Int, word: ByteArray): Boolean {
    if (at < 0 || at + word.size > w.size) return false
    for (i in word.indices) if (w[at + i] != word[i]) return false
    return true
}

/** "Info" is the marker of a stream with a constant bitrate, "Xing" the one of a stream with a changing bitrate. */
private fun isMarker(w: ByteArray, at: Int): Boolean = hasAt(w, at, INFO) || hasAt(w, at, XING)

private fun unsignedInt(w: ByteArray, at: Int): Long =
    ((w[at].toLong() and 0xFF) shl 24) or ((w[at + 1].toLong() and 0xFF) shl 16) or
        ((w[at + 2].toLong() and 0xFF) shl 8) or (w[at + 3].toLong() and 0xFF)

private fun putUnsignedInt(out: ByteArray, at: Int, v: Long) {
    out[at] = (v shr 24).toByte()
    out[at + 1] = (v shr 16).toByte()
    out[at + 2] = (v shr 8).toByte()
    out[at + 3] = v.toByte()
}

/**
 * The patches that make the Xing / Info frames of a stream of [total] bytes tell the truth. A frame is left alone when its
 * byte count fits into the stream (what ExoPlayer does with a byte count that ends one byte past the stream is also fine:
 * the last place it asks for is the last byte). One that promises more gets the byte count of what is really there and the
 * frame count that goes with it, worked out from the average size of a frame that the frame itself declares. Only the
 * beginning of the audio is searched, and only a stream that begins like MP3 (tags, then frames) is looked at.
 */
fun repairedXingFrames(reader: StreamReader, total: Long): List<StreamPatch> = xingFixes(reader, total).map { it.patch }

/**
 * A Xing or Info frame that promised more than the stream holds: the [patch] that makes its numbers true, the number of [frames] it
 * says after that, and the second and third byte of its header ([b1] and [b2]), which tell the sample rate.
 */
internal class XingFix(val patch: StreamPatch, val frames: Long, val b1: Int, val b2: Int)

/** Every frame of the stream that needs a patch, in the order they lie in the stream (see [repairedXingFrames]). */
internal fun xingFixes(reader: StreamReader, total: Long): List<XingFix> {
    if (total <= 0L) return emptyList()
    val start = audioStartOf(reader, total)
    val w = reader.read(start, SEARCH_BYTES)
    if (w.size < 4) return emptyList()
    // Without a tag the stream has to start with a frame itself.
    if (start == 0L && (w[0].toInt() and 0xFF != 0xFF || (w[1].toInt() and 0xE0) != 0xE0)) return emptyList()
    val fixes = ArrayList<XingFix>()
    var m = 0
    while (m + NUMBERS_AT + 8 <= w.size) {
        if (isMarker(w, m)) {
            val fix = repairFor(w, m, start, total)
            if (fix != null) fixes.add(fix)
        }
        m++
    }
    return fixes
}

/** The fix for the marker at [m] of the searched bytes [w] (which begin at [start] of the stream), or null when it needs none. */
private fun repairFor(w: ByteArray, m: Int, start: Long, total: Long): XingFix? {
    // The marker is only one when it sits where the frame it belongs to keeps it.
    var frameAt = -1
    for (base in intArrayOf(36, 21, 13)) {
        val f = m - base
        if (f < 0 || w[f].toInt() and 0xFF != 0xFF) continue
        if (markerPlace(w[f + 1].toInt() and 0xFF, w[f + 2].toInt() and 0xFF, w[f + 3].toInt() and 0xFF) == base) {
            frameAt = f
            break
        }
    }
    if (frameAt < 0) return null
    val flags = unsignedInt(w, m + 4)
    if (flags and HAS_FRAMES_AND_BYTES != HAS_FRAMES_AND_BYTES) return null
    val frames = unsignedInt(w, m + 8)
    val size = unsignedInt(w, m + 12)
    if (frames <= 0L) return null
    val from = start + frameAt
    // The numbers count from the frame itself to the end of the sound; the last place that is asked for is the one before that end.
    // (A byte count of zero promises nothing, so it passes here as a frame that is right, and the division below never meets it.)
    if (from + size <= total + 1L) return null
    // Never more than 32 bits: the size the frame declares is that large at most, and the real one is smaller.
    val real = total - from
    // A stream that is shorter than what was read from it (it changed in between) has nothing left to count.
    if (real <= 0L) return null
    // The byte count has the frame itself in it, the frame count has not: a frame is (size / (frames + 1)) bytes on average.
    val fixedFrames = max(1L, (real.toDouble() * (frames + 1L) / size).roundToLong() - 1L)
    val bytes = ByteArray(8)
    putUnsignedInt(bytes, 0, fixedFrames)
    putUnsignedInt(bytes, 4, real)
    return XingFix(
        StreamPatch(start + m + NUMBERS_AT, bytes),
        fixedFrames,
        w[frameAt + 1].toInt() and 0xFF,
        w[frameAt + 2].toInt() and 0xFF
    )
}

private val RATES_MPEG1 = intArrayOf(44100, 48000, 32000)
private val RATES_MPEG2 = intArrayOf(22050, 24000, 16000)
private val RATES_MPEG25 = intArrayOf(11025, 12000, 8000)

/** The sample rate that the second and third byte of a frame header say ([b1] has the version, [b2] the rate), or 0 when they say none. */
internal fun sampleRateOf(b1: Int, b2: Int): Int {
    val index = (b2 shr 2) and 3
    if (index == 3) return 0
    return when ((b1 shr 3) and 3) {
        3 -> RATES_MPEG1[index]
        2 -> RATES_MPEG2[index]
        0 -> RATES_MPEG25[index]
        else -> 0
    }
}

/** How many samples a Layer III frame holds: 1152 in MPEG 1, 576 in MPEG 2 and 2.5. */
internal fun samplesPerFrameOf(b1: Int): Int = if ((b1 shr 3) and 3 == 3) 1152 else 576

/**
 * How long, in milliseconds, the player thinks a stream of [total] bytes is once the frames that promise too much are repaired: the first of them
 * counts its frames (the numbers the player reads), each frame is a fixed number of samples. Null when no frame needs repair (the length that
 * the file says is then the one the player shows) or when the stream is not one the repair knows. The media store, which believes
 * the wrong numbers, lists such a file longer than it plays.
 */
fun repairedLengthMs(reader: StreamReader, total: Long): Long? {
    val fix = xingFixes(reader, total).firstOrNull() ?: return null
    val rate = sampleRateOf(fix.b1, fix.b2)
    if (rate <= 0) return null
    return fix.frames * samplesPerFrameOf(fix.b1) * 1000L / rate
}

/**
 * Puts the [patches] into [length] bytes of [buffer] (from [offset]) that were read from the stream at [position]:
 * only the parts that lie inside what was read are changed, so a read may begin or end in the middle of a patch.
 */
fun applyStreamPatches(patches: List<StreamPatch>, buffer: ByteArray, offset: Int, length: Int, position: Long) {
    if (patches.isEmpty() || length <= 0) return
    val end = position + length
    for (p in patches) {
        if (p.end <= position || p.offset >= end) continue
        val from = max(p.offset, position)
        val to = minOf(p.end, end)
        System.arraycopy(p.bytes, (from - p.offset).toInt(), buffer, offset + (from - position).toInt(), (to - from).toInt())
    }
}
