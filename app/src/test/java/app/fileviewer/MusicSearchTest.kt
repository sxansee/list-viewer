package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicSearchTest {
    private val library = buildLibrary(
        listOf(
            song("Ёжик в тумане", artist = "Сказки", album = "Мультфильмы", albumId = 1),
            song("Мой друг", artist = "Акула", album = "Дружба", albumId = 2),
            song("Мои друзья", artist = "Акула", album = "Дружба", albumId = 2),
            song("Halo", artist = "Beyoncé", album = "I Am... Sasha Fierce", albumId = 3),
            song("Numb", artist = "Linkin Park", album = "Meteora", albumId = 4),
            song("Numb/Encore", artist = "Jay-Z", album = "Collision Course", albumId = 5),
            song("Comfortably Numb", artist = "Pink Floyd", album = "The Wall", albumId = 6, folder = "Music/Rock/"),
            song("Linkin", artist = "Somebody", album = "Else", albumId = 7)
        )
    )

    private fun songsFor(text: String): List<String> = searchLibrary(library, text).songs.map { it.title }

    @Test
    fun aQueryIsCutIntoWordsInTheFormOfASearch() {
        val q = SearchQuery("  Ёжик,  В тумане ")
        assertEquals(listOf("ежик", "в", "тумане"), q.words)
        assertEquals("ежик в тумане", q.whole)
        assertFalse(q.isEmpty)
        assertTrue(SearchQuery("").isEmpty)
        assertTrue(SearchQuery("  ,.! ").isEmpty)
        assertEquals(8, SearchQuery("a b c d e f g h i j k").words.size)
    }

    @Test
    fun aTextIsRankedByHowCloseItIsToTheQuery() {
        val q = SearchQuery("numb")
        val whole = rank("numb", q)
        val start = rank("numb encore", q)
        val word = rank("comfortably numb", q)
        val inside = rank("benumbed", q)
        assertEquals(43, whole)
        assertEquals(23, start)
        assertEquals(23, rank("numbers", q))
        assertEquals(13, word)
        assertEquals(11, inside)
        assertTrue(whole > start && start > word && word > inside && inside > 0)
        assertEquals(0, rank("dumb", q))
        assertEquals(0, rank("", q))
        assertEquals(0, rank("numb", SearchQuery("")))
    }

    @Test
    fun everyWordOfAQueryMustBeFound() {
        val q = SearchQuery("linkin numb")
        assertEquals(46, rank("linkin numb", q))
        assertEquals(26, rank("linkin numbers", q))
        assertEquals(6, rank("numb linkin park", q))
        assertEquals(6, rank("linkin park numb", q))
        assertEquals(0, rank("numb", q))
        assertEquals(0, rank("linkin park", q))
    }

    @Test
    fun theDotsOfYoAndAccentsAreIgnored() {
        assertEquals(listOf("Ёжик в тумане"), songsFor("ежик"))
        assertEquals(listOf("Ёжик в тумане"), songsFor("ЁЖИК"))
        assertEquals(listOf("Ёжик в тумане"), songsFor("ёжик"))
        assertEquals(listOf("Halo"), songsFor("beyonce"))
        assertEquals(listOf("Halo"), songsFor("Beyoncé"))
        assertEquals(listOf("Beyoncé"), searchLibrary(library, "BEYONCE").artists.map { it.name })
    }

    @Test
    fun theYiIsNotTakenForAnI() {
        assertEquals(listOf("Мой друг"), songsFor("мой"))
        assertEquals(listOf("Мои друзья"), songsFor("мои"))
        assertEquals(setOf("Мой друг", "Мои друзья"), songsFor("дру").toSet())
    }

    @Test
    fun wordsMayBeSpreadOverTheTitleTheArtistAndTheAlbum() {
        assertEquals(listOf("Numb"), songsFor("linkin numb"))
        assertEquals(listOf("Numb"), songsFor("numb meteora"))
        assertEquals(listOf("Numb"), songsFor("Linkin Park Meteora Numb"))
        // The words of "Comfortably Numb" (the title) and "Pink Floyd" (the artist) together.
        assertEquals(listOf("Comfortably Numb"), songsFor("numb pink"))
        // "floyd" and "meteora" belong to different songs, so no song has both.
        assertEquals(emptyList<String>(), songsFor("floyd meteora"))
    }

    @Test
    fun aHitInTheTitleComesBeforeAHitInTheArtistOrAlbum() {
        // "Linkin" is a title; "Numb" is only by the artist Linkin Park.
        assertEquals(listOf("Linkin", "Numb"), songsFor("linkin"))
        // Three titles with "numb": the whole title, the start of a title, a word inside a title.
        assertEquals(listOf("Numb", "Numb/Encore", "Comfortably Numb"), songsFor("numb"))
    }

    @Test
    fun partsInsideAWordAreFoundToo() {
        assertEquals(setOf("Numb", "Numb/Encore", "Comfortably Numb"), songsFor("umb").toSet())
    }

    @Test
    fun artistsAlbumsAndFoldersAreSearchedToo() {
        val park = searchLibrary(library, "park")
        assertEquals(listOf("Linkin Park"), park.artists.map { it.name })
        // An album is found by its artist as well.
        assertEquals(listOf("Meteora"), park.albums.map { it.title })
        assertEquals(listOf("Numb"), park.songs.map { it.title })

        val rock = searchLibrary(library, "rock")
        assertEquals(listOf("Rock"), rock.folders.map { it.name })
        assertTrue(rock.songs.isEmpty())

        val wall = searchLibrary(library, "wall")
        assertEquals(listOf("The Wall"), wall.albums.map { it.title })
        assertEquals(listOf("Comfortably Numb"), wall.songs.map { it.title })
        assertFalse(wall.isEmpty)
    }

    @Test
    fun anAlbumWithTheWordInItsTitleComesBeforeOneByAnArtistWithIt() {
        val lib = buildLibrary(
            listOf(
                song("a", artist = "Pink Floyd", album = "Dark Side of the Moon", albumId = 10),
                song("b", artist = "Dark Funeral", album = "Greatest", albumId = 11)
            )
        )
        val r = searchLibrary(lib, "dark")
        assertEquals(listOf("Dark Side of the Moon", "Greatest"), r.albums.map { it.title })
        assertEquals(listOf("Dark Funeral"), r.artists.map { it.name })
    }

    @Test
    fun albumsWithTheQueryInTheirTitlesAreInTheOrderOfHowCloseTheTitleIs() {
        val lib = buildLibrary(
            listOf(
                song("a", artist = "P", album = "Comfortably Numb", albumId = 1),
                song("b", artist = "Q", album = "Benumbed", albumId = 2),
                song("c", artist = "R", album = "Numb Again", albumId = 3),
                song("d", artist = "S", album = "Numb", albumId = 4)
            )
        )
        assertEquals(
            listOf("Numb", "Numb Again", "Comfortably Numb", "Benumbed"),
            searchLibrary(lib, "numb").albums.map { it.title }
        )
    }

    @Test
    fun anAlbumWithoutAnArtistIsFoundByItsTitleAndByNothingElse() {
        val lib = buildLibrary(
            listOf(
                song("a", album = "Blue Hour", albumId = 20),
                song("b", artist = "Someone", album = "Red Hour", albumId = 21)
            )
        )
        assertEquals(listOf("Blue Hour"), searchLibrary(lib, "blue").albums.map { it.title })
        // What matches neither the title nor an artist is no answer, also for the album that has no artist to look at.
        assertTrue(searchLibrary(lib, "green").albums.isEmpty())
        // An album that has an artist is found by it as well.
        assertEquals(listOf("Red Hour"), searchLibrary(lib, "someone").albums.map { it.title })
        assertEquals(listOf("Blue Hour", "Red Hour"), searchLibrary(lib, "hour").albums.map { it.title })
    }

    @Test
    fun aBlankQueryFindsNothing() {
        assertSame(SearchResults.NONE, searchLibrary(library, ""))
        assertSame(SearchResults.NONE, searchLibrary(library, "   "))
        assertSame(SearchResults.NONE, searchLibrary(library, "?!"))
        assertTrue(SearchResults.NONE.isEmpty)
        assertTrue(searchLibrary(library, "zzzzzz").isEmpty)
    }

    @Test
    fun listsAreCutAtTheirLimitsAndKeepTheOrderOfTheLibrary() {
        val many = buildLibrary(
            (1..350).map {
                val n = it.toString().padStart(3, '0')
                song("Song $n", artist = "Artist " + (it % 60).toString().padStart(2, '0'))
            }
        )
        val songs = searchLibrary(many, "song").songs
        assertEquals(SEARCH_SONGS, songs.size)
        assertEquals((1..SEARCH_SONGS).map { "Song " + it.toString().padStart(3, '0') }, songs.map { it.title })

        val artists = searchLibrary(many, "artist").artists
        assertEquals(SEARCH_OTHERS, artists.size)
        assertEquals((0 until SEARCH_OTHERS).map { "Artist " + it.toString().padStart(2, '0') }, artists.map { it.name })
    }
}
