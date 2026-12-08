package app.fileviewer

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/*
 * The looks the app can wear: nine themes, each with a gradient of its own, a colour scheme for the light and for the dark
 * mode, and a soft wash of its colour for the background of screens. The cover of a song can colour the wash of the
 * player as well. Everything is plain arithmetic over colours (see ThemeColors.kt), so the unit tests check the contrast
 * of every pair of colours that is ever drawn on top of another; Theme.kt only hands the numbers to Compose.
 */

/** The theme that the app starts with; it is the teal of the launcher icon, with the colours the app has always had. */
const val DEFAULT_THEME = "teal"

/** Which of the two modes is on: the one the system says, or always the light one, or always the dark one. */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** Whether the dark colours are used, for the chosen [mode] and the dark mode of the system ([systemDark]). */
fun isDarkMode(mode: ThemeMode, systemDark: Boolean): Boolean = when (mode) {
    ThemeMode.SYSTEM -> systemDark
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

/** The mode that was saved under [name]; the system's own when there is none or the name is not known. */
fun themeModeOf(name: String?): ThemeMode = ThemeMode.entries.firstOrNull { it.name == name } ?: ThemeMode.SYSTEM

/** The colours of one colour scheme, named as the roles of Material 3 are. */
class Roles(
    val primary: Int,
    val onPrimary: Int,
    val primaryContainer: Int,
    val onPrimaryContainer: Int,
    val inversePrimary: Int,
    val secondary: Int,
    val onSecondary: Int,
    val secondaryContainer: Int,
    val onSecondaryContainer: Int,
    val tertiary: Int,
    val onTertiary: Int,
    val tertiaryContainer: Int,
    val onTertiaryContainer: Int,
    val background: Int,
    val onBackground: Int,
    val surface: Int,
    val onSurface: Int,
    val surfaceVariant: Int,
    val onSurfaceVariant: Int,
    val inverseSurface: Int,
    val inverseOnSurface: Int,
    val error: Int,
    val onError: Int,
    val errorContainer: Int,
    val onErrorContainer: Int,
    val outline: Int,
    val outlineVariant: Int,
    val surfaceBright: Int,
    val surfaceDim: Int,
    val surfaceContainerLowest: Int,
    val surfaceContainerLow: Int,
    val surfaceContainer: Int,
    val surfaceContainerHigh: Int,
    val surfaceContainerHighest: Int
)

/** The wash behind a screen: [top] at the upper edge, fading into [bottom] (the background colour) lower down. */
class Wash(val top: Int, val bottom: Int)

/** The colour that stands out in a picture: its [hue] in degrees and its [chroma] (see [coverTint]). */
class Tint(val hue: Double, val chroma: Double)

/**
 * One theme. [hue] (degrees) and [chroma] of the main colour build the colour scheme of both modes, unless an explicit
 * scheme is given. [gradient] is the gradient of the theme, from the upper left to the lower right: white must stay readable
 * on every one of its colours, because it is drawn under the mark of the app and under notes.
 */
class ThemeDef(
    val id: String,
    val hue: Double,
    val chroma: Double,
    val gradient: List<Int>,
    private val explicitLight: Roles? = null,
    private val explicitDark: Roles? = null
) {
    private val light: Roles by lazy { explicitLight ?: schemeOf(hue, chroma, false) }
    private val dark: Roles by lazy { explicitDark ?: schemeOf(hue, chroma, true) }

    /** The colours of the scheme of the light or of the dark mode. */
    fun roles(dark: Boolean): Roles = if (dark) this.dark else light

    /** The wash of this theme behind the screens of the app. */
    fun wash(dark: Boolean): Wash =
        Wash(toneColor(hue, chroma * (if (dark) 0.55 else 0.5), if (dark) 17.0 else 92.0), roles(dark).background)
}

/**
 * The wash of a screen that takes its colour from a picture: a stronger version of the wash of a theme in the hue of
 * [tint], over [background]. Its tone is chosen so that the text colours of both modes stay readable on it, whatever the picture.
 */
fun coverWash(tint: Tint, dark: Boolean, background: Int): Wash {
    val chroma = min(tint.chroma * 0.9, if (dark) 0.12 else 0.09)
    return Wash(toneColor(tint.hue, chroma, if (dark) 24.0 else 90.0), background)
}

private const val HUE_BINS = 24
private const val MIN_TINT_CHROMA = 0.03

/**
 * The colour that a small picture ([pixels] as ARGB, a few hundred are enough) is remembered by: the hue that the most
 * vivid pixels share. Pixels that are nearly black, nearly white or see-through say nothing about a colour and are left
 * out. A picture without a colour of its own (grey, black, white) gives null.
 */
fun coverTint(pixels: IntArray): Tint? {
    val weight = DoubleArray(HUE_BINS)
    val sinSum = DoubleArray(HUE_BINS)
    val cosSum = DoubleArray(HUE_BINS)
    val chromaSum = DoubleArray(HUE_BINS)
    for (p in pixels) {
        if ((p ushr 24) < 128) continue
        val lch = toLch(p)
        if (lch.l < 0.12 || lch.l > 0.97) continue
        // The more vivid a pixel, the more it counts: a small red logo on a grey cover is a red cover.
        val w = lch.c * lch.c
        if (w <= 0.0) continue
        val bin = (lch.h / 360.0 * HUE_BINS).toInt().coerceIn(0, HUE_BINS - 1)
        val rad = lch.h * PI / 180.0
        weight[bin] += w
        sinSum[bin] += w * sin(rad)
        cosSum[bin] += w * cos(rad)
        chromaSum[bin] += w * lch.c
    }
    // The best hue is the one whose bin and its two neighbours (half each) hold the most.
    var best = -1
    var bestScore = 0.0
    for (b in 0 until HUE_BINS) {
        val score = weight[b] + 0.5 * (weight[(b + 1) % HUE_BINS] + weight[(b + HUE_BINS - 1) % HUE_BINS])
        if (score > bestScore) {
            bestScore = score
            best = b
        }
    }
    if (best < 0) return null
    var sinTotal = 0.0
    var cosTotal = 0.0
    var chromaTotal = 0.0
    var weightTotal = 0.0
    for (offset in -1..1) {
        val b = (best + offset + HUE_BINS) % HUE_BINS
        sinTotal += sinSum[b]
        cosTotal += cosSum[b]
        chromaTotal += chromaSum[b]
        weightTotal += weight[b]
    }
    val chroma = chromaTotal / weightTotal
    if (chroma < MIN_TINT_CHROMA) return null
    return Tint(wrapHue(atan2(sinTotal, cosTotal) * 180.0 / PI), chroma)
}

/**
 * The colour scheme of a theme from its [hue] and [chroma], tone by tone as Material 3 builds its baseline scheme: the
 * main colour at tone 40 (light) or 80 (dark), text on it at tone 100 or 20, containers at 90 or 30, the surfaces at
 * 98 or 6 with a trace of the hue in them.
 */
private fun schemeOf(hue: Double, chroma: Double, dark: Boolean): Roles {
    fun main(t: Double) = toneColor(hue, chroma, t)
    fun second(t: Double) = toneColor(hue, chroma / 3.0, t)
    fun third(t: Double) = toneColor(hue + 60.0, chroma / 2.0, t)
    fun neutral(t: Double) = toneColor(hue, chroma / 12.0, t)
    fun variant(t: Double) = toneColor(hue, chroma / 6.0, t)
    return if (!dark) {
        Roles(
            primary = main(40.0), onPrimary = COLOR_WHITE, primaryContainer = main(90.0), onPrimaryContainer = main(10.0),
            inversePrimary = main(80.0),
            secondary = second(40.0), onSecondary = COLOR_WHITE, secondaryContainer = second(90.0), onSecondaryContainer = second(10.0),
            tertiary = third(40.0), onTertiary = COLOR_WHITE, tertiaryContainer = third(90.0), onTertiaryContainer = third(10.0),
            background = neutral(98.0), onBackground = neutral(10.0), surface = neutral(98.0), onSurface = neutral(10.0),
            surfaceVariant = variant(90.0), onSurfaceVariant = variant(30.0),
            inverseSurface = neutral(20.0), inverseOnSurface = neutral(95.0),
            error = 0xFFBA1A1A.toInt(), onError = COLOR_WHITE, errorContainer = 0xFFFFDAD6.toInt(), onErrorContainer = 0xFF410002.toInt(),
            outline = variant(50.0), outlineVariant = variant(80.0),
            surfaceBright = neutral(98.0), surfaceDim = neutral(87.0),
            surfaceContainerLowest = COLOR_WHITE, surfaceContainerLow = neutral(96.0), surfaceContainer = neutral(94.0),
            surfaceContainerHigh = neutral(92.0), surfaceContainerHighest = neutral(90.0)
        )
    } else {
        Roles(
            primary = main(80.0), onPrimary = main(20.0), primaryContainer = main(30.0), onPrimaryContainer = main(90.0),
            inversePrimary = main(40.0),
            secondary = second(80.0), onSecondary = second(20.0), secondaryContainer = second(30.0), onSecondaryContainer = second(90.0),
            tertiary = third(80.0), onTertiary = third(20.0), tertiaryContainer = third(30.0), onTertiaryContainer = third(90.0),
            background = neutral(6.0), onBackground = neutral(90.0), surface = neutral(6.0), onSurface = neutral(90.0),
            surfaceVariant = variant(30.0), onSurfaceVariant = variant(80.0),
            inverseSurface = neutral(90.0), inverseOnSurface = neutral(20.0),
            error = 0xFFFFB4AB.toInt(), onError = 0xFF690005.toInt(), errorContainer = 0xFF93000A.toInt(), onErrorContainer = 0xFFFFDAD6.toInt(),
            outline = variant(60.0), outlineVariant = variant(30.0),
            surfaceBright = neutral(24.0), surfaceDim = neutral(6.0),
            surfaceContainerLowest = neutral(4.0), surfaceContainerLow = neutral(10.0), surfaceContainer = neutral(12.0),
            surfaceContainerHigh = neutral(17.0), surfaceContainerHighest = neutral(22.0)
        )
    }
}

// The colours the app has had since its first version: the teal theme keeps them exactly.
private val TEAL_LIGHT = Roles(
    primary = 0xFF0B6E6E.toInt(), onPrimary = 0xFFFFFFFF.toInt(), primaryContainer = 0xFFBFF0EC.toInt(), onPrimaryContainer = 0xFF00201F.toInt(),
    inversePrimary = 0xFF62D5CF.toInt(),
    secondary = 0xFF4A6362.toInt(), onSecondary = 0xFFFFFFFF.toInt(), secondaryContainer = 0xFFCCE8E6.toInt(), onSecondaryContainer = 0xFF051F1F.toInt(),
    tertiary = 0xFF3E6482.toInt(), onTertiary = 0xFFFFFFFF.toInt(), tertiaryContainer = 0xFFCDE5FF.toInt(), onTertiaryContainer = 0xFF001D32.toInt(),
    background = 0xFFF4F8F8.toInt(), onBackground = 0xFF161D1D.toInt(), surface = 0xFFF4F8F8.toInt(), onSurface = 0xFF161D1D.toInt(),
    surfaceVariant = 0xFFDAE5E4.toInt(), onSurfaceVariant = 0xFF3F4948.toInt(),
    inverseSurface = 0xFF2B3231.toInt(), inverseOnSurface = 0xFFECF2F1.toInt(),
    error = 0xFFBA1A1A.toInt(), onError = 0xFFFFFFFF.toInt(), errorContainer = 0xFFFFDAD6.toInt(), onErrorContainer = 0xFF410002.toInt(),
    outline = 0xFF6F7979.toInt(), outlineVariant = 0xFFBEC9C8.toInt(),
    surfaceBright = 0xFFF4F8F8.toInt(), surfaceDim = 0xFFD5DBDB.toInt(),
    surfaceContainerLowest = 0xFFFFFFFF.toInt(), surfaceContainerLow = 0xFFEEF4F3.toInt(), surfaceContainer = 0xFFE8EFEE.toInt(),
    surfaceContainerHigh = 0xFFE2E9E8.toInt(), surfaceContainerHighest = 0xFFDDE4E3.toInt()
)

private val TEAL_DARK = Roles(
    primary = 0xFF62D5CF.toInt(), onPrimary = 0xFF003735.toInt(), primaryContainer = 0xFF00504E.toInt(), onPrimaryContainer = 0xFFBFF0EC.toInt(),
    inversePrimary = 0xFF0B6E6E.toInt(),
    secondary = 0xFFB0CCCA.toInt(), onSecondary = 0xFF1B3534.toInt(), secondaryContainer = 0xFF324B4A.toInt(), onSecondaryContainer = 0xFFCCE8E6.toInt(),
    tertiary = 0xFFA5CAEE.toInt(), onTertiary = 0xFF0A334F.toInt(), tertiaryContainer = 0xFF254A67.toInt(), onTertiaryContainer = 0xFFCDE5FF.toInt(),
    background = 0xFF0B1313.toInt(), onBackground = 0xFFDDE4E3.toInt(), surface = 0xFF0B1313.toInt(), onSurface = 0xFFDDE4E3.toInt(),
    surfaceVariant = 0xFF3F4948.toInt(), onSurfaceVariant = 0xFFBEC9C8.toInt(),
    inverseSurface = 0xFFDDE4E3.toInt(), inverseOnSurface = 0xFF2B3231.toInt(),
    error = 0xFFFFB4AB.toInt(), onError = 0xFF690005.toInt(), errorContainer = 0xFF93000A.toInt(), onErrorContainer = 0xFFFFDAD6.toInt(),
    outline = 0xFF899392.toInt(), outlineVariant = 0xFF3F4948.toInt(),
    surfaceBright = 0xFF2A3434.toInt(), surfaceDim = 0xFF0B1313.toInt(),
    surfaceContainerLowest = 0xFF070E0E.toInt(), surfaceContainerLow = 0xFF111A1A.toInt(), surfaceContainer = 0xFF151F1F.toInt(),
    surfaceContainerHigh = 0xFF1F2929.toInt(), surfaceContainerHighest = 0xFF2A3434.toInt()
)

private fun stops(vararg rgb: Long): List<Int> = rgb.map { (0xFF000000L or it).toInt() }

/**
 * The nine themes, the default first. Each one has the name that the app shows in the string `theme_<id>`, and its own
 * launcher icon (see [iconAliasName]); the gradients are the same as those of the icons.
 */
val THEMES: List<ThemeDef> = listOf(
    ThemeDef("teal", 195.0, 0.090, stops(0x0E7C7B, 0x0A5C61, 0x063F44), TEAL_LIGHT, TEAL_DARK),
    ThemeDef("ocean", 258.0, 0.150, stops(0x2F80ED, 0x2457C5, 0x14307A)),
    ThemeDef("aurora", 295.0, 0.150, stops(0x12A07F, 0x2B6CE0, 0x7B3FE4)),
    ThemeDef("forest", 150.0, 0.120, stops(0x3BA55D, 0x1F7A4D, 0x0F4A36)),
    ThemeDef("sunset", 48.0, 0.150, stops(0xF2662D, 0xC2255C, 0x5B2A86)),
    ThemeDef("amber", 82.0, 0.110, stops(0xC28400, 0xB15C00, 0x6A3200)),
    ThemeDef("berry", 8.0, 0.160, stops(0xC2185B, 0x8E1B63, 0x3B1450)),
    ThemeDef("blossom", 338.0, 0.100, stops(0xE8618C, 0xC46BD0, 0x8A63E0)),
    ThemeDef("graphite", 255.0, 0.030, stops(0x55657D, 0x34425A, 0x1A2233))
)

/** The CSS variables of the page of the built-in web viewer (assets/viewer.html) that a theme colours, in the order of [webColors]. */
val WEB_VARS: List<String> = listOf("bg", "fg", "mu", "card", "ac", "bd", "sel", "on-sel", "head", "zebra", "note")

/**
 * The colours of the viewer page for [theme] in the light or the dark mode, in the order of [WEB_VARS]; null for the first theme, whose
 * colours the style sheet of the page has itself (the page is then left as it always was).
 */
fun webColors(theme: ThemeDef, dark: Boolean): List<Int>? {
    if (theme.id == DEFAULT_THEME) return null
    val r = theme.roles(dark)
    return listOf(
        r.background, r.onBackground, r.onSurfaceVariant,
        if (dark) r.surfaceContainer else r.surfaceContainerLowest,
        r.primary, r.outlineVariant, r.secondaryContainer, r.onSecondaryContainer,
        r.surfaceContainerHigh, r.surfaceContainerLow,
        mix(r.background, r.secondaryContainer, if (dark) 0.4 else 0.55)
    )
}

/** What the viewer page is told about the colours of a theme (see `window.__theme` there): the colours as six hex digits each, comma-separated; empty for the first theme. */
fun webColorList(theme: ThemeDef, dark: Boolean): String =
    webColors(theme, dark)?.joinToString(",") { "%06x".format(it and 0xFFFFFF) } ?: ""

/** The theme with the given id; the default theme when there is none or the id is not known (a theme of a later version, say). */
fun themeById(id: String?): ThemeDef = THEMES.firstOrNull { it.id == id } ?: THEMES[0]

/**
 * The name of the launcher entry (an activity alias of the manifest) that wears the icon of a theme. The default theme
 * keeps the name MainActivity that the launcher entry of the app has always had, so that the icon that a person has put on
 * the home screen stays where it is when the app is updated.
 */
fun iconAliasName(themeId: String): String =
    if (themeId == DEFAULT_THEME) "MainActivity" else "Icon" + themeId.replaceFirstChar { it.uppercaseChar() }
