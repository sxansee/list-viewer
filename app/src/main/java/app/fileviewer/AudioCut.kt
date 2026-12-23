package app.fileviewer

import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile

/*
 * Cutting a piece out of a song. What can be done without decoding is done exactly: the frames of an MP3 file are copied as they are (a piece starts and ends
 * at the border of a frame, 26 milliseconds), and the samples of a WAV file are copied and, when asked, faded. Everything else (a fade in a compressed file,
 * a kind of file that the system cannot cut as it is) is made by the screen with the codecs of the system, which is Android's part. Like the rest of the logic of
 * the music part this knows nothing about Android, so the tests run it directly.
 */

// ---- the piece

/** The shortest piece that can be cut. */
const val TRIM_MIN_MS = 500L

/** The longest fade, at either end. */
const val TRIM_FADE_MAX_MS = 10_000L

/** [startMs] and [endMs] made fit a song of [durationMs]: the start is inside it, the end is after it by at least [TRIM_MIN_MS] and not past the end of the song. */
fun clampTrim(startMs: Long, endMs: Long, durationMs: Long): Pair<Long, Long> {
    val dur = durationMs.coerceAtLeast(0L)
    val minLength = minOf(TRIM_MIN_MS, dur)
    val end = endMs.coerceIn(minLength, dur)
    val start = startMs.coerceIn(0L, (end - minLength).coerceAtLeast(0L))
    return Pair(start, end)
}

/** The start of a piece moved to [ms]: it stays inside the song and at least [TRIM_MIN_MS] (or what the song has) before [endMs], which does not move. */
fun moveTrimStart(ms: Long, endMs: Long, durationMs: Long): Long {
    val minLength = minOf(TRIM_MIN_MS, durationMs.coerceAtLeast(0L))
    return ms.coerceIn(0L, (endMs - minLength).coerceAtLeast(0L))
}

/** The end of a piece moved to [ms]: it stays inside the song and at least [TRIM_MIN_MS] (or what the song has) after [startMs], which does not move. */
fun moveTrimEnd(ms: Long, startMs: Long, durationMs: Long): Long {
    val dur = durationMs.coerceAtLeast(0L)
    val minLength = minOf(TRIM_MIN_MS, dur)
    return ms.coerceIn(minOf(startMs + minLength, dur), dur)
}

/** A time for the screen: minutes, seconds and tenths ("2:05.3"). */
fun formatTrim(ms: Long): String {
    val t = ms.coerceAtLeast(0L)
    val tenths = (t / 100L) % 10L
    val s = (t / 1000L) % 60L
    val m = t / 60_000L
    return m.toString() + ":" + (if (s < 10L) "0" else "") + s + "." + tenths
}

/** A length of time in seconds with a tenth ("2.5"), for the fades. */
fun formatTrimSeconds(ms: Long): String {
    val t = ms.coerceAtLeast(0L)
    return (t / 1000L).toString() + "." + ((t / 100L) % 10L)
}

/** How loud the sample at [index] of a piece of [count] samples is, from 0 to 1, when it fades in over [fadeIn] samples and out over [fadeOut]: a straight line. */
fun fadeGain(index: Long, count: Long, fadeIn: Long, fadeOut: Long): Float {
    var g = 1f
    if (fadeIn > 0L && index < fadeIn) g = minOf(g, index.toFloat() / fadeIn.toFloat())
    val fromEnd = count - 1L - index
    if (fadeOut > 0L && fromEnd < fadeOut) g = minOf(g, fromEnd.coerceAtLeast(0L).toFloat() / fadeOut.toFloat())
    return g.coerceIn(0f, 1f)
}

// ---- how it is cut

/** The ways a piece is made. */
enum class TrimMethod {
    /** The frames of an MP3 file are copied: the sound is not touched. */
    MP3_FRAMES,

    /** The samples of a WAV file are copied (and faded). */
    WAV_PCM,

    /** The packets of an AAC recording are copied into a new file: the sound is not touched. */
    M4A_COPY,

    /** The piece is decoded, faded and encoded again as AAC in an M4A file. */
    TRANSCODE
}

/**
 * Which way a piece of a file of [format] is cut; [fades] says that the piece fades in or out, which a compressed file cannot do without being encoded again.
 * [aac] is false for an M4A file whose sound is not AAC (the muxer of the system copies nothing else).
 */
fun trimMethodFor(format: AudioFormat, fades: Boolean, aac: Boolean = true): TrimMethod = when (format) {
    AudioFormat.WAV -> TrimMethod.WAV_PCM
    AudioFormat.MP3 -> if (fades) TrimMethod.TRANSCODE else TrimMethod.MP3_FRAMES
    AudioFormat.M4A -> if (fades || !aac) TrimMethod.TRANSCODE else TrimMethod.M4A_COPY
    else -> TrimMethod.TRANSCODE
}

/** The ending (with its dot) and the type of the file that [method] makes. */
fun trimEnding(method: TrimMethod): String = when (method) {
    TrimMethod.MP3_FRAMES -> ".mp3"
    TrimMethod.WAV_PCM -> ".wav"
    TrimMethod.M4A_COPY, TrimMethod.TRANSCODE -> ".m4a"
}

fun trimMime(method: TrimMethod): String = when (method) {
    TrimMethod.MP3_FRAMES -> "audio/mpeg"
    TrimMethod.WAV_PCM -> "audio/x-wav"
    TrimMethod.M4A_COPY, TrimMethod.TRANSCODE -> "audio/mp4"
}

/** True when the piece is exactly what the song has (the sound is not encoded again). */
fun isLossless(method: TrimMethod): Boolean = method != TrimMethod.TRANSCODE

/** The folders of the media store where audio files may be put (the system refuses any other for a new audio file). */
private val AUDIO_FOLDERS = setOf("Music", "Podcasts", "Audiobooks", "Alarms", "Notifications", "Ringtones")

/**
 * The folder for the file of a piece cut from a song that lies in [folder] (relative to the storage, with a slash at the end, as the library holds it): the same
 * folder when the media store takes audio files there, else "Music/".
 */
fun trimFolderFor(folder: String): String {
    val top = folder.substringBefore('/')
    return if (folder.endsWith("/") && top in AUDIO_FOLDERS) folder else "Music/"
}

/** The name for the file of a piece of the file called [sourceName]: "Song (cut).mp3". */
fun trimFileName(sourceName: String, method: TrimMethod, mark: String = "cut"): String {
    val base = sourceName.substringBeforeLast('.', sourceName).trim().ifEmpty { "audio" }
    return safeFileName("$base ($mark)" + trimEnding(method))
}

// ---- the shape of the sound

/**
 * Collects the loudness of a song in [buckets] steps from its samples, one after the other (the loudest sample of each step, 0 to 1). [expectedSamples] is how many
 * samples there will be (the length of the song and its rate tell); a few more or less do no harm.
 */
class PeakBuilder(private val buckets: Int, expectedSamples: Long) {
    private val peaks = FloatArray(buckets.coerceAtLeast(1))
    private val size = maxOf(1L, (expectedSamples + peaks.size - 1) / peaks.size)
    private var count = 0L

    /** Takes the next sample, at any level; only its size counts. */
    fun add(sample: Float) {
        val i = minOf(count / size, (peaks.size - 1).toLong()).toInt()
        val v = if (sample < 0f) -sample else sample
        if (v > peaks[i]) peaks[i] = v
        count++
    }

    /** The steps, the loudest one at 1; a song that is almost silent is not made to look loud. */
    fun result(): FloatArray {
        var top = 0f
        for (p in peaks) if (p > top) top = p
        val scale = 1f / maxOf(top, 0.05f)
        return FloatArray(peaks.size) { minOf(1f, peaks[it] * scale) }
    }
}

// ---- MP3

private val MP3_BITRATES_V1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
private val MP3_BITRATES_V2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)

/** The header of an MPEG audio frame of Layer III: what it says of the frame that follows. */
internal class Mp3Header(val v1: Boolean, val bitrate: Int, val sampleRate: Int, val channels: Int, val length: Int, val samples: Int, val bitrateIndex: Int)

/** What the four bytes [h] say, or null when they are not the header of a frame of Layer III. */
internal fun parseMp3Header(h: Int): Mp3Header? {
    if (((h ushr 21) and 0x7FF) != 0x7FF) return null
    val versionBits = (h ushr 19) and 3
    val layerBits = (h ushr 17) and 3
    if (versionBits == 1 || layerBits != 1) return null
    val bitrateIndex = (h ushr 12) and 15
    if (bitrateIndex == 0 || bitrateIndex == 15) return null
    val rateIndex = (h ushr 10) and 3
    if (rateIndex == 3) return null
    val v1 = versionBits == 3
    val bitrate = (if (v1) MP3_BITRATES_V1[bitrateIndex] else MP3_BITRATES_V2[bitrateIndex]) * 1000
    val rate = when (versionBits) {
        3 -> intArrayOf(44100, 48000, 32000)[rateIndex]
        2 -> intArrayOf(22050, 24000, 16000)[rateIndex]
        else -> intArrayOf(11025, 12000, 8000)[rateIndex]
    }
    val padding = (h ushr 9) and 1
    val channels = if (((h ushr 6) and 3) == 3) 1 else 2
    val length = (if (v1) 144 else 72) * bitrate / rate + padding
    return Mp3Header(v1, bitrate, rate, channels, length, if (v1) 1152 else 576, bitrateIndex)
}

/** What the bytes of a header must have in common for the frames to be of one stream: the version, the layer and the rate. */
private const val MP3_SAME_STREAM = 0xFFFE0C00.toInt()

/** The frames of an MP3 file: where each one is and how long. [tagLength] is what the ID3 tag at the start takes (0 for none). [vbr] is true when the bit rate changes. */
class Mp3Layout(
    val tagLength: Long,
    val offsets: LongArray,
    val lengths: IntArray,
    val sampleRate: Int,
    val samplesPerFrame: Int,
    val channels: Int,
    val firstHeader: Int,
    val vbr: Boolean
) {
    val count: Int get() = offsets.size

    val durationMs: Long get() = Math.round(count.toDouble() * samplesPerFrame * 1000.0 / sampleRate)

    /** The number of the frame that a time falls at (the nearest border; [count] for the end). */
    fun frameAt(ms: Long): Int = Math.round(ms.coerceAtLeast(0L) * sampleRate / 1000.0 / samplesPerFrame).toInt().coerceIn(0, count)

    /** The time at which frame [i] starts. */
    fun timeOf(i: Int): Long = Math.round(i.toDouble() * samplesPerFrame * 1000.0 / sampleRate)
}

/** Reads a file by bytes with a block in memory, so that looking at one byte after the other does not ask the system each time. */
private class ByteWalker(private val f: RandomAccessFile) {
    val length: Long = f.length()
    private val block = ByteArray(BLOCK)
    private var blockStart = -1L
    private var blockLength = 0

    fun u8(pos: Long): Int {
        if (pos < 0L || pos >= length) return -1
        if (pos < blockStart || pos >= blockStart + blockLength) {
            blockStart = pos - pos % BLOCK
            f.seek(blockStart)
            var got = 0
            while (got < BLOCK) {
                val n = f.read(block, got, BLOCK - got)
                if (n < 0) break
                got += n
            }
            blockLength = got
            if (pos >= blockStart + blockLength) return -1
        }
        return block[(pos - blockStart).toInt()].toInt() and 0xFF
    }

    /** The four bytes at [pos] as one number; -1 when the file ends before them. */
    fun header(pos: Long): Int {
        val a = u8(pos)
        val b = u8(pos + 1)
        val c = u8(pos + 2)
        val d = u8(pos + 3)
        if (a < 0 || b < 0 || c < 0 || d < 0) return -1
        return (a shl 24) or (b shl 16) or (c shl 8) or d
    }

    companion object {
        const val BLOCK = 64 * 1024
    }
}

/** How far a frame is looked for past what is not one: more than this of junk and the rest of the file is taken to be no sound. */
private const val MP3_SEARCH_BYTES = 256 * 1024

/**
 * True when a frame stands at [pos] and, as far as the file goes, up to two frames after it are frames of the same stream too ([same] says which stream, or null
 * when the first frame is to tell). A frame that is cut off by the end of the file does not count, unless a whole one came before it.
 */
private fun isFrameRun(w: ByteWalker, pos: Long, end: Long, same: Int?): Boolean {
    var p = pos
    var ref = same
    var checked = 0
    while (checked < 3) {
        if (p + 4L > end) return checked > 0
        val h = w.header(p)
        val parsed = parseMp3Header(h) ?: return false
        val kind = h and MP3_SAME_STREAM
        if (ref == null) ref = kind else if (kind != ref) return false
        if (p + parsed.length > end) return checked > 0
        p += parsed.length
        checked++
        if (p >= end) return true
    }
    return true
}

/** The place of the next frame at or after [from] (and before [end]), or null when there is none within [MP3_SEARCH_BYTES]. */
private fun findFrame(w: ByteWalker, from: Long, end: Long, same: Int?): Long? {
    var p = from
    val limit = minOf(end - 4L, from + MP3_SEARCH_BYTES)
    while (p <= limit) {
        // The first byte of every header is 0xFF: the quick test before the real one.
        if (w.u8(p) == 0xFF && isFrameRun(w, p, end, same)) return p
        p++
    }
    return null
}

/** How long the ID3v2 tags at the start of the file are (several may follow one another), 0 when there is none. */
private fun id3Length(w: ByteWalker): Long {
    var pos = 0L
    for (round in 0 until 8) {
        if (w.u8(pos) != 'I'.code || w.u8(pos + 1) != 'D'.code || w.u8(pos + 2) != '3'.code) break
        val flags = w.u8(pos + 5)
        var size = 0L
        var ok = true
        for (i in 6..9) {
            val b = w.u8(pos + i)
            if (b < 0 || b >= 0x80) ok = false
            size = (size shl 7) or (b and 0x7F).toLong()
        }
        if (!ok) break
        pos += 10L + size + (if (flags and 0x10 != 0) 10L else 0L)
        if (pos > w.length) return w.length
    }
    return pos
}

/** The side information of a frame: what stands between its header and the data (and where a Xing or Info mark sits). */
private fun sideInfoLength(h: Mp3Header): Int = if (h.v1) (if (h.channels == 1) 17 else 32) else (if (h.channels == 1) 9 else 17)

private fun isMarkAt(w: ByteWalker, pos: Long, word: String): Boolean {
    for (i in word.indices) if (w.u8(pos + i) != word[i].code) return false
    return true
}

/**
 * Finds the frames of the MP3 file. The ID3 tag at the start, a tag of ID3v1 at the end, the frame that holds a Xing or Info mark (it says how long the file is, and
 * for a piece of the file it would be wrong) and whatever is not a frame are not among them. Null when the file has no frames of Layer III in a row.
 */
fun scanMp3(file: File): Mp3Layout? = RandomAccessFile(file, "r").use { f ->
    val w = ByteWalker(f)
    val tag = id3Length(w)
    var end = w.length
    if (end - 128L >= tag && isMarkAt(w, end - 128L, "TAG")) end -= 128L
    var pos = findFrame(w, tag, end, null) ?: return@use null
    val firstHeader = w.header(pos)
    val first = parseMp3Header(firstHeader) ?: return@use null
    val same = firstHeader and MP3_SAME_STREAM
    var offsets = LongArray(1024)
    var lengths = IntArray(1024)
    var n = 0
    var vbr = false
    while (pos + 4L <= end) {
        val h = w.header(pos)
        val p = parseMp3Header(h)
        if (p != null && (h and MP3_SAME_STREAM) == same && pos + p.length <= end) {
            if (n == 0) {
                // A frame that carries a mark of Xing, Info or VBRI is the description of the file, not sound.
                val at = pos + 4L + sideInfoLength(p)
                val mark = isMarkAt(w, at, "Xing") || isMarkAt(w, at, "Info") || isMarkAt(w, pos + 36L, "VBRI")
                if (mark) {
                    pos += p.length
                    continue
                }
            }
            if (p.bitrateIndex != first.bitrateIndex) vbr = true
            if (n == offsets.size) {
                offsets = offsets.copyOf(n * 2)
                lengths = lengths.copyOf(n * 2)
            }
            offsets[n] = pos
            lengths[n] = p.length
            n++
            pos += p.length
        } else {
            pos = findFrame(w, pos + 1L, end, same) ?: break
        }
    }
    if (n == 0) return@use null
    Mp3Layout(tag, offsets.copyOf(n), lengths.copyOf(n), first.sampleRate, first.samples, first.channels, firstHeader, vbr)
}

private fun put32(b: ByteArray, at: Int, v: Long) {
    b[at] = (v ushr 24).toByte()
    b[at + 1] = (v ushr 16).toByte()
    b[at + 2] = (v ushr 8).toByte()
    b[at + 3] = v.toByte()
}

/**
 * A frame that tells players how long a piece is: "Info" for a file of one bit rate, "Xing" (with a table for seeking) for a file whose bit rate changes. It is a
 * silent frame as far as any player is concerned. [frames] are the frames of sound that follow and [bytes] how long they are together; null when the frame of
 * this stream is too small to hold the mark.
 */
internal fun infoFrame(firstHeader: Int, frames: Int, bytes: Long, vbr: Boolean, toc: ByteArray?): ByteArray? {
    // The frame is written without a check sum and without padding, so that its place for the mark is where it is expected.
    val header = (firstHeader or 0x10000) and (1 shl 9).inv()
    val p = parseMp3Header(header) ?: return null
    val at = 4 + sideInfoLength(p)
    val withToc = toc != null && toc.size == 100
    val need = at + 4 + 4 + 4 + 4 + (if (withToc) 100 else 0)
    if (p.length < need) return null
    val out = ByteArray(p.length)
    put32(out, 0, header.toLong() and 0xFFFFFFFFL)
    val word = if (vbr) "Xing" else "Info"
    for (i in 0 until 4) out[at + i] = word[i].code.toByte()
    put32(out, at + 4, if (withToc) 7L else 3L)
    put32(out, at + 8, frames.toLong())
    put32(out, at + 12, bytes + p.length)
    if (withToc && toc != null) System.arraycopy(toc, 0, out, at + 16, 100)
    return out
}

/** The frames of an ID3 tag that speak of times or places in the whole song: in a piece of it they would be wrong. */
private val WHOLE_SONG_FRAMES = setOf("TLEN", "MLLT", "ETCO", "SYLT", "SYTC", "SEEK", "ASPI", "POSS")

/**
 * The tag to put in front of a piece when the one of the song says things about the whole song (its length above all, which players would show for the piece):
 * the tag without them, and where the old one ends. Null when the tag of the song can be copied as it is (also when it cannot be taken apart).
 */
private fun pieceTag(f: RandomAccessFile, tagLength: Long): Pair<ByteArray, Long>? = try {
    val found = readLeadingId3(f)
    if (found == null || found.end > tagLength || found.tag.frames.none { it.id in WHOLE_SONG_FRAMES }) {
        null
    } else {
        found.tag.frames.removeAll { it.id in WHOLE_SONG_FRAMES }
        Pair(if (found.tag.frames.isEmpty()) ByteArray(0) else buildId3(found.tag), found.end)
    }
} catch (e: Exception) {
    null
}

/**
 * Writes the piece of the MP3 file from [startMs] to [endMs] to [out]: the ID3 tag of the file (without what speaks of the whole song), a frame that says how long the piece is, and the frames
 * themselves, copied as they are. The piece starts and ends at the borders of frames. Returns how many frames of sound were written (0 when the piece
 * holds none, and then nothing is written).
 */
fun cutMp3(file: File, layout: Mp3Layout, startMs: Long, endMs: Long, out: OutputStream): Int {
    val from = layout.frameAt(startMs)
    val to = layout.frameAt(endMs)
    if (to <= from) return 0
    val frames = to - from
    var bytes = 0L
    for (i in from until to) bytes += layout.lengths[i]
    var toc: ByteArray? = null
    if (layout.vbr) {
        val t = ByteArray(100)
        var before = 0L
        var next = 0
        for (i in from until to) {
            // The entry k of the table says where in the piece the frame at k per cent of it begins, in 256ths of its length.
            while (next < 100 && (i - from).toLong() * 100L >= next.toLong() * frames) {
                t[next] = minOf(255L, (before * 256L) / maxOf(1L, bytes)).toByte()
                next++
            }
            before += layout.lengths[i]
        }
        while (next < 100) {
            t[next] = 255.toByte()
            next++
        }
        toc = t
    }
    val info = infoFrame(layout.firstHeader, frames, bytes, layout.vbr, toc)
    RandomAccessFile(file, "r").use { f ->
        val own = pieceTag(f, layout.tagLength)
        if (own != null) out.write(own.first)
        copyRange(f, own?.second ?: 0L, layout.tagLength, out)
        if (info != null) out.write(info)
        // Frames that lie one after the other are copied in one piece.
        var i = from
        while (i < to) {
            val start = layout.offsets[i]
            var stop = start + layout.lengths[i]
            var j = i + 1
            while (j < to && layout.offsets[j] == stop) {
                stop += layout.lengths[j]
                j++
            }
            copyRange(f, start, stop, out)
            i = j
        }
    }
    return frames
}

// ---- WAV

/** What the header of a WAV file says: the way the samples are written, and where they are. [format] is 1 for whole numbers and 3 for floating point. */
class WavInfo(
    val format: Int,
    val channels: Int,
    val sampleRate: Int,
    val bits: Int,
    val blockAlign: Int,
    val formatChunk: ByteArray,
    val dataStart: Long,
    val dataLength: Long
) {
    /** How many samples each channel has. */
    val frames: Long get() = dataLength / blockAlign

    val durationMs: Long get() = Math.round(frames * 1000.0 / sampleRate)

    /** The number of the sample frame at [ms]. */
    fun frameAt(ms: Long): Long = Math.round(ms.coerceAtLeast(0L) * sampleRate / 1000.0).coerceIn(0L, frames)
}

private fun readLe16(f: RandomAccessFile): Int {
    val a = f.read()
    val b = f.read()
    if (a < 0 || b < 0) throw java.io.EOFException()
    return a or (b shl 8)
}

private fun readLe32(f: RandomAccessFile): Long = readLe16(f).toLong() or (readLe16(f).toLong() shl 16)

/** Reads the header of a WAV file of samples that are whole numbers (8, 16, 24 or 32 bits) or 32-bit floating point numbers; null for any other file. */
fun scanWav(file: File): WavInfo? = try {
    RandomAccessFile(file, "r").use { f ->
        val length = f.length()
        val head = ByteArray(12)
        if (f.read(head) != 12) return@use null
        if (String(head, 0, 4, Charsets.ISO_8859_1) != "RIFF" || String(head, 8, 4, Charsets.ISO_8859_1) != "WAVE") return@use null
        var chunk: ByteArray? = null
        var pos = 12L
        var info: WavInfo? = null
        while (pos + 8L <= length) {
            f.seek(pos)
            val id = ByteArray(4)
            f.readFully(id)
            val size = readLe32(f)
            val body = pos + 8L
            val name = String(id, Charsets.ISO_8859_1)
            if (name == "fmt " && size >= 16L && size < 4096L) {
                val c = ByteArray(size.toInt())
                f.readFully(c)
                chunk = c
            } else if (name == "data") {
                val c = chunk ?: return@use null
                var tag = (c[0].toInt() and 0xFF) or ((c[1].toInt() and 0xFF) shl 8)
                // A format that says "extensible" names the real one in the first two bytes of its sub-format.
                if (tag == 0xFFFE && c.size >= 26) tag = (c[24].toInt() and 0xFF) or ((c[25].toInt() and 0xFF) shl 8)
                val channels = (c[2].toInt() and 0xFF) or ((c[3].toInt() and 0xFF) shl 8)
                val rate = (c[4].toLong() and 0xFF or ((c[5].toLong() and 0xFF) shl 8) or ((c[6].toLong() and 0xFF) shl 16) or ((c[7].toLong() and 0xFF) shl 24)).toInt()
                val align = (c[12].toInt() and 0xFF) or ((c[13].toInt() and 0xFF) shl 8)
                val bits = (c[14].toInt() and 0xFF) or ((c[15].toInt() and 0xFF) shl 8)
                val okBits = if (tag == 1) bits == 8 || bits == 16 || bits == 24 || bits == 32 else tag == 3 && bits == 32
                if (!okBits || channels < 1 || rate < 1 || align != channels * (bits / 8)) return@use null
                // A size that runs past the end of the file (a file that was still being written) is the rest of the file.
                val available = length - body
                val dataLength = if (size == 0L || size > available) available else size
                info = WavInfo(tag, channels, rate, bits, align, c, body, dataLength - dataLength % align)
                break
            }
            pos = body + size + (size and 1L)
        }
        info
    }
} catch (e: java.io.IOException) {
    null
}

/** The size of one sample's loudness, 0 to 1, at [at] of [b]. */
private fun sampleLevel(b: ByteArray, at: Int, info: WavInfo): Float = when {
    info.format == 3 -> java.lang.Float.intBitsToFloat(
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)
    )
    info.bits == 8 -> ((b[at].toInt() and 0xFF) - 128) / 128f
    info.bits == 16 -> ((b[at].toInt() and 0xFF) or (b[at + 1].toInt() shl 8)) / 32768f
    info.bits == 24 -> ((b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or (b[at + 2].toInt() shl 16)) / 8388608f
    else -> ((b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or ((b[at + 2].toInt() and 0xFF) shl 16) or (b[at + 3].toInt() shl 24)) / 2147483648f
}

/** Writes the sample at [at] of [b] again, [gain] times as loud. */
private fun scaleSample(b: ByteArray, at: Int, info: WavInfo, gain: Float) {
    when {
        info.format == 3 -> {
            val v = java.lang.Float.floatToRawIntBits(sampleLevel(b, at, info) * gain)
            b[at] = v.toByte()
            b[at + 1] = (v shr 8).toByte()
            b[at + 2] = (v shr 16).toByte()
            b[at + 3] = (v shr 24).toByte()
        }
        info.bits == 8 -> {
            val v = Math.round(((b[at].toInt() and 0xFF) - 128) * gain).coerceIn(-128, 127) + 128
            b[at] = v.toByte()
        }
        info.bits == 16 -> {
            val v = Math.round(((b[at].toInt() and 0xFF) or (b[at + 1].toInt() shl 8)) * gain).coerceIn(-32768, 32767)
            b[at] = v.toByte()
            b[at + 1] = (v shr 8).toByte()
        }
        info.bits == 24 -> {
            val v = Math.round(((b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or (b[at + 2].toInt() shl 16)) * gain.toDouble()).toInt().coerceIn(-8388608, 8388607)
            b[at] = v.toByte()
            b[at + 1] = (v shr 8).toByte()
            b[at + 2] = (v shr 16).toByte()
        }
        else -> {
            val raw = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or ((b[at + 2].toInt() and 0xFF) shl 16) or (b[at + 3].toInt() shl 24)
            val v = Math.round(raw * gain.toDouble()).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
            b[at] = v.toByte()
            b[at + 1] = (v shr 8).toByte()
            b[at + 2] = (v shr 16).toByte()
            b[at + 3] = (v shr 24).toByte()
        }
    }
}

/** The loudness of a WAV file in [buckets] steps (see [PeakBuilder]); the loudest channel counts. */
fun wavPeaks(file: File, info: WavInfo, buckets: Int): FloatArray {
    val builder = PeakBuilder(buckets, info.frames)
    RandomAccessFile(file, "r").use { f ->
        f.seek(info.dataStart)
        val chunkFrames = 8192
        val buf = ByteArray(chunkFrames * info.blockAlign)
        var left = info.frames
        val bytesPer = info.bits / 8
        while (left > 0L) {
            val want = minOf(left, chunkFrames.toLong()).toInt()
            f.readFully(buf, 0, want * info.blockAlign)
            for (i in 0 until want) {
                var top = 0f
                for (c in 0 until info.channels) {
                    val v = sampleLevel(buf, i * info.blockAlign + c * bytesPer, info)
                    val a = if (v < 0f) -v else v
                    if (a > top) top = a
                }
                builder.add(top)
            }
            left -= want
        }
    }
    return builder.result()
}

/**
 * Writes the piece of the WAV file from [startMs] to [endMs] to [out] as a WAV file of its own: the samples are copied, and the piece fades in over [fadeInMs] and
 * out over [fadeOutMs] when they are above 0. Returns how many sample frames were written (0 when the piece holds none, and then nothing is written).
 */
fun cutWav(file: File, info: WavInfo, startMs: Long, endMs: Long, fadeInMs: Long, fadeOutMs: Long, out: OutputStream): Long {
    val from = info.frameAt(startMs)
    val to = info.frameAt(endMs)
    if (to <= from) return 0L
    val count = to - from
    val dataBytes = count * info.blockAlign
    val fmtPadded = info.formatChunk.size + (info.formatChunk.size and 1)
    val riffSize = 4L + 8L + fmtPadded + 8L + dataBytes + (dataBytes and 1L)
    if (riffSize > 0xFFFFFFFFL) return 0L
    val head = ByteArray(12 + 8 + fmtPadded + 8)
    fun text(at: Int, s: String) { for (i in s.indices) head[at + i] = s[i].code.toByte() }
    fun le32(at: Int, v: Long) { for (i in 0 until 4) head[at + i] = (v ushr (8 * i)).toByte() }
    text(0, "RIFF")
    le32(4, riffSize)
    text(8, "WAVE")
    text(12, "fmt ")
    le32(16, info.formatChunk.size.toLong())
    System.arraycopy(info.formatChunk, 0, head, 20, info.formatChunk.size)
    text(20 + fmtPadded, "data")
    le32(24 + fmtPadded, dataBytes)
    out.write(head)

    val fadeIn = Math.round(fadeInMs.coerceAtLeast(0L) * info.sampleRate / 1000.0)
    val fadeOut = Math.round(fadeOutMs.coerceAtLeast(0L) * info.sampleRate / 1000.0)
    val chunkFrames = 8192
    val buf = ByteArray(chunkFrames * info.blockAlign)
    val bytesPer = info.bits / 8
    RandomAccessFile(file, "r").use { f ->
        f.seek(info.dataStart + from * info.blockAlign)
        var done = 0L
        while (done < count) {
            val want = minOf(count - done, chunkFrames.toLong()).toInt()
            f.readFully(buf, 0, want * info.blockAlign)
            if (fadeIn > 0L || fadeOut > 0L) {
                for (i in 0 until want) {
                    val g = fadeGain(done + i, count, fadeIn, fadeOut)
                    if (g >= 1f) continue
                    for (c in 0 until info.channels) scaleSample(buf, i * info.blockAlign + c * bytesPer, info, g)
                }
            }
            out.write(buf, 0, want * info.blockAlign)
            done += want
        }
    }
    // A chunk is padded to an even length.
    if (dataBytes and 1L == 1L) out.write(0)
    return count
}
