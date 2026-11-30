package app.fileviewer

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/*
 * WAV tags. A WAV file is a RIFF file: a row of chunks, each with a four letter name, a size and its data (padded to an even
 * length). Text tags live in a LIST chunk of the kind "INFO" (title INAM, artist IART, album IPRD, date ICRD, track ITRK or IPRT,
 * genre IGNR, comment ICMT); some programs also add an "id3 " chunk that holds a whole ID3v2 tag. A WAV has no place for a cover,
 * a composer, lyrics, a disc or the artist of the album.
 *
 * Only these two chunks are changed; every other chunk (the format, the sound, "bext", "cue ", "smpl", other lists) is copied as it
 * is, in its place. In the INFO chunk the items that are not touched stay byte for byte. The size of the file in the header is
 * made right afterwards. A file whose header does not tell the truth (a recording that was never closed: the sizes say 0 or 4 GB)
 * keeps what it says, and a new chunk goes in front of the sound then, never behind it, where it would be taken for sound.
 */

/** The fields a WAV file holds, and the names of the INFO items that stand for each. */
private val INFO_IDS: Map<TagField, List<String>> = mapOf(
    TagField.TITLE to listOf("INAM"),
    TagField.ARTIST to listOf("IART"),
    TagField.ALBUM to listOf("IPRD"),
    TagField.YEAR to listOf("ICRD"),
    TagField.TRACK to listOf("ITRK", "IPRT"),
    TagField.GENRE to listOf("IGNR"),
    TagField.COMMENT to listOf("ICMT")
)

/** A chunk of the file: where it starts, where its data is, how long the data is, and the pad byte behind it. */
private class RiffChunk(
    val id: String,
    val start: Long,
    val dataStart: Long,
    val size: Long,
    val pad: Int,
    /** A sound chunk whose size says more than the file holds (a recording that was never closed): it goes on to the end of the file. */
    val toEnd: Boolean,
    /** For a LIST chunk the kind of list ("INFO"), else null. */
    val form: String?
) {
    val end: Long get() = dataStart + size + pad
}

/** The chunks of a file, and where what is not a chunk (junk, a second file, a tag of another kind) begins. */
private class RiffFile(val size: Long, val chunks: List<RiffChunk>, val tailStart: Long, val length: Long)

private fun validChunkId(id: String): Boolean = id.length == 4 && id.all { it.code in 0x20..0x7E }

private fun isId3Chunk(c: RiffChunk): Boolean = c.id == "id3 " || c.id == "ID3 "

/** Whether a chunk that fits before [limit] starts at [at]. */
private fun chunkFollows(f: RandomAccessFile, at: Long, limit: Long): Boolean {
    if (at + 8L > limit) return false
    val h = readExactly(f, at, 8)
    return validChunkId(h.ascii(0, 4)) && at + 8L + le32(h, 4) <= limit
}

private fun readRiff(f: RandomAccessFile): RiffFile {
    val length = f.length()
    val head = readUpTo(f, 0L, 12)
    if (head.size < 12 || head.ascii(0, 4) != "RIFF" || head.ascii(8, 4) != "WAVE") throw TagException(TagProblem.NOT_AUDIO, "not a WAV file")
    val size = le32(head, 4)
    // A size that does not fit the file (a recording that was never closed, a file that was cut) is not believed.
    val limit = if (size >= 4L && size + 8L <= length) size + 8L else length
    var pos = 12L
    val chunks = ArrayList<RiffChunk>()
    while (pos + 8L <= limit) {
        val h = readExactly(f, pos, 8)
        val id = h.ascii(0, 4)
        if (!validChunkId(id)) break
        val chunkSize = le32(h, 4)
        val dataStart = pos + 8L
        // A sound chunk that says it is empty, with sound behind it that is no chunk: a recorder that never filled in the size.
        if (id == "data" && chunkSize == 0L && dataStart < limit && !chunkFollows(f, dataStart, limit)) {
            chunks.add(RiffChunk(id, pos, dataStart, limit - dataStart, 0, true, null))
            pos = limit
            break
        }
        if (dataStart + chunkSize > limit) {
            if (id == "data") {
                chunks.add(RiffChunk(id, pos, dataStart, limit - dataStart, 0, true, null))
                pos = limit
            }
            break
        }
        // A pad byte that the file does not hold (the last chunk of a file that was cut right behind its data) is not a pad.
        val pad = if (chunkSize % 2L == 1L && dataStart + chunkSize < limit) 1 else 0
        val form = if (id == "LIST" && chunkSize >= 4L) readExactly(f, dataStart, 4).ascii(0, 4) else null
        chunks.add(RiffChunk(id, pos, dataStart, chunkSize, pad, false, form))
        pos = dataStart + chunkSize + pad
    }
    if (chunks.none { it.id == "fmt " } || chunks.none { it.id == "data" }) {
        throw TagException(TagProblem.DAMAGED, "the file has no format chunk or no chunk of sound")
    }
    return RiffFile(size, chunks, pos, length)
}

/* ---------- INFO ---------- */

/** An item of an INFO list: its name, its bytes as they stand in the file (header, data and pad), and its data. */
private class InfoItem(val id: String, val raw: ByteArray, val data: ByteArray)

/** The items of an INFO list, and what is left behind them that is not an item. */
private class InfoList(val items: MutableList<InfoItem>, val tail: ByteArray)

/** Whether an item (or the end of the data) starts at [at] of [body]. */
private fun itemFollows(body: ByteArray, at: Int): Boolean {
    if (at == body.size) return true
    if (at + 8 > body.size) return false
    if (!validChunkId(body.ascii(at, 4))) return false
    return at + 8L + le32(body, at + 4) <= body.size
}

/** The items in [body] (the data of a LIST chunk) from [from] on. */
private fun parseInfo(body: ByteArray, from: Int): InfoList {
    val items = ArrayList<InfoItem>()
    var pos = from
    while (pos + 8 <= body.size) {
        val id = body.ascii(pos, 4)
        if (!validChunkId(id)) break
        val size = le32(body, pos + 4)
        if (pos + 8L + size > body.size) break
        val end = pos + 8 + size.toInt()
        var next = end
        if (size % 2L == 1L && end < body.size) {
            // The pad byte is there, unless the next item starts right behind the data (some programs leave the pad out).
            next = if (itemFollows(body, end + 1) || !itemFollows(body, end)) end + 1 else end
        }
        items.add(InfoItem(id, body.copyOfRange(pos, next), body.copyOfRange(pos + 8, end)))
        pos = next
    }
    return InfoList(items, body.copyOfRange(pos, body.size))
}

/** The text of an item: up to the zero that ends it, as UTF-8 (a text in an old code page is read byte for byte). */
private fun infoText(item: InfoItem): String {
    var n = item.data.indexOf(0.toByte())
    if (n < 0) n = item.data.size
    return decodeUtf8Lenient(item.data, 0, n).trim()
}

private fun infoItem(id: String, text: String): InfoItem {
    val data = text.toByteArray(UTF8) + byteArrayOf(0)
    val raw = Buf().ascii(id).le32(data.size.toLong()).bytes(data)
    if (data.size % 2 == 1) raw.u8(0)
    return InfoItem(id, raw.toByteArray(), data)
}

private fun firstText(items: List<InfoItem>, ids: List<String>): String? =
    items.filter { it.id in ids }.map { infoText(it) }.firstOrNull { it.isNotEmpty() }

/** What the items say, field by field (the track number without the total: a WAV file has no field for it). */
private fun infoFields(items: List<InfoItem>): Map<TagField, String> {
    val m = LinkedHashMap<TagField, String>()
    for ((field, ids) in INFO_IDS) {
        val text = firstText(items, ids) ?: continue
        if (field == TagField.TRACK) {
            val number = splitPair(text).first
            if (number.isNotEmpty()) m[field] = number
        } else {
            m[field] = text
        }
    }
    return m
}

/** Takes the items named [ids] away and puts [fresh] where the first of them was (at the end when there was none). */
private fun replaceItems(list: MutableList<InfoItem>, ids: List<String>, fresh: List<InfoItem>) {
    val at = list.indexOfFirst { it.id in ids }
    list.removeAll { it.id in ids }
    list.addAll(if (at < 0) list.size else minOf(at, list.size), fresh)
}

private fun setInfo(list: MutableList<InfoItem>, field: TagField, text: String) {
    val ids = INFO_IDS.getValue(field)
    val existing = list.filter { it.id in ids }
    // The text that is there already stays as it is.
    if (text.isNotEmpty() && existing.size == 1 && infoText(existing[0]) == text) return
    val id = existing.firstOrNull()?.id ?: ids[0]
    replaceItems(list, ids, if (text.isEmpty()) emptyList() else listOf(infoItem(id, text)))
}

/** Changes the items as [fields] says: a new text makes one item, an empty text takes the field away, the other items stay. */
private fun infoApply(list: MutableList<InfoItem>, fields: Map<TagField, String>) {
    val changed = fields.filterKeys { it in INFO_IDS || it == TagField.TRACK_TOTAL }.mapValues { (field, text) -> cleanFieldText(field, text) }
    for ((field, text) in changed) {
        if (field == TagField.TRACK || field == TagField.TRACK_TOTAL) continue
        setInfo(list, field, text)
    }
    if (changed.containsKey(TagField.TRACK) || changed.containsKey(TagField.TRACK_TOTAL)) {
        val now = splitPair(firstText(list, INFO_IDS.getValue(TagField.TRACK)))
        val number = changed[TagField.TRACK] ?: now.first
        val total = changed[TagField.TRACK_TOTAL] ?: now.second
        // The total has no item of its own: it stays behind the number ("3/12").
        setInfo(list, TagField.TRACK, if (number.isEmpty()) "" else if (total.isEmpty()) number else "$number/$total")
    }
}

/* ---------- The ID3 chunk ---------- */

/** The ID3v2 tag in the data of an "id3 " chunk, or null when it is none or cannot be read. */
private fun parseId3Chunk(data: ByteArray): Id3Tag? {
    if (data.size < 10 || data.ascii(0, 3) != "ID3") return null
    val major = u8(data, 3)
    if (major < 2 || major > 4 || !isSyncSafe(data, 6)) return null
    val size = syncSafe(data, 6)
    if (10L + size > data.size) return null
    return try {
        parseId3Body(major, u8(data, 5), data.copyOfRange(10, 10 + size.toInt()))
    } catch (e: TagException) {
        null
    }
}

/** A chunk as bytes: its name, its size, the data and the pad. */
private fun chunkBytes(id: String, data: ByteArray): ByteArray {
    val b = Buf().ascii(id).le32(data.size.toLong()).bytes(data)
    if (data.size % 2 == 1) b.u8(0)
    return b.toByteArray()
}

private fun readChunkData(f: RandomAccessFile, c: RiffChunk): ByteArray {
    if (c.size > MAX_TAG_BYTES) throw TagException(TagProblem.TOO_BIG, "a chunk of tags is too big")
    return readExactly(f, c.dataStart, c.size.toInt())
}

/* ---------- The codec ---------- */

internal object RiffCodec : TagCodec {
    override fun read(file: File): TagData = RandomAccessFile(file, "r").use { f ->
        val riff = readRiff(f)
        val info = riff.chunks.firstOrNull { it.form == "INFO" }?.let { parseInfo(readChunkData(f, it), 4) }
        var fields: Map<TagField, String> = if (info != null) infoFields(info.items) else emptyMap()
        if (fields.isEmpty()) {
            // The text may be in an ID3 tag that the file carries as a chunk.
            val id3 = riff.chunks.firstOrNull { isId3Chunk(it) }?.let { parseId3Chunk(readChunkData(f, it)) }
            if (id3 != null) fields = id3Fields(id3).filterKeys { it in INFO_IDS }
        }
        TagData(AudioFormat.WAV, fields, null)
    }

    override fun write(source: File, target: File, edit: TagEdit) {
        rewrite(source, target) { src, out ->
            val riff = readRiff(src)
            // A WAV file has no place for a cover; a change that holds nothing else leaves the file as it is.
            val fields = edit.fields.filterKeys { it in INFO_IDS || it == TagField.TRACK_TOTAL }
            if (fields.isEmpty()) {
                copyRange(src, 0L, src.length(), out)
                return@rewrite
            }
            val infoChunk = riff.chunks.firstOrNull { it.form == "INFO" }
            val id3Chunk = riff.chunks.firstOrNull { isId3Chunk(it) }
            val oldInfo = infoChunk?.let { readChunkData(src, it) }
            val info = if (oldInfo != null) parseInfo(oldInfo, 4) else InfoList(ArrayList(), ByteArray(0))
            val oldId3 = id3Chunk?.let { readChunkData(src, it) }
            val id3 = oldId3?.let { parseId3Chunk(it) }
            // What the editor showed from the ID3 tag becomes part of the list, so that changing one field loses no other.
            if (id3 != null && infoFields(info.items).isEmpty()) {
                val old = id3Fields(id3).filterKeys { it in INFO_IDS }
                if (old.isNotEmpty()) infoApply(info.items, old)
            }
            infoApply(info.items, fields)
            if (id3 != null) id3Apply(id3, TagEdit(fields))

            // The list: kept as it is, or written anew (null: it is not written, because it is kept or because nothing is left in it).
            val infoBody = Buf().ascii("INFO")
            for (item in info.items) infoBody.bytes(item.raw)
            infoBody.bytes(info.tail)
            val infoBytes = infoBody.toByteArray()
            val infoKeep = oldInfo != null && infoBytes.contentEquals(oldInfo)
            val infoNew: ByteArray? = if (infoKeep || (info.items.isEmpty() && info.tail.isEmpty())) null else chunkBytes("LIST", infoBytes)
            // The ID3 chunk: the same.
            val id3Gone = id3 != null && id3.frames.isEmpty()
            val id3Data = if (id3 != null && !id3Gone) buildId3(id3) else null
            val id3Keep = !id3Gone && (id3Data == null || (oldId3 != null && id3Data.contentEquals(oldId3)))
            val id3New: ByteArray? = if (id3Data != null && !id3Keep) chunkBytes(id3Chunk!!.id, id3Data) else null

            fun lengthOf(c: RiffChunk): Long = when {
                c === infoChunk -> if (infoKeep) c.end - c.start else (infoNew?.size ?: 0).toLong()
                c === id3Chunk -> if (id3Keep) c.end - c.start else (id3New?.size ?: 0).toLong()
                else -> c.end - c.start
            }
            // A new list goes behind the last chunk, but never behind a sound chunk that goes on to the end of the file.
            val created = if (infoChunk == null) infoNew else null
            val insertAt = if (riff.chunks.last().toEnd) riff.chunks.size - 1 else riff.chunks.size
            var newChunksLength = created?.size?.toLong() ?: 0L
            for (c in riff.chunks) newChunksLength += lengthOf(c)
            // The size in the header is moved along when it was right; a size that was not right (0, or more than the file) stays, unless the
            // longer file would make it right by chance (a file that was cut a few bytes short): the file is read as it was read before then.
            val believed = riff.size >= 4L && riff.size + 8L <= riff.length
            val newLength = 12L + newChunksLength + (riff.length - riff.tailStart)
            val newSize = when {
                believed -> riff.size + (newChunksLength - (riff.tailStart - 12L))
                riff.size >= 4L && riff.size + 8L <= newLength -> newLength - 8L
                else -> riff.size
            }
            if (newSize > 0xFFFFFFFFL) throw TagException(TagProblem.TOO_BIG, "a WAV file cannot be longer than 4 GB")

            out.write(Buf().ascii("RIFF").le32(newSize).ascii("WAVE").toByteArray())
            for ((i, c) in riff.chunks.withIndex()) {
                if (i == insertAt && created != null) out.write(created)
                when {
                    c === infoChunk -> if (infoKeep) copyRange(src, c.start, c.end, out) else if (infoNew != null) out.write(infoNew)
                    c === id3Chunk -> if (id3Keep) copyRange(src, c.start, c.end, out) else if (id3New != null) out.write(id3New)
                    else -> copyRange(src, c.start, c.end, out)
                }
            }
            if (insertAt == riff.chunks.size && created != null) out.write(created)
            copyRange(src, riff.tailStart, riff.length, out)
        }
    }

    /**
     * The sound and everything else that is not a tag: every chunk except the INFO lists and the ID3 chunks, with its name and size
     * and its data (not the pad), in the order of the file, and what follows the last chunk.
     */
    override fun digest(file: File): String = RandomAccessFile(file, "r").use { f ->
        val riff = readRiff(f)
        val md = MessageDigest.getInstance("SHA-256")
        md.update(nameBytes("WAVE"))
        val buf = ByteArray(64 * 1024)
        fun feed(from: Long, to: Long) {
            f.seek(from)
            var left = to - from
            while (left > 0L) {
                val n = f.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n <= 0) throw TagException(TagProblem.DAMAGED, "the file ends too early")
                md.update(buf, 0, n)
                left -= n
            }
        }
        for (c in riff.chunks) {
            if (c.form == "INFO" || isId3Chunk(c)) continue
            md.update(nameBytes(c.id))
            md.update(Buf().le32(c.size).toByteArray())
            feed(c.dataStart, c.dataStart + c.size)
        }
        md.update(1)
        feed(riff.tailStart, riff.length)
        hex(md.digest())
    }
}
