package app.fileviewer

import java.text.Normalizer

/*
 * The music library: the songs that the media store of the system knows about, and how they are grouped into albums, artists
 * and folders and put in order. It knows nothing about Android, so the unit tests (app/src/test) run it directly; the part that
 * reads the media store is in MusicScanner.kt, and the screens are in MusicScreen.kt.
 */

/** What the media store writes where a tag is missing. */
private const val UNKNOWN_TAG = "<unknown>"

private val SPACES = Regex("\\s+")

/** A tag as text: trimmed, its runs of spaces made one, and null when nothing is left or the media store's "<unknown>" is. */
fun cleanTag(s: String?): String? {
    val t = s?.replace(SPACES, " ")?.trim() ?: return null
    return if (t.isEmpty() || t.equals(UNKNOWN_TAG, ignoreCase = true)) null else t
}

/**
 * The number of a song on its disc. The media store packs the disc into the track number ("2005" is the fifth song of
 * the second disc); a plain number below 1000 has no disc. Zero means that the number is not known.
 */
fun trackNumber(raw: Int): Int = if (raw <= 0) 0 else raw % 1000

/** The disc of a song, counted from 1 (a song whose number says nothing about it is on the first disc). */
fun discNumber(raw: Int): Int = if (raw >= 1000) raw / 1000 else 1

/**
 * What stands for a song between runs of the app (the hearts and the history are kept under it): where the file is, not the
 * number the media store gave it, because that number may change when the store is built again. A file whose place is not known
 * is known by the number. The text never has a line break or a tab, so that it can be written one to a line.
 */
fun songKey(volume: String, folder: String, fileName: String, id: Long): String {
    val path = folder + fileName
    val raw = if (path.isEmpty()) "id:$id" else "$volume/$path"
    return raw.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ')
}

/** The few Latin letters that have no accent to drop and are still written with a plain letter in a search. */
private fun plainLetters(cp: Int): String? = when (cp) {
    0xF8 -> "o" // ø
    0x111 -> "d" // đ
    0x142 -> "l" // ł
    0xDF -> "ss" // ß
    0xE6 -> "ae" // æ
    0x153 -> "oe" // œ
    0xF0 -> "d" // ð
    0xFE -> "th" // þ
    0x131 -> "i" // ı
    else -> null
}

/**
 * Text as it is compared in a search and in sorting: capitals and small letters are the same, accents on Latin letters are
 * dropped ("é" is "e"), the Russian "ё" is "е", and every run of other characters (spaces, signs) is one space. The breve of
 * the Russian "й" stays, so that "мой" and "мои" are not the same word.
 */
fun searchForm(s: String): String {
    val d = Normalizer.normalize(s, Normalizer.Form.NFKD)
    val out = StringBuilder(d.length)
    var space = true
    var i = 0
    while (i < d.length) {
        val cp = d.codePointAt(i)
        i += Character.charCount(cp)
        if (Character.getType(cp) == Character.NON_SPACING_MARK.toInt()) {
            // An accent goes with its letter: dropped from a Latin letter and from "е" (the two dots of "ё"), kept on others.
            val last = if (out.isEmpty()) 0x20 else out.codePointBefore(out.length)
            val latin = last < 0x250 || last in 0x1E00..0x1EFF
            val yo = last == 0x435 && cp == 0x308
            if (!latin && !yo) out.appendCodePoint(cp)
        } else if (Character.isLetterOrDigit(cp)) {
            val low = Character.toLowerCase(cp)
            val plain = plainLetters(low)
            if (plain != null) out.append(plain) else out.appendCodePoint(low)
            space = false
        } else if (!space) {
            out.append(' ')
            space = true
        }
    }
    return Normalizer.normalize(out, Normalizer.Form.NFC).trimEnd()
}

/** The form of a name that decides its place in a list: the way it is searched, and the name itself when only signs are in it ("!!!"). */
fun sortKey(s: String): String = searchForm(s).ifEmpty { s.trim().lowercase() }

/** The letter under which a name is listed: its first letter in capitals (Latin, Cyrillic and Greek ones), "#" for anything else. */
fun initialOf(s: String): String {
    val key = sortKey(s)
    if (key.isEmpty()) return "#"
    val cp = key.codePointAt(0)
    if (!Character.isLetter(cp)) return "#"
    return when (Character.UnicodeScript.of(cp)) {
        Character.UnicodeScript.LATIN, Character.UnicodeScript.CYRILLIC, Character.UnicodeScript.GREEK ->
            String(Character.toChars(Character.toUpperCase(cp)))
        else -> "#"
    }
}

/** Compares two names the way a person reads them: ignoring capitals and accents, with numbers by value ("2" before "10"). */
fun compareNames(a: String, b: String): Int = naturalCompare(sortKey(a), sortKey(b))

/** A sort key that may be missing: the ones that are there come in order, those without come last. */
private fun compareKeys(a: String?, b: String?): Int = when {
    a == null && b == null -> 0
    a == null -> 1
    b == null -> -1
    else -> naturalCompare(a, b)
}

/**
 * One song of the media store. [title] is never empty (the file name stands in for a missing tag); [artist], [album] and
 * [albumArtist] are null when they are not known. [track] is the number on the disc (0 when unknown) and [disc] counts from 1.
 * [added] is when the file came to the device, in seconds. [folder] is the place of the file inside its storage ("Music/Rock/",
 * "" for the top), [volume] says which storage it is on.
 */
class Song(
    val id: Long,
    val uri: String,
    val title: String,
    val artist: String?,
    val album: String?,
    val albumArtist: String?,
    val albumId: Long,
    val durationMs: Long,
    val track: Int,
    val disc: Int,
    val year: Int,
    val size: Long,
    val added: Long,
    val volume: String,
    val folder: String,
    val fileName: String,
    val mime: String?
) {
    val key: String = songKey(volume, folder, fileName, id)

    /** The same song with another length: the one the media store gives is wrong for some files (see [LengthFixes]). */
    fun withDuration(ms: Long): Song =
        Song(id, uri, title, artist, album, albumArtist, albumId, ms, track, disc, year, size, added, volume, folder, fileName, mime)

    /** True when [o] is the same song in everything the lists show and the library is built from. */
    fun sameAs(o: Song): Boolean =
        id == o.id && uri == o.uri && title == o.title && artist == o.artist && album == o.album && albumArtist == o.albumArtist &&
            albumId == o.albumId && durationMs == o.durationMs && track == o.track && disc == o.disc && year == o.year && size == o.size &&
            added == o.added && volume == o.volume && folder == o.folder && fileName == o.fileName && mime == o.mime

    // What the texts look like in a search (see [searchForm]) and in sorting, made once because lists are long.
    val titleForm: String = searchForm(title)
    private val artistForm: String = if (artist == null) "" else searchForm(artist)
    private val albumForm: String = if (album == null) "" else searchForm(album)
    val detailForm: String = listOf(artistForm, albumForm).filter { it.isNotEmpty() }.joinToString(" ")

    /** Title, artist and album in one text: what a search looks in. */
    val allForm: String = if (detailForm.isEmpty()) titleForm else "$titleForm $detailForm"

    val titleSort: String = titleForm.ifEmpty { title.trim().lowercase() }
    val artistSort: String? = if (artist == null) null else artistForm.ifEmpty { artist.trim().lowercase() }
    val albumSort: String? = if (album == null) null else albumForm.ifEmpty { album.trim().lowercase() }
    val albumArtistSort: String? = if (albumArtist != null) sortKey(albumArtist) else artistSort

    /** The artist the song is filed under: the same for every way of writing a name (capitals, accents, "ё"). Empty when it is not known. */
    val artistKey: String = artistSort ?: ""

    /** The album the song belongs to: the one the media store says, else one made of the name of the album and its artist, else the folder. */
    val albumKey: String = when {
        albumId > 0L -> "a$albumId"
        albumSort != null -> "n:$albumSort|${albumArtistSort ?: ""}"
        else -> "none:$volume/$folder"
    }

    val folderKey: String = "$volume/$folder"
}

/** An album: its songs in the order of the disc. [artist] is null when the songs have several (see [variousArtists]) or none that is known. */
class Album(
    val key: String,
    val title: String?,
    val artist: String?,
    val variousArtists: Boolean,
    val songs: List<Song>,
    val year: Int,
    val durationMs: Long,
    val albumId: Long
) {
    val titleForm: String = if (title == null) "" else searchForm(title)
    val artistForm: String = if (artist == null) "" else searchForm(artist)
    val titleSort: String? = if (title == null) null else sortKey(title)
    val artistSort: String? = if (artist == null) null else sortKey(artist)
}

/** The song whose cover stands for the album: one that has the number of the album in the media store (its cover is the album's), else the first. */
fun Album.coverSong(): Song? = songs.firstOrNull { it.albumId > 0L } ?: songs.firstOrNull()

/** An artist: the songs filed under the name, and the albums that have at least one of them. [name] is null for the songs without one. */
class Artist(val key: String, val name: String?, val songs: List<Song>, val albums: List<Album>) {
    val nameForm: String = if (name == null) "" else searchForm(name)
    val nameSort: String? = if (name == null) null else sortKey(name)
}

/** A folder of the device that holds songs. [name] is the last part of the path ("" for the top of a storage), [path] is all of it. */
class MusicFolder(val key: String, val name: String, val path: String, val songs: List<Song>) {
    val nameForm: String = searchForm(name)
}

/** Every way to look at the songs: all of them, and the albums, artists and folders. Albums and artists are in the order of their names. */
class Library(
    val songs: List<Song>,
    val albums: List<Album>,
    val artists: List<Artist>,
    val folders: List<MusicFolder>
) {
    private val byUri = songs.associateBy { it.uri }
    private val byKey = songs.associateBy { it.key }
    private val byAlbum = albums.associateBy { it.key }
    private val byArtist = artists.associateBy { it.key }
    private val byFolder = folders.associateBy { it.key }

    fun songByUri(uri: String): Song? = byUri[uri]

    fun songByKey(key: String): Song? = byKey[key]

    fun album(key: String): Album? = byAlbum[key]

    fun artist(key: String): Artist? = byArtist[key]

    fun folder(key: String): MusicFolder? = byFolder[key]

    val isEmpty: Boolean get() = songs.isEmpty()

    companion object {
        val EMPTY = Library(emptyList(), emptyList(), emptyList(), emptyList())
    }
}

/** True when the two lists hold the same songs in the same order (see [Song.sameAs]): a library built again from them would be the same. */
fun sameSongs(a: List<Song>, b: List<Song>): Boolean {
    if (a === b) return true
    if (a.size != b.size) return false
    for (i in a.indices) if (!a[i].sameAs(b[i])) return false
    return true
}

/** What the media store calls the album of a file at the top of a storage (the folder it sits in has the name of the storage). */
private val STORAGE_FOLDER = Regex("^(?:0|sdcard|emulated|self|primary|[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4})$")

/**
 * True when the album of a file is only the name of its folder. The media store gives a file that has no album tag the name of the folder it is
 * in ("Download", "Telegram Audio") as its album, and a list that showed it would name the folder under every song. A file with a number on
 * its album ([track] above zero) has an album of its own, even when the folder is named like it.
 */
fun isFolderAlbum(album: String?, folder: String, track: Int): Boolean {
    if (album == null || track > 0) return false
    val name = folder.trim('/').substringAfterLast('/')
    if (name.isEmpty()) return STORAGE_FOLDER.matches(album.trim())
    return sortKey(album) == sortKey(name)
}

/** How the songs are put in order. */
enum class SongSort { TITLE, ARTIST, ALBUM, ADDED, DURATION }

/** The order of the songs of one album: by disc, by number on the disc (songs without a number after those with one), then by title. */
private val DISC_ORDER: Comparator<Song> = Comparator { x, y ->
    when {
        x.disc != y.disc -> x.disc.compareTo(y.disc)
        x.track != y.track -> (if (x.track == 0) Int.MAX_VALUE else x.track).compareTo(if (y.track == 0) Int.MAX_VALUE else y.track)
        else -> naturalCompare(x.titleSort, y.titleSort)
    }
}

private val BY_TITLE: Comparator<Song> = Comparator { x, y -> naturalCompare(x.titleSort, y.titleSort) }

/**
 * Songs by album, each album in one piece: by the title of the album, then by the album itself (two albums of one title stay
 * apart), then in the order of the disc. It looks at the album and not at the artist of each song, because an album of several
 * artists must not be torn apart (and a comparison that looked at the artist of each song would not be consistent).
 */
private val ALBUM_ORDER: Comparator<Song> =
    Comparator<Song> { x, y -> compareKeys(x.albumSort, y.albumSort) }
        .thenComparing { x, y -> x.albumKey.compareTo(y.albumKey) }
        .thenComparing(DISC_ORDER)

/**
 * [songs] in the order of [sort]: by title, by artist (then album and place on the disc), by album (then place on the disc),
 * the newest first, or the longest first. Songs that are equal in that keep the order of the title.
 */
fun sortSongs(songs: List<Song>, sort: SongSort): List<Song> {
    val cmp: Comparator<Song> = when (sort) {
        SongSort.TITLE -> BY_TITLE.thenComparing { x, y -> compareKeys(x.artistSort, y.artistSort) }
        SongSort.ARTIST -> Comparator<Song> { x, y -> compareKeys(x.artistSort, y.artistSort) }.thenComparing(ALBUM_ORDER)
        SongSort.ALBUM -> ALBUM_ORDER
        SongSort.ADDED -> Comparator<Song> { x, y -> y.added.compareTo(x.added) }.thenComparing(BY_TITLE)
        SongSort.DURATION -> Comparator<Song> { x, y -> y.durationMs.compareTo(x.durationMs) }.thenComparing(BY_TITLE)
    }
    return songs.sortedWith(cmp)
}

/** The value that most of [values] have (the first of them when several are as common). */
private fun <T> commonest(values: List<T>): T? {
    if (values.isEmpty()) return null
    val counts = LinkedHashMap<T, Int>()
    for (v in values) counts[v] = (counts[v] ?: 0) + 1
    var best: T? = null
    var most = 0
    for ((v, n) in counts) {
        if (n > most) {
            best = v
            most = n
        }
    }
    return best
}

private fun albumOf(key: String, songs: List<Song>): Album {
    val ordered = songs.sortedWith(DISC_ORDER)
    val title = commonest(ordered.mapNotNull { it.album })
    val albumArtist = commonest(ordered.mapNotNull { it.albumArtist })
    val artists = ordered.map { it.artistKey }.toSet()
    val various = albumArtist == null && artists.size > 1
    val artist = albumArtist ?: if (artists.size == 1) ordered.firstNotNullOfOrNull { it.artist } else null
    val year = commonest(ordered.map { it.year }.filter { it > 0 }) ?: 0
    val albumId = ordered.firstOrNull { it.albumId > 0L }?.albumId ?: -1L
    return Album(key, title, artist, various, ordered, year, ordered.sumOf { it.durationMs.coerceAtLeast(0L) }, albumId)
}

/**
 * Groups [songs] into albums, artists and folders. The songs of the library are in the order of their titles; the albums and
 * artists are in the order of their names, the unknown ones last; the folders are in the order of their paths.
 */
fun buildLibrary(songs: List<Song>): Library {
    // A file that the store lists twice is one song: the rows of the lists are told apart by the key of the song, and two with one key would stop the screen.
    val all = sortSongs(songs.distinctBy { it.key }, SongSort.TITLE)
    val albums = all.groupBy { it.albumKey }
        .map { (key, list) -> albumOf(key, list) }
        .sortedWith { x, y ->
            val c = compareKeys(x.titleSort, y.titleSort)
            if (c != 0) c else compareKeys(x.artistSort, y.artistSort)
        }
    val albumsByKey = albums.associateBy { it.key }
    val artists = all.groupBy { it.artistKey }.map { (key, list) ->
        val name = commonest(list.mapNotNull { it.artist })
        val own = list.map { it.albumKey }.distinct().mapNotNull { albumsByKey[it] }
        Artist(key, name, list.sortedWith(ALBUM_ORDER), own)
    }.sortedWith { x, y -> compareKeys(x.nameSort, y.nameSort) }
    val folders = all.groupBy { it.folderKey }.map { (key, list) ->
        val path = list[0].folder
        MusicFolder(key, path.trimEnd('/').substringAfterLast('/'), path, list)
    }.sortedWith { x, y -> naturalCompare(x.path, y.path).let { if (it != 0) it else x.key.compareTo(y.key) } }
    return Library(all, albums, artists, folders)
}

/**
 * [names] cut into the runs that go under one letter (see [initialOf]), in the order given: each run is its letter and the
 * positions (counted in [names]) of what goes under it. Names that are next to each other and start with the same letter
 * form one run.
 */
fun lettersOf(names: List<String>): List<Pair<String, IntRange>> {
    val out = ArrayList<Pair<String, IntRange>>()
    var from = 0
    while (from < names.size) {
        val letter = initialOf(names[from])
        var to = from
        while (to + 1 < names.size && initialOf(names[to + 1]) == letter) to++
        out.add(Pair(letter, from..to))
        from = to + 1
    }
    return out
}

/** A list of songs in an order, and the runs of it that go under one letter (see [lettersOf]): what the list of songs on the screen is made of. */
class SongListing(val songs: List<Song>, val runs: List<Pair<String, IntRange>>)

/**
 * [songs] in the order of [sort], with the letters that head them. By title, by artist and by album the songs are cut into runs under the
 * first letter of that name (a song without an artist, or without an album, goes under "#"); by date and by length there are no letters.
 */
fun listSongs(songs: List<Song>, sort: SongSort): SongListing {
    val sorted = sortSongs(songs, sort)
    val names: List<String>? = when (sort) {
        SongSort.TITLE -> sorted.map { it.title }
        SongSort.ARTIST -> sorted.map { it.artist.orEmpty() }
        SongSort.ALBUM -> sorted.map { it.album.orEmpty() }
        SongSort.ADDED, SongSort.DURATION -> null
    }
    return SongListing(sorted, if (names == null) emptyList() else lettersOf(names))
}

/** The runs under one letter of the albums and of the artists of a library, in the order of the library (a name that is not known goes under "#"). */
class NameRuns(val albums: List<Pair<String, IntRange>>, val artists: List<Pair<String, IntRange>>)

fun nameRuns(library: Library): NameRuns = NameRuns(
    lettersOf(library.albums.map { it.title.orEmpty() }),
    lettersOf(library.artists.map { it.name.orEmpty() })
)

/** A folder path as it is shown: "Music/Rock/" is "Music / Rock". */
fun folderTitle(path: String): String = path.trim('/').replace("/", " / ")

/** The line under the title of a song in a list: its artist (or [unknownArtist]) and, when it has one, its album. */
fun songDetail(song: Song, unknownArtist: String): String {
    val album = song.album
    return if (album == null) song.artist ?: unknownArtist else (song.artist ?: unknownArtist) + "  ·  " + album
}

/** The line under the name of an album: its artist (or [unknownArtist], or [various] for an album of several), and the year when it is known. */
fun albumDetail(album: Album, unknownArtist: String, various: String): String {
    val who = when {
        album.variousArtists -> various
        else -> album.artist ?: unknownArtist
    }
    return if (album.year > 0) who + "  ·  " + album.year else who
}

private val EMULATED = Regex("^/storage/(?:emulated/\\d+|self/primary)/(.*)$")
private val CARD = Regex("^/storage/([^/]+)/(.*)$")

/** The name the media store gives the main storage. */
const val PRIMARY_VOLUME = "external_primary"

/**
 * The storage and the folder of a file from its full path, for a device where the media store does not say them (before
 * Android 10): "/storage/emulated/0/Music/Rock/song.mp3" is the main storage and "Music/Rock/"; a path under
 * "/storage/1A2B-3C4D/" is a card.
 */
fun splitDevicePath(data: String): Pair<String, String> {
    val parent = data.substringBeforeLast('/', "")
    val dir = "$parent/"
    val emulated = EMULATED.matchEntire(dir)
    val card = CARD.matchEntire(dir)
    val volume: String
    val relative: String
    when {
        emulated != null -> {
            volume = PRIMARY_VOLUME
            relative = emulated.groupValues[1]
        }
        parent == "/sdcard" || parent.startsWith("/sdcard/") -> {
            volume = PRIMARY_VOLUME
            relative = parent.removePrefix("/sdcard").trimStart('/') + "/"
        }
        card != null -> {
            volume = card.groupValues[1]
            relative = card.groupValues[2]
        }
        else -> {
            volume = PRIMARY_VOLUME
            relative = parent.trimStart('/') + "/"
        }
    }
    return Pair(volume, if (relative == "/") "" else relative)
}
