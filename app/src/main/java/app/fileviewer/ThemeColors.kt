package app.fileviewer

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * The colour arithmetic behind the themes: sRGB <-> OKLab (lightness, chroma, hue as Björn Ottosson defined them), the
 * contrast of two colours as WCAG defines it, and "tones". A tone is the colour of a given hue and chroma at a given CIE
 * lightness L* (0 black, 100 white); the colour schemes are built from tones, so the contrast of two roles is known
 * before a single pixel is drawn (tones 40 apart always have a contrast of at least 3:1, tones 52 apart of at least 4.5:1).
 * Colours are ARGB integers (0xAARRGGBB). Nothing here knows about Android, so the unit tests (app/src/test) run it directly.
 */

const val COLOR_BLACK: Int = 0xFF000000.toInt()
const val COLOR_WHITE: Int = 0xFFFFFFFF.toInt()

/** A colour in OKLab terms: lightness [l] from 0 to 1, chroma [c] from 0 up to about 0.4, hue [h] in degrees from 0 until 360. */
class Lch(val l: Double, val c: Double, val h: Double)

fun redOf(color: Int): Int = (color ushr 16) and 0xFF

fun greenOf(color: Int): Int = (color ushr 8) and 0xFF

fun blueOf(color: Int): Int = color and 0xFF

/** An opaque colour from its three 8-bit channels. */
fun opaque(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

private fun toLinear(channel: Int): Double {
    val v = channel / 255.0
    return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
}

private fun fromLinear(linear: Double): Int {
    val v = linear.coerceIn(0.0, 1.0)
    val s = if (v <= 0.0031308) 12.92 * v else 1.055 * v.pow(1.0 / 2.4) - 0.055
    return (s * 255.0).roundToInt().coerceIn(0, 255)
}

/** The colour [t] of the way from [a] (t = 0) to [b] (t = 1), channel by channel in sRGB, as an opaque colour. */
fun mix(a: Int, b: Int, t: Double): Int {
    val k = t.coerceIn(0.0, 1.0)
    fun channel(x: Int, y: Int) = (x + (y - x) * k).roundToInt().coerceIn(0, 255)
    return opaque(channel(redOf(a), redOf(b)), channel(greenOf(a), greenOf(b)), channel(blueOf(a), blueOf(b)))
}

/** The relative luminance of a colour as WCAG defines it: 0 for black, 1 for white. The alpha channel is ignored. */
fun luminance(color: Int): Double =
    0.2126 * toLinear(redOf(color)) + 0.7152 * toLinear(greenOf(color)) + 0.0722 * toLinear(blueOf(color))

/** The contrast ratio of two colours, from 1 (the same) to 21 (black and white); 4.5 is what WCAG asks of body text. */
fun contrast(a: Int, b: Int): Double {
    val la = luminance(a)
    val lb = luminance(b)
    return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
}

/** The tone of a colour: its CIE lightness L*, 0 for black and 100 for white. */
fun toneOf(color: Int): Double {
    val y = luminance(color)
    val f = if (y > 216.0 / 24389.0) cbrt(y) else (24389.0 / 27.0 * y + 16.0) / 116.0
    return 116.0 * f - 16.0
}

/** A colour as lightness, chroma and hue in OKLab. */
fun toLch(color: Int): Lch {
    val r = toLinear(redOf(color))
    val g = toLinear(greenOf(color))
    val b = toLinear(blueOf(color))
    val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
    val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
    val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
    val lightness = 0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s
    val a = 1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s
    val bb = 0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s
    return Lch(lightness, hypot(a, bb), wrapHue(atan2(bb, a) * 180.0 / PI))
}

/** A hue in degrees brought into 0 until 360. */
fun wrapHue(degrees: Double): Double {
    val h = degrees % 360.0
    return if (h < 0.0) h + 360.0 else h
}

private fun linearOf(l: Double, c: Double, h: Double): DoubleArray {
    val rad = h * PI / 180.0
    val a = c * cos(rad)
    val b = c * sin(rad)
    val l3 = (l + 0.3963377774 * a + 0.2158037573 * b).let { it * it * it }
    val m3 = (l - 0.1055613458 * a - 0.0638541728 * b).let { it * it * it }
    val s3 = (l - 0.0894841775 * a - 1.2914855480 * b).let { it * it * it }
    return doubleArrayOf(
        4.0767416621 * l3 - 3.3077115913 * m3 + 0.2309699292 * s3,
        -1.2684380046 * l3 + 2.6097574011 * m3 - 0.3413193965 * s3,
        -0.0041960863 * l3 - 0.7034186147 * m3 + 1.7076147010 * s3
    )
}

private fun inGamut(rgb: DoubleArray): Boolean = rgb.all { it >= -1e-4 && it <= 1.0 + 1e-4 }

/**
 * The colour with OKLab lightness [l] and hue [h] (degrees) and the largest chroma up to [c] that a screen can show:
 * a chroma that does not fit is lowered, the lightness and the hue stay.
 */
fun lchColor(l: Double, c: Double, h: Double): Int {
    if (l <= 0.0) return COLOR_BLACK
    if (l >= 1.0) return COLOR_WHITE
    val wanted = max(c, 0.0)
    var rgb = linearOf(l, wanted, h)
    if (!inGamut(rgb)) {
        var low = 0.0
        var high = wanted
        repeat(24) {
            val mid = (low + high) / 2.0
            if (inGamut(linearOf(l, mid, h))) low = mid else high = mid
        }
        rgb = linearOf(l, low, h)
    }
    return opaque(fromLinear(rgb[0]), fromLinear(rgb[1]), fromLinear(rgb[2]))
}

/**
 * The colour of [hue] (degrees) and [chroma] at the given [tone] (CIE lightness 0..100). A chroma that the screen cannot
 * show at that tone is lowered to the largest one it can.
 */
fun toneColor(hue: Double, chroma: Double, tone: Double): Int {
    if (tone <= 0.0) return COLOR_BLACK
    if (tone >= 100.0) return COLOR_WHITE
    var low = 0.0
    var high = 1.0
    repeat(40) {
        val mid = (low + high) / 2.0
        if (toneOf(lchColor(mid, chroma, hue)) < tone) low = mid else high = mid
    }
    return lchColor((low + high) / 2.0, chroma, hue)
}
