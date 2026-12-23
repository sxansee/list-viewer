package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M3uTest {
    @Test
    fun aSongBecomesALineWithItsFolderNameArtistAndLength() {
        val s = song("Moon", artist = "Ann", folder = "Music/Rock/", fileName = "01 Moon.mp3", durationMs = 215_900L)
        val e = m3uEntryOf(s)
        assertEquals("Music/Rock/01 Moon.mp3", e.path)
        assertEquals("Ann - Moon", e.title)
        assertEquals(215, e.seconds)
        assertEquals("Moon", m3uEntryOf(song("Moon")).title)
    }

    @Test
    fun theTextOfAFileHasTheHeaderTheNameAndTwoLinesForEachSong() {
        val text = m3uText("Road", listOf(M3uEntry("Music/a.mp3", "Ann - A", 10), M3uEntry("Music/b.mp3", null, -1)))
        assertEquals(
            "#EXTM3U\n#PLAYLIST:Road\n#EXTINF:10,Ann - A\nMusic/a.mp3\n#EXTINF:-1,\nMusic/b.mp3\n",
            text
        )
        assertEquals("#EXTM3U\n", m3uText(null, emptyList()))
    }

    @Test
    fun lineBreaksInANameDoNotMakeNewLines() {
        val text = m3uText("a\nb", listOf(M3uEntry("x\ny.mp3", "t\r\nu", 1)))
        assertEquals(4, text.trimEnd().split('\n').size)
        assertTrue(text.contains("#PLAYLIST:a b"))
    }

    @Test
    fun aFileIsReadBackWithEverythingItSaid() {
        val songs = listOf(song("A", artist = "Ann"), song("B"))
        val text = m3uText("Mix", songs.map { m3uEntryOf(it) })
        val back = parseM3u(text)
        assertEquals("Mix", back.name)
        assertEquals(listOf("Music/A.mp3", "Music/B.mp3"), back.entries.map { it.path })
        assertEquals(listOf<String?>("Ann - A", "B"), back.entries.map { it.title })
        assertEquals(listOf(180, 180), back.entries.map { it.seconds })
    }

    @Test
    fun aFileFromAnotherProgramIsRead() {
        val text = "\uFEFF#EXTM3U\r\n#EXTINF:123.7 tvg-id=\"x\",Ann - Moon\r\nC:\\Music\\Ann\\Moon.mp3\r\n\r\n" +
            "#EXTVDR:ignored\r\nfile:///storage/emulated/0/Music/Caf%C3%A9/a%20b.mp3\r\nhttp://example.com/stream\r\n./rel/x.flac\r\n"
        val f = parseM3u(text)
        assertNull(f.name)
        assertEquals(listOf("/Music/Ann/Moon.mp3", "/storage/emulated/0/Music/Café/a b.mp3", "rel/x.flac"), f.entries.map { it.path })
        assertEquals(123, f.entries[0].seconds)
        assertEquals("Ann - Moon", f.entries[0].title)
        assertEquals(-1, f.entries[1].seconds)
        assertNull(f.entries[1].title)
    }

    @Test
    fun aTitleBelongsToTheLineThatFollowsItOnly() {
        val f = parseM3u("#EXTINF:5,One\nhttp://x/y\nb.mp3\n")
        assertEquals(1, f.entries.size)
        assertNull(f.entries[0].title)
    }

    @Test
    fun anEscapeThatIsCutOffStaysAsItIs() {
        assertEquals("100%", percentDecode("100%"))
        assertEquals("a%zz", percentDecode("a%zz"))
        assertEquals("é+", percentDecode("%C3%A9+"))
    }

    @Test
    fun thereAreNoMoreLinesThanAPlaylistHolds() {
        val text = (1..M3U_MAX_ENTRIES + 50).joinToString("\n") { "s$it.mp3" }
        assertEquals(M3U_MAX_ENTRIES, parseM3u(text).entries.size)
    }

    @Test
    fun aLineIsFoundByTheEndOfItsPathWhateverTheStartIs() {
        val a = song("Moon", folder = "Music/Ann/", fileName = "Moon.mp3")
        val b = song("Moon", folder = "Music/Bob/", fileName = "Moon.mp3")
        val m = matchM3u(
            listOf(M3uEntry("/sdcard/Music/Bob/Moon.mp3", null, -1), M3uEntry("Ann/Moon.mp3", null, -1)),
            listOf(a, b)
        )
        assertEquals(listOf(b.key, a.key), m.songs.map { it.key })
        assertEquals(0, m.missing)
    }

    @Test
    fun theCaseOfTheNamesDoesNotMatter() {
        val a = song("Moon", folder = "Music/Ann/", fileName = "Moon.MP3")
        val m = matchM3u(listOf(M3uEntry("music/ann/moon.mp3", null, -1)), listOf(a))
        assertEquals(1, m.songs.size)
    }

    @Test
    fun aSongIsNamedOnceAndLinesWithoutASongAreCounted() {
        val a = song("Moon", fileName = "Moon.mp3")
        val m = matchM3u(
            listOf(M3uEntry("Moon.mp3", null, -1), M3uEntry("x/Moon.mp3", null, -1), M3uEntry("Gone.mp3", null, -1)),
            listOf(a)
        )
        assertEquals(1, m.songs.size)
        assertEquals(1, m.missing)
    }

    @Test
    fun aRenamedFileIsFoundByTheTitleItGave() {
        val a = song("Moon", artist = "Ann", fileName = "01.mp3")
        val b = song("Moon", artist = "Bob", fileName = "02.mp3")
        val byBoth = matchM3u(listOf(M3uEntry("other.mp3", "Bob - Moon", 1)), listOf(a, b))
        assertEquals(listOf(b.key), byBoth.songs.map { it.key })
        // The title alone does not tell two songs apart: the line is left without a song.
        val ambiguous = matchM3u(listOf(M3uEntry("other.mp3", "Moon", 1)), listOf(a, b))
        assertEquals(0, ambiguous.songs.size)
        assertEquals(1, ambiguous.missing)
        val single = matchM3u(listOf(M3uEntry("other.mp3", "Someone - Moon", 1)), listOf(a))
        assertEquals(1, single.songs.size)
    }

    @Test
    fun theLongestMatchingEndWinsAmongSongsWithOneName() {
        val a = song("Intro", folder = "Music/A/", fileName = "01.mp3")
        val b = song("Intro", folder = "Music/B/", fileName = "01.mp3")
        val m = matchM3u(listOf(M3uEntry("Music/B/01.mp3", null, -1)), listOf(a, b))
        assertEquals(listOf(b.key), m.songs.map { it.key })
    }

    @Test
    fun aFileWithOnlyCarriageReturnsIsRead() {
        val back = parseM3u("#EXTM3U\r#EXTINF:5,A\rMusic/a.mp3\r#EXTINF:6,B\rMusic/b.mp3\r")
        assertEquals(listOf("Music/a.mp3", "Music/b.mp3"), back.entries.map { it.path })
        assertEquals(listOf<String?>("A", "B"), back.entries.map { it.title })
    }

    @Test
    fun theBytesOfAFileAreReadAsUtf8OrAsTheWindowsCyrillicPage() {
        val utf8 = "#EXTINF:1,Ёжик\nМузыка/Ёжик.mp3\n".toByteArray(Charsets.UTF_8)
        assertEquals("#EXTINF:1,Ёжик\nМузыка/Ёжик.mp3\n", decodeM3u(utf8))
        val old = "#EXTINF:1,Ёжик\nМузыка/Ёжик.mp3\n".toByteArray(charset("windows-1251"))
        assertEquals("#EXTINF:1,Ёжик\nМузыка/Ёжик.mp3\n", decodeM3u(old))
        assertEquals("", decodeM3u(ByteArray(0)))
        assertEquals("plain ascii", decodeM3u("plain ascii".toByteArray()))
    }

    @Test
    fun aListWhoseSongIsMissingIsStillWrittenWithItsPlace() {
        val a = song("A", artist = "Ann", folder = "Music/Rock/", fileName = "a.mp3")
        val lib = buildLibrary(listOf(a))
        val gone = songKey(PRIMARY_VOLUME, "Music/Old/", "gone.mp3", 99L)
        val list = UserPlaylist("p", "Mix", 0L, 0L, listOf(a.key, gone, "id:77"))
        val text = m3uForList(list, lib)
        assertEquals(
            "#EXTM3U\n#PLAYLIST:Mix\n#EXTINF:180,Ann - A\nMusic/Rock/a.mp3\n#EXTINF:-1,\nMusic/Old/gone.mp3\n",
            text
        )
        assertNull(m3uEntryOfKey("id:77"))
        assertNull(m3uEntryOfKey("/x"))
        assertNull(m3uEntryOfKey("volume/"))
        assertNull(m3uEntryOfKey("novolume"))
    }

    @Test
    fun aListWrittenAndReadBackFindsTheSameSongs() {
        val songs = listOf(
            song("One", artist = "Ann", folder = "Music/Rock/", fileName = "01 One.mp3"),
            song("Two", artist = "Bob", folder = "Music/Pop/", fileName = "02 Two.flac"),
            song("Три", artist = "Вика", folder = "Музыка/", fileName = "три.mp3")
        )
        val lib = buildLibrary(songs)
        val list = UserPlaylist("p", "Дорога", 0L, 0L, songs.map { it.key }.reversed())
        val file = parseM3u(m3uForList(list, lib))
        assertEquals("Дорога", file.name)
        val match = matchM3u(file.entries, lib.songs)
        assertEquals(0, match.missing)
        assertEquals(songs.reversed().map { it.key }, match.songs.map { it.key })
    }

    @Test
    fun theFileNameOfAListHasNoCharactersThatNamesCannotHold() {
        assertEquals("Road trip.m3u8", m3uFileName("Road trip"))
        assertEquals("a b c d e f.m3u8", m3uFileName("a/b\\c:d*e?f"))
        assertEquals("Playlist.m3u8", m3uFileName("   "))
        assertEquals("Playlist.m3u8", m3uFileName("...."))
        assertEquals("Дорога.m3u8", m3uFileName("Дорога"))
        assertEquals("x y.m3u8", m3uFileName("x\ty"))
    }

    @Test
    fun theNameOfAListMadeFromAFileComesFromTheFileThenFromItsName() {
        val named = M3uFile("  Road  trip ", emptyList())
        val plain = M3uFile(null, emptyList())
        assertEquals("Road trip", m3uListName(named, "other.m3u8", "Playlist"))
        assertEquals("other", m3uListName(plain, "other.m3u8", "Playlist"))
        assertEquals("my.list", m3uListName(plain, "my.list.m3u", "Playlist"))
        assertEquals("noending", m3uListName(plain, "noending", "Playlist"))
        assertEquals("Playlist", m3uListName(plain, ".m3u8", "Playlist"))
        assertEquals("Playlist", m3uListName(plain, null, "Playlist"))
        assertEquals("Playlist", m3uListName(M3uFile("   ", emptyList()), "", "Playlist"))
    }
}
