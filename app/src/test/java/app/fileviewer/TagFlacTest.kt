package app.fileviewer

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagFlacTest {
    private val jpeg = fakeJpeg(64, 48, 300)

    private fun usual(): ByteArray = FlacFx.file(FlacFx.usualBlocks())

    private fun linesOf(file: ByteArray): List<String> = FlacRd.comments(FlacRd.parse(file).all(FlacFx.COMMENT).first().data).second

    private fun assertFlagOnTheLastBlockOnly(f: RawFlac) {
        for ((i, b) in f.blocks.withIndex()) assertEquals("block $i", i == f.blocks.size - 1, b.last)
    }

    /* ---------- Reading ---------- */

    @Test
    fun aFlacFileIsRead() {
        inTempDir { dir ->
            val t = readTags(dir.put("a.flac", usual()))
            assertEquals(AudioFormat.FLAC, t.format)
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
    fun theNamesOfTheLinesCanBeWrittenInAnyCaseAndInTheOtherSpellings() {
        inTempDir { dir ->
            val lines = listOf("Title=T", "album artist=AA", "year=1999", "TOTALTRACKS=9", "TRACKNUMBER=2", "UNSYNCEDLYRICS=la la", "description=d")
            val file = FlacFx.file(listOf(Pair(FlacFx.STREAMINFO, FlacFx.streamInfo()), Pair(FlacFx.COMMENT, FlacFx.comments(lines))))
            val t = readTags(dir.put("a.flac", file))
            assertEquals("T", t.text(TagField.TITLE))
            assertEquals("AA", t.text(TagField.ALBUM_ARTIST))
            assertEquals("1999", t.text(TagField.YEAR))
            assertEquals("2", t.text(TagField.TRACK))
            assertEquals("9", t.text(TagField.TRACK_TOTAL))
            assertEquals("la la", t.text(TagField.LYRICS))
            assertEquals("d", t.text(TagField.COMMENT))
        }
    }

    @Test
    fun severalValuesOfOneFieldAreShownTogether() {
        inTempDir { dir ->
            val file = FlacFx.file(listOf(Pair(FlacFx.STREAMINFO, FlacFx.streamInfo()), Pair(FlacFx.COMMENT, FlacFx.comments(listOf("ARTIST=A", "ARTIST=B", "TITLE=T")))))
            val f = dir.put("a.flac", file)
            assertEquals("A; B", readTags(f).text(TagField.ARTIST))
            val kept = edited(f, edit(TagField.TITLE to "New"))
            assertEquals(listOf("ARTIST=A", "ARTIST=B", "TITLE=New"), linesOf(kept.readBytes()))
            val replaced = edited(f, edit(TagField.ARTIST to "C"))
            assertEquals(listOf("ARTIST=C", "TITLE=T"), linesOf(replaced.readBytes()))
        }
    }

    /* ---------- Writing: what stays ---------- */

    @Test
    fun aChangeOfTheTitleChangesOneLineAndNothingElse() {
        inTempDir { dir ->
            val original = usual()
            val out = edited(dir.put("a.flac", original), edit(TagField.TITLE to "Новое название"))
            val before = FlacRd.parse(original)
            val after = FlacRd.parse(out.readBytes())
            assertEquals(before.blocks.map { it.type }, after.blocks.map { it.type })
            for ((i, b) in before.blocks.withIndex()) {
                if (b.type != FlacFx.COMMENT) assertArrayEquals("block $i", b.data, after.blocks[i].data)
            }
            val oldLines = FlacRd.comments(before.all(FlacFx.COMMENT).first().data)
            val newLines = FlacRd.comments(after.all(FlacFx.COMMENT).first().data)
            assertEquals(oldLines.first, newLines.first)
            assertEquals(oldLines.second.map { if (it.startsWith("TITLE=")) "TITLE=Новое название" else it }, newLines.second)
            assertFlagOnTheLastBlockOnly(after)
        }
    }

    @Test
    fun theSoundIsNotTouched() {
        inTempDir { dir ->
            val original = usual()
            val f = dir.put("a.flac", original)
            val out = edited(f, edit(TagField.ARTIST to "X", TagField.COMMENT to "большой ".repeat(500), cover = CoverChange.Replace(coverOf(fakePng(32, 32, 3000)))))
            val bytes = out.readBytes()
            assertArrayEquals(FlacFx.sound(), tailOf(bytes, FlacRd.parse(bytes).audioStart))
            assertEquals(audioDigest(f), audioDigest(out))
            assertFlagOnTheLastBlockOnly(FlacRd.parse(bytes))
        }
    }

    @Test
    fun theDigestSeesTheSoundAndTheStreamInfoButNotTheTags() {
        inTempDir { dir ->
            val blocks = FlacFx.usualBlocks()
            val a = dir.put("a.flac", FlacFx.file(blocks))
            val otherTags = blocks.map { if (it.first == FlacFx.COMMENT) Pair(it.first, FlacFx.comments(listOf("TITLE=other"))) else it }
            val b = dir.put("b.flac", FlacFx.file(otherTags.filter { it.first != FlacFx.PICTURE }))
            assertEquals(audioDigest(a), audioDigest(b))
            val flippedSound = FlacFx.sound().also { it[100] = (it[100].toInt() xor 1).toByte() }
            assertTrue(audioDigest(a) != audioDigest(dir.put("c.flac", FlacFx.file(blocks, sound = flippedSound))))
            val flippedInfo = blocks.map { if (it.first == FlacFx.STREAMINFO) Pair(it.first, it.second.copyOf().also { d -> d[20] = (d[20].toInt() xor 1).toByte() }) else it }
            assertTrue(audioDigest(a) != audioDigest(dir.put("d.flac", FlacFx.file(flippedInfo))))
        }
    }

    @Test
    fun anEmptyEditAndAnEditThatSaysWhatIsThereChangeNothing() {
        inTempDir { dir ->
            val f = dir.put("a.flac", usual())
            assertArrayEquals(f.readBytes(), edited(f, TagEdit(emptyMap())).readBytes())
            assertArrayEquals(f.readBytes(), edited(f, edit(TagField.TITLE to "Песня о главном", TagField.TRACK to "3")).readBytes())
        }
    }

    @Test
    fun theSameEditTwiceGivesTheSameFile() {
        inTempDir { dir ->
            val e = edit(TagField.TITLE to "Другое", TagField.DISC to "2", TagField.LYRICS to "a\nb", cover = CoverChange.Replace(coverOf(fakePng())))
            val once = edited(dir.put("a.flac", usual()), e)
            assertArrayEquals(once.readBytes(), edited(once, e).readBytes())
        }
    }

    /* ---------- Writing: the comments ---------- */

    @Test
    fun aFileWithoutCommentsGetsTheBlockRightAfterTheStreamInfo() {
        inTempDir { dir ->
            val blocks = listOf(Pair(FlacFx.STREAMINFO, FlacFx.streamInfo()), Pair(FlacFx.PADDING, ByteArray(100)))
            val f = dir.put("a.flac", FlacFx.file(blocks))
            val out = edited(f, edit(TagField.TITLE to "Первый"))
            val parsed = FlacRd.parse(out.readBytes())
            assertEquals(listOf(FlacFx.STREAMINFO, FlacFx.COMMENT, FlacFx.PADDING), parsed.blocks.map { it.type })
            val c = FlacRd.comments(parsed.blocks[1].data)
            assertEquals("List", c.first)
            assertEquals(listOf("TITLE=Первый"), c.second)
            assertEquals("Первый", readTags(out).text(TagField.TITLE))
            assertFlagOnTheLastBlockOnly(parsed)
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    @Test
    fun anEmptyTextTakesTheLineAway() {
        inTempDir { dir ->
            val out = edited(dir.put("a.flac", usual()), edit(TagField.ARTIST to "", TagField.GENRE to ""))
            val lines = linesOf(out.readBytes())
            assertTrue(lines.none { it.startsWith("ARTIST=") || it.startsWith("GENRE=") })
            assertTrue("TITLE=Песня о главном" in lines && "ENCODER=libFLAC" in lines)
            assertNull(readTags(out).fields[TagField.ARTIST])
        }
    }

    @Test
    fun theTotalIsKeptSeparatelyOrInsideTheNumberAsTheFileHasIt() {
        inTempDir { dir ->
            val separate = edited(dir.put("a.flac", usual()), edit(TagField.TRACK to "5"))
            val lines = linesOf(separate.readBytes())
            assertTrue("TRACKNUMBER=5" in lines && "TRACKTOTAL=12" in lines)
            val inlineFile = FlacFx.file(listOf(Pair(FlacFx.STREAMINFO, FlacFx.streamInfo()), Pair(FlacFx.COMMENT, FlacFx.comments(listOf("TRACKNUMBER=3/12", "TITLE=T")))))
            val inline = edited(dir.put("b.flac", inlineFile), edit(TagField.TRACK to "5"))
            assertEquals(listOf("TRACKNUMBER=5/12", "TITLE=T"), linesOf(inline.readBytes()))
            val t = readTags(inline)
            assertEquals("5", t.text(TagField.TRACK))
            assertEquals("12", t.text(TagField.TRACK_TOTAL))
        }
    }

    @Test
    fun theOtherSpellingsOfAFieldAreReplacedByOneLine() {
        inTempDir { dir ->
            val file = FlacFx.file(listOf(Pair(FlacFx.STREAMINFO, FlacFx.streamInfo()), Pair(FlacFx.COMMENT, FlacFx.comments(listOf("TITLE=a", "date=2001", "YEAR=2002", "ARTIST=b")))))
            val out = edited(dir.put("a.flac", file), edit(TagField.YEAR to "2020"))
            assertEquals(listOf("TITLE=a", "DATE=2020", "ARTIST=b"), linesOf(out.readBytes()))
        }
    }

    @Test
    fun aLineThatIsNotUtf8IsKeptAsItWas() {
        inTempDir { dir ->
            val vendor = "v".toByteArray()
            val odd = byteArrayOf('N'.code.toByte(), '='.code.toByte(), 0xCF.toByte(), 0xE5.toByte())
            val title = "TITLE=x".toByteArray()
            val block = Bld().le32(vendor.size.toLong()).bytes(vendor).le32(2L).le32(odd.size.toLong()).bytes(odd).le32(title.size.toLong()).bytes(title).done()
            val file = FlacFx.file(listOf(Pair(FlacFx.STREAMINFO, FlacFx.streamInfo()), Pair(FlacFx.COMMENT, block)))
            val out = edited(dir.put("a.flac", file), edit(TagField.TITLE to "y"))
            val comment = FlacRd.parse(out.readBytes()).all(FlacFx.COMMENT).first().data
            assertTrue(comment.copyOfRange(comment.size - 7 - 4 - odd.size, comment.size - 7 - 4).contentEquals(odd))
        }
    }

    /* ---------- The cover ---------- */

    @Test
    fun theCoverIsReplacedInItsPlaceAndTheOtherPicturesStay() {
        inTempDir { dir ->
            val back = FlacFx.picture(4, fakeJpeg(30, 30, 80, seed = 5))
            val blocks = FlacFx.usualBlocks().toMutableList()
            blocks.add(blocks.indexOfFirst { it.first == FlacFx.PICTURE }, Pair(FlacFx.PICTURE, back))
            val f = dir.put("a.flac", FlacFx.file(blocks))
            val png = fakePng(32, 32, 100)
            val out = edited(f, edit(cover = CoverChange.Replace(coverOf(png))))
            val pictures = FlacRd.parse(out.readBytes()).all(FlacFx.PICTURE)
            assertEquals(2, pictures.size)
            assertArrayEquals(back, pictures[0].data)
            val front = FlacRd.picture(pictures[1].data)
            assertEquals(3, front.type)
            assertEquals("image/png", front.mime)
            assertArrayEquals(png, front.image)
            assertEquals(32L, Rd.be32(pictures[1].data, 8 + "image/png".length + 4 + 0) )
            assertArrayEquals(png, readTags(out).cover!!.data)
        }
    }

    @Test
    fun severalFrontCoversAreAllReplacedOrRemovedAndTheBackCoverStays() {
        inTempDir { dir ->
            val back = FlacFx.picture(4, fakeJpeg(30, 30, 80, seed = 5))
            val blocks = FlacFx.usualBlocks().filter { it.first != FlacFx.PICTURE }.toMutableList()
            val at = blocks.indexOfFirst { it.first == FlacFx.PADDING }
            blocks.addAll(at, listOf(
                Pair(FlacFx.PICTURE, FlacFx.picture(3, fakeJpeg(64, 48, 100, seed = 6))), Pair(FlacFx.PICTURE, FlacFx.picture(3, fakeJpeg(64, 48, 100, seed = 7))),
                Pair(FlacFx.PICTURE, FlacFx.picture(0, fakeJpeg(64, 48, 100, seed = 8))), Pair(FlacFx.PICTURE, back)
            ))
            val f = dir.put("a.flac", FlacFx.file(blocks))
            val removed = FlacRd.parse(edited(f, edit(cover = CoverChange.Remove)).readBytes()).all(FlacFx.PICTURE)
            assertEquals(1, removed.size)
            assertArrayEquals(back, removed[0].data)
            val replaced = FlacRd.parse(edited(f, edit(cover = CoverChange.Replace(coverOf(fakePng())))).readBytes()).all(FlacFx.PICTURE)
            assertEquals(2, replaced.size)
            assertEquals(1, replaced.count { FlacRd.picture(it.data).type == 3 })
            assertTrue(replaced.any { it.data.contentEquals(back) })
        }
    }

    @Test
    fun aFileThatSpellsAFieldItsOwnWayKeepsThatSpelling() {
        inTempDir { dir ->
            val own = listOf("YEAR=1999", "ALBUM ARTIST=A", "DESCRIPTION=d", "TOTALTRACKS=9", "TRACKNUMBER=2")
            val file = FlacFx.file(listOf(Pair(FlacFx.STREAMINFO, FlacFx.streamInfo()), Pair(FlacFx.COMMENT, FlacFx.comments(own))))
            val out = edited(dir.put("a.flac", file), edit(TagField.YEAR to "2000", TagField.ALBUM_ARTIST to "B", TagField.COMMENT to "e", TagField.TRACK_TOTAL to "10"))
            val lines = linesOf(out.readBytes())
            assertEquals(setOf("YEAR=2000", "ALBUM ARTIST=B", "DESCRIPTION=e", "TOTALTRACKS=10", "TRACKNUMBER=2"), lines.toSet())
            assertEquals(5, lines.size)
        }
    }

    @Test
    fun theCoverIsRemovedAndAddedAndKept() {
        inTempDir { dir ->
            val f = dir.put("a.flac", usual())
            assertArrayEquals(jpeg, readTags(edited(f, edit(TagField.TITLE to "x"))).cover!!.data)
            val removed = edited(f, edit(cover = CoverChange.Remove))
            assertNull(readTags(removed).cover)
            assertTrue(FlacRd.parse(removed.readBytes()).all(FlacFx.PICTURE).isEmpty())
            assertEquals("Песня о главном", readTags(removed).text(TagField.TITLE))
            val none = dir.put("b.flac", FlacFx.file(FlacFx.usualBlocks().filter { it.first != FlacFx.PICTURE }))
            val added = edited(none, edit(cover = CoverChange.Replace(coverOf(jpeg))))
            assertArrayEquals(jpeg, readTags(added).cover!!.data)
            val parsed = FlacRd.parse(added.readBytes())
            assertEquals(FlacFx.PADDING, parsed.blocks.last().type)
            assertEquals(FlacFx.PICTURE, parsed.blocks[parsed.blocks.size - 2].type)
        }
    }

    @Test
    fun aPictureThatIsNoImageIsNotShownAndNotLost() {
        inTempDir { dir ->
            // A picture block that says "JPEG" and holds twenty letters.
            val notAnImage = Bld().be32(3L).be32(10L).ascii("image/jpeg").be32(0L).be32(0L).be32(0L).be32(24L).be32(0L).be32(20L).bytes(ByteArray(20) { 0x41 }).done()
            val blocks = FlacFx.usualBlocks().map { if (it.first == FlacFx.PICTURE) Pair(it.first, notAnImage) else it }
            val f = dir.put("a.flac", FlacFx.file(blocks))
            assertNull(readTags(f).cover)
            val out = edited(f, edit(TagField.TITLE to "x"))
            assertArrayEquals(notAnImage, FlacRd.parse(out.readBytes()).all(FlacFx.PICTURE).first().data)
        }
    }

    @Test
    fun aPictureOverSixteenMegabytesIsRefusedAndNoFileIsLeftBehind() {
        inTempDir { dir ->
            val f = dir.put("a.flac", usual())
            val huge = fakeJpeg(64, 48, 17_000_000)
            assertEquals(TagProblem.TOO_BIG, problemOf { edited(f, edit(cover = CoverChange.Replace(coverOf(huge)))) })
            assertFalse(File(dir, "edited-a.flac").exists())
        }
    }

    /* ---------- An ID3 tag in front ---------- */

    @Test
    fun anId3TagInFrontIsShownWhenTheBlocksSayNothingAndIsKeptInStep() {
        inTempDir { dir ->
            val id3 = Id3Fx.tag(3, listOf(Id3Fx.text(3, "TIT2", "Заголовок"), Id3Fx.text(3, "TALB", "Диск")))
            val blocks = listOf(Pair(FlacFx.STREAMINFO, FlacFx.streamInfo()), Pair(FlacFx.PADDING, ByteArray(64)))
            val f = dir.put("a.flac", FlacFx.file(blocks, id3 = id3))
            assertEquals(AudioFormat.FLAC, detectFormat(f))
            val t = readTags(f)
            assertEquals("Заголовок", t.text(TagField.TITLE))
            assertEquals("Диск", t.text(TagField.ALBUM))
            val out = edited(f, edit(TagField.ARTIST to "Артист"))
            val bytes = out.readBytes()
            val tag = Id3Rd.parse(bytes)!!
            assertEquals(listOf("TIT2", "TALB", "TPE1"), tag.ids())
            val lines = linesOf(bytes)
            assertTrue("TITLE=Заголовок" in lines && "ALBUM=Диск" in lines && "ARTIST=Артист" in lines)
            val back = readTags(out)
            assertEquals("Артист", back.text(TagField.ARTIST))
            assertEquals("Заголовок", back.text(TagField.TITLE))
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    @Test
    fun theFooterFlagOfAnId3TagCountsInVersion24Only() {
        inTempDir { dir ->
            val blocks = listOf(Pair(FlacFx.STREAMINFO, FlacFx.streamInfo()), Pair(FlacFx.PADDING, ByteArray(64)))
            val frames = Id3Fx.text(4, "TIT2", "Заголовок")
            // Version 2.4 with a footer: the footer is ten bytes more in front of the marker.
            val withFooter = cat(Bld().ascii("ID3").u8(4).u8(0).u8(0x10).syncsafe(frames.size).bytes(frames).done(), Bld().ascii("3DI").u8(4).u8(0).u8(0x10).syncsafe(frames.size).done())
            val a = dir.put("a.flac", FlacFx.file(blocks, id3 = withFooter))
            assertEquals(AudioFormat.FLAC, detectFormat(a))
            assertEquals("Заголовок", readTags(a).text(TagField.TITLE))
            assertEquals(audioDigest(a), audioDigest(edited(a, edit(TagField.ARTIST to "Артист"))))
            // Version 2.3 has no footer: a flag with that value means nothing, and the marker follows the tag at once.
            val meaningless = Bld().ascii("ID3").u8(3).u8(0).u8(0x10).syncsafe(Id3Fx.text(3, "TIT2", "Заголовок").size).bytes(Id3Fx.text(3, "TIT2", "Заголовок")).done()
            val b = dir.put("b.flac", FlacFx.file(blocks, id3 = meaningless))
            assertEquals(AudioFormat.FLAC, detectFormat(b))
            assertEquals("Заголовок", readTags(b).text(TagField.TITLE))
            assertEquals(audioDigest(b), audioDigest(edited(b, edit(TagField.ARTIST to "Артист"))))
        }
    }

    @Test
    fun anEmptyEditKeepsTheTagInFrontAsItWas() {
        inTempDir { dir ->
            val id3 = Id3Fx.tag(3, listOf(Id3Fx.text(3, "TIT2", "Заголовок")), padding = 300)
            val f = dir.put("a.flac", FlacFx.file(FlacFx.usualBlocks(), id3 = id3))
            assertArrayEquals(f.readBytes(), edited(f, TagEdit(emptyMap())).readBytes())
        }
    }

    /* ---------- Files that are not changed ---------- */

    @Test
    fun metadataThatIsBrokenIsRefused() {
        inTempDir { dir ->
            fun problem(name: String, bytes: ByteArray): TagProblem? = problemOf { readTags(dir.put(name, bytes)) }
            val info = FlacFx.streamInfo()
            assertEquals(TagProblem.DAMAGED, problem("short.flac", FlacFx.file(listOf(Pair(FlacFx.STREAMINFO, info.copyOf(33))))))
            assertEquals(TagProblem.DAMAGED, problem("order.flac", FlacFx.file(listOf(Pair(FlacFx.PADDING, ByteArray(10)), Pair(FlacFx.STREAMINFO, info)))))
            assertEquals(TagProblem.DAMAGED, problem("kind.flac", FlacFx.file(listOf(Pair(FlacFx.STREAMINFO, info), Pair(127, ByteArray(10))))))
            val whole = usual()
            val start = FlacRd.parse(whole).audioStart
            assertEquals(TagProblem.DAMAGED, problem("cut.flac", whole.copyOf(start - 300)))
            val endless = Bld().ascii("fLaC").u8(FlacFx.STREAMINFO).be24(34).bytes(info).done()
            assertEquals(TagProblem.DAMAGED, problem("endless.flac", endless))
        }
    }

    @Test
    fun brokenCommentsAreRefusedAndNoFileIsLeftBehind() {
        inTempDir { dir ->
            // The block says that it holds a million lines.
            val bad = Bld().le32(1L).ascii("v").le32(1_000_000L).le32(3L).ascii("a=b").done()
            val f = dir.put("a.flac", FlacFx.file(listOf(Pair(FlacFx.STREAMINFO, FlacFx.streamInfo()), Pair(FlacFx.COMMENT, bad))))
            assertEquals(TagProblem.DAMAGED, problemOf { readTags(f) })
            assertEquals(TagProblem.DAMAGED, problemOf { edited(f, edit(TagField.TITLE to "x")) })
            assertFalse(File(dir, "edited-a.flac").exists())
        }
    }
}
