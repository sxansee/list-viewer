package app.fileviewer

import android.content.Context

/*
 * What the person did in the music library that has to outlive the run of the app: the songs marked with a heart and the
 * songs played lately. Both are kept as text under the keys of the songs (see [songKey]), so they do not depend on the
 * numbers of the media store, and both live in SharedPreferences through a [TextStore], like [Recents].
 */

/** Where the music data lives: its own preferences file, so that it never mixes with the list of files. */
fun musicStore(c: Context): TextStore = PrefsStore(c.getSharedPreferences("music", Context.MODE_PRIVATE))

/** A key that can be written one to a line: not empty and without line breaks or tabs. */
internal fun writable(key: String): Boolean = key.isNotBlank() && key.none { it == '\n' || it == '\r' || it == '\t' }

/**
 * The songs with a heart. They are kept in the order they were marked; [keys] lists the newest first. A song whose file is
 * gone stays marked (a card that is taken out for a while must not wipe the hearts), the screens just do not show it.
 */
class Favourites(private val store: TextStore, private val max: Int = MAX) {
    private val order = ArrayList<String>()
    private val set = HashSet<String>()

    init {
        for (line in (store.get(KEY) ?: "").split('\n')) {
            if (writable(line) && set.add(line)) order.add(line)
        }
    }

    fun has(key: String): Boolean = key in set

    val count: Int get() = order.size

    /** The marked songs, the one marked last first. */
    fun keys(): List<String> = order.asReversed().toList()

    fun add(key: String) {
        if (!writable(key) || !set.add(key)) return
        order.add(key)
        // The oldest hearts go first when there are too many.
        while (order.size > max) set.remove(order.removeAt(0))
        save()
    }

    fun remove(key: String) {
        if (!set.remove(key)) return
        order.remove(key)
        save()
    }

    /**
     * Marks the [keys] that are not marked yet; a restored backup comes in this way. They go before the hearts that are here, as the oldest, in the
     * order they are given in (the newest first, as [keys] lists them), so a device with no hearts gets the same order back. Returns how many
     * were new (and are kept: when there are too many, the oldest are the first to go).
     */
    fun addAll(keys: List<String>): Int {
        val fresh = ArrayList<String>()
        val seen = HashSet<String>()
        for (k in keys) if (writable(k) && k !in set && seen.add(k)) fresh.add(k)
        if (fresh.isEmpty()) return 0
        order.addAll(0, fresh.asReversed())
        set.addAll(fresh)
        while (order.size > max) set.remove(order.removeAt(0))
        save()
        return fresh.count { it in set }
    }

    /**
     * Gives the hearts of renamed files their new keys ([changes] maps an old key to the new one), each at the place it had. When both keys of a
     * file were marked the heart stays once. Returns how many hearts were moved.
     */
    fun rekey(changes: Map<String, String>): Int {
        var moved = 0
        val next = ArrayList<String>(order.size)
        val seen = HashSet<String>()
        for (k in order) {
            val n = changes[k] ?: k
            if (n != k) moved++
            if (writable(n) && seen.add(n)) next.add(n)
        }
        if (moved == 0) return 0
        order.clear()
        order.addAll(next)
        set.clear()
        set.addAll(next)
        save()
        return moved
    }

    /** Puts a heart on the song, or takes it off. Returns whether the song has a heart now. */
    fun toggle(key: String): Boolean {
        if (has(key)) {
            remove(key)
            return false
        }
        add(key)
        return has(key)
    }

    private fun save() {
        store.put(KEY, order.joinToString("\n"))
    }

    companion object {
        const val KEY = "favourites"
        const val MAX = 5000
    }
}

/** One song in the history: its key (see [songKey]) and when it was played last, in milliseconds. */
data class HistoryEntry(val key: String, val time: Long)

/**
 * The songs played lately, the latest first, each song once (playing it again puts it at the top). Only the [MAX] latest are kept.
 * One entry per line, the latest first: `time TAB key`. The order of the lines is what counts, not the times, so that a clock
 * that was set back never shuffles the list; the time is only told to the screen.
 */
class History(
    private val store: TextStore,
    private val max: Int = MAX,
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    private val list = ArrayList<HistoryEntry>()

    init {
        val seen = HashSet<String>()
        for (line in (store.get(KEY) ?: "").split('\n')) {
            val f = line.split('\t', limit = 2)
            if (f.size == 2 && writable(f[1]) && seen.add(f[1])) list.add(HistoryEntry(f[1], f[0].toLongOrNull() ?: 0L))
        }
        while (list.size > max) list.removeAt(list.size - 1)
    }

    /** The songs played lately, the latest first. */
    fun entries(): List<HistoryEntry> = list.toList()

    val isEmpty: Boolean get() = list.isEmpty()

    /** Notes that a song was played just now. */
    fun add(key: String) {
        if (!writable(key)) return
        list.removeAll { it.key == key }
        list.add(0, HistoryEntry(key, now()))
        while (list.size > max) list.removeAt(list.size - 1)
        save()
    }

    fun remove(key: String) {
        if (list.removeAll { it.key == key }) save()
    }

    /** Gives the songs of renamed files their new keys ([changes] maps an old key to the new one), each at the place it had; a song that is there twice stays once. */
    fun rekey(changes: Map<String, String>): Int {
        var moved = 0
        val next = ArrayList<HistoryEntry>(list.size)
        val seen = HashSet<String>()
        for (e in list) {
            val n = changes[e.key] ?: e.key
            if (n != e.key) moved++
            if (writable(n) && seen.add(n)) next.add(if (n == e.key) e else HistoryEntry(n, e.time))
        }
        if (moved == 0) return 0
        list.clear()
        list.addAll(next)
        save()
        return moved
    }

    fun clear() {
        if (list.isEmpty()) return
        list.clear()
        save()
    }

    private fun save() {
        store.put(KEY, list.joinToString("\n") { "${it.time}\t${it.key}" })
    }

    companion object {
        const val KEY = "history"
        const val MAX = 300
    }
}

/** A number for a text (FNV-1a over its characters): what [LengthFixes] knows a song by, so that its lines stay short. */
internal fun textHash(s: String): Long {
    var h = -3750763034362895579L
    for (ch in s) h = (h xor ch.code.toLong()) * 1099511628211L
    return h
}

/**
 * What was found out about the length of the MP3 files. The media store gives some of them a length that is longer than they play (a file that was
 * cut after its header was written still says the old length), and the player, which knows better, shows the true one; so the list and the player
 * told two different times for one song. Each file is looked at once (see [repairedLengthMs]) and the answer is kept under its key and its size:
 * a file that has changed since is looked at again. A line is `hash TAB size TAB length`, the hash in hexadecimal, the length in milliseconds and 0
 * for a file whose length is right.
 */
class LengthFixes(private val store: TextStore) {
    private class Entry(val size: Long, val ms: Long)

    private val entries = HashMap<Long, Entry>()
    private var dirty = false

    init {
        for (line in (store.get(KEY) ?: "").split('\n')) {
            val f = line.split('\t')
            if (f.size != 3) continue
            val h = try {
                java.lang.Long.parseUnsignedLong(f[0], 16)
            } catch (e: NumberFormatException) {
                continue
            }
            val size = f[1].toLongOrNull() ?: continue
            val ms = f[2].toLongOrNull() ?: continue
            if (size >= 0L && ms >= 0L) entries[h] = Entry(size, ms)
        }
    }

    /** True when the file was looked at already (and has not changed since). */
    @Synchronized
    fun known(song: Song): Boolean {
        val e = entries[textHash(song.key)]
        return e != null && e.size == song.size
    }

    /** The true length of the song in milliseconds when the media store's is wrong, else null. */
    @Synchronized
    fun lengthOf(song: Song): Long? {
        val e = entries[textHash(song.key)] ?: return null
        return if (e.size == song.size && e.ms > 0L) e.ms else null
    }

    /**
     * Notes what the look at the file found: [ms] is the true length when the media store's is wrong, and 0 when it is right. Returns true when
     * the length that the song is shown with is not the same as before.
     */
    @Synchronized
    fun record(song: Song, ms: Long): Boolean {
        val before = lengthOf(song)
        entries[textHash(song.key)] = Entry(song.size, ms.coerceAtLeast(0L))
        dirty = true
        return before != lengthOf(song)
    }

    /** [songs] with the lengths that were found for them; the same list when none of them needs one. */
    @Synchronized
    fun apply(songs: List<Song>): List<Song> {
        if (entries.isEmpty()) return songs
        var changed = false
        val out = ArrayList<Song>(songs.size)
        for (s in songs) {
            val ms = lengthOf(s)
            if (ms != null && ms != s.durationMs) {
                out.add(s.withDuration(ms))
                changed = true
            } else {
                out.add(s)
            }
        }
        return if (changed) out else songs
    }

    /** Forgets the files that are not in [songs] any more (nothing is forgotten when there are no songs: the scan may have failed). */
    @Synchronized
    fun retain(songs: List<Song>) {
        if (songs.isEmpty()) return
        val keep = HashSet<Long>()
        for (s in songs) keep.add(textHash(s.key))
        if (entries.keys.retainAll(keep)) dirty = true
    }

    @Synchronized
    fun save() {
        if (!dirty) return
        store.put(KEY, entries.entries.joinToString("\n") { (h, e) -> java.lang.Long.toHexString(h) + "\t" + e.size + "\t" + e.ms })
        dirty = false
    }

    companion object {
        const val KEY = "lengths"
    }
}
