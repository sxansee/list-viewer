package app.fileviewer

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/*
 * M4A tags (MP4 audio: AAC and ALAC in a .m4a file). The tags are the iTunes metadata in moov/udta/meta/ilst: one item per field,
 * each with a "data" box that says what kind of value it holds. Only the items the person changed are rebuilt; every other item
 * (and every other box of the file) is copied as it was found.
 *
 * Changing the tags changes the size of the moov box. When the sound (mdat) is behind moov, which is how files made for streaming
 * look, every chunk of it moves, so the offsets in the sample tables (stco and co64) are shifted by the difference. When the sound
 * is in front of moov, nothing moves. A fragmented MP4 (moof boxes, as in streaming segments) is refused: its offsets live elsewhere.
 */

private val EMPTY = ByteArray(0)
private const val TRACK_MAX = 65535

private const val I_TITLE = "©nam"
private const val I_ARTIST = "©ART"
private const val I_ALBUM = "©alb"
private const val I_ALBUM_ARTIST = "aART"
private const val I_YEAR = "©day"
private const val I_COMPOSER = "©wrt"
private const val I_GENRE = "©gen"
private const val I_GENRE_NUMBER = "gnre"
private const val I_COMMENT = "©cmt"
private const val I_LYRICS = "©lyr"
private const val I_TRACK = "trkn"
private const val I_DISC = "disk"
private const val I_COVER = "covr"

/* ---------- Boxes in a buffer ---------- */

/** A box inside a buffer: where its header [start]s, how long the [header] is (8, or 16 when the size needs 64 bits) and where it [end]s. */
private class Mp4Box(val type: String, val start: Int, val header: Int, val end: Int) {
    val payload: Int get() = start + header
}

/** True when the four bytes at [i] can be the name of a box: printable characters (the copyright sign counts). */
private fun plausibleName(b: ByteArray, i: Int): Boolean {
    for (k in 0 until 4) {
        val c = u8(b, i + k)
        if (c < 0x20 || (c > 0x7E && c != 0xA9)) return false
    }
    return true
}

/**
 * The boxes that lie one after the other in [from] until [to] of [b]. What is left at the end (a terminating zero, padding) is not
 * a box and is not returned; the caller keeps it. A box that does not fit means the file is damaged.
 */
private fun childrenOf(b: ByteArray, from: Int, to: Int): List<Mp4Box> {
    val out = ArrayList<Mp4Box>()
    var pos = from
    while (pos + 8 <= to) {
        var size = be32(b, pos)
        // Zeros to the end are padding.
        if (size == 0L && be32(b, pos + 4) == 0L) break
        var header = 8
        if (size == 1L) {
            if (pos + 16 > to) throw TagException(TagProblem.DAMAGED, "a box is cut short")
            size = be64(b, pos + 8)
            header = 16
        } else if (size == 0L) {
            size = (to - pos).toLong()
        }
        if (size < header || pos + size > to) throw TagException(TagProblem.DAMAGED, "a box does not fit in the box around it")
        if (!plausibleName(b, pos + 4)) throw TagException(TagProblem.DAMAGED, "a box has no valid name")
        out.add(Mp4Box(b.ascii(pos + 4, 4), pos, header, (pos + size).toInt()))
        pos += size.toInt()
    }
    return out
}

/** The one box that makes up all of [b]. */
private fun rootBox(b: ByteArray): Mp4Box {
    val kids = childrenOf(b, 0, b.size)
    if (kids.size != 1 || kids[0].end != b.size) throw TagException(TagProblem.DAMAGED, "the box is not what its size says")
    return kids[0]
}

private fun child(b: ByteArray, parent: Mp4Box, type: String): Mp4Box? =
    childrenOf(b, parent.payload, parent.end).firstOrNull { it.type == type }

/* ---------- A box tree that can be changed ---------- */

/**
 * A box that is either still bytes ([raw]) or opened into its [kids]. A box that is opened is written again from its own
 * [prefix] (the version and flags of a "meta" box), its kids and its [tail] (the zeros that ended it). Everything that is not
 * opened is written back byte for byte.
 */
private class Mp4Node(val type: String, var prefix: ByteArray, var kids: MutableList<Mp4Node>?, var raw: ByteArray?, var tail: ByteArray)

private fun leafNode(b: ByteArray, x: Mp4Box): Mp4Node = Mp4Node(x.type, EMPTY, null, b.copyOfRange(x.start, x.end), EMPTY)

/** A box of the kind [type] holding [payload], as a node that is not opened. */
private fun rawNode(type: String, payload: ByteArray): Mp4Node =
    Mp4Node(type, EMPTY, null, Buf().be32(8L + payload.size).ascii(type).bytes(payload).toByteArray(), EMPTY)

/** How many bytes a "meta" box has before its boxes: 4 (version and flags) in MP4, none in the older QuickTime form. */
private fun metaPrefix(b: ByteArray, x: Mp4Box): Int = if (x.payload + 4 <= x.end && be32(b, x.payload) == 0L) 4 else 0

/** Opens [n] so that its kids can be changed. [meta] says that the box is a "meta" box. */
private fun open(n: Mp4Node, meta: Boolean = false): Mp4Node {
    if (n.kids != null) return n
    val raw = n.raw ?: throw TagException(TagProblem.DAMAGED, "a box has no content")
    val x = rootBox(raw)
    val from = x.payload + (if (meta) metaPrefix(raw, x) else 0)
    val kids = childrenOf(raw, from, x.end)
    val tailStart = if (kids.isEmpty()) from else kids.last().end
    n.prefix = raw.copyOfRange(x.payload, from)
    n.kids = kids.map { leafNode(raw, it) }.toMutableList()
    n.tail = raw.copyOfRange(tailStart, x.end)
    n.raw = null
    return n
}

private fun bytesOf(n: Mp4Node): ByteArray {
    val kids = n.kids ?: return n.raw ?: EMPTY
    val parts = kids.map { bytesOf(it) }
    var total = 8L + n.prefix.size + n.tail.size
    for (p in parts) total += p.size
    if (total > MAX_TAG_BYTES) throw TagException(TagProblem.TOO_BIG, "the metadata is too big")
    val out = Buf().be32(total).ascii(n.type).bytes(n.prefix)
    for (p in parts) out.bytes(p)
    return out.bytes(n.tail).toByteArray()
}

/** The boxes of a file that this code cares about, found inside moov. [ilst] is the list of items (null when the file has none). */
private class Mp4Located(val root: Mp4Node, val udta: Mp4Node?, val meta: Mp4Node?, val ilst: Mp4Node?)

/** True for a "meta" box of the kind iTunes uses (handler "mdir"); a box without a handler is taken for one. */
private fun isMdirMeta(n: Mp4Node): Boolean {
    val raw = n.raw ?: return true
    val x = rootBox(raw)
    val hdlr = childrenOf(raw, x.payload + metaPrefix(raw, x), x.end).firstOrNull { it.type == "hdlr" } ?: return true
    return hdlr.end - hdlr.payload >= 12 && raw.ascii(hdlr.payload + 8, 4) == "mdir"
}

private fun locate(moov: ByteArray): Mp4Located {
    if (rootBox(moov).type != "moov") throw TagException(TagProblem.DAMAGED, "moov is not a moov box")
    val root = open(Mp4Node("moov", EMPTY, null, moov, EMPTY))
    val rootKids = root.kids ?: throw TagException(TagProblem.DAMAGED, "moov has no content")
    if (rootKids.any { it.type == "mvex" }) throw TagException(TagProblem.UNSUPPORTED, "a fragmented MP4 file")
    val udta = rootKids.firstOrNull { it.type == "udta" }?.let { open(it) }
    var meta: Mp4Node? = udta?.kids?.firstOrNull { it.type == "meta" && isMdirMeta(it) }
    if (meta == null) meta = rootKids.firstOrNull { it.type == "meta" && isMdirMeta(it) }
    val opened = meta?.let { open(it, meta = true) }
    val ilst = opened?.kids?.firstOrNull { it.type == "ilst" }?.let { open(it) }
    return Mp4Located(root, udta, opened, ilst)
}

/* ---------- Items ---------- */

/** One "data" box of an item: the kind of value [type] (1 is UTF-8 text, 13 a JPEG, 14 a PNG, 0 numbers) and the value. */
private class Mp4Data(val type: Int, val bytes: ByteArray)

private fun dataOf(item: Mp4Node): List<Mp4Data> {
    val raw = item.raw ?: return emptyList()
    val x = rootBox(raw)
    val out = ArrayList<Mp4Data>()
    for (k in childrenOf(raw, x.payload, x.end)) {
        if (k.type != "data" || k.end - k.payload < 8) continue
        out.add(Mp4Data((be32(raw, k.payload) and 0xFFFFFFL).toInt(), raw.copyOfRange(k.payload + 8, k.end)))
    }
    return out
}

private fun dataBox(type: Int, payload: ByteArray): ByteArray =
    Buf().be32(16L + payload.size).ascii("data").be32(type.toLong() and 0xFFFFFFL).be32(0L).bytes(payload).toByteArray()

private fun itemNode(name: String, dataBox: ByteArray): Mp4Node = rawNode(name, dataBox)

private fun textNode(name: String, text: String): Mp4Node = itemNode(name, dataBox(1, text.toByteArray(UTF8)))

/** The text of an item: its first value, when that is text. */
private fun textOf(item: Mp4Node): String? {
    val d = dataOf(item).firstOrNull() ?: return null
    return when (d.type) {
        1, 0 -> decodeUtf8Lenient(d.bytes)
        2 -> String(d.bytes, Charsets.UTF_16BE)
        else -> null
    }?.takeIf { it.isNotEmpty() }
}

/** Number and total of a "trkn" or "disk" item; zero means that there is none. */
private fun numberPair(item: Mp4Node?): Pair<String, String> {
    val d = (if (item == null) null else dataOf(item).firstOrNull()) ?: return Pair("", "")
    fun s(v: Long) = if (v > 0L) v.toString() else ""
    if (d.type == 1) return splitPair(String(d.bytes, UTF8))
    if (d.bytes.size >= 6) return Pair(s(be16(d.bytes, 2).toLong()), s(be16(d.bytes, 4).toLong()))
    // A track number stored as a plain integer (type 21).
    if (d.bytes.isNotEmpty() && d.bytes.size <= 4) {
        var v = 0L
        for (x in d.bytes) v = (v shl 8) or (x.toLong() and 0xFF)
        return Pair(s(v), "")
    }
    return Pair("", "")
}

private fun pairPayload(number: String, total: String): ByteArray {
    fun n(s: String): Int = minOf(s.toLongOrNull() ?: 0L, TRACK_MAX.toLong()).toInt()
    return Buf().be16(0).be16(n(number)).be16(n(total)).be16(0).toByteArray()
}

/** The genre of a "gnre" item: a number that is one more than the ID3 genre number. */
private fun genreOfNumber(item: Mp4Node?): String? {
    val d = (if (item == null) null else dataOf(item).firstOrNull()) ?: return null
    if (d.bytes.size < 2) return null
    val index = be16(d.bytes, 0) - 1
    return if (index >= 0) genreName(index) else null
}

private fun mp4Fields(items: List<Mp4Node>): Map<TagField, String> {
    val m = LinkedHashMap<TagField, String>()
    fun item(name: String): Mp4Node? = items.firstOrNull { it.type == name }
    fun put(field: TagField, value: String?) {
        if (!value.isNullOrEmpty()) m[field] = value
    }
    fun text(name: String): String? = item(name)?.let { textOf(it) }
    put(TagField.TITLE, text(I_TITLE))
    put(TagField.ARTIST, text(I_ARTIST))
    put(TagField.ALBUM, text(I_ALBUM))
    put(TagField.ALBUM_ARTIST, text(I_ALBUM_ARTIST))
    put(TagField.COMPOSER, text(I_COMPOSER))
    put(TagField.YEAR, text(I_YEAR))
    val track = numberPair(item(I_TRACK))
    put(TagField.TRACK, track.first)
    put(TagField.TRACK_TOTAL, track.second)
    val disc = numberPair(item(I_DISC))
    put(TagField.DISC, disc.first)
    put(TagField.DISC_TOTAL, disc.second)
    put(TagField.GENRE, text(I_GENRE) ?: genreOfNumber(item(I_GENRE_NUMBER)))
    put(TagField.COMMENT, text(I_COMMENT))
    put(TagField.LYRICS, text(I_LYRICS))
    return m
}

private fun mp4Cover(items: List<Mp4Node>): TagCover? {
    val item = items.firstOrNull { it.type == I_COVER } ?: return null
    for (d in dataOf(item)) {
        val mime = imageMime(d.bytes) ?: continue
        return TagCover(d.bytes, mime)
    }
    return null
}

/** Puts [node] where the first of the items with its name was and takes the others with that name away; a null [node] only takes them away. */
private fun setItem(items: MutableList<Mp4Node>, name: String, node: Mp4Node?) {
    val at = items.indexOfFirst { it.type == name }
    items.removeAll { it.type == name }
    if (node != null) items.add(if (at < 0) items.size else minOf(at, items.size), node)
}

private fun setText(items: MutableList<Mp4Node>, name: String, text: String) {
    setItem(items, name, if (text.isEmpty()) null else textNode(name, text))
}

private fun setPair(items: MutableList<Mp4Node>, name: String, number: String, total: String) {
    setItem(items, name, if (number.isEmpty() && total.isEmpty()) null else itemNode(name, dataBox(0, pairPayload(number, total))))
}

/** Changes the [items] as [edit] says. */
private fun mp4Apply(items: MutableList<Mp4Node>, edit: TagEdit) {
    val changed = edit.fields.mapValues { (field, text) -> cleanFieldText(field, text) }
    fun has(field: TagField) = changed.containsKey(field)
    for ((field, text) in changed) {
        when (field) {
            TagField.TITLE -> setText(items, I_TITLE, text)
            TagField.ARTIST -> setText(items, I_ARTIST, text)
            TagField.ALBUM -> setText(items, I_ALBUM, text)
            TagField.ALBUM_ARTIST -> setText(items, I_ALBUM_ARTIST, text)
            TagField.COMPOSER -> setText(items, I_COMPOSER, text)
            TagField.YEAR -> setText(items, I_YEAR, text)
            TagField.COMMENT -> setText(items, I_COMMENT, text)
            TagField.LYRICS -> setText(items, I_LYRICS, text)
            TagField.GENRE -> {
                setText(items, I_GENRE, text)
                // The numbered genre would compete with the written one.
                setItem(items, I_GENRE_NUMBER, null)
            }
            else -> {}
        }
    }
    if (has(TagField.TRACK) || has(TagField.TRACK_TOTAL)) {
        val now = numberPair(items.firstOrNull { it.type == I_TRACK })
        setPair(items, I_TRACK, changed[TagField.TRACK] ?: now.first, changed[TagField.TRACK_TOTAL] ?: now.second)
    }
    if (has(TagField.DISC) || has(TagField.DISC_TOTAL)) {
        val now = numberPair(items.firstOrNull { it.type == I_DISC })
        setPair(items, I_DISC, changed[TagField.DISC] ?: now.first, changed[TagField.DISC_TOTAL] ?: now.second)
    }
    when (val c = edit.cover) {
        is CoverChange.Keep -> {}
        is CoverChange.Remove -> setItem(items, I_COVER, null)
        is CoverChange.Replace -> {
            val type = if (c.cover.mime == "image/png") 14 else 13
            setItem(items, I_COVER, itemNode(I_COVER, dataBox(type, c.cover.data)))
        }
    }
}

/* ---------- The sample tables ---------- */

/** The stco and co64 boxes of every track of the moov box [moov]: the tables that say where the chunks of sound are in the file. */
private fun offsetTables(moov: ByteArray): List<Mp4Box> {
    val root = rootBox(moov)
    val out = ArrayList<Mp4Box>()
    for (trak in childrenOf(moov, root.payload, root.end)) {
        if (trak.type != "trak") continue
        val mdia = child(moov, trak, "mdia") ?: continue
        val minf = child(moov, mdia, "minf") ?: continue
        val stbl = child(moov, minf, "stbl") ?: continue
        for (t in childrenOf(moov, stbl.payload, stbl.end)) {
            if (t.type == "stco" || t.type == "co64") out.add(t)
        }
    }
    return out
}

/** How many entries a table has and where the first one is. */
private fun tableEntries(moov: ByteArray, t: Mp4Box): Pair<Int, Int> {
    val width = if (t.type == "co64") 8 else 4
    if (t.end - t.payload < 8) throw TagException(TagProblem.DAMAGED, "a table of chunk offsets is cut short")
    val count = be32(moov, t.payload + 4)
    val first = t.payload + 8
    if (count > (t.end - first).toLong() / width) throw TagException(TagProblem.DAMAGED, "a table of chunk offsets is longer than its box")
    return Pair(count.toInt(), first)
}

/** Every chunk offset of the moov box [moov], track after track. */
private fun chunkOffsets(moov: ByteArray): LongArray {
    val tables = offsetTables(moov)
    var total = 0
    for (t in tables) total += tableEntries(moov, t).first
    val out = LongArray(total)
    var k = 0
    for (t in tables) {
        val (count, first) = tableEntries(moov, t)
        val wide = t.type == "co64"
        for (i in 0 until count) {
            out[k++] = if (wide) be64(moov, first + i * 8) else be32(moov, first + i * 4)
        }
    }
    return out
}

/**
 * Moves the chunk offsets of [moov] that lie behind the old moov box (which ended at [oldEnd] in the file) by [delta]. An offset
 * in front of the box stays; one inside it means that the file is not what it says.
 */
private fun shiftOffsets(moov: ByteArray, oldStart: Long, oldEnd: Long, delta: Long) {
    if (delta == 0L) return
    for (t in offsetTables(moov)) {
        val (count, first) = tableEntries(moov, t)
        val wide = t.type == "co64"
        for (i in 0 until count) {
            val at = first + i * (if (wide) 8 else 4)
            val v = if (wide) be64(moov, at) else be32(moov, at)
            if (v >= oldEnd) {
                val moved = v + delta
                if (moved < 0L || (!wide && moved > 0xFFFFFFFFL)) throw TagException(TagProblem.TOO_BIG, "a chunk offset does not fit")
                if (wide) putBe64(moov, at, moved) else putBe32(moov, at, moved)
            } else if (v >= oldStart) {
                throw TagException(TagProblem.DAMAGED, "a chunk of sound lies inside the moov box")
            }
        }
    }
}

private fun putBe32(b: ByteArray, i: Int, v: Long) {
    b[i] = (v shr 24).toByte()
    b[i + 1] = (v shr 16).toByte()
    b[i + 2] = (v shr 8).toByte()
    b[i + 3] = v.toByte()
}

private fun putBe64(b: ByteArray, i: Int, v: Long) {
    putBe32(b, i, v ushr 32)
    putBe32(b, i + 4, v and 0xFFFFFFFFL)
}

/* ---------- The file ---------- */

/** A box at the top of the file: where it starts, how long its header is and where it ends. */
private class Mp4Top(val type: String, val start: Long, val header: Int, val end: Long)

/**
 * The boxes at the top level of [f]. A last box that is longer than the file (a download that was cut) ends where the file ends.
 * Scanning stops at bytes that are not a box (junk behind the last one): they stay with the file, and are copied as they are.
 */
private fun scanTop(f: RandomAccessFile): List<Mp4Top> {
    val len = f.length()
    val out = ArrayList<Mp4Top>()
    var pos = 0L
    while (pos + 8 <= len) {
        val h = readUpTo(f, pos, 16)
        var size = be32(h, 0)
        var header = 8
        if (!plausibleName(h, 4)) break
        if (size == 1L) {
            if (h.size < 16) throw TagException(TagProblem.DAMAGED, "a box is cut short")
            size = be64(h, 8)
            header = 16
        } else if (size == 0L) {
            size = len - pos
        }
        if (size < header) throw TagException(TagProblem.DAMAGED, "a box is shorter than its own header")
        var end = pos + size
        val type = h.ascii(4, 4)
        if (end > len) {
            if (type == "moov") throw TagException(TagProblem.DAMAGED, "the file ends inside the moov box")
            end = len
        }
        out.add(Mp4Top(type, pos, header, end))
        pos = end
    }
    return out
}

private fun moovOf(top: List<Mp4Top>): Mp4Top {
    if (top.any { it.type == "moof" }) throw TagException(TagProblem.UNSUPPORTED, "a fragmented MP4 file")
    val moovs = top.filter { it.type == "moov" }
    if (moovs.isEmpty()) throw TagException(TagProblem.DAMAGED, "the file has no moov box")
    if (moovs.size > 1) throw TagException(TagProblem.UNSUPPORTED, "the file has more than one moov box")
    if (moovs[0].end - moovs[0].start > MAX_TAG_BYTES) throw TagException(TagProblem.TOO_BIG, "the moov box is too big")
    return moovs[0]
}

private fun readMoov(f: RandomAccessFile, moov: Mp4Top): ByteArray = readExactly(f, moov.start, (moov.end - moov.start).toInt())

internal object Mp4Codec : TagCodec {
    override fun read(file: File): TagData = RandomAccessFile(file, "r").use { f ->
        val moov = readMoov(f, moovOf(scanTop(f)))
        val items = locate(moov).ilst?.kids ?: emptyList<Mp4Node>()
        TagData(AudioFormat.M4A, mp4Fields(items), mp4Cover(items))
    }

    override fun write(source: File, target: File, edit: TagEdit) {
        rewrite(source, target) { src, out ->
            val top = moovOf(scanTop(src))
            val old = readMoov(src, top)
            val loc = locate(old)
            val items: MutableList<Mp4Node> = loc.ilst?.kids ?: ArrayList()
            mp4Apply(items, edit)
            var moov = old
            if (loc.ilst != null || items.isNotEmpty()) {
                if (loc.ilst == null) {
                    // The file had no list of items: make it, inside a "meta" box of its own if there is none, inside "udta".
                    val ilst = Mp4Node("ilst", EMPTY, items, null, EMPTY)
                    var meta = loc.meta
                    if (meta == null) {
                        val hdlr = Buf().be32(0L).be32(0L).ascii("mdir").ascii("appl").be32(0L).be32(0L).u8(0).toByteArray()
                        meta = Mp4Node("meta", Buf().be32(0L).toByteArray(), ArrayList(listOf(rawNode("hdlr", hdlr))), null, EMPTY)
                        val udta = loc.udta ?: Mp4Node("udta", EMPTY, ArrayList(), null, EMPTY).also { loc.root.kids?.add(it) }
                        udta.kids?.add(meta)
                    }
                    meta.kids?.add(ilst)
                }
                moov = bytesOf(loc.root)
                shiftOffsets(moov, top.start, top.end, moov.size.toLong() - old.size.toLong())
            }
            copyRange(src, 0L, top.start, out)
            out.write(moov)
            copyRange(src, top.end, src.length(), out)
        }
    }

    /**
     * The sound of the file: the contents of its mdat boxes, and the first bytes of every chunk of sound as the sample tables
     * point to it (never more than the box of sound holds). The second part is what proves that the offsets were moved right when
     * the moov box changed its size.
     */
    override fun digest(file: File): String = RandomAccessFile(file, "r").use { f ->
        val top = scanTop(f)
        val moov = readMoov(f, moovOf(top))
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        for (a in top) {
            if (a.type != "mdat") continue
            var pos = a.start + a.header
            f.seek(pos)
            while (pos < a.end) {
                val n = f.read(buf, 0, minOf(buf.size.toLong(), a.end - pos).toInt())
                if (n <= 0) throw TagException(TagProblem.DAMAGED, "the file ends too early")
                md.update(buf, 0, n)
                pos += n
            }
        }
        val sound = top.filter { it.type == "mdat" }
        for (offset in chunkOffsets(moov)) {
            // Only what lies inside a box of sound counts: the bytes behind it (the moov box, for one) change with the tags.
            val box = sound.firstOrNull { offset >= it.start + it.header && offset < it.end } ?: continue
            md.update(readUpTo(f, offset, minOf(32L, box.end - offset).toInt()))
        }
        hex(md.digest())
    }
}
