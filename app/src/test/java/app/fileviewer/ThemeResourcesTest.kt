package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The themes are kept in three places that nothing but these tests holds together: the catalog in code, the resources of the
 * launcher icons (drawn by tools/build_icons.py) and the entries of the manifest. This is where they are compared, from the
 * files themselves, so that a theme added to one and forgotten in another fails here and not on a phone.
 */
class ThemeResourcesTest {
    private val android = "http://schemas.android.com/apk/res/android"

    /** The folder with settings.gradle.kts: the tests run in the folder of the module, or in the project's own. */
    private fun root(): File {
        var d: File? = File(System.getProperty("user.dir")).absoluteFile
        while (d != null) {
            if (File(d, "settings.gradle.kts").isFile) return d
            d = d.parentFile
        }
        throw AssertionError("settings.gradle.kts not found above " + System.getProperty("user.dir"))
    }

    private fun main(path: String) = File(root(), "app/src/main/$path")

    private fun res(path: String) = File(root(), "app/src/main/res/$path")

    private fun text(f: File): String {
        assertTrue("missing: $f", f.isFile)
        return f.readText(Charsets.UTF_8)
    }

    /** The ending of the names of the files of a theme: none for the default theme, which keeps the names it always had. */
    private fun suffix(t: ThemeDef) = if (t.id == DEFAULT_THEME) "" else "_" + t.id

    private fun hex(c: Int) = "#%06X".format(c and 0xFFFFFF)

    private fun xml(f: File): Element {
        assertTrue("missing: $f", f.isFile)
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        return factory.newDocumentBuilder().parse(f).documentElement
    }

    private fun Element.children(tag: String): List<Element> {
        val out = ArrayList<Element>()
        val all = getElementsByTagName(tag)
        for (i in 0 until all.length) out.add(all.item(i) as Element)
        return out
    }

    private fun Element.attr(name: String): String = getAttributeNS(android, name)

    // ---- the files of the icons

    @Test
    fun everyThemeHasAllTheFilesOfItsIcon() {
        assertTrue(res("drawable/ic_launcher_monochrome.xml").isFile)
        for (t in THEMES) {
            val s = suffix(t)
            val files = mutableListOf(
                "drawable/ic_launcher_background$s.xml", "drawable/ic_launcher_foreground$s.xml", "drawable/ic_logo_mark$s.xml",
                "mipmap-anydpi-v26/ic_launcher$s.xml", "mipmap-anydpi-v26/ic_launcher${s}_round.xml"
            )
            for (d in listOf("mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi")) {
                files.add("mipmap-$d/ic_launcher$s.png")
                files.add("mipmap-$d/ic_launcher${s}_round.png")
            }
            for (f in files) assertTrue("${t.id}: $f", res(f).isFile)
        }
    }

    @Test
    fun theLegacyIconsOfAThemeHaveTheSizesOfTheirDensities() {
        val sizes = mapOf("mdpi" to 48, "hdpi" to 72, "xhdpi" to 96, "xxhdpi" to 144, "xxxhdpi" to 192)
        for (t in THEMES) {
            for ((d, px) in sizes) {
                for (name in listOf("ic_launcher${suffix(t)}.png", "ic_launcher${suffix(t)}_round.png")) {
                    val bytes = res("mipmap-$d/$name").readBytes()
                    // A PNG starts with its signature and an IHDR chunk, which has the width and the height.
                    assertEquals(0x89, bytes[0].toInt() and 0xFF)
                    assertEquals('P'.code, bytes[1].toInt())
                    fun int(at: Int) = ((bytes[at].toInt() and 0xFF) shl 24) or ((bytes[at + 1].toInt() and 0xFF) shl 16) or
                        ((bytes[at + 2].toInt() and 0xFF) shl 8) or (bytes[at + 3].toInt() and 0xFF)
                    assertEquals("${t.id} $d $name width", px, int(16))
                    assertEquals("${t.id} $d $name height", px, int(20))
                }
            }
        }
    }

    @Test
    fun theAdaptiveIconOfAThemeUsesTheLayersOfThatTheme() {
        for (t in THEMES) {
            val s = suffix(t)
            for (name in listOf("ic_launcher$s.xml", "ic_launcher${s}_round.xml")) {
                val doc = xml(res("mipmap-anydpi-v26/$name"))
                assertEquals("adaptive-icon", doc.tagName)
                assertEquals("@drawable/ic_launcher_background$s", doc.children("background").single().attr("drawable"))
                assertEquals("@drawable/ic_launcher_foreground$s", doc.children("foreground").single().attr("drawable"))
                assertEquals("@drawable/ic_launcher_monochrome", doc.children("monochrome").single().attr("drawable"))
            }
        }
    }

    @Test
    fun theBackgroundOfAnIconIsTheGradientOfItsTheme() {
        val stop = Regex("""android:offset="[^"]+"\s+android:color="(#[0-9A-Fa-f]{6})"""")
        for (t in THEMES) {
            val stops = stop.findAll(text(res("drawable/ic_launcher_background${suffix(t)}.xml"))).map { it.groupValues[1].uppercase() }.toList()
            assertEquals("${t.id}: the gradient of the icon", t.gradient.map { hex(it) }, stops)
        }
    }

    @Test
    fun theMarkOfAThemeHasTheColoursOfItsIconsForeground() {
        val colour = Regex("""(?:fillColor|strokeColor)="(#[0-9A-Fa-f]{6,8})"""")
        for (t in THEMES) {
            val s = suffix(t)
            val foreground = colour.findAll(text(res("drawable/ic_launcher_foreground$s.xml"))).map { it.groupValues[1].uppercase() }.toSet()
            val mark = colour.findAll(text(res("drawable/ic_logo_mark$s.xml"))).map { it.groupValues[1].uppercase() }.toSet()
            assertEquals("${t.id}: the colours of the mark", foreground, mark)
            // White sheet, its fold and two shades of the theme for the list.
            assertTrue("${t.id}: $foreground", foreground.size in 3..4)
            assertTrue("${t.id}: the sheet is white", "#FFFFFF" in foreground)
        }
    }

    @Test
    fun theIconsOfDifferentThemesDiffer() {
        val marks = THEMES.map { text(res("drawable/ic_logo_mark${suffix(it)}.xml")) }
        assertEquals(THEMES.size, marks.toSet().size)
        val backgrounds = THEMES.map { text(res("drawable/ic_launcher_background${suffix(it)}.xml")) }
        assertEquals(THEMES.size, backgrounds.toSet().size)
    }

    @Test
    fun theWindowColoursOfTheStylesAreThoseOfTheFirstTheme() {
        // Painted before the first frame of the app, so that nothing flashes: the background and the main colour of the first theme.
        val teal = themeById(DEFAULT_THEME)
        fun colours(folder: String): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for (e in xml(res("$folder/colors.xml")).children("color")) out[e.getAttribute("name")] = e.textContent.trim().uppercase()
            return out
        }
        for ((folder, dark) in listOf("values" to false, "values-night" to true)) {
            val c = colours(folder)
            assertEquals(folder, "#FF" + hex(teal.roles(dark).background).substring(1), c["list_background"])
            assertEquals(folder, "#FF" + hex(teal.roles(dark).primary).substring(1), c["list_primary"])
        }
    }

    // ---- the manifest

    @Test
    fun theManifestHasOneLauncherEntryForEveryIconAndOnlyTheFirstIsOn() {
        val manifest = xml(main("AndroidManifest.xml"))
        val aliases = manifest.children("activity-alias")
        assertEquals(THEMES.size, aliases.size)
        assertEquals(THEMES.map { "." + iconAliasName(it.id) }, aliases.map { it.attr("name") })
        for ((i, alias) in aliases.withIndex()) {
            val t = THEMES[i]
            val where = alias.attr("name")
            assertEquals(where, ".HostActivity", alias.attr("targetActivity"))
            assertEquals(where, "true", alias.attr("exported"))
            assertEquals(where, if (t.id == DEFAULT_THEME) "true" else "false", alias.attr("enabled"))
            assertEquals(where, "@mipmap/ic_launcher${suffix(t)}", alias.attr("icon"))
            assertEquals(where, "@mipmap/ic_launcher${suffix(t)}_round", alias.attr("roundIcon"))
            val actions = alias.children("action").map { it.attr("name") }
            val categories = alias.children("category").map { it.attr("name") }
            assertTrue(where, "android.intent.action.MAIN" in actions)
            assertTrue(where, "android.intent.category.LAUNCHER" in categories)
        }
    }

    @Test
    fun onlyTheAliasesAreOnTheLauncherAndTheScreenKeepsItsFilters() {
        val manifest = xml(main("AndroidManifest.xml"))
        val activities = manifest.children("activity")
        val host = activities.single { it.attr("name") == ".HostActivity" }
        // The screen is reached by the aliases and by "Open with" / "Share", and never by an entry of its own.
        for (a in activities) {
            assertFalse(a.attr("name"), a.children("category").any { it.attr("name") == "android.intent.category.LAUNCHER" })
        }
        val actions = host.children("action").map { it.attr("name") }
        assertTrue("android.intent.action.VIEW" in actions)
        assertTrue("android.intent.action.SEND" in actions)
        // No alias is named like the class of the screen: the name MainActivity belongs to the alias of the first icon.
        assertFalse(manifest.children("activity-alias").any { it.attr("name") == ".HostActivity" })
        assertTrue(text(main("java/app/fileviewer/MainActivity.kt")).contains("class HostActivity"))
    }

    // ---- the strings and the code that name the themes

    private fun strings(folder: String): Map<String, String> {
        val doc = xml(res("$folder/strings.xml"))
        val out = LinkedHashMap<String, String>()
        for (e in doc.children("string")) out[e.getAttribute("name")] = e.textContent
        return out
    }

    @Test
    fun everyThemeHasANameInBothLanguages() {
        for (folder in listOf("values", "values-ru")) {
            val s = strings(folder)
            val names = THEMES.map { s["theme_${it.id}"] }
            for ((i, n) in names.withIndex()) assertTrue("$folder: theme_${THEMES[i].id}", !n.isNullOrBlank())
            assertEquals("$folder: the names differ", THEMES.size, names.toSet().size)
        }
    }

    @Test
    fun theTextsOfTheAppearanceScreenAreInBothLanguages() {
        val keys = listOf(
            "menu_appearance", "appearance_title", "appearance_theme", "appearance_mode", "mode_system", "mode_light", "mode_dark",
            "appearance_cover", "appearance_cover_hint", "appearance_icon", "appearance_icon_hint", "icon_failed"
        )
        for (folder in listOf("values", "values-ru")) {
            val s = strings(folder)
            for (k in keys) assertTrue("$folder: $k", !s[k].isNullOrBlank())
        }
        // The Russian ones are Russian.
        val ru = strings("values-ru")
        for (k in keys) assertTrue("values-ru: $k", ru[k]!!.any { it in 'а'..'я' || it in 'А'..'Я' })
    }

    @Test
    fun theCodeKnowsTheResourcesOfEveryTheme() {
        val icons = text(main("java/app/fileviewer/AppIcons.kt"))
        val screen = text(main("java/app/fileviewer/AppearanceScreen.kt"))
        for (t in THEMES.drop(1)) {
            assertTrue("${t.id}: mark", icons.contains("\"${t.id}\" -> R.drawable.ic_logo_mark_${t.id}"))
            assertTrue("${t.id}: name", screen.contains("\"${t.id}\" -> R.string.theme_${t.id}"))
        }
        assertTrue(icons.contains("else -> R.drawable.ic_logo_mark\n"))
        assertTrue(screen.contains("else -> R.string.theme_teal"))
    }

    // ---- the page of the web viewer

    @Test
    fun theViewerPageHasEveryVariableThatThemesColour() {
        val page = text(main("assets/viewer.html"))
        for (name in WEB_VARS) assertTrue("--$name", page.contains("--$name:"))
        // The script of the page lists them in the same order as the app sends the colours.
        val listed = Regex("""var TN=\[([^\]]*)]""").find(page)!!.groupValues[1].split(",").map { it.trim().trim('\'') }
        assertEquals(WEB_VARS, listed)
    }
}
