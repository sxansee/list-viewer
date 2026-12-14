package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The length of an MP3 file as the player shows it, what is kept about it, and the album that is only the name of a folder. */
class SongLengthTest {
    // MPEG 1, Layer III, 128 kbit/s, 44.1 kHz, stereo: a frame is 417 bytes.
    private val mpeg1 = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)

    // MPEG 2, Layer III, 22.05 kHz, stereo: 576 samples to a frame.
    private val mpeg2 = byteArrayOf(0xFF.toByte(), 0xF3.toByte(), 0x90.toByte(), 0x00)

    private val frame = 417

    private fun putInt(b: ByteArray, at: Int, v: Long) {
        for (i in 0..3) b[at + i] = (v shr (24 - 8 * i)).toByte()
    }

    private fun join(vararg parts: ByteArray): ByteArray {
        var out = ByteArray(0)
        for (p in parts) out += p
        return out
    }

    private fun sound(head: ByteArray = mpeg1, size: Int = frame): ByteArray {
        val f = ByteArray(size) { 0x55 }
        head.copyInto(f)
        return f
    }

    private fun info(frames: Long, bytes: Long, head: ByteArray = mpeg1, place: Int = 36, size: Int = frame): ByteArray {
        val f = ByteArray(size)
        head.copyInto(f)
        "Info".toByteArray(Charsets.US_ASCII).copyInto(f, place)
        putInt(f, place + 4, 0xF)
        putInt(f, place + 8, frames)
        putInt(f, place + 12, bytes)
        return f
    }

    private fun tag(body: Int): ByteArray {
        val h = ByteArray(10)
        "ID3".toByteArray(Charsets.US_ASCII).copyInto(h)
        h[3] = 4
        for (i in 0..3) h[6 + i] = ((body shr (21 - 7 * i)) and 0x7F).toByte()
        return join(h, ByteArray(body))
    }

    private fun reader(data: ByteArray) = StreamReader { at, n ->
        if (at >= data.size) ByteArray(0) else data.copyOfRange(at.toInt(), minOf(data.size.toLong(), at + n).toInt())
    }

    private fun lengthOf(data: ByteArray): Long? = repairedLengthMs(reader(data), data.size.toLong())

    /** A file with [real] frames of sound after its Info frame, whose Info frame still promises [promised] frames. */
    private fun cutFile(real: Int, promised: Long, head: ByteArray = mpeg1, tagBody: Int = 3000): ByteArray =
        join(tag(tagBody), info(promised, (promised + 1L) * frame, head), *Array(real) { sound(head) })

    // ---- the numbers of a frame header

    @Test
    fun theSampleRateComesFromTheVersionAndTheRateBits() {
        assertEquals(44100, sampleRateOf(0xFB, 0x90))
        assertEquals(48000, sampleRateOf(0xFB, 0x94))
        assertEquals(32000, sampleRateOf(0xFB, 0x98))
        assertEquals(22050, sampleRateOf(0xF3, 0x90))
        assertEquals(24000, sampleRateOf(0xF3, 0x94))
        assertEquals(16000, sampleRateOf(0xF3, 0x98))
        // MPEG 2.5 has the version bits 00.
        assertEquals(11025, sampleRateOf(0xE3, 0x90))
        assertEquals(12000, sampleRateOf(0xE3, 0x94))
        assertEquals(8000, sampleRateOf(0xE3, 0x98))
        // The rate bits 11 and the version bits 01 are nothing.
        assertEquals(0, sampleRateOf(0xFB, 0x9C))
        assertEquals(0, sampleRateOf(0xEB, 0x90))
    }

    @Test
    fun aFrameHoldsTheSamplesOfItsVersion() {
        assertEquals(1152, samplesPerFrameOf(0xFB))
        assertEquals(576, samplesPerFrameOf(0xF3))
        assertEquals(576, samplesPerFrameOf(0xE3))
    }

    // ---- the length of a file that was cut

    @Test
    fun aCutFileIsAsLongAsTheSoundThatIsThere() {
        // 5359 frames of 1152 samples at 44.1 kHz are 2 minutes and 20 seconds; the header still says 6000 frames (2:37).
        val data = cutFile(real = 5359, promised = 6000)
        val ms = lengthOf(data)!!
        assertEquals(5359L * 1152 * 1000 / 44100, ms)
        assertTrue(ms in 139_000L..140_000L)
    }

    @Test
    fun aFileWhoseHeaderIsRightNeedsNoNewLength() {
        val real = 300
        val data = join(tag(100), info(real + 1L, (real + 1L) * frame), *Array(real) { sound() })
        assertNull(lengthOf(data))
    }

    @Test
    fun aFileWithoutAnInfoFrameNeedsNoNewLength() {
        assertNull(lengthOf(join(tag(100), *Array(50) { sound() })))
        assertNull(lengthOf(ByteArray(0)))
        assertNull(lengthOf(ByteArray(2000) { 7 }))
    }

    @Test
    fun theHalfRateVersionCountsItsShorterFrames() {
        // The Info frame of this version keeps its marker 21 bytes in; the frame holds 576 samples at 22.05 kHz.
        val promised = 5000L
        val real = 2000
        val data = join(tag(10), info(promised, (promised + 1L) * frame, mpeg2, place = 21), *Array(real) { sound(mpeg2) })
        assertEquals(real.toLong() * 576 * 1000 / 22050, lengthOf(data))
    }

    @Test
    fun theFirstFrameThatPromisesTooMuchDecides() {
        // The first frame is right (and needs nothing), a stray second one describes a longer stream: the length is what is really there.
        val real = 800
        val first = info(real + 1L, (real + 1L) * frame)
        val second = info(real + 300L, (real + 301L) * frame)
        val data = join(tag(20), first, second, *Array(real) { sound() })
        val ms = lengthOf(data)!!
        val expected = real * 1152L * 1000 / 44100
        // The stray frame is a frame of the stream too, so the count is within a frame of the sound.
        assertTrue("$ms vs $expected", kotlin.math.abs(ms - expected) <= 30)
    }

    @Test
    fun aFrameWithoutFrameCountsGivesNothing() {
        val f = info(6000, 6001L * frame)
        putInt(f, 40, 0) // no flags: neither number is there
        assertNull(lengthOf(join(tag(10), f, *Array(100) { sound() })))
    }

    // ---- what is kept about the files

    @Test
    fun aFileLookedAtIsKnownAndAnswersWithItsLength() {
        val fixes = LengthFixes(MapStore())
        val s = song("cut", durationMs = 160_000L)
        assertFalse(fixes.known(s))
        assertNull(fixes.lengthOf(s))
        assertTrue(fixes.record(s, 140_000L))
        assertTrue(fixes.known(s))
        assertEquals(140_000L, fixes.lengthOf(s))
        // Saying the same again changes nothing for the song.
        assertFalse(fixes.record(s, 140_000L))
    }

    @Test
    fun aFileWhoseLengthIsRightIsKnownAndHasNoNewLength() {
        val fixes = LengthFixes(MapStore())
        val s = song("fine")
        assertFalse(fixes.record(s, 0L))
        assertTrue(fixes.known(s))
        assertNull(fixes.lengthOf(s))
    }

    @Test
    fun aFileThatHasChangedIsLookedAtAgain() {
        val fixes = LengthFixes(MapStore())
        val s = song("cut", durationMs = 160_000L)
        fixes.record(s, 140_000L)
        // The same place, another size: the file was written again.
        val changed = Song(
            s.id, s.uri, s.title, s.artist, s.album, s.albumArtist, s.albumId, s.durationMs, s.track, s.disc, s.year,
            s.size + 1, s.added, s.volume, s.folder, s.fileName, s.mime
        )
        assertEquals(s.key, changed.key)
        assertFalse(fixes.known(changed))
        assertNull(fixes.lengthOf(changed))
    }

    @Test
    fun theLengthsAreAppliedToTheSongsThatHaveOne() {
        val fixes = LengthFixes(MapStore())
        val cut = song("cut", durationMs = 160_000L)
        val fine = song("fine", durationMs = 200_000L)
        fixes.record(cut, 140_000L)
        fixes.record(fine, 0L)
        val out = fixes.apply(listOf(cut, fine))
        assertEquals(listOf(140_000L, 200_000L), out.map { it.durationMs })
        assertEquals(listOf("cut", "fine"), out.map { it.title })
        // The song itself is the same in everything else.
        assertEquals(cut.key, out[0].key)
        assertEquals(cut.uri, out[0].uri)
        assertEquals(cut.size, out[0].size)
        assertSame(fine, out[1])
    }

    @Test
    fun theSameListComesBackWhenNothingHasToChange() {
        val fixes = LengthFixes(MapStore())
        val list = listOf(song("a"), song("b"))
        assertSame(list, fixes.apply(list))
        fixes.record(list[0], 0L)
        assertSame(list, fixes.apply(list))
        // A length that is the one the song has changes nothing either.
        fixes.record(list[1], list[1].durationMs)
        assertSame(list, fixes.apply(list))
    }

    @Test
    fun whatWasFoundSurvivesARestart() {
        val store = MapStore()
        val a = song("a", durationMs = 160_000L)
        val b = song("b")
        LengthFixes(store).also {
            it.record(a, 140_000L)
            it.record(b, 0L)
            it.save()
        }
        val again = LengthFixes(store)
        assertEquals(140_000L, again.lengthOf(a))
        assertTrue(again.known(b))
        assertNull(again.lengthOf(b))
        assertTrue(again.apply(listOf(a)).single().durationMs == 140_000L)
    }

    @Test
    fun nothingIsWrittenUntilThereIsSomethingToWrite() {
        val store = MapStore()
        val fixes = LengthFixes(store)
        fixes.save()
        assertTrue(store.map.isEmpty())
        fixes.record(song("a"), 0L)
        fixes.save()
        assertEquals(1, store.map[LengthFixes.KEY]!!.lines().size)
        // Saved once: a second save with nothing new does not write again.
        store.map.clear()
        fixes.save()
        assertTrue(store.map.isEmpty())
    }

    @Test
    fun brokenLinesInTheStoreAreLeftOut() {
        val store = MapStore()
        val a = song("a", durationMs = 160_000L)
        LengthFixes(store).also {
            it.record(a, 140_000L)
            it.save()
        }
        store.map[LengthFixes.KEY] = "garbage\n1\t2\n\nzz\t5\t6\n" + store.map[LengthFixes.KEY] + "\nff\t-5\t10\nff\t5\t-10\n"
        assertEquals(140_000L, LengthFixes(store).lengthOf(a))
    }

    @Test
    fun filesThatAreGoneAreForgotten() {
        val store = MapStore()
        val a = song("a")
        val b = song("b")
        val fixes = LengthFixes(store)
        fixes.record(a, 0L)
        fixes.record(b, 0L)
        fixes.retain(listOf(a))
        assertTrue(fixes.known(a))
        assertFalse(fixes.known(b))
        // With no songs at all (a scan that failed) everything is kept.
        fixes.retain(emptyList())
        assertTrue(fixes.known(a))
        fixes.save()
        assertFalse(LengthFixes(store).known(b))
    }

    @Test
    fun theHashOfATextIsTheSameEveryTimeAndTellsTextsApart() {
        assertEquals(textHash("external_primary/Music/a.mp3"), textHash("external_primary/Music/a.mp3"))
        assertTrue(textHash("a") != textHash("b"))
        assertTrue(textHash("ab") != textHash("ba"))
        // The start value of the method: the hash of nothing.
        assertEquals(-3750763034362895579L, textHash(""))
    }

    // ---- a song with another length

    @Test
    fun aSongWithAnotherLengthIsTheSameSongOtherwise() {
        val s = song("x", artist = "A", album = "B", albumId = 7, track = 3, year = 1999, albumArtist = "C")
        val t = s.withDuration(1234L)
        assertEquals(1234L, t.durationMs)
        assertNotSame(s, t)
        assertEquals(s.key, t.key)
        assertEquals(s.albumKey, t.albumKey)
        assertEquals(listOf(s.title, s.artist, s.album, s.albumArtist), listOf(t.title, t.artist, t.album, t.albumArtist))
        assertEquals(listOf(s.track, s.disc, s.year, s.albumId, s.size, s.added), listOf(t.track, t.disc, t.year, t.albumId, t.size, t.added))
        assertFalse(s.sameAs(t))
        assertTrue(s.sameAs(s.withDuration(s.durationMs)))
    }

    @Test
    fun listsAreTheSameOnlyWhenEverySongIs() {
        val a = song("a")
        val b = song("b")
        assertTrue(sameSongs(listOf(a, b), listOf(a, b)))
        assertTrue(sameSongs(emptyList(), emptyList()))
        assertTrue(sameSongs(listOf(a), listOf(a.withDuration(a.durationMs))))
        assertFalse(sameSongs(listOf(a, b), listOf(b, a)))
        assertFalse(sameSongs(listOf(a), listOf(a, b)))
        assertFalse(sameSongs(listOf(a), listOf(a.withDuration(a.durationMs + 1))))
    }

    @Test
    fun aLibraryBuiltAgainFromTheSameSongsHoldsTheSameSongs() {
        val songs = listOf(song("b", artist = "X", album = "Y"), song("a"), song("c", artist = "Z"))
        val one = buildLibrary(songs)
        val two = buildLibrary(songs.map { it.withDuration(it.durationMs) })
        assertTrue(sameSongs(one.songs, two.songs))
        val three = buildLibrary(songs.drop(1))
        assertFalse(sameSongs(one.songs, three.songs))
    }

    // ---- an album that is only the name of a folder

    @Test
    fun anAlbumNamedLikeItsFolderWithoutANumberIsNoAlbum() {
        assertTrue(isFolderAlbum("Download", "Download/", 0))
        assertTrue(isFolderAlbum("Telegram Audio", "Telegram/Telegram Audio/", 0))
        assertTrue(isFolderAlbum("Music", "Music/", 0))
        // Capitals and accents do not matter.
        assertTrue(isFolderAlbum("MUSIC", "music/", 0))
        assertTrue(isFolderAlbum("Café", "Cafe/", 0))
        // Only the folder the file sits in counts, not the ones above it.
        assertFalse(isFolderAlbum("Music", "Music/Rock/", 0))
        assertTrue(isFolderAlbum("Rock", "Music/Rock/", 0))
    }

    @Test
    fun anAlbumWithANumberOnItsTracksIsKeptEvenInAFolderOfTheSameName() {
        assertFalse(isFolderAlbum("Abbey Road", "Beatles/Abbey Road/", 3))
        assertFalse(isFolderAlbum("Download", "Download/", 1))
    }

    @Test
    fun anAlbumThatIsNotTheFolderIsKept() {
        assertFalse(isFolderAlbum("Abbey Road", "Music/", 0))
        assertFalse(isFolderAlbum("Abbey Road", "", 0))
        assertFalse(isFolderAlbum(null, "Music/", 0))
        assertFalse(isFolderAlbum("Music 2", "Music/", 0))
    }

    @Test
    fun theTopOfAStorageNamesAnAlbumAfterTheStorage() {
        assertTrue(isFolderAlbum("0", "", 0))
        assertTrue(isFolderAlbum("sdcard", "", 0))
        assertTrue(isFolderAlbum("1A2B-3C4D", "", 0))
        assertFalse(isFolderAlbum("Thriller", "", 0))
        assertFalse(isFolderAlbum("0", "", 4))
    }

    @Test
    fun aFolderNameMadeOfSignsStillMatchesItself() {
        assertTrue(isFolderAlbum("!!!", "!!!/", 0))
        assertFalse(isFolderAlbum("!!!", "???/", 0))
    }
}
