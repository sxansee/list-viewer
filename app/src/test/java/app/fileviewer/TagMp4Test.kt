package app.fileviewer

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagMp4Test {
    private val jpeg = fakeJpeg(64, 48, 300)

    private fun usual(moovFirst: Boolean = true, wide: Boolean = false, withCover: Boolean = true): ByteArray =
        Mp4Fx.file(Mp4Fx.usualItems() + (if (withCover) listOf(Mp4Fx.coverItem(jpeg)) else emptyList()), moovFirst, wide)

    private fun moovSize(b: ByteArray): Int = Mp4Rd.boxes(b).first { it.type == "moov" }.let { it.end - it.start }

    /** The top-level boxes follow each other from the first byte to the last. */
    private fun assertWellFormed(b: ByteArray) {
        val boxes = Mp4Rd.boxes(b)
        assertEquals(0, boxes.first().start)
        for (i in 1 until boxes.size) assertEquals(boxes[i - 1].end, boxes[i].start)
        assertEquals(b.size, boxes.last().end)
    }

    /** Every chunk of sound is where the sample table says it is. */
    private fun assertChunksInPlace(b: ByteArray, chunkSize: Int = 300) {
        val offsets = Mp4Rd.offsets(b)
        assertEquals(4, offsets.size)
        for ((i, at) in offsets.withIndex()) {
            assertArrayEquals("chunk $i", Mp4Fx.chunk(i, chunkSize), b.copyOfRange(at.toInt(), at.toInt() + chunkSize))
        }
    }

    /* ---------- Reading ---------- */

    @Test
    fun anM4aFileIsRead() {
        inTempDir { dir ->
            val t = readTags(dir.put("a.m4a", usual()))
            assertEquals(AudioFormat.M4A, t.format)
            assertEquals("Песня о главном", t.text(TagField.TITLE))
            assertEquals("Иван Петров", t.text(TagField.ARTIST))
            assertEquals("Альбом", t.text(TagField.ALBUM))
            assertEquals("2019", t.text(TagField.YEAR))
            assertEquals("3", t.text(TagField.TRACK))
            assertEquals("12", t.text(TagField.TRACK_TOTAL))
            assertEquals("1", t.text(TagField.DISC))
            assertEquals("2", t.text(TagField.DISC_TOTAL))
            assertEquals("Rock", t.text(TagField.GENRE))
            assertEquals("image/jpeg", t.cover!!.mime)
            assertArrayEquals(jpeg, t.cover!!.data)
        }
    }

    @Test
    fun aGenreGivenAsANumberIsShownByNameAndReplacedByAWrittenOne() {
        inTempDir { dir ->
            val numbered = Mp4Fx.box("gnre", Mp4Fx.data(0, Bld().be16(18).done()))
            val f = dir.put("a.m4a", Mp4Fx.file(listOf(Mp4Fx.textItem("©nam", "x"), numbered)))
            assertEquals("Rock", readTags(f).text(TagField.GENRE))
            val out = edited(f, edit(TagField.GENRE to "Jazz"))
            assertEquals("Jazz", readTags(out).text(TagField.GENRE))
            assertTrue(Mp4Rd.items(out.readBytes()).none { it.type == "gnre" })
        }
    }

    @Test
    fun aFileWithoutTagsShowsNothing() {
        inTempDir { dir ->
            val t = readTags(dir.put("a.m4a", Mp4Fx.file(null)))
            assertTrue(t.fields.isEmpty())
            assertNull(t.cover)
        }
    }

    /* ---------- Writing: the offsets ---------- */

    @Test
    fun theChunkOffsetsFollowMoovWhenItGrowsAndIsInFrontOfTheSound() {
        inTempDir { dir ->
            val original = usual(moovFirst = true)
            val f = dir.put("a.m4a", original)
            val out = edited(f, edit(TagField.TITLE to "Очень длинное новое название песни, которое сильно увеличивает размер moov ".repeat(3)))
            val bytes = out.readBytes()
            val delta = moovSize(bytes) - moovSize(original)
            assertTrue(delta > 200)
            assertEquals(Mp4Rd.offsets(original).map { it + delta }, Mp4Rd.offsets(bytes))
            assertChunksInPlace(bytes)
            assertWellFormed(bytes)
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    @Test
    fun theChunkOffsetsFollowMoovWhenItShrinks() {
        inTempDir { dir ->
            val original = usual(moovFirst = true)
            val out = edited(dir.put("a.m4a", original), edit(TagField.ARTIST to "", TagField.ALBUM to "", TagField.TITLE to "a", cover = CoverChange.Remove))
            val bytes = out.readBytes()
            assertTrue(moovSize(bytes) < moovSize(original) - 300)
            assertChunksInPlace(bytes)
            assertWellFormed(bytes)
        }
    }

    @Test
    fun theOffsetsStayWhenTheSoundComesFirst() {
        inTempDir { dir ->
            val original = usual(moovFirst = false)
            val out = edited(dir.put("a.m4a", original), edit(TagField.TITLE to "Новое длинное название ".repeat(10)))
            val bytes = out.readBytes()
            assertTrue(moovSize(bytes) > moovSize(original))
            assertEquals(Mp4Rd.offsets(original), Mp4Rd.offsets(bytes))
            assertChunksInPlace(bytes)
            assertWellFormed(bytes)
            assertEquals(audioDigest(dir.put("o.m4a", original)), audioDigest(out))
        }
    }

    @Test
    fun theSixtyFourBitOffsetsAreMovedToo() {
        inTempDir { dir ->
            val original = usual(moovFirst = true, wide = true)
            val out = edited(dir.put("a.m4a", original), edit(TagField.TITLE to "Название ".repeat(40)))
            val bytes = out.readBytes()
            val delta = moovSize(bytes) - moovSize(original)
            assertTrue(delta > 0)
            assertEquals(Mp4Rd.offsets(original).map { it + delta }, Mp4Rd.offsets(bytes))
            assertChunksInPlace(bytes)
            assertEquals("co64", Mp4Rd.find(bytes, "moov", "trak", "mdia", "minf", "stbl")!!.let { Mp4Rd.boxes(bytes, it.payload, it.end).first().type })
        }
    }

    @Test
    fun aFileWithoutTagsGetsAListOfItemsInsideUdtaAndMeta() {
        inTempDir { dir ->
            val original = Mp4Fx.file(null, moovFirst = true)
            val f = dir.put("a.m4a", original)
            val out = edited(f, edit(TagField.TITLE to "Первый", TagField.TRACK to "2"))
            val bytes = out.readBytes()
            assertEquals(listOf("©nam", "trkn"), Mp4Rd.items(bytes).map { it.type })
            val meta = Mp4Rd.find(bytes, "moov", "udta", "meta")!!
            val handler = Mp4Rd.boxes(bytes, meta.payload + 4, meta.end).first { it.type == "hdlr" }
            assertEquals("mdir", Rd.ascii(bytes, handler.payload + 8, 4))
            assertChunksInPlace(bytes)
            assertEquals("Первый", readTags(out).text(TagField.TITLE))
            assertEquals("2", readTags(out).text(TagField.TRACK))
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    @Test
    fun aTinyLastChunkRightInFrontOfMoovDoesNotUpsetTheCheckOfTheSound() {
        inTempDir { dir ->
            // The last chunk of sound is shorter than the 32 bytes of it that are looked at; moov comes right behind it, and it changes.
            val original = Mp4Fx.file(Mp4Fx.usualItems(), moovFirst = false, lastChunk = 10)
            val f = dir.put("a.m4a", original)
            val out = edited(f, edit(TagField.TITLE to "Название, которое сильно длиннее прежнего ".repeat(4)))
            assertTrue(moovSize(out.readBytes()) > moovSize(original))
            assertEquals(audioDigest(f), audioDigest(out))
            assertWellFormed(out.readBytes())
        }
    }

    @Test
    fun aChunkOffsetThatPointsOutsideTheSoundDoesNotUpsetTheCheckEither() {
        inTempDir { dir ->
            // The second offset is made to point into the first box of the file; the file is damaged but what it holds is copied as it is.
            val bad = Mp4Fx.file(Mp4Fx.usualItems(), moovFirst = true)
            val table = Mp4Rd.find(bad, "moov", "trak", "mdia", "minf", "stbl")!!.let { s -> Mp4Rd.boxes(bad, s.payload, s.end).first() }
            for (k in 0 until 4) bad[table.payload + 12 + k] = (10 shr (8 * (3 - k))).toByte()
            val f = dir.put("a.m4a", bad)
            val out = edited(f, edit(TagField.TITLE to "Название, которое сильно длиннее прежнего ".repeat(4)))
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    /* ---------- Writing: what stays ---------- */

    @Test
    fun anEditChangesOnlyTheItemsThatWereChanged() {
        inTempDir { dir ->
            val original = usual()
            val out = edited(dir.put("a.m4a", original), edit(TagField.ALBUM to "Другой альбом", TagField.GENRE to ""))
            val before = Mp4Rd.items(original)
            val after = Mp4Rd.items(out.readBytes())
            assertEquals(before.map { it.type }.filter { it != "©gen" }, after.map { it.type })
            for (item in after) {
                val old = before.first { it.type == item.type }
                if (item.type == "©alb") assertEquals("Другой альбом", Mp4Rd.textOf(out.readBytes(), item))
                else assertArrayEquals(item.type, original.copyOfRange(old.start, old.end), out.readBytes().copyOfRange(item.start, item.end))
            }
        }
    }

    @Test
    fun theOtherBoxesOfTheFileAreCopiedAsTheyWere() {
        inTempDir { dir ->
            val original = usual(moovFirst = false)
            val free = Mp4Fx.box("free", noise(77, 123))
            val withFree = cat(original, free)
            val out = edited(dir.put("a.m4a", withFree), edit(TagField.TITLE to "Другое"))
            val bytes = out.readBytes()
            assertEquals(Mp4Rd.names(withFree), Mp4Rd.names(bytes))
            assertArrayEquals(free, tailOf(bytes, bytes.size - free.size))
            val before = Mp4Rd.boxes(withFree)
            val after = Mp4Rd.boxes(bytes)
            for (name in listOf("ftyp", "mdat")) {
                val a = before.first { it.type == name }
                val b = after.first { it.type == name }
                assertArrayEquals(name, withFree.copyOfRange(a.start, a.end), bytes.copyOfRange(b.start, b.end))
            }
        }
    }

    @Test
    fun anEmptyEditChangesNothing() {
        inTempDir { dir ->
            for (first in listOf(true, false)) {
                val f = dir.put("a$first.m4a", usual(moovFirst = first))
                assertArrayEquals(f.readBytes(), edited(f, TagEdit(emptyMap())).readBytes())
            }
        }
    }

    @Test
    fun theSameEditTwiceGivesTheSameFile() {
        inTempDir { dir ->
            val e = edit(TagField.TITLE to "Другое", TagField.TRACK to "5", TagField.LYRICS to "a\nb", cover = CoverChange.Replace(coverOf(fakePng())))
            val once = edited(dir.put("a.m4a", usual()), e)
            assertArrayEquals(once.readBytes(), edited(once, e).readBytes())
        }
    }

    /* ---------- Fields ---------- */

    @Test
    fun trackAndDiscNumbersKeepTheirTotals() {
        inTempDir { dir ->
            val f = dir.put("a.m4a", usual())
            val a = readTags(edited(f, edit(TagField.TRACK to "5")))
            assertEquals("5", a.text(TagField.TRACK))
            assertEquals("12", a.text(TagField.TRACK_TOTAL))
            val b = readTags(edited(f, edit(TagField.DISC_TOTAL to "3")))
            assertEquals("1", b.text(TagField.DISC))
            assertEquals("3", b.text(TagField.DISC_TOTAL))
            assertEquals("3", b.text(TagField.TRACK))
        }
    }

    @Test
    fun aTrackNumberThatDoesNotFitIsNotWrappedAround() {
        inTempDir { dir ->
            val t = readTags(edited(dir.put("a.m4a", usual()), edit(TagField.TRACK to "70000", TagField.TRACK_TOTAL to "123456789")))
            assertEquals("65535", t.text(TagField.TRACK))
            assertEquals("65535", t.text(TagField.TRACK_TOTAL))
        }
    }

    @Test
    fun anEmptyTextTakesTheFieldAway() {
        inTempDir { dir ->
            val out = edited(dir.put("a.m4a", usual()), edit(TagField.ARTIST to "", TagField.TRACK to "", TagField.TRACK_TOTAL to ""))
            val t = readTags(out)
            assertNull(t.fields[TagField.ARTIST])
            assertNull(t.fields[TagField.TRACK])
            assertNull(t.fields[TagField.TRACK_TOTAL])
            assertEquals("Песня о главном", t.text(TagField.TITLE))
            assertTrue(Mp4Rd.items(out.readBytes()).none { it.type == "©ART" || it.type == "trkn" })
        }
    }

    @Test
    fun theLyricsAndTheCommentKeepTheirLines() {
        inTempDir { dir ->
            val t = readTags(edited(dir.put("a.m4a", usual()), edit(TagField.LYRICS to "Первая\r\nВторая\nТретья", TagField.COMMENT to "c1\nc2")))
            assertEquals("Первая\nВторая\nТретья", t.text(TagField.LYRICS))
            assertEquals("c1\nc2", t.text(TagField.COMMENT))
        }
    }

    /* ---------- The cover ---------- */

    @Test
    fun theCoverIsReplacedRemovedAndKept() {
        inTempDir { dir ->
            val f = dir.put("a.m4a", usual())
            assertArrayEquals(jpeg, readTags(edited(f, edit(TagField.TITLE to "x"))).cover!!.data)
            val png = fakePng(40, 40, 100)
            val replaced = edited(f, edit(cover = CoverChange.Replace(coverOf(png))))
            val cover = readTags(replaced).cover!!
            assertEquals("image/png", cover.mime)
            assertArrayEquals(png, cover.data)
            val item = Mp4Rd.items(replaced.readBytes()).first { it.type == "covr" }
            val data = Mp4Rd.boxes(replaced.readBytes(), item.payload, item.end).first()
            assertEquals(14L, Rd.be32(replaced.readBytes(), data.payload) and 0xFFFFFFL)
            assertEquals(1, Mp4Rd.items(replaced.readBytes()).count { it.type == "covr" })
            val removed = edited(f, edit(cover = CoverChange.Remove))
            assertNull(readTags(removed).cover)
            assertTrue(Mp4Rd.items(removed.readBytes()).none { it.type == "covr" })
            val added = edited(dir.put("b.m4a", usual(withCover = false)), edit(cover = CoverChange.Replace(coverOf(jpeg))))
            assertArrayEquals(jpeg, readTags(added).cover!!.data)
        }
    }

    /* ---------- Files that are not changed ---------- */

    @Test
    fun aFragmentedFileIsRefused() {
        inTempDir { dir ->
            val moof = cat(usual(), Mp4Fx.box("moof", Mp4Fx.box("mfhd", ByteArray(8))))
            val f = dir.put("a.m4a", moof)
            assertEquals(TagProblem.UNSUPPORTED, problemOf { readTags(f) })
            assertEquals(TagProblem.UNSUPPORTED, problemOf { edited(f, edit(TagField.TITLE to "x")) })
            assertFalse(File(dir, "edited-a.m4a").exists())
        }
    }

    @Test
    fun aFileWithoutMoovOrWithACutMoovIsRefused() {
        inTempDir { dir ->
            val whole = usual()
            val moov = Mp4Rd.boxes(whole).first { it.type == "moov" }
            val noMoov = dir.put("a.m4a", whole.copyOfRange(0, moov.start))
            assertEquals(TagProblem.DAMAGED, problemOf { readTags(noMoov) })
            val cut = dir.put("b.m4a", whole.copyOfRange(0, moov.start + 200))
            assertEquals(TagProblem.DAMAGED, problemOf { readTags(cut) })
            assertEquals(TagProblem.DAMAGED, problemOf { edited(cut, edit(TagField.TITLE to "x")) })
            assertFalse(File(dir, "edited-b.m4a").exists())
        }
    }

    @Test
    fun aMoovThatIsCutAtTheEdgeOfAnInnerBoxIsRefusedAsWell() {
        inTempDir { dir ->
            val whole = usual(moovFirst = false)
            val trak = Mp4Rd.find(whole, "moov", "trak")!!
            // The file ends exactly where the track ends: what is left looks whole, yet the box around it says it is longer.
            val f = dir.put("a.m4a", whole.copyOfRange(0, trak.end))
            assertEquals(TagProblem.DAMAGED, problemOf { readTags(f) })
            assertEquals(TagProblem.DAMAGED, problemOf { edited(f, edit(TagField.TITLE to "x")) })
            assertFalse(File(dir, "edited-a.m4a").exists())
        }
    }

    @Test
    fun aChunkOffsetInsideMoovIsRefusedWhenTheBoxWouldMove() {
        inTempDir { dir ->
            val original = usual(moovFirst = true)
            val bad = original.copyOf()
            val table = Mp4Rd.find(bad, "moov", "trak", "mdia", "minf", "stbl")!!.let { s -> Mp4Rd.boxes(bad, s.payload, s.end).first() }
            val moov = Mp4Rd.boxes(bad).first { it.type == "moov" }
            val inside = moov.start + 40
            for (k in 0 until 4) bad[table.payload + 8 + k] = (inside shr (8 * (3 - k))).toByte()
            val f = dir.put("a.m4a", bad)
            assertEquals(TagProblem.DAMAGED, problemOf { edited(f, edit(TagField.TITLE to "A much longer title than the one before ".repeat(5))) })
        }
    }

    @Test
    fun theSizeOfABoxThatCannotBeRightIsRefused() {
        inTempDir { dir ->
            val whole = usual()
            val bad = whole.copyOf()
            val moov = Mp4Rd.boxes(bad).first { it.type == "moov" }
            val trak = Mp4Rd.find(bad, "moov", "trak")!!
            // The track claims to be longer than the box around it.
            for (k in 0 until 4) bad[trak.start + k] = (0x7FFFFFF0 shr (8 * (3 - k))).toByte()
            val f = dir.put("a.m4a", bad)
            assertEquals(TagProblem.DAMAGED, problemOf { edited(f, edit(TagField.TITLE to "x")) })
            assertTrue(moov.end <= bad.size)
        }
    }
}
