package app.fileviewer

import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * A long run of edits that are made up as the test goes: whatever the file is, whatever is changed, the file must say afterwards
 * exactly what a plain model of the edits says, the sound must be the same, and the structure of the file must be sound. The model is
 * as simple as it can be: a set of fields and a cover; a new text replaces the old one, an empty text takes the field away.
 */
class TagRandomEditsTest {
    private class Subject(val name: String, val bytes: ByteArray, val verify: (before: ByteArray, after: ByteArray) -> Unit)

    private val lines = listOf("TITLE=Песня о главном", "ARTIST=Иван Петров", "ALBUM=Альбом", "DATE=2019", "TRACKNUMBER=3", "TRACKTOTAL=12", "GENRE=Rock")

    private fun subjects(): List<Subject> {
        val mp3Sound = Id3Fx.sound()
        fun mp3(name: String, tag: ByteArray?) = Subject(name, cat(tag ?: ByteArray(0), mp3Sound)) { _, after ->
            assertArrayEquals(mp3Sound, tailOf(after, Id3Rd.parse(after)?.end ?: 0))
        }
        fun m4a(name: String, items: List<ByteArray>?, moovFirst: Boolean) = Subject(name, Mp4Fx.file(items, moovFirst)) { _, after ->
            val boxes = Mp4Rd.boxes(after)
            assertEquals(0, boxes.first().start)
            for (i in 1 until boxes.size) assertEquals(boxes[i - 1].end, boxes[i].start)
            assertEquals(after.size, boxes.last().end)
            val offsets = Mp4Rd.offsets(after)
            assertEquals(4, offsets.size)
            for ((i, at) in offsets.withIndex()) assertArrayEquals("chunk $i", Mp4Fx.chunk(i), after.copyOfRange(at.toInt(), at.toInt() + 300))
        }
        fun flac(name: String, blocks: List<Pair<Int, ByteArray>>, id3: ByteArray? = null) = Subject(name, FlacFx.file(blocks, id3)) { _, after ->
            val f = FlacRd.parse(after)
            for ((i, b) in f.blocks.withIndex()) assertEquals(i == f.blocks.size - 1, b.last)
            assertArrayEquals(FlacFx.sound(), tailOf(after, f.audioStart))
            assertArrayEquals(FlacFx.streamInfo(), f.blocks[0].data)
        }
        fun ogg(name: String, bytes: ByteArray, headerPackets: Int) = Subject(name, bytes) { before, after ->
            val a = OggRd.pages(before)
            val b = OggRd.pages(after)
            for ((i, p) in b.withIndex()) {
                assertTrue("checksum of page $i", p.crcOk)
                assertEquals(i.toLong(), p.seq)
            }
            val headerBefore = OggRd.pagesOfPackets(a, headerPackets)
            val headerAfter = OggRd.pagesOfPackets(b, headerPackets)
            assertEquals(a.size - headerBefore, b.size - headerAfter)
            for (i in 0 until a.size - headerBefore) {
                assertArrayEquals("sound page $i", a[headerBefore + i].body, b[headerAfter + i].body)
                assertEquals(a[headerBefore + i].granule, b[headerAfter + i].granule)
            }
        }
        fun wav(name: String, bytes: ByteArray) = Subject(name, bytes) { _, after ->
            val riff = RiffRd.parse(after)
            assertEquals((after.size - 8).toLong(), riff.declared)
            assertEquals(after.size, riff.end)
            assertArrayEquals(WavFx.sound(), riff.first("data")!!.bytes)
        }
        return listOf(
            mp3("v23.mp3", Id3Fx.tag(3, Id3Fx.usualFrames(3))),
            mp3("v24.mp3", Id3Fx.tag(4, Id3Fx.usualFrames(4) + Id3Fx.picture(4, 3, fakeJpeg(64, 48, 300)))),
            mp3("plain.mp3", null),
            m4a("first.m4a", Mp4Fx.usualItems() + Mp4Fx.coverItem(fakeJpeg(64, 48, 300)), moovFirst = true),
            m4a("last.m4a", null, moovFirst = false),
            flac("usual.flac", FlacFx.usualBlocks()),
            flac("bare.flac", listOf(Pair(FlacFx.STREAMINFO, FlacFx.streamInfo()), Pair(FlacFx.PADDING, ByteArray(64)))),
            flac("prefixed.flac", listOf(Pair(FlacFx.STREAMINFO, FlacFx.streamInfo()), Pair(FlacFx.PADDING, ByteArray(64))),
                id3 = Id3Fx.tag(3, listOf(Id3Fx.text(3, "TIT2", "Заголовок"), Id3Fx.text(3, "TPE1", "Артист")))),
            ogg("a.opus", OggFx.opus(lines), 2),
            ogg("a.ogg", OggFx.vorbis(lines), 3),
            wav("usual.wav", WavFx.usual()),
            wav("bare.wav", WavFx.file(listOf(WavFx.format(), WavFx.sound())))
        )
    }

    /* ---------- What is made up ---------- */

    private val texts = listOf("Песня", "Song", "  padded  ", "Ünïcode ✓ — тест", "Музыка 🎵", "Tom & Jerry's «best»", "a\tb", "x".repeat(300), "line1\nline2", "", "")
    private val years = listOf("1999", "2019", "2024", "")
    private val genres = listOf("Rock", "Хип-хоп", "Electronic", "")
    private val numbers = listOf("1", "7", "12", "99")

    private val smallCovers = listOf(coverOf(fakeJpeg(64, 48, 500, seed = 3)), coverOf(fakePng(40, 40, 700, seed = 4)), coverOf(fakeJpeg(10, 10, 20, seed = 9)))
    private val bigCover = coverOf(fakeJpeg(500, 500, 200_000, seed = 8))

    private fun pick(r: Random, from: List<String>): String = from[r.nextInt(from.size)]

    private fun someEdit(r: Random, format: AudioFormat): TagEdit {
        val allowed = supportedFields(format).toList()
        val fields = LinkedHashMap<TagField, String>()
        repeat(1 + r.nextInt(4)) {
            when (val f = allowed[r.nextInt(allowed.size)]) {
                TagField.YEAR -> fields[f] = pick(r, years)
                TagField.GENRE -> fields[f] = pick(r, genres)
                // A number and its total are changed together (some formats drop a total that has no number).
                TagField.TRACK, TagField.TRACK_TOTAL -> setPair(r, fields, allowed, TagField.TRACK, TagField.TRACK_TOTAL)
                TagField.DISC, TagField.DISC_TOTAL -> setPair(r, fields, allowed, TagField.DISC, TagField.DISC_TOTAL)
                else -> fields[f] = pick(r, texts)
            }
        }
        val cover = if (!supportsCover(format)) CoverChange.Keep else when (r.nextInt(20)) {
            in 0..9 -> CoverChange.Keep
            in 10..12 -> CoverChange.Remove
            13 -> CoverChange.Replace(bigCover)
            else -> CoverChange.Replace(smallCovers[r.nextInt(smallCovers.size)])
        }
        return TagEdit(fields, cover)
    }

    private fun setPair(r: Random, fields: MutableMap<TagField, String>, allowed: List<TagField>, number: TagField, total: TagField) {
        val clear = r.nextInt(4) == 0
        fields[number] = if (clear) "" else pick(r, numbers)
        if (total in allowed) fields[total] = if (clear) "" else pick(r, numbers)
    }

    /* ---------- The model ---------- */

    private class Model(var fields: Map<TagField, String>, var cover: TagCover?)

    private fun apply(model: Model, edit: TagEdit) {
        val m = LinkedHashMap(model.fields)
        for ((field, text) in edit.fields) {
            val clean = cleanFieldText(field, text)
            if (clean.isEmpty()) m.remove(field) else m[field] = clean
        }
        model.fields = m
        when (val c = edit.cover) {
            is CoverChange.Keep -> {}
            is CoverChange.Remove -> model.cover = null
            is CoverChange.Replace -> model.cover = c.cover
        }
    }

    private fun describe(edit: TagEdit): String =
        edit.fields.entries.joinToString { "${it.key}=${it.value.take(12).replace("\n", "\\n")}" } + " cover=" + edit.cover::class.simpleName

    /* ---------- The test ---------- */

    @Test
    fun aLongRunOfEditsOfEveryKindOfFileAgreesWithTheModel() {
        for (subject in subjects()) {
            inTempDir { dir ->
                val r = Random(subject.name.hashCode().toLong())
                var current = dir.put(subject.name, subject.bytes)
                val first = readTags(current)
                val format = first.format
                val supported = supportedFields(format)
                val model = Model(first.fields.filterKeys { it in supported }, first.cover)
                val digest = audioDigest(current)
                for (round in 1..30) {
                    val edit = someEdit(r, format)
                    val label = "${subject.name} round $round: ${describe(edit)}"
                    apply(model, edit)
                    val next = edited(current, edit)
                    val read = readTags(next)
                    assertEquals(label, model.fields, read.fields.filterKeys { it in supported })
                    if (supportsCover(format)) {
                        assertEquals("$label (cover)", model.cover == null, read.cover == null)
                        if (model.cover != null) {
                            assertEquals("$label (cover kind)", model.cover!!.mime, read.cover!!.mime)
                            assertArrayEquals("$label (cover)", model.cover!!.data, read.cover!!.data)
                        }
                    }
                    assertEquals("$label (sound)", digest, audioDigest(next))
                    subject.verify(subject.bytes, next.readBytes())
                    // The same edit again, and an edit of nothing, change nothing.
                    val again = edited(next, edit)
                    assertArrayEquals("$label (again)", next.readBytes(), again.readBytes())
                    assertArrayEquals("$label (nothing)", next.readBytes(), edited(next, TagEdit(emptyMap())).readBytes())
                    val kept = java.io.File(dir, subject.name)
                    next.copyTo(kept, overwrite = true)
                    current = kept
                }
            }
        }
    }
}
