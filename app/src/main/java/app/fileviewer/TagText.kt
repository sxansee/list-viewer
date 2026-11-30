package app.fileviewer

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/*
 * The text side of tags: how the formats store text, the genre table of ID3, and repairing text that was read with the wrong
 * code page ("Ïåñíÿ" for "Песня"), which is what old tags of Russian music look like in anything that does not guess.
 */

internal val UTF8: Charset = Charsets.UTF_8
internal val LATIN1: Charset = Charsets.ISO_8859_1

/**
 * UTF-8 text. A text that is not valid UTF-8 (an old program wrote its own code page into a field that says UTF-8) is read
 * byte for byte as Latin-1: nothing is lost that way, and the text can still be repaired with [reread].
 */
internal fun decodeUtf8Lenient(b: ByteArray, off: Int = 0, len: Int = b.size - off): String {
    return try {
        UTF8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(b, off, len))
            .toString()
    } catch (e: CharacterCodingException) {
        String(b, off, len, LATIN1)
    }
}

/* ---------- ID3 text ---------- */

/** UTF-16 text that starts with a byte order mark (or, against the rules, without one: then it is little endian). */
internal fun decodeUtf16(b: ByteArray, off: Int, len: Int): String {
    if (len >= 2) {
        val b0 = u8(b, off)
        val b1 = u8(b, off + 1)
        if (b0 == 0xFF && b1 == 0xFE) return String(b, off + 2, len - 2, Charsets.UTF_16LE)
        if (b0 == 0xFE && b1 == 0xFF) return String(b, off + 2, len - 2, Charsets.UTF_16BE)
    }
    return String(b, off, len, Charsets.UTF_16LE)
}

/**
 * The text in [len] bytes of [b] from [off] in an ID3 encoding: 0 is Latin-1, 1 is UTF-16 with a byte order mark, 2 is UTF-16
 * big endian, 3 is UTF-8. The text must not contain the zero that ends it.
 */
internal fun decodeId3Text(b: ByteArray, off: Int, len: Int, encoding: Int): String {
    if (len <= 0) return ""
    return when (encoding) {
        1 -> decodeUtf16(b, off, len)
        2 -> String(b, off, len, Charsets.UTF_16BE)
        3 -> decodeUtf8Lenient(b, off, len)
        else -> String(b, off, len, LATIN1)
    }
}

/** How many bytes the zero that ends a string takes in the encoding: two for UTF-16, one for the others. */
internal fun terminatorSize(encoding: Int): Int = if (encoding == 1 || encoding == 2) 2 else 1

/** Where the string that starts at [from] ends: at its terminator, or at [end] when there is none. UTF-16 strings end on an even step. */
internal fun findTerminator(b: ByteArray, from: Int, end: Int, encoding: Int): Int {
    var i = from
    if (terminatorSize(encoding) == 2) {
        while (i + 1 < end) {
            if (b[i].toInt() == 0 && b[i + 1].toInt() == 0) return i
            i += 2
        }
        return end
    }
    while (i < end) {
        if (b[i].toInt() == 0) return i
        i++
    }
    return end
}

/** The strings of a text frame from [from] until [end]: a frame can hold several, each ended by a zero. Empty ones are left out. */
internal fun readStrings(b: ByteArray, from: Int, end: Int, encoding: Int): List<String> {
    val out = ArrayList<String>()
    var pos = from
    while (pos < end) {
        val stop = findTerminator(b, pos, end, encoding)
        val text = decodeId3Text(b, pos, stop - pos, encoding)
        if (text.isNotEmpty()) out.add(text)
        pos = stop + terminatorSize(encoding)
    }
    return out
}

internal fun utf16WithBom(text: String): ByteArray {
    val body = text.toByteArray(Charsets.UTF_16LE)
    val out = ByteArray(body.size + 2)
    out[0] = 0xFF.toByte()
    out[1] = 0xFE.toByte()
    System.arraycopy(body, 0, out, 2, body.size)
    return out
}

/**
 * The encoding byte and the bytes of [text] for a frame of ID3v2.[version]. Plain ASCII goes as Latin-1, which every player
 * reads; anything else as UTF-16 with a byte order mark in 2.3 and as UTF-8 in 2.4, where that is allowed.
 */
internal fun encodeId3Text(text: String, version: Int): Pair<Int, ByteArray> {
    if (text.all { it.code < 0x80 }) return Pair(0, text.toByteArray(LATIN1))
    return if (version >= 4) Pair(3, text.toByteArray(UTF8)) else Pair(1, utf16WithBom(text))
}

/* ---------- Genres ---------- */

/** The genres that an ID3v1 tag (and, as "(17)", ID3v2) refers to by number, with the extension that Winamp added. */
internal val ID3_GENRES: List<String> = listOf(
    "Blues", "Classic Rock", "Country", "Dance", "Disco", "Funk", "Grunge", "Hip-Hop", "Jazz", "Metal",
    "New Age", "Oldies", "Other", "Pop", "R&B", "Rap", "Reggae", "Rock", "Techno", "Industrial",
    "Alternative", "Ska", "Death Metal", "Pranks", "Soundtrack", "Euro-Techno", "Ambient", "Trip-Hop", "Vocal", "Jazz+Funk",
    "Fusion", "Trance", "Classical", "Instrumental", "Acid", "House", "Game", "Sound Clip", "Gospel", "Noise",
    "Alternative Rock", "Bass", "Soul", "Punk", "Space", "Meditative", "Instrumental Pop", "Instrumental Rock", "Ethnic", "Gothic",
    "Darkwave", "Techno-Industrial", "Electronic", "Pop-Folk", "Eurodance", "Dream", "Southern Rock", "Comedy", "Cult", "Gangsta",
    "Top 40", "Christian Rap", "Pop/Funk", "Jungle", "Native American", "Cabaret", "New Wave", "Psychedelic", "Rave", "Showtunes",
    "Trailer", "Lo-Fi", "Tribal", "Acid Punk", "Acid Jazz", "Polka", "Retro", "Musical", "Rock & Roll", "Hard Rock",
    "Folk", "Folk-Rock", "National Folk", "Swing", "Fast Fusion", "Bebop", "Latin", "Revival", "Celtic", "Bluegrass",
    "Avantgarde", "Gothic Rock", "Progressive Rock", "Psychedelic Rock", "Symphonic Rock", "Slow Rock", "Big Band", "Chorus", "Easy Listening", "Acoustic",
    "Humour", "Speech", "Chanson", "Opera", "Chamber Music", "Sonata", "Symphony", "Booty Bass", "Primus", "Porn Groove",
    "Satire", "Slow Jam", "Club", "Tango", "Samba", "Folklore", "Ballad", "Power Ballad", "Rhythmic Soul", "Freestyle",
    "Duet", "Punk Rock", "Drum Solo", "A Cappella", "Euro-House", "Dance Hall", "Goa", "Drum & Bass", "Club-House", "Hardcore",
    "Terror", "Indie", "BritPop", "Afro-Punk", "Polsk Punk", "Beat", "Christian Gangsta Rap", "Heavy Metal", "Black Metal", "Crossover",
    "Contemporary Christian", "Christian Rock", "Merengue", "Salsa", "Thrash Metal", "Anime", "JPop", "Synthpop"
)

/** The genre that the number [index] stands for, or null for a number that is not in the table. */
internal fun genreName(index: Int): String? = ID3_GENRES.getOrNull(index)

/**
 * The genre as a person reads it. ID3v2 allows "(17)" and "(17)Rock" (a number, with the name that refines it), "(RX)" and
 * "(CR)", and a bare number; everything else is the name itself.
 */
fun genreText(raw: String): String {
    var s = raw.trim()
    if (s.isEmpty()) return ""
    val names = ArrayList<String>()
    while (s.startsWith("(") && !s.startsWith("((")) {
        val close = s.indexOf(')')
        if (close < 0) break
        val ref = s.substring(1, close)
        val name = when {
            ref == "RX" -> "Remix"
            ref == "CR" -> "Cover"
            ref.isNotEmpty() && ref.all { it in '0'..'9' } -> genreName(ref.toIntOrNull() ?: -1)
            else -> null
        }
        if (name != null) names.add(name)
        s = s.substring(close + 1)
    }
    if (s.startsWith("((")) s = s.substring(1)
    s = s.trim()
    if (s.isNotEmpty()) {
        // A bare number is a reference too.
        if (names.isEmpty() && s.all { it in '0'..'9' }) return genreName(s.toIntOrNull() ?: -1) ?: s
        return s
    }
    return names.joinToString("; ")
}

/** The genres that the editor offers when someone types: the usual ones, in the form that other programs write. */
val COMMON_GENRES: List<String> = listOf(
    "Alternative", "Ambient", "Blues", "Chanson", "Children's Music", "Classical", "Country", "Dance", "Disco", "Electronic",
    "Folk", "Funk", "Hard Rock", "Heavy Metal", "Hip-Hop", "House", "Indie", "Instrumental", "Jazz", "Latin",
    "Lo-Fi", "Metal", "New Age", "Opera", "Pop", "Pop-Folk", "Punk", "R&B", "Rap", "Reggae",
    "Rock", "Rock & Roll", "Soul", "Soundtrack", "Speech", "Synthpop", "Techno", "Trance", "World"
)

/* ---------- Fields ---------- */

private val MULTI_LINE = setOf(TagField.COMMENT, TagField.LYRICS)
private val NUMBERS = setOf(TagField.TRACK, TagField.TRACK_TOTAL, TagField.DISC, TagField.DISC_TOTAL)

/**
 * [text] as it is stored in [field]: one line (a comment and lyrics keep their lines), without the zero characters that no
 * format can hold, without space around it, and, for a number, the digits only.
 */
fun cleanFieldText(field: TagField, text: String): String {
    var t = text.replace("\u0000", "")
    if (field in NUMBERS) return t.filter { it in '0'..'9' }.take(9)
    if (field in MULTI_LINE) {
        t = t.replace("\r\n", "\n").replace('\r', '\n')
        return t.trim()
    }
    return t.replace(Regex("[\\t\\r\\n]+"), " ").trim()
}

/* ---------- Text read with the wrong code page ---------- */

private val WIN1251: Charset by lazy { Charset.forName("windows-1251") }
private val KOI8R: Charset by lazy { Charset.forName("KOI8-R") }
private val CP866: Charset by lazy { Charset.forName("IBM866") }

/**
 * The mistakes that are made with Russian text, and the way back from each: the text is turned into the bytes it was made
 * from and the bytes are read again with the right code page.
 */
enum class Reread {
    /** Windows-1251 bytes that were read as Latin-1: what an old tag of "ISO-8859-1" looks like ("Ïåñíÿ"). */
    LATIN1_AS_WIN1251,

    /** KOI8-R bytes that were read as Latin-1 ("ðÅÓÎÑ"). */
    LATIN1_AS_KOI8R,

    /** DOS (CP866) bytes that were read as Latin-1. */
    LATIN1_AS_CP866,

    /** UTF-8 bytes that were read as Latin-1 ("ÐÐµÑÐ½Ñ"). */
    LATIN1_AS_UTF8,

    /** UTF-8 bytes that were read as Windows-1251 and then saved again as text ("РџРµСЃРЅСЏ"). */
    WIN1251_AS_UTF8
}

private fun strictUtf8(bytes: ByteArray): String? = try {
    UTF8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString()
} catch (e: CharacterCodingException) {
    null
}

private fun isCyrillic(c: Char): Boolean = c in 'Ѐ'..'ӿ'

private fun isLetterLike(c: Char): Boolean = c.isLetter()

/** True for a text without control characters other than line breaks (a repaired text full of them is not a repair). */
private fun hasNoControls(s: String): Boolean = s.none { (it.code < 0x20 && it != '\n' && it != '\r' && it != '\t') || it in '\u007F'..'\u009F' || it == '�' }

/**
 * [text] read again as [how], or null when that cannot be done (the text is not made of the characters that way needs) or when
 * the result is no better: the same text, one with control characters in it, and, for the Cyrillic code pages, one without a
 * Cyrillic letter.
 */
fun reread(text: String, how: Reread): String? {
    if (text.isEmpty()) return null
    val result: String = when (how) {
        Reread.LATIN1_AS_WIN1251, Reread.LATIN1_AS_KOI8R, Reread.LATIN1_AS_CP866, Reread.LATIN1_AS_UTF8 -> {
            if (text.any { it.code > 0xFF }) return null
            val bytes = text.toByteArray(LATIN1)
            when (how) {
                Reread.LATIN1_AS_WIN1251 -> String(bytes, WIN1251)
                Reread.LATIN1_AS_KOI8R -> String(bytes, KOI8R)
                Reread.LATIN1_AS_CP866 -> String(bytes, CP866)
                else -> strictUtf8(bytes) ?: return null
            }
        }
        Reread.WIN1251_AS_UTF8 -> {
            if (!WIN1251.newEncoder().canEncode(text)) return null
            strictUtf8(text.toByteArray(WIN1251)) ?: return null
        }
    }
    if (result == text || !hasNoControls(result)) return null
    val cyrillicWanted = how != Reread.LATIN1_AS_UTF8
    if (cyrillicWanted && result.none { isCyrillic(it) }) return null
    return result
}

/** True for a text that looks like the result of such a mistake: accented Latin letters and nothing else, or control characters between them. */
fun looksBroken(text: String): Boolean {
    if (text.any { it in '\u0080'..'\u009F' }) return true
    if (text.any { isCyrillic(it) }) return false
    val letters = text.filter { isLetterLike(it) }
    if (letters.length < 2) return false
    val accented = letters.count { it in 'À'..'ÿ' }
    return accented >= 2 && accented * 2 >= letters.length
}

/** [fields] with every value that can be read again as [how] replaced by the result; the others stay as they are. */
fun rereadAll(fields: Map<TagField, String>, how: Reread): Map<TagField, String> =
    fields.mapValues { (_, v) -> reread(v, how) ?: v }

/** One way to repair the text of a recording, with the first of its fields that it changes shown as it would become. */
class RereadOption(val how: Reread, val before: String, val after: String)

/** The ways that repair at least one of [fields], the most likely first, each with a sample of what it would do. */
fun rereadOptions(fields: Map<TagField, String>): List<RereadOption> {
    val sampleOrder = listOf(TagField.TITLE, TagField.ARTIST, TagField.ALBUM, TagField.ALBUM_ARTIST, TagField.COMPOSER, TagField.GENRE, TagField.COMMENT)
    val out = ArrayList<RereadOption>()
    for (how in Reread.entries) {
        for (f in sampleOrder) {
            val v = fields[f] ?: continue
            val r = reread(v, how) ?: continue
            out.add(RereadOption(how, v.take(60), r.take(60)))
            break
        }
    }
    return out
}
