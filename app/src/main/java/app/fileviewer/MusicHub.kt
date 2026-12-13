package app.fileviewer

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import kotlin.random.Random

/** How long the screen waits for the service to start before it says that the music cannot be played. */
private const val START_WAIT_MS = 4000L

/** How long a song has to play before it counts as played, and goes into the history. */
private const val COUNT_AFTER_MS = 5000L

private fun repeatOf(mode: Int): Repeat = when (mode) {
    Player.REPEAT_MODE_ALL -> Repeat.ALL
    Player.REPEAT_MODE_ONE -> Repeat.ONE
    else -> Repeat.OFF
}

private fun modeOf(repeat: Repeat): Int = when (repeat) {
    Repeat.OFF -> Player.REPEAT_MODE_OFF
    Repeat.ALL -> Player.REPEAT_MODE_ALL
    Repeat.ONE -> Player.REPEAT_MODE_ONE
}

private fun clean(c: CharSequence?): String? = c?.toString()?.trim()?.takeIf { it.isNotEmpty() }

/**
 * What the music tab and the player screens use to play the library. The music is played by the player of [PlaybackService], the same one that
 * plays the files of the list, so it goes on with the screen off and has its controls in the notification. The hub follows that player
 * (through [PlaybackLink]) and shows what it does as Compose state; it starts it when a song is chosen, and puts the queue, the shuffle and the
 * repeat in it. It is used on the main thread. Where the person left the shuffle and the repeat is kept in [settings].
 */
@Stable
class MusicHub(private val app: Context, private val data: MusicData, private val settings: Settings) {
    /** The player of the service while there is one. */
    var player by mutableStateOf<Player?>(null)
        private set

    /** How many songs are queued. */
    var count by mutableIntStateOf(0)
        private set

    /** The address of the song that is playing (it is also its id in the queue), or null when nothing is queued. */
    var mediaId by mutableStateOf<String?>(null)
        private set

    /** What the player knows about the song that is playing: the tags the library gave, then what the file itself says. */
    var title by mutableStateOf<String?>(null)
        private set
    var artist by mutableStateOf<String?>(null)
        private set

    /** The picture inside the file of the song that is playing, when the player has read it. */
    var art by mutableStateOf<ByteArray?>(null)
        private set

    /** True when the main button is to show "play" (paused, not started or at the end), false when it is to show "pause". */
    var showPlay by mutableStateOf(true)
        private set
    var hasNext by mutableStateOf(false)
        private set
    var shuffle by mutableStateOf(false)
        private set
    var repeat by mutableStateOf(Repeat.OFF)
        private set

    /** Goes up whenever the queue or the order it plays in changes, so that a screen that lists it knows to read it again. */
    var revision by mutableIntStateOf(0)
        private set

    /** True while something is queued: the mini player is shown for as long as this holds. */
    val active: Boolean get() = player != null && count > 0

    /** The song of the library that is playing, or null (nothing plays, or the song is not in the library). */
    fun currentSong(): Song? {
        val id = mediaId ?: return null
        return data.library.songByUri(id)
    }

    /**
     * True while the viewer of a file is on the screen: its audio screen may be playing something through the same player and looks after
     * its failures itself, so the hub leaves them to it. Set by the screen that knows (see [App]).
     */
    var viewerOpen = false

    private val handler = Handler(Looper.getMainLooper())
    private var pending: ((Player) -> Unit)? = null
    private var counted: String? = null
    private var timerFor: String? = null
    private var failures = 0

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            refresh(player)
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED
                )
            ) {
                revision++
            }
            watchPlaying(player, events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION))
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) failures = 0
        }

        override fun onPlayerError(error: PlaybackException) {
            val p = player ?: return
            if (viewerOpen) return
            // A song that cannot be played (the file is gone, or it is broken) is passed over; when they all fail, the person is told.
            failures++
            if (failures <= p.mediaItemCount && p.hasNextMediaItem()) {
                p.seekToNextMediaItem()
                p.prepare()
                p.play()
            } else {
                toast(app, R.string.music_cannot_play)
            }
        }
    }

    private val link: (Player?) -> Unit = { p -> follow(p) }

    private val ready: (Player) -> Unit = { p ->
        handler.removeCallbacks(giveUp)
        val job = pending
        pending = null
        if (job != null) job(p)
    }

    private val giveUp = Runnable {
        PlaybackLink.cancel(ready)
        pending = null
        toast(app, R.string.music_cannot_play)
    }

    private val countPlay = Runnable {
        timerFor = null
        val id = mediaId
        if (id != null && player?.isPlaying == true) {
            counted = id
            val song = data.library.songByUri(id)
            if (song != null) data.notePlayed(song)
        }
    }

    /** Starts following the player of the service (the one that is there now, and any that comes later). */
    fun connect() {
        PlaybackLink.watch(link)
    }

    /** Stops following. The music is not touched: it goes on in the service. */
    fun disconnect() {
        PlaybackLink.unwatch(link)
        PlaybackLink.cancel(ready)
        pending = null
        handler.removeCallbacks(giveUp)
        handler.removeCallbacks(countPlay)
        timerFor = null
        follow(null)
    }

    private fun follow(p: Player?) {
        val old = player
        if (old !== p) {
            old?.removeListener(listener)
            player = p
            p?.addListener(listener)
            revision++
        }
        refresh(p)
        watchPlaying(p, old !== p)
    }

    private fun refresh(p: Player?) {
        if (p == null || p.mediaItemCount == 0) {
            count = 0
            mediaId = null
            title = null
            artist = null
            art = null
            showPlay = true
            hasNext = false
            return
        }
        count = p.mediaItemCount
        mediaId = p.currentMediaItem?.mediaId?.takeIf { it.isNotEmpty() }
        val m = p.mediaMetadata
        title = clean(m.title)
        artist = clean(m.artist) ?: clean(m.albumArtist)
        art = m.artworkData
        val state = p.playbackState
        showPlay = !p.playWhenReady || state == Player.STATE_IDLE || state == Player.STATE_ENDED
        shuffle = p.shuffleModeEnabled
        repeat = repeatOf(p.repeatMode)
        hasNext = p.hasNextMediaItem()
    }

    /**
     * Counts a song as played once it has been playing for a few seconds in a row: a song that is skipped at once is not in the history.
     * [newItem] is true when the player has just moved to a song (or the same one again).
     */
    private fun watchPlaying(p: Player?, newItem: Boolean) {
        if (newItem) {
            counted = null
            timerFor = null
            handler.removeCallbacks(countPlay)
        }
        val id = mediaId
        val playing = p != null && p.isPlaying && id != null && id != counted
        if (!playing) {
            handler.removeCallbacks(countPlay)
            timerFor = null
        } else if (timerFor != id) {
            handler.removeCallbacks(countPlay)
            timerFor = id
            handler.postDelayed(countPlay, COUNT_AFTER_MS)
        }
    }

    // ---- starting the music

    /** Runs [job] with the player of the service, starting the service first when it is not running. */
    private fun withService(job: (Player) -> Unit) {
        val p = PlaybackLink.player
        if (p != null) {
            job(p)
            return
        }
        pending = job
        PlaybackLink.cancel(ready)
        PlaybackLink.whenReady(ready)
        handler.removeCallbacks(giveUp)
        handler.postDelayed(giveUp, START_WAIT_MS)
        try {
            app.startService(Intent(app, PlaybackService::class.java))
        } catch (e: Exception) {
            // The system does not let the service start now.
            handler.removeCallbacks(giveUp)
            PlaybackLink.cancel(ready)
            pending = null
            toast(app, R.string.music_cannot_play)
        }
    }

    private fun start(plan: QueuePlan, shuffled: Boolean) {
        if (plan.songs.isEmpty()) return
        val items = plan.songs.map { mediaItemOf(it) }
        val mode = modeOf(settings.musicRepeat)
        withService { p ->
            p.shuffleModeEnabled = false
            p.repeatMode = mode
            p.setMediaItems(items, plan.start, 0L)
            if (shuffled) shuffleFrom(p, items.size, plan.start)
            p.shuffleModeEnabled = shuffled
            p.prepare()
            p.play()
        }
    }

    /** Plays [source] from the song at [tapped], with the shuffle and the repeat the person has chosen. */
    fun play(source: List<Song>, tapped: Int) {
        if (source.isEmpty()) return
        val shuffled = settings.musicShuffle
        val plan = if (shuffled) planSample(source, Random.Default, MAX_QUEUE, tapped) else planQueue(source, tapped)
        start(plan, shuffled)
    }

    /** Plays [source] from its first song, in order. */
    fun playInOrder(source: List<Song>) {
        if (source.isEmpty()) return
        settings.updateMusicShuffle(false)
        start(planQueue(source, 0), false)
    }

    /** Plays [source] in random order. */
    fun playShuffled(source: List<Song>) {
        if (source.isEmpty()) return
        settings.updateMusicShuffle(true)
        start(planSample(source, Random.Default, MAX_QUEUE), true)
    }

    /** Gives [p] an order of play for its [count] songs in which the one at [first] comes first and the others follow in random order. */
    @OptIn(UnstableApi::class)
    private fun shuffleFrom(p: Player, count: Int, first: Int) {
        val exo = p as? ExoPlayer ?: return
        exo.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(shuffleOrder(count, first, Random.Default), Random.nextLong()))
    }

    // ---- the queue

    /** The positions of the queue in the order they are played, from the first to the last, each once. */
    fun playOrder(): IntArray {
        val p = player ?: return IntArray(0)
        return orderOf(p)
    }

    private fun orderOf(p: Player): IntArray {
        val t = p.currentTimeline
        val n = t.windowCount
        if (n == 0) return IntArray(0)
        val shuffled = p.shuffleModeEnabled
        val out = IntArray(n)
        var i = t.getFirstWindowIndex(shuffled)
        var k = 0
        while (i != C.INDEX_UNSET && k < n) {
            out[k++] = i
            i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, shuffled)
        }
        return if (k == n) out else out.copyOf(k)
    }

    /** Queues [song] to be played right after the one that is playing. With nothing queued it starts playing. */
    fun playNext(song: Song) = enqueue(song, true)

    /** Queues [song] at the end. With nothing queued it starts playing. */
    fun addToQueue(song: Song) = enqueue(song, false)

    @OptIn(UnstableApi::class)
    private fun enqueue(song: Song, next: Boolean) {
        val p = PlaybackLink.player
        if (p == null || p.mediaItemCount == 0) {
            start(QueuePlan(listOf(song), 0), false)
            return
        }
        val item = mediaItemOf(song)
        val old = p.mediaItemCount
        if (!p.shuffleModeEnabled) {
            p.addMediaItem(if (next) p.currentMediaItemIndex + 1 else old, item)
            return
        }
        // A shuffled queue plays in an order of its own, in which a new song would land anywhere: it is put where it was asked for.
        val before = orderOf(p)
        p.addMediaItem(old, item)
        val exo = p as? ExoPlayer ?: return
        val after: Int? = if (next) p.currentMediaItemIndex else null
        exo.setShuffleOrder(ShuffleOrder.DefaultShuffleOrder(placeInOrder(before, old, after), Random.nextLong()))
    }

    /** Jumps to the song at [index] of the queue and plays it. */
    fun jumpTo(index: Int) {
        val p = PlaybackLink.player ?: return
        if (index !in 0 until p.mediaItemCount) return
        p.seekTo(index, 0L)
        p.play()
    }

    /** Takes the song at [index] out of the queue. */
    fun removeAt(index: Int) {
        val p = PlaybackLink.player ?: return
        if (index !in 0 until p.mediaItemCount) return
        p.removeMediaItem(index)
        // Nothing is left to play: the service has no more to do.
        if (p.mediaItemCount == 0) stop()
    }

    // ---- the controls

    fun togglePlay() {
        val p = PlaybackLink.player ?: return
        val state = p.playbackState
        val showsPlay = !p.playWhenReady || state == Player.STATE_IDLE || state == Player.STATE_ENDED
        if (!showsPlay) {
            p.pause()
            return
        }
        if (state == Player.STATE_IDLE) p.prepare()
        // The queue has been played through: it starts again from its first song.
        if (state == Player.STATE_ENDED) p.seekToDefaultPosition(p.currentTimeline.getFirstWindowIndex(p.shuffleModeEnabled))
        p.play()
    }

    fun next() {
        PlaybackLink.player?.seekToNextMediaItem()
    }

    /** Back to the start of the song when it has been playing for a while, else to the song before it. */
    fun previous() {
        PlaybackLink.player?.seekToPrevious()
    }

    fun toggleShuffle() {
        val p = PlaybackLink.player ?: return
        val on = !p.shuffleModeEnabled
        if (on && p.mediaItemCount > 1) shuffleFrom(p, p.mediaItemCount, p.currentMediaItemIndex)
        p.shuffleModeEnabled = on
        settings.updateMusicShuffle(on)
    }

    fun cycleRepeat() {
        val p = PlaybackLink.player ?: return
        val next = repeatOf(p.repeatMode).next()
        p.repeatMode = modeOf(next)
        settings.updateMusicRepeat(next)
    }

    /** Ends the playback: the player is let go and the service stops, and with it the notification. */
    fun stop() {
        val p = PlaybackLink.player
        handler.removeCallbacks(countPlay)
        timerFor = null
        p?.pause()
        PlaybackLink.detach()
        try {
            app.stopService(Intent(app, PlaybackService::class.java))
        } catch (e: Exception) {
            // Nothing more can be done: the service ends itself when the app is closed.
        }
    }
}
