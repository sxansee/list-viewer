package app.fileviewer

/*
 * Vorbis comments: the way FLAC, Ogg Vorbis and Opus keep their tags. A vendor string and a list of lines "NAME=value", all UTF-8.
 * The lines are kept as the bytes they were found in: a line that is not touched is written back exactly as it was, even when its
 * text is not valid UTF-8 (old programs put their own code page there). Pictures are kept differently by the formats and are in
 * FlacTags.kt (blocks of their own) and OggTags.kt (a base 64 line); what they share is the picture structure at the end of this file.
 */

/** The comments of a file: the [vendor] string and the [lines], each as bytes. */
internal class VorbisComments(var vendor: ByteArray, val lines: MutableList<ByteArray>)

/** The comments in [from] until [to] of [b]: what follows them (the framing bit of Vorbis) is not part of them. */
internal fun parseVorbisComments(b: ByteArray, from: Int, to: Int): VorbisComments {
    var pos = from
    fun u32(): Int {
        if (pos + 4 > to) throw TagException(TagProblem.DAMAGED, "the comments are cut short")
        val v = le32(b, pos)
        pos += 4
        if (v > Int.MAX_VALUE) throw TagException(TagProblem.DAMAGED, "a length in the comments is too big")
        return v.toInt()
    }
    val vendorLength = u32()
    if (vendorLength > to - pos) throw TagException(TagProblem.DAMAGED, "the vendor string is cut short")
    val vendor = b.copyOfRange(pos, pos + vendorLength)
    pos += vendorLength
    val count = u32()
    if (count > (to - pos) / 4) throw TagException(TagProblem.DAMAGED, "the list of comments is longer than its block")
    val lines = ArrayList<ByteArray>(count)
    for (i in 0 until count) {
        val n = u32()
        if (n > to - pos) throw TagException(TagProblem.DAMAGED, "a comment is cut short")
        lines.add(b.copyOfRange(pos, pos + n))
        pos += n
    }
    return VorbisComments(vendor, lines)
}

/** The comments as bytes; Vorbis (not Opus, not FLAC) ends them with a framing bit. */
internal fun buildVorbisComments(c: VorbisComments, framingBit: Boolean): ByteArray {
    val out = Buf().le32(c.vendor.size.toLong()).bytes(c.vendor).le32(c.lines.size.toLong())
    for (l in c.lines) out.le32(l.size.toLong()).bytes(l)
    if (framingBit) out.u8(1)
    if (out.size > MAX_TAG_BYTES) throw TagException(TagProblem.TOO_BIG, "the comments would be too big")
    return out.toByteArray()
}

/* ---------- Names ---------- */

/** The names that stand for a field; the first is the one that is written for a field the file does not have yet. */
private val FIELD_NAMES: Map<TagField, List<String>> = mapOf(
    TagField.TITLE to listOf("TITLE"),
    TagField.ARTIST to listOf("ARTIST"),
    TagField.ALBUM to listOf("ALBUM"),
    TagField.ALBUM_ARTIST to listOf("ALBUMARTIST", "ALBUM ARTIST"),
    TagField.YEAR to listOf("DATE", "YEAR"),
    TagField.GENRE to listOf("GENRE"),
    TagField.COMPOSER to listOf("COMPOSER"),
    TagField.COMMENT to listOf("COMMENT", "DESCRIPTION"),
    TagField.LYRICS to listOf("LYRICS", "UNSYNCEDLYRICS"),
    TagField.TRACK to listOf("TRACKNUMBER"),
    TagField.TRACK_TOTAL to listOf("TRACKTOTAL", "TOTALTRACKS"),
    TagField.DISC to listOf("DISCNUMBER"),
    TagField.DISC_TOTAL to listOf("DISCTOTAL", "TOTALDISCS")
)

/** The name of a line in capitals ("Title=x" is "TITLE"), or null for a line that has no valid name. */
internal fun lineName(line: ByteArray): String? {
    val eq = line.indexOf('='.code.toByte())
    if (eq <= 0) return null
    val sb = StringBuilder(eq)
    for (i in 0 until eq) {
        val c = u8(line, i)
        if (c < 0x20 || c > 0x7D) return null
        sb.append(c.toChar())
    }
    return sb.toString().uppercase()
}

/** The text after the "=" of a line (the line must have one). */
internal fun lineValue(line: ByteArray): String {
    val eq = line.indexOf('='.code.toByte())
    return decodeUtf8Lenient(line, eq + 1, line.size - eq - 1)
}

internal fun isLineOf(line: ByteArray, names: List<String>): Boolean {
    val n = lineName(line) ?: return false
    return n in names
}

/** The values of the lines that stand for [field], in the order of the file, without the empty ones. */
private fun valuesOf(c: VorbisComments, field: TagField): List<String> {
    val names = FIELD_NAMES.getValue(field)
    return c.lines.filter { isLineOf(it, names) }.map { lineValue(it) }.filter { it.isNotEmpty() }
}

private fun pairOf(c: VorbisComments, number: TagField, total: TagField): Pair<String, String> {
    val n = splitPair(valuesOf(c, number).firstOrNull())
    val t = valuesOf(c, total).firstOrNull()?.trim()
    return Pair(n.first, if (!t.isNullOrEmpty()) t else n.second)
}

/** What the comments say, field by field (only the fields that have something in them). */
internal fun vorbisFields(c: VorbisComments): Map<TagField, String> {
    val m = LinkedHashMap<TagField, String>()
    fun put(field: TagField, separator: String) {
        val v = valuesOf(c, field)
        if (v.isNotEmpty()) m[field] = v.joinToString(separator)
    }
    put(TagField.TITLE, "; ")
    put(TagField.ARTIST, "; ")
    put(TagField.ALBUM, "; ")
    put(TagField.ALBUM_ARTIST, "; ")
    put(TagField.COMPOSER, "; ")
    put(TagField.YEAR, "; ")
    put(TagField.GENRE, "; ")
    put(TagField.COMMENT, "\n")
    put(TagField.LYRICS, "\n")
    val track = pairOf(c, TagField.TRACK, TagField.TRACK_TOTAL)
    if (track.first.isNotEmpty()) m[TagField.TRACK] = track.first
    if (track.second.isNotEmpty()) m[TagField.TRACK_TOTAL] = track.second
    val disc = pairOf(c, TagField.DISC, TagField.DISC_TOTAL)
    if (disc.first.isNotEmpty()) m[TagField.DISC] = disc.first
    if (disc.second.isNotEmpty()) m[TagField.DISC_TOTAL] = disc.second
    return m
}

/** Takes the lines with the names [names] away and puts [lines] where the first of them was (at the end when there was none). */
private fun replaceLines(c: VorbisComments, names: List<String>, lines: List<ByteArray>) {
    val at = c.lines.indexOfFirst { isLineOf(it, names) }
    c.lines.removeAll { isLineOf(it, names) }
    c.lines.addAll(if (at < 0) c.lines.size else minOf(at, c.lines.size), lines)
}

/** The spelling of [field] that the file already uses, else the usual one. */
private fun spelling(c: VorbisComments, field: TagField): String {
    val names = FIELD_NAMES.getValue(field)
    val existing = c.lines.firstOrNull { isLineOf(it, names) }?.let { lineName(it) }
    return existing ?: names[0]
}

private fun line(name: String, text: String): ByteArray = (name + "=" + text).toByteArray(UTF8)

private fun setLine(c: VorbisComments, field: TagField, text: String) {
    val name = spelling(c, field)
    replaceLines(c, FIELD_NAMES.getValue(field), if (text.isEmpty()) emptyList() else listOf(line(name, text)))
}

private fun setPair(c: VorbisComments, number: TagField, total: TagField, changed: Map<TagField, String>) {
    val numberNames = FIELD_NAMES.getValue(number)
    val totalNames = FIELD_NAMES.getValue(total)
    val now = pairOf(c, number, total)
    val n = changed[number] ?: now.first
    val t = changed[total] ?: now.second
    // A file that keeps the total inside the number ("3/12") and has no line of its own for it goes on doing so.
    val inline = c.lines.none { isLineOf(it, totalNames) } &&
        c.lines.any { isLineOf(it, numberNames) && lineValue(it).contains('/') }
    val lines = ArrayList<ByteArray>()
    if (inline && n.isNotEmpty()) {
        lines.add(line(spelling(c, number), if (t.isEmpty()) n else "$n/$t"))
    } else {
        if (n.isNotEmpty()) lines.add(line(spelling(c, number), n))
        if (t.isNotEmpty()) lines.add(line(spelling(c, total), t))
    }
    replaceLines(c, numberNames + totalNames, lines)
}

/** Changes the lines as [fields] says: a field with a new text gets one line, an empty text takes the field away, the other lines stay. */
internal fun vorbisApply(c: VorbisComments, fields: Map<TagField, String>) {
    val changed = fields.mapValues { (field, text) -> cleanFieldText(field, text) }
    for ((field, text) in changed) {
        when (field) {
            TagField.TRACK, TagField.TRACK_TOTAL, TagField.DISC, TagField.DISC_TOTAL -> {}
            else -> setLine(c, field, text)
        }
    }
    if (changed.containsKey(TagField.TRACK) || changed.containsKey(TagField.TRACK_TOTAL)) setPair(c, TagField.TRACK, TagField.TRACK_TOTAL, changed)
    if (changed.containsKey(TagField.DISC) || changed.containsKey(TagField.DISC_TOTAL)) setPair(c, TagField.DISC, TagField.DISC_TOTAL, changed)
}

/* ---------- Pictures ---------- */

/** A picture as FLAC keeps it (and Ogg too, as text): its [type] (3 is the front cover), the [mime] and the picture itself. */
internal class FlacPicture(val type: Int, val mime: String, val description: String, val data: ByteArray)

/** The picture in [from] until [to] of [b], or null when it is not one. */
internal fun parseFlacPicture(b: ByteArray, from: Int = 0, to: Int = b.size): FlacPicture? {
    var pos = from
    fun u32(): Long? {
        if (pos + 4 > to) return null
        val v = be32(b, pos)
        pos += 4
        return v
    }
    val type = u32() ?: return null
    val mimeLength = u32() ?: return null
    if (mimeLength > to - pos) return null
    val mime = b.ascii(pos, mimeLength.toInt())
    pos += mimeLength.toInt()
    val descriptionLength = u32() ?: return null
    if (descriptionLength > to - pos) return null
    val description = decodeUtf8Lenient(b, pos, descriptionLength.toInt())
    pos += descriptionLength.toInt()
    // Width, height, depth and the number of colours: nothing here depends on them.
    for (i in 0 until 4) u32() ?: return null
    val dataLength = u32() ?: return null
    if (dataLength > to - pos) return null
    val data = b.copyOfRange(pos, pos + dataLength.toInt())
    val sniffed = imageMime(data)
    val fixed = sniffed ?: if (mime.equals("image/jpg", ignoreCase = true)) "image/jpeg" else mime.lowercase()
    return FlacPicture(type.toInt(), fixed, description, data)
}

/** The bits per pixel of a picture, as far as they can be told without decoding it. */
private fun pictureDepth(data: ByteArray): Int {
    if (imageMime(data) == "image/png" && data.size >= 26) {
        val bits = u8(data, 24)
        val channels = when (u8(data, 25)) {
            0 -> 1
            2 -> 3
            3 -> 1
            4 -> 2
            6 -> 4
            else -> 3
        }
        return bits * channels
    }
    return 24
}

/** A picture of the kind [type] as a FLAC picture structure (no description). */
internal fun buildFlacPicture(type: Int, mime: String, data: ByteArray): ByteArray {
    val size = imageSize(data) ?: Pair(0, 0)
    return Buf().be32(type.toLong()).be32(mime.length.toLong()).ascii(mime).be32(0L)
        .be32(size.first.toLong()).be32(size.second.toLong()).be32(pictureDepth(data).toLong()).be32(0L)
        .be32(data.size.toLong()).bytes(data).toByteArray()
}
