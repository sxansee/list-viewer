package app.fileviewer

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

/*
 * Ogg Vorbis and Opus tags. An Ogg file is a row of pages (each with a number and a checksum); the first pages carry the header
 * packets: the identification header, the comments, and (Vorbis only) the setup header; the sound follows on pages of its own.
 * The comments are the same "NAME=value" lines as in FLAC (VorbisComments.kt). A picture is a line too:
 * METADATA_BLOCK_PICTURE=<Base 64 of a FLAC picture block>.
 *
 * Changing the comments changes the size of the header packets, so the header pages are made again: the packets are laid out
 * on new pages (the way libogg does it), and the pages of the sound get new numbers and checksums when the header took more or
 * fewer pages than before. Nothing else on them changes: not a byte of the sound, not a position, not a flag. A file that holds
 * more than one stream (a chain of streams, or sound with a picture) is changed in its first stream only; the other pages stay as
 * they are. The checksum is the one of Ogg: CRC-32 with the polynomial 0x04C11DB7, no reflection, nothing added or removed.
 */

private const val PAGE_HEADER = 27
private const val MAX_PAGE = PAGE_HEADER + 255 + 255 * 255
private const val FLAG_CONTINUED = 1
private const val FLAG_BOS = 2
private const val FLAG_EOS = 4

/** A page that has taken more than this many bytes of packets is closed (what libogg does), a page never takes more than 255 segments. */
private const val NOMINAL_PAGE = 4096

/** More pages than this in front of the sound are not the headers of a stream but a file that is not what it says it is. */
private const val MAX_HEADER_PAGES = 100_000

private const val PICTURE_KEY = "METADATA_BLOCK_PICTURE"

/** The comments of the old way to keep a cover: the picture as Base 64 in a line of its own. */
private val LEGACY_COVER_KEYS = listOf("COVERART", "COVERARTMIME", "COVERARTDESCRIPTION", "COVERARTTYPE")

/** A page of the file: where it is, what its header says, and how its body is cut into segments. */
private class OggPage(
    val start: Long,
    val flags: Int,
    val granule: Long,
    val serial: Int,
    val seq: Long,
    val lacing: IntArray,
    val bodyStart: Long,
    val bodyLength: Int
) {
    val end: Long get() = bodyStart + bodyLength
}

/** The page that starts at [pos] of [f], or null when there is none there (no "OggS", or a page that the file does not hold to its end). */
private fun readPage(f: RandomAccessFile, pos: Long): OggPage? {
    val size = f.length()
    if (pos < 0L || pos + PAGE_HEADER > size) return null
    val h = readExactly(f, pos, PAGE_HEADER)
    if (h.ascii(0, 4) != "OggS" || u8(h, 4) != 0) return null
    val segments = u8(h, 26)
    if (pos + PAGE_HEADER + segments > size) return null
    val table = if (segments > 0) readExactly(f, pos + PAGE_HEADER, segments) else ByteArray(0)
    val lacing = IntArray(segments) { u8(table, it) }
    val bodyStart = pos + PAGE_HEADER + segments
    val body = lacing.sum()
    if (bodyStart + body > size) return null
    return OggPage(pos, u8(h, 5), le64(h, 6), le32(h, 14).toInt(), le32(h, 18), lacing, bodyStart, body)
}

/**
 * Vorbis or Opus, from the first packet of the file. Anything else that Ogg can carry (Speex, FLAC, video) is called [AudioFormat.OGG]
 * too: it is refused when it is opened, with a reason.
 */
internal fun oggFormat(f: RandomAccessFile): AudioFormat {
    val page = readPage(f, 0L) ?: return AudioFormat.OGG
    if (page.bodyLength < 8) return AudioFormat.OGG
    val start = readExactly(f, page.bodyStart, 8)
    return if (start.ascii(0, 8) == "OpusHead") AudioFormat.OPUS else AudioFormat.OGG
}

/* ---------- Checksum and page writing ---------- */

private val CRC_TABLE = IntArray(256).also { t ->
    for (i in 0 until 256) {
        var r = i shl 24
        for (k in 0 until 8) r = if ((r and Int.MIN_VALUE) != 0) (r shl 1) xor 0x04C11DB7 else r shl 1
        t[i] = r
    }
}

private fun oggCrc(b: ByteArray, from: Int, to: Int): Int {
    var crc = 0
    for (i in from until to) crc = (crc shl 8) xor CRC_TABLE[((crc ushr 24) xor (b[i].toInt() and 0xFF)) and 0xFF]
    return crc
}

private fun putLe32(b: ByteArray, at: Int, v: Long) {
    b[at] = v.toByte()
    b[at + 1] = (v shr 8).toByte()
    b[at + 2] = (v shr 16).toByte()
    b[at + 3] = (v shr 24).toByte()
}

private fun putLe64(b: ByteArray, at: Int, v: Long) {
    putLe32(b, at, v and 0xFFFFFFFFL)
    putLe32(b, at + 4, v ushr 32)
}

/** A page of [count] segments (the values of [lacing] from [from] on) whose body is [bodyLen] bytes of [body] from [bodyAt]. */
private fun buildPage(
    flags: Int, granule: Long, serial: Int, seq: Long,
    lacing: IntArray, from: Int, count: Int, body: ByteArray, bodyAt: Int, bodyLen: Int
): ByteArray {
    val header = PAGE_HEADER + count
    val b = ByteArray(header + bodyLen)
    b[0] = 'O'.code.toByte()
    b[1] = 'g'.code.toByte()
    b[2] = 'g'.code.toByte()
    b[3] = 'S'.code.toByte()
    b[5] = flags.toByte()
    putLe64(b, 6, granule)
    putLe32(b, 14, serial.toLong() and 0xFFFFFFFFL)
    putLe32(b, 18, seq and 0xFFFFFFFFL)
    b[26] = count.toByte()
    for (i in 0 until count) b[PAGE_HEADER + i] = lacing[from + i].toByte()
    System.arraycopy(body, bodyAt, b, header, bodyLen)
    putLe32(b, 22, oggCrc(b, 0, b.size).toLong() and 0xFFFFFFFFL)
    return b
}

/** The segment values of a packet of [size] bytes: 255 for each full segment, then the rest (0 when the size is a multiple of 255). */
private fun addLacing(into: MutableList<Int>, size: Int) {
    var n = size
    while (n >= 255) {
        into.add(255)
        n -= 255
    }
    into.add(n)
}

/**
 * The header packets as pages, the way libogg lays them out: the first packet alone on the first page, the others one behind
 * the other, a page closed when it holds more than [NOMINAL_PAGE] bytes or 255 segments, the last page closed whatever it holds.
 * A page on which no packet ends has the position -1, the others the position 0. Returns the number of pages.
 */
private fun paginate(packets: List<ByteArray>, serial: Int, endsStream: Boolean, out: OutputStream): Int {
    var seq = 0L
    val first = ArrayList<Int>()
    addLacing(first, packets[0].size)
    out.write(buildPage(FLAG_BOS, 0L, serial, seq++, first.toIntArray(), 0, first.size, packets[0], 0, packets[0].size))
    val lacing = ArrayList<Int>()
    val body = ByteArrayOutputStream()
    for (i in 1 until packets.size) {
        addLacing(lacing, packets[i].size)
        body.write(packets[i])
    }
    val values = lacing.toIntArray()
    val bytes = body.toByteArray()
    var seg = 0
    var at = 0
    var continued = false
    while (seg < values.size) {
        var count = 0
        var taken = 0
        while (seg + count < values.size && count < 255 && taken <= NOMINAL_PAGE) {
            taken += values[seg + count]
            count++
        }
        var ends = false
        for (k in seg until seg + count) if (values[k] < 255) ends = true
        val last = seg + count == values.size
        val flags = (if (continued) FLAG_CONTINUED else 0) or (if (last && endsStream) FLAG_EOS else 0)
        out.write(buildPage(flags, if (ends) 0L else -1L, serial, seq++, values, seg, count, bytes, at, taken))
        continued = values[seg + count - 1] == 255
        seg += count
        at += taken
    }
    return seq.toInt()
}

/* ---------- The header ---------- */

/** The header of a file: its [format] (Vorbis is [AudioFormat.OGG]), the [serial] of the stream, the header [pages] and [packets]. */
private class OggHead(val format: AudioFormat, val serial: Int, val pages: List<OggPage>, val packets: List<ByteArray>) {
    val audioStart: Long get() = pages.last().end
}

private fun readOggHead(f: RandomAccessFile): OggHead {
    var pos = 0L
    val pages = ArrayList<OggPage>()
    val packets = ArrayList<ByteArray>()
    var current = ByteArrayOutputStream()
    var open = false
    var needed = 0
    var format = AudioFormat.UNKNOWN
    var serial = 0
    var total = 0L
    while (true) {
        val page = readPage(f, pos) ?: throw TagException(TagProblem.DAMAGED, "the headers of the stream are cut short")
        if (pages.isEmpty()) {
            if ((page.flags and FLAG_BOS) == 0 || (page.flags and FLAG_CONTINUED) != 0) {
                throw TagException(TagProblem.DAMAGED, "the first page is not the start of a stream")
            }
            serial = page.serial
        } else {
            if (page.serial != serial || (page.flags and FLAG_BOS) != 0) {
                throw TagException(TagProblem.UNSUPPORTED, "the file holds more than one stream in front of the sound")
            }
            if (((page.flags and FLAG_CONTINUED) != 0) != open) throw TagException(TagProblem.DAMAGED, "the pages of the headers do not follow each other")
        }
        if (pages.size >= MAX_HEADER_PAGES) throw TagException(TagProblem.DAMAGED, "the headers take too many pages")
        pages.add(page)
        val body = readExactly(f, page.bodyStart, page.bodyLength)
        total += body.size
        if (total > MAX_TAG_BYTES) throw TagException(TagProblem.TOO_BIG, "the headers are too big")
        var at = 0
        var done = false
        for ((i, v) in page.lacing.withIndex()) {
            current.write(body, at, v)
            at += v
            if (v == 255) {
                open = true
                continue
            }
            packets.add(current.toByteArray())
            current = ByteArrayOutputStream()
            open = false
            if (packets.size == 1) {
                val p = packets[0]
                if (p.size >= 7 && u8(p, 0) == 1 && p.ascii(1, 6) == "vorbis") {
                    format = AudioFormat.OGG
                    needed = 3
                } else if (p.size >= 8 && p.ascii(0, 8) == "OpusHead") {
                    format = AudioFormat.OPUS
                    needed = 2
                } else {
                    throw TagException(TagProblem.UNSUPPORTED, "this Ogg file holds neither Vorbis nor Opus")
                }
            }
            if (packets.size == needed) {
                if (i != page.lacing.size - 1) throw TagException(TagProblem.UNSUPPORTED, "the sound starts on the page where the headers end")
                done = true
                break
            }
        }
        if (done) break
        pos = page.end
    }
    val comment = packets[1]
    val magicOk = if (format == AudioFormat.OPUS) comment.size >= 8 && comment.ascii(0, 8) == "OpusTags"
    else comment.size >= 7 && u8(comment, 0) == 3 && comment.ascii(1, 6) == "vorbis"
    if (!magicOk) throw TagException(TagProblem.DAMAGED, "the second packet is not the comments")
    if (format == AudioFormat.OGG) {
        val setup = packets[2]
        if (setup.size < 7 || u8(setup, 0) != 5 || setup.ascii(1, 6) != "vorbis") throw TagException(TagProblem.DAMAGED, "the third packet is not the setup header")
    }
    return OggHead(format, serial, pages, packets)
}

private fun commentsOf(head: OggHead): VorbisComments {
    val p = head.packets[1]
    return parseVorbisComments(p, if (head.format == AudioFormat.OPUS) 8 else 7, p.size)
}

/** The comment packet: its kind of start, the comments, and (Vorbis only) the framing bit. */
private fun commentPacket(format: AudioFormat, c: VorbisComments): ByteArray {
    val magic = if (format == AudioFormat.OPUS) nameBytes("OpusTags") else byteArrayOf(3) + nameBytes("vorbis")
    return magic + buildVorbisComments(c, framingBit = format != AudioFormat.OPUS)
}

/* ---------- Pictures ---------- */

private class OggPicture(val index: Int, val picture: FlacPicture)

private fun picturesOf(c: VorbisComments): List<OggPicture> {
    val out = ArrayList<OggPicture>()
    for ((i, l) in c.lines.withIndex()) {
        if (lineName(l) != PICTURE_KEY) continue
        val data = base64Decode(lineValue(l)) ?: continue
        val p = parseFlacPicture(data) ?: continue
        out.add(OggPicture(i, p))
    }
    return out
}

/** The picture that shows as the cover: the front cover, else a picture of no kind, else the first one that is a picture. */
private fun shownPicture(pictures: List<OggPicture>): OggPicture? {
    val usable = pictures.filter { imageMime(it.picture.data) != null }
    return usable.firstOrNull { it.picture.type == 3 } ?: usable.firstOrNull { it.picture.type == 0 } ?: usable.firstOrNull()
}

private fun legacyCover(c: VorbisComments): TagCover? {
    val line = c.lines.firstOrNull { lineName(it) == "COVERART" } ?: return null
    val data = base64Decode(lineValue(line)) ?: return null
    val mime = imageMime(data) ?: return null
    return TagCover(data, mime)
}

private fun pictureLine(mime: String, data: ByteArray): ByteArray =
    (PICTURE_KEY + "=" + base64Encode(buildFlacPicture(3, mime, data))).toByteArray(LATIN1)

private fun applyCover(c: VorbisComments, change: CoverChange) {
    when (change) {
        is CoverChange.Keep -> {}
        is CoverChange.Remove -> {
            val pictures = picturesOf(c)
            val shown = shownPicture(pictures)
            // The picture that shows, the front covers and the pictures of no kind go, and the old way of keeping a cover with them.
            val goes = pictures.filter { it === shown || it.picture.type == 3 || it.picture.type == 0 }.map { it.index }.toSet()
            val keep = ArrayList<ByteArray>()
            for ((i, l) in c.lines.withIndex()) {
                if (i in goes || lineName(l) in LEGACY_COVER_KEYS) continue
                keep.add(l)
            }
            c.lines.clear()
            c.lines.addAll(keep)
        }
        is CoverChange.Replace -> {
            val pictures = picturesOf(c)
            val shown = shownPicture(pictures)
            val goes = pictures.filter { it === shown || it.picture.type == 3 || it.picture.type == 0 }.map { it.index }.toSet()
            val fresh = pictureLine(change.cover.mime, change.cover.data)
            val keep = ArrayList<ByteArray>()
            var placed = false
            for ((i, l) in c.lines.withIndex()) {
                // The new picture takes the place of the one that showed.
                if (shown != null && i == shown.index) {
                    keep.add(fresh)
                    placed = true
                }
                if (i in goes || lineName(l) in LEGACY_COVER_KEYS) continue
                keep.add(l)
            }
            if (!placed) keep.add(fresh)
            c.lines.clear()
            c.lines.addAll(keep)
        }
    }
}

/* ---------- The codec ---------- */

internal object OggCodec : TagCodec {
    override fun read(file: File): TagData = RandomAccessFile(file, "r").use { f ->
        val head = readOggHead(f)
        val c = commentsOf(head)
        val shown = shownPicture(picturesOf(c))
        val cover = if (shown != null) TagCover(shown.picture.data, imageMime(shown.picture.data)!!) else legacyCover(c)
        TagData(head.format, vorbisFields(c), cover)
    }

    override fun write(source: File, target: File, edit: TagEdit) {
        rewrite(source, target) { src, out ->
            val head = readOggHead(src)
            if (edit.isEmpty()) {
                copyRange(src, 0L, src.length(), out)
                return@rewrite
            }
            val c = commentsOf(head)
            val before = commentPacket(head.format, c)
            if (edit.fields.isNotEmpty()) vorbisApply(c, edit.fields)
            applyCover(c, edit.cover)
            val comment = commentPacket(head.format, c)
            // Nothing that is written differs from what is there (padding after the comments does not count): the file stays as it is.
            if (comment.contentEquals(before)) {
                copyRange(src, 0L, src.length(), out)
                return@rewrite
            }
            val packets = head.packets.toMutableList()
            packets[1] = comment
            val endsStream = (head.pages.last().flags and FLAG_EOS) != 0
            val count = paginate(packets, head.serial, endsStream, out)
            // The first page of sound must follow the last page of the headers.
            val base = count.toLong() - (head.pages.last().seq + 1L)
            if (base == 0L) copyRange(src, head.audioStart, src.length(), out) else renumber(src, head, base, out)
        }
    }

    /**
     * The sound: the two headers that are not the comments, and every page behind the headers without its number and its checksum
     * (the number and the checksum change when the headers take more or fewer pages).
     */
    override fun digest(file: File): String = RandomAccessFile(file, "r").use { f ->
        val head = readOggHead(f)
        val md = MessageDigest.getInstance("SHA-256")
        fun part(b: ByteArray) {
            md.update(Buf().le32(b.size.toLong()).toByteArray())
            md.update(b)
        }
        part(head.packets[0])
        if (head.format == AudioFormat.OGG) part(head.packets[2])
        val buf = ByteArray(MAX_PAGE)
        var pos = head.audioStart
        while (true) {
            val page = readPage(f, pos) ?: break
            val n = (page.end - pos).toInt()
            f.seek(pos)
            f.readFully(buf, 0, n)
            md.update(buf, 0, 18)
            md.update(buf, PAGE_HEADER - 1, n - (PAGE_HEADER - 1))
            pos = page.end
        }
        // What stands behind the last page (a tag that something added) is part of the file's content too.
        val end = f.length()
        f.seek(pos)
        var left = end - pos
        while (left > 0) {
            val n = f.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n <= 0) throw TagException(TagProblem.DAMAGED, "the file ends too early")
            md.update(buf, 0, n)
            left -= n
        }
        hex(md.digest())
    }

    /**
     * Copies the pages behind the headers and gives the pages of the stream their new numbers ([base] is added) and checksums. The
     * pages of other streams, and everything from the first page that does not continue the numbers of this one, stay as they are.
     */
    private fun renumber(src: RandomAccessFile, head: OggHead, base: Long, out: OutputStream) {
        val buf = ByteArray(MAX_PAGE)
        var pos = head.audioStart
        var expected = head.pages.last().seq + 1L
        while (true) {
            val page = readPage(src, pos) ?: break
            val n = (page.end - pos).toInt()
            src.seek(pos)
            src.readFully(buf, 0, n)
            if (page.serial == head.serial) {
                // Another stream with the same serial number begins, or a page is missing: the numbers are not ours to change from here on.
                if ((page.flags and FLAG_BOS) != 0 || page.seq != expected) break
                putLe32(buf, 18, (page.seq + base) and 0xFFFFFFFFL)
                putLe32(buf, 22, 0L)
                putLe32(buf, 22, oggCrc(buf, 0, n).toLong() and 0xFFFFFFFFL)
                expected++
            }
            out.write(buf, 0, n)
            pos = page.end
        }
        copyRange(src, pos, src.length(), out)
    }
}
