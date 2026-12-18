package app.fileviewer

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/**
 * The timer of sleep on the player of the service: after the time the person chose, or at the end of the song that plays, the music stops. The
 * arithmetic is in SleepLogic.kt; this is what it does to the player: it looks at the clock (every second, oftener while the music fades out), turns
 * the volume of the player down in the last seconds, and pauses. The end of a song is left to the player itself (it pauses at the end of a media item).
 * One timer for the whole app, and it goes with the player: when the service ends, so does the timer. Everything here runs on the main thread.
 */
@OptIn(UnstableApi::class)
object SleepTimer {
    private val state = SleepState { SystemClock.elapsedRealtime() }
    private val handler = Handler(Looper.getMainLooper())
    private var player: ExoPlayer? = null

    /** True while the volume of the player is turned down by the timer, so that it is put back whatever happens to the timer. */
    private var faded = false

    /** What the timer is set to, and how long a running timer still has to go; the screens read these. */
    var kind by mutableStateOf(SleepKind.OFF)
        private set
    var remainingMs by mutableLongStateOf(0L)
        private set

    private val tick = Runnable { step() }

    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // The player stopped at the end of the song, as it was asked to.
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && state.kind == SleepKind.END_OF_SONG) {
                finishEndOfSong()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // The last song of the queue has ended: there is nothing left to stop.
            if (playbackState == Player.STATE_ENDED && state.kind == SleepKind.END_OF_SONG) finishEndOfSong()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            // The song went over into the next one (or began again) without the player stopping: it is stopped here, the first moment of the next
            // song may be heard.
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION && state.kind == SleepKind.END_OF_SONG) {
                player?.pause()
                finishEndOfSong()
            }
        }
    }

    /** The service has its player: the timer works on it from now on. */
    fun attach(p: ExoPlayer) {
        detach()
        player = p
        p.addListener(listener)
    }

    /** The player is going away: a timer that was running ends with it. */
    fun detach() {
        cancel()
        player?.removeListener(listener)
        player = null
    }

    /** Whether there is a player that a timer could stop. */
    val available: Boolean get() = player != null

    fun startTimer(minutes: Int) {
        if (player == null) return
        undoEffects()
        state.startTimer(minutes)
        reschedule()
    }

    /** Makes a running timer longer; with none running it starts one of that length. */
    fun addMinutes(minutes: Int) {
        if (player == null) return
        if (state.kind != SleepKind.TIMER) undoEffects()
        state.addMinutes(minutes)
        // More time may have brought the music out of the fade: the volume is looked at again at once.
        step()
    }

    fun startEndOfSong() {
        val p = player ?: return
        undoEffects()
        state.startEndOfSong()
        p.setPauseAtEndOfMediaItems(true)
        publish()
    }

    fun cancel() {
        handler.removeCallbacks(tick)
        undoEffects()
        state.cancel()
        publish()
    }

    /** Puts back what the timer did to the player: the volume, and the pause at the end of a song. */
    private fun undoEffects() {
        handler.removeCallbacks(tick)
        val p = player ?: return
        if (state.kind == SleepKind.END_OF_SONG) p.setPauseAtEndOfMediaItems(false)
        if (faded) {
            p.volume = 1f
            faded = false
        }
    }

    private fun finishEndOfSong() {
        player?.setPauseAtEndOfMediaItems(false)
        state.cancel()
        publish()
    }

    private fun publish() {
        kind = state.kind
        remainingMs = state.remainingMs()
    }

    private fun reschedule() {
        handler.removeCallbacks(tick)
        publish()
        if (state.kind == SleepKind.TIMER) handler.postDelayed(tick, sleepTickDelay(state.remainingMs()))
    }

    private fun step() {
        val p = player
        if (p == null) {
            cancel()
            return
        }
        val now = state.step()
        if (now.stop) {
            handler.removeCallbacks(tick)
            p.pause()
            // The music is paused: the volume can go back to what it was.
            if (faded) {
                p.volume = 1f
                faded = false
            }
            publish()
            return
        }
        if (now.gain < 1f) {
            p.volume = now.gain
            faded = true
        } else if (faded) {
            p.volume = 1f
            faded = false
        }
        reschedule()
    }
}
