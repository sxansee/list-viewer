package app.fileviewer

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagWavTest {
    /** The items of the INFO list of the file (none when the file has no list). */
    private fun info(bytes: ByteArray): List<Pair<String, String>> = RiffRd.parse(bytes).first("LIST")?.let { RiffRd.infoItems(it) } ?: emptyList()

    /** The size in the header is the size of the file without its first eight bytes, and the chunks fill the file. */
    private fun assertWellFormed(bytes: ByteArray) {
        val riff = RiffRd.parse(bytes)
        assertEquals((bytes.size - 8).toLong(), riff.declared)
        assertEquals(bytes.size, riff.end)
    }

    /* ---------- Reading ---------- */

    @Test
    fun aWavFileIsRead() {
        inTempDir { dir ->
            val f = dir.put("a.wav", WavFx.usual())
            assertEquals(AudioFormat.WAV, detectFormat(f))
            val t = readTags(f)
            assertEquals(AudioFormat.WAV, t.format)
            assertEquals("Песня о главном", t.text(TagField.TITLE))
            assertEquals("Иван Петров", t.text(TagField.ARTIST))
            assertEquals("Альбом", t.text(TagField.ALBUM))
            assertEquals("2019", t.text(TagField.YEAR))
            assertEquals("3", t.text(TagField.TRACK))
            assertEquals("Rock", t.text(TagField.GENRE))
            assertNull(t.cover)
            assertTrue(t.fields.keys.all { it in supportedFields(AudioFormat.WAV) })
        }
    }

    @Test
    fun theTrackIsShownWithoutTheTotalAndAnotherNameOfTheItemIsKnown() {
        inTempDir { dir ->
            val chunks = listOf(WavFx.format(), WavFx.info(listOf(WavFx.item("IPRT", "3/12"), WavFx.item("ICMT", "first\nsecond"))), WavFx.sound())
            val t = readTags(dir.put("a.wav", WavFx.file(chunks)))
            assertEquals("3", t.text(TagField.TRACK))
            assertEquals("first\nsecond", t.text(TagField.COMMENT))
        }
    }

    @Test
    fun aFileWithoutTagsShowsNothing() {
        inTempDir { dir ->
            val t = readTags(dir.put("a.wav", WavFx.file(listOf(WavFx.format(), WavFx.sound()))))
            assertTrue(t.fields.isEmpty())
        }
    }

    /* ---------- Writing ---------- */

    @Test
    fun anEditChangesTheItemsThatWereChangedAndLeavesTheRest() {
        inTempDir { dir ->
            val original = WavFx.usual()
            val out = edited(dir.put("a.wav", original), edit(TagField.TITLE to "Новое название, подлиннее", TagField.GENRE to ""))
            val bytes = out.readBytes()
            assertWellFormed(bytes)
            val before = RiffRd.parse(original)
            val after = RiffRd.parse(bytes)
            assertEquals(before.chunks.map { it.id }, after.chunks.map { it.id })
            for (id in listOf("fmt ", "data")) assertArrayEquals(id, before.first(id)!!.bytes, after.first(id)!!.bytes)
            val items = info(bytes)
            assertEquals(listOf("INAM", "IART", "IPRD", "ICRD", "ITRK", "ISFT"), items.map { it.first })
            assertEquals("Новое название, подлиннее", items[0].second)
            assertEquals("Lavf58.76.100", items.last().second)
        }
    }

    @Test
    fun theItemsThatAreNotChangedStayByteForByteEvenInAnOldCodePage() {
        inTempDir { dir ->
            val old = "Привет".toByteArray(Charset1251) + byteArrayOf(0)
            val oldItem = WavFx.chunk("IART", old)
            val list = WavFx.chunk("LIST", cat("INFO".toByteArray(), oldItem, WavFx.item("INAM", "x")))
            val original = WavFx.file(listOf(WavFx.format(), list, WavFx.sound()))
            val out = edited(dir.put("a.wav", original), edit(TagField.TITLE to "y"))
            val bytes = out.readBytes()
            assertTrue(indexOf(bytes, oldItem) >= 0)
            assertEquals("y", readTags(out).text(TagField.TITLE))
        }
    }

    @Test
    fun theSoundIsNotTouchedAndTheDigestDoesNotSeeTheTags() {
        inTempDir { dir ->
            val f = dir.put("a.wav", WavFx.usual())
            val out = edited(f, edit(TagField.ARTIST to "X", TagField.COMMENT to "комментарий"))
            assertArrayEquals(WavFx.sound(), RiffRd.parse(out.readBytes()).first("data")!!.bytes)
            assertEquals(audioDigest(f), audioDigest(out))
            val none = dir.put("none.wav", WavFx.file(listOf(WavFx.format(), WavFx.sound())))
            assertEquals(audioDigest(f), audioDigest(none))
            val other = dir.put("other.wav", WavFx.file(listOf(WavFx.format(), WavFx.chunk("data", noise(52, 4000)))))
            assertTrue(audioDigest(f) != audioDigest(other))
            val withTail = dir.put("tail.wav", WavFx.file(listOf(WavFx.format(), WavFx.sound()), tail = byteArrayOf(1, 2, 3)))
            assertTrue(audioDigest(f) != audioDigest(withTail))
            val format = WavFx.format().copyOf().also { it[10] = 1 }
            assertTrue(audioDigest(f) != audioDigest(dir.put("fmt.wav", WavFx.file(listOf(format, WavFx.sound())))))
        }
    }

    @Test
    fun aNewListIsAddedBehindTheLastChunkAndTheSizeIsMadeRight() {
        inTempDir { dir ->
            val original = WavFx.file(listOf(WavFx.format(), WavFx.sound()))
            val f = dir.put("a.wav", original)
            val out = edited(f, edit(TagField.TITLE to "Первый", TagField.YEAR to "2020"))
            val bytes = out.readBytes()
            assertWellFormed(bytes)
            assertEquals(listOf("fmt ", "data", "LIST"), RiffRd.parse(bytes).chunks.map { it.id })
            assertEquals(listOf("INAM" to "Первый", "ICRD" to "2020"), info(bytes))
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    @Test
    fun aRecordingThatWasNeverClosedKeepsItsSizesAndGetsTheListInFrontOfTheSound() {
        inTempDir { dir ->
            // The sound chunk says that it is empty and the sound follows anyway; the size of the file says 0.
            val open = Bld().ascii("data").le32(0L).bytes(noise(1, 3001)).done()
            val original = WavFx.file(listOf(WavFx.format(), open), riffSize = 0L)
            val f = dir.put("a.wav", original)
            val out = edited(f, edit(TagField.TITLE to "Запись"))
            val expected = WavFx.file(listOf(WavFx.format(), WavFx.info(listOf(WavFx.item("INAM", "Запись"))), open), riffSize = 0L)
            assertArrayEquals(expected, out.readBytes())
            assertEquals("Запись", readTags(out).text(TagField.TITLE))
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    @Test
    fun aSizeThatDoesNotFitTheFileIsLeftAsItWas() {
        inTempDir { dir ->
            val chunks = listOf(WavFx.format(), WavFx.info(listOf(WavFx.item("INAM", "a"))), WavFx.sound())
            val original = WavFx.file(chunks, riffSize = 0xFFFFFFFFL)
            val out = edited(dir.put("a.wav", original), edit(TagField.TITLE to "Другое название"))
            val bytes = out.readBytes()
            assertEquals(0xFFFFFFFFL, Rd.le32(bytes, 4))
            assertEquals("Другое название", readTags(out).text(TagField.TITLE))
            assertArrayEquals(WavFx.sound(), RiffRd.parse(bytes).first("data")!!.bytes)
        }
    }

    @Test
    fun aFileThatWasCutAFewBytesShortIsStillReadAsItWasAfterTheListMakesItLonger() {
        inTempDir { dir ->
            // The sound chunk and the header say that there are 20 bytes more than the file holds; the new list is longer than 20 bytes.
            val open = Bld().ascii("data").le32(4020L).bytes(noise(1, 4000)).done()
            val body = cat("WAVE".toByteArray(), WavFx.format(), open)
            val original = cat("RIFF".toByteArray(), Bld().le32(body.size + 20L).done(), body)
            val f = dir.put("a.wav", original)
            val out = edited(f, edit(TagField.TITLE to "Название, которое длиннее двадцати байт"))
            val bytes = out.readBytes()
            assertEquals(audioDigest(f), audioDigest(out))
            assertEquals("Название, которое длиннее двадцати байт", readTags(out).text(TagField.TITLE))
            assertEquals((bytes.size - 8).toLong(), Rd.le32(bytes, 4))
            assertArrayEquals(open, tailOf(bytes, bytes.size - open.size))
        }
    }

    @Test
    fun whatFollowsTheChunksIsCopiedAsItWas() {
        inTempDir { dir ->
            val tail = Id3Fx.v1("t", "a", "b", "2000", "c", 1, 1)
            val original = WavFx.file(listOf(WavFx.format(), WavFx.sound()), tail = tail)
            val out = edited(dir.put("a.wav", original), edit(TagField.TITLE to "Первый"))
            val bytes = out.readBytes()
            assertArrayEquals(tail, tailOf(bytes, bytes.size - tail.size))
            assertEquals((bytes.size - tail.size - 8).toLong(), Rd.le32(bytes, 4))
            assertEquals("Первый", readTags(out).text(TagField.TITLE))
        }
    }

    @Test
    fun theLastItemTakenAwayTakesTheListAway() {
        inTempDir { dir ->
            val chunks = listOf(WavFx.format(), WavFx.info(listOf(WavFx.item("INAM", "Один"))), WavFx.sound())
            val out = edited(dir.put("a.wav", WavFx.file(chunks)), edit(TagField.TITLE to ""))
            val bytes = out.readBytes()
            assertWellFormed(bytes)
            assertEquals(listOf("fmt ", "data"), RiffRd.parse(bytes).chunks.map { it.id })
            assertTrue(readTags(out).fields.isEmpty())
        }
    }

    @Test
    fun itemsOfOddLengthArePadded() {
        inTempDir { dir ->
            val out = edited(dir.put("a.wav", WavFx.usual()), edit(TagField.TITLE to "ab", TagField.ARTIST to "abcde", TagField.ALBUM to "abc"))
            val bytes = out.readBytes()
            assertWellFormed(bytes)
            val items = info(bytes).toMap()
            assertEquals("ab", items["INAM"])
            assertEquals("abcde", items["IART"])
            assertEquals("abc", items["IPRD"])
        }
    }

    @Test
    fun theTotalOfTracksStaysBehindTheNumber() {
        inTempDir { dir ->
            val chunks = listOf(WavFx.format(), WavFx.info(listOf(WavFx.item("ITRK", "3/12"))), WavFx.sound())
            val f = dir.put("a.wav", WavFx.file(chunks))
            assertEquals("5/12", info(edited(f, edit(TagField.TRACK to "5")).readBytes()).toMap()["ITRK"])
            assertEquals("3", info(edited(f, edit(TagField.TRACK_TOTAL to "")).readBytes()).toMap()["ITRK"])
            assertTrue(info(edited(f, edit(TagField.TRACK to "")).readBytes()).none { it.first == "ITRK" })
        }
    }

    @Test
    fun anId3ChunkIsShownAndKeptInStep() {
        inTempDir { dir ->
            val tag = Id3Fx.tag(3, listOf(Id3Fx.text(3, "TIT2", "Заголовок"), Id3Fx.text(3, "TSSE", "encoder")))
            val original = WavFx.file(listOf(WavFx.format(), WavFx.chunk("id3 ", tag), WavFx.sound()))
            val f = dir.put("a.wav", original)
            assertEquals("Заголовок", readTags(f).text(TagField.TITLE))
            val out = edited(f, edit(TagField.ARTIST to "Артист"))
            val bytes = out.readBytes()
            assertWellFormed(bytes)
            val riff = RiffRd.parse(bytes)
            assertEquals(listOf("TIT2", "TSSE", "TPE1"), Id3Rd.parse(riff.first("id3 ")!!.data)!!.ids())
            assertEquals("Заголовок", info(bytes).toMap()["INAM"])
            assertEquals("Артист", info(bytes).toMap()["IART"])
            val back = readTags(out)
            assertEquals("Заголовок", back.text(TagField.TITLE))
            assertEquals("Артист", back.text(TagField.ARTIST))
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    /* ---------- What is not written ---------- */

    @Test
    fun aChangeThatAWavFileCannotHoldLeavesTheFileAsItWas() {
        inTempDir { dir ->
            val original = WavFx.usual()
            val f = dir.put("a.wav", original)
            assertArrayEquals(original, edited(f, TagEdit(emptyMap())).readBytes())
            assertArrayEquals(original, edited(f, edit(cover = CoverChange.Replace(coverOf(fakePng())))).readBytes())
            assertArrayEquals(original, edited(f, edit(TagField.COMPOSER to "x", TagField.LYRICS to "y", TagField.DISC to "2", TagField.ALBUM_ARTIST to "z")).readBytes())
        }
    }

    @Test
    fun anEditThatSaysWhatIsThereChangesNothing() {
        inTempDir { dir ->
            val original = WavFx.usual()
            assertArrayEquals(original, edited(dir.put("a.wav", original), edit(TagField.TITLE to "Песня о главном", TagField.GENRE to "Rock")).readBytes())
        }
    }

    @Test
    fun theSameEditTwiceGivesTheSameFile() {
        inTempDir { dir ->
            val e = edit(TagField.TITLE to "Другое", TagField.TRACK to "7", TagField.COMMENT to "a\nb")
            val once = edited(dir.put("a.wav", WavFx.usual()), e)
            assertArrayEquals(once.readBytes(), edited(once, e).readBytes())
        }
    }

    /* ---------- Files that are not changed ---------- */

    @Test
    fun aFileThatIsNotWavIsRefused() {
        inTempDir { dir ->
            val avi = cat("RIFF".toByteArray(), Bld().le32(100L).done(), "AVI ".toByteArray(), noise(1, 100))
            assertEquals(TagProblem.NOT_AUDIO, problemOf { readTags(dir.put("a.wav", avi)) })
            val noSound = WavFx.file(listOf(WavFx.format()))
            assertEquals(TagProblem.DAMAGED, problemOf { readTags(dir.put("b.wav", noSound)) })
            val noFormat = WavFx.file(listOf(WavFx.sound()))
            assertEquals(TagProblem.DAMAGED, problemOf { readTags(dir.put("c.wav", noFormat)) })
            val f = dir.put("d.wav", noSound)
            assertEquals(TagProblem.DAMAGED, problemOf { edited(f, edit(TagField.TITLE to "x")) })
            assertFalse(File(dir, "edited-d.wav").exists())
        }
    }

    /* ---------- Helpers ---------- */

    private val Charset1251 = java.nio.charset.Charset.forName("windows-1251")

    private fun indexOf(b: ByteArray, part: ByteArray): Int {
        outer@ for (i in 0..b.size - part.size) {
            for (k in part.indices) if (b[i + k] != part[k]) continue@outer
            return i
        }
        return -1
    }
}
