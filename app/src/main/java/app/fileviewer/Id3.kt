package app.fileviewer

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/*
 * ID3 tags: MP3 files (and AAC streams, and anything else that has an ID3v2 tag in front of its sound). The tag is taken
 * apart into frames; the frames that are changed are replaced, all the others are written back as they were found. A tag of
 * version 2.3 stays 2.3 and 2.4 stays 2.4 (a file that has no tag gets 2.3, which the oldest players read too); 2.2 becomes
 * 2.3. The ID3v1 tag at the end of a file is never written: it cannot hold Unicode, and players that know ID3v2 prefer it.
 */

/** One frame: its four-letter [id], its header [flags] and the bytes after the header. */
internal class Id3Frame(val id: String, var flags: Int, var data: ByteArray)

/** A tag taken apart: its [version] (3 or 4) and its frames in the order they were found. [dropped] frames could not be kept. */
internal class Id3Tag(val version: Int, val frames: MutableList<Id3Frame>, val dropped: Int = 0) {
    fun find(id: String): Id3Frame? = frames.firstOrNull { it.id == id }
}

/** A tag found at the start of a file and the position where the sound begins. */
internal class Id3Found(val tag: Id3Tag, val end: Long)

private const val FLAG_UNSYNC = 0x80
private const val FLAG_EXTENDED = 0x40

/** Frame ids of ID3v2.2 and the frames of 2.3 that they became. A frame that is not here cannot be carried over to 2.3. */
private val V22_TO_V23 = mapOf(
    "BUF" to "RBUF", "CNT" to "PCNT", "COM" to "COMM", "CRA" to "AENC", "ETC" to "ETCO", "EQU" to "EQUA", "GEO" to "GEOB",
    "IPL" to "IPLS", "LNK" to "LINK", "MCI" to "MCDI", "MLL" to "MLLT", "PIC" to "APIC", "POP" to "POPM", "REV" to "RVRB",
    "RVA" to "RVAD", "SLT" to "SYLT", "STC" to "SYTC", "TAL" to "TALB", "TBP" to "TBPM", "TCM" to "TCOM", "TCO" to "TCON",
    "TCR" to "TCOP", "TDA" to "TDAT", "TDY" to "TDLY", "TEN" to "TENC", "TFT" to "TFLT", "TIM" to "TIME", "TKE" to "TKEY",
    "TLA" to "TLAN", "TLE" to "TLEN", "TMT" to "TMED", "TOA" to "TOPE", "TOF" to "TOFN", "TOL" to "TEXT", "TOR" to "TORY",
    "TOT" to "TOAL", "TP1" to "TPE1", "TP2" to "TPE2", "TP3" to "TPE3", "TP4" to "TPE4", "TPA" to "TPOS", "TPB" to "TPUB",
    "TRC" to "TSRC", "TRD" to "TRDA", "TRK" to "TRCK", "TSI" to "TSIZ", "TSS" to "TSSE", "TT1" to "TIT1", "TT2" to "TIT2",
    "TT3" to "TIT3", "TXT" to "TEXT", "TXX" to "TXXX", "TYE" to "TYER", "UFI" to "UFID", "ULT" to "USLT", "WAF" to "WOAF",
    "WAR" to "WOAR", "WAS" to "WOAS", "WCM" to "WCOM", "WCP" to "WCOP", "WPB" to "WPUB", "WXX" to "WXXX"
)

/** Undoes unsynchronisation: every 0xFF 0x00 stands for a lone 0xFF. */
internal fun deunsync(b: ByteArray): ByteArray {
    val out = ByteArrayOutputStream(b.size)
    var i = 0
    while (i < b.size) {
        val c = b[i].toInt()
        out.write(c)
        if (c == 0xFF.toByte().toInt() && i + 1 < b.size && b[i + 1].toInt() == 0) i += 2 else i++
    }
    return out.toByteArray()
}

private fun validFrameId(id: String): Boolean = id.isNotEmpty() && id.all { it in 'A'..'Z' || it in '0'..'9' }

/**
 * The ID3v2 tag at the start of [f], or null when the file does not start with one. Throws when the tag is there but cannot
 * be read safely (a version that this code does not know, or a size that does not fit the file).
 */
internal fun readLeadingId3(f: RandomAccessFile): Id3Found? {
    val head = readUpTo(f, 0L, 10)
    if (head.size < 10 || head.ascii(0, 3) != "ID3") return null
    val major = u8(head, 3)
    if (major < 2 || major > 4) throw TagException(TagProblem.UNSUPPORTED, "ID3v2." + major)
    if (!isSyncSafe(head, 6)) throw TagException(TagProblem.DAMAGED, "the size of the ID3 tag is not valid")
    val flags = u8(head, 5)
    val size = syncSafe(head, 6)
    val footer = major == 4 && (flags and 0x10) != 0
    val total = 10L + size + (if (footer) 10L else 0L)
    if (total > f.length()) throw TagException(TagProblem.DAMAGED, "the ID3 tag is longer than the file")
    if (size > MAX_TAG_BYTES) throw TagException(TagProblem.TOO_BIG, "the ID3 tag is too big")
    val body = readExactly(f, 10L, size.toInt())
    return Id3Found(parseId3Body(major, flags, body), total)
}

/** The frames in the [body] of a tag of version [major] whose header flags are [flags]. A tag of 2.2 comes out as 2.3. */
internal fun parseId3Body(major: Int, flags: Int, bodyIn: ByteArray): Id3Tag {
    var body = bodyIn
    if (major <= 3 && (flags and FLAG_UNSYNC) != 0) body = deunsync(body)
    var pos = 0
    if (major == 3 && (flags and FLAG_EXTENDED) != 0 && body.size >= 4) {
        pos = (4L + be32(body, 0)).coerceIn(0L, body.size.toLong()).toInt()
    }
    if (major == 4 && (flags and FLAG_EXTENDED) != 0 && body.size >= 4 && isSyncSafe(body, 0)) {
        pos = syncSafe(body, 0).coerceIn(0L, body.size.toLong()).toInt()
    }
    val frames = ArrayList<Id3Frame>()
    var dropped = 0
    if (major == 2) {
        while (pos + 6 <= body.size) {
            if (body[pos].toInt() == 0) break
            val id = body.ascii(pos, 3)
            if (!validFrameId(id)) break
            val size = (u8(body, pos + 3) shl 16) or (u8(body, pos + 4) shl 8) or u8(body, pos + 5)
            val start = pos + 6
            if (start + size > body.size) {
                dropped++
                break
            }
            val data = body.copyOfRange(start, start + size)
            val mapped = V22_TO_V23[id]
            if (mapped == null) {
                dropped++
            } else if (mapped == "APIC") {
                val converted = pictureOfV22(data)
                if (converted != null) frames.add(Id3Frame("APIC", 0, converted)) else dropped++
            } else {
                frames.add(Id3Frame(mapped, 0, data))
            }
            pos = start + size
        }
        return Id3Tag(3, frames, dropped)
    }
    val everyFrameUnsynced = major == 4 && (flags and FLAG_UNSYNC) != 0
    while (pos + 10 <= body.size) {
        if (body[pos].toInt() == 0) break
        val id = body.ascii(pos, 4)
        if (!validFrameId(id)) break
        val size = frameSize(body, pos, major)
        val start = pos + 10
        if (size < 0 || start.toLong() + size > body.size) {
            dropped++
            break
        }
        val frame = Id3Frame(id, be16(body, pos + 8), body.copyOfRange(start, start + size))
        normaliseFrame(frame, major, everyFrameUnsynced)
        frames.add(frame)
        pos = start + size
    }
    return Id3Tag(major, frames, dropped)
}

/**
 * The size of the frame whose header is at [pos]. In 2.4 it is sync-safe, but some programs write the plain number there;
 * when the sync-safe reading does not lead to another frame (or the end), the plain one is used.
 */
private fun frameSize(body: ByteArray, pos: Int, major: Int): Int {
    val plain = be32(body, pos + 4)
    if (major < 4) return if (plain > Int.MAX_VALUE) -1 else plain.toInt()
    val safe = if (isSyncSafe(body, pos + 4)) syncSafe(body, pos + 4) else -1L
    if (safe >= 0 && frameFollows(body, pos + 10 + safe)) return safe.toInt()
    if (plain <= Int.MAX_VALUE && frameFollows(body, pos + 10L + plain)) return plain.toInt()
    return if (safe >= 0) safe.toInt() else if (plain > Int.MAX_VALUE) -1 else plain.toInt()
}

/** True when a frame (or the end of the frames, or the padding) starts at [at]. */
private fun frameFollows(body: ByteArray, at: Long): Boolean {
    if (at == body.size.toLong()) return true
    if (at < 0 || at > body.size) return false
    if (body[at.toInt()].toInt() == 0) return true
    if (at + 4 > body.size) return false
    return validFrameId(body.ascii(at.toInt(), 4))
}

/**
 * Takes the processing off a frame that has any (unsynchronisation, a length in front, compression, a group byte), so that
 * its data is what it says. A frame that is encrypted, or whose data does not unpack, is left as it is, flags and all.
 */
private fun normaliseFrame(frame: Id3Frame, major: Int, everyFrameUnsynced: Boolean) {
    val flags = frame.flags
    var data = frame.data
    try {
        if (major == 4) {
            val grouping = (flags and 0x0040) != 0
            val compressed = (flags and 0x0008) != 0
            val encrypted = (flags and 0x0004) != 0
            val unsynced = (flags and 0x0002) != 0 || everyFrameUnsynced
            val lengthKept = (flags and 0x0001) != 0
            if (encrypted || (!grouping && !compressed && !unsynced && !lengthKept)) return
            var at = 0
            if (grouping) at += 1
            if (lengthKept) at += 4
            if (at > data.size) return
            data = data.copyOfRange(at, data.size)
            if (unsynced) data = deunsync(data)
            if (compressed) data = inflate(data) ?: return
            frame.data = data
            frame.flags = flags and (0x0040 or 0x0008 or 0x0004 or 0x0002 or 0x0001).inv()
        } else {
            val compressed = (flags and 0x0080) != 0
            val encrypted = (flags and 0x0040) != 0
            val grouping = (flags and 0x0020) != 0
            if (encrypted || (!compressed && !grouping)) return
            var at = 0
            if (compressed) at += 4
            if (grouping) at += 1
            if (at > data.size) return
            // The group byte comes after the length of the unpacked data and before the data.
            data = data.copyOfRange(at, data.size)
            if (compressed) data = inflate(data) ?: return
            frame.data = data
            frame.flags = flags and (0x0080 or 0x0040 or 0x0020).inv()
        }
    } catch (e: RuntimeException) {
        // The frame stays as it was found.
    }
}

private fun inflate(packed: ByteArray): ByteArray? {
    val inflater = Inflater()
    try {
        inflater.setInput(packed)
        val out = ByteArrayOutputStream(packed.size * 3)
        val buf = ByteArray(8192)
        while (!inflater.finished()) {
            val n = inflater.inflate(buf)
            if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
            out.write(buf, 0, n)
            if (out.size() > MAX_TAG_BYTES) return null
        }
        return out.toByteArray()
    } catch (e: DataFormatException) {
        return null
    } finally {
        inflater.end()
    }
}

/** The data of an ID3v2.3 picture frame made from the data of a 2.2 one, or null when the picture is only a link. */
private fun pictureOfV22(d: ByteArray): ByteArray? {
    if (d.size < 6) return null
    val format = d.ascii(1, 3).uppercase()
    val mime = when (format) {
        "JPG", "JPE" -> "image/jpeg"
        "PNG" -> "image/png"
        "-->" -> return null
        else -> "image/" + format.lowercase()
    }
    return Buf().u8(u8(d, 0)).ascii(mime).u8(0).bytes(d, 4, d.size).toByteArray()
}

/** The tag as bytes, ready to go in front of the sound: header and frames, no padding. */
internal fun buildId3(tag: Id3Tag): ByteArray {
    val body = Buf()
    for (fr in tag.frames) {
        body.ascii(fr.id)
        if (tag.version >= 4) body.syncSafe(fr.data.size.toLong()) else body.be32(fr.data.size.toLong())
        body.be16(fr.flags).bytes(fr.data)
    }
    if (body.size > MAX_TAG_BYTES) throw TagException(TagProblem.TOO_BIG, "the ID3 tag would be too big")
    return Buf().ascii("ID3").u8(tag.version).u8(0).u8(0).syncSafe(body.size.toLong()).bytes(body.toByteArray()).toByteArray()
}

/* ---------- The frames the editor knows ---------- */

/** The text of a text frame (several strings are joined by "; "), or null when it has none. */
internal fun id3TextOf(f: Id3Frame): String? {
    val d = f.data
    if (d.size < 2) return null
    return readStrings(d, 1, d.size, u8(d, 0)).joinToString("; ").ifEmpty { null }
}

/** A comment or lyrics frame: [description] tells apart several of them, [text] is what it says. */
internal class Id3Comment(val encoding: Int, val language: String, val description: String, val text: String)

internal fun parseComment(f: Id3Frame): Id3Comment? {
    val d = f.data
    if (d.size < 4) return null
    val enc = u8(d, 0)
    val descEnd = findTerminator(d, 4, d.size, enc)
    val desc = decodeId3Text(d, 4, descEnd - 4, enc)
    val textStart = minOf(d.size, descEnd + terminatorSize(enc))
    val text = decodeId3Text(d, textStart, d.size - textStart, enc).trimEnd('\u0000')
    return Id3Comment(enc, d.ascii(1, 3), desc, text)
}

internal fun buildComment(version: Int, language: String, description: String, text: String): ByteArray {
    val (enc, _) = encodeId3Text(description + text, version)
    // UTF-16 text gets its byte order mark even when it is empty: some readers insist on it in front of the description.
    fun encode(s: String): ByteArray = when (enc) {
        1 -> utf16WithBom(s)
        3 -> s.toByteArray(UTF8)
        else -> s.toByteArray(LATIN1)
    }
    val lang = (language + "eng").take(3)
    return Buf().u8(enc).ascii(lang).bytes(encode(description)).zeros(terminatorSize(enc)).bytes(encode(text)).toByteArray()
}

/** A picture frame: [type] is the kind of picture (3 is the front cover). */
internal class Id3Picture(val mime: String, val type: Int, val description: String, val data: ByteArray)

internal fun parsePicture(f: Id3Frame): Id3Picture? {
    val d = f.data
    if (d.size < 4) return null
    val enc = u8(d, 0)
    var mimeEnd = 1
    while (mimeEnd < d.size && d[mimeEnd].toInt() != 0) mimeEnd++
    if (mimeEnd + 2 > d.size) return null
    val mime = d.ascii(1, mimeEnd - 1)
    val type = u8(d, mimeEnd + 1)
    val descStart = mimeEnd + 2
    val descEnd = findTerminator(d, descStart, d.size, enc)
    val desc = decodeId3Text(d, descStart, descEnd - descStart, enc)
    val dataStart = descEnd + terminatorSize(enc)
    if (dataStart > d.size) return null
    val data = d.copyOfRange(dataStart, d.size)
    val sniffed = imageMime(data)
    val fixed = sniffed ?: if (mime.equals("image/jpg", ignoreCase = true)) "image/jpeg" else mime.lowercase()
    return Id3Picture(fixed, type, desc, data)
}

internal fun buildPicture(version: Int, type: Int, mime: String, description: String, data: ByteArray): ByteArray {
    val (enc, _) = encodeId3Text(description, version)
    val desc = when (enc) {
        1 -> utf16WithBom(description)
        3 -> description.toByteArray(UTF8)
        else -> description.toByteArray(LATIN1)
    }
    return Buf().u8(enc).ascii(mime).u8(0).u8(type).bytes(desc).zeros(terminatorSize(enc)).bytes(data).toByteArray()
}

private fun textFrame(version: Int, id: String, text: String): Id3Frame {
    val (enc, bytes) = encodeId3Text(text, version)
    return Id3Frame(id, 0, Buf().u8(enc).bytes(bytes).toByteArray())
}

/** The comment (or the lyrics) that the editor shows: the one without a description, else the first that is not a technical note of iTunes. */
private fun commentFrame(tag: Id3Tag, id: String): Id3Frame? {
    val all = tag.frames.filter { it.id == id }
    return all.firstOrNull { parseComment(it)?.description.isNullOrEmpty() }
        ?: all.firstOrNull { parseComment(it)?.description?.startsWith("iTun", ignoreCase = true) == false }
}

/** The index of the picture that is shown as the cover: the front cover, else a picture of no particular kind, else the first. */
private fun coverIndex(tag: Id3Tag): Int {
    var firstOther = -1
    var first = -1
    for ((i, fr) in tag.frames.withIndex()) {
        if (fr.id != "APIC") continue
        val p = parsePicture(fr) ?: continue
        if (first < 0) first = i
        if (p.type == 3) return i
        if (p.type == 0 && firstOther < 0) firstOther = i
    }
    return if (firstOther >= 0) firstOther else first
}

/** "3/12" as ("3", "12"); a text without a slash is only the number. Used by ID3 and by the MP4 files that keep the pair as text. */
internal fun splitPair(text: String?): Pair<String, String> {
    if (text == null) return Pair("", "")
    val slash = text.indexOf('/')
    return if (slash < 0) Pair(text.trim(), "") else Pair(text.substring(0, slash).trim(), text.substring(slash + 1).trim())
}

/** What the tag says, field by field (only the fields that have something in them). */
internal fun id3Fields(tag: Id3Tag): Map<TagField, String> {
    val m = LinkedHashMap<TagField, String>()
    fun put(field: TagField, value: String?) {
        if (!value.isNullOrEmpty()) m[field] = value
    }
    fun text(id: String): String? = tag.find(id)?.let { id3TextOf(it) }
    put(TagField.TITLE, text("TIT2"))
    put(TagField.ARTIST, text("TPE1"))
    put(TagField.ALBUM, text("TALB"))
    put(TagField.ALBUM_ARTIST, text("TPE2"))
    put(TagField.COMPOSER, text("TCOM"))
    put(TagField.YEAR, text("TDRC") ?: text("TYER"))
    val track = splitPair(text("TRCK"))
    put(TagField.TRACK, track.first)
    put(TagField.TRACK_TOTAL, track.second)
    val disc = splitPair(text("TPOS"))
    put(TagField.DISC, disc.first)
    put(TagField.DISC_TOTAL, disc.second)
    put(TagField.GENRE, text("TCON")?.let { genreText(it) })
    put(TagField.COMMENT, commentFrame(tag, "COMM")?.let { parseComment(it)?.text })
    put(TagField.LYRICS, commentFrame(tag, "USLT")?.let { parseComment(it)?.text })
    return m
}

/** The cover of the tag, or null. */
internal fun id3Cover(tag: Id3Tag): TagCover? {
    val i = coverIndex(tag)
    if (i < 0) return null
    val p = parsePicture(tag.frames[i]) ?: return null
    val mime = imageMime(p.data) ?: return null
    return TagCover(p.data, mime)
}

/** Puts [frame] where the first of the frames with its id was, takes the others with that id away; with a null frame it only takes them away. */
private fun replaceFrames(tag: Id3Tag, id: String, frame: Id3Frame?) {
    val at = tag.frames.indexOfFirst { it.id == id }
    tag.frames.removeAll { it.id == id }
    if (frame != null) tag.frames.add(if (at < 0) tag.frames.size else minOf(at, tag.frames.size), frame)
}

private fun setText(tag: Id3Tag, id: String, text: String) {
    replaceFrames(tag, id, if (text.isEmpty()) null else textFrame(tag.version, id, text))
}

private fun setComment(tag: Id3Tag, id: String, text: String) {
    val old = commentFrame(tag, id)
    val parsed = old?.let { parseComment(it) }
    val at = if (old == null) -1 else tag.frames.indexOf(old)
    if (old != null) tag.frames.remove(old)
    if (text.isEmpty()) return
    val frame = Id3Frame(id, 0, buildComment(tag.version, parsed?.language ?: "eng", parsed?.description ?: "", text))
    tag.frames.add(if (at < 0) tag.frames.size else minOf(at, tag.frames.size), frame)
}

/** The year or date [text] in the frames of the version of [tag]: TDRC in 2.4, TYER (with TDAT for a full date) in 2.3. */
private fun setYear(tag: Id3Tag, text: String) {
    if (tag.version >= 4) {
        setText(tag, "TDRC", text)
        replaceFrames(tag, "TYER", null)
        replaceFrames(tag, "TDAT", null)
        replaceFrames(tag, "TIME", null)
        return
    }
    replaceFrames(tag, "TDRC", null)
    replaceFrames(tag, "TDAT", null)
    replaceFrames(tag, "TIME", null)
    val date = Regex("^(\\d{4})-(\\d{2})-(\\d{2})").find(text)
    if (date != null) {
        setText(tag, "TYER", date.groupValues[1])
        setText(tag, "TDAT", date.groupValues[3] + date.groupValues[2])
    } else {
        setText(tag, "TYER", text)
    }
}

private fun setPair(tag: Id3Tag, id: String, number: String, total: String) {
    setText(tag, id, if (number.isEmpty()) "" else if (total.isEmpty()) number else "$number/$total")
}

/** Changes the frames of [tag] as [edit] says. */
internal fun id3Apply(tag: Id3Tag, edit: TagEdit) {
    val changed = edit.fields.mapValues { (field, text) -> cleanFieldText(field, text) }
    fun has(field: TagField) = changed.containsKey(field)
    for ((field, text) in changed) {
        when (field) {
            TagField.TITLE -> setText(tag, "TIT2", text)
            TagField.ARTIST -> setText(tag, "TPE1", text)
            TagField.ALBUM -> setText(tag, "TALB", text)
            TagField.ALBUM_ARTIST -> setText(tag, "TPE2", text)
            TagField.COMPOSER -> setText(tag, "TCOM", text)
            TagField.GENRE -> setText(tag, "TCON", text)
            TagField.YEAR -> setYear(tag, text)
            TagField.COMMENT -> setComment(tag, "COMM", text)
            TagField.LYRICS -> setComment(tag, "USLT", text)
            else -> {}
        }
    }
    if (has(TagField.TRACK) || has(TagField.TRACK_TOTAL)) {
        val now = splitPair(tag.find("TRCK")?.let { id3TextOf(it) })
        setPair(tag, "TRCK", changed[TagField.TRACK] ?: now.first, changed[TagField.TRACK_TOTAL] ?: now.second)
    }
    if (has(TagField.DISC) || has(TagField.DISC_TOTAL)) {
        val now = splitPair(tag.find("TPOS")?.let { id3TextOf(it) })
        setPair(tag, "TPOS", changed[TagField.DISC] ?: now.first, changed[TagField.DISC_TOTAL] ?: now.second)
    }
    when (val c = edit.cover) {
        is CoverChange.Keep -> {}
        is CoverChange.Remove -> {
            val shown = coverIndex(tag)
            val keep = ArrayList<Id3Frame>()
            for ((i, fr) in tag.frames.withIndex()) {
                val type = if (fr.id == "APIC") parsePicture(fr)?.type else null
                val goes = fr.id == "APIC" && (i == shown || type == 3 || type == 0)
                if (!goes) keep.add(fr)
            }
            tag.frames.clear()
            tag.frames.addAll(keep)
        }
        is CoverChange.Replace -> {
            val shown = coverIndex(tag)
            val frame = Id3Frame("APIC", 0, buildPicture(tag.version, 3, c.cover.mime, "", c.cover.data))
            val shownFrame = if (shown >= 0) tag.frames[shown] else null
            val at = if (shown >= 0) shown else tag.frames.size
            // The front covers and the pictures of no kind that are still there would compete with the new cover.
            val keep = ArrayList<Id3Frame>()
            for ((i, fr) in tag.frames.withIndex()) {
                val type = if (fr.id == "APIC") parsePicture(fr)?.type else null
                val goes = fr.id == "APIC" && (fr === shownFrame || type == 3 || type == 0)
                if (i == at) keep.add(frame)
                if (!goes) keep.add(fr)
            }
            if (at >= tag.frames.size) keep.add(frame)
            tag.frames.clear()
            tag.frames.addAll(keep)
        }
    }
}

/* ---------- ID3v1 ---------- */

/** The fields of an ID3v1 tag at the end of [f] as the raw bytes they hold (trailing spaces and zeros removed), or null when there is none. */
internal fun readId3v1Raw(f: RandomAccessFile): Map<TagField, ByteArray>? {
    if (f.length() < 128L) return null
    val b = readExactly(f, f.length() - 128L, 128)
    if (b.ascii(0, 3) != "TAG") return null
    fun field(from: Int, len: Int): ByteArray {
        var end = from + len
        while (end > from && (b[end - 1].toInt() == 0 || b[end - 1].toInt() == 0x20)) end--
        // A zero ends the text; what is behind it is left over from an earlier, longer one.
        var cut = from
        while (cut < end && b[cut].toInt() != 0) cut++
        return b.copyOfRange(from, cut)
    }
    val m = LinkedHashMap<TagField, ByteArray>()
    fun put(f2: TagField, v: ByteArray) {
        if (v.isNotEmpty()) m[f2] = v
    }
    put(TagField.TITLE, field(3, 30))
    put(TagField.ARTIST, field(33, 30))
    put(TagField.ALBUM, field(63, 30))
    put(TagField.YEAR, field(93, 4))
    // ID3v1.1: a zero before the last byte of the comment, and the track number in that last byte.
    if (b[125].toInt() == 0 && b[126].toInt() != 0) {
        put(TagField.COMMENT, field(97, 28))
        put(TagField.TRACK, nameBytes((b[126].toInt() and 0xFF).toString()))
    } else {
        put(TagField.COMMENT, field(97, 30))
    }
    val genre = genreName(u8(b, 127))
    if (genre != null) put(TagField.GENRE, nameBytes(genre))
    return m
}

/** The same, as text (Latin-1: an ID3v1 tag does not say which code page it uses). */
internal fun readId3v1(f: RandomAccessFile): Map<TagField, String>? =
    readId3v1Raw(f)?.mapValues { (_, v) -> String(v, LATIN1) }

/**
 * Puts the fields of an ID3v1 tag into [tag] as they are, byte for byte (Latin-1 frames), so that the first change of a file that
 * has only an ID3v1 tag does not turn the old text of its fields, which may be in a code page of its own, into something else.
 */
private fun importId3v1(tag: Id3Tag, fields: Map<TagField, ByteArray>) {
    fun add(id: String, bytes: ByteArray) {
        tag.frames.add(Id3Frame(id, 0, Buf().u8(0).bytes(bytes).toByteArray()))
    }
    for ((field, bytes) in fields) {
        when (field) {
            TagField.TITLE -> add("TIT2", bytes)
            TagField.ARTIST -> add("TPE1", bytes)
            TagField.ALBUM -> add("TALB", bytes)
            TagField.YEAR -> add(if (tag.version >= 4) "TDRC" else "TYER", bytes)
            TagField.TRACK -> add("TRCK", bytes)
            TagField.GENRE -> add("TCON", bytes)
            TagField.COMMENT -> tag.frames.add(
                Id3Frame("COMM", 0, Buf().u8(0).ascii("eng").u8(0).bytes(bytes).toByteArray())
            )
            else -> {}
        }
    }
}

/* ---------- The codec ---------- */

/** True for a tag that has nothing the editor shows: only technical frames (the name of the encoder, say) and no cover. */
private fun hasNothingToShow(tag: Id3Tag): Boolean = id3Fields(tag).isEmpty() && id3Cover(tag) == null

internal object Id3Codec : TagCodec {
    override fun read(file: File): TagData = RandomAccessFile(file, "r").use { f ->
        val found = readLeadingId3(f)
        val fields = if (found != null) id3Fields(found.tag) else emptyMap()
        val cover = if (found != null) id3Cover(found.tag) else null
        // Players that know ID3v2 do not look at ID3v1, but a file whose ID3v2 tag says nothing may still carry the text in the old tag.
        if (found == null || (fields.isEmpty() && cover == null)) {
            val old = readId3v1(f)
            if (old != null) return@use TagData(AudioFormat.MP3, old, null, fromOldTag = true)
        }
        TagData(AudioFormat.MP3, fields, cover)
    }

    override fun write(source: File, target: File, edit: TagEdit) {
        rewrite(source, target) { src, out ->
            val found = readLeadingId3(src)
            val tag: Id3Tag
            val soundStart: Long
            if (found != null) {
                tag = found.tag
                soundStart = found.end
            } else {
                tag = Id3Tag(3, ArrayList())
                soundStart = 0L
            }
            // What the editor showed from the old tag becomes part of the new one, so that changing one field loses no other.
            if (hasNothingToShow(tag)) readId3v1Raw(src)?.let { importId3v1(tag, it) }
            id3Apply(tag, edit)
            if (tag.frames.isNotEmpty()) out.write(buildId3(tag))
            copyRange(src, soundStart, src.length(), out)
        }
    }

    override fun digest(file: File): String = RandomAccessFile(file, "r").use { f ->
        val found = readLeadingId3(f)
        digestRanges(f, listOf(longArrayOf(found?.end ?: 0L, f.length())))
    }
}
