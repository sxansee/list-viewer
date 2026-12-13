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
private fun writable(key: String): Boolean = key.isNotBlank() && key.none { it == '\n' || it == '\r' || it == '\t' }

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
