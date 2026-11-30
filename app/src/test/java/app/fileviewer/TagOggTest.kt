package app.fileviewer

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagOggTest {
    private val jpeg = fakeJpeg(64, 48, 300)

    private val lines = listOf(
        "TITLE=Песня о главном", "ARTIST=Иван Петров", "ALBUM=Альбом", "DATE=2019", "TRACKNUMBER=3", "TRACKTOTAL=12",
        "DISCNUMBER=1", "GENRE=Rock", "ENCODER=libopus"
    )

    private fun opus(extra: List<String> = emptyList(), padding: Int = 0): ByteArray = OggFx.opus(lines + extra, padding = padding)

    private fun vorbis(extra: List<String> = emptyList()): ByteArray = OggFx.vorbis(lines + extra)

    /**
     * Every page is whole, has the right checksum and the number that follows the page before it. A page says that it goes on with the
     * packet of the page before it exactly when that page left a packet open, and its position is -1 exactly when no packet ends on it.
     */
    private fun assertValidStream(bytes: ByteArray) {
        val pages = OggRd.pages(bytes)
        for ((i, p) in pages.withIndex()) {
            assertTrue("checksum of page $i", p.crcOk)
            assertEquals("number of page $i", i.toLong(), p.seq)
            val left = i > 0 && pages[i - 1].lacing.lastOrNull() == 255
            assertEquals("page $i goes on with the packet of the page before it", left, (p.flags and 1) != 0)
            assertEquals("position of page $i", p.lacing.any { it < 255 }, p.granule != -1L)
        }
    }

    /** The pages of the sound are what they were (same bytes of sound, positions, flags and cuts); only their numbers may have changed. */
    private fun assertSoundKept(before: ByteArray, after: ByteArray, packets: Int) {
        val a = OggRd.pages(before)
        val b = OggRd.pages(after)
        val headerBefore = OggRd.pagesOfPackets(a, packets)
        val headerAfter = OggRd.pagesOfPackets(b, packets)
        assertEquals(a.size - headerBefore, b.size - headerAfter)
        for (i in 0 until a.size - headerBefore) {
            val x = a[headerBefore + i]
            val y = b[headerAfter + i]
            assertArrayEquals("body of sound page $i", x.body, y.body)
            assertEquals(x.lacing.toList(), y.lacing.toList())
            assertEquals(x.granule, y.granule)
            assertEquals(x.flags, y.flags)
            assertEquals(x.serial, y.serial)
            assertEquals((headerAfter + i).toLong(), y.seq)
            assertTrue("checksum of sound page $i", y.crcOk)
        }
    }

    private fun commentLines(file: ByteArray, opus: Boolean): List<String> {
        val packet = OggRd.packets(OggRd.pages(file))[1]
        return FlacRd.comments(packet, if (opus) 8 else 7).second
    }

    /* ---------- Reading ---------- */

    @Test
    fun anOpusFileIsRead() {
        inTempDir { dir ->
            val f = dir.put("a.opus", opus(listOf(OggFx.pictureLine(jpeg))))
            assertEquals(AudioFormat.OPUS, detectFormat(f))
            val t = readTags(f)
            assertEquals(AudioFormat.OPUS, t.format)
            assertEquals("Песня о главном", t.text(TagField.TITLE))
            assertEquals("Иван Петров", t.text(TagField.ARTIST))
            assertEquals("Альбом", t.text(TagField.ALBUM))
            assertEquals("2019", t.text(TagField.YEAR))
            assertEquals("3", t.text(TagField.TRACK))
            assertEquals("12", t.text(TagField.TRACK_TOTAL))
            assertEquals("1", t.text(TagField.DISC))
            assertEquals("Rock", t.text(TagField.GENRE))
            assertEquals("image/jpeg", t.cover!!.mime)
            assertArrayEquals(jpeg, t.cover!!.data)
        }
    }

    @Test
    fun aVorbisFileIsRead() {
        inTempDir { dir ->
            val f = dir.put("a.ogg", vorbis(listOf(OggFx.pictureLine(jpeg))))
            assertEquals(AudioFormat.OGG, detectFormat(f))
            val t = readTags(f)
            assertEquals(AudioFormat.OGG, t.format)
            assertEquals("Песня о главном", t.text(TagField.TITLE))
            assertEquals("12", t.text(TagField.TRACK_TOTAL))
            assertArrayEquals(jpeg, t.cover!!.data)
        }
    }

    @Test
    fun theOldWayToKeepACoverIsReadToo() {
        inTempDir { dir ->
            val legacy = listOf("COVERART=" + base64Encode(jpeg), "COVERARTMIME=image/jpeg")
            val f = dir.put("a.ogg", vorbis(legacy))
            assertArrayEquals(jpeg, readTags(f).cover!!.data)
            val png = fakePng()
            val replaced = edited(f, edit(cover = CoverChange.Replace(coverOf(png))))
            assertArrayEquals(png, readTags(replaced).cover!!.data)
            assertTrue(commentLines(replaced.readBytes(), false).none { it.startsWith("COVERART") })
            val removed = edited(f, edit(cover = CoverChange.Remove))
            assertNull(readTags(removed).cover)
            assertTrue(commentLines(removed.readBytes(), false).none { it.startsWith("COVERART") })
        }
    }

    /* ---------- Writing the header ---------- */

    @Test
    fun aSmallChangeTakesOnlyTheCommentsAndLeavesTheSoundPagesAlone() {
        inTempDir { dir ->
            val original = opus()
            val f = dir.put("a.opus", original)
            val out = edited(f, edit(TagField.TITLE to "Новое название", TagField.YEAR to "2020"))
            val bytes = out.readBytes()
            assertValidStream(bytes)
            val before = OggRd.pages(original)
            val after = OggRd.pages(bytes)
            assertEquals(before.size, after.size)
            assertArrayEquals(before[0].bytes, after[0].bytes)
            for (i in 2 until before.size) assertArrayEquals("page $i", before[i].bytes, after[i].bytes)
            val c = FlacRd.comments(OggRd.packets(after)[1], 8)
            assertEquals("libopus 1.3.1", c.first)
            assertEquals(lines.map { if (it.startsWith("TITLE=")) "TITLE=Новое название" else if (it.startsWith("DATE=")) "DATE=2020" else it }, c.second)
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    @Test
    fun aBiggerHeaderTakesMorePagesAndTheSoundPagesAreNumberedAgain() {
        inTempDir { dir ->
            val original = opus()
            val f = dir.put("a.opus", original)
            val big = fakeJpeg(600, 600, 300_000)
            val out = edited(f, edit(cover = CoverChange.Replace(coverOf(big))))
            val bytes = out.readBytes()
            assertValidStream(bytes)
            assertTrue(OggRd.pagesOfPackets(OggRd.pages(bytes), 2) > 5)
            assertSoundKept(original, bytes, 2)
            assertArrayEquals(big, readTags(out).cover!!.data)
            assertEquals(audioDigest(f), audioDigest(out))
            // And back again: the pages are numbered down.
            val small = edited(out, edit(cover = CoverChange.Remove))
            assertValidStream(small.readBytes())
            assertSoundKept(original, small.readBytes(), 2)
            assertNull(readTags(small).cover)
        }
    }

    @Test
    fun aVorbisFileKeepsItsIdentificationAndSetupHeaders() {
        inTempDir { dir ->
            val original = vorbis()
            val f = dir.put("a.ogg", original)
            val out = edited(f, edit(TagField.ARTIST to "Другой", cover = CoverChange.Replace(coverOf(fakeJpeg(200, 200, 100_000)))))
            val bytes = out.readBytes()
            assertValidStream(bytes)
            val packets = OggRd.packets(OggRd.pages(bytes))
            assertArrayEquals(OggFx.vorbisId(), packets[0])
            assertArrayEquals(OggFx.vorbisSetup(), packets[2])
            val comment = packets[1]
            assertEquals(3, Rd.u8(comment, 0))
            assertEquals("vorbis", Rd.ascii(comment, 1, 6))
            assertEquals(1, Rd.u8(comment, comment.size - 1))
            val c = FlacRd.comments(comment, 7)
            assertEquals("Xiph.Org libVorbis I 20200704", c.first)
            assertTrue("ARTIST=Другой" in c.second && "TITLE=Песня о главном" in c.second)
            assertSoundKept(original, bytes, 3)
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    @Test
    fun aCommentPacketOfAnyLengthIsLaidOutRightEvenWhenItIsAMultipleOf255() {
        inTempDir { dir ->
            // A packet whose length is a multiple of 255 needs a closing segment of length 0, or it runs into the next packet.
            for ((name, original) in listOf("a.opus" to opus(), "a.ogg" to vorbis())) {
                val f = dir.put(name, original)
                var multiples = 0
                for (n in 1..620) {
                    val title = "t".repeat(n)
                    val out = edited(f, edit(TagField.TITLE to title))
                    val bytes = out.readBytes()
                    assertValidStream(bytes)
                    if (OggRd.packets(OggRd.pages(bytes))[1].size % 255 == 0) multiples++
                    assertTrue("$name, $n letters", commentLines(bytes, name.endsWith(".opus")).contains("TITLE=$title"))
                    assertEquals("$name, $n letters", title, readTags(out).text(TagField.TITLE))
                }
                // Any 620 sizes in a row pass at least two multiples of 255.
                assertTrue("$name: the sizes passed $multiples multiples of 255", multiples >= 2)
            }
        }
    }

    @Test
    fun aStreamThatEndsWithItsHeadersKeepsItsEndFlagOnItsLastPageOnly() {
        inTempDir { dir ->
            val head = OggFx.pages(listOf(OggFx.opusHead()), 0x1234, 0, true, false, 0L)
            val tags = OggFx.pages(listOf(OggFx.opusTags(lines)), 0x1234, 1, false, true, 0L)
            val f = dir.put("a.opus", cat(*(head + tags).toTypedArray()))
            for (title in listOf("Другое", "т".repeat(10000))) {
                val out = edited(f, edit(TagField.TITLE to title))
                val bytes = out.readBytes()
                assertValidStream(bytes)
                assertEquals(title, readTags(out).text(TagField.TITLE))
                val pages = OggRd.pages(bytes)
                assertTrue((pages.last().flags and 4) != 0)
                assertTrue(pages.dropLast(1).none { (it.flags and 4) != 0 })
            }
            // A stream that goes on after the headers does not get the flag on them.
            val longer = edited(dir.put("b.opus", opus()), edit(TagField.TITLE to "т".repeat(10000)))
            val pages = OggRd.pages(longer.readBytes())
            assertTrue(pages.size > 10)
            assertTrue(pages.dropLast(1).none { (it.flags and 4) != 0 })
            assertTrue((pages.last().flags and 4) != 0)
        }
    }

    @Test
    fun anEmptyEditChangesNothing() {
        inTempDir { dir ->
            for ((name, bytes) in listOf("a.opus" to opus(padding = 100), "b.ogg" to vorbis())) {
                val f = dir.put(name, bytes)
                assertArrayEquals(name, bytes, edited(f, TagEdit(emptyMap())).readBytes())
            }
        }
    }

    @Test
    fun anEditThatSaysWhatIsThereChangesNothingEvenWithPaddingInTheTags() {
        inTempDir { dir ->
            val original = opus(padding = 300)
            val f = dir.put("a.opus", original)
            assertArrayEquals(original, edited(f, edit(TagField.TITLE to "Песня о главном", TagField.TRACK to "3")).readBytes())
        }
    }

    @Test
    fun theSameEditTwiceGivesTheSameFile() {
        inTempDir { dir ->
            val e = edit(TagField.TITLE to "Другое", TagField.DISC to "2", TagField.LYRICS to "a\nb", cover = CoverChange.Replace(coverOf(fakePng(32, 32, 20_000))))
            for ((name, bytes) in listOf("a.opus" to opus(), "b.ogg" to vorbis())) {
                val once = edited(dir.put(name, bytes), e)
                assertArrayEquals(name, once.readBytes(), edited(once, e).readBytes())
            }
        }
    }

    /* ---------- Writing the lines ---------- */

    @Test
    fun theLinesThatAreNotKnownAndTheVendorStay() {
        inTempDir { dir ->
            val extra = listOf("REPLAYGAIN_TRACK_GAIN=-6.50 dB", "MY OWN NAME=значение")
            val out = edited(dir.put("a.opus", opus(extra)), edit(TagField.ALBUM to "Другой"))
            val result = commentLines(out.readBytes(), true)
            assertTrue(extra.all { it in result })
            assertTrue("ENCODER=libopus" in result)
            assertEquals("Другой", readTags(out).text(TagField.ALBUM))
        }
    }

    @Test
    fun anEmptyTextTakesTheLineAwayAndTheTotalIsKeptSeparately() {
        inTempDir { dir ->
            val out = edited(dir.put("a.opus", opus()), edit(TagField.GENRE to "", TagField.TRACK to "5"))
            val result = commentLines(out.readBytes(), true)
            assertTrue(result.none { it.startsWith("GENRE=") })
            assertTrue("TRACKNUMBER=5" in result && "TRACKTOTAL=12" in result)
        }
    }

    /* ---------- The cover ---------- */

    @Test
    fun theCoverIsReplacedAndTheBackCoverStays() {
        inTempDir { dir ->
            val back = OggFx.pictureLine(fakeJpeg(30, 30, 80, seed = 5), type = 4)
            val f = dir.put("a.opus", opus(listOf(back, OggFx.pictureLine(jpeg))))
            val png = fakePng(32, 32, 100)
            val out = edited(f, edit(cover = CoverChange.Replace(coverOf(png))))
            val pictures = commentLines(out.readBytes(), true).filter { it.startsWith("METADATA_BLOCK_PICTURE=") }
            assertEquals(2, pictures.size)
            assertEquals(back, pictures[0])
            val front = FlacRd.picture(base64Decode(pictures[1].substringAfter('='))!!)
            assertEquals(3, front.type)
            assertEquals("image/png", front.mime)
            assertArrayEquals(png, front.image)
            assertArrayEquals(png, readTags(out).cover!!.data)
        }
    }

    @Test
    fun severalFrontCoversAreAllReplacedOrRemovedAndTheBackCoverStays() {
        inTempDir { dir ->
            val back = OggFx.pictureLine(fakeJpeg(30, 30, 80, seed = 5), type = 4)
            val fronts = listOf(
                OggFx.pictureLine(fakeJpeg(64, 48, 100, seed = 6)), OggFx.pictureLine(fakeJpeg(64, 48, 100, seed = 7)),
                OggFx.pictureLine(fakeJpeg(64, 48, 100, seed = 8), type = 0)
            )
            val f = dir.put("a.opus", opus(fronts + back))
            fun pictures(file: File) = commentLines(file.readBytes(), true).filter { it.startsWith("METADATA_BLOCK_PICTURE=") }
            assertEquals(listOf(back), pictures(edited(f, edit(cover = CoverChange.Remove))))
            val replaced = pictures(edited(f, edit(cover = CoverChange.Replace(coverOf(fakePng())))))
            assertEquals(2, replaced.size)
            assertEquals(1, replaced.count { FlacRd.picture(base64Decode(it.substringAfter('='))!!).type == 3 })
            assertTrue(back in replaced)
        }
    }

    @Test
    fun theCoverIsRemovedAndKeptAndAdded() {
        inTempDir { dir ->
            val f = dir.put("a.opus", opus(listOf(OggFx.pictureLine(jpeg))))
            assertArrayEquals(jpeg, readTags(edited(f, edit(TagField.TITLE to "x"))).cover!!.data)
            val removed = edited(f, edit(cover = CoverChange.Remove))
            assertNull(readTags(removed).cover)
            assertEquals(lines, commentLines(removed.readBytes(), true))
            val added = edited(dir.put("b.opus", opus()), edit(cover = CoverChange.Replace(coverOf(jpeg))))
            assertArrayEquals(jpeg, readTags(added).cover!!.data)
        }
    }

    /* ---------- More than one stream ---------- */

    @Test
    fun aChainOfStreamsIsChangedInItsFirstStreamOnly() {
        inTempDir { dir ->
            val first = OggFx.opus(lines, serial = 0x11)
            val second = OggFx.opus(listOf("TITLE=Вторая запись", "ARTIST=Другой"), serial = 0x22)
            val f = dir.put("a.opus", cat(first, second))
            assertEquals("Песня о главном", readTags(f).text(TagField.TITLE))
            val out = edited(f, edit(TagField.TITLE to "Новое", cover = CoverChange.Replace(coverOf(fakeJpeg(300, 300, 150_000)))))
            val bytes = out.readBytes()
            assertArrayEquals(second, tailOf(bytes, bytes.size - second.size))
            val pages = OggRd.pages(bytes).filter { it.serial == 0x11L }
            for ((i, p) in pages.withIndex()) {
                assertTrue(p.crcOk)
                assertEquals(i.toLong(), p.seq)
            }
            assertEquals("Новое", readTags(out).text(TagField.TITLE))
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    /* ---------- Files that are not changed ---------- */

    private fun problem(dir: File, name: String, bytes: ByteArray): TagProblem? = problemOf { readTags(dir.put(name, bytes)) }

    @Test
    fun aFileThatIsNeitherVorbisNorOpusIsRefused() {
        inTempDir { dir ->
            val speex = cat(*OggFx.pages(listOf("Speex   ".toByteArray() + noise(1, 72)), 5, 0, true, false, 0L).toTypedArray(),
                *OggFx.pages(listOf(noise(2, 40)), 5, 1, false, false, 0L).toTypedArray(), *OggFx.sound(5, 2).toTypedArray())
            val f = dir.put("a.ogg", speex)
            assertEquals(TagProblem.UNSUPPORTED, problemOf { readTags(f) })
            assertEquals(TagProblem.UNSUPPORTED, problemOf { edited(f, edit(TagField.TITLE to "x")) })
            assertFalse(File(dir, "edited-a.ogg").exists())
        }
    }

    @Test
    fun aStreamWhoseSoundStartsOnTheLastHeaderPageIsRefused() {
        inTempDir { dir ->
            val head = OggFx.pages(listOf(OggFx.vorbisId()), 7, 0, true, false, 0L)
            val shared = OggFx.pages(listOf(OggFx.vorbisComment(lines), OggFx.vorbisSetup(), noise(3, 100)), 7, 1, false, true, 960L)
            val f = dir.put("a.ogg", cat(*(head + shared).toTypedArray()))
            assertEquals(TagProblem.UNSUPPORTED, problemOf { edited(f, edit(TagField.TITLE to "x")) })
        }
    }

    @Test
    fun twoStreamsMixedTogetherAreRefused() {
        inTempDir { dir ->
            val a = OggFx.pages(listOf(OggFx.opusHead()), 1, 0, true, false, 0L)
            val b = OggFx.pages(listOf(OggFx.opusHead()), 2, 0, true, false, 0L)
            val tags = OggFx.pages(listOf(OggFx.opusTags(lines)), 1, 1, false, false, 0L)
            val f = dir.put("a.opus", cat(*(a + b + tags + OggFx.sound(1, 2)).toTypedArray()))
            assertEquals(TagProblem.UNSUPPORTED, problemOf { edited(f, edit(TagField.TITLE to "x")) })
        }
    }

    @Test
    fun headersThatAreCutShortOrNotWhatTheyShouldBeAreRefused() {
        inTempDir { dir ->
            val whole = opus()
            val firstTagPage = OggRd.pages(whole)[1]
            assertEquals(TagProblem.DAMAGED, problem(dir, "cut.opus", whole.copyOf(firstTagPage.start + 40)))
            assertEquals(TagProblem.DAMAGED, problem(dir, "head.opus", whole.copyOf(20)))
            val notTags = cat(*OggFx.pages(listOf(OggFx.opusHead()), 1, 0, true, false, 0L).toTypedArray(),
                *OggFx.pages(listOf("OpusXXXX".toByteArray() + noise(4, 30)), 1, 1, false, false, 0L).toTypedArray(), *OggFx.sound(1, 2).toTypedArray())
            assertEquals(TagProblem.DAMAGED, problem(dir, "notags.opus", notTags))
            val noStart = whole.copyOf().also { it[5] = 0 }
            assertEquals(TagProblem.DAMAGED, problem(dir, "nostart.opus", noStart))
        }
    }

    @Test
    fun aListOfCommentsThatCannotBeRightIsRefusedWithoutRunningOutOfMemory() {
        inTempDir { dir ->
            val vendor = "v".toByteArray()
            val comments = cat("OpusTags".toByteArray(), Bld().le32(vendor.size.toLong()).bytes(vendor).le32(0x7FFFFFFFL).le32(3L).ascii("a=b").done())
            val bad = cat(*(OggFx.pages(listOf(OggFx.opusHead()), 1, 0, true, false, 0L) + OggFx.pages(listOf(comments), 1, 1, false, false, 0L) + OggFx.sound(1, 2)).toTypedArray())
            val f = dir.put("a.opus", bad)
            assertEquals(TagProblem.DAMAGED, problemOf { readTags(f) })
            assertEquals(TagProblem.DAMAGED, problemOf { edited(f, edit(TagField.TITLE to "x")) })
            assertFalse(File(dir, "edited-a.opus").exists())
        }
    }
}
