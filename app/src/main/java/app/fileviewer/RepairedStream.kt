package app.fileviewer

import java.io.IOException
import kotlin.math.min

/*
 * How the player reads an MP3 whose Xing or Info frame tells a wrong length (see XingRepair.kt) without a second look at
 * the file: the beginning of the stream is read once through the very source that the player reads through, the wrong
 * numbers are corrected in what was read, and then the stream goes on as it is. Because the bytes come from the same
 * place the player takes them from, the look cannot fail where the playback works. A place past the end of the stream is
 * answered with "nothing more" instead of an error, so that moving the bar beyond the real end is the end of the piece.
 * The code knows nothing about Android, so the unit tests (app/src/test) run it directly; RepairingDataSource.kt joins
 * it to the player.
 */

/** Where bytes come from, as in a data source: up to [length] bytes into [buffer] at [offset]; how many were read, or -1 at the end. */
fun interface ByteSource {
    fun read(buffer: ByteArray, offset: Int, length: Int): Int
}

/** The most that is read ahead to look for the frame: the tags at the head of the stream and a window of sound behind them. */
internal const val HEAD_LIMIT = 8 * 1024 * 1024

/**
 * Reads a stream in order through [source] and lets [repairedXingFrames] look at it at any place within [limit] bytes.
 * What was read is kept, to be handed on to the player. A source that fails or has nothing more ends the look there.
 */
internal class HeadReader(private val source: ByteSource, private val limit: Int) : StreamReader {
    /** The bytes read so far are the first [size] of this array. */
    var bytes = ByteArray(0)
        private set
    var size = 0
        private set
    private var done = false

    /** Reads on until [want] bytes are held or the source has no more; [read] never asks for more than the limit allows. */
    private fun fill(want: Int) {
        if (done) return
        if (want > bytes.size) bytes = bytes.copyOf(want)
        while (size < want && !done) {
            // A failure is not reported here: the player reads on from the same source and meets it by itself.
            val n = try {
                source.read(bytes, size, want - size)
            } catch (e: IOException) {
                -1
            }
            if (n > 0) size += n else done = true
        }
    }

    override fun read(position: Long, length: Int): ByteArray {
        if (position < 0L || position >= limit || length <= 0) return ByteArray(0)
        val from = position.toInt()
        val to = min(position + length, limit.toLong()).toInt()
        fill(to)
        if (from >= size) return ByteArray(0)
        return bytes.copyOfRange(from, min(to, size))
    }
}

/**
 * The stream that [source] delivers, with the wrong numbers of its Xing / Info frames put right. A read is announced with
 * [begin]; when it starts at the first byte of a whole file, the beginning is read ahead and searched, and the patches
 * found stay for every later read of the same [stream]. Then [read] hands out the bytes with the patches in them.
 */
class RepairedStream(private val source: ByteSource, private val limit: Int = HEAD_LIMIT) {
    private var stream: Any? = null
    private var total = -1L
    private var patches: List<StreamPatch> = emptyList()
    private var head = ByteArray(0)
    private var headSize = 0
    private var headAt = 0
    private var position = 0L
    private var ended = false

    /** What the last look at the beginning of a stream found, for a bug report; empty until there has been one. */
    var note = ""
        private set

    /** The size of the stream, as the last whole read of it said (its place plus what was left); -1 when that is not known. */
    val size: Long
        get() = total

    /**
     * A read of [stream] begins at [position]; [remaining] bytes are left from there (negative when the source does not say),
     * and [whole] tells that the read has no end of its own. The file is looked at when this is its very beginning.
     */
    fun begin(stream: Any?, position: Long, remaining: Long, whole: Boolean) {
        start(stream, position)
        if (whole && remaining >= 0L) total = position + remaining
        if (whole && position == 0L && remaining > 0L) look(remaining)
    }

    /**
     * Whether [position] of [stream] lies past its end, as an earlier read of it has shown. A source answers such a place with
     * a failure, which [beginAtEnd] turns into an empty read.
     */
    fun isBeyondEnd(stream: Any?, position: Long): Boolean = stream == this.stream && total >= 0L && position > total

    /** A read of [stream] begins at [position], which is past its end: there is nothing to give. */
    fun beginAtEnd(stream: Any?, position: Long) {
        start(stream, position)
        ended = true
    }

    /** Up to [length] bytes into [buffer] at [offset], with the patches put in; -1 at the end of the stream. */
    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (ended) return -1
        if (length == 0) return 0
        val n: Int
        if (headAt < headSize) {
            n = min(length, headSize - headAt)
            System.arraycopy(head, headAt, buffer, offset, n)
            headAt += n
            if (headAt == headSize) head = ByteArray(0)
        } else {
            n = source.read(buffer, offset, length)
        }
        if (n > 0) {
            applyStreamPatches(patches, buffer, offset, n, position)
            position += n
        }
        return n
    }

    /** The read is over: what was read ahead and not handed out is let go. */
    fun end() {
        head = ByteArray(0)
        headSize = 0
        headAt = 0
    }

    private fun start(stream: Any?, position: Long) {
        if (stream != this.stream) {
            // Another file: nothing that is known about the earlier one holds.
            this.stream = stream
            total = -1L
            patches = emptyList()
            note = ""
        }
        this.position = position
        ended = false
        end()
    }

    private fun look(total: Long) {
        val reader = HeadReader(source, limit)
        // A failure of the search itself must never stop the playback: the file is then read as it is.
        patches = try {
            repairedXingFrames(reader, total)
        } catch (e: Exception) {
            emptyList()
        } catch (e: OutOfMemoryError) {
            emptyList()
        }
        head = reader.bytes
        headSize = reader.size
        note = describePatches(patches)
    }
}

/**
 * A [note] with the size of the file it was made for, so that a bug report shows which file the note is about when
 * several were opened one after another ([size] is negative when it is not known, and is then left out).
 */
internal fun noteOfFile(note: String, size: Long): String = if (size < 0L) note else "$note; file size $size"

/** The patches of [repairedXingFrames] in a few words: where each one lies and the frame count and byte count it puts in. */
internal fun describePatches(patches: List<StreamPatch>): String {
    if (patches.isEmpty()) return "MP3 header: nothing to fix"
    val parts = patches.map { p ->
        val frames = p.bytes.copyOfRange(0, 4).fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
        val bytes = p.bytes.copyOfRange(4, 8).fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
        "${p.offset}: $frames frames, $bytes bytes"
    }
    return "MP3 header: fixed " + patches.size + " (" + parts.joinToString("; ") + ")"
}
