package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchTagsTest {
    private fun file(
        name: String,
        format: AudioFormat = AudioFormat.MP3,
        hasCover: Boolean = false,
        vararg fields: Pair<TagField, String>
    ) = BatchFile("key-$name", name, format, mapOf(*fields), hasCover)

    private val jpeg = TagCover(byteArrayOf(1, 2, 3), "image/jpeg")

    // ---- what the files say

    @Test
    fun aFieldThatAllFilesShareIsShownAsItIs() {
        val files = listOf(
            file("a", fields = arrayOf(TagField.ALBUM to "Night", TagField.ARTIST to "Ann")),
            file("b", fields = arrayOf(TagField.ALBUM to "Night", TagField.ARTIST to "Bob"))
        )
        val v = batchView(files)
        assertEquals("Night", (v[TagField.ALBUM] as BatchValue.Same).text)
        assertTrue(v[TagField.ARTIST] is BatchValue.Mixed)
        // A field that no file has is the same (empty) in all of them.
        assertEquals("", (v[TagField.GENRE] as BatchValue.Same).text)
    }

    @Test
    fun theTitleAndTheWordsAreNotInTheBatch() {
        val v = batchView(listOf(file("a", fields = arrayOf(TagField.TITLE to "x", TagField.LYRICS to "words"))))
        assertFalse(TagField.TITLE in v)
        assertFalse(TagField.LYRICS in v)
        assertFalse(TagField.TRACK in v)
    }

    @Test
    fun textsAreComparedAsTheyWouldBeSaved() {
        val files = listOf(
            file("a", fields = arrayOf(TagField.ALBUM to "Night ")),
            file("b", fields = arrayOf(TagField.ALBUM to "Night"))
        )
        assertEquals("Night", (batchView(files)[TagField.ALBUM] as BatchValue.Same).text)
    }

    @Test
    fun aFileThatCannotHoldAFieldDoesNotCountForIt() {
        val files = listOf(
            file("a", AudioFormat.WAV),
            file("b", AudioFormat.MP3, fields = arrayOf(TagField.COMPOSER to "Zed")),
            file("c", AudioFormat.MP3, fields = arrayOf(TagField.COMPOSER to "Zed"))
        )
        assertEquals("Zed", (batchView(files)[TagField.COMPOSER] as BatchValue.Same).text)
        // Only WAV files: nothing to show for the composer at all.
        assertFalse(TagField.COMPOSER in batchView(listOf(file("a", AudioFormat.WAV))))
        assertTrue(batchView(emptyList()).isEmpty())
    }

    @Test
    fun coversAreCounted() {
        assertEquals(1, coverCount(listOf(file("a", hasCover = true), file("b"))))
        assertEquals(0, coverCount(emptyList()))
    }

    // ---- what the person typed

    @Test
    fun aTypedFieldIsWrittenAndTheRestIsNotTouched() {
        val d = BatchDraft().with(TagField.ALBUM, "New", BatchValue.Mixed)
        val f = file("a", fields = arrayOf(TagField.ALBUM to "Old", TagField.ARTIST to "Ann", TagField.GENRE to "Rock"))
        val e = batchEditOf(f, d, 0, 1)
        assertEquals(mapOf(TagField.ALBUM to "New"), e.fields)
        assertTrue(e.cover is CoverChange.Keep)
    }

    @Test
    fun aFieldThatShowedDifferentAndWasEmptiedAgainIsLeftAlone() {
        val typed = BatchDraft().with(TagField.ARTIST, "A", BatchValue.Mixed)
        assertEquals("A", typed.typed[TagField.ARTIST])
        val emptied = typed.with(TagField.ARTIST, "", BatchValue.Mixed)
        assertTrue(emptied.typed.isEmpty())
        assertTrue(emptied.isEmpty)
    }

    @Test
    fun aFieldThatWasEmptiedOnPurposeIsTakenAwayFromEveryFile() {
        val shared = BatchDraft().with(TagField.COMMENT, "", BatchValue.Same("old note"))
        assertEquals("", shared.typed[TagField.COMMENT])
        val cleared = BatchDraft().clear(TagField.GENRE)
        val f = file("a", fields = arrayOf(TagField.GENRE to "Rock", TagField.COMMENT to "old note"))
        assertEquals(mapOf(TagField.GENRE to ""), batchEditOf(f, cleared, 0, 1).fields)
        assertEquals(mapOf(TagField.COMMENT to ""), batchEditOf(f, shared, 0, 1).fields)
        assertTrue(cleared.untouch(TagField.GENRE).isEmpty)
    }

    @Test
    fun aFileThatAlreadySaysItIsNotChanged() {
        val d = BatchDraft().with(TagField.ALBUM, "Night", BatchValue.Mixed)
        val same = file("a", fields = arrayOf(TagField.ALBUM to "Night"))
        val other = file("b", fields = arrayOf(TagField.ALBUM to "Day"))
        assertTrue(batchEditOf(same, d, 0, 2).isEmpty())
        assertFalse(batchEditOf(other, d, 1, 2).isEmpty())
        assertEquals(1, batchChangeCount(listOf(same, other), d))
        assertEquals(0, batchChangeCount(listOf(same, other), BatchDraft()))
        assertEquals(0, batchChangeCount(emptyList(), d))
    }

    @Test
    fun aFieldThatAFormatCannotHoldIsSkippedForThatFile() {
        val d = BatchDraft().with(TagField.COMPOSER, "Zed", BatchValue.Same("")).with(TagField.ALBUM, "X", BatchValue.Same(""))
        val wav = batchEditOf(file("a", AudioFormat.WAV), d, 0, 2)
        val mp3 = batchEditOf(file("b", AudioFormat.MP3), d, 1, 2)
        assertEquals(setOf(TagField.ALBUM), wav.fields.keys)
        assertEquals(setOf(TagField.ALBUM, TagField.COMPOSER), mp3.fields.keys)
        // A file of an unknown kind is never written.
        assertTrue(batchEditOf(file("c", AudioFormat.UNKNOWN), d, 0, 1).isEmpty())
    }

    // ---- numbering

    @Test
    fun filesAreNumberedInTheOrderOfTheList() {
        val d = BatchDraft(number = true)
        val files = (1..3).map { file("f$it") }
        val tracks = files.mapIndexed { i, f -> batchEditOf(f, d, i, files.size).fields[TagField.TRACK] }
        assertEquals(listOf("1", "2", "3"), tracks)
        assertEquals(3, batchChangeCount(files, d))
    }

    @Test
    fun theNumbersCanStartElseAndTheTotalIsTheHighestNumber() {
        val d = BatchDraft(number = true, numberFrom = 5, numberTotal = true)
        val files = (1..3).map { file("f$it") }
        val e = files.mapIndexed { i, f -> batchEditOf(f, d, i, files.size) }
        assertEquals(listOf("5", "6", "7"), e.map { it.fields[TagField.TRACK] })
        assertEquals(listOf("7", "7", "7"), e.map { it.fields[TagField.TRACK_TOTAL] })
        assertEquals(0, batchTrackOf(0, -3))
        assertEquals(99_999, batchTrackOf(5, 99_999))
    }

    @Test
    fun aFileThatIsNumberedAlreadyIsNotChanged() {
        val d = BatchDraft(number = true)
        val f = file("a", fields = arrayOf(TagField.TRACK to "2"))
        assertTrue(batchEditOf(f, d, 1, 3).isEmpty())
        assertFalse(batchEditOf(f, d, 0, 3).isEmpty())
    }

    @Test
    fun theTotalOfAnId3TagNeedsANumberToStandWith() {
        // A file with no number and nothing to number it by: the total alone is not written.
        val d = BatchDraft().with(TagField.TRACK_TOTAL, "12", BatchValue.Same(""))
        assertTrue(batchEditOf(file("a"), d, 0, 1).isEmpty())
        val withNumber = file("b", fields = arrayOf(TagField.TRACK to "3"))
        assertEquals(mapOf(TagField.TRACK_TOTAL to "12"), batchEditOf(withNumber, d, 0, 1).fields)
    }

    // ---- the cover

    @Test
    fun aNewCoverGoesToEveryFileThatCanHoldOne() {
        val d = BatchDraft(cover = CoverChange.Replace(jpeg))
        assertTrue(batchEditOf(file("a"), d, 0, 2).cover is CoverChange.Replace)
        assertTrue(batchEditOf(file("b", hasCover = true), d, 1, 2).cover is CoverChange.Replace)
        // A WAV file has no place for a picture.
        assertTrue(batchEditOf(file("c", AudioFormat.WAV), d, 0, 1).isEmpty())
    }

    @Test
    fun takingCoversAwayTouchesOnlyTheFilesThatHaveOne() {
        val d = BatchDraft(cover = CoverChange.Remove)
        assertTrue(batchEditOf(file("a"), d, 0, 2).isEmpty())
        assertTrue(batchEditOf(file("b", hasCover = true), d, 1, 2).cover is CoverChange.Remove)
        assertEquals(1, batchChangeCount(listOf(file("a"), file("b", hasCover = true)), d))
        assertFalse(d.isEmpty)
        assertNull((BatchDraft().typed)[TagField.ARTIST])
    }
}
