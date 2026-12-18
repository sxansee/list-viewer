package app.fileviewer

import java.util.Locale
import kotlin.math.ln
import kotlin.math.roundToInt

/*
 * The sound settings: an equalizer, a bass boost and a surround effect. The equalizer of a phone has a number of bands that differs from phone to
 * phone, so the person works with five bands of the same frequencies everywhere, and the levels are laid on the bands of the phone by interpolation.
 * Here are the presets, that interpolation and the text the settings are kept in; the effects of Android themselves are in SoundFx.kt. Like the rest of the
 * logic of the music part this knows nothing about Android, so the tests run it directly.
 */

/** The centres of the five bands the person sees, in hertz. They are those of the equalizer that most phones have. */
val EQ_REF_HZ: List<Int> = listOf(60, 230, 910, 3600, 14000)

/** How far a band can be moved, up or down, in decibels. */
const val EQ_RANGE_DB = 10f

/** The strength of the bass boost and of the surround effect goes from nothing to this. */
const val EFFECT_MAX = 1000

/** The id of the levels that the person set by hand. */
const val EQ_CUSTOM = "custom"

/** The id of the preset that changes nothing. */
const val EQ_FLAT = "flat"

/** A set of levels with a name that the screen knows by [id]: one level in decibels for each of the [EQ_REF_HZ]. */
class EqPreset(val id: String, val gains: List<Float>)

val EQ_PRESETS: List<EqPreset> = listOf(
    EqPreset(EQ_FLAT, listOf(0f, 0f, 0f, 0f, 0f)),
    EqPreset("bass", listOf(5f, 3f, 0f, 0f, 0f)),
    EqPreset("bass_cut", listOf(-5f, -3f, 0f, 0f, 0f)),
    EqPreset("treble", listOf(0f, 0f, 0f, 3f, 5f)),
    EqPreset("vocal", listOf(-2f, 0f, 3f, 3f, 1f)),
    EqPreset("rock", listOf(4f, 2f, -1f, 3f, 4f)),
    EqPreset("pop", listOf(-1f, 2f, 5f, 1f, -2f)),
    EqPreset("jazz", listOf(4f, 2f, -2f, 2f, 5f)),
    EqPreset("classical", listOf(5f, 3f, -2f, 4f, 4f)),
    EqPreset("dance", listOf(6f, 0f, 2f, 4f, 1f)),
    EqPreset("hiphop", listOf(5f, 3f, 0f, 1f, 3f)),
    EqPreset("acoustic", listOf(4f, 3f, 1f, 2f, 2f)),
    EqPreset("loudness", listOf(6f, 3f, 0f, 1f, 4f))
)

fun eqPreset(id: String): EqPreset? = EQ_PRESETS.firstOrNull { it.id == id }

/**
 * The number that stands under the slider of a band: hertz below 1000 ("60", "910"), kilohertz from 1000 ("3.6", "14"). [mark] is the decimal mark of the
 * language of the screen; the screen adds the unit (hertz below 1000, else kilohertz).
 */
fun bandNumber(hz: Int, mark: Char = '.'): String {
    if (hz < 1000) return hz.toString()
    val k = hz / 1000
    val tenth = (hz % 1000) / 100
    return if (tenth == 0) k.toString() else "$k$mark$tenth"
}

/** [gains] as exactly one level for each of the [EQ_REF_HZ] (missing ones are zero, extra ones are dropped), each within the range of the screen. */
fun fitGains(gains: List<Float>): List<Float> =
    List(EQ_REF_HZ.size) { i -> (gains.getOrNull(i) ?: 0f).let { if (it.isNaN()) 0f else it.coerceIn(-EQ_RANGE_DB, EQ_RANGE_DB) } }

/**
 * The levels, in millibels (hundredths of a decibel), for the bands of a phone whose centres are [centersHz] and whose bands can be set from [minMb] to
 * [maxMb]. A band of the phone gets the level that lies at its frequency on the line that joins the levels of the [EQ_REF_HZ] when the frequencies
 * are spread evenly on a logarithmic scale (the way the ear hears them); below the lowest and above the highest reference the level of that one is kept.
 */
fun eqLevelsMb(gainsDb: List<Float>, centersHz: List<Int>, minMb: Int, maxMb: Int): List<Int> {
    val g = fitGains(gainsDb)
    val lo = minOf(minMb, maxMb)
    val hi = maxOf(minMb, maxMb)
    return centersHz.map { f ->
        val db = when {
            f <= EQ_REF_HZ.first() -> g.first()
            f >= EQ_REF_HZ.last() -> g.last()
            else -> {
                var i = 0
                while (i < EQ_REF_HZ.size - 2 && f >= EQ_REF_HZ[i + 1]) i++
                val a = ln(EQ_REF_HZ[i].toDouble())
                val b = ln(EQ_REF_HZ[i + 1].toDouble())
                val t = ((ln(f.toDouble()) - a) / (b - a)).toFloat()
                g[i] * (1f - t) + g[i + 1] * t
            }
        }
        (db * 100f).roundToInt().coerceIn(lo, hi)
    }
}

/**
 * Everything the person set: whether the effects are on, which preset (or the levels set by hand, [custom], when [preset] is [EQ_CUSTOM]), and the
 * strength of the bass boost and of the surround effect.
 */
data class SoundSettings(
    val enabled: Boolean = false,
    val preset: String = EQ_FLAT,
    val custom: List<Float> = fitGains(emptyList()),
    val bass: Int = 0,
    val surround: Int = 0
) {
    /** The levels that are in force: those of the preset, or those set by hand. */
    val gains: List<Float>
        get() = fitGains(if (preset == EQ_CUSTOM) custom else (eqPreset(preset)?.gains ?: custom))

    /** Whether any effect would change the sound if it were on. */
    val changesSound: Boolean
        get() = gains.any { it != 0f } || bass > 0 || surround > 0

    fun withPreset(id: String): SoundSettings = if (id == EQ_CUSTOM || eqPreset(id) != null) copy(preset = id) else this

    /** Moves one band to [db]; the levels that were in force become the levels set by hand, so a preset that is touched turns into a custom one. */
    fun withBand(band: Int, db: Float): SoundSettings {
        if (band !in EQ_REF_HZ.indices) return this
        val g = gains.toMutableList()
        g[band] = roundToTenth(db)
        return copy(preset = EQ_CUSTOM, custom = fitGains(g))
    }

    fun withBass(strength: Int): SoundSettings = copy(bass = strength.coerceIn(0, EFFECT_MAX))

    fun withSurround(strength: Int): SoundSettings = copy(surround = strength.coerceIn(0, EFFECT_MAX))

    fun withEnabled(on: Boolean): SoundSettings = copy(enabled = on)
}

private fun roundToTenth(db: Float): Float {
    if (db.isNaN()) return 0f
    return (db.coerceIn(-EQ_RANGE_DB, EQ_RANGE_DB) * 10f).roundToInt() / 10f
}

/** The key under which the settings are kept in the store. */
const val SOUND_KEY = "sound"

private const val SOUND_VERSION = "1"

/** The settings as one line of text: the version, on or off, the preset, the levels set by hand in tenths of a decibel, the bass and the surround strength. */
fun encodeSound(s: SoundSettings): String {
    val tenths = fitGains(s.custom).joinToString(";") { ((it * 10f).roundToInt()).toString() }
    return listOf(SOUND_VERSION, if (s.enabled) "1" else "0", s.preset, tenths, s.bass.toString(), s.surround.toString()).joinToString("\t")
}

/** The settings from the text that [encodeSound] wrote. Whatever cannot be read falls back to its default, and a text that is nothing like it gives the defaults. */
fun decodeSound(text: String?): SoundSettings {
    if (text.isNullOrBlank()) return SoundSettings()
    val f = text.trim('\n', '\r').split('\t')
    if (f.firstOrNull() != SOUND_VERSION) return SoundSettings()
    val enabled = f.getOrNull(1) == "1"
    val custom = (f.getOrNull(3) ?: "").split(';').mapNotNull { it.trim().toIntOrNull() }.let { parsed ->
        fitGains(parsed.map { it / 10f })
    }
    val id = f.getOrNull(2) ?: EQ_FLAT
    // A preset that this version does not know (a later version may have had it) is replaced by the levels that were set by hand.
    val preset = if (id == EQ_CUSTOM || eqPreset(id) != null) id else EQ_CUSTOM
    val bass = (f.getOrNull(4)?.trim()?.toIntOrNull() ?: 0).coerceIn(0, EFFECT_MAX)
    val surround = (f.getOrNull(5)?.trim()?.toIntOrNull() ?: 0).coerceIn(0, EFFECT_MAX)
    return SoundSettings(enabled, preset, custom, bass, surround)
}

fun loadSound(store: TextStore): SoundSettings = decodeSound(store.get(SOUND_KEY))

fun saveSound(store: TextStore, s: SoundSettings) {
    store.put(SOUND_KEY, encodeSound(s))
}

/** A level as it is written on the screen: "+3.5 dB", "-2 dB", "0 dB". */
fun formatDb(db: Float): String {
    val t = roundToTenth(db)
    val body = if (t == t.toInt().toFloat()) t.toInt().toString() else String.format(Locale.ROOT, "%.1f", t)
    return (if (t > 0f) "+$body" else body) + " dB"
}
