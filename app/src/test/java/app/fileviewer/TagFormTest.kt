package app.fileviewer

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagFormTest {
    private fun dataOf(name: String): TagData = inTempDir { dir ->
        val f = dir.put(name, Samples.all().first { it.first == name }.second)
        readTags(f)
    }

    private fun <T> inTempDir(body: (File) -> T): T {
        val dir = java.nio.file.Files.createTempDirectory("tagform").toFile()
        try {
            return body(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private val jpeg = fakeJpeg(64, 48, 300)

    @Test
    fun aFormShowsEveryFieldTheFormatCanHold() {
        val flac = draftOf(dataOf("usual.flac"))
        assertEquals(TagField.entries.toSet(), flac.values.keys)
        val wav = draftOf(dataOf("usual.wav"))
        assertEquals(supportedFields(AudioFormat.WAV), wav.values.keys)
        assertEquals("Песня о главном", wav.text(TagField.TITLE))
        assertEquals("", wav.text(TagField.COMPOSER))
    }

    @Test
    fun aFormThatWasNotTouchedChangesNothing() {
        for ((name, _) in Samples.all()) {
            val data = dataOf(name)
            val draft = draftOf(data)
            assertTrue(name, editOf(data, draft).isEmpty())
            assertFalse(name, isChanged(data, draft))
        }
    }

    @Test
    fun onlyTheFieldsThatWereTouchedAreInTheEdit() {
        val data = dataOf("usual.flac")
        val draft = draftOf(data).with(TagField.TITLE, "Другое").with(TagField.ALBUM, data.text(TagField.ALBUM))
        val edit = editOf(data, draft)
        assertEquals(mapOf(TagField.TITLE to "Другое"), edit.fields)
        assertTrue(edit.cover is CoverChange.Keep)
        assertTrue(isChanged(data, draft))
    }

    @Test
    fun aFieldTypedAgainTheSameWayOnceCleanedIsNotAChange() {
        val data = dataOf("usual.flac")
        val draft = draftOf(data).with(TagField.TITLE, "  " + data.text(TagField.TITLE) + " \n").with(TagField.TRACK, "03x")
        // The title is the same once the spaces are gone; "03x" becomes "03", which is not "3".
        assertEquals(mapOf(TagField.TRACK to "03"), editOf(data, draft).fields)
    }

    @Test
    fun aNumberTakenAwayTakesItsTotalWithIt() {
        for (name in listOf("usual.flac", "v23.mp3", "first.m4a", "a.opus")) {
            val data = dataOf(name)
            assertEquals(name, "3", data.text(TagField.TRACK))
            assertEquals(name, "12", data.text(TagField.TRACK_TOTAL))
            val edit = editOf(data, draftOf(data).with(TagField.TRACK, ""))
            assertEquals(name, mapOf(TagField.TRACK to "", TagField.TRACK_TOTAL to ""), edit.fields)
        }
    }

    @Test
    fun aTotalTypedWithoutANumberIsLeftOutForID3ButKeptWhereTheFormatCanHoldIt() {
        inTempDir { dir ->
            val mp3 = readTags(dir.put("a.mp3", cat(Id3Fx.tag(3, listOf(Id3Fx.text(3, "TIT2", "T"))), Id3Fx.sound())))
            assertEquals("", mp3.text(TagField.DISC))
            // A tag of ID3 holds a total only behind a number: the disc total typed alone is not written.
            assertTrue(editOf(mp3, draftOf(mp3).with(TagField.DISC_TOTAL, "9")).isEmpty())
            // With the number it is.
            assertEquals(
                mapOf(TagField.DISC to "1", TagField.DISC_TOTAL to "9"),
                editOf(mp3, draftOf(mp3).with(TagField.DISC, "1").with(TagField.DISC_TOTAL, "9")).fields
            )
        }
        inTempDir { dir ->
            val opus = readTags(dir.put("a.opus", OggFx.opus(listOf("TITLE=T"))))
            val total = editOf(opus, draftOf(opus).with(TagField.DISC_TOTAL, "9"))
            assertEquals(mapOf(TagField.DISC_TOTAL to "9"), total.fields)
        }
    }

    @Test
    fun aFileThatHadATotalWithoutANumberKeepsItWhenSomethingElseChanges() {
        inTempDir { dir ->
            val f = dir.put("a.opus", OggFx.opus(listOf("TITLE=T", "TRACKTOTAL=12")))
            val data = readTags(f)
            assertEquals("", data.text(TagField.TRACK))
            assertEquals("12", data.text(TagField.TRACK_TOTAL))
            val edit = editOf(data, draftOf(data).with(TagField.TITLE, "Other"))
            assertEquals(mapOf(TagField.TITLE to "Other"), edit.fields)
        }
    }

    @Test
    fun theCoverIsLeftAloneWhenItIsTheSameOrThereIsNothingToTakeAway() {
        val withCover = dataOf("first.m4a")
        val same = draftOf(withCover).withCover(CoverChange.Replace(TagCover(withCover.cover!!.data.copyOf(), "image/jpeg")))
        assertTrue(editOf(withCover, same).isEmpty())
        val other = TagCover(fakeJpeg(32, 32, 100, seed = 9), "image/jpeg")
        val replaced = editOf(withCover, draftOf(withCover).withCover(CoverChange.Replace(other)))
        assertTrue(replaced.cover is CoverChange.Replace)
        assertTrue(editOf(withCover, draftOf(withCover).withCover(CoverChange.Remove)).cover is CoverChange.Remove)

        inTempDir { dir ->
            val without = readTags(dir.put("a.opus", OggFx.opus(listOf("TITLE=T"))))
            assertNull(without.cover)
            assertTrue(editOf(without, draftOf(without).withCover(CoverChange.Remove)).isEmpty())
        }
    }

    @Test
    fun aFormatWithoutRoomForAPictureNeverGetsOne() {
        val wav = dataOf("usual.wav")
        val draft = draftOf(wav).withCover(CoverChange.Replace(coverOf(jpeg)))
        assertTrue(editOf(wav, draft).isEmpty())
    }

    @Test
    fun theCoverShownIsTheOneThatWillBeThere() {
        val data = dataOf("first.m4a")
        val draft = draftOf(data)
        assertArrayEquals(data.cover!!.data, shownCover(data, draft)!!.data)
        assertNull(shownCover(data, draft.withCover(CoverChange.Remove)))
        val other = coverOf(jpeg)
        assertArrayEquals(jpeg, shownCover(data, draft.withCover(CoverChange.Replace(other)))!!.data)
    }

    @Test
    fun theFixOfABrokenTextChangesManyFieldsAtOnce() {
        val draft = TagDraft(mapOf(TagField.TITLE to "a", TagField.ARTIST to "b"))
        val changed = draft.withAll(mapOf(TagField.TITLE to "x", TagField.ALBUM to "y"))
        assertEquals("x", changed.text(TagField.TITLE))
        assertEquals("b", changed.text(TagField.ARTIST))
        assertEquals("y", changed.text(TagField.ALBUM))
        assertEquals("", changed.text(TagField.GENRE))
    }

    @Test
    fun aYearIsAdvisedOnlyWhenItDoesNotLookLikeADate() {
        assertNull(noteFor(TagField.YEAR, ""))
        assertNull(noteFor(TagField.YEAR, "1999"))
        assertNull(noteFor(TagField.YEAR, "1999-05"))
        assertNull(noteFor(TagField.YEAR, " 1999-05-03 "))
        assertEquals(FieldNote.YEAR_SHAPE, noteFor(TagField.YEAR, "99"))
        assertEquals(FieldNote.YEAR_SHAPE, noteFor(TagField.YEAR, "May 1999"))
        assertNull(noteFor(TagField.TITLE, "anything"))
    }

    @Test
    fun genresAreSuggestedByTheirStartFirst() {
        val s = genreSuggestions("ro")
        assertTrue(s.isNotEmpty())
        assertTrue(s.first().startsWith("ro", ignoreCase = true))
        assertTrue(s.size <= 6)
        assertTrue(genreSuggestions("").isEmpty())
        assertTrue(genreSuggestions("   ").isEmpty())
        assertFalse("Rock" in genreSuggestions("rock"))
        assertTrue(genreSuggestions("zzzzzz").isEmpty())
        // Letters from the middle of a name find it too, after the names that start with them.
        val inside = genreSuggestions("metal")
        assertTrue(inside.any { it.contains("Metal", ignoreCase = true) })
    }

    @Test
    fun aCoverIsScaledDownToFitAndNeverUp() {
        assertEquals(Pair(800, 600), coverSize(800, 600, 1000))
        assertEquals(Pair(1000, 750), coverSize(2000, 1500, 1000))
        assertEquals(Pair(750, 1000), coverSize(1500, 2000, 1000))
        assertEquals(Pair(1000, 1), coverSize(5000000, 1, 1000))
        assertEquals(Pair(1000, 3), coverSize(1001, 3, 1000))
        assertEquals(Pair(3, 1000), coverSize(3, 1001, 1000))
        assertEquals(Pair(1, 1), coverSize(0, 0, 1000))
    }

    /** The EXIF block of a camera: a TIFF header, one or two entries (the second is the orientation), the way [little] says. */
    private fun exifBlock(orientation: Int, little: Boolean, make: Boolean = false, type: Int = 3, count: Long = 1L): ByteArray {
        val b = Bld()
        fun u16(v: Int) = if (little) b.le16(v) else b.be16(v)
        fun u32(v: Long) = if (little) b.le32(v) else b.be32(v)
        b.ascii(if (little) "II" else "MM")
        u16(42)
        u32(8L)
        u16(if (make) 2 else 1)
        if (make) {
            u16(0x010F)
            u16(2)
            u32(4L)
            b.ascii("ABC").u8(0)
        }
        u16(0x0112)
        u16(type)
        u32(count)
        u16(orientation)
        u16(0)
        u32(0L)
        val segment = Bld().ascii("Exif").u8(0).u8(0).bytes(b.done()).done()
        return Bld().u8(0xFF).u8(0xE1).be16(segment.size + 2).bytes(segment).done()
    }

    /** A JPEG with [block] put in right behind its start, or behind the JFIF block. */
    private fun jpegWith(block: ByteArray, afterJfif: Boolean = false): ByteArray {
        val plain = fakeJpeg(64, 48, 50)
        val at = if (afterJfif) 2 + 2 + 16 else 2
        return cat(plain.copyOfRange(0, at), block, plain.copyOfRange(at, plain.size))
    }

    @Test
    fun theOrientationOfACameraPictureIsFoundInEitherByteOrder() {
        for (little in listOf(true, false)) {
            for (o in 1..8) {
                assertEquals("o=$o little=$little", o, exifOrientation(jpegWith(exifBlock(o, little))))
                assertEquals("o=$o little=$little", o, exifOrientation(jpegWith(exifBlock(o, little, make = true), afterJfif = true)))
            }
        }
    }

    @Test
    fun aPictureWithoutAnOrientationIsUpright() {
        assertEquals(1, exifOrientation(fakeJpeg(64, 48, 50)))
        assertEquals(1, exifOrientation(fakePng(32, 32)))
        assertEquals(1, exifOrientation(ByteArray(0)))
        assertEquals(1, exifOrientation(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
        // A number outside 1 to 8 means nothing.
        assertEquals(1, exifOrientation(jpegWith(exifBlock(0, true))))
        assertEquals(1, exifOrientation(jpegWith(exifBlock(9, false))))
        // The entry is not a single SHORT.
        assertEquals(1, exifOrientation(jpegWith(exifBlock(6, true, type = 4))))
        assertEquals(1, exifOrientation(jpegWith(exifBlock(6, true, count = 2L))))
    }

    @Test
    fun onlyABlockThatSaysExifIsRead() {
        // The same bytes under another name are no EXIF block ("Exif" with its last letter changed).
        val other = exifBlock(6, true)
        other[7] = 0x67
        assertEquals(1, exifOrientation(jpegWith(other)))
        // An XMP packet is a block of the same kind; it is passed by on the way to the EXIF one.
        val xmp = Bld().u8(0xFF).u8(0xE1).be16(2 + 29 + 4).ascii("http://ns.adobe.com/xap/1.0/").u8(0).ascii("<x/>").done()
        assertEquals(8, exifOrientation(jpegWith(cat(xmp, exifBlock(8, false)))))
        // Any number of 0xFF fill bytes may stand in front of a marker.
        for (fill in 1..3) {
            val padding = ByteArray(fill) { 0xFF.toByte() }
            assertEquals("fill=$fill", 6, exifOrientation(jpegWith(cat(padding, exifBlock(6, true)))))
        }
    }

    @Test
    fun anExifBlockThatIsCutOrBrokenNeverThrows() {
        val whole = jpegWith(exifBlock(6, true))
        for (n in 0..whole.size step 3) {
            val o = exifOrientation(whole.copyOf(n))
            assertTrue("cut at $n gave $o", o in 1..8)
        }
        // Every byte of the block spoiled in turn.
        for (i in 2 until 2 + 40) {
            val b = whole.copyOf()
            b[i] = (b[i].toInt() xor 0xFF).toByte()
            assertTrue(exifOrientation(b) in 1..8)
        }
        // A block whose length runs past the end of the picture, and an offset that points outside the block.
        val long = whole.copyOf()
        long[4] = 0x7F
        assertEquals(1, exifOrientation(long))
        val far = jpegWith(exifBlock(6, true))
        far[2 + 2 + 2 + 6 + 4] = 0x7F
        assertEquals(1, exifOrientation(far))
        // The block is the end of the picture and the offset leaves no room for the count of the entries: nothing is read past the end.
        val bare = cat(byteArrayOf(0xFF.toByte(), 0xD8.toByte()), exifBlock(6, true))
        assertEquals(6, exifOrientation(bare))
        val nearEnd = bare.copyOf()
        nearEnd[2 + 2 + 2 + 6 + 4] = (bare.size - 2 - 10 - 1).toByte()
        assertEquals(1, exifOrientation(nearEnd))
        // An entry that the end of the block cuts through is not read, however little of it is missing.
        val cutEntry = jpegWith(exifBlock(6, true))
        val length = ((cutEntry[4].toInt() and 0xFF) shl 8) or (cutEntry[5].toInt() and 0xFF)
        cutEntry[4] = ((length - 5) shr 8).toByte()
        cutEntry[5] = ((length - 5) and 0xFF).toByte()
        assertEquals(1, exifOrientation(cutEntry))
    }

    @Test
    fun everyOrientationHasItsTurnAndMirror() {
        assertEquals(Pair(0, false), exifTurn(1))
        assertEquals(Pair(0, true), exifTurn(2))
        assertEquals(Pair(180, false), exifTurn(3))
        assertEquals(Pair(180, true), exifTurn(4))
        assertEquals(Pair(90, true), exifTurn(5))
        assertEquals(Pair(90, false), exifTurn(6))
        assertEquals(Pair(270, true), exifTurn(7))
        assertEquals(Pair(270, false), exifTurn(8))
        assertEquals(Pair(0, false), exifTurn(0))
        assertEquals(Pair(0, false), exifTurn(99))
    }
}
