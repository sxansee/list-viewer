package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The colour arithmetic (ThemeColors.kt): channels, luminance, contrast, tones, OKLab and the way colours are mixed. */
class ThemeColorsTest {
    private fun hex(c: Int) = "#%08X".format(c)

    private fun grey(v: Int) = opaque(v, v, v)

    /** The angle between two hues in degrees, 0 to 180. */
    private fun hueGap(a: Double, b: Double): Double {
        val d = Math.abs(a - b) % 360.0
        return if (d > 180.0) 360.0 - d else d
    }

    // ---- channels

    @Test
    fun theChannelsOfAColourAreItsThreeBytes() {
        val c = 0x80123456.toInt()
        assertEquals(0x12, redOf(c))
        assertEquals(0x34, greenOf(c))
        assertEquals(0x56, blueOf(c))
        assertEquals(255, redOf(COLOR_WHITE))
        assertEquals(255, greenOf(COLOR_WHITE))
        assertEquals(255, blueOf(COLOR_WHITE))
        assertEquals(0, redOf(COLOR_BLACK))
        assertEquals(0, greenOf(COLOR_BLACK))
        assertEquals(0, blueOf(COLOR_BLACK))
    }

    @Test
    fun aChannelIsNeverNegativeWhateverTheOtherChannelsAre() {
        for (c in listOf(0xFFFFFFFF.toInt(), 0xFF80FF01.toInt(), 0x8001FF80.toInt(), 0x00FF00FF, 0xFE7F80FE.toInt())) {
            for (v in listOf(redOf(c), greenOf(c), blueOf(c))) assertTrue(hex(c), v in 0..255)
        }
        // Each channel is read from its own byte.
        assertEquals(0xFF, redOf(0xFFFF0000.toInt()))
        assertEquals(0, greenOf(0xFFFF0000.toInt()))
        assertEquals(0xFF, greenOf(0xFF00FF00.toInt()))
        assertEquals(0, blueOf(0xFF00FF00.toInt()))
        assertEquals(0xFF, blueOf(0xFF0000FF.toInt()))
        assertEquals(0, redOf(0xFF0000FF.toInt()))
    }

    @Test
    fun anOpaqueColourIsBuiltFromItsChannels() {
        assertEquals(0xFF123456.toInt(), opaque(0x12, 0x34, 0x56))
        assertEquals(COLOR_WHITE, opaque(255, 255, 255))
        assertEquals(COLOR_BLACK, opaque(0, 0, 0))
        for (c in listOf(0xFF9ABCDE.toInt(), 0xFF010203.toInt(), 0xFFFEDCBA.toInt())) {
            assertEquals(hex(c), c, opaque(redOf(c), greenOf(c), blueOf(c)))
        }
    }

    // ---- luminance, contrast and tone

    @Test
    fun theLuminanceOfBlackIsZeroAndOfWhiteIsOne() {
        assertEquals(0.0, luminance(COLOR_BLACK), 1e-12)
        assertEquals(1.0, luminance(COLOR_WHITE), 1e-9)
    }

    @Test
    fun theLuminanceOfThePrimariesIsTheirWeightInWcag() {
        assertEquals(0.2126, luminance(0xFFFF0000.toInt()), 1e-9)
        assertEquals(0.7152, luminance(0xFF00FF00.toInt()), 1e-9)
        assertEquals(0.0722, luminance(0xFF0000FF.toInt()), 1e-9)
        // Mid grey 128 is 21.6 % light, not 50 %: the channels are gamma encoded.
        assertEquals(0.2159, luminance(grey(128)), 1e-4)
    }

    @Test
    fun theLuminanceDoesNotLookAtTheAlphaChannel() {
        assertEquals(luminance(0xFF336699.toInt()), luminance(0x00336699), 0.0)
        assertEquals(1.0, luminance(0x00FFFFFF), 1e-9)
    }

    @Test
    fun theLuminanceOfADarkChannelIsTheLinearPartOfTheCurve() {
        // Up to 4.045 % of the range the curve is a straight line, v / 12.92 (here 10 / 255 / 12.92).
        assertEquals(10.0 / 255.0 / 12.92 * 0.2126, luminance(opaque(10, 0, 0)), 1e-12)
        // Above it, the power curve: 0x80 = 0.2158605 as a linear value.
        assertEquals(0.2158605, luminance(grey(128)), 1e-6)
    }

    @Test
    fun theContrastOfBlackAndWhiteIsTwentyOneAndOfAColourWithItselfOne() {
        assertEquals(21.0, contrast(COLOR_BLACK, COLOR_WHITE), 1e-9)
        assertEquals(21.0, contrast(COLOR_WHITE, COLOR_BLACK), 1e-9)
        assertEquals(1.0, contrast(0xFF336699.toInt(), 0xFF336699.toInt()), 1e-12)
        assertEquals(1.0, contrast(COLOR_BLACK, COLOR_BLACK), 1e-12)
    }

    @Test
    fun theContrastRatioIsTheOneThatWcagPublishes() {
        // The grey that WCAG tools name as the lightest text that passes 4.5:1 on white, and the one just above it.
        assertEquals(4.5422, contrast(grey(0x76), COLOR_WHITE), 1e-3)
        assertEquals(4.4781, contrast(grey(0x77), COLOR_WHITE), 1e-3)
        assertTrue(contrast(grey(0x76), COLOR_WHITE) >= 4.5)
        assertTrue(contrast(grey(0x77), COLOR_WHITE) < 4.5)
    }

    @Test
    fun theContrastDoesNotDependOnTheOrderOfTheColours() {
        val pairs = listOf(0xFF0B6E6E.toInt() to 0xFFF4F8F8.toInt(), 0xFFFF0000.toInt() to 0xFF0000FF.toInt(), grey(40) to grey(200))
        for ((a, b) in pairs) assertEquals(contrast(a, b), contrast(b, a), 0.0)
    }

    @Test
    fun theToneOfBlackIsZeroOfWhiteOneHundredAndOfMiddleGreyAboutFifty() {
        assertEquals(0.0, toneOf(COLOR_BLACK), 1e-9)
        assertEquals(100.0, toneOf(COLOR_WHITE), 1e-6)
        assertEquals(50.03, toneOf(grey(0x77)), 0.05)
    }

    @Test
    fun theToneGrowsWithEveryStepOfGrey() {
        // Covers both parts of the CIE curve: the straight one near black and the cube root above it.
        var last = toneOf(grey(0))
        for (v in 1..255) {
            val t = toneOf(grey(v))
            assertTrue("grey $v: $t after $last", t > last)
            last = t
        }
    }

    @Test
    fun theToneOfAGreyIsItsCieLightness() {
        // Y = 0.18447 (0x77) gives L* = 116 * cbrt(Y) - 16; a dark grey (0x0A) is on the straight part: L* = 903.3 * Y.
        assertEquals(116.0 * Math.cbrt(luminance(grey(0x77))) - 16.0, toneOf(grey(0x77)), 1e-9)
        assertEquals(24389.0 / 27.0 * luminance(grey(0x0A)), toneOf(grey(0x0A)), 1e-9)
        // Just on either side of the place where the straight part turns into the cube root (a luminance of 216/24389):
        // 0x16 is below it, 0x19 above it.
        assertEquals(24389.0 / 27.0 * luminance(grey(0x16)), toneOf(grey(0x16)), 1e-9)
        assertEquals(116.0 * Math.cbrt(luminance(grey(0x19))) - 16.0, toneOf(grey(0x19)), 1e-9)
    }

    // ---- OKLab

    @Test
    fun theOklabValuesOfThePrimariesAreThoseOfTheirDefinition() {
        // Björn Ottosson's reference values: red (0.628, 0.225, 0.126), green (0.866, -0.234, 0.180), blue (0.452, -0.032, -0.312).
        val red = toLch(0xFFFF0000.toInt())
        assertEquals(0.62796, red.l, 1e-4)
        assertEquals(0.25768, red.c, 1e-4)
        assertEquals(29.23, red.h, 0.02)
        val green = toLch(0xFF00FF00.toInt())
        assertEquals(0.86644, green.l, 1e-4)
        assertEquals(0.29483, green.c, 1e-4)
        assertEquals(142.50, green.h, 0.02)
        val blue = toLch(0xFF0000FF.toInt())
        assertEquals(0.45201, blue.l, 1e-4)
        assertEquals(0.31321, blue.c, 1e-4)
        assertEquals(264.05, blue.h, 0.02)
    }

    @Test
    fun greysHaveNoChromaAndWhiteIsOneBlackIsZero() {
        assertEquals(1.0, toLch(COLOR_WHITE).l, 1e-6)
        assertEquals(0.0, toLch(COLOR_WHITE).c, 1e-4)
        assertEquals(0.0, toLch(COLOR_BLACK).l, 1e-9)
        assertEquals(0.0, toLch(COLOR_BLACK).c, 1e-9)
        for (v in listOf(30, 100, 200)) assertEquals("grey $v", 0.0, toLch(grey(v)).c, 1e-4)
        // Mid grey (0x77) has an OKLab lightness of 0.569.
        assertEquals(0.5693, toLch(grey(0x77)).l, 1e-3)
    }

    @Test
    fun theHueOfAnyColourIsInZeroUntilThreeHundredSixty() {
        for (c in listOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFFFF00FF.toInt(), 0xFF00FFFF.toInt(), 0xFFFFFF00.toInt(), 0xFF804020.toInt(), 0xFF102030.toInt())) {
            val h = toLch(c).h
            assertTrue("${hex(c)}: $h", h >= 0.0 && h < 360.0)
        }
    }

    @Test
    fun wrappingAHueBringsItIntoZeroUntilThreeHundredSixty() {
        assertEquals(0.0, wrapHue(0.0), 1e-12)
        assertEquals(0.0, wrapHue(360.0), 1e-12)
        assertEquals(10.0, wrapHue(370.0), 1e-9)
        assertEquals(90.0, wrapHue(450.0), 1e-9)
        assertEquals(270.0, wrapHue(-90.0), 1e-9)
        assertEquals(350.0, wrapHue(-10.0), 1e-9)
        assertEquals(0.0, wrapHue(-720.0), 1e-9)
        assertEquals(359.5, wrapHue(359.5), 1e-12)
        for (d in listOf(-1000.0, -361.0, -0.5, 0.5, 359.99, 1000.0)) {
            val h = wrapHue(d)
            assertTrue("$d: $h", h >= 0.0 && h < 360.0)
            // The same direction as before: a whole number of turns apart.
            assertEquals("$d", 0.0, Math.IEEEremainder(h - d, 360.0), 1e-9)
        }
    }

    @Test
    fun lightnessZeroIsBlackAndLightnessOneIsWhiteWhateverTheChroma() {
        assertEquals(COLOR_BLACK, lchColor(0.0, 0.1, 40.0))
        assertEquals(COLOR_BLACK, lchColor(-0.5, 0.3, 200.0))
        assertEquals(COLOR_WHITE, lchColor(1.0, 0.1, 40.0))
        assertEquals(COLOR_WHITE, lchColor(1.5, 0.3, 200.0))
        // Only lightness zero is black without a look at the hue: a hair above it a blue still has a trace of blue.
        assertTrue(hex(lchColor(0.01, 0.1, 265.0)), lchColor(0.01, 0.1, 265.0) != COLOR_BLACK)
    }

    @Test
    fun aColourThatFitsComesBackAsItWasAskedFor() {
        for (h in 0 until 360 step 10) {
            val c = lchColor(0.6, 0.05, h.toDouble())
            val back = toLch(c)
            assertEquals("hue $h lightness", 0.6, back.l, 0.003)
            assertEquals("hue $h chroma", 0.05, back.c, 0.003)
            assertTrue("hue $h: ${back.h}", hueGap(back.h, h.toDouble()) < 3.0)
            assertEquals(0xFF, c ushr 24)
        }
    }

    @Test
    fun aChromaThatDoesNotFitIsLoweredAndTheLightnessAndTheHueStay() {
        for (h in listOf(30.0, 90.0, 150.0, 210.0, 270.0, 330.0)) {
            val c = lchColor(0.5, 0.4, h)
            val back = toLch(c)
            assertEquals("hue $h lightness", 0.5, back.l, 0.01)
            assertTrue("hue $h chroma ${back.c}", back.c < 0.34 && back.c > 0.08)
            assertTrue("hue $h: ${back.h}", hueGap(back.h, h) < 3.0)
        }
        // An example that can be checked by eye: the greenest green at this lightness.
        assertEquals(0xFF007835.toInt(), lchColor(0.5, 0.4, 150.0))
    }

    @Test
    fun noChromaGivesAGreyAndANegativeChromaIsNoChroma() {
        val g = lchColor(0.5, 0.0, 30.0)
        assertEquals(redOf(g), greenOf(g))
        assertEquals(greenOf(g), blueOf(g))
        assertEquals(0.5, toLch(g).l, 0.003)
        assertEquals(g, lchColor(0.5, -0.1, 30.0))
    }

    // ---- tones

    @Test
    fun toneZeroIsBlackAndToneOneHundredIsWhite() {
        assertEquals(COLOR_BLACK, toneColor(120.0, 0.1, 0.0))
        assertEquals(COLOR_BLACK, toneColor(120.0, 0.1, -5.0))
        assertEquals(COLOR_WHITE, toneColor(120.0, 0.1, 100.0))
        assertEquals(COLOR_WHITE, toneColor(120.0, 0.1, 140.0))
    }

    @Test
    fun aToneColourHasTheToneThatWasAskedFor() {
        for (h in 0 until 360 step 15) {
            for (chroma in listOf(0.0, 0.02, 0.05, 0.1, 0.2, 0.4)) {
                for (tone in listOf(4.0, 6.0, 9.0, 17.0, 24.0, 40.0, 50.0, 80.0, 92.0, 98.0)) {
                    val c = toneColor(h.toDouble(), chroma, tone)
                    assertEquals("hue $h chroma $chroma tone $tone: ${hex(c)}", tone, toneOf(c), 0.6)
                    assertEquals(0xFF, c ushr 24)
                }
            }
        }
    }

    @Test
    fun aToneColourKeepsItsHueWhereThereIsChromaToShowIt() {
        for (h in 0 until 360 step 15) {
            for (tone in listOf(30.0, 50.0, 70.0)) {
                val c = toneColor(h.toDouble(), 0.08, tone)
                val back = toLch(c)
                assertTrue("hue $h tone $tone: chroma ${back.c}", back.c > 0.04)
                assertTrue("hue $h tone $tone: ${back.h}", hueGap(back.h, h.toDouble()) < 6.0)
            }
        }
    }

    @Test
    fun theChromaOfAToneColourNeverGoesAboveWhatWasAskedFor() {
        for (h in 0 until 360 step 30) {
            for (tone in listOf(10.0, 50.0, 90.0)) {
                assertTrue("hue $h tone $tone", toLch(toneColor(h.toDouble(), 0.05, tone)).c <= 0.05 + 0.006)
            }
        }
    }

    @Test
    fun noChromaGivesAGreyAtThatTone() {
        val c = toneColor(200.0, 0.0, 50.0)
        assertEquals(grey(0x77), c)
        assertEquals(grey(0x11), toneColor(0.0, 0.0, 5.0))
        assertEquals(grey(0xF0), toneColor(0.0, 0.0, 95.0))
    }

    @Test
    fun tonesFortyApartAlwaysHaveAContrastOfAtLeastThree() {
        for (h in 0 until 360 step 30) {
            for (chroma in listOf(0.0, 0.05, 0.15)) {
                var low = 0.0
                while (low <= 60.0) {
                    val a = toneColor(h.toDouble(), chroma, low)
                    val b = toneColor(h.toDouble(), chroma, low + 40.0)
                    assertTrue("hue $h chroma $chroma tones $low and ${low + 40}: ${contrast(a, b)}", contrast(a, b) >= 3.0)
                    low += 4.0
                }
            }
        }
    }

    @Test
    fun tonesFiftyTwoApartAlwaysHaveAContrastOfAtLeastFourAndAHalf() {
        for (h in 0 until 360 step 30) {
            for (chroma in listOf(0.0, 0.05, 0.15)) {
                var low = 0.0
                while (low <= 48.0) {
                    val a = toneColor(h.toDouble(), chroma, low)
                    val b = toneColor(h.toDouble(), chroma, low + 52.0)
                    assertTrue("hue $h chroma $chroma tones $low and ${low + 52}: ${contrast(a, b)}", contrast(a, b) >= 4.5)
                    low += 4.0
                }
            }
        }
    }

    // ---- mixing

    @Test
    fun aMixIsAStraightLineBetweenTwoColours() {
        val a = 0xFF102030.toInt()
        val b = 0xFF908070.toInt()
        assertEquals(a, mix(a, b, 0.0))
        assertEquals(b, mix(a, b, 1.0))
        // A quarter of the way, channel by channel: 0x10 + 0x80 / 4 = 0x30, 0x20 + 0x60 / 4 = 0x38, 0x30 + 0x40 / 4 = 0x40.
        assertEquals(0xFF303840.toInt(), mix(a, b, 0.25))
        assertEquals(0xFF505050.toInt(), mix(a, b, 0.5))
        assertEquals(0xFF706860.toInt(), mix(a, b, 0.75))
        // Two colours the other way round meet in the same places.
        assertEquals(mix(a, b, 0.25), mix(b, a, 0.75))
    }

    @Test
    fun theMiddleOfBlackAndWhiteRoundsUp() {
        assertEquals(grey(0x80), mix(COLOR_BLACK, COLOR_WHITE, 0.5))
        assertEquals(grey(0x00), mix(COLOR_BLACK, COLOR_WHITE, 0.0019))
        assertEquals(grey(0x01), mix(COLOR_BLACK, COLOR_WHITE, 0.0021))
        assertEquals(grey(0xFE), mix(COLOR_BLACK, COLOR_WHITE, 0.9961))
    }

    @Test
    fun aMixStaysBetweenItsEndsWhenTheShareIsOutOfRange() {
        val a = 0xFF102030.toInt()
        val b = 0xFF908070.toInt()
        assertEquals(a, mix(a, b, -1.0))
        assertEquals(a, mix(a, b, -0.001))
        assertEquals(b, mix(a, b, 2.0))
        assertEquals(b, mix(a, b, 1.001))
    }

    @Test
    fun aMixIsOpaqueWhateverTheAlphaOfItsEnds() {
        assertEquals(0xFF804020.toInt(), mix(0x00804020, 0x10804020, 0.5))
        assertEquals(0xFF, mix(0x00000000, 0x00FFFFFF, 0.3) ushr 24)
    }

    @Test
    fun aMixMovesEveryChannelOnItsOwn() {
        // Only the red channels differ: green and blue are untouched, and the other way round.
        val red = mix(0xFF004000.toInt(), 0xFFFF4000.toInt(), 0.5)
        assertEquals(0x80, redOf(red))
        assertEquals(0x40, greenOf(red))
        assertEquals(0x00, blueOf(red))
        val green = mix(0xFF800000.toInt(), 0xFF80FF00.toInt(), 0.5)
        assertEquals(0x80, redOf(green))
        assertEquals(0x80, greenOf(green))
        assertEquals(0x00, blueOf(green))
        val blue = mix(0xFF008000.toInt(), 0xFF0080FF.toInt(), 0.5)
        assertEquals(0x00, redOf(blue))
        assertEquals(0x80, greenOf(blue))
        assertEquals(0x80, blueOf(blue))
    }
}
