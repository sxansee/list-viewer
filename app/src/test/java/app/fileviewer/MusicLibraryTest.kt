package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicLibraryTest {
    private fun titles(songs: List<Song>): List<String> = songs.map { it.title }

    @Test
    fun tagsAreTrimmedAndUnknownOnesAreDropped() {
        assertEquals("Hello World", cleanTag("  Hello \t  World \n"))
        assertNull(cleanTag("<unknown>"))
        assertNull(cleanTag("<UNKNOWN>"))
        assertNull(cleanTag(" <unknown> "))
        assertNull(cleanTag(""))
        assertNull(cleanTag("   "))
        assertNull(cleanTag(null))
        assertEquals("Ёжик", cleanTag("Ёжик"))
        assertEquals("<unknown> band", cleanTag("<unknown> band"))
    }

    @Test
    fun trackNumbersAreUnpackedFromTheDisc() {
        assertEquals(5, trackNumber(5))
        assertEquals(5, trackNumber(2005))
        assertEquals(0, trackNumber(0))
        assertEquals(0, trackNumber(-3))
        assertEquals(0, trackNumber(1000))
        assertEquals(999, trackNumber(999))
        assertEquals(1, discNumber(5))
        assertEquals(2, discNumber(2005))
        assertEquals(1, discNumber(0))
        assertEquals(1, discNumber(999))
        assertEquals(1, discNumber(1001))
        assertEquals(12, discNumber(12003))
    }

    @Test
    fun aSongIsKnownByItsPlaceNotByItsNumber() {
        assertEquals("external_primary/Music/Rock/a.mp3", songKey(PRIMARY_VOLUME, "Music/Rock/", "a.mp3", 5L))
        assertEquals(songKey(PRIMARY_VOLUME, "Music/", "a.mp3", 1L), songKey(PRIMARY_VOLUME, "Music/", "a.mp3", 99L))
        assertNotEquals(songKey(PRIMARY_VOLUME, "Music/", "a.mp3", 1L), songKey("1a2b-3c4d", "Music/", "a.mp3", 1L))
        assertEquals("a.mp3", songKey("", "", "a.mp3", 1L).substringAfterLast('/'))
        assertEquals("id:7", songKey(PRIMARY_VOLUME, "", "", 7L))
        val odd = songKey("v", "a\tb/", "c\nd\r.mp3", 1L)
        assertFalse(odd.contains('\t') || odd.contains('\n') || odd.contains('\r'))
        assertEquals("v/a b/c d .mp3", odd)
    }

    @Test
    fun searchFormIgnoresCaseAccentsAndTheDotsOfYo() {
        assertEquals("ежик в тумане", searchForm("  Ёжик   В Тумане!! "))
        assertEquals("ежик", searchForm("ёжик"))
        assertEquals("beyonce", searchForm("Beyoncé"))
        assertEquals("sigur ros", searchForm("Sigur Rós"))
        assertEquals("motley crue", searchForm("Mötley Crüe"))
        assertEquals("bjork", searchForm("Björk"))
        assertEquals("lodz", searchForm("Łódź"))
        assertEquals("strasse", searchForm("Straße"))
        assertEquals("aero", searchForm("Ærø"))
        assertEquals("ac dc", searchForm("AC/DC"))
        assertEquals("2020", searchForm("２０２０"))
        assertEquals("", searchForm("!!!"))
        assertEquals("", searchForm("   "))
        assertEquals("", searchForm(""))
        assertEquals("song 1 remix", searchForm("Song (1) - Remix"))
    }

    @Test
    fun theBreveOfTheRussianYiStaysAndTheTextIsComposed() {
        assertEquals("мой", searchForm("Мой"))
        assertEquals(3, searchForm("Мой").length)
        assertNotEquals(searchForm("мой"), searchForm("мои"))
        assertEquals("май", searchForm("МАЙ"))
        assertEquals("за ежиком", searchForm("За ЁЖИКОМ"))
        // The same text written with a letter and a combining mark gives the same form.
        assertEquals(searchForm("мой"), searchForm("мой"))
        assertEquals(searchForm("ежик"), searchForm("ёжик"))
    }

    @Test
    fun onlyTheDotsOfYoAndTheAccentsOfLatinLettersAreDropped() {
        // ё written as "е" and a mark of two dots is the same as ё.
        assertEquals("ежик", searchForm("ёжик"))
        // Any other mark on a Cyrillic or a Greek letter belongs to that letter and is kept (the text is composed again).
        assertEquals("ӥ", searchForm("ӥ"))
        assertNotEquals(searchForm("и"), searchForm("ӥ"))
        assertEquals("е́", searchForm("е́"))
        assertNotEquals(searchForm("е"), searchForm("е́"))
        assertEquals("ϊ", searchForm("ϊ"))
    }

    @Test
    fun namesMadeOfSignsStillSortAndAreKeptApart() {
        assertEquals("!!!", sortKey("!!!"))
        assertEquals("???", sortKey("  ???"))
        assertNotEquals(sortKey("!!!"), sortKey("???"))
        assertEquals("the band", sortKey("The  BAND"))
    }

    @Test
    fun initialsAreLettersOrAHash() {
        assertEquals("A", initialOf("Abba"))
        assertEquals("E", initialOf("éclair"))
        assertEquals("Е", initialOf("Ёжик"))
        assertEquals("Я", initialOf("яблоко"))
        assertEquals("Й", initialOf("йога"))
        assertEquals("Ω", initialOf("ωmega"))
        assertEquals("#", initialOf("123 go"))
        assertEquals("#", initialOf("!!!"))
        assertEquals("#", initialOf("東京"))
        assertEquals("#", initialOf(""))
        assertEquals("T", initialOf("  (The) end"))
    }

    @Test
    fun namesAreComparedNaturally() {
        assertTrue(compareNames("track 2", "track 10") < 0)
        assertEquals(0, compareNames("Éclair", "eclair"))
        assertEquals(0, compareNames("Ёж", "еж"))
        assertTrue(compareNames("и", "й") < 0)
        assertTrue(compareNames("й", "к") < 0)
        assertEquals(0, compareNames("Abba", "abba!"))
        assertTrue(compareNames("a", "b") < 0)
    }

    @Test
    fun lettersCutAListIntoRuns() {
        val names = listOf("Abba", "Adele", "Beck", "123", "Zed")
        assertEquals(
            listOf("A" to 0..1, "B" to 2..2, "#" to 3..3, "Z" to 4..4),
            lettersOf(names).map { it.first to it.second }
        )
        assertEquals(emptyList<Pair<String, IntRange>>(), lettersOf(emptyList()))
        assertEquals(
            listOf("X" to 0..0, "#" to 1..1, "Y" to 2..2, "#" to 3..3),
            lettersOf(listOf("x", "1", "y", "2")).map { it.first to it.second }
        )
        assertEquals(listOf("Q" to 0..2), lettersOf(listOf("Quo", "quiet", "Q")).map { it.first to it.second })
    }

    @Test
    fun aListOfSongsIsHeadedByTheLettersOfTheNameItIsOrderedBy() {
        val all = listOf(
            song("Beta", artist = "Zed", album = "Omega"),
            song("alpha", artist = "Abba", album = "Zulu"),
            song("7 Days", artist = "Beck"),
            song("Gamma")
        )
        fun heads(l: SongListing) = l.runs.map { it.first to it.second.map { i -> l.songs[i].title } }
        // By title: the digit goes under "#" in front, then A, B, G.
        assertEquals(
            listOf("#" to listOf("7 Days"), "A" to listOf("alpha"), "B" to listOf("Beta"), "G" to listOf("Gamma")),
            heads(listSongs(all, SongSort.TITLE))
        )
        // By artist: the song without one comes last, under "#".
        assertEquals(
            listOf("A" to listOf("alpha"), "B" to listOf("7 Days"), "Z" to listOf("Beta"), "#" to listOf("Gamma")),
            heads(listSongs(all, SongSort.ARTIST))
        )
        // By album: the songs without one are last, under "#".
        assertEquals(
            listOf("O" to listOf("Beta"), "Z" to listOf("alpha"), "#" to listOf("7 Days", "Gamma")),
            heads(listSongs(all, SongSort.ALBUM))
        )
        // By date and by length there are no letters, but the songs are there in their order.
        assertEquals(emptyList<Pair<String, IntRange>>(), listSongs(all, SongSort.ADDED).runs)
        assertEquals(emptyList<Pair<String, IntRange>>(), listSongs(all, SongSort.DURATION).runs)
        assertEquals(4, listSongs(all, SongSort.DURATION).songs.size)
        // Every song is under exactly one letter, whatever the order.
        for (sort in SongSort.entries) {
            val l = listSongs(all, sort)
            if (l.runs.isNotEmpty()) assertEquals(l.songs.indices.toList(), l.runs.flatMap { it.second.toList() })
        }
        assertEquals(0, listSongs(emptyList(), SongSort.TITLE).songs.size)
        assertEquals(0, listSongs(emptyList(), SongSort.TITLE).runs.size)
    }

    @Test
    fun albumsAndArtistsAreHeadedByLettersToo() {
        val lib = buildLibrary(
            listOf(
                song("a", artist = "Zed", album = "Abbey", albumId = 1),
                song("b", artist = "Abba", album = "Beta", albumId = 2),
                song("c", artist = "Abba", album = "Beta", albumId = 2),
                song("d", artist = null, album = null)
            )
        )
        val runs = nameRuns(lib)
        // Albums: Abbey, Beta, and the unknown one last.
        assertEquals(listOf("A" to 0..0, "B" to 1..1, "#" to 2..2), runs.albums.map { it.first to it.second })
        // Artists: Abba, Zed, and the unknown one last.
        assertEquals(listOf("A" to 0..0, "Z" to 1..1, "#" to 2..2), runs.artists.map { it.first to it.second })
        assertEquals(lib.albums.size, runs.albums.sumOf { it.second.count() })
        assertEquals(lib.artists.size, runs.artists.sumOf { it.second.count() })
        assertEquals(emptyList<Pair<String, IntRange>>(), nameRuns(Library.EMPTY).albums)
        assertEquals(emptyList<Pair<String, IntRange>>(), nameRuns(Library.EMPTY).artists)
    }

    @Test
    fun songsOfOneAlbumAreInTheOrderOfTheDisc() {
        val lib = buildLibrary(
            listOf(
                song("d2t1", artist = "A", album = "Box", albumId = 10, track = 1, disc = 2),
                song("t2", artist = "A", album = "Box", albumId = 10, track = 2),
                song("t1", artist = "A", album = "Box", albumId = 10, track = 1),
                song("none", artist = "A", album = "Box", albumId = 10, track = 0),
                song("t10", artist = "A", album = "Box", albumId = 10, track = 10)
            )
        )
        assertEquals(1, lib.albums.size)
        val album = lib.album("a10")!!
        assertEquals(listOf("t1", "t2", "t10", "none", "d2t1"), titles(album.songs))
        assertEquals("Box", album.title)
        assertEquals("A", album.artist)
        assertFalse(album.variousArtists)
        assertEquals(5 * 180_000L, album.durationMs)
        assertEquals(10L, album.albumId)
    }

    @Test
    fun anAlbumWithoutANumberIsGroupedByNameAndArtist() {
        val lib = buildLibrary(
            listOf(
                song("one", artist = "X", album = "Greatest"),
                song("two", artist = "x", album = "GREATEST"),
                song("three", artist = "Y", album = "Greatest"),
                song("four", artist = "Y", album = "Éclat"),
                song("five", artist = "Y", album = "eclat")
            )
        )
        assertEquals(3, lib.albums.size)
        val greatestX = lib.albums.first { it.artist?.lowercase() == "x" }
        assertEquals(listOf("one", "two"), titles(greatestX.songs).sorted())
        val eclat = lib.albums.first { it.title?.lowercase()?.endsWith("clat") == true }
        assertEquals(2, eclat.songs.size)
        // Without a number from the system there is no cover to ask for: the album says so with -1, never with 0.
        assertTrue(lib.albums.all { it.albumId == -1L })
    }

    @Test
    fun songsWithoutAnAlbumAreGroupedByTheirFolder() {
        val lib = buildLibrary(
            listOf(
                song("a", folder = "Music/Rock/"),
                song("b", folder = "Music/Rock/"),
                song("c", folder = "Music/Jazz/")
            )
        )
        assertEquals(2, lib.albums.size)
        assertTrue(lib.albums.all { it.title == null })
        assertEquals(listOf(1, 2), lib.albums.map { it.songs.size }.sorted())
        assertTrue(lib.albums.all { it.albumId == -1L })
    }

    @Test
    fun anAlbumOfSeveralArtistsIsMarkedAsSuch() {
        val mixed = buildLibrary(
            listOf(
                song("a", artist = "A", album = "Hits", albumId = 5),
                song("b", artist = "B", album = "Hits", albumId = 5)
            )
        ).album("a5")!!
        assertTrue(mixed.variousArtists)
        assertNull(mixed.artist)

        val named = buildLibrary(
            listOf(
                song("a", artist = "A", album = "Hits", albumArtist = "Various", albumId = 5),
                song("b", artist = "B", album = "Hits", albumArtist = "Various", albumId = 5)
            )
        ).album("a5")!!
        assertFalse(named.variousArtists)
        assertEquals("Various", named.artist)

        val one = buildLibrary(listOf(song("a", artist = "Solo", album = "Hits", albumId = 5))).album("a5")!!
        assertFalse(one.variousArtists)
        assertEquals("Solo", one.artist)

        val none = buildLibrary(listOf(song("a", album = "Hits", albumId = 5))).album("a5")!!
        assertFalse(none.variousArtists)
        assertNull(none.artist)
    }

    @Test
    fun songsWithoutAnArtistAreOrderedByTheirAlbumsAndNumbers() {
        val b1 = song("b1", album = "B", albumId = 2, track = 1)
        val a2 = song("a2", album = "A", albumId = 1, track = 2)
        val a1 = song("a1", album = "A", albumId = 1, track = 1)
        val expected = listOf("a1", "a2", "b1")
        assertEquals(expected, titles(sortSongs(listOf(b1, a2, a1), SongSort.ARTIST)))
        assertEquals(expected, titles(sortSongs(listOf(a1, a2, b1), SongSort.ARTIST)))
        assertEquals(expected, titles(sortSongs(listOf(a2, b1, a1), SongSort.ARTIST)))
    }

    @Test
    fun aKnownNameComesBeforeAMissingOneWhicheverWayTheyCame() {
        val named = song("x", artist = "Zed", album = "Zulu")
        val bare = song("x2")
        assertEquals(listOf("x", "x2"), titles(sortSongs(listOf(named, bare), SongSort.ARTIST)))
        assertEquals(listOf("x", "x2"), titles(sortSongs(listOf(bare, named), SongSort.ARTIST)))
        assertEquals(listOf("x", "x2"), titles(sortSongs(listOf(named, bare), SongSort.ALBUM)))
        assertEquals(listOf("x", "x2"), titles(sortSongs(listOf(bare, named), SongSort.ALBUM)))
        val same1 = song("same")
        val same2 = song("same", fileName = "same2.mp3")
        assertEquals(listOf(same1, same2), sortSongs(listOf(same1, same2), SongSort.TITLE))
        assertEquals(listOf(same2, same1), sortSongs(listOf(same2, same1), SongSort.TITLE))
    }

    @Test
    fun theYearOfAnAlbumIsTheCommonestKnownOne() {
        val album = buildLibrary(
            listOf(
                song("a", album = "X", albumId = 1, year = 0),
                song("b", album = "X", albumId = 1, year = 1999),
                song("c", album = "X", albumId = 1, year = 2001),
                song("d", album = "X", albumId = 1, year = 2001)
            )
        ).album("a1")!!
        assertEquals(2001, album.year)
        assertEquals(0, buildLibrary(listOf(song("a", album = "X", albumId = 1))).album("a1")!!.year)
        // An unknown year (0) is not a year, however many songs have it.
        val mostlyUnknown = buildLibrary(
            listOf(
                song("a", album = "X", albumId = 1, year = 0),
                song("b", album = "X", albumId = 1, year = 0),
                song("c", album = "X", albumId = 1, year = 1999)
            )
        ).album("a1")!!
        assertEquals(1999, mostlyUnknown.year)
    }

    @Test
    fun everyWayOfWritingAnArtistIsOneArtist() {
        val lib = buildLibrary(
            listOf(
                song("a", artist = "Beyoncé", album = "One", albumId = 1),
                song("b", artist = "Beyoncé", album = "One", albumId = 1),
                song("c", artist = "BEYONCE", album = "Two", albumId = 2),
                song("d", artist = "Muse", album = "Three", albumId = 3)
            )
        )
        assertEquals(2, lib.artists.size)
        val b = lib.artist(searchForm("Beyonce"))!!
        assertEquals("Beyoncé", b.name)
        assertEquals(3, b.songs.size)
        assertEquals(setOf("One", "Two"), b.albums.mapNotNull { it.title }.toSet())
        assertEquals(listOf("Beyoncé", "Muse"), lib.artists.map { it.name })
    }

    @Test
    fun songsWithoutAnArtistAreFiledTogetherAtTheEnd() {
        val lib = buildLibrary(
            listOf(song("a"), song("b", artist = "Zed"), song("c"), song("d", artist = "Abba"))
        )
        assertEquals(listOf("Abba", "Zed", null), lib.artists.map { it.name })
        assertEquals(2, lib.artists.last().songs.size)
        assertEquals("", lib.artists.last().key)
    }

    @Test
    fun artistsMadeOfSignsAreNotMergedWithEachOther() {
        val lib = buildLibrary(listOf(song("a", artist = "!!!"), song("b", artist = "???"), song("c")))
        assertEquals(3, lib.artists.size)
    }

    @Test
    fun foldersListTheirSongsInTheOrderOfThePaths() {
        val lib = buildLibrary(
            listOf(
                song("top", folder = ""),
                song("rock", folder = "Music/Rock/"),
                song("jazz", folder = "Music/Jazz/"),
                song("jazz2", folder = "Music/Jazz/"),
                song("card", folder = "Music/Rock/", volume = "1a2b-3c4d")
            )
        )
        assertEquals(listOf("", "Jazz", "Rock", "Rock"), lib.folders.map { it.name })
        assertEquals(listOf("", "Music/Jazz/", "Music/Rock/", "Music/Rock/"), lib.folders.map { it.path })
        assertEquals(listOf(1, 2, 1, 1), lib.folders.map { it.songs.size })
        assertEquals(4, lib.folders.map { it.key }.toSet().size)
        assertEquals(2, lib.folder("$PRIMARY_VOLUME/Music/Jazz/")!!.songs.size)
        assertEquals("Music / Rock", folderTitle("Music/Rock/"))
        assertEquals("", folderTitle(""))
    }

    @Test
    fun theLineUnderASongNamesItsArtistAndItsAlbum() {
        assertEquals("Muse  ·  Origin", songDetail(song("a", artist = "Muse", album = "Origin"), "?"))
        assertEquals("Muse", songDetail(song("a", artist = "Muse"), "?"))
        assertEquals("?  ·  Origin", songDetail(song("a", album = "Origin"), "?"))
        assertEquals("?", songDetail(song("a"), "?"))
    }

    @Test
    fun theLineUnderAnAlbumNamesItsArtistAndYear() {
        val one = buildLibrary(listOf(song("a", artist = "Muse", album = "Origin", albumId = 1, year = 2001))).albums[0]
        assertEquals("Muse  ·  2001", albumDetail(one, "?", "V"))
        val noYear = buildLibrary(listOf(song("a", artist = "Muse", album = "Origin", albumId = 1))).albums[0]
        assertEquals("Muse", albumDetail(noYear, "?", "V"))
        val noArtist = buildLibrary(listOf(song("a", album = "Origin", albumId = 1, year = 1999))).albums[0]
        assertEquals("?  ·  1999", albumDetail(noArtist, "?", "V"))
        val several = buildLibrary(
            listOf(song("a", artist = "A", album = "Mix", albumId = 2), song("b", artist = "B", album = "Mix", albumId = 2))
        ).albums[0]
        assertEquals("V", albumDetail(several, "?", "V"))
    }

    @Test
    fun anAlbumShowsTheCoverOfItsFirstSong() {
        val lib = buildLibrary(
            listOf(
                song("b", album = "X", albumId = 7, track = 2),
                song("a", album = "X", albumId = 7, track = 1)
            )
        )
        val cover = lib.albums[0].coverSong()
        assertNotNull(cover)
        assertEquals("a", cover!!.title)
        assertEquals(7L, cover.albumId)
        assertNull(Album("k", null, null, false, emptyList(), 0, 0L, -1L).coverSong())
    }

    @Test
    fun foldersOfDifferentStoragesStayInTheOrderOfThePathsWhateverTheNamesOfTheStoragesAre() {
        // The songs come in the order of their titles, so the folders reach the sort in the order of the paths, with the names of the
        // storages going the other way: only the paths may decide.
        val lib = buildLibrary(
            listOf(
                song("a", folder = "A/", volume = "zzzz-0003"),
                song("b", folder = "B/", volume = "mmmm-0002"),
                song("c", folder = "C/", volume = "aaaa-0001")
            )
        )
        assertEquals(listOf("A/", "B/", "C/"), lib.folders.map { it.path })
    }

    @Test
    fun theLibraryListsSongsByTitleAndFindsThemAgain() {
        val a = song("Song 10", artist = "A")
        val b = song("Song 2", artist = "B")
        val c = song("élan")
        val lib = buildLibrary(listOf(a, b, c))
        assertEquals(listOf("élan", "Song 2", "Song 10"), titles(lib.songs))
        assertEquals(b, lib.songByUri(b.uri))
        assertEquals(a, lib.songByKey(a.key))
        assertNull(lib.songByUri("content://none"))
        assertNull(lib.songByKey("none"))
        assertNull(lib.album("none"))
        assertNull(lib.artist("none"))
        assertNull(lib.folder("none"))
        assertFalse(lib.isEmpty)
        assertTrue(buildLibrary(emptyList()).isEmpty)
        assertTrue(Library.EMPTY.isEmpty)
        assertNotNull(lib.artist(searchForm("A")))
    }

    @Test
    fun aFileThatTheStoreListsTwiceIsOneSong() {
        val a = song("Same", artist = "A", album = "Album")
        val again = song("Same", artist = "A", album = "Album")
        val other = song("Other", artist = "A", album = "Album")
        assertEquals(a.key, again.key)
        assertNotEquals(a.uri, again.uri)
        val lib = buildLibrary(listOf(a, again, other))
        assertEquals(listOf("Other", "Same"), titles(lib.songs))
        assertEquals(1, lib.songs.count { it.key == a.key })
        assertEquals(2, lib.albums.single().songs.size)
        assertEquals(2, lib.artists.single().songs.size)
        assertEquals(2, lib.folders.single().songs.size)
    }

    @Test
    fun albumsAreListedByTitleWithTheUnknownLast() {
        val lib = buildLibrary(
            listOf(
                song("a", album = "Zebra", albumId = 1),
                song("b", album = "apple", albumId = 2),
                song("c", folder = "Loose/"),
                song("d", album = "Apple", albumId = 3, artist = "Zed"),
                song("e", album = "Apple", albumId = 4, artist = "Abba")
            )
        )
        assertEquals(listOf("Apple", "Apple", "apple", "Zebra", null), lib.albums.map { it.title })
        // Albums of the same title go by their artists, the unknown artist last.
        assertEquals(listOf("Abba", "Zed", null), lib.albums.filter { it.title.equals("apple", ignoreCase = true) }.map { it.artist })
    }

    @Test
    fun songsAreSortedInEveryOrder() {
        val a = song("Song 10", artist = "Beta", album = "Two", albumId = 2, track = 1, added = 30, durationMs = 100_000)
        val b = song("Song 2", artist = "alpha", album = "Two", albumId = 2, track = 2, added = 10, durationMs = 300_000)
        val c = song("Other", artist = "alpha", album = "One", albumId = 1, track = 1, added = 20, durationMs = 200_000)
        val d = song("Nobody", added = 20, durationMs = 200_000)
        val all = listOf(a, b, c, d)
        assertEquals(listOf("Nobody", "Other", "Song 2", "Song 10"), titles(sortSongs(all, SongSort.TITLE)))
        // By artist: "alpha" (its albums One, then Two), then "Beta", then the song without an artist.
        assertEquals(listOf("Other", "Song 2", "Song 10", "Nobody"), titles(sortSongs(all, SongSort.ARTIST)))
        // By album: One, then Two with its songs by their numbers (although the artists differ), then the song without an album.
        assertEquals(listOf("Other", "Song 10", "Song 2", "Nobody"), titles(sortSongs(all, SongSort.ALBUM)))
        assertEquals(listOf("Song 10", "Nobody", "Other", "Song 2"), titles(sortSongs(all, SongSort.ADDED)))
        assertEquals(listOf("Song 2", "Nobody", "Other", "Song 10"), titles(sortSongs(all, SongSort.DURATION)))
    }

    @Test
    fun theOrderOfAlbumSongsDoesNotDependOnTheOrderTheyCameIn() {
        val songs = (1..12).map { song("t$it", artist = "A", album = "Box", albumId = 3, track = it) }
        val expected = titles(songs)
        val shuffled = songs.shuffled(kotlin.random.Random(7))
        assertEquals(expected, titles(buildLibrary(shuffled).album("a3")!!.songs))
        assertEquals(expected, titles(sortSongs(shuffled, SongSort.ALBUM)))
        assertEquals(expected, titles(sortSongs(shuffled, SongSort.ARTIST)))
    }

    @Test
    fun devicePathsAreSplitIntoStorageAndFolder() {
        val cases = listOf(
            "/storage/emulated/0/Music/Rock/a.mp3" to (PRIMARY_VOLUME to "Music/Rock/"),
            "/storage/emulated/0/a.mp3" to (PRIMARY_VOLUME to ""),
            "/storage/emulated/10/Music/a.mp3" to (PRIMARY_VOLUME to "Music/"),
            "/storage/self/primary/Download/a.mp3" to (PRIMARY_VOLUME to "Download/"),
            "/sdcard/Music/a.mp3" to (PRIMARY_VOLUME to "Music/"),
            "/sdcard/a.mp3" to (PRIMARY_VOLUME to ""),
            "/storage/1A2B-3C4D/Music/a.mp3" to ("1A2B-3C4D" to "Music/"),
            "/storage/1A2B-3C4D/a.mp3" to ("1A2B-3C4D" to ""),
            "a.mp3" to (PRIMARY_VOLUME to "")
        )
        for ((path, expected) in cases) assertEquals(path, expected, splitDevicePath(path))
    }
}
