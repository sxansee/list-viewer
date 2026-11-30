package app.fileviewer

/*
 * Small readers of the audio formats for the tests of the tag engine. They know nothing of the code that is tested: they take a
 * file apart the plain way and show what is in it, so that a test can say "this block is still there, byte for byte" or "every
 * page of this Ogg file has the right checksum" without asking the engine.
 */

object Rd {
    fun u8(b: ByteArray, i: Int): Int = b[i].toInt() and 0xFF
    fun be16(b: ByteArray, i: Int): Int = (u8(b, i) shl 8) or u8(b, i + 1)
    fun be24(b: ByteArray, i: Int): Int = (u8(b, i) shl 16) or be16(b, i + 1)
    fun be32(b: ByteArray, i: Int): Long = (be16(b, i).toLong() shl 16) or be16(b, i + 2).toLong()
    fun be64(b: ByteArray, i: Int): Long = (be32(b, i) shl 32) or be32(b, i + 4)
    fun le16(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)
    fun le32(b: ByteArray, i: Int): Long = le16(b, i).toLong() or (le16(b, i + 2).toLong() shl 16)
    fun le64(b: ByteArray, i: Int): Long = le32(b, i) or (le32(b, i + 4) shl 32)
    fun ascii(b: ByteArray, i: Int, n: Int): String = String(b, i, n, Charsets.ISO_8859_1)
    fun syncsafe(b: ByteArray, i: Int): Int = (u8(b, i) shl 21) or (u8(b, i + 1) shl 14) or (u8(b, i + 2) shl 7) or u8(b, i + 3)
}

/* ---------- ID3 ---------- */

class RawFrame(val id: String, val flags: Int, val body: ByteArray, val bytes: ByteArray)

/** An ID3v2 tag: its frames, where it ends (where the sound starts) and how many bytes of padding it has. */
class RawId3(val major: Int, val flags: Int, val frames: List<RawFrame>, val end: Int, val padding: Int) {
    fun ids(): List<String> = frames.map { it.id }
    fun all(id: String): List<RawFrame> = frames.filter { it.id == id }
    fun first(id: String): RawFrame? = frames.firstOrNull { it.id == id }
}

object Id3Rd {
    fun parse(b: ByteArray): RawId3? {
        if (b.size < 10 || Rd.ascii(b, 0, 3) != "ID3") return null
        val major = Rd.u8(b, 3)
        val end = 10 + Rd.syncsafe(b, 6)
        var pos = 10
        val frames = ArrayList<RawFrame>()
        while (pos + 10 <= end && b[pos] != 0.toByte()) {
            val size = if (major >= 4) Rd.syncsafe(b, pos + 4) else Rd.be32(b, pos + 4).toInt()
            frames.add(RawFrame(Rd.ascii(b, pos, 4), Rd.be16(b, pos + 8), b.copyOfRange(pos + 10, pos + 10 + size), b.copyOfRange(pos, pos + 10 + size)))
            pos += 10 + size
        }
        return RawId3(major, Rd.u8(b, 5), frames, end, end - pos)
    }

    /** The text of a text frame (the first string of it). */
    fun textOf(f: RawFrame): String {
        val d = f.body.copyOfRange(1, f.body.size)
        val s = when (Rd.u8(f.body, 0)) {
            0 -> String(d, Charsets.ISO_8859_1)
            1 -> if (d.size >= 2 && Rd.u8(d, 0) == 0xFE) String(d, 2, d.size - 2, Charsets.UTF_16BE) else String(d, 2, d.size - 2, Charsets.UTF_16LE)
            2 -> String(d, Charsets.UTF_16BE)
            else -> String(d, Charsets.UTF_8)
        }
        return s.trimEnd('\u0000')
    }
}

/* ---------- RIFF ---------- */

class RawChunk(val id: String, val start: Int, val size: Int, val data: ByteArray, val bytes: ByteArray)

class RawRiff(val declared: Long, val chunks: List<RawChunk>, val end: Int) {
    fun all(id: String): List<RawChunk> = chunks.filter { it.id == id }
    fun first(id: String): RawChunk? = chunks.firstOrNull { it.id == id }
}

object RiffRd {
    fun parse(b: ByteArray): RawRiff {
        val declared = Rd.le32(b, 4)
        val limit = if (declared + 8 <= b.size) (declared + 8).toInt() else b.size
        var pos = 12
        val out = ArrayList<RawChunk>()
        while (pos + 8 <= limit) {
            val size = Rd.le32(b, pos + 4).toInt()
            val dataEnd = pos + 8 + size
            if (size < 0 || dataEnd > limit) break
            val padded = if (size % 2 == 1 && dataEnd < limit) dataEnd + 1 else dataEnd
            out.add(RawChunk(Rd.ascii(b, pos, 4), pos, size, b.copyOfRange(pos + 8, dataEnd), b.copyOfRange(pos, padded)))
            pos = padded
        }
        return RawRiff(declared, out, pos)
    }

    /** The items of a LIST/INFO chunk: the name and the text. */
    fun infoItems(c: RawChunk): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        var pos = 4
        while (pos + 8 <= c.data.size) {
            val size = Rd.le32(c.data, pos + 4).toInt()
            if (pos + 8 + size > c.data.size) break
            val text = String(c.data, pos + 8, size, Charsets.UTF_8).trimEnd('\u0000')
            out.add(Pair(Rd.ascii(c.data, pos, 4), text))
            pos += 8 + size + (size % 2)
        }
        return out
    }
}

/* ---------- FLAC ---------- */

class RawBlock(val type: Int, val last: Boolean, val data: ByteArray)

class RawFlac(val prefix: ByteArray, val blocks: List<RawBlock>, val audioStart: Int) {
    fun all(type: Int): List<RawBlock> = blocks.filter { it.type == type }
}

class RawPicture(val type: Int, val mime: String, val description: String, val image: ByteArray)

object FlacRd {
    fun parse(b: ByteArray): RawFlac {
        var pos = 0
        if (Rd.ascii(b, 0, 3) == "ID3") pos = 10 + Rd.syncsafe(b, 6)
        val prefix = b.copyOfRange(0, pos)
        check(Rd.ascii(b, pos, 4) == "fLaC") { "no FLAC marker" }
        pos += 4
        val blocks = ArrayList<RawBlock>()
        while (true) {
            val h = Rd.u8(b, pos)
            val length = Rd.be24(b, pos + 1)
            blocks.add(RawBlock(h and 0x7F, (h and 0x80) != 0, b.copyOfRange(pos + 4, pos + 4 + length)))
            pos += 4 + length
            if ((h and 0x80) != 0) break
        }
        return RawFlac(prefix, blocks, pos)
    }

    /** The vendor and the lines of a block of Vorbis comments. */
    fun comments(d: ByteArray, from: Int = 0): Pair<String, List<String>> {
        var pos = from
        val vendorLength = Rd.le32(d, pos).toInt()
        val vendor = String(d, pos + 4, vendorLength, Charsets.UTF_8)
        pos += 4 + vendorLength
        val count = Rd.le32(d, pos).toInt()
        pos += 4
        val lines = ArrayList<String>()
        for (i in 0 until count) {
            val n = Rd.le32(d, pos).toInt()
            lines.add(String(d, pos + 4, n, Charsets.UTF_8))
            pos += 4 + n
        }
        return Pair(vendor, lines)
    }

    fun picture(d: ByteArray): RawPicture {
        var pos = 0
        val type = Rd.be32(d, pos).toInt()
        val mimeLength = Rd.be32(d, pos + 4).toInt()
        val mime = Rd.ascii(d, pos + 8, mimeLength)
        pos += 8 + mimeLength
        val descriptionLength = Rd.be32(d, pos).toInt()
        val description = String(d, pos + 4, descriptionLength, Charsets.UTF_8)
        pos += 4 + descriptionLength + 16
        val n = Rd.be32(d, pos).toInt()
        return RawPicture(type, mime, description, d.copyOfRange(pos + 4, pos + 4 + n))
    }
}

/* ---------- Ogg ---------- */

class RawPage(
    val start: Int, val flags: Int, val granule: Long, val serial: Long, val seq: Long,
    val crcOk: Boolean, val lacing: IntArray, val body: ByteArray, val bytes: ByteArray
)

object OggRd {
    /** The Ogg checksum, bit by bit: CRC-32 of polynomial 0x04C11DB7, no reflection, start 0, no final xor. */
    fun crc(page: ByteArray): Long {
        var c = 0
        for (x in page) {
            c = c xor ((x.toInt() and 0xFF) shl 24)
            for (k in 0 until 8) c = if (c < 0) (c shl 1) xor 0x04C11DB7 else c shl 1
        }
        return c.toLong() and 0xFFFFFFFFL
    }

    /** All the pages of the file; they must follow each other from the first byte to the last. */
    fun pages(b: ByteArray): List<RawPage> {
        val out = ArrayList<RawPage>()
        var pos = 0
        while (pos < b.size) {
            check(pos + 27 <= b.size && Rd.ascii(b, pos, 4) == "OggS") { "no page at $pos" }
            val n = Rd.u8(b, pos + 26)
            val lacing = IntArray(n) { Rd.u8(b, pos + 27 + it) }
            val total = 27 + n + lacing.sum()
            check(pos + total <= b.size) { "the page at $pos is cut short" }
            val bytes = b.copyOfRange(pos, pos + total)
            val stored = Rd.le32(bytes, 22)
            val zeroed = bytes.copyOf()
            for (k in 22 until 26) zeroed[k] = 0
            out.add(RawPage(pos, Rd.u8(b, pos + 5), Rd.le64(b, pos + 6), Rd.le32(b, pos + 14), Rd.le32(b, pos + 18), crc(zeroed) == stored, lacing, bytes.copyOfRange(27 + n, total), bytes))
            pos += total
        }
        return out
    }

    /** The whole packets that the pages hold, in order (a packet that is not finished on the last page is left out). */
    fun packets(pages: List<RawPage>): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var current = java.io.ByteArrayOutputStream()
        for (p in pages) {
            var at = 0
            for (v in p.lacing) {
                current.write(p.body, at, v)
                at += v
                if (v < 255) {
                    out.add(current.toByteArray())
                    current = java.io.ByteArrayOutputStream()
                }
            }
        }
        return out
    }

    /** How many pages the first [packetCount] packets take (the last of them ends on the last of those pages). */
    fun pagesOfPackets(pages: List<RawPage>, packetCount: Int): Int {
        var seen = 0
        for ((i, p) in pages.withIndex()) {
            for (v in p.lacing) if (v < 255) seen++
            if (seen >= packetCount) return i + 1
        }
        return pages.size
    }
}

/* ---------- MP4 ---------- */

class RawBox(val type: String, val start: Int, val payload: Int, val end: Int)

object Mp4Rd {
    fun boxes(b: ByteArray, from: Int = 0, to: Int = b.size): List<RawBox> {
        val out = ArrayList<RawBox>()
        var pos = from
        while (pos + 8 <= to) {
            var size = Rd.be32(b, pos)
            var header = 8
            if (size == 1L) {
                size = Rd.be64(b, pos + 8)
                header = 16
            } else if (size == 0L) {
                size = (to - pos).toLong()
            }
            out.add(RawBox(Rd.ascii(b, pos + 4, 4), pos, pos + header, (pos + size).toInt()))
            pos += size.toInt()
        }
        return out
    }

    /** The box at the end of the path (names from the top of the file; a "meta" box has four bytes before its boxes). */
    fun find(b: ByteArray, vararg path: String): RawBox? {
        var kids = boxes(b)
        var found: RawBox? = null
        for (name in path) {
            found = kids.firstOrNull { it.type == name } ?: return null
            kids = boxes(b, found.payload + (if (name == "meta") 4 else 0), found.end)
        }
        return found
    }

    /** The chunk offsets of the first track (stco or co64). */
    fun offsets(b: ByteArray): List<Long> {
        val stbl = find(b, "moov", "trak", "mdia", "minf", "stbl") ?: return emptyList()
        val table = boxes(b, stbl.payload, stbl.end).first { it.type == "stco" || it.type == "co64" }
        val count = Rd.be32(b, table.payload + 4).toInt()
        val out = ArrayList<Long>()
        for (i in 0 until count) out.add(if (table.type == "co64") Rd.be64(b, table.payload + 8 + 8 * i) else Rd.be32(b, table.payload + 8 + 4 * i))
        return out
    }

    /** The items of moov/udta/meta/ilst. */
    fun items(b: ByteArray): List<RawBox> {
        val ilst = find(b, "moov", "udta", "meta", "ilst") ?: return emptyList()
        return boxes(b, ilst.payload, ilst.end)
    }

    /** The bytes of the data box inside [item] after its eight bytes of kind and language. */
    fun valueOf(b: ByteArray, item: RawBox): ByteArray {
        val data = boxes(b, item.payload, item.end).first { it.type == "data" }
        return b.copyOfRange(data.payload + 8, data.end)
    }

    fun textOf(b: ByteArray, item: RawBox): String = String(valueOf(b, item), Charsets.UTF_8)

    /** The top-level boxes as their names. */
    fun names(b: ByteArray): List<String> = boxes(b).map { it.type }
}
