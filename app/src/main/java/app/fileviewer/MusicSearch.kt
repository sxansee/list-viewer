package app.fileviewer

/*
 * Searching the music library by what the person types. Every text is compared in the form of [searchForm]: capitals do not
 * matter, accents on Latin letters are ignored, and "ё" is "е" (so a search for "ежик" finds "Ёжик"). Like the library
 * itself this knows nothing about Android.
 */

/** A query is cut at this many words. */
private const val MAX_WORDS = 8

/** What is typed in the search field, ready to be looked for: its words in the form of [searchForm]. */
class SearchQuery(text: String) {
    val words: List<String> = searchForm(text).let { if (it.isEmpty()) emptyList() else it.split(' ').take(MAX_WORDS) }

    /** The words as one text; a text that has this in it, in this order, answers the query better than one that only has the words. */
    val whole: String = words.joinToString(" ")

    val isEmpty: Boolean get() = words.isEmpty()
}

/** True when [word] stands at the start of one of the words of [form]. */
private fun startsAWord(form: String, word: String): Boolean {
    var i = form.indexOf(word)
    while (i >= 0) {
        if (i == 0 || form[i - 1] == ' ') return true
        i = form.indexOf(word, i + 1)
    }
    return false
}

/**
 * How well [form] (a text in the form of [searchForm]) answers the [query]: 0 when one of its words is not in the text, else
 * the more the better. Every word counts 3 when it starts a word of the text and 1 when it is only somewhere inside; on top of
 * that the text gets 40 when it is the query, 20 when it starts with it and 10 when it has it in one piece. The highest
 * possible value is below 100.
 */
fun rank(form: String, query: SearchQuery): Int {
    if (query.isEmpty || form.isEmpty()) return 0
    var score = 0
    for (w in query.words) {
        score += when {
            startsAWord(form, w) -> 3
            form.contains(w) -> 1
            else -> return 0
        }
    }
    score += when {
        form == query.whole -> 40
        form.startsWith(query.whole) -> 20
        form.contains(query.whole) -> 10
        else -> 0
    }
    return score
}

/**
 * How well a song answers the query: a song whose title has every word comes before any other (1000 and its [rank]); then
 * come the songs that have the words in the title, the artist and the album together.
 */
fun songScore(song: Song, query: SearchQuery): Int {
    val inTitle = rank(song.titleForm, query)
    if (inTitle > 0) return 1000 + inTitle
    return rank(song.allForm, query)
}

/** How well an album answers the query: its title first, then the title together with the artist. */
fun albumScore(album: Album, query: SearchQuery): Int {
    val inTitle = rank(album.titleForm, query)
    if (inTitle > 0) return 1000 + inTitle
    if (album.artistForm.isEmpty()) return 0
    return rank(album.titleForm + " " + album.artistForm, query)
}

/** What a search found. The lists are in the order of how well each answers the query, and what answers equally well stays in the order of the library. */
class SearchResults(
    val artists: List<Artist>,
    val albums: List<Album>,
    val songs: List<Song>,
    val folders: List<MusicFolder>
) {
    val isEmpty: Boolean get() = artists.isEmpty() && albums.isEmpty() && songs.isEmpty() && folders.isEmpty()

    companion object {
        val NONE = SearchResults(emptyList(), emptyList(), emptyList(), emptyList())
    }
}

/** The [limit] best of [items] by [score] (those with a score of 0 are no answer at all); equal scores keep their order. */
private fun <T> best(items: List<T>, limit: Int, score: (T) -> Int): List<T> {
    val found = ArrayList<Pair<Int, T>>()
    for (x in items) {
        val s = score(x)
        if (s > 0) found.add(Pair(s, x))
    }
    return found.sortedByDescending { it.first }.take(limit).map { it.second }
}

/** Songs that one search lists at most, and the same for each of the other kinds. */
const val SEARCH_SONGS = 300
const val SEARCH_OTHERS = 40

/** Looks for [text] among the artists, albums, songs and folders of [library]. A blank text finds nothing. */
fun searchLibrary(library: Library, text: String): SearchResults {
    val q = SearchQuery(text)
    if (q.isEmpty) return SearchResults.NONE
    return SearchResults(
        artists = best(library.artists, SEARCH_OTHERS) { rank(it.nameForm, q) },
        albums = best(library.albums, SEARCH_OTHERS) { albumScore(it, q) },
        songs = best(library.songs, SEARCH_SONGS) { songScore(it, q) },
        folders = best(library.folders, SEARCH_OTHERS) { rank(it.nameForm, q) }
    )
}
