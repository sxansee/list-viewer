package app.fileviewer

import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/**
 * The effects on the sound of the player of the service: an equalizer, a bass boost and a surround effect. They are the effects of the system, laid on
 * the audio session of the player, so they work for every song and every file the service plays. A phone may lack any of them, or refuse to make them;
 * then the screen says so and the music plays as it is. What the person set is in SoundLogic.kt (with the way the five bands of the screen are laid on
 * the bands of the phone); here it is kept and given to the effects. One set of effects for the whole app; everything here runs on the main thread.
 */
@OptIn(UnstableApi::class)
object SoundFx {
    private var store: TextStore? = null
    private var player: ExoPlayer? = null
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null

    /** What the person set; the screen reads it, and changes it with [update]. */
    var settings by mutableStateOf(SoundSettings())
        private set

    /** What the phone has: the screen shows only what can work. */
    var hasEqualizer by mutableStateOf(false)
        private set
    var hasBass by mutableStateOf(false)
        private set
    var hasSurround by mutableStateOf(false)
        private set

    private val listener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            makeEffects(audioSessionId)
        }
    }

    /** Reads what was set before. It is safe to call again; only the first call reads. */
    fun load(ctx: Context) {
        if (store != null) return
        val s = PrefsStore(ctx.applicationContext.getSharedPreferences("sound", Context.MODE_PRIVATE))
        store = s
        settings = loadSound(s)
    }

    /** The service has its player: the effects are laid on its audio session. */
    fun attach(ctx: Context, p: ExoPlayer) {
        load(ctx)
        release()
        player = p
        p.addListener(listener)
        makeEffects(p.audioSessionId)
    }

    /** The player is going away. */
    fun release() {
        player?.removeListener(listener)
        player = null
        dropEffects()
    }

    /** Takes [next] as the settings: keeps them and gives them to the effects. */
    fun update(next: SoundSettings) {
        if (next == settings) return
        settings = next
        store?.let { saveSound(it, next) }
        apply()
    }

    private fun makeEffects(session: Int) {
        dropEffects()
        // An audio session that is not set (zero) or not known cannot carry effects.
        if (session <= 0) return
        equalizer = try {
            Equalizer(0, session)
        } catch (e: Exception) {
            null
        }
        bassBoost = try {
            BassBoost(0, session)
        } catch (e: Exception) {
            null
        }
        virtualizer = try {
            Virtualizer(0, session)
        } catch (e: Exception) {
            null
        }
        hasEqualizer = equalizer != null
        hasBass = try {
            bassBoost?.strengthSupported == true
        } catch (e: Exception) {
            false
        }
        hasSurround = try {
            virtualizer?.strengthSupported == true
        } catch (e: Exception) {
            false
        }
        apply()
    }

    private fun dropEffects() {
        try {
            equalizer?.release()
        } catch (e: Exception) {
            // Nothing more to give back.
        }
        try {
            bassBoost?.release()
        } catch (e: Exception) {
            // Nothing more to give back.
        }
        try {
            virtualizer?.release()
        } catch (e: Exception) {
            // Nothing more to give back.
        }
        equalizer = null
        bassBoost = null
        virtualizer = null
        hasEqualizer = false
        hasBass = false
        hasSurround = false
    }

    /** Gives the settings to the effects. An effect that refuses is left alone: the sound is not worth a crash. */
    private fun apply() {
        val s = settings
        equalizer?.let { eq ->
            try {
                val range = eq.bandLevelRange
                val bands = eq.numberOfBands.toInt()
                // The phone says the centre of a band in thousandths of a hertz.
                val centers = List(bands) { b -> eq.getCenterFreq(b.toShort()) / 1000 }
                val levels = eqLevelsMb(s.gains, centers, range[0].toInt(), range[1].toInt())
                for (b in 0 until bands) eq.setBandLevel(b.toShort(), levels[b].toShort())
                eq.setEnabled(s.enabled)
            } catch (e: Exception) {
                // Left as it is.
            }
        }
        bassBoost?.let { bb ->
            try {
                if (bb.strengthSupported) bb.setStrength(s.bass.toShort())
                bb.setEnabled(s.enabled && s.bass > 0)
            } catch (e: Exception) {
                // Left as it is.
            }
        }
        virtualizer?.let { v ->
            try {
                if (v.strengthSupported) v.setStrength(s.surround.toShort())
                v.setEnabled(s.enabled && s.surround > 0)
            } catch (e: Exception) {
                // Left as it is.
            }
        }
    }
}
