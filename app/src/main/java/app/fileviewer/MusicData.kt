package app.fileviewer

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The music of the device as the screens see it: the library read from the media store, the songs with a heart, the songs played lately.
 * There is one of it for the whole run of the app, so the music tab opens with the library already there. It is used on the main thread;
 * the media store is read and the library is built on other threads, and what comes of that is published here as Compose state.
 */
@Stable
class MusicData private constructor(private val app: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** One reading or building at a time, so that a slow scan and a quick change of the shortest length cannot publish out of turn. */
    private val lock = Mutex()
    private val store = musicStore(app)
    private val favourites = Favourites(store)
    private val history = History(store)
    private val lists = Playlists(store)

    /** What was found about the true length of the MP3 files (see [LengthFixes]); it has a preferences file of its own, read when it is first needed. */
    private val fixes by lazy { LengthFixes(PrefsStore(app.getSharedPreferences("lengths", Context.MODE_PRIVATE))) }
    private var looking = false

    /** The library without the audio that is shorter than the chosen length. It is [Library.EMPTY] until the first scan has finished. */
    var library by mutableStateOf(Library.EMPTY)
        private set

    /** True once a scan has finished: before that "no music" cannot be said yet. */
    var loaded by mutableStateOf(false)
        private set

    /** True while the media store is being read. */
    var scanning by mutableStateOf(false)
        private set

    /** The keys (see [songKey]) of the songs with a heart, the one marked last first; every row of a list asks this. */
    var hearts by mutableStateOf<Set<String>>(favourites.keys().toSet())
        private set

    /** The songs played lately, the latest first. */
    var played by mutableStateOf(history.entries())
        private set

    /** The lists of songs that the person made, in the order of their names. They hold the keys of songs (see [songKey]); the library tells which of them are there. */
    var playlists by mutableStateOf(lists.all())
        private set

    /** Everything that the media store gave at the last scan, before the short audio was left out. */
    private var raw: List<Song>? = null

    /** The shortest length (in seconds) the library was built for, and the one that is wanted now. */
    private var builtFor = -1
    private var wanted = DEFAULT_MIN_SECONDS
    private var scannedAt = 0L

    /**
     * Reads the media store and builds the library again. Nothing happens when a scan is going on, or when the library was read less
     * than [maxAgeMs] milliseconds ago. The songs that are shown stay where they are until the new library is ready.
     */
    fun scan(maxAgeMs: Long = 0L) {
        if (scanning) return
        if (loaded && SystemClock.elapsedRealtime() - scannedAt < maxAgeMs) return
        scanning = true
        scope.launch {
            try {
                lock.withLock {
                    val songs = withContext(Dispatchers.IO) { scanMusic(app) }
                    raw = songs
                    build(songs)
                    scannedAt = SystemClock.elapsedRealtime()
                }
            } finally {
                scanning = false
            }
            lookAtLengths()
        }
    }

    /**
     * Looks at the MP3 files that have not been looked at yet (one by one, on another thread) for a length that the media store gets wrong; when it
     * finds one, the library is built again with the true length. A file is looked at once: what was found is kept.
     */
    private fun lookAtLengths() {
        if (looking) return
        val songs = raw ?: return
        looking = true
        scope.launch {
            try {
                val found = withContext(Dispatchers.IO) {
                    var any = false
                    for (song in songs) {
                        if (!isMp3(song) || fixes.known(song)) continue
                        val ms = lookAtLength(app, song) ?: continue
                        if (fixes.record(song, ms)) any = true
                    }
                    fixes.retain(songs)
                    fixes.save()
                    any
                }
                if (found) {
                    lock.withLock {
                        val again = raw
                        if (again != null) build(again)
                    }
                }
            } finally {
                looking = false
            }
        }
    }

    /** Leaves out the audio shorter than [seconds] (and brings the rest back) without reading the media store again. */
    fun limit(seconds: Int) {
        if (seconds == wanted) return
        wanted = seconds
        scope.launch {
            lock.withLock {
                val songs = raw
                if (songs != null && builtFor != wanted) build(songs)
            }
        }
    }

    private suspend fun build(songs: List<Song>) {
        val seconds = wanted
        val built = withContext(Dispatchers.Default) {
            buildLibrary(fixes.apply(songs).filter { it.durationMs >= seconds * 1000L })
        }
        builtFor = seconds
        // A library that holds just what the one on the screen holds is left where it is: nothing would change for the person, but every list
        // would be put together again (and a list that is torn down and built in the same moment is where the layout of the screen has stopped).
        if (!sameSongs(library.songs, built.songs)) library = built
        loaded = true
    }

    fun isHeart(song: Song): Boolean = song.key in hearts

    /** Puts a heart on the song, or takes it off. */
    fun toggleHeart(song: Song) {
        favourites.toggle(song.key)
        hearts = favourites.keys().toSet()
    }

    /** The songs with a heart that the library has, the one marked last first. */
    fun favouriteSongs(): List<Song> {
        val lib = library
        return hearts.mapNotNull { lib.songByKey(it) }
    }

    /** Notes that the song was played just now. */
    fun notePlayed(song: Song) {
        history.add(song.key)
        played = history.entries()
    }

    fun clearHistory() {
        history.clear()
        played = history.entries()
    }

    /** The songs played lately that the library has, the latest first, each with the time it was played. */
    fun playedSongs(): List<Pair<Song, Long>> {
        val lib = library
        return played.mapNotNull { e -> lib.songByKey(e.key)?.let { Pair(it, e.time) } }
    }

    // ---- the lists of songs

    private fun listsChanged() {
        playlists = lists.all()
    }

    fun playlist(id: String): UserPlaylist? = playlists.firstOrNull { it.id == id }

    /** The ids of the lists that have [song]. */
    fun playlistsWith(song: Song): Set<String> = lists.containing(song.key).toSet()

    /** Makes a list called [name] with [songs] in it; null when it cannot be made (no name, or too many lists). */
    fun createPlaylist(name: String, songs: List<Song>): UserPlaylist? {
        val made = lists.create(name, songs.map { it.key })
        if (made != null) listsChanged()
        return made
    }

    fun renamePlaylist(id: String, name: String) {
        if (lists.rename(id, name)) listsChanged()
    }

    fun deletePlaylist(id: String) {
        if (lists.delete(id)) listsChanged()
    }

    /** Puts [songs] at the end of the list; returns how many of them were new to it. */
    fun addToPlaylist(id: String, songs: List<Song>): Int {
        val added = lists.add(id, songs.map { it.key })
        if (added > 0) listsChanged()
        return added
    }

    fun removeFromPlaylist(id: String, keys: Collection<String>) {
        if (lists.removeAll(id, keys) > 0) listsChanged()
    }

    fun moveInPlaylist(id: String, from: Int, to: Int) {
        if (lists.move(id, from, to)) listsChanged()
    }

    // ---- renamed files

    /**
     * Notes that files were renamed. What the person marked or made under the old keys (hearts, history, playlists, the words given for a song) follows to
     * the new ones; [changes] maps an old key (see [songKey]) to the new one. The library is read again by the screen that renamed.
     */
    fun rekey(changes: Map<String, String>) {
        if (changes.isEmpty()) return
        if (favourites.rekey(changes) > 0) hearts = favourites.keys().toSet()
        if (history.rekey(changes) > 0) played = history.entries()
        if (lists.rekey(changes) > 0) listsChanged()
        for ((from, to) in changes) moveAttachedLyrics(app, from, to)
    }

    // ---- the backup

    /** The lists of songs as a backup holds them. */
    fun backupPlaylists(): List<UserPlaylist> = lists.all()

    /** The keys of the songs with a heart, the one marked last first, as a backup holds them. */
    fun backupHearts(): List<String> = favourites.keys()

    /** Brings in the lists and the hearts of a backup; what is here already stays (see [Playlists.merge] and [Favourites.addAll]). */
    fun restore(playlists: List<UserPlaylist>, hearts: List<String>): MusicRestore {
        val merged = lists.merge(playlists)
        if (!merged.nothing) listsChanged()
        val added = favourites.addAll(hearts)
        if (added > 0) this.hearts = favourites.keys().toSet()
        return MusicRestore(merged, added)
    }

    companion object {
        @Volatile
        private var instance: MusicData? = null

        /** The one [MusicData] of the app. */
        fun of(ctx: Context): MusicData =
            instance ?: synchronized(this) { instance ?: MusicData(ctx.applicationContext).also { instance = it } }
    }
}
