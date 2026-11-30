package app.fileviewer

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/*
 * Reading and changing the tags of audio files: title, artist, album, year, track, genre, cover and the rest. Nothing here
 * knows about Android (files are java.io.File), so the unit tests (app/src/test) run it directly. Every format has a file of
 * its own: Id3.kt (MP3 and anything else that carries ID3), Mp4Tags.kt (M4A), FlacTags.kt, OggTags.kt (Vorbis and Opus) and
 * RiffTags.kt (WAV).
 *
 * The rules that all of them follow:
 * - Only what the person changed is written. A field that was not touched stays exactly as the file has it, and so does
 *   everything this code does not know about (other frames, comments and atoms, pictures of other kinds).
 * - The sound is never touched: the new file holds the same audio bytes as the old one. [audioDigest] is the proof.
 * - The result goes into a new file. The caller replaces the old file only when the new one is complete and has been checked.
 */

/** The kinds of audio file whose tags can be read and written. */
enum class AudioFormat { MP3, M4A, FLAC, OGG, OPUS, WAV, UNKNOWN }

/** The text fields of a recording. A track or a disc number and the number of tracks or discs on the album are separate fields. */
enum class TagField { TITLE, ARTIST, ALBUM, ALBUM_ARTIST, YEAR, TRACK, TRACK_TOTAL, DISC, DISC_TOTAL, GENRE, COMPOSER, COMMENT, LYRICS }

/** A picture that belongs to a recording: [mime] is "image/jpeg" or "image/png". */
class TagCover(val data: ByteArray, val mime: String)

/** What a file carries: its [format], the [fields] that have a value, and the [cover]. [fromOldTag] is true when only an ID3v1 tag was there. */
class TagData(
    val format: AudioFormat,
    val fields: Map<TagField, String>,
    val cover: TagCover?,
    val fromOldTag: Boolean = false
) {
    fun text(field: TagField): String = fields[field] ?: ""
}

/** What to do with the cover. */
sealed class CoverChange {
    /** Leave the pictures of the file as they are. */
    object Keep : CoverChange()

    /** Take the cover away. */
    object Remove : CoverChange()

    /** Put [cover] in place of the cover the file has (or add it). */
    class Replace(val cover: TagCover) : CoverChange()
}

/**
 * A change of tags: [fields] holds the fields that were changed with their new text (an empty text takes the field away); the
 * fields that are not in it are not touched. [cover] says what happens to the picture.
 */
class TagEdit(val fields: Map<TagField, String>, val cover: CoverChange = CoverChange.Keep) {
    fun isEmpty(): Boolean = fields.isEmpty() && cover is CoverChange.Keep
}

/** Why a file could not be read or changed. */
enum class TagProblem {
    /** Not an audio file this code knows. */
    NOT_AUDIO,

    /** A kind of file that is known, but this variant of it cannot be changed safely (a fragmented MP4, an Ogg that is not Vorbis or Opus, a WAV over 4 GB). */
    UNSUPPORTED,

    /** The structure of the file is broken, so changing it could make it worse. */
    DAMAGED,

    /** A tag or a picture that is too big to be handled. */
    TOO_BIG
}

class TagException(val problem: TagProblem, message: String) : Exception(message)

/** The fields each format can hold. A WAV file has no place for the composer, the lyrics, the disc or the artist of the album. */
fun supportedFields(format: AudioFormat): Set<TagField> = when (format) {
    AudioFormat.UNKNOWN -> emptySet()
    AudioFormat.WAV -> setOf(
        TagField.TITLE, TagField.ARTIST, TagField.ALBUM, TagField.YEAR, TagField.TRACK, TagField.GENRE, TagField.COMMENT
    )
    else -> TagField.entries.toSet()
}

/** Whether a picture can be put into a file of this format. */
fun supportsCover(format: AudioFormat): Boolean = format != AudioFormat.UNKNOWN && format != AudioFormat.WAV

/** A tag or a picture bigger than this is refused: it is far beyond anything a real file has, and it would have to fit in memory. */
internal const val MAX_TAG_BYTES = 48 * 1024 * 1024

/** How a format reads, writes and checks files. */
internal interface TagCodec {
    fun read(file: File): TagData

    /** Writes the file [target] as [source] with [edit] applied. */
    fun write(source: File, target: File, edit: TagEdit)

    /** A fingerprint of the sound of the file: the same for two files that hold the same audio, whatever their tags are. */
    fun digest(file: File): String
}

private fun codecFor(format: AudioFormat): TagCodec = when (format) {
    AudioFormat.MP3 -> Id3Codec
    AudioFormat.M4A -> Mp4Codec
    AudioFormat.FLAC -> FlacCodec
    AudioFormat.OGG, AudioFormat.OPUS -> OggCodec
    AudioFormat.WAV -> RiffCodec
    AudioFormat.UNKNOWN -> throw TagException(TagProblem.NOT_AUDIO, "not an audio file")
}

/** The extensions that make an MP3 of a file whose first bytes say nothing: a stream of audio frames that carries ID3. */
private val ID3_EXTENSIONS = setOf("mp3", "mp2", "aac")

/**
 * What kind of audio file this is, from its first bytes. The [name] decides only for a file whose beginning says nothing
 * (an MP3 that starts with junk before its first frame).
 */
fun detectFormat(file: File, name: String = file.name): AudioFormat {
    val ext = name.substringAfterLast('.', "").lowercase()
    try {
        RandomAccessFile(file, "r").use { f ->
            val size = f.length()
            var start = 0L
            var head = readUpTo(f, 0L, 64)
            // An ID3 tag at the start comes in front of an MP3, but also of a FLAC file: what follows the tag tells them apart.
            if (head.size >= 10 && head.ascii(0, 3) == "ID3" && isSyncSafe(head, 6)) {
                // The footer flag means something in version 2.4 only (the same rule as in readLeadingId3).
                val footer = u8(head, 3) == 4 && (head[5].toInt() and 0x10) != 0
                val tag = 10L + syncSafe(head, 6) + (if (footer) 10 else 0)
                if (tag < size) {
                    start = tag
                    head = readUpTo(f, start, 64)
                }
            }
            if (head.size >= 4 && head.ascii(0, 4) == "fLaC") return AudioFormat.FLAC
            if (start > 0L) return AudioFormat.MP3
            if (head.size >= 12 && head.ascii(0, 4) == "RIFF" && head.ascii(8, 4) == "WAVE") return AudioFormat.WAV
            if (head.size >= 8 && head.ascii(4, 4) == "ftyp") return AudioFormat.M4A
            if (head.size >= 4 && head.ascii(0, 4) == "OggS") return oggFormat(f)
            if (head.size >= 2 && u8(head, 0) == 0xFF && (u8(head, 1) and 0xE0) == 0xE0) return AudioFormat.MP3
        }
    } catch (e: java.io.IOException) {
        throw TagException(TagProblem.DAMAGED, "cannot read the file: " + e.message)
    }
    return if (ext in ID3_EXTENSIONS) AudioFormat.MP3 else AudioFormat.UNKNOWN
}

/** Reads the tags of [file]. */
fun readTags(file: File, name: String = file.name): TagData = codecFor(detectFormat(file, name)).read(file)

/** Writes [target] as [source] with [edit] applied; returns the format. The two files must not be the same. */
fun writeTags(source: File, target: File, edit: TagEdit, name: String = source.name): AudioFormat {
    val format = detectFormat(source, name)
    codecFor(format).write(source, target, edit)
    return format
}

/** The fingerprint of the sound of [file] (see [TagCodec.digest]). */
fun audioDigest(file: File, name: String = file.name): String = codecFor(detectFormat(file, name)).digest(file)

/* ---------- Bytes ---------- */

internal fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF

internal fun be16(b: ByteArray, i: Int): Int = (u8(b, i) shl 8) or u8(b, i + 1)

internal fun be32(b: ByteArray, i: Int): Long =
    (u8(b, i).toLong() shl 24) or (u8(b, i + 1).toLong() shl 16) or (u8(b, i + 2).toLong() shl 8) or u8(b, i + 3).toLong()

internal fun be64(b: ByteArray, i: Int): Long = (be32(b, i) shl 32) or be32(b, i + 4)

internal fun le16(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)

internal fun le32(b: ByteArray, i: Int): Long =
    u8(b, i).toLong() or (u8(b, i + 1).toLong() shl 8) or (u8(b, i + 2).toLong() shl 16) or (u8(b, i + 3).toLong() shl 24)

internal fun le64(b: ByteArray, i: Int): Long = le32(b, i) or (le32(b, i + 4) shl 32)

/** [n] bytes from [i] as characters (one byte, one character): for the names and signatures that are plain ASCII. */
internal fun ByteArray.ascii(i: Int, n: Int): String {
    val sb = StringBuilder(n)
    for (k in i until i + n) sb.append((this[k].toInt() and 0xFF).toChar())
    return sb.toString()
}

/** The four bytes of a name such as "moov" or "TIT2". */
internal fun nameBytes(name: String): ByteArray = ByteArray(name.length) { name[it].code.toByte() }

/** A sync-safe number: 7 bits of each of the four bytes (ID3 uses it for sizes, so that a size never looks like the start of an MPEG frame). */
internal fun isSyncSafe(b: ByteArray, i: Int): Boolean = (0 until 4).all { (b[i + it].toInt() and 0x80) == 0 }

internal fun syncSafe(b: ByteArray, i: Int): Long =
    (u8(b, i).toLong() shl 21) or (u8(b, i + 1).toLong() shl 14) or (u8(b, i + 2).toLong() shl 7) or u8(b, i + 3).toLong()

/** A growing buffer of bytes with the writes that the formats need. */
internal class Buf {
    private val s = ByteArrayOutputStream()

    val size: Int get() = s.size()

    fun u8(v: Int): Buf { s.write(v and 0xFF); return this }

    fun be16(v: Int): Buf { u8(v shr 8); return u8(v) }

    fun be32(v: Long): Buf { u8((v shr 24).toInt()); u8((v shr 16).toInt()); u8((v shr 8).toInt()); return u8(v.toInt()) }

    fun be64(v: Long): Buf { be32(v ushr 32); return be32(v and 0xFFFFFFFFL) }

    fun le16(v: Int): Buf { u8(v); return u8(v shr 8) }

    fun le32(v: Long): Buf { u8(v.toInt()); u8((v shr 8).toInt()); u8((v shr 16).toInt()); return u8((v shr 24).toInt()) }

    fun le64(v: Long): Buf { le32(v and 0xFFFFFFFFL); return le32(v ushr 32) }

    fun syncSafe(v: Long): Buf { u8((v shr 21).toInt() and 0x7F); u8((v shr 14).toInt() and 0x7F); u8((v shr 7).toInt() and 0x7F); return u8(v.toInt() and 0x7F) }

    fun bytes(b: ByteArray): Buf { s.write(b, 0, b.size); return this }

    fun bytes(b: ByteArray, from: Int, to: Int): Buf { s.write(b, from, to - from); return this }

    fun ascii(text: String): Buf { for (c in text) s.write(c.code and 0xFF); return this }

    fun zeros(n: Int): Buf { for (i in 0 until n) s.write(0); return this }

    fun toByteArray(): ByteArray = s.toByteArray()
}

/* ---------- Files ---------- */

/** Up to [n] bytes of [f] from [pos]: fewer at the end of the file. */
internal fun readUpTo(f: RandomAccessFile, pos: Long, n: Int): ByteArray {
    val left = f.length() - pos
    if (left <= 0L) return ByteArray(0)
    val b = ByteArray(minOf(n.toLong(), left).toInt())
    f.seek(pos)
    f.readFully(b)
    return b
}

/** Exactly [n] bytes of [f] from [pos]; a file that is too short is damaged. */
internal fun readExactly(f: RandomAccessFile, pos: Long, n: Int): ByteArray {
    if (n < 0 || pos < 0L || pos + n > f.length()) throw TagException(TagProblem.DAMAGED, "the file ends too early")
    val b = ByteArray(n)
    f.seek(pos)
    f.readFully(b)
    return b
}

/** Copies the bytes [from] until [to] of [src] to [out]. */
internal fun copyRange(src: RandomAccessFile, from: Long, to: Long, out: OutputStream) {
    if (from > to || to > src.length()) throw TagException(TagProblem.DAMAGED, "the file ends too early")
    val buf = ByteArray(64 * 1024)
    var pos = from
    src.seek(from)
    while (pos < to) {
        val n = src.read(buf, 0, minOf(buf.size.toLong(), to - pos).toInt())
        if (n <= 0) throw TagException(TagProblem.DAMAGED, "the file ends too early")
        out.write(buf, 0, n)
        pos += n
    }
}

/** The SHA-256 of the given parts of [f] one after the other, as hex. */
internal fun digestRanges(f: RandomAccessFile, ranges: List<LongArray>): String {
    val md = MessageDigest.getInstance("SHA-256")
    val buf = ByteArray(64 * 1024)
    for (r in ranges) {
        var pos = r[0]
        val end = r[1]
        if (pos > end || end > f.length()) throw TagException(TagProblem.DAMAGED, "the file ends too early")
        f.seek(pos)
        while (pos < end) {
            val n = f.read(buf, 0, minOf(buf.size.toLong(), end - pos).toInt())
            if (n <= 0) throw TagException(TagProblem.DAMAGED, "the file ends too early")
            md.update(buf, 0, n)
            pos += n
        }
    }
    return hex(md.digest())
}

internal fun hex(b: ByteArray): String {
    val digits = "0123456789abcdef"
    val sb = StringBuilder(b.size * 2)
    for (x in b) {
        sb.append(digits[(x.toInt() shr 4) and 15]).append(digits[x.toInt() and 15])
    }
    return sb.toString()
}

/** Runs [body] with [source] opened for reading and [target] for writing; an unfinished [target] is deleted when [body] fails. */
internal fun <T> rewrite(source: File, target: File, body: (RandomAccessFile, OutputStream) -> T): T {
    // Opening the target empties it: when it is the file that is read, nothing is left to read (and the target must not be deleted below).
    require(source.canonicalFile != target.canonicalFile) { "the file to write is the file to read" }
    var done = false
    try {
        val result = RandomAccessFile(source, "r").use { src ->
            java.io.BufferedOutputStream(java.io.FileOutputStream(target), 64 * 1024).use { out -> body(src, out) }
        }
        done = true
        return result
    } finally {
        if (!done) target.delete()
    }
}

/* ---------- Base64 (the Ogg formats keep a picture as text) ---------- */

private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

/** The value of each Base64 character (-1 for the others). */
private val B64_VALUE = IntArray(128) { -1 }.also { t -> for (i in B64.indices) t[B64[i].code] = i }

internal fun base64Encode(data: ByteArray): String {
    val sb = StringBuilder((data.size + 2) / 3 * 4)
    var i = 0
    while (i < data.size) {
        val b0 = u8(data, i)
        val b1 = if (i + 1 < data.size) u8(data, i + 1) else 0
        val b2 = if (i + 2 < data.size) u8(data, i + 2) else 0
        sb.append(B64[b0 shr 2])
        sb.append(B64[((b0 and 3) shl 4) or (b1 shr 4)])
        sb.append(if (i + 1 < data.size) B64[((b1 and 15) shl 2) or (b2 shr 6)] else '=')
        sb.append(if (i + 2 < data.size) B64[b2 and 63] else '=')
        i += 3
    }
    return sb.toString()
}

/** The bytes that [text] stands for, or null when it is not Base64. White space is ignored, the closing "=" are optional. */
internal fun base64Decode(text: String): ByteArray? {
    val out = ByteArrayOutputStream(text.length * 3 / 4)
    var acc = 0
    var bits = 0
    var pad = 0
    for (c in text) {
        if (c == ' ' || c == '\n' || c == '\r' || c == '\t') continue
        if (c == '=') {
            pad++
            continue
        }
        if (pad > 0) return null
        val v = if (c.code < 128) B64_VALUE[c.code] else -1
        if (v < 0) return null
        acc = (acc shl 6) or v
        bits += 6
        if (bits >= 8) {
            bits -= 8
            out.write((acc shr bits) and 0xFF)
        }
    }
    // A single leftover character cannot stand for a byte.
    if (bits >= 6) return null
    return out.toByteArray()
}

/* ---------- Pictures ---------- */

/** "image/jpeg" or "image/png" for the bytes of such a picture, null for anything else. */
fun imageMime(data: ByteArray): String? = when {
    data.size >= 3 && u8(data, 0) == 0xFF && u8(data, 1) == 0xD8 && u8(data, 2) == 0xFF -> "image/jpeg"
    data.size >= 8 && u8(data, 0) == 0x89 && data.ascii(1, 3) == "PNG" && u8(data, 4) == 0x0D && u8(data, 5) == 0x0A -> "image/png"
    else -> null
}

/** The width and height of a JPEG or PNG picture, or null when they cannot be found. */
fun imageSize(data: ByteArray): Pair<Int, Int>? {
    when (imageMime(data)) {
        "image/png" -> {
            if (data.size < 24) return null
            return Pair(be32(data, 16).toInt(), be32(data, 20).toInt())
        }
        "image/jpeg" -> {
            var i = 2
            while (i + 4 <= data.size) {
                if (u8(data, i) != 0xFF) {
                    i++
                    continue
                }
                val marker = u8(data, i + 1)
                // Fill bytes, and the markers that stand alone.
                if (marker == 0xFF) {
                    i++
                    continue
                }
                if (marker == 0x01 || marker in 0xD0..0xD9) {
                    i += 2
                    continue
                }
                val length = be16(data, i + 2)
                if (length < 2) return null
                val isFrame = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
                if (isFrame) {
                    if (i + 9 > data.size) return null
                    return Pair(be16(data, i + 7), be16(data, i + 5))
                }
                i += 2 + length
            }
            return null
        }
        else -> return null
    }
}
