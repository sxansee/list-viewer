package app.fileviewer

/*
 * Naming the files of songs after their tags: "Artist - Title.mp3". A template says how a name is put together from the tags; [planRenames] works
 * out the new name of every file (what a file name cannot hold is changed, empty tags leave no gaps behind, two files never get one name) so that the
 * screen can show it before anything is renamed. Like the rest of the logic of the music part this knows nothing about Android, so the tests run it directly.
 */

/** What a template can use. [tag] is the word between the braces: "{artist}". */
enum class NameToken(val tag: String) {
    ARTIST("artist"),
    TITLE("title"),
    ALBUM("album"),
    ALBUM_ARTIST("albumartist"),
    TRACK("track"),
    DISC("disc"),
    YEAR("year")
}

/** The templates that the screen offers first. */
val NAME_PRESETS: List<String> = listOf(
    "{artist} - {title}",
    "{track} {title}",
    "{track} - {artist} - {title}",
    "{artist} - {album} - {track} - {title}",
    "{album} - {track} - {title}"
)

/** The longest a name may be, without its ending: the systems allow 255 bytes for the whole name, and room is left for a number and the ending. */
const val NAME_MAX_BYTES = 200

/** What the tags of [song] give to a template. A track number is two digits at least ("03"); what the song does not have is left out. */
fun tokensOf(song: Song): Map<NameToken, String> {
    val out = LinkedHashMap<NameToken, String>()
    out[NameToken.TITLE] = song.title
    song.artist?.takeIf { it.isNotBlank() }?.let { out[NameToken.ARTIST] = it }
    song.album?.takeIf { it.isNotBlank() }?.let { out[NameToken.ALBUM] = it }
    song.albumArtist?.takeIf { it.isNotBlank() }?.let { out[NameToken.ALBUM_ARTIST] = it }
    if (song.track > 0) out[NameToken.TRACK] = if (song.track < 10) "0" + song.track else song.track.toString()
    if (song.disc > 0) out[NameToken.DISC] = song.disc.toString()
    if (song.year > 0) out[NameToken.YEAR] = song.year.toString()
    return out
}

private val TOKENS_BY_TAG: Map<String, NameToken> = NameToken.entries.associateBy { it.tag }

/** True when the template names at least one tag: a template without any would give every file the same name. */
fun isUsableTemplate(template: String): Boolean = Regex("\\{([a-z]+)}").findAll(template).any { it.groupValues[1] in TOKENS_BY_TAG }

/** The template with its tags put in; a tag that is not known stays as it was typed, a tag that the song does not have is nothing. */
fun expandTemplate(template: String, tokens: Map<NameToken, String>): String {
    val sb = StringBuilder()
    var i = 0
    while (i < template.length) {
        val ch = template[i]
        if (ch == '{') {
            val close = template.indexOf('}', i + 1)
            if (close > i) {
                val token = TOKENS_BY_TAG[template.substring(i + 1, close)]
                if (token != null) {
                    sb.append(tokens[token].orEmpty())
                    i = close + 1
                    continue
                }
            }
        }
        sb.append(ch)
        i++
    }
    return sb.toString()
}

private const val NOT_IN_NAMES = "\\/:*?\"<>|"
private val WHITE = Regex("[\\s\\u00A0]+")
private val EMPTY_BRACKETS = Regex("\\(\\s*\\)|\\[\\s*]|\\{\\s*}")
private val DASH_RUN = Regex("\\s*[-–—]\\s*(?:[-–—]\\s*)+")
private val EDGE_START = Regex("^[\\s\\-–—_.]+")
private val EDGE_END = Regex("[\\s\\-–—_.,]+$")

/**
 * [text] as a file name (without its ending): the characters that no file name can hold ( \ / : * ? " < > | and the control characters) become
 * an underscore, tabs and breaks are spaces, spaces are single, the brackets that have nothing in them go, a run of dashes that an empty tag left behind is one dash, and no
 * dash, dot or space stands at the ends. It is cut to [NAME_MAX_BYTES] bytes without breaking a character.
 */
fun tidyName(text: String): String {
    val sb = StringBuilder(text.length)
    for (ch in text) sb.append(if (ch.isWhitespace()) ' ' else if (ch < ' ' || ch == '\u007F' || ch in NOT_IN_NAMES) '_' else ch)
    var s = sb.toString().replace(WHITE, " ")
    // Brackets that held an empty tag may hold only spaces (or a dash that stands alone) once the others are gone: a few rounds settle it.
    for (round in 0 until 3) {
        val before = s
        s = EMPTY_BRACKETS.replace(s, "").replace(WHITE, " ")
        s = DASH_RUN.replace(s, " - ")
        s = EDGE_START.replace(s, "")
        s = EDGE_END.replace(s, "")
        if (s == before) break
    }
    return cutBytes(s, NAME_MAX_BYTES).trimEnd(' ', '.', '_', '-', '–', '—', ',')
}

/** [s] cut to at most [max] bytes in UTF-8, whole characters only. */
internal fun cutBytes(s: String, max: Int): String {
    var bytes = 0
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        val n = when {
            cp < 0x80 -> 1
            cp < 0x800 -> 2
            cp < 0x10000 -> 3
            else -> 4
        }
        if (bytes + n > max) break
        bytes += n
        i += Character.charCount(cp)
    }
    return s.substring(0, i)
}

/** The ending of a file name with its dot (".mp3"), or nothing when there is none; a name that only begins with a dot has no ending. */
fun endingOf(fileName: String): String {
    val dot = fileName.lastIndexOf('.')
    return if (dot > 0 && dot < fileName.length - 1) fileName.substring(dot) else ""
}

/** The name that the template gives to a file, with the ending it has; null when the tags give nothing to make a name of. */
fun renamedName(template: String, fileName: String, tokens: Map<NameToken, String>): String? {
    val base = tidyName(expandTemplate(template, tokens))
    if (base.isEmpty()) return null
    return base + endingOf(fileName)
}

/** A file to be named: [key] says which one it is (the address of the song), [group] the folder it lies in (names are only taken in the folder). */
class RenameSource(val key: String, val group: String, val fileName: String, val tokens: Map<NameToken, String>)

enum class RenameState {
    /** The file gets a new name. */
    CHANGE,

    /** The file has this name already. */
    SAME,

    /** The tags give nothing to make a name of: the file keeps its name. */
    EMPTY
}

class RenamePlan(val key: String, val oldName: String, val newName: String, val state: RenameState)

/**
 * The new name of each of [sources], in their order. [taken] holds the names that the files of each folder (by [RenameSource.group]) have now, so that no file
 * is given a name that another file in its folder already has, and no two files of the batch are given one name: a name that is taken gets " (2)", " (3)" and so on
 * before its ending. Capitals do not make names different (a card with a simple file system would not tell them apart).
 */
fun planRenames(sources: List<RenameSource>, template: String, taken: Map<String, Collection<String>>): List<RenamePlan> {
    val occupied = HashMap<String, HashSet<String>>()
    fun folder(group: String): HashSet<String> = occupied.getOrPut(group) {
        val s = HashSet<String>()
        taken[group]?.forEach { s.add(it.lowercase()) }
        s
    }
    val states = arrayOfNulls<RenameState>(sources.size)
    val wanted = arrayOfNulls<String>(sources.size)
    // The files that keep their name keep it for the others too.
    val used = HashMap<String, HashSet<String>>()
    for ((i, s) in sources.withIndex()) {
        val n = renamedName(template, s.fileName, s.tokens)
        wanted[i] = n
        when {
            n == null -> states[i] = RenameState.EMPTY
            n == s.fileName -> states[i] = RenameState.SAME
        }
        if (states[i] != null) used.getOrPut(s.group) { HashSet() }.add(s.fileName.lowercase())
    }
    val out = ArrayList<RenamePlan>(sources.size)
    for ((i, s) in sources.withIndex()) {
        val state = states[i]
        if (state != null) {
            out.add(RenamePlan(s.key, s.fileName, wanted[i] ?: s.fileName, state))
            continue
        }
        val goal = wanted[i] ?: s.fileName
        val ending = endingOf(goal)
        val base = goal.substring(0, goal.length - ending.length)
        val here = folder(s.group)
        val others = used.getOrPut(s.group) { HashSet() }
        val own = s.fileName.lowercase()
        var name = goal
        var n = 2
        while (name.lowercase() != own && (name.lowercase() in here || name.lowercase() in others)) {
            name = cutBytes(base, NAME_MAX_BYTES - 6).trimEnd() + " (" + n + ")" + ending
            n++
        }
        others.add(name.lowercase())
        if (name == s.fileName) out.add(RenamePlan(s.key, s.fileName, name, RenameState.SAME)) else out.add(RenamePlan(s.key, s.fileName, name, RenameState.CHANGE))
    }
    return out
}
