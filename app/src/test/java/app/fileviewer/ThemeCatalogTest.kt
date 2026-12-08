package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** The themes (ThemeCatalog.kt): the nine colour schemes, the washes, the colour that a cover gives to the player and the colours of the web pages. */
class ThemeCatalogTest {
    private val modes = listOf(false, true)

    private fun label(t: ThemeDef, dark: Boolean) = t.id + if (dark) "/dark" else "/light"

    private fun hex(c: Int) = "#%08X".format(c)

    private fun hueGap(a: Double, b: Double): Double {
        val d = Math.abs(a - b) % 360.0
        return if (d > 180.0) 360.0 - d else d
    }

    /** How far apart two colours look, as the length of the line between them in OKLab. */
    private fun distance(a: Int, b: Int): Double {
        val x = toLch(a)
        val y = toLch(b)
        val ax = x.c * Math.cos(Math.toRadians(x.h))
        val ay = x.c * Math.sin(Math.toRadians(x.h))
        val bx = y.c * Math.cos(Math.toRadians(y.h))
        val by = y.c * Math.sin(Math.toRadians(y.h))
        return Math.sqrt((x.l - y.l) * (x.l - y.l) + (ax - bx) * (ax - bx) + (ay - by) * (ay - by))
    }

    private fun Roles.named(): List<Pair<String, Int>> = listOf(
        "primary" to primary, "onPrimary" to onPrimary, "primaryContainer" to primaryContainer,
        "onPrimaryContainer" to onPrimaryContainer, "inversePrimary" to inversePrimary, "secondary" to secondary,
        "onSecondary" to onSecondary, "secondaryContainer" to secondaryContainer, "onSecondaryContainer" to onSecondaryContainer,
        "tertiary" to tertiary, "onTertiary" to onTertiary, "tertiaryContainer" to tertiaryContainer,
        "onTertiaryContainer" to onTertiaryContainer, "background" to background, "onBackground" to onBackground,
        "surface" to surface, "onSurface" to onSurface, "surfaceVariant" to surfaceVariant,
        "onSurfaceVariant" to onSurfaceVariant, "inverseSurface" to inverseSurface, "inverseOnSurface" to inverseOnSurface,
        "error" to error, "onError" to onError, "errorContainer" to errorContainer,
        "onErrorContainer" to onErrorContainer, "outline" to outline, "outlineVariant" to outlineVariant,
        "surfaceBright" to surfaceBright, "surfaceDim" to surfaceDim, "surfaceContainerLowest" to surfaceContainerLowest,
        "surfaceContainerLow" to surfaceContainerLow, "surfaceContainer" to surfaceContainer,
        "surfaceContainerHigh" to surfaceContainerHigh, "surfaceContainerHighest" to surfaceContainerHighest
    )

    /** A scheme made of one colour, with [background] of its own. */
    private fun flatRoles(background: Int, x: Int = 0xFF808080.toInt()) = Roles(
        primary = x, onPrimary = x, primaryContainer = x, onPrimaryContainer = x, inversePrimary = x,
        secondary = x, onSecondary = x, secondaryContainer = x, onSecondaryContainer = x,
        tertiary = x, onTertiary = x, tertiaryContainer = x, onTertiaryContainer = x,
        background = background, onBackground = x, surface = x, onSurface = x, surfaceVariant = x, onSurfaceVariant = x,
        inverseSurface = x, inverseOnSurface = x, error = x, onError = x, errorContainer = x, onErrorContainer = x,
        outline = x, outlineVariant = x, surfaceBright = x, surfaceDim = x,
        surfaceContainerLowest = x, surfaceContainerLow = x, surfaceContainer = x, surfaceContainerHigh = x, surfaceContainerHighest = x
    )

    // ---- the modes

    @Test
    fun theModeDecidesWhetherTheDarkColoursAreUsed() {
        for (system in listOf(false, true)) {
            assertEquals("system mode, system dark = $system", system, isDarkMode(ThemeMode.SYSTEM, system))
            assertEquals("light mode, system dark = $system", false, isDarkMode(ThemeMode.LIGHT, system))
            assertEquals("dark mode, system dark = $system", true, isDarkMode(ThemeMode.DARK, system))
        }
    }

    @Test
    fun aSavedModeIsReadBackAndAnythingElseIsTheSystemMode() {
        for (m in ThemeMode.entries) assertEquals(m, themeModeOf(m.name))
        assertEquals(ThemeMode.SYSTEM, themeModeOf(null))
        assertEquals(ThemeMode.SYSTEM, themeModeOf(""))
        assertEquals(ThemeMode.SYSTEM, themeModeOf("NIGHT"))
        assertEquals(ThemeMode.SYSTEM, themeModeOf("dark"))
        assertEquals(3, ThemeMode.entries.size)
    }

    // ---- the catalog

    @Test
    fun thereAreNineThemesAndTheFirstIsTheDefault() {
        assertEquals(listOf("teal", "ocean", "aurora", "forest", "sunset", "amber", "berry", "blossom", "graphite"), THEMES.map { it.id })
        assertEquals("teal", DEFAULT_THEME)
        assertEquals(DEFAULT_THEME, THEMES[0].id)
        assertEquals(THEMES.size, THEMES.map { it.id }.toSet().size)
    }

    @Test
    fun aThemeIsFoundByItsIdAndAnythingElseGivesTheDefault() {
        for (t in THEMES) assertSame(t.id, t, themeById(t.id))
        assertSame(THEMES[0], themeById(null))
        assertSame(THEMES[0], themeById(""))
        assertSame(THEMES[0], themeById("neon"))
        assertSame(THEMES[0], themeById("Ocean"))
    }

    @Test
    fun theLauncherEntryOfTheFirstThemeKeepsItsOldNameAndTheOthersHaveOneEach() {
        assertEquals("MainActivity", iconAliasName("teal"))
        assertEquals("IconOcean", iconAliasName("ocean"))
        assertEquals("IconGraphite", iconAliasName("graphite"))
        val names = THEMES.map { iconAliasName(it.id) }
        assertEquals(THEMES.size, names.toSet().size)
        for (t in THEMES.drop(1)) assertEquals(t.id, "Icon" + t.id[0].uppercaseChar() + t.id.substring(1), iconAliasName(t.id))
        assertTrue("HostActivity" !in names)
    }

    // ---- the gradients

    @Test
    fun everyGradientHasThreeOpaqueColoursThatGrowDarker() {
        for (t in THEMES) {
            assertEquals(t.id, 3, t.gradient.size)
            for (c in t.gradient) assertEquals("${t.id}: ${hex(c)}", 0xFF, c ushr 24)
            for (i in 1 until t.gradient.size) {
                assertTrue("${t.id}: stop $i is not darker than stop ${i - 1}", luminance(t.gradient[i]) < luminance(t.gradient[i - 1]))
            }
        }
    }

    @Test
    fun whiteIsReadableOnEveryColourOfEveryGradient() {
        for (t in THEMES) {
            for (c in t.gradient) assertTrue("${t.id} ${hex(c)}: ${contrast(COLOR_WHITE, c)}", contrast(COLOR_WHITE, c) >= 3.0)
        }
    }

    @Test
    fun theGradientsOfTheThemesAreTellableApart() {
        assertEquals(THEMES.size, THEMES.map { it.gradient }.toSet().size)
        for (i in THEMES.indices) {
            for (j in i + 1 until THEMES.size) {
                for (k in 0 until 3) {
                    // The darkest colours of two gradients may be close, the first ones (the colour of the icon) are not.
                    if (k == 0) {
                        val d = distance(THEMES[i].gradient[k], THEMES[j].gradient[k])
                        assertTrue("${THEMES[i].id} and ${THEMES[j].id}: $d", d > 0.04)
                    }
                }
            }
        }
    }

    // ---- the colour schemes

    @Test
    fun theFirstThemeHasTheExactColoursThatTheAppHadBefore() {
        val teal = THEMES[0]
        assertEquals(LEGACY_LIGHT.size, 34)
        assertEquals(LEGACY_DARK.size, 34)
        for ((dark, legacy) in listOf(false to LEGACY_LIGHT, true to LEGACY_DARK)) {
            val now = teal.roles(dark).named()
            assertEquals(legacy.map { it.first }, now.map { it.first })
            for (i in now.indices) {
                assertEquals("${label(teal, dark)} ${now[i].first}", legacy[i].second.toInt(), now[i].second)
            }
        }
    }

    @Test
    fun everyColourOfEverySchemeIsOpaque() {
        for (t in THEMES) {
            for (dark in modes) {
                for ((name, c) in t.roles(dark).named()) assertEquals("${label(t, dark)} $name: ${hex(c)}", 0xFF, c ushr 24)
            }
        }
    }

    @Test
    fun everyTextColourIsReadableOnTheColourItIsDrawnOn() {
        val pairs: List<Triple<String, (Roles) -> Int, (Roles) -> Int>> = listOf(
            Triple("onPrimary on primary", { r -> r.onPrimary }, { r -> r.primary }),
            Triple("onPrimaryContainer on primaryContainer", { r -> r.onPrimaryContainer }, { r -> r.primaryContainer }),
            Triple("onSecondary on secondary", { r -> r.onSecondary }, { r -> r.secondary }),
            Triple("onSecondaryContainer on secondaryContainer", { r -> r.onSecondaryContainer }, { r -> r.secondaryContainer }),
            Triple("onTertiary on tertiary", { r -> r.onTertiary }, { r -> r.tertiary }),
            Triple("onTertiaryContainer on tertiaryContainer", { r -> r.onTertiaryContainer }, { r -> r.tertiaryContainer }),
            Triple("onBackground on background", { r -> r.onBackground }, { r -> r.background }),
            Triple("onSurface on surface", { r -> r.onSurface }, { r -> r.surface }),
            Triple("onSurfaceVariant on surfaceVariant", { r -> r.onSurfaceVariant }, { r -> r.surfaceVariant }),
            Triple("inverseOnSurface on inverseSurface", { r -> r.inverseOnSurface }, { r -> r.inverseSurface }),
            Triple("inversePrimary on inverseSurface", { r -> r.inversePrimary }, { r -> r.inverseSurface }),
            Triple("onError on error", { r -> r.onError }, { r -> r.error }),
            Triple("onErrorContainer on errorContainer", { r -> r.onErrorContainer }, { r -> r.errorContainer }),
            Triple("onSurface on surfaceBright", { r -> r.onSurface }, { r -> r.surfaceBright }),
            Triple("onSurface on surfaceDim", { r -> r.onSurface }, { r -> r.surfaceDim }),
            Triple("onSurfaceVariant on background", { r -> r.onSurfaceVariant }, { r -> r.background }),
            Triple("primary on background", { r -> r.primary }, { r -> r.background }),
            Triple("primary on surfaceVariant", { r -> r.primary }, { r -> r.surfaceVariant })
        )
        // The cards and bars of the app are drawn in one of these five, with the text colours of the surface on them.
        val containers: List<Pair<String, (Roles) -> Int>> = listOf(
            "surfaceContainerLowest" to { r -> r.surfaceContainerLowest }, "surfaceContainerLow" to { r -> r.surfaceContainerLow },
            "surfaceContainer" to { r -> r.surfaceContainer }, "surfaceContainerHigh" to { r -> r.surfaceContainerHigh },
            "surfaceContainerHighest" to { r -> r.surfaceContainerHighest }
        )
        for (t in THEMES) {
            for (dark in modes) {
                val r = t.roles(dark)
                for ((name, fg, bg) in pairs) {
                    assertTrue("${label(t, dark)}: $name is ${contrast(fg(r), bg(r))}", contrast(fg(r), bg(r)) >= 4.5)
                }
                for ((name, bg) in containers) {
                    for ((text, fg) in listOf<Pair<String, (Roles) -> Int>>("onSurface" to { x -> x.onSurface }, "onSurfaceVariant" to { x -> x.onSurfaceVariant }, "primary" to { x -> x.primary })) {
                        assertTrue("${label(t, dark)}: $text on $name is ${contrast(fg(r), bg(r))}", contrast(fg(r), bg(r)) >= 4.5)
                    }
                }
            }
        }
    }

    @Test
    fun outlinesAreSeenAgainstTheBackground() {
        for (t in THEMES) {
            for (dark in modes) {
                val r = t.roles(dark)
                assertTrue("${label(t, dark)}: ${contrast(r.outline, r.background)}", contrast(r.outline, r.background) >= 3.0)
                assertTrue("${label(t, dark)}: ${contrast(r.outline, r.surfaceContainerLowest)}", contrast(r.outline, r.surfaceContainerLowest) >= 3.0)
            }
        }
    }

    @Test
    fun theLightSchemesAreLightAndTheDarkSchemesAreDark() {
        for (t in THEMES) {
            val light = t.roles(false)
            val dark = t.roles(true)
            assertTrue("${t.id}: light background ${toneOf(light.background)}", toneOf(light.background) > 94.0)
            assertTrue("${t.id}: dark background ${toneOf(dark.background)}", toneOf(dark.background) < 10.0)
            assertTrue("${t.id}: light text", toneOf(light.onBackground) < 15.0)
            assertTrue("${t.id}: dark text", toneOf(dark.onBackground) > 85.0)
            assertEquals(hex(light.background), hex(light.surface))
            assertEquals(hex(dark.background), hex(dark.surface))
        }
    }

    @Test
    fun theSurfacesOfASchemeAreInTheOrderOfTheirNames() {
        for (t in THEMES) {
            val l = t.roles(false)
            val lightTones = listOf(l.surfaceContainerLowest, l.surfaceContainerLow, l.surfaceContainer, l.surfaceContainerHigh, l.surfaceContainerHighest).map { toneOf(it) }
            for (i in 1 until lightTones.size) assertTrue("${t.id} light: $lightTones", lightTones[i] < lightTones[i - 1])
            val d = t.roles(true)
            val darkTones = listOf(d.surfaceContainerLowest, d.surfaceContainerLow, d.surfaceContainer, d.surfaceContainerHigh, d.surfaceContainerHighest).map { toneOf(it) }
            for (i in 1 until darkTones.size) assertTrue("${t.id} dark: $darkTones", darkTones[i] > darkTones[i - 1])
        }
    }

    @Test
    fun theThemesDifferInTheirMainColourInBothModes() {
        for (dark in modes) {
            for (i in THEMES.indices) {
                for (j in i + 1 until THEMES.size) {
                    val d = distance(THEMES[i].roles(dark).primary, THEMES[j].roles(dark).primary)
                    assertTrue("${label(THEMES[i], dark)} and ${THEMES[j].id}: $d", d > 0.04)
                }
            }
        }
        for (t in THEMES) assertTrue(t.id, t.roles(false).primary != t.roles(true).primary)
    }

    @Test
    fun theMainColourOfAThemeHasTheHueOfThatTheme() {
        for (t in THEMES.drop(1).filter { it.chroma >= 0.1 }) {
            for (dark in modes) {
                val h = toLch(t.roles(dark).primary).h
                assertTrue("${label(t, dark)}: hue $h of ${t.hue}", hueGap(h, t.hue) < 8.0)
            }
        }
    }

    @Test
    fun aSchemeIsBuiltOnceAndKept() {
        for (t in THEMES) {
            assertSame(t.id, t.roles(false), t.roles(false))
            assertSame(t.id, t.roles(true), t.roles(true))
        }
    }

    @Test
    fun aThemeWithSchemesOfItsOwnUsesThemAsTheyAre() {
        val light = flatRoles(0xFFFAFAFA.toInt())
        val dark = flatRoles(0xFF101010.toInt())
        val t = ThemeDef("own", 100.0, 0.1, listOf(COLOR_BLACK), light, dark)
        assertSame(light, t.roles(false))
        assertSame(dark, t.roles(true))
        assertEquals(light.background, t.wash(false).bottom)
        assertEquals(dark.background, t.wash(true).bottom)
    }

    // ---- the wash behind a screen

    @Test
    fun theWashFadesIntoTheBackgroundOfTheScheme() {
        for (t in THEMES) {
            for (dark in modes) {
                val w = t.wash(dark)
                assertEquals(label(t, dark), t.roles(dark).background, w.bottom)
                assertEquals(label(t, dark), 0xFF, w.top ushr 24)
            }
        }
    }

    @Test
    fun theWashIsSoftButSeen() {
        for (t in THEMES) {
            for (dark in modes) {
                val w = t.wash(dark)
                val gap = toneOf(w.top) - toneOf(w.bottom)
                // In the light mode the wash is a little darker than the page, in the dark mode a little lighter.
                if (dark) assertTrue("${label(t, dark)}: $gap", gap > 3.0 && gap < 15.0)
                else assertTrue("${label(t, dark)}: $gap", gap < -3.0 && gap > -15.0)
            }
        }
    }

    @Test
    fun textStaysReadableOnTheWashOfEveryTheme() {
        for (t in THEMES) {
            for (dark in modes) {
                val r = t.roles(dark)
                val top = t.wash(dark).top
                assertTrue("${label(t, dark)} onBackground: ${contrast(r.onBackground, top)}", contrast(r.onBackground, top) >= 4.5)
                assertTrue("${label(t, dark)} onSurfaceVariant: ${contrast(r.onSurfaceVariant, top)}", contrast(r.onSurfaceVariant, top) >= 4.5)
                assertTrue("${label(t, dark)} primary: ${contrast(r.primary, top)}", contrast(r.primary, top) >= 4.5)
                assertTrue("${label(t, dark)} outline: ${contrast(r.outline, top)}", contrast(r.outline, top) >= 3.0)
            }
        }
    }

    @Test
    fun theWashHasTheHueOfItsTheme() {
        for (t in THEMES.filter { it.chroma >= 0.09 }) {
            for (dark in modes) {
                val c = toLch(t.wash(dark).top)
                assertTrue("${label(t, dark)}: chroma ${c.c}", c.c > 0.015)
                assertTrue("${label(t, dark)}: hue ${c.h} of ${t.hue}", hueGap(c.h, t.hue) < 12.0)
            }
        }
    }

    @Test
    fun theWashesOfTheThemesDiffer() {
        for (dark in modes) {
            val tops = THEMES.map { it.wash(dark).top }
            assertEquals(dark.toString(), THEMES.size, tops.toSet().size)
        }
    }

    // ---- the colours that the themes were designed with

    /** Fails unless every channel of [actual] is within one step of [expected] (six hex digits): a colour is pinned down, but a rounding at the last step on another machine is no failure. */
    private fun assertColour(message: String, expected: String, actual: Int) {
        val e = expected.toInt(16)
        val near = Math.abs(redOf(e) - redOf(actual)) <= 1 && Math.abs(greenOf(e) - greenOf(actual)) <= 1 &&
            Math.abs(blueOf(e) - blueOf(actual)) <= 1
        assertTrue("$message: expected #$expected, was ${hex(actual)}", near)
    }

    @Test
    fun theSchemesOfTheThemesHaveTheColoursTheyWereDesignedWith() {
        // Per theme the light scheme, then the dark one; each as primary, secondary, tertiary, onBackground, surfaceVariant.
        // If a theme is changed on purpose, this table is what changes with it.
        val designed = mapOf(
            "ocean" to listOf("205CB2 4D5F7B 72537C 181B21 D9E3F4", "A4C8FF B3C8E7 DEBBEA DDE3EB 3F4855"),
            "aurora" to listOf("6B4CAD 615A7A 834E63 1C1B21 E4E0F3", "CDBEFF C9C2E6 F2B5CC E3E2EB 484453"),
            "forest" to listOf("146C34 4D6351 2F666F 181C19 D9E6DB", "87D999 B3CDB8 97D0DA DEE4DE 3F4A41"),
            "sunset" to listOf("9D4400 785747 61612B 211A17 F2DFD5", "FFB690 E4BEAC C9CA91 EAE0DC 53443C"),
            "amber" to listOf("7B5800 695C47 4B6548 1E1B17 E9E2D5", "EBC171 D2C5AC B1CFAE E6E2DC 4B463C"),
            "berry" to listOf("AA2F53 7B545A 7D5629 22191B F4DDE0", "FFB2BF E8BBC2 EBBE8F ECDFE1 554244"),
            "blossom" to listOf("864A75 6D5966 79564C 1F1B1D EBE0E7", "F6B1E1 D7C0CF E6BEB1 E7E0E4 4E444A"),
            "graphite" to listOf("535F6F 5A5F64 625D65 1B1C1D E0E3E6", "B9C7DA C2C7CD CBC5CE E1E3E4 454749")
        )
        // Every theme but the first, which has the colours of 2.6.1 (see the last test of this class).
        assertEquals(THEMES.drop(1).map { it.id }.toSet(), designed.keys)
        for ((id, schemes) in designed) {
            for (dark in modes) {
                val r = themeById(id).roles(dark)
                val actual = listOf(r.primary, r.secondary, r.tertiary, r.onBackground, r.surfaceVariant)
                val expected = schemes[if (dark) 1 else 0].split(" ")
                for (i in actual.indices) assertColour("$id/${if (dark) "dark" else "light"} #$i", expected[i], actual[i])
            }
        }
    }

    @Test
    fun everyColourOfAMadeSchemeIsAtTheToneThatMaterial3GivesItsRole() {
        // The tone of each role in the light and in the dark scheme, as the baseline scheme of Material 3 has it.
        val tones = mapOf(
            "primary" to (40 to 80), "onPrimary" to (100 to 20), "primaryContainer" to (90 to 30),
            "onPrimaryContainer" to (10 to 90), "inversePrimary" to (80 to 40),
            "secondary" to (40 to 80), "onSecondary" to (100 to 20), "secondaryContainer" to (90 to 30),
            "onSecondaryContainer" to (10 to 90),
            "tertiary" to (40 to 80), "onTertiary" to (100 to 20), "tertiaryContainer" to (90 to 30),
            "onTertiaryContainer" to (10 to 90),
            "background" to (98 to 6), "onBackground" to (10 to 90), "surface" to (98 to 6), "onSurface" to (10 to 90),
            "surfaceVariant" to (90 to 30), "onSurfaceVariant" to (30 to 80),
            "inverseSurface" to (20 to 90), "inverseOnSurface" to (95 to 20),
            "outline" to (50 to 60), "outlineVariant" to (80 to 30),
            "surfaceBright" to (98 to 24), "surfaceDim" to (87 to 6), "surfaceContainerLowest" to (100 to 4),
            "surfaceContainerLow" to (96 to 10), "surfaceContainer" to (94 to 12), "surfaceContainerHigh" to (92 to 17),
            "surfaceContainerHighest" to (90 to 22)
        )
        // The four colours of an error are the same in every theme.
        val errors = mapOf(
            false to listOf(0xFFBA1A1AL, 0xFFFFFFFFL, 0xFFFFDAD6L, 0xFF410002L),
            true to listOf(0xFFFFB4ABL, 0xFF690005L, 0xFF93000AL, 0xFFFFDAD6L)
        )
        for (t in THEMES.drop(1)) {
            for (dark in modes) {
                val r = t.roles(dark)
                val named = r.named().toMap()
                assertEquals(label(t, dark), tones.size + 4, named.size)
                for ((role, pair) in tones) {
                    val colour = named.getValue(role)
                    val want = (if (dark) pair.second else pair.first).toDouble()
                    assertEquals("${label(t, dark)} $role ${hex(colour)}", want, toneOf(colour), 0.6)
                }
                val fixed = errors.getValue(dark).map { it.toInt() }
                assertEquals(label(t, dark), fixed, listOf(r.error, r.onError, r.errorContainer, r.onErrorContainer))
            }
        }
    }

    @Test
    fun theWashesOfTheThemesHaveTheColoursTheyWereDesignedWith() {
        // Per theme the upper edge of the wash in the light mode, then in the dark mode.
        val designed = mapOf(
            "teal" to "C5F0F0 003030", "ocean" to "DBEAFF 0D2A53", "aurora" to "EAE4FF 302150",
            "forest" to "CBF2D1 093015", "sunset" to "FFE3D4 4B1C00", "amber" to "FBE6BF 392700",
            "berry" to "FFE1E5 4F1524", "blossom" to "FFDFF5 3D2135", "graphite" to "E1E9F2 252A32"
        )
        assertEquals(THEMES.map { it.id }.toSet(), designed.keys)
        for ((id, tops) in designed) {
            val (light, dark) = tops.split(" ")
            assertColour("$id/light", light, themeById(id).wash(false).top)
            assertColour("$id/dark", dark, themeById(id).wash(true).top)
        }
    }

    // ---- the wash of a cover

    @Test
    fun theWashOfACoverEndsInTheBackgroundThatWasGiven() {
        for (dark in modes) {
            val w = coverWash(Tint(120.0, 0.1), dark, 0xFF123456.toInt())
            assertEquals(0xFF123456.toInt(), w.bottom)
            assertEquals(0xFF, w.top ushr 24)
        }
    }

    @Test
    fun textStaysReadableOnTheWashOfAnyCover() {
        for (t in THEMES) {
            for (dark in modes) {
                val r = t.roles(dark)
                for (h in 0 until 360 step 15) {
                    for (chroma in listOf(0.0, 0.03, 0.08, 0.15, 0.3)) {
                        val top = coverWash(Tint(h.toDouble(), chroma), dark, r.background).top
                        val where = "${label(t, dark)} hue $h chroma $chroma"
                        assertTrue("$where onBackground: ${contrast(r.onBackground, top)}", contrast(r.onBackground, top) >= 4.5)
                        assertTrue("$where onSurfaceVariant: ${contrast(r.onSurfaceVariant, top)}", contrast(r.onSurfaceVariant, top) >= 4.5)
                        assertTrue("$where primary: ${contrast(r.primary, top)}", contrast(r.primary, top) >= 4.5)
                    }
                }
            }
        }
    }

    @Test
    fun theWashOfACoverKeepsTheHueOfTheCover() {
        for (dark in modes) {
            for (h in 0 until 360 step 15) {
                val c = toLch(coverWash(Tint(h.toDouble(), 0.15), dark, COLOR_BLACK).top)
                assertTrue("dark=$dark hue $h: chroma ${c.c}", c.c > 0.03)
                assertTrue("dark=$dark hue $h: got ${c.h}", hueGap(c.h, h.toDouble()) < 8.0)
            }
        }
    }

    @Test
    fun aGreyCoverGivesAGreyWashAtTheToneThatWasChosenForTheMode() {
        val light = coverWash(Tint(10.0, 0.0), false, COLOR_WHITE).top
        val dark = coverWash(Tint(10.0, 0.0), true, COLOR_BLACK).top
        assertEquals(redOf(light), greenOf(light))
        assertEquals(greenOf(light), blueOf(light))
        assertEquals(redOf(dark), greenOf(dark))
        assertEquals(greenOf(dark), blueOf(dark))
        assertEquals(90.0, toneOf(light), 0.6)
        assertEquals(24.0, toneOf(dark), 0.6)
    }

    @Test
    fun theWashOfACoverGrowsWithItsChromaUpToACap() {
        // At a very light or a very dark tone a screen cannot show much chroma in every hue; these are hues that can show the cap.
        for (dark in modes) {
            val hue = if (dark) 30.0 else 120.0
            fun top(chroma: Double) = coverWash(Tint(hue, chroma), dark, COLOR_BLACK).top
            val faint = toLch(top(0.02)).c
            val middle = toLch(top(0.05)).c
            val strong = toLch(top(0.1)).c
            assertTrue("dark=$dark: $faint $middle $strong", faint < middle && middle < strong)
            // Above the cap more chroma changes nothing at all, and the cap is not very high.
            assertEquals(top(0.3), top(0.5))
            assertEquals(top(0.2), top(0.5))
            assertTrue("dark=$dark: ${toLch(top(0.5)).c}", toLch(top(0.5)).c <= (if (dark) 0.12 else 0.09) + 0.01)
            assertTrue("dark=$dark: ${toLch(top(0.5)).c}", toLch(top(0.5)).c >= (if (dark) 0.12 else 0.09) - 0.01)
        }
    }

    @Test
    fun theWashOfACoverHasTheColoursItWasDesignedWith() {
        // The hue and the chroma of a cover, then the upper edge of its wash in the light mode and in the dark mode:
        // an ordinary chroma (a little less of it in the wash), a chroma above the cap, a faint one and another hue.
        val designed = listOf(
            Triple(Tint(30.0, 0.05), "FFDAD4", "4F322C"),
            Triple(Tint(200.0, 0.30), "93F2F6", "004143"),
            Triple(Tint(300.0, 0.02), "E4E1EE", "3B3742"),
            Triple(Tint(120.0, 0.10), "D9EAA6", "333E00")
        )
        for ((tint, light, dark) in designed) {
            assertColour("hue ${tint.hue} chroma ${tint.chroma} light", light, coverWash(tint, false, COLOR_WHITE).top)
            assertColour("hue ${tint.hue} chroma ${tint.chroma} dark", dark, coverWash(tint, true, COLOR_BLACK).top)
        }
    }

    // ---- the colour of a cover

    private fun solid(c: Int, n: Int = 100) = IntArray(n) { c }

    private fun pixel(l: Double, c: Double, h: Double) = lchColor(l, c, h)

    @Test
    fun aPictureWithoutPixelsHasNoTint() {
        assertNull(coverTint(IntArray(0)))
    }

    @Test
    fun greysBlackAndWhiteHaveNoTint() {
        assertNull(coverTint(solid(COLOR_BLACK)))
        assertNull(coverTint(solid(COLOR_WHITE)))
        assertNull(coverTint(solid(opaque(128, 128, 128))))
        assertNull(coverTint(IntArray(256) { opaque(it, it, it) }))
    }

    @Test
    fun aSolidPictureGivesItsOwnHueAndChroma() {
        for (h in 0 until 360 step 15) {
            val p = pixel(0.6, 0.12, h.toDouble())
            val own = toLch(p)
            val tint = coverTint(solid(p))
            assertNotNull("hue $h", tint)
            assertEquals("hue $h", 0.0, hueGap(tint!!.hue, own.h), 1e-6)
            assertEquals("hue $h chroma", own.c, tint.chroma, 1e-9)
            assertTrue("hue $h: ${tint.hue}", tint.hue >= 0.0 && tint.hue < 360.0)
        }
    }

    @Test
    fun aLightColourAndADarkColourStillCount() {
        val light = pixel(0.9, 0.08, 100.0)
        val dark = pixel(0.25, 0.08, 280.0)
        assertTrue(toLch(light).l in 0.8..0.97)
        assertTrue(toLch(dark).l in 0.12..0.4)
        assertEquals(0.0, hueGap(coverTint(solid(light))!!.hue, toLch(light).h), 1e-6)
        assertEquals(0.0, hueGap(coverTint(solid(dark))!!.hue, toLch(dark).h), 1e-6)
    }

    @Test
    fun nearlyBlackAndNearlyWhitePixelsSayNothingAboutAColour() {
        val black = pixel(0.10, 0.02, 30.0)
        val white = pixel(0.985, 0.012, 90.0)
        assertTrue("${toLch(black).l}", toLch(black).l < 0.12 && toLch(black).c > 0.0)
        assertTrue("${toLch(white).l}", toLch(white).l > 0.97 && toLch(white).c > 0.0)
        val vivid = pixel(0.5, 0.2, 260.0)
        // Thousands of them next to one vivid pixel: if they counted, they would outweigh it and the picture would have no colour at all.
        val picture = IntArray(2001) { if (it == 0) vivid else if (it % 2 == 0) black else white }
        val tint = coverTint(picture)
        assertNotNull(tint)
        assertEquals(0.0, hueGap(tint!!.hue, toLch(vivid).h), 1e-6)
        assertNull(coverTint(IntArray(2000) { if (it % 2 == 0) black else white }))
    }

    @Test
    fun seeThroughPixelsAreLeftOutAndTheHalfOpaqueOnesAreNot() {
        val red = pixel(0.6, 0.2, 30.0)
        val green = pixel(0.6, 0.1, 140.0)
        fun withAlpha(c: Int, a: Int) = (c and 0xFFFFFF) or (a shl 24)
        assertNull(coverTint(solid(withAlpha(red, 0))))
        assertNull(coverTint(solid(withAlpha(red, 127))))
        assertNotNull(coverTint(solid(withAlpha(red, 128))))
        assertNotNull(coverTint(solid(withAlpha(red, 255))))
        // A see-through red next to an opaque green is a green picture, however much red there is.
        val picture = IntArray(1001) { if (it == 0) green else withAlpha(red, 100) }
        assertEquals(0.0, hueGap(coverTint(picture)!!.hue, toLch(green).h), 1e-6)
    }

    @Test
    fun theMoreVividColourWinsOverTheMoreCommonOne() {
        val red = pixel(0.55, 0.2, 30.0)
        val green = pixel(0.6, 0.05, 140.0)
        val picture = IntArray(100) { if (it < 30) red else green }
        val tint = coverTint(picture)!!
        assertEquals(0.0, hueGap(tint.hue, toLch(red).h), 1e-6)
        assertEquals(toLch(red).c, tint.chroma, 1e-9)
    }

    @Test
    fun aSmallVividLogoOnAGreyCoverIsTheColourOfTheCover() {
        val grey = opaque(128, 128, 128)
        val red = pixel(0.55, 0.2, 30.0)
        val picture = IntArray(1000) { if (it < 50) red else grey }
        val tint = coverTint(picture)!!
        assertEquals(0.0, hueGap(tint.hue, toLch(red).h), 1e-6)
    }

    @Test
    fun aSlightlyColouredGreyDoesNotBeatAFewVividPixels() {
        val bluish = pixel(0.6, 0.012, 250.0)
        val orange = pixel(0.7, 0.16, 60.0)
        val picture = IntArray(1000) { if (it < 20) orange else bluish }
        assertEquals(0.0, hueGap(coverTint(picture)!!.hue, toLch(orange).h), 1e-6)
    }

    @Test
    fun aFaintColourIsNoColourButASlightlyStrongerOneIs() {
        assertNull(coverTint(solid(pixel(0.6, 0.02, 200.0))))
        val tint = coverTint(solid(pixel(0.6, 0.045, 200.0)))
        assertNotNull(tint)
        assertEquals(0.045, tint!!.chroma, 0.004)
    }

    @Test
    fun aSingleMutedPixelIsEnoughForATint() {
        val tint = coverTint(intArrayOf(pixel(0.6, 0.05, 40.0)))
        assertNotNull(tint)
        assertTrue("${tint!!.hue}", hueGap(tint.hue, 40.0) < 6.0)
        assertEquals(0.05, tint.chroma, 0.005)
    }

    @Test
    fun aCloudOfNeighbouringHuesBeatsOneHueThatIsMoreCommonThanAnyOfThem() {
        // Three neighbouring hue bins of three pixels each hold nine together; one far-away hue has five pixels, more than
        // any single bin of the cloud but fewer than the cloud: the cloud is the colour of the picture.
        val cloud = listOf(97.0, 112.0, 127.0).flatMap { h -> List(3) { pixel(0.6, 0.1, h) } }
        val alone = List(5) { pixel(0.6, 0.1, 248.0) }
        val tint = coverTint((alone + cloud).toIntArray())
        assertNotNull(tint)
        assertTrue("${tint!!.hue}", hueGap(tint.hue, 112.0) < 6.0)
    }

    @Test
    fun neighbouringHuesAreMergedIntoOne() {
        val a = pixel(0.6, 0.12, 100.0)
        val b = pixel(0.6, 0.12, 112.0)
        val tint = coverTint(IntArray(100) { if (it % 2 == 0) a else b })!!
        // Between the two and about in the middle of them.
        assertEquals("${tint.hue}", 106.0, tint.hue, 3.0)
        assertEquals(0.12, tint.chroma, 0.01)
    }

    @Test
    fun theHueIsFoundAcrossTheEndOfTheCircle() {
        val a = pixel(0.6, 0.12, 352.0)
        val b = pixel(0.6, 0.12, 8.0)
        val tint = coverTint(IntArray(100) { if (it % 2 == 0) a else b })!!
        assertTrue("${tint.hue}", tint.hue >= 0.0 && tint.hue < 360.0)
        assertTrue("${tint.hue}", hueGap(tint.hue, 0.0) < 3.0)
    }

    @Test
    fun theHuesOfTwoFarApartColoursAreNotAveraged() {
        // Red and cyan are opposite: the average would be a grey or something in between, never one of them is lost.
        val red = pixel(0.6, 0.15, 30.0)
        val cyan = pixel(0.6, 0.1, 210.0)
        val tint = coverTint(IntArray(100) { if (it < 60) red else cyan })!!
        assertEquals(0.0, hueGap(tint.hue, toLch(red).h), 1e-6)
    }

    @Test
    fun theOrderOfThePixelsDoesNotMatter() {
        val colours = listOf(pixel(0.6, 0.15, 30.0), pixel(0.5, 0.1, 40.0), pixel(0.7, 0.08, 200.0), opaque(120, 120, 120), pixel(0.4, 0.2, 25.0))
        val rnd = Random(7)
        val picture = IntArray(500) { colours[rnd.nextInt(colours.size)] }
        val first = coverTint(picture)!!
        val shuffled = picture.toMutableList().also { it.shuffle(Random(99)) }.toIntArray()
        val second = coverTint(shuffled)!!
        assertEquals(first.hue, second.hue, 1e-9)
        assertEquals(first.chroma, second.chroma, 1e-9)
    }

    @Test
    fun theChromaOfATintIsTheAverageOfTheVividPixelsThatMadeIt() {
        val strong = pixel(0.6, 0.18, 60.0)
        val weaker = pixel(0.6, 0.09, 60.0)
        val tint = coverTint(IntArray(100) { if (it % 2 == 0) strong else weaker })!!
        // Weighted by the square of the chroma, so nearer to the stronger one than to the plain mean of the two.
        val c1 = toLch(strong).c
        val c2 = toLch(weaker).c
        val expected = (c1 * c1 * c1 + c2 * c2 * c2) / (c1 * c1 + c2 * c2)
        assertEquals(expected, tint.chroma, 1e-6)
        assertTrue(tint.chroma > (c1 + c2) / 2.0)
    }

    // ---- the colours of the web pages

    @Test
    fun theFirstThemeLeavesThePageAsItAlwaysWas() {
        for (dark in modes) {
            assertNull(webColors(THEMES[0], dark))
            assertEquals("", webColorList(THEMES[0], dark))
        }
    }

    @Test
    fun everyOtherThemeColoursEveryVariableOfThePage() {
        assertEquals(11, WEB_VARS.size)
        assertEquals(WEB_VARS.size, WEB_VARS.toSet().size)
        for (t in THEMES.drop(1)) {
            for (dark in modes) {
                val colours = webColors(t, dark)
                assertNotNull(label(t, dark), colours)
                assertEquals(label(t, dark), WEB_VARS.size, colours!!.size)
                for (c in colours) assertEquals("${label(t, dark)}: ${hex(c)}", 0xFF, c ushr 24)
            }
        }
    }

    @Test
    fun thePageColoursAreTheRolesOfTheThemeThatTheyStandFor() {
        for (t in THEMES.drop(1)) {
            for (dark in modes) {
                val r = t.roles(dark)
                val c = webColors(t, dark)!!
                val at = { name: String -> c[WEB_VARS.indexOf(name)] }
                val where = label(t, dark)
                assertEquals("$where bg", r.background, at("bg"))
                assertEquals("$where fg", r.onBackground, at("fg"))
                assertEquals("$where mu", r.onSurfaceVariant, at("mu"))
                assertEquals("$where card", if (dark) r.surfaceContainer else r.surfaceContainerLowest, at("card"))
                assertEquals("$where ac", r.primary, at("ac"))
                assertEquals("$where bd", r.outlineVariant, at("bd"))
                assertEquals("$where sel", r.secondaryContainer, at("sel"))
                assertEquals("$where on-sel", r.onSecondaryContainer, at("on-sel"))
                assertEquals("$where head", r.surfaceContainerHigh, at("head"))
                assertEquals("$where zebra", r.surfaceContainerLow, at("zebra"))
            }
        }
    }

    @Test
    fun theColourOfANoteLiesBetweenThePageAndTheSelection() {
        for (t in THEMES.drop(1)) {
            for (dark in modes) {
                val r = t.roles(dark)
                val note = webColors(t, dark)!![WEB_VARS.indexOf("note")]
                val a = luminance(r.background)
                val b = luminance(r.secondaryContainer)
                val n = luminance(note)
                assertTrue("${label(t, dark)}: $a $n $b", n > Math.min(a, b) && n < Math.max(a, b))
                assertTrue("${label(t, dark)}: not the colour of the page", note != r.background)
            }
        }
    }

    @Test
    fun textOnThePageIsReadableOnEveryColourItIsDrawnOn() {
        for (t in THEMES.drop(1)) {
            for (dark in modes) {
                val c = webColors(t, dark)!!
                val at = { name: String -> c[WEB_VARS.indexOf(name)] }
                val pairs = listOf(
                    "fg" to "bg", "fg" to "card", "fg" to "head", "fg" to "zebra", "fg" to "note", "fg" to "sel",
                    "mu" to "bg", "mu" to "card", "mu" to "head", "mu" to "zebra", "mu" to "note",
                    "ac" to "bg", "ac" to "card", "on-sel" to "sel"
                )
                for ((fg, bg) in pairs) {
                    assertTrue("${label(t, dark)}: $fg on $bg is ${contrast(at(fg), at(bg))}", contrast(at(fg), at(bg)) >= 4.5)
                }
            }
        }
    }

    @Test
    fun theColourListIsSixHexDigitsForEveryVariable() {
        for (t in THEMES.drop(1)) {
            for (dark in modes) {
                val parts = webColorList(t, dark).split(",")
                assertEquals(label(t, dark), WEB_VARS.size, parts.size)
                val colours = webColors(t, dark)!!
                for (i in parts.indices) {
                    assertTrue("${label(t, dark)}: ${parts[i]}", Regex("[0-9a-f]{6}").matches(parts[i]))
                    assertEquals(label(t, dark), colours[i] and 0xFFFFFF, parts[i].toInt(16))
                }
            }
        }
    }

    @Test
    fun theColourListKeepsTheZerosAtTheStartOfAColour() {
        val t = ThemeDef("zeros", 0.0, 0.0, listOf(COLOR_BLACK), flatRoles(0xFF0B1313.toInt()), flatRoles(0xFF000000.toInt()))
        assertEquals("0b1313", webColorList(t, false).split(",")[0])
        assertEquals("000000", webColorList(t, true).split(",")[0])
        // Every colour of a scheme of one colour is the same, and it is 808080.
        assertEquals("808080", webColorList(t, false).split(",")[1])
        assertEquals(11, webColorList(t, true).split(",").size)
    }

    @Test
    fun theColoursOfTheLightAndTheDarkPageDiffer() {
        for (t in THEMES.drop(1)) {
            assertTrue(t.id, webColorList(t, false) != webColorList(t, true))
            for (i in WEB_VARS.indices) assertTrue("${t.id} ${WEB_VARS[i]}", webColors(t, false)!![i] != webColors(t, true)!![i])
        }
    }

    // ---- the colours that the first theme had in 2.6.1 (Theme.kt before the themes), role by role

    private val LEGACY_LIGHT: List<Pair<String, Long>> = listOf(
        "primary" to 0xFF0B6E6EL, "onPrimary" to 0xFFFFFFFFL, "primaryContainer" to 0xFFBFF0ECL,
        "onPrimaryContainer" to 0xFF00201FL, "inversePrimary" to 0xFF62D5CFL, "secondary" to 0xFF4A6362L,
        "onSecondary" to 0xFFFFFFFFL, "secondaryContainer" to 0xFFCCE8E6L, "onSecondaryContainer" to 0xFF051F1FL,
        "tertiary" to 0xFF3E6482L, "onTertiary" to 0xFFFFFFFFL, "tertiaryContainer" to 0xFFCDE5FFL,
        "onTertiaryContainer" to 0xFF001D32L, "background" to 0xFFF4F8F8L, "onBackground" to 0xFF161D1DL,
        "surface" to 0xFFF4F8F8L, "onSurface" to 0xFF161D1DL, "surfaceVariant" to 0xFFDAE5E4L,
        "onSurfaceVariant" to 0xFF3F4948L, "inverseSurface" to 0xFF2B3231L, "inverseOnSurface" to 0xFFECF2F1L,
        "error" to 0xFFBA1A1AL, "onError" to 0xFFFFFFFFL, "errorContainer" to 0xFFFFDAD6L,
        "onErrorContainer" to 0xFF410002L, "outline" to 0xFF6F7979L, "outlineVariant" to 0xFFBEC9C8L,
        "surfaceBright" to 0xFFF4F8F8L, "surfaceDim" to 0xFFD5DBDBL, "surfaceContainerLowest" to 0xFFFFFFFFL,
        "surfaceContainerLow" to 0xFFEEF4F3L, "surfaceContainer" to 0xFFE8EFEEL, "surfaceContainerHigh" to 0xFFE2E9E8L,
        "surfaceContainerHighest" to 0xFFDDE4E3L
    )

    private val LEGACY_DARK: List<Pair<String, Long>> = listOf(
        "primary" to 0xFF62D5CFL, "onPrimary" to 0xFF003735L, "primaryContainer" to 0xFF00504EL,
        "onPrimaryContainer" to 0xFFBFF0ECL, "inversePrimary" to 0xFF0B6E6EL, "secondary" to 0xFFB0CCCAL,
        "onSecondary" to 0xFF1B3534L, "secondaryContainer" to 0xFF324B4AL, "onSecondaryContainer" to 0xFFCCE8E6L,
        "tertiary" to 0xFFA5CAEEL, "onTertiary" to 0xFF0A334FL, "tertiaryContainer" to 0xFF254A67L,
        "onTertiaryContainer" to 0xFFCDE5FFL, "background" to 0xFF0B1313L, "onBackground" to 0xFFDDE4E3L,
        "surface" to 0xFF0B1313L, "onSurface" to 0xFFDDE4E3L, "surfaceVariant" to 0xFF3F4948L,
        "onSurfaceVariant" to 0xFFBEC9C8L, "inverseSurface" to 0xFFDDE4E3L, "inverseOnSurface" to 0xFF2B3231L,
        "error" to 0xFFFFB4ABL, "onError" to 0xFF690005L, "errorContainer" to 0xFF93000AL,
        "onErrorContainer" to 0xFFFFDAD6L, "outline" to 0xFF899392L, "outlineVariant" to 0xFF3F4948L,
        "surfaceBright" to 0xFF2A3434L, "surfaceDim" to 0xFF0B1313L, "surfaceContainerLowest" to 0xFF070E0EL,
        "surfaceContainerLow" to 0xFF111A1AL, "surfaceContainer" to 0xFF151F1FL, "surfaceContainerHigh" to 0xFF1F2929L,
        "surfaceContainerHighest" to 0xFF2A3434L
    )
}
