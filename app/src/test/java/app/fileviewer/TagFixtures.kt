package app.fileviewer

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32

/*
 * What the tests of the tag engine share: tiny audio files of every format, built here byte by byte (no files are checked in),
 * and a few helpers. The readers that check the results are in TagReaders.kt; neither file uses the code that is tested, so a
 * test compares the engine with something other than itself.
 */

/** Runs [body] with an empty folder that is deleted afterwards. */
fun <T> inTempDir(body: (File) -> T): T {
    val dir = java.nio.file.Files.createTempDirectory("tagtest").toFile()
    try {
        return body(dir)
    } finally {
        dir.deleteRecursively()
    }
}

/** Writes [bytes] to the file [name] in this folder. */
fun File.put(name: String, bytes: ByteArray): File = File(this, name).also { it.writeBytes(bytes) }

/** The problem that [body] runs into, or null when it does not (any other failure is a failure of the test). */
fun problemOf(body: () -> Unit): TagProblem? = try {
    body()
    null
} catch (e: TagException) {
    e.problem
}

/** [source] written with [edit] into a new file next to it; the new file is returned. */
fun edited(source: File, edit: TagEdit): File {
    val out = File(source.parentFile, "edited-" + source.name)
    writeTags(source, out, edit)
    return out
}

fun edit(vararg fields: Pair<TagField, String>, cover: CoverChange = CoverChange.Keep): TagEdit = TagEdit(mapOf(*fields), cover)

/** The bytes from [from] of [b] to its end. */
fun tailOf(b: ByteArray, from: Int): ByteArray = b.copyOfRange(from, b.size)

/** A growing row of bytes. */
class Bld {
    private val s = ByteArrayOutputStream()

    val size: Int get() = s.size()

    fun u8(v: Int): Bld { s.write(v and 0xFF); return this }

    fun be16(v: Int): Bld { u8(v shr 8); return u8(v) }

    fun be24(v: Int): Bld { u8(v shr 16); return be16(v) }

    fun be32(v: Long): Bld { be16((v shr 16).toInt()); return be16(v.toInt()) }

    fun be64(v: Long): Bld { be32(v ushr 32); return be32(v and 0xFFFFFFFFL) }

    fun le16(v: Int): Bld { u8(v); return u8(v shr 8) }

    fun le32(v: Long): Bld { le16(v.toInt()); return le16((v shr 16).toInt()) }

    fun le64(v: Long): Bld { le32(v and 0xFFFFFFFFL); return le32(v ushr 32) }

    fun syncsafe(v: Int): Bld { u8((v shr 21) and 0x7F); u8((v shr 14) and 0x7F); u8((v shr 7) and 0x7F); return u8(v and 0x7F) }

    fun ascii(t: String): Bld { for (c in t) s.write(c.code and 0xFF); return this }

    fun bytes(b: ByteArray): Bld { s.write(b, 0, b.size); return this }

    fun zeros(n: Int): Bld { for (i in 0 until n) s.write(0); return this }

    fun done(): ByteArray = s.toByteArray()
}

/** [n] bytes that look random and are always the same for the same [seed]. */
fun noise(seed: Int, n: Int): ByteArray {
    var x = seed * 7919 + 1
    return ByteArray(n) {
        x = x * 1103515245 + 12345
        (x ushr 16).toByte()
    }
}

fun cat(vararg parts: ByteArray): ByteArray {
    val b = Bld()
    for (p in parts) b.bytes(p)
    return b.done()
}

/* ---------- Pictures ---------- */

/** A JPEG that is no real picture but has what a reader looks at: the markers and the size. */
fun fakeJpeg(width: Int = 64, height: Int = 48, extra: Int = 0, seed: Int = 1): ByteArray {
    // The data of a real picture has a zero behind every 0xFF (byte stuffing), and so has this.
    val body = Bld()
    for (x in noise(seed, extra)) {
        body.u8(x.toInt())
        if (x == 0xFF.toByte()) body.u8(0)
    }
    return Bld().u8(0xFF).u8(0xD8)
        .u8(0xFF).u8(0xE0).be16(16).ascii("JFIF").u8(0).u8(1).u8(1).u8(0).be16(1).be16(1).u8(0).u8(0)
        .u8(0xFF).u8(0xC0).be16(17).u8(8).be16(height).be16(width).u8(3).u8(1).u8(0x22).u8(0).u8(2).u8(0x11).u8(1).u8(3).u8(0x11).u8(1)
        .u8(0xFF).u8(0xDA).be16(12).u8(3).u8(1).u8(0).u8(2).u8(0x11).u8(3).u8(0x11).u8(0).u8(63).u8(0)
        .bytes(body.done()).u8(0xFF).u8(0xD9).done()
}

/** A PNG with correct chunks and a body of noise instead of a picture. */
fun fakePng(width: Int = 32, height: Int = 32, extra: Int = 0, seed: Int = 2): ByteArray {
    fun chunk(type: String, data: ByteArray): ByteArray {
        val crc = CRC32()
        crc.update(type.toByteArray(Charsets.ISO_8859_1))
        crc.update(data)
        return Bld().be32(data.size.toLong()).ascii(type).bytes(data).be32(crc.value).done()
    }
    val header = Bld().be32(width.toLong()).be32(height.toLong()).u8(8).u8(2).u8(0).u8(0).u8(0).done()
    return Bld().bytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        .bytes(chunk("IHDR", header)).bytes(chunk("IDAT", noise(seed, 40 + extra))).bytes(chunk("IEND", ByteArray(0))).done()
}

fun coverOf(image: ByteArray) = TagCover(image, imageMime(image)!!)

/* ---------- MP3 ---------- */

object Id3Fx {
    fun frame(major: Int, id: String, body: ByteArray, flags: Int = 0): ByteArray {
        val b = Bld().ascii(id)
        if (major >= 4) b.syncsafe(body.size) else b.be32(body.size.toLong())
        return b.be16(flags).bytes(body).done()
    }

    private fun utf16(text: String): ByteArray = Bld().u8(0xFF).u8(0xFE).bytes(text.toByteArray(Charsets.UTF_16LE)).done()

    /** The way a program writes [text]: Latin-1 when it is plain, else UTF-16 (2.3) or UTF-8 (2.4). */
    fun textBody(major: Int, text: String): ByteArray = when {
        text.all { it.code < 0x80 } -> Bld().u8(0).ascii(text).done()
        major >= 4 -> Bld().u8(3).bytes(text.toByteArray(Charsets.UTF_8)).done()
        else -> Bld().u8(1).bytes(utf16(text)).done()
    }

    fun text(major: Int, id: String, text: String): ByteArray = frame(major, id, textBody(major, text))

    /** A COMM or USLT frame. */
    fun comment(major: Int, id: String, text: String, language: String = "eng", description: String = ""): ByteArray {
        val plain = (text + description).all { it.code < 0x80 }
        val enc = if (plain) 0 else if (major >= 4) 3 else 1
        fun code(s: String): ByteArray = when (enc) {
            0 -> s.toByteArray(Charsets.ISO_8859_1)
            3 -> s.toByteArray(Charsets.UTF_8)
            else -> utf16(s)
        }
        val end = if (enc == 1) byteArrayOf(0, 0) else byteArrayOf(0)
        return frame(major, id, Bld().u8(enc).ascii(language).bytes(code(description)).bytes(end).bytes(code(text)).done())
    }

    fun picture(major: Int, type: Int, data: ByteArray, description: String = ""): ByteArray =
        frame(major, "APIC", Bld().u8(0).ascii(imageMime(data)!!).u8(0).u8(type).ascii(description).u8(0).bytes(data).done())

    fun tag(major: Int, frames: List<ByteArray>, padding: Int = 0, flags: Int = 0): ByteArray {
        val body = Bld()
        for (f in frames) body.bytes(f)
        body.zeros(padding)
        val bytes = body.done()
        return Bld().ascii("ID3").u8(major).u8(0).u8(flags).syncsafe(bytes.size).bytes(bytes).done()
    }

    /** Frames of MPEG audio (Layer III, 128 kbit/s, 44.1 kHz): the right headers with noise behind them. */
    fun sound(frames: Int = 40, seed: Int = 7): ByteArray {
        val o = Bld()
        for (i in 0 until frames) o.u8(0xFF).u8(0xFB).u8(0x90).u8(0x00).bytes(noise(seed + i, 413))
        return o.done()
    }

    fun v1(title: String, artist: String, album: String, year: String, comment: String, track: Int, genre: Int): ByteArray {
        fun fixed(s: String, n: Int): ByteArray = s.toByteArray(Charsets.ISO_8859_1).copyOf(n)
        return Bld().ascii("TAG").bytes(fixed(title, 30)).bytes(fixed(artist, 30)).bytes(fixed(album, 30)).bytes(fixed(year, 4))
            .bytes(fixed(comment, 28)).u8(0).u8(track).u8(genre).done()
    }

    /** A usual tag of the version [major]: the common fields and a few frames that nobody edits. */
    fun usualFrames(major: Int): List<ByteArray> = listOf(
        text(major, "TIT2", "Песня о главном"),
        text(major, "TPE1", "Иван Петров"),
        text(major, "TALB", "Альбом"),
        text(major, if (major >= 4) "TDRC" else "TYER", "2019"),
        text(major, "TRCK", "3/12"),
        text(major, "TPOS", "1/2"),
        text(major, "TCON", "Rock"),
        text(major, "TCOM", "Composer"),
        comment(major, "COMM", "A comment"),
        text(major, "TSSE", "Lavf58.76.100"),
        frame(major, "PRIV", Bld().ascii("example.org").u8(0).bytes(noise(5, 20)).done())
    )
}

/* ---------- M4A ---------- */

object Mp4Fx {
    fun box(type: String, vararg parts: ByteArray): ByteArray {
        var n = 8
        for (p in parts) n += p.size
        val b = Bld().be32(n.toLong()).ascii(type)
        for (p in parts) b.bytes(p)
        return b.done()
    }

    fun fullBox(type: String, vararg parts: ByteArray): ByteArray = box(type, byteArrayOf(0, 0, 0, 0), *parts)

    fun data(kind: Int, payload: ByteArray): ByteArray = box("data", Bld().be32(kind.toLong()).be32(0L).done(), payload)

    fun textItem(name: String, text: String): ByteArray = box(name, data(1, text.toByteArray(Charsets.UTF_8)))

    fun pairItem(name: String, number: Int, total: Int): ByteArray = box(name, data(0, Bld().be16(0).be16(number).be16(total).be16(0).done()))

    fun coverItem(image: ByteArray): ByteArray = box("covr", data(if (imageMime(image) == "image/png") 14 else 13, image))

    fun usualItems(): List<ByteArray> = listOf(
        textItem("©nam", "Песня о главном"),
        textItem("©ART", "Иван Петров"),
        textItem("©alb", "Альбом"),
        textItem("©day", "2019"),
        pairItem("trkn", 3, 12),
        pairItem("disk", 1, 2),
        textItem("©gen", "Rock"),
        textItem("©too", "Lavf58.76.100"),
        box("cprt", data(1, "(c) somebody".toByteArray()))
    )

    private fun handler(): ByteArray = fullBox("hdlr", Bld().be32(0L).ascii("mdir").ascii("appl").be32(0L).be32(0L).u8(0).done())

    fun meta(items: List<ByteArray>): ByteArray = fullBox("meta", handler(), box("ilst", *items.toTypedArray()))

    /** The size of every chunk of sound in [file] and what they hold. */
    fun chunk(index: Int, size: Int = 300): ByteArray = noise(11, 4 * size).copyOfRange(index * size, (index + 1) * size)

    /**
     * An M4A file: ftyp, moov (with a sample table that points at the chunks of sound) and mdat. [items] is the list of metadata
     * items (null: no udta at all); [moovFirst] puts moov in front of the sound, as files made for streaming have it.
     */
    fun file(items: List<ByteArray>?, moovFirst: Boolean = true, wide: Boolean = false, chunkSize: Int = 300, lastChunk: Int = chunkSize): ByteArray {
        val count = 4
        val ftyp = box("ftyp", Bld().ascii("M4A ").be32(0L).ascii("M4A ").ascii("mp42").ascii("isom").done())
        val mdat = box("mdat", noise(11, (count - 1) * chunkSize + lastChunk))
        fun moov(firstChunk: Long): ByteArray {
            val table = Bld().be32(0L).be32(count.toLong())
            for (i in 0 until count) {
                val at = firstChunk + i.toLong() * chunkSize
                if (wide) table.be64(at) else table.be32(at)
            }
            val offsets = box(if (wide) "co64" else "stco", table.done())
            val track = box("trak", box("mdia", box("minf", box("stbl", offsets))))
            val udta = if (items == null) ByteArray(0) else box("udta", meta(items))
            return box("moov", box("mvhd", ByteArray(100)), track, udta)
        }
        return if (moovFirst) {
            val moovSize = moov(0L).size
            cat(ftyp, moov(ftyp.size.toLong() + moovSize + 8L), mdat)
        } else {
            cat(ftyp, mdat, moov(ftyp.size.toLong() + 8L))
        }
    }
}

/* ---------- FLAC ---------- */

object FlacFx {
    const val STREAMINFO = 0
    const val PADDING = 1
    const val SEEKTABLE = 3
    const val COMMENT = 4
    const val PICTURE = 6

    fun streamInfo(): ByteArray {
        val packed = (44100L shl 44) or (1L shl 41) or (15L shl 36) or 441000L
        return Bld().be16(4096).be16(4096).be24(0).be24(0).be64(packed).bytes(noise(3, 16)).done()
    }

    fun comments(lines: List<String>, vendor: String = "reference libFLAC 1.3.4 20220220"): ByteArray {
        val v = vendor.toByteArray(Charsets.UTF_8)
        val b = Bld().le32(v.size.toLong()).bytes(v).le32(lines.size.toLong())
        for (l in lines) {
            val x = l.toByteArray(Charsets.UTF_8)
            b.le32(x.size.toLong()).bytes(x)
        }
        return b.done()
    }

    fun picture(type: Int, image: ByteArray, description: String = ""): ByteArray {
        val mime = imageMime(image)!!
        val size = imageSize(image) ?: Pair(0, 0)
        val d = description.toByteArray(Charsets.UTF_8)
        return Bld().be32(type.toLong()).be32(mime.length.toLong()).ascii(mime).be32(d.size.toLong()).bytes(d)
            .be32(size.first.toLong()).be32(size.second.toLong()).be32(24L).be32(0L).be32(image.size.toLong()).bytes(image).done()
    }

    fun seekTable(): ByteArray {
        val b = Bld()
        for (i in 0 until 3) b.be64(i * 4096L).be64(i * 1000L).be16(4096)
        return b.done()
    }

    /** The audio frames: they start like FLAC frames and go on as noise. */
    fun sound(frames: Int = 300): ByteArray = cat(byteArrayOf(0xFF.toByte(), 0xF8.toByte()), noise(21, frames))

    /** A file of the given metadata blocks (type and content; the last gets the flag that says so), with an ID3 tag in front if [id3] is given. */
    fun file(blocks: List<Pair<Int, ByteArray>>, id3: ByteArray? = null, sound: ByteArray = sound()): ByteArray {
        val b = Bld()
        if (id3 != null) b.bytes(id3)
        b.ascii("fLaC")
        for ((i, x) in blocks.withIndex()) b.u8((if (i == blocks.size - 1) 0x80 else 0) or x.first).be24(x.second.size).bytes(x.second)
        return b.bytes(sound).done()
    }

    fun usualBlocks(): List<Pair<Int, ByteArray>> = listOf(
        Pair(STREAMINFO, streamInfo()),
        Pair(SEEKTABLE, seekTable()),
        Pair(COMMENT, comments(listOf(
            "TITLE=Песня о главном", "ARTIST=Иван Петров", "ALBUM=Альбом", "DATE=2019", "TRACKNUMBER=3", "TRACKTOTAL=12",
            "DISCNUMBER=1", "DISCTOTAL=2", "GENRE=Rock", "REPLAYGAIN_TRACK_GAIN=-6.50 dB", "ENCODER=libFLAC"
        ))),
        Pair(PICTURE, picture(3, fakeJpeg(64, 48, 300))),
        Pair(PADDING, ByteArray(512))
    )
}

/* ---------- Ogg ---------- */

object OggFx {
    private fun crc(page: ByteArray): Long {
        var c = 0
        for (x in page) {
            c = c xor ((x.toInt() and 0xFF) shl 24)
            for (k in 0 until 8) c = if (c < 0) (c shl 1) xor 0x04C11DB7 else c shl 1
        }
        return c.toLong() and 0xFFFFFFFFL
    }

    /**
     * The packets as pages of one stream. A page ends when it holds [maxBody] bytes or 255 segments; a packet that does not fit goes on
     * on the next page. Every page on which a packet ends gets [granule], the others -1.
     */
    fun pages(
        packets: List<ByteArray>, serial: Int, firstSeq: Int, bos: Boolean, eos: Boolean, granule: Long, maxBody: Int = 255 * 255
    ): List<ByteArray> {
        class Seg(val data: ByteArray, val ends: Boolean)
        val segs = ArrayList<Seg>()
        for (p in packets) {
            var at = 0
            var n: Int
            do {
                n = minOf(255, p.size - at)
                segs.add(Seg(p.copyOfRange(at, at + n), n < 255))
                at += n
            } while (n == 255)
        }
        val out = ArrayList<ByteArray>()
        var i = 0
        while (i < segs.size) {
            var j = i
            var body = 0
            while (j < segs.size && j - i < 255 && body + segs[j].data.size <= maxBody) {
                body += segs[j].data.size
                j++
            }
            if (j == i) j = i + 1
            val continued = i > 0 && !segs[i - 1].ends
            val last = j == segs.size
            val flags = (if (continued) 1 else 0) or (if (bos && out.isEmpty()) 2 else 0) or (if (eos && last) 4 else 0)
            val g = if ((i until j).any { segs[it].ends }) granule else -1L
            val b = Bld().ascii("OggS").u8(0).u8(flags).le64(g).le32(serial.toLong() and 0xFFFFFFFFL).le32((firstSeq + out.size).toLong()).le32(0L).u8(j - i)
            for (k in i until j) b.u8(segs[k].data.size)
            for (k in i until j) b.bytes(segs[k].data)
            val page = b.done()
            val sum = crc(page)
            for (k in 0 until 4) page[22 + k] = (sum shr (8 * k)).toByte()
            out.add(page)
            i = j
        }
        return out
    }

    fun opusHead(): ByteArray = Bld().ascii("OpusHead").u8(1).u8(2).le16(312).le32(48000L).le16(0).u8(0).done()

    fun opusTags(lines: List<String>, vendor: String = "libopus 1.3.1"): ByteArray = cat(nameBytesOf("OpusTags"), FlacFx.comments(lines, vendor).let { it })

    private fun nameBytesOf(s: String): ByteArray = s.toByteArray(Charsets.ISO_8859_1)

    fun vorbisId(): ByteArray = Bld().u8(1).ascii("vorbis").le32(0L).u8(2).le32(44100L).le32(0L).le32(128000L).le32(0L).u8(0xB8).u8(1).done()

    fun vorbisComment(lines: List<String>, vendor: String = "Xiph.Org libVorbis I 20200704"): ByteArray =
        cat(byteArrayOf(3), nameBytesOf("vorbis"), FlacFx.comments(lines, vendor), byteArrayOf(1))

    fun vorbisSetup(): ByteArray = cat(byteArrayOf(5), nameBytesOf("vorbis"), noise(31, 400))

    /** The pages of sound: one packet to a page, [count] pages, the last one closing the stream. */
    fun sound(serial: Int, firstSeq: Int, count: Int = 8, seed: Int = 41): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        for (i in 0 until count) out.addAll(pages(listOf(noise(seed + i, 150 + 17 * i)), serial, firstSeq + i, false, i == count - 1, 960L * (i + 1)))
        return out
    }

    /** An Opus file: the head, the tags (laid out in pages of at most [maxBody] bytes) and the sound. */
    fun opus(lines: List<String>, serial: Int = 0x1234, maxBody: Int = 255 * 255, soundPages: Int = 8, padding: Int = 0): ByteArray {
        val head = pages(listOf(opusHead()), serial, 0, true, false, 0L)
        val tags = pages(listOf(opusTags(lines) + ByteArray(padding)), serial, 1, false, false, 0L, maxBody)
        val sound = sound(serial, 1 + tags.size, soundPages)
        return cat(*(head + tags + sound).toTypedArray())
    }

    /** A Vorbis file: the identification header alone on the first page, the comments and the setup header after it, then the sound. */
    fun vorbis(lines: List<String>, serial: Int = 0x4321, maxBody: Int = 255 * 255, soundPages: Int = 8): ByteArray {
        val head = pages(listOf(vorbisId()), serial, 0, true, false, 0L)
        val rest = pages(listOf(vorbisComment(lines), vorbisSetup()), serial, 1, false, false, 0L, maxBody)
        val sound = sound(serial, 1 + rest.size, soundPages)
        return cat(*(head + rest + sound).toTypedArray())
    }

    /** The line that keeps [image] as the front cover. */
    fun pictureLine(image: ByteArray, type: Int = 3): String = "METADATA_BLOCK_PICTURE=" + base64Encode(FlacFx.picture(type, image))
}

/* ---------- WAV ---------- */

object WavFx {
    fun chunk(id: String, data: ByteArray): ByteArray {
        val b = Bld().ascii(id).le32(data.size.toLong()).bytes(data)
        if (data.size % 2 == 1) b.u8(0)
        return b.done()
    }

    fun format(): ByteArray = chunk("fmt ", Bld().le16(1).le16(2).le32(44100L).le32(176400L).le16(4).le16(16).done())

    fun sound(bytes: Int = 4000): ByteArray = chunk("data", noise(51, bytes))

    fun item(id: String, text: String): ByteArray = chunk(id, text.toByteArray(Charsets.UTF_8) + byteArrayOf(0))

    fun info(items: List<ByteArray>): ByteArray = chunk("LIST", cat(nameBytesOf("INFO"), *items.toTypedArray()))

    private fun nameBytesOf(s: String): ByteArray = s.toByteArray(Charsets.ISO_8859_1)

    /** A WAV file of the given chunks; the size in the header is right unless [riffSize] says otherwise. */
    fun file(chunks: List<ByteArray>, riffSize: Long? = null, tail: ByteArray = ByteArray(0)): ByteArray {
        val body = cat(nameBytesOf("WAVE"), *chunks.toTypedArray())
        return cat(nameBytesOf("RIFF"), Bld().le32(riffSize ?: body.size.toLong()).done(), body, tail)
    }

    fun usual(): ByteArray = file(listOf(
        format(),
        info(listOf(item("INAM", "Песня о главном"), item("IART", "Иван Петров"), item("IPRD", "Альбом"), item("ICRD", "2019"), item("ITRK", "3"), item("IGNR", "Rock"), item("ISFT", "Lavf58.76.100"))),
        sound()
    ))
}

/* ---------- One of each ---------- */

/** One file of each kind that the engine reads, for the tests that go through all of them: the name (the extension is the usual one) and the bytes. */
object Samples {
    private val lines = listOf("TITLE=Песня о главном", "ARTIST=Иван Петров", "ALBUM=Альбом", "DATE=2019", "TRACKNUMBER=3", "TRACKTOTAL=12", "GENRE=Rock")

    private fun bare() = listOf(Pair(FlacFx.STREAMINFO, FlacFx.streamInfo()), Pair(FlacFx.PADDING, ByteArray(64)))

    fun all(): List<Pair<String, ByteArray>> = listOf(
        "v23.mp3" to cat(Id3Fx.tag(3, Id3Fx.usualFrames(3) + Id3Fx.picture(3, 3, fakeJpeg(64, 48, 300))), Id3Fx.sound()),
        "v24.mp3" to cat(Id3Fx.tag(4, Id3Fx.usualFrames(4)), Id3Fx.sound()),
        "v1.mp3" to cat(Id3Fx.sound(), Id3Fx.v1("Title", "Artist", "Album", "1999", "c", 3, 17)),
        "first.m4a" to Mp4Fx.file(Mp4Fx.usualItems() + Mp4Fx.coverItem(fakeJpeg(64, 48, 300)), moovFirst = true),
        "last.m4a" to Mp4Fx.file(Mp4Fx.usualItems(), moovFirst = false, wide = true),
        "usual.flac" to FlacFx.file(FlacFx.usualBlocks()),
        "prefixed.flac" to FlacFx.file(bare(), id3 = Id3Fx.tag(3, listOf(Id3Fx.text(3, "TIT2", "Заголовок")))),
        "a.opus" to OggFx.opus(lines + OggFx.pictureLine(fakeJpeg(64, 48, 300))),
        "a.ogg" to OggFx.vorbis(lines),
        "usual.wav" to WavFx.usual(),
        "id3.wav" to WavFx.file(listOf(WavFx.format(), WavFx.chunk("id3 ", Id3Fx.tag(3, listOf(Id3Fx.text(3, "TIT2", "Заголовок")))), WavFx.sound()))
    )
}
