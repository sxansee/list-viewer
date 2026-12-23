package app.fileviewer

import java.util.UUID

/*
 * The lists of songs that the person makes: a name, and the songs in the order they were put in. Like the hearts they are kept as text under the keys
 * of the songs (see [songKey]), in SharedPreferences through a [TextStore], so they do not depend on the numbers of the media store. A song whose file
 * is gone stays in its list (a card that is taken out for a while must not wipe the lists); the screens say how many are missing and can take them out.
 * Like the rest of the logic of the music part this knows nothing about Android, so the tests run it directly.
 */

/** The longest name of a list; a longer one is cut. */
const val PLAYLIST_NAME_MAX = 60

/** How many lists there can be, and how many songs one list holds. */
const val MAX_PLAYLISTS = 100
const val MAX_PLAYLIST_SONGS = 3000

private val NAME_SPACES = Regex("[\\s\\u00A0]+")

/** [t] cut to at most [max] characters, not in the middle of a character that takes two places. */
private fun cutName(t: String, max: Int): String {
    if (t.length <= max) return t
    var end = max
    if (end > 0 && Character.isHighSurrogate(t[end - 1])) end--
    return t.substring(0, end).trimEnd()
}

/** A name as it is kept: breaks and tabs are spaces, a run of spaces is one, nothing stands at the ends, and it has at most [PLAYLIST_NAME_MAX] characters. */
fun cleanPlaylistName(raw: String): String = cutName(raw.replace(NAME_SPACES, " ").trim(), PLAYLIST_NAME_MAX)

/** [name] when none of the [taken] names is the same (capitals do not matter), else "name (2)", "name (3)" and so on. */
fun uniquePlaylistName(name: String, taken: Collection<String>): String {
    val used = HashSet<String>()
    for (t in taken) used.add(t.lowercase())
    if (name.lowercase() !in used) return name
    var n = 2
    while (true) {
        val suffix = " ($n)"
        val candidate = cutName(name, PLAYLIST_NAME_MAX - suffix.length) + suffix
        if (candidate.lowercase() !in used) return candidate
        n++
    }
}

/** One list as the screens see it: the keys of its songs in order, each once. */
class UserPlaylist(val id: String, val name: String, val created: Long, val changed: Long, val keys: List<String>) {
    val nameForm: String = searchForm(name)

    val size: Int get() = keys.size
}

/** What [Playlists.merge] did: lists that were made, lists that got songs, the songs that were put in, and the lists left out because there is no room. */
class PlaylistsMerge(val created: Int, val extended: Int, val songs: Int, val skipped: Int) {
    val nothing: Boolean get() = created == 0 && extended == 0 && songs == 0
}

/** What a restored backup brought into the music part: what happened to the lists, and how many hearts were new. */
class MusicRestore(val playlists: PlaylistsMerge, val hearts: Int) {
    val nothing: Boolean get() = playlists.nothing && playlists.skipped == 0 && hearts == 0
}

/** The keys of the songs of [list] that the [library] does not have. */
fun missingKeys(list: UserPlaylist, library: Library): List<String> = list.keys.filter { library.songByKey(it) == null }

/** The songs of [list] that the [library] has, in the order of the list. */
fun songsOfPlaylist(list: UserPlaylist, library: Library): List<Song> = list.keys.mapNotNull { library.songByKey(it) }

/**
 * The place in [list] that the song with [key] has to take when it is moved one song up ([step] -1) or down (+1) among the songs that the [library] has:
 * the place of the next song that is shown in that direction, so that a move never stops at a song that is missing and so cannot be seen. Null when
 * the song is not in the list or no song is shown beyond it.
 */
fun neighbourIndex(list: UserPlaylist, library: Library, key: String, step: Int): Int? {
    if (step != 1 && step != -1) return null
    val from = list.keys.indexOf(key)
    if (from < 0) return null
    var at = from + step
    while (at in list.keys.indices) {
        if (library.songByKey(list.keys[at]) != null) return at
        at += step
    }
    return null
}

/** The lists whose name answers [text], the best first; a blank text finds nothing. */
fun searchPlaylists(lists: List<UserPlaylist>, text: String): List<UserPlaylist> {
    val q = SearchQuery(text)
    if (q.isEmpty) return emptyList()
    val found = ArrayList<Pair<Int, UserPlaylist>>()
    for (l in lists) {
        val s = rank(l.nameForm, q)
        if (s > 0) found.add(Pair(s, l))
    }
    return found.sortedByDescending { it.first }.take(SEARCH_OTHERS).map { it.second }
}

/**
 * All the lists. They are kept as one text in the store: a line `P TAB id TAB created TAB changed TAB name` opens a list, and the lines
 * `S TAB key` that follow it are its songs. What cannot be read is left out (a list without a usable id or name, a song twice, more than
 * the limits allow), so a damaged store never stops the app. Every change is written at once.
 */
class Playlists(
    private val store: TextStore,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val newId: () -> String = { UUID.randomUUID().toString().replace("-", "").take(10) }
) {
    private class Entry(val id: String, var name: String, val created: Long, var changed: Long) {
        val keys = ArrayList<String>()
        val set = HashSet<String>()

        fun add(key: String): Boolean {
            if (!set.add(key)) return false
            keys.add(key)
            return true
        }

        fun remove(key: String): Boolean {
            if (!set.remove(key)) return false
            keys.remove(key)
            return true
        }
    }

    private val lists = ArrayList<Entry>()

    init {
        var current: Entry? = null
        val ids = HashSet<String>()
        for (line in (store.get(KEY) ?: "").split('\n')) {
            if (line.length < 3 || line[1] != '\t') continue
            val body = line.substring(2)
            if (line[0] == 'P') {
                current = null
                val f = body.split('\t', limit = 4)
                if (lists.size < MAX_PLAYLISTS && f.size == 4) {
                    val name = cleanPlaylistName(f[3])
                    if (writable(f[0]) && name.isNotEmpty() && ids.add(f[0])) {
                        val e = Entry(f[0], name, f[1].toLongOrNull() ?: 0L, f[2].toLongOrNull() ?: 0L)
                        lists.add(e)
                        current = e
                    }
                }
            } else if (line[0] == 'S') {
                val e = current
                if (e != null && e.keys.size < MAX_PLAYLIST_SONGS && writable(body)) e.add(body)
            }
        }
    }

    val count: Int get() = lists.size

    private fun find(id: String): Entry? = lists.firstOrNull { it.id == id }

    private fun snapshot(e: Entry) = UserPlaylist(e.id, e.name, e.created, e.changed, e.keys.toList())

    /** All the lists, ordered by name (numbers in names count as numbers); lists with the same name keep the order they were made in. */
    fun all(): List<UserPlaylist> =
        lists.sortedWith(Comparator { a, b ->
            val c = compareNames(a.name, b.name)
            if (c != 0) c else a.created.compareTo(b.created)
        }).map { snapshot(it) }

    fun get(id: String): UserPlaylist? = find(id)?.let { snapshot(it) }

    fun has(id: String, key: String): Boolean = find(id)?.set?.contains(key) == true

    /** The ids of the lists that have the song. */
    fun containing(key: String): List<String> = lists.filter { key in it.set }.map { it.id }

    /**
     * Makes a list with [name] (a name that is taken gets a number) and puts [keys] in it. Null when the name is blank, when there are too many lists
     * already, or when no id could be found.
     */
    fun create(name: String, keys: List<String> = emptyList()): UserPlaylist? {
        val clean = cleanPlaylistName(name)
        if (clean.isEmpty() || lists.size >= MAX_PLAYLISTS) return null
        val id = freshId() ?: return null
        val t = now()
        val e = Entry(id, uniquePlaylistName(clean, lists.map { it.name }), t, t)
        for (k in keys) {
            if (e.keys.size >= MAX_PLAYLIST_SONGS) break
            if (writable(k)) e.add(k)
        }
        lists.add(e)
        save()
        return snapshot(e)
    }

    /** An id that no list has, or null when none was found. */
    private fun freshId(): String? {
        var id = newId()
        var tries = 0
        while ((!writable(id) || find(id) != null) && tries < 20) {
            id = newId()
            tries++
        }
        return if (!writable(id) || find(id) != null) null else id
    }

    /**
     * Brings in the lists of a backup. A list that is here already (the one with the same id, else the one with the same name, capitals do not
     * matter) gets the songs it lacks at its end and keeps its name and order; a list that is not is made with the name, the songs and the times
     * it had. Lists that no longer fit under [MAX_PLAYLISTS] are left out and counted.
     */
    fun merge(incoming: List<UserPlaylist>): PlaylistsMerge {
        var created = 0
        var extended = 0
        var songs = 0
        var skipped = 0
        for (p in incoming) {
            val name = cleanPlaylistName(p.name)
            if (name.isEmpty()) continue
            val same = name.lowercase()
            val e = find(p.id) ?: lists.firstOrNull { it.name.lowercase() == same }
            if (e != null) {
                var added = 0
                for (k in p.keys) {
                    if (e.keys.size >= MAX_PLAYLIST_SONGS) break
                    if (writable(k) && e.add(k)) added++
                }
                if (added > 0) {
                    e.changed = now()
                    songs += added
                    extended++
                }
            } else if (lists.size >= MAX_PLAYLISTS) {
                skipped++
            } else {
                val id = (if (writable(p.id) && find(p.id) == null) p.id else freshId())
                if (id == null) {
                    skipped++
                    continue
                }
                val made = Entry(id, name, p.created.coerceAtLeast(0L), p.changed.coerceAtLeast(0L))
                for (k in p.keys) {
                    if (made.keys.size >= MAX_PLAYLIST_SONGS) break
                    if (writable(k)) made.add(k)
                }
                lists.add(made)
                created++
                songs += made.keys.size
            }
        }
        if (created > 0 || extended > 0) save()
        return PlaylistsMerge(created, extended, songs, skipped)
    }

    /** Gives the list another name (a name that another list has gets a number). False when nothing changed. */
    fun rename(id: String, name: String): Boolean {
        val e = find(id) ?: return false
        val clean = cleanPlaylistName(name)
        if (clean.isEmpty()) return false
        val unique = uniquePlaylistName(clean, lists.filter { it !== e }.map { it.name })
        if (unique == e.name) return false
        e.name = unique
        e.changed = now()
        save()
        return true
    }

    fun delete(id: String): Boolean {
        val e = find(id) ?: return false
        lists.remove(e)
        save()
        return true
    }

    /** Puts [keys] at the end of the list, those that are in it already are left where they are. Returns how many were put in. */
    fun add(id: String, keys: List<String>): Int {
        val e = find(id) ?: return 0
        var added = 0
        for (k in keys) {
            if (e.keys.size >= MAX_PLAYLIST_SONGS) break
            if (writable(k) && e.add(k)) added++
        }
        if (added > 0) {
            e.changed = now()
            save()
        }
        return added
    }

    fun remove(id: String, key: String): Boolean {
        val e = find(id) ?: return false
        if (!e.remove(key)) return false
        e.changed = now()
        save()
        return true
    }

    /** Takes all of [keys] out of the list; returns how many were in it. */
    fun removeAll(id: String, keys: Collection<String>): Int {
        val e = find(id) ?: return 0
        var removed = 0
        for (k in keys) if (e.remove(k)) removed++
        if (removed > 0) {
            e.changed = now()
            save()
        }
        return removed
    }

    /**
     * Gives the songs of renamed files their new keys in every list ([changes] maps an old key to the new one); each song stays at its place, and a song
     * that is in a list under both keys stays once. The lists do not count as changed: the person did not change them. Returns how many songs were moved.
     */
    fun rekey(changes: Map<String, String>): Int {
        var moved = 0
        for (e in lists) {
            if (e.keys.none { it in changes }) continue
            val next = ArrayList<String>(e.keys.size)
            val seen = HashSet<String>()
            for (k in e.keys) {
                val n = changes[k] ?: k
                if (n != k) moved++
                if (writable(n) && seen.add(n)) next.add(n)
            }
            e.keys.clear()
            e.keys.addAll(next)
            e.set.clear()
            e.set.addAll(next)
        }
        if (moved > 0) save()
        return moved
    }

    /** Moves the song at position [from] of the list to position [to] (the others shift). False when a position is not in the list or nothing moves. */
    fun move(id: String, from: Int, to: Int): Boolean {
        val e = find(id) ?: return false
        if (from !in e.keys.indices || to !in e.keys.indices || from == to) return false
        val k = e.keys.removeAt(from)
        e.keys.add(to, k)
        e.changed = now()
        save()
        return true
    }

    private fun save() {
        val sb = StringBuilder()
        for (e in lists) {
            sb.append("P\t").append(e.id).append('\t').append(e.created).append('\t').append(e.changed).append('\t').append(e.name).append('\n')
            for (k in e.keys) sb.append("S\t").append(k).append('\n')
        }
        store.put(KEY, sb.toString().trimEnd('\n'))
    }

    companion object {
        const val KEY = "playlists"
    }
}
