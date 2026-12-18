package app.fileviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.util.regex.Pattern
import javax.xml.parsers.DocumentBuilderFactory

/**
 * What the compiler of Kotlin does not see and the build of the resources finds out only on the server, after the push: a vector
 * icon with a broken path, a string that exists in one language only, a placeholder lost in a translation, a text the resource
 * compiler refuses, a name in the code that no file defines. All of it is checked here, from the files themselves.
 */
class ResourcesTest {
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

    private fun res(path: String = "") = File(root(), "app/src/main/res/$path")

    private fun parse(f: File): Element {
        assertTrue("missing: $f", f.isFile)
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = true
        return factory.newDocumentBuilder().parse(f).documentElement
    }

    private fun Element.kids(): List<Element> {
        val out = ArrayList<Element>()
        val all = childNodes
        for (i in 0 until all.length) {
            val n = all.item(i)
            if (n.nodeType == Node.ELEMENT_NODE) out.add(n as Element)
        }
        return out
    }

    private fun Element.all(tag: String): List<Element> {
        val out = ArrayList<Element>()
        val all = getElementsByTagName(tag)
        for (i in 0 until all.length) out.add(all.item(i) as Element)
        return out
    }

    private fun Element.attr(name: String): String = getAttributeNS(android, name)

    private fun files(dir: File, ending: String): List<File> =
        (dir.listFiles() ?: emptyArray()).filter { it.isFile && it.name.endsWith(ending) }.sortedBy { it.name }

    private fun folders(dir: File): List<File> =
        (dir.listFiles() ?: emptyArray()).filter { it.isDirectory }.sortedBy { it.name }

    // ---- the paths of the vector icons

    /** How many numbers each command of a path takes. */
    private val takes = mapOf('M' to 2, 'L' to 2, 'H' to 1, 'V' to 1, 'C' to 6, 'S' to 4, 'Q' to 4, 'T' to 2, 'A' to 7, 'Z' to 0)

    private val number = Pattern.compile("[+-]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?")

    /** What is wrong with the data of a path, or null when it is right: it has to start with a move, use known commands and give each as many numbers as it takes. */
    private fun pathProblem(d: String): String? {
        val m = number.matcher(d)
        var command = ' '
        var count = 0
        var commands = 0

        fun lacking(): String? {
            if (command == ' ') return null
            val n = takes.getValue(command.uppercaseChar())
            if (n == 0) return if (count != 0) "numbers after '$command'" else null
            if (count == 0 || count % n != 0) return "'$command' has $count numbers, which is not a whole number of groups of $n"
            return null
        }

        var i = 0
        while (i < d.length) {
            val c = d[i]
            if (c == ' ' || c == ',' || c == '\n' || c == '\r' || c == '\t') {
                i++
            } else if (c.uppercaseChar() in takes) {
                lacking()?.let { return it }
                if (commands == 0 && c != 'M' && c != 'm') return "does not begin with a move"
                command = c
                count = 0
                commands++
                i++
            } else {
                m.region(i, d.length)
                if (!m.lookingAt()) return "unexpected '$c' at $i"
                if (command == ' ') return "numbers before the first command"
                val value = m.group().toDouble()
                // The two flags of an arc are 0 or 1.
                val place = count % 7
                if (command.uppercaseChar() == 'A' && (place == 3 || place == 4) && value != 0.0 && value != 1.0) {
                    return "a flag of an arc is ${m.group()}, not 0 or 1"
                }
                count++
                i = m.end()
            }
        }
        lacking()?.let { return it }
        return if (commands == 0) "no commands" else null
    }

    @Test
    fun theCheckOfPathsAcceptsWhatItShouldAndRefusesWhatItShould() {
        assertNull(pathProblem("M0,0L10,10"))
        assertNull(pathProblem("M2,12a10,10 0 1,0 20,0a10,10 0 1,0 -20,0z"))
        assertNull(pathProblem("m1 1 2 2 3 3"))
        assertNull(pathProblem("M1,1h5v5H1zM8,8l1,1"))
        assertNull(pathProblem("M.5.5L1e1,-2E-1"))
        assertNull(pathProblem("M1,1C1,2 3,4 5,6S7,8 9,10Q1,2 3,4T5,6"))
        assertNotNull(pathProblem(""))
        assertNotNull(pathProblem("L1,1"))
        assertNotNull(pathProblem("M1"))
        assertNotNull(pathProblem("M1,2,3"))
        assertNotNull(pathProblem("M1,1L2"))
        assertNotNull(pathProblem("M1,1L"))
        assertNotNull(pathProblem("M1,1 x2,2"))
        assertNotNull(pathProblem("M1,1z2"))
        assertNotNull(pathProblem("M1,1a1,1 0 2,0 3,3"))
        assertNotNull(pathProblem("M1,1a1,1 0 1,0 3"))
        assertNotNull(pathProblem("M1,1L1,--2"))
        assertNotNull(pathProblem("1,1M2,2"))
    }

    @Test
    fun everyPathOfEveryDrawableCanBeRead() {
        val problems = ArrayList<String>()
        var paths = 0
        for (dir in folders(res()).filter { it.name.startsWith("drawable") }) {
            for (f in files(dir, ".xml")) {
                val root = parse(f)
                for (tag in listOf("path", "clip-path")) {
                    for (e in root.all(tag)) {
                        val d = e.attr("pathData")
                        if (d.isEmpty()) continue
                        paths++
                        pathProblem(d)?.let { problems.add("${dir.name}/${f.name}: $it") }
                    }
                }
            }
        }
        assertTrue("only $paths paths were looked at", paths > 50)
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun theIconsOfTheInterfaceAreOfOneKind() {
        // The icons are tinted in code, so they are black, 24 by 24, and drawn the same way; the launcher icons and the logo are not among them.
        var seen = 0
        val problems = ArrayList<String>()
        for (f in files(res("drawable"), ".xml")) {
            if (!f.name.startsWith("ic_") || f.name.startsWith("ic_launcher") || f.name.startsWith("ic_logo")) continue
            seen++
            val root = parse(f)
            if (root.tagName != "vector") problems.add("${f.name}: not a vector")
            if (root.attr("width") != "24dp" || root.attr("height") != "24dp") problems.add("${f.name}: not 24dp")
            if (root.attr("viewportWidth") != "24" || root.attr("viewportHeight") != "24") problems.add("${f.name}: viewport is not 24")
            val paths = root.all("path")
            if (paths.isEmpty()) problems.add("${f.name}: no path")
            for (p in paths) {
                for (colour in listOf("strokeColor", "fillColor")) {
                    val c = p.attr(colour)
                    if (c.isNotEmpty() && c != "#FF000000") problems.add("${f.name}: $colour is $c")
                }
                if (p.attr("strokeColor").isEmpty() && p.attr("fillColor").isEmpty()) problems.add("${f.name}: a path that cannot be seen")
            }
        }
        assertTrue("only $seen icons were looked at", seen > 40)
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    // ---- the texts

    private class Entry(val kind: String, val translatable: Boolean, val items: List<Pair<String, String>>) {
        /** The only text of a string, the text for a quantity of a plurals. */
        fun text(quantity: String = "") = items.first { it.first == quantity }.second
    }

    /** What a file of strings defines, by "kind:name". */
    private fun entries(f: File): Map<String, Entry> {
        val out = LinkedHashMap<String, Entry>()
        for (e in parse(f).kids()) {
            val kind = e.tagName
            if (kind != "string" && kind != "plurals" && kind != "string-array") continue
            val items = if (kind == "string") listOf("" to e.textContent) else e.kids().map { it.getAttribute("quantity") to it.textContent }
            val key = kind + ":" + e.getAttribute("name")
            assertFalse("defined twice in $f: $key", out.containsKey(key))
            out[key] = Entry(kind, e.getAttribute("translatable") != "false", items)
        }
        return out
    }

    private val english get() = entries(res("values/strings.xml"))

    private val russian get() = entries(res("values-ru/strings.xml"))

    private val placeholder = Pattern.compile("%(?:\\d+\\$)?[-#+ 0,(]*\\d*(?:\\.\\d+)?[a-zA-Z]")

    private fun placeholders(text: String): List<String> {
        val m = placeholder.matcher(text.replace("%%", ""))
        val out = ArrayList<String>()
        while (m.find()) out.add(m.group())
        return out.sorted()
    }

    @Test
    fun everyTextIsInBothLanguagesAndOnlyThere() {
        val en = english
        val ru = russian
        val needed = en.filterValues { it.translatable }.keys
        assertTrue("not translated: ${needed - ru.keys}", ru.keys.containsAll(needed))
        assertTrue("only in Russian: ${ru.keys - en.keys}", en.keys.containsAll(ru.keys))
        // What is not translated is the name of the app and the like, nothing else.
        assertEquals(setOf("string:app_name", "string:page_counter"), en.filterValues { !it.translatable }.keys)
        assertTrue(en.size > 300)
    }

    @Test
    fun aTranslationKeepsThePlaceholdersOfTheOriginal() {
        val en = english
        val ru = russian
        val problems = ArrayList<String>()
        for ((key, e) in en) {
            val r = ru[key] ?: continue
            if (e.kind == "string") {
                if (placeholders(e.text()) != placeholders(r.text())) problems.add("$key: ${placeholders(e.text())} and ${placeholders(r.text())}")
            } else if (e.kind == "plurals") {
                // The "other" form is the one every language has; the other forms of a language may do without a number ("one" in particular).
                val want = placeholders(e.text("other"))
                for ((q, t) in r.items) if (q != "one" && placeholders(t) != want) problems.add("$key/$q: ${placeholders(t)}, expected $want")
                for ((q, t) in e.items) if (q != "one" && placeholders(t) != want) problems.add("$key/$q (original): ${placeholders(t)}, expected $want")
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun everyLanguageHasTheFormsOfPluralsItNeeds() {
        val problems = ArrayList<String>()
        for ((key, e) in english) if (e.kind == "plurals" && e.items.map { it.first }.toSet() != setOf("one", "other")) problems.add("en $key: ${e.items.map { it.first }}")
        for ((key, e) in russian) {
            if (e.kind == "plurals" && e.items.map { it.first }.toSet() != setOf("one", "few", "many", "other")) problems.add("ru $key: ${e.items.map { it.first }}")
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun theTextsAreWrittenTheWayTheResourceCompilerWantsThem() {
        val problems = ArrayList<String>()
        val apostrophe = Pattern.compile("(?<!\\\\)'")
        val quote = Pattern.compile("(?<!\\\\)\"")
        for ((file, map) in listOf("values" to english, "values-ru" to russian)) {
            for ((key, e) in map) {
                for ((q, t) in e.items) {
                    val name = "$file $key" + if (q.isEmpty()) "" else "/$q"
                    val quoted = t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")
                    // An apostrophe and a double quote have to be written with a backslash, unless the whole text is in double quotes.
                    if (!quoted && apostrophe.matcher(t).find()) problems.add("$name: an apostrophe without a backslash")
                    if (!quoted && quote.matcher(t).find()) problems.add("$name: a quote without a backslash")
                    // A text that starts with @ or ? is taken for a reference to another resource.
                    if (t.startsWith("@") || t.startsWith("?")) problems.add("$name: starts with ${t[0]}")
                    // More than one placeholder has to be numbered (%1$s, %2$s).
                    val found = placeholders(t)
                    if (found.size > 1 && found.any { !it.contains('$') }) problems.add("$name: several placeholders, not numbered")
                    // A percent sign that is not part of a placeholder has to be written twice.
                    if (t.replace("%%", "").replace(placeholder.toRegex(), "").contains('%')) problems.add("$name: a stray %")
                    if (t.isBlank()) problems.add("$name: empty")
                }
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    // ---- the names in the code and in the files

    /** What the files define, by kind: "string", "plurals", "drawable", "mipmap", ... (a dot in a name is written as an underscore in code). */
    private fun defined(): Map<String, Set<String>> {
        val out = HashMap<String, MutableSet<String>>()
        fun add(kind: String, name: String) {
            out.getOrPut(kind) { HashSet() }.add(name.replace('.', '_'))
        }
        for (dir in folders(res())) {
            val kind = dir.name.substringBefore('-')
            for (f in (dir.listFiles() ?: emptyArray()).filter { it.isFile }) {
                if (kind != "values") {
                    add(kind, f.name.substringBefore('.'))
                    continue
                }
                for (e in parse(f).kids()) {
                    val k = when (e.tagName) {
                        "string-array", "integer-array", "array" -> "array"
                        "string", "plurals", "color", "style", "dimen", "bool", "integer" -> e.tagName
                        else -> continue
                    }
                    add(k, e.getAttribute("name"))
                }
            }
        }
        return out
    }

    private val kinds = "string|plurals|drawable|mipmap|color|style|xml|raw|array|dimen|bool|integer|layout|anim|menu"

    private fun kotlinFiles(dir: File): List<File> {
        val out = ArrayList<File>()
        for (f in (dir.listFiles() ?: emptyArray()).sortedBy { it.name }) {
            if (f.isDirectory) out.addAll(kotlinFiles(f)) else if (f.name.endsWith(".kt")) out.add(f)
        }
        return out
    }

    @Test
    fun everyResourceUsedInTheCodeIsDefined() {
        val known = defined()
        val ref = Regex("(?<![\\w.])R\\.($kinds)\\.(\\w+)")
        val problems = ArrayList<String>()
        var looked = 0
        for (f in kotlinFiles(main("java"))) {
            for (m in ref.findAll(f.readText(Charsets.UTF_8))) {
                looked++
                val kind = m.groupValues[1]
                val name = m.groupValues[2]
                if (known[kind]?.contains(name) != true) problems.add("${f.name}: R.$kind.$name")
            }
        }
        assertTrue("only $looked references were looked at", looked > 100)
        assertTrue("used and not defined:\n" + problems.distinct().joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun everyResourceUsedInTheFilesIsDefined() {
        val known = defined()
        val ref = Regex("@($kinds)/([\\w.]+)")
        val problems = ArrayList<String>()
        val inspected = ArrayList<File>()
        inspected.add(main("AndroidManifest.xml"))
        for (dir in folders(res())) inspected.addAll(files(dir, ".xml"))
        var looked = 0
        for (f in inspected) {
            for (m in ref.findAll(f.readText(Charsets.UTF_8))) {
                looked++
                val kind = m.groupValues[1]
                val name = m.groupValues[2].replace('.', '_')
                if (known[kind]?.contains(name) != true) problems.add("${f.parentFile.name}/${f.name}: @$kind/${m.groupValues[2]}")
            }
        }
        assertTrue("only $looked references were looked at", looked > 50)
        assertTrue("used and not defined:\n" + problems.distinct().joinToString("\n"), problems.isEmpty())
    }

    // ---- the equalizer

    @Test
    fun everyPresetOfTheEqualizerHasItsNameOnTheScreen() {
        // The screen writes the name of a preset with a resource that the code picks by the id of the preset; a preset that is added to the logic
        // and not to that choice would be shown as "Custom".
        val code = main("java/app/fileviewer/PlayerSound.kt").readText(Charsets.UTF_8)
        val picked = Regex("\"(\\w+)\"\\s*->\\s*R\\.string\\.(\\w+)").findAll(code).associate { it.groupValues[1] to it.groupValues[2] }
        val known = defined()["string"].orEmpty()
        for (preset in EQ_PRESETS) {
            assertEquals("the name that is shown for the preset ${preset.id}", "eq_" + preset.id, picked[preset.id])
            assertTrue("no text eq_${preset.id}", known.contains("eq_" + preset.id))
        }
        assertEquals("the name that is shown for the levels set by hand", "eq_custom", Regex("else\\s*->\\s*R\\.string\\.(\\w+)").find(code)?.groupValues?.get(1))
    }

    // ---- the manifest

    @Test
    fun theManifestAsksForTheAudioOfTheDeviceAndForNothingThatWritesIt() {
        val permissions = LinkedHashMap<String, String>()
        for (e in parse(main("AndroidManifest.xml")).kids()) {
            if (e.tagName == "uses-permission") permissions[e.attr("name")] = e.attr("maxSdkVersion")
        }
        // From Android 13 the audio of the device has a permission of its own; before that it is the permission to read the storage.
        assertEquals("", permissions["android.permission.READ_MEDIA_AUDIO"])
        assertEquals("32", permissions["android.permission.READ_EXTERNAL_STORAGE"])
        for (never in listOf(
            "android.permission.WRITE_EXTERNAL_STORAGE", "android.permission.MANAGE_EXTERNAL_STORAGE",
            "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO", "android.permission.ACCESS_MEDIA_LOCATION"
        )) {
            assertFalse(never, permissions.containsKey(never))
        }
    }
}
