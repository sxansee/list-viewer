package app.fileviewer

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TagMp3Test {
    private val sound = Id3Fx.sound()

    private fun usual(major: Int, extra: List<ByteArray> = emptyList()): ByteArray =
        cat(Id3Fx.tag(major, Id3Fx.usualFrames(major) + extra), sound)

    private fun idsOf(f: File): List<String> = Id3Rd.parse(f.readBytes())!!.ids()

    /* ---------- Reading ---------- */

    @Test
    fun anId3v23TagIsRead() {
        inTempDir { dir ->
            val jpeg = fakeJpeg(64, 48, 200)
            val t = readTags(dir.put("a.mp3", usual(3, listOf(Id3Fx.picture(3, 3, jpeg)))))
            assertEquals(AudioFormat.MP3, t.format)
            assertFalse(t.fromOldTag)
            assertEquals("Песня о главном", t.text(TagField.TITLE))
            assertEquals("Иван Петров", t.text(TagField.ARTIST))
            assertEquals("Альбом", t.text(TagField.ALBUM))
            assertEquals("2019", t.text(TagField.YEAR))
            assertEquals("3", t.text(TagField.TRACK))
            assertEquals("12", t.text(TagField.TRACK_TOTAL))
            assertEquals("1", t.text(TagField.DISC))
            assertEquals("2", t.text(TagField.DISC_TOTAL))
            assertEquals("Rock", t.text(TagField.GENRE))
            assertEquals("Composer", t.text(TagField.COMPOSER))
            assertEquals("A comment", t.text(TagField.COMMENT))
            assertNull(t.fields[TagField.LYRICS])
            assertEquals("image/jpeg", t.cover!!.mime)
            assertArrayEquals(jpeg, t.cover!!.data)
        }
    }

    @Test
    fun anId3v24TagWithUtf8AndLyricsIsRead() {
        inTempDir { dir ->
            val lyrics = "Строка один\nСтрока два"
            val t = readTags(dir.put("a.mp3", usual(4, listOf(Id3Fx.comment(4, "USLT", lyrics)))))
            assertEquals("Песня о главном", t.text(TagField.TITLE))
            assertEquals("2019", t.text(TagField.YEAR))
            assertEquals(lyrics, t.text(TagField.LYRICS))
            assertNull(t.cover)
        }
    }

    @Test
    fun aGenreWrittenAsANumberIsShownByName() {
        inTempDir { dir ->
            val tag = Id3Fx.tag(3, listOf(Id3Fx.text(3, "TCON", "(17)"), Id3Fx.text(3, "TIT2", "x")))
            assertEquals("Rock", readTags(dir.put("a.mp3", cat(tag, sound))).text(TagField.GENRE))
        }
    }

    @Test
    fun aFileWithOnlyAnOldTagShowsIt() {
        inTempDir { dir ->
            val v1 = Id3Fx.v1("Old Title", "Old Artist", "Old Album", "1999", "Old comment", 7, 17)
            val t = readTags(dir.put("old.mp3", cat(sound, v1)))
            assertTrue(t.fromOldTag)
            assertEquals("Old Title", t.text(TagField.TITLE))
            assertEquals("Old Artist", t.text(TagField.ARTIST))
            assertEquals("Old Album", t.text(TagField.ALBUM))
            assertEquals("1999", t.text(TagField.YEAR))
            assertEquals("Old comment", t.text(TagField.COMMENT))
            assertEquals("7", t.text(TagField.TRACK))
            assertEquals("Rock", t.text(TagField.GENRE))
        }
    }

    @Test
    fun anId3v22TagIsReadAndComesOutAsAnId3v23Tag() {
        inTempDir { dir ->
            fun f22(id: String, text: String): ByteArray {
                val body = Bld().u8(0).ascii(text).done()
                return Bld().ascii(id).be24(body.size).bytes(body).done()
            }
            val frames = cat(f22("TT2", "Title"), f22("TP1", "Artist"), f22("TAL", "Album"), f22("TYE", "2001"), f22("TRK", "4/9"))
            val tag = Bld().ascii("ID3").u8(2).u8(0).u8(0).syncsafe(frames.size).bytes(frames).done()
            val f = dir.put("a.mp3", cat(tag, sound))
            val t = readTags(f)
            assertEquals("Title", t.text(TagField.TITLE))
            assertEquals("Artist", t.text(TagField.ARTIST))
            assertEquals("2001", t.text(TagField.YEAR))
            assertEquals("4", t.text(TagField.TRACK))
            assertEquals("9", t.text(TagField.TRACK_TOTAL))
            val out = edited(f, edit(TagField.GENRE to "Jazz"))
            assertEquals(3, Id3Rd.parse(out.readBytes())!!.major)
            val back = readTags(out)
            assertEquals("Title", back.text(TagField.TITLE))
            assertEquals("Jazz", back.text(TagField.GENRE))
            assertEquals("9", back.text(TagField.TRACK_TOTAL))
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    @Test
    fun aTagThatWasUnsynchronisedIsRead() {
        inTempDir { dir ->
            // Every byte 0xFF is followed by a zero (the byte order mark of UTF-16 text has one).
            val frames = cat(*Id3Fx.usualFrames(3).toTypedArray())
            val unsynced = Bld()
            for (x in frames) {
                unsynced.u8(x.toInt())
                if (x == 0xFF.toByte()) unsynced.u8(0)
            }
            assertTrue(unsynced.size > frames.size)
            val body = unsynced.done()
            val tag = Bld().ascii("ID3").u8(3).u8(0).u8(0x80).syncsafe(body.size).bytes(body).done()
            val t = readTags(dir.put("a.mp3", cat(tag, sound)))
            assertEquals("Песня о главном", t.text(TagField.TITLE))
            assertEquals("Иван Петров", t.text(TagField.ARTIST))
            assertEquals("12", t.text(TagField.TRACK_TOTAL))
        }
    }

    @Test
    fun aTagThatWasUnsynchronisedIsReadWithItsPictureIntact() {
        inTempDir { dir ->
            // A real picture has the pair 0xFF 0x00 in it: the zero that unsynchronisation adds behind every 0xFF must not spoil it.
            val jpeg = fakeJpeg(64, 48, 4000)
            val frames = cat(Id3Fx.text(3, "TIT2", "x"), Id3Fx.picture(3, 3, jpeg))
            val unsynced = Bld()
            for (x in frames) {
                unsynced.u8(x.toInt())
                if (x == 0xFF.toByte()) unsynced.u8(0)
            }
            val body = unsynced.done()
            assertTrue(body.size > frames.size + 20)
            val tag = Bld().ascii("ID3").u8(3).u8(0).u8(0x80).syncsafe(body.size).bytes(body).done()
            val t = readTags(dir.put("a.mp3", cat(tag, sound)))
            assertEquals("x", t.text(TagField.TITLE))
            assertArrayEquals(jpeg, t.cover!!.data)
        }
    }

    /* ---------- Writing ---------- */

    @Test
    fun aChangeOfTheTitleLeavesEveryOtherFrameAsItWas() {
        inTempDir { dir ->
            val original = usual(3, listOf(Id3Fx.frame(3, "ZZZZ", noise(9, 33)), Id3Fx.picture(3, 3, fakeJpeg())))
            val out = edited(dir.put("a.mp3", original), edit(TagField.TITLE to "Новое название"))
            val before = Id3Rd.parse(original)!!
            val after = Id3Rd.parse(out.readBytes())!!
            assertEquals(before.ids(), after.ids())
            for (i in before.frames.indices) {
                if (before.frames[i].id == "TIT2") assertEquals("Новое название", Id3Rd.textOf(after.frames[i]))
                else assertArrayEquals(before.frames[i].id, before.frames[i].bytes, after.frames[i].bytes)
            }
        }
    }

    @Test
    fun theSoundIsNotTouched() {
        inTempDir { dir ->
            val f = dir.put("a.mp3", usual(3))
            val out = edited(f, edit(TagField.ARTIST to "X", TagField.YEAR to "2020", cover = CoverChange.Replace(coverOf(fakePng()))))
            val bytes = out.readBytes()
            assertArrayEquals(sound, tailOf(bytes, Id3Rd.parse(bytes)!!.end))
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    @Test
    fun theDigestIgnoresTheTagAndSeesTheSound() {
        inTempDir { dir ->
            val a = dir.put("a.mp3", cat(Id3Fx.tag(3, listOf(Id3Fx.text(3, "TIT2", "one"))), sound))
            val b = dir.put("b.mp3", cat(Id3Fx.tag(4, listOf(Id3Fx.text(4, "TIT2", "another"), Id3Fx.text(4, "TPE1", "x"))), sound))
            val c = dir.put("c.mp3", sound)
            val flipped = sound.copyOf()
            flipped[1000] = (flipped[1000].toInt() xor 1).toByte()
            val d = dir.put("d.mp3", cat(Id3Fx.tag(3, listOf(Id3Fx.text(3, "TIT2", "one"))), flipped))
            assertEquals(audioDigest(a), audioDigest(b))
            assertEquals(audioDigest(a), audioDigest(c))
            assertTrue(audioDigest(a) != audioDigest(d))
        }
    }

    @Test
    fun anEmptyEditChangesNothing() {
        inTempDir { dir ->
            val f = dir.put("a.mp3", usual(3, listOf(Id3Fx.picture(3, 3, fakeJpeg()))))
            assertArrayEquals(f.readBytes(), edited(f, TagEdit(emptyMap())).readBytes())
            val v4 = dir.put("b.mp3", usual(4))
            assertArrayEquals(v4.readBytes(), edited(v4, TagEdit(emptyMap())).readBytes())
        }
    }

    @Test
    fun theSameEditTwiceGivesTheSameFile() {
        inTempDir { dir ->
            val e = edit(TagField.TITLE to "Другое", TagField.TRACK to "5", TagField.COMMENT to "x\ny", cover = CoverChange.Replace(coverOf(fakePng())))
            val once = edited(dir.put("a.mp3", usual(3)), e)
            val twice = edited(once, e)
            assertArrayEquals(once.readBytes(), twice.readBytes())
        }
    }

    @Test
    fun anEmptyTextTakesTheFieldAway() {
        inTempDir { dir ->
            val out = edited(dir.put("a.mp3", usual(3)), edit(TagField.ALBUM to "", TagField.COMMENT to ""))
            val t = readTags(out)
            assertNull(t.fields[TagField.ALBUM])
            assertNull(t.fields[TagField.COMMENT])
            assertEquals("Песня о главном", t.text(TagField.TITLE))
            assertFalse("TALB" in idsOf(out) || "COMM" in idsOf(out))
        }
    }

    @Test
    fun theTotalIsKeptWhenOnlyTheTrackChangesAndTheOtherWayRound() {
        inTempDir { dir ->
            val f = dir.put("a.mp3", usual(3))
            val a = readTags(edited(f, edit(TagField.TRACK to "5")))
            assertEquals("5", a.text(TagField.TRACK))
            assertEquals("12", a.text(TagField.TRACK_TOTAL))
            val b = readTags(edited(f, edit(TagField.TRACK_TOTAL to "20", TagField.DISC to "2")))
            assertEquals("3", b.text(TagField.TRACK))
            assertEquals("20", b.text(TagField.TRACK_TOTAL))
            assertEquals("2", b.text(TagField.DISC))
            assertEquals("2", b.text(TagField.DISC_TOTAL))
        }
    }

    @Test
    fun aTotalWithoutATrackNumberIsNotKept() {
        inTempDir { dir ->
            val t = readTags(edited(dir.put("a.mp3", usual(3)), edit(TagField.TRACK to "")))
            assertNull(t.fields[TagField.TRACK])
            assertNull(t.fields[TagField.TRACK_TOTAL])
            assertEquals("1", t.text(TagField.DISC))
        }
    }

    @Test
    fun theYearGoesIntoTheFramesOfTheVersionOfTheTag() {
        inTempDir { dir ->
            val v3 = edited(dir.put("a.mp3", usual(3, listOf(Id3Fx.text(3, "TDAT", "0305")))), edit(TagField.YEAR to "2020"))
            assertTrue("TYER" in idsOf(v3) && "TDRC" !in idsOf(v3) && "TDAT" !in idsOf(v3))
            assertEquals("2020", readTags(v3).text(TagField.YEAR))
            val v4 = edited(dir.put("b.mp3", usual(4)), edit(TagField.YEAR to "2021"))
            assertTrue("TDRC" in idsOf(v4) && "TYER" !in idsOf(v4))
            assertEquals("2021", readTags(v4).text(TagField.YEAR))
            val dated = edited(dir.put("c.mp3", usual(3)), edit(TagField.YEAR to "2019-05-03"))
            val tag = Id3Rd.parse(dated.readBytes())!!
            assertEquals("2019", Id3Rd.textOf(tag.first("TYER")!!))
            assertEquals("0305", Id3Rd.textOf(tag.first("TDAT")!!))
        }
    }

    @Test
    fun aFileWithoutATagGetsOne() {
        inTempDir { dir ->
            val f = dir.put("plain.mp3", sound)
            val out = edited(f, edit(TagField.TITLE to "Первый", TagField.ARTIST to "Артист"))
            val bytes = out.readBytes()
            val tag = Id3Rd.parse(bytes)!!
            assertEquals(3, tag.major)
            assertEquals(listOf("TIT2", "TPE1"), tag.ids())
            assertArrayEquals(sound, tailOf(bytes, tag.end))
            assertEquals("Первый", readTags(out).text(TagField.TITLE))
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    @Test
    fun anEmptyEditOfAFileWithoutATagDoesNotMakeOne() {
        inTempDir { dir ->
            val f = dir.put("plain.mp3", sound)
            assertArrayEquals(sound, edited(f, TagEdit(emptyMap())).readBytes())
            assertArrayEquals(sound, edited(f, edit(TagField.TITLE to "")).readBytes())
        }
    }

    @Test
    fun plainTextIsWrittenAsLatin1AndTheOthersInAnEncodingOfTheVersion() {
        inTempDir { dir ->
            fun encodingOf(major: Int, title: String): Int {
                val out = edited(dir.put("v$major.mp3", usual(major)), edit(TagField.TITLE to title))
                return Id3Rd.parse(out.readBytes())!!.first("TIT2")!!.body[0].toInt()
            }
            assertEquals(0, encodingOf(3, "Plain title"))
            assertEquals(0, encodingOf(4, "Plain title"))
            assertEquals(1, encodingOf(3, "Название"))
            assertEquals(3, encodingOf(4, "Название"))
        }
    }

    @Test
    fun aCommentKeepsItsLanguageAndTheTechnicalNotesStay() {
        inTempDir { dir ->
            val frames = listOf(
                Id3Fx.comment(3, "COMM", "technical", language = "eng", description = "iTunNORM"),
                Id3Fx.comment(3, "COMM", "old text", language = "rus"),
                Id3Fx.text(3, "TIT2", "x")
            )
            val f = dir.put("a.mp3", cat(Id3Fx.tag(3, frames), sound))
            assertEquals("old text", readTags(f).text(TagField.COMMENT))
            val out = edited(f, edit(TagField.COMMENT to "новый текст"))
            val tag = Id3Rd.parse(out.readBytes())!!
            assertArrayEquals(frames[0], tag.all("COMM")[0].bytes)
            val shown = tag.all("COMM")[1]
            assertEquals("rus", Rd.ascii(shown.body, 1, 3))
            assertEquals("новый текст", readTags(out).text(TagField.COMMENT))
            val gone = edited(f, edit(TagField.COMMENT to ""))
            assertEquals(1, Id3Rd.parse(gone.readBytes())!!.all("COMM").size)
            assertNull(readTags(gone).fields[TagField.COMMENT])
        }
    }

    /* ---------- The cover ---------- */

    @Test
    fun theCoverIsReplacedRemovedAndKept() {
        inTempDir { dir ->
            val jpeg = fakeJpeg(64, 48, 300)
            val png = fakePng(40, 40, 200)
            val f = dir.put("a.mp3", usual(3, listOf(Id3Fx.picture(3, 3, jpeg))))
            val kept = readTags(edited(f, edit(TagField.TITLE to "x"))).cover!!
            assertArrayEquals(jpeg, kept.data)
            val replaced = edited(f, edit(cover = CoverChange.Replace(coverOf(png))))
            val cover = readTags(replaced).cover!!
            assertEquals("image/png", cover.mime)
            assertArrayEquals(png, cover.data)
            assertEquals(1, Id3Rd.parse(replaced.readBytes())!!.all("APIC").size)
            val removed = edited(f, edit(cover = CoverChange.Remove))
            assertNull(readTags(removed).cover)
            assertTrue("APIC" !in idsOf(removed))
            assertEquals("Песня о главном", readTags(removed).text(TagField.TITLE))
        }
    }

    @Test
    fun aCoverIsAddedToAFileThatHasNone() {
        inTempDir { dir ->
            val png = fakePng()
            val out = edited(dir.put("a.mp3", usual(4)), edit(cover = CoverChange.Replace(coverOf(png))))
            assertArrayEquals(png, readTags(out).cover!!.data)
            val picture = Id3Rd.parse(out.readBytes())!!.first("APIC")!!
            assertEquals(3, picture.body[1 + "image/png".length + 1].toInt())
        }
    }

    @Test
    fun aBackCoverStaysWhenTheFrontCoverChanges() {
        inTempDir { dir ->
            val back = Id3Fx.picture(3, 4, fakeJpeg(30, 30, 80, seed = 5))
            val front = Id3Fx.picture(3, 3, fakeJpeg(64, 48, 100, seed = 6))
            val f = dir.put("a.mp3", usual(3, listOf(back, front)))
            val png = fakePng()
            val out = edited(f, edit(cover = CoverChange.Replace(coverOf(png))))
            val pictures = Id3Rd.parse(out.readBytes())!!.all("APIC")
            assertEquals(2, pictures.size)
            assertArrayEquals(back, pictures.first { it.bytes.contentEquals(back) }.bytes)
            assertArrayEquals(png, readTags(out).cover!!.data)
        }
    }

    @Test
    fun severalFrontCoversAreAllReplacedOrRemovedAndTheBackCoverStays() {
        inTempDir { dir ->
            val back = Id3Fx.picture(3, 4, fakeJpeg(30, 30, 80, seed = 5))
            val pictures = listOf(
                Id3Fx.picture(3, 3, fakeJpeg(64, 48, 100, seed = 6)), Id3Fx.picture(3, 3, fakeJpeg(64, 48, 100, seed = 7)),
                Id3Fx.picture(3, 0, fakeJpeg(64, 48, 100, seed = 8)), back
            )
            val f = dir.put("a.mp3", usual(3, pictures))
            val removed = edited(f, edit(cover = CoverChange.Remove))
            val left = Id3Rd.parse(removed.readBytes())!!.all("APIC")
            assertEquals(1, left.size)
            assertArrayEquals(back, left[0].bytes)
            val png = fakePng()
            val replaced = Id3Rd.parse(edited(f, edit(cover = CoverChange.Replace(coverOf(png)))).readBytes())!!.all("APIC")
            assertEquals(2, replaced.size)
            assertEquals(1, replaced.count { it.body[1 + "image/png".length + 1].toInt() == 3 })
            assertTrue(replaced.any { it.bytes.contentEquals(back) })
        }
    }

    /* ---------- The old tag ---------- */

    @Test
    fun theOldTagAtTheEndIsNeverChanged() {
        inTempDir { dir ->
            val v1 = Id3Fx.v1("Old Title", "Old Artist", "Old Album", "1999", "c", 1, 17)
            val f = dir.put("a.mp3", cat(usual(3), v1))
            val out = edited(f, edit(TagField.TITLE to "New", TagField.ARTIST to "Other"))
            val bytes = out.readBytes()
            assertArrayEquals(v1, tailOf(bytes, bytes.size - 128))
            assertEquals("New", readTags(out).text(TagField.TITLE))
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    @Test
    fun whatAnOldTagSaysBecomesPartOfTheNewTagWhenAFieldChanges() {
        inTempDir { dir ->
            val v1 = Id3Fx.v1("Old Title", "Old Artist", "Old Album", "1999", "Old comment", 7, 17)
            val f = dir.put("old.mp3", cat(sound, v1))
            val out = edited(f, edit(TagField.ARTIST to "New Artist"))
            val t = readTags(out)
            assertFalse(t.fromOldTag)
            assertEquals("Old Title", t.text(TagField.TITLE))
            assertEquals("New Artist", t.text(TagField.ARTIST))
            assertEquals("Old Album", t.text(TagField.ALBUM))
            assertEquals("1999", t.text(TagField.YEAR))
            assertEquals("7", t.text(TagField.TRACK))
            assertEquals("Rock", t.text(TagField.GENRE))
            assertEquals(audioDigest(f), audioDigest(out))
        }
    }

    @Test
    fun aTagWithoutAnyFieldFallsBackToTheOldTag() {
        inTempDir { dir ->
            val v1 = Id3Fx.v1("Old Title", "Old Artist", "", "", "", 0, 255)
            val f = dir.put("a.mp3", cat(Id3Fx.tag(3, listOf(Id3Fx.text(3, "TSSE", "encoder"))), sound, v1))
            val t = readTags(f)
            assertTrue(t.fromOldTag)
            assertEquals("Old Title", t.text(TagField.TITLE))
            assertNotNull(t.fields[TagField.ARTIST])
        }
    }
}
