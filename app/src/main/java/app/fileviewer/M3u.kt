package app.fileviewer

/*
 * Playlist files (.m3u8): one line for each song with the place of its file and, before it, when the file has them, a line
 * "#EXTINF:seconds,Artist - Title". [m3uText] writes such a file, [parseM3u] reads one, and [matchM3u] finds the songs of the library
 * that the lines stand for. The places in a file made on another device or program are not the places on this phone, so a line is
 * matched by the end of its path first (folder and name), then by the name of the file alone, and last by the title. Like the rest
 * of the logic of the music part this knows nothing about Android, so the tests run it directly.
 */

/** One line of a playlist file: the place of the file as written (with "/" between the folders), what the file said of the title, and the length in seconds (-1 when unknown). */
class M3uEntry(val path: String, val title: String?, val seconds: Int)

/** A playlist file: its name when it gave one, and the lines with a place on a device (streams are left out). */
class M3uFile(val name: String?, val entries: List<M3uEntry>)

/** A file bigger than this is not a playlist of songs; a list is cut to the most a playlist of the app holds. */
const val M3U_MAX_BYTES = 4 * 1024 * 1024
const val M3U_MAX_ENTRIES = MAX_PLAYLIST_SONGS

/** The line that stands for [song] in a file: the folder and the name of its file, relative to the storage, with its artist, title and length. */
fun m3uEntryOf(song: Song): M3uEntry {
    val title = if (song.artist.isNullOrBlank()) song.title else song.artist + " - " + song.title
    return M3uEntry(song.folder + song.fileName, title, (song.durationMs / 1000L).toInt())
}

/** The text of a playlist file for [entries], with the [name] of the list. Line breaks of the names are taken out so that a name cannot make a line of its own. */
fun m3uText(name: String?, entries: List<M3uEntry>): String {
    val b = StringBuilder()
    b.append("#EXTM3U\n")
    if (!name.isNullOrBlank()) b.append("#PLAYLIST:").append(oneLine(name, 200)).append('\n')
    for (e in entries) {
        val title = e.title?.let { oneLine(it, 300) }.orEmpty()
        b.append("#EXTINF:").append(e.seconds).append(',').append(title).append('\n')
        b.append(e.path.replace('\n', ' ').replace('\r', ' ')).append('\n')
    }
    return b.toString()
}

/**
 * The line for a song of a list that the library does not have (a card that is out, a file that was moved): its key tells where the file was,
 * "volume/folder/name", the rest is not known. Null for a key that tells no place.
 */
fun m3uEntryOfKey(key: String): M3uEntry? {
    val i = key.indexOf('/')
    if (i <= 0 || i >= key.length - 1) return null
    return M3uEntry(key.substring(i + 1), null, -1)
}

/** The text of the playlist file of [list]: a line for each of its songs in order, those that the [library] does not have as well as far as their keys tell. */
fun m3uForList(list: UserPlaylist, library: Library): String {
    val entries = ArrayList<M3uEntry>(list.keys.size)
    for (k in list.keys) {
        val song = library.songByKey(k)
        val e = if (song != null) m3uEntryOf(song) else m3uEntryOfKey(k)
        if (e != null) entries.add(e)
    }
    return m3uText(list.name, entries)
}

private const val FILE_NAME_BAD = "\\/:*?\"<>|"

/** A name for the file of a list: what a file name cannot hold is taken out, and ".m3u8" is put at the end. */
fun m3uFileName(name: String): String {
    val sb = StringBuilder()
    for (ch in name) sb.append(if (ch < ' ' || ch in FILE_NAME_BAD) ' ' else ch)
    val clean = cleanPlaylistName(sb.toString()).trim('.', ' ')
    return (clean.ifEmpty { "Playlist" }) + ".m3u8"
}

/**
 * The text of a playlist file from its bytes: UTF-8, and when the bytes are not valid UTF-8 (a file that a Windows program wrote) the Cyrillic
 * code page of Windows, which is what such files of a Russian reader hold.
 */
fun decodeM3u(bytes: ByteArray): String {
    val strict = Charsets.UTF_8.newDecoder()
        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
    return try {
        strict.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
    } catch (e: java.nio.charset.CharacterCodingException) {
        String(bytes, charset("windows-1251"))
    }
}

/** The name of the list made from a playlist file: the name that the file gave, else the name of the file without its ending, else [fallback]. */
fun m3uListName(file: M3uFile, fileName: String?, fallback: String): String {
    val given = file.name?.let { cleanPlaylistName(it) }.orEmpty()
    if (given.isNotEmpty()) return given
    val base = fileName?.let { cleanPlaylistName(it.substringBeforeLast('.', it)) }.orEmpty()
    return base.ifEmpty { fallback }
}

/** True for a line that is an address of a stream or of another service, not a file of the device. */
private fun isRemote(line: String): Boolean {
    val i = line.indexOf("://")
    if (i <= 0 || i > 10) return false
    val scheme = line.substring(0, i).lowercase()
    return scheme != "file" && scheme != "content"
}

/** The "%20"-style escapes of a file address turned back into text (a plus sign stays a plus sign, as in the addresses of files). */
internal fun percentDecode(s: String): String {
    if (s.indexOf('%') < 0) return s
    val out = StringBuilder(s.length)
    val pending = java.io.ByteArrayOutputStream()
    fun flush() {
        if (pending.size() > 0) {
            out.append(String(pending.toByteArray(), Charsets.UTF_8))
            pending.reset()
        }
    }
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '%' && i + 2 < s.length) {
            val hi = Character.digit(s[i + 1], 16)
            val lo = Character.digit(s[i + 2], 16)
            if (hi >= 0 && lo >= 0) {
                pending.write(hi * 16 + lo)
                i += 3
                continue
            }
        }
        flush()
        out.append(c)
        i++
    }
    flush()
    return out.toString()
}

/** The place of a file as the matching reads it: "/" between the folders, no "file://", no drive letter, no "./" in front. */
fun cleanM3uPath(raw: String): String {
    var p = raw.trim()
    if (p.startsWith("file://", ignoreCase = true)) p = percentDecode(p.substring(7))
    p = p.replace('\\', '/')
    if (p.length >= 2 && p[1] == ':' && p[0].isLetter()) p = p.substring(2)
    while (p.startsWith("./")) p = p.substring(2)
    return p
}

/** Reads a playlist file. Lines that are not understood are skipped; the result never holds more than [M3U_MAX_ENTRIES] lines. */
fun parseM3u(text: String): M3uFile {
    var name: String? = null
    var title: String? = null
    var seconds = -1
    val out = ArrayList<M3uEntry>()
    for (raw in text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
        val line = raw.trim()
        if (line.isEmpty()) continue
        if (line.startsWith("#")) {
            val upper = line.uppercase()
            if (upper.startsWith("#EXTINF:")) {
                val rest = line.substring(8)
                val comma = rest.indexOf(',')
                val head = if (comma >= 0) rest.substring(0, comma) else rest
                seconds = head.trim().split(' ', '\t').firstOrNull()?.toDoubleOrNull()?.toInt() ?: -1
                title = if (comma >= 0) rest.substring(comma + 1).trim().ifEmpty { null } else null
            } else if (upper.startsWith("#PLAYLIST:") && name == null) {
                name = line.substring(10).trim().ifEmpty { null }
            }
            continue
        }
        if (!isRemote(line) && out.size < M3U_MAX_ENTRIES) {
            val path = cleanM3uPath(line)
            if (path.isNotEmpty()) out.add(M3uEntry(path, title, seconds))
        }
        title = null
        seconds = -1
    }
    return M3uFile(name, out)
}

/** The songs that the lines of a playlist file stand for, in the order of the lines (a song is named once), and how many lines found no song. */
class M3uMatch(val songs: List<Song>, val missing: Int)

private fun segmentsOf(path: String): List<String> = path.lowercase().split('/').filter { it.isNotEmpty() }

/** How many folders and names at the end of [a] and [b] are the same: the name alone is 1, its folder as well 2, and so on. */
private fun commonTail(a: List<String>, b: List<String>): Int {
    var n = 0
    while (n < a.size && n < b.size && a[a.size - 1 - n] == b[b.size - 1 - n]) n++
    return n
}

/**
 * Finds the song for each line. First by the end of the path (the more folders agree the better), then, for a line whose file has another name,
 * by the title that the file gave (artist and title, or the title alone when only one song has it).
 */
fun matchM3u(entries: List<M3uEntry>, songs: List<Song>): M3uMatch {
    val byName = HashMap<String, MutableList<Pair<Song, List<String>>>>()
    val byArtistTitle = HashMap<String, MutableList<Song>>()
    val byTitle = HashMap<String, MutableList<Song>>()
    for (s in songs) {
        val segs = segmentsOf(s.folder + s.fileName)
        if (segs.isNotEmpty()) byName.getOrPut(segs.last()) { ArrayList() }.add(Pair(s, segs))
        val artist = s.artist
        if (!artist.isNullOrBlank()) byArtistTitle.getOrPut(searchForm(artist + " - " + s.title)) { ArrayList() }.add(s)
        byTitle.getOrPut(s.titleForm) { ArrayList() }.add(s)
    }
    val found = LinkedHashMap<String, Song>()
    var missing = 0
    for (e in entries) {
        val segs = segmentsOf(e.path)
        var song: Song? = null
        val named = segs.lastOrNull()?.let { byName[it] }
        if (named != null) {
            var bestTail = 0
            for ((s, theirs) in named) {
                val tail = commonTail(segs, theirs)
                if (tail > bestTail) {
                    bestTail = tail
                    song = s
                }
            }
        }
        if (song == null) {
            val t = e.title
            if (!t.isNullOrBlank()) {
                val whole = byArtistTitle[searchForm(t)]
                if (whole != null && whole.size == 1) {
                    song = whole[0]
                } else {
                    val only = byTitle[searchForm(t.substringAfter(" - "))]
                    if (only != null && only.size == 1) song = only[0]
                }
            }
        }
        if (song == null) missing++ else found.putIfAbsent(song.key, song)
    }
    return M3uMatch(found.values.toList(), missing)
}
