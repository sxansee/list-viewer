package app.fileviewer

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/*
 * The words of a song. They come as text from a tag of the file, from a file that lies next to the song, or from a file or a text that the person
 * gave the app for that song; the text is either plain, or timed in the format that lyrics files usually have (LRC: `[mm:ss.xx]` before each
 * line). Here the text is read into lines, and the line that is sung at a moment of the song is found. Like the rest of the logic of the music
 * part this knows nothing about Android, so the tests run it directly.
 */

/** A text longer than this is cut, and so is a text with more lines. */
private const val MAX_LYRICS_CHARS = 300_000
private const val MAX_LYRIC_LINES = 6000

/** One line of the words. [timeMs] is when it begins, in milliseconds from the start of the song; it is -1 in a text that has no times. */
class LyricLine(val timeMs: Long, val text: String)

/** The words as lines, in order. [synced] is true when the lines carry times, so that the one that is sung can be found. */
class Lyrics(val lines: List<LyricLine>, val synced: Boolean) {
    private val times = LongArray(lines.size) { lines[it].timeMs }

    val isEmpty: Boolean get() = lines.isEmpty()

    /** The index of the line that is sung at [positionMs] (the last line whose time has come); -1 before the first line, and -1 for a text that has no times. */
    fun lineAt(positionMs: Long): Int {
        if (!synced || times.isEmpty() || positionMs < times[0]) return -1
        var lo = 0
        var hi = times.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (times[mid] <= positionMs) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** The words without the times, one line to a line. */
    fun plainText(): String = lines.joinToString("\n") { it.text }
}

private val TIME_TAG = Regex("^(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?$")
private val META_TAG = Regex("^([A-Za-z]{1,8}):(.*)$")
private val WORD_TIME = Regex("<\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?>")
private val SPACE_RUNS = Regex(" {2,}")

/** The names that tags about the file have in a lyrics file (`[ar:Artist]`). A tag with another name before a colon is part of the words (`[Chorus: Adele]`). */
private val META_NAMES = setOf("ti", "ar", "al", "au", "lr", "length", "by", "offset", "re", "tool", "ve", "id", "la", "lang", "hash")

/** The time that stands inside a tag, "mm:ss", "mm:ss.x", "mm:ss.xx" or "mm:ss.xxx" (the fraction may follow a colon as well), in milliseconds; null when it is no time. */
internal fun parseLrcTime(inside: String): Long? {
    val m = TIME_TAG.matchEntire(inside) ?: return null
    val minutes = m.groupValues[1].toLong()
    val seconds = m.groupValues[2].toLong()
    val fraction = m.groupValues[3]
    val ms = if (fraction.isEmpty()) 0L else fraction.padEnd(3, '0').toLong()
    return (minutes * 60L + seconds) * 1000L + ms
}

/** What one row of a lyrics text holds: its times (none for a row that is not timed), the words, whether it had tags about the file, and an offset it gave. */
private class LrcRow(val times: List<Long>, val text: String, val meta: Boolean, val offset: Long?)

private fun scanRow(raw: String): LrcRow {
    var rest = raw.trim()
    val times = ArrayList<Long>()
    var meta = false
    var offset: Long? = null
    while (rest.startsWith("[")) {
        val close = rest.indexOf(']')
        if (close < 0) break
        val inside = rest.substring(1, close).trim()
        val t = parseLrcTime(inside)
        if (t != null) {
            times.add(t)
        } else {
            val m = META_TAG.matchEntire(inside) ?: break
            val name = m.groupValues[1].lowercase()
            if (name !in META_NAMES) break
            meta = true
            if (name == "offset") offset = m.groupValues[2].trim().removePrefix("+").toLongOrNull() ?: offset
        }
        rest = rest.substring(close + 1).trimStart()
    }
    var text = rest
    if (WORD_TIME.containsMatchIn(text)) text = WORD_TIME.replace(text, "").replace(SPACE_RUNS, " ")
    return LrcRow(times, text.trim(), meta, offset)
}

/**
 * Reads a lyrics text. A text whose rows (most of them) begin with times is timed: a row may have several times (`[00:10.00][01:20.50]words`), the
 * rows are put in the order of their times, tags about the file (`[ar:…]`, `[ti:…]`) are left out, `[offset:ms]` moves all the times (a positive
 * offset makes the words come sooner), and the times of single words (`<00:12.50>`) are dropped. Any other text is taken as it is, row by row.
 * Null when there are no words in the text at all.
 */
fun parseLyrics(source: String): Lyrics? {
    var text = if (source.startsWith("﻿")) source.substring(1) else source
    if (text.length > MAX_LYRICS_CHARS) text = text.substring(0, MAX_LYRICS_CHARS)
    val rows = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val timed = ArrayList<LyricLine>()
    val plain = ArrayList<String>()
    var offset = 0L
    var taggedRows = 0
    var otherRows = 0
    for (raw in rows) {
        val row = scanRow(raw)
        val o = row.offset
        if (o != null) offset = o
        if (row.times.isEmpty() && row.meta && row.text.isEmpty()) continue
        plain.add(row.text)
        if (row.times.isNotEmpty()) {
            taggedRows++
            for (t in row.times) timed.add(LyricLine(t, row.text))
        } else if (row.text.isNotEmpty()) {
            otherRows++
        }
    }
    if (taggedRows > 0 && taggedRows >= otherRows) return syncedLyrics(timed, offset)
    return plainLyrics(plain)
}

private fun syncedLyrics(timed: List<LyricLine>, offset: Long): Lyrics? {
    val sorted = timed.map { LyricLine((it.timeMs - offset).coerceAtLeast(0L), it.text) }.sortedBy { it.timeMs }
    val out = ArrayList<LyricLine>()
    for (line in sorted) {
        if (out.size >= MAX_LYRIC_LINES) break
        // Silence between the words is kept as one empty line; the empty lines at the start and the end are of no use.
        if (line.text.isEmpty() && (out.isEmpty() || out.last().text.isEmpty())) continue
        out.add(line)
    }
    while (out.isNotEmpty() && out.last().text.isEmpty()) out.removeAt(out.size - 1)
    return if (out.isEmpty()) null else Lyrics(out, true)
}

private fun plainLyrics(rows: List<String>): Lyrics? {
    val out = ArrayList<LyricLine>()
    for (r in rows) {
        if (out.size >= MAX_LYRIC_LINES) break
        if (r.isEmpty() && (out.isEmpty() || out.last().text.isEmpty())) continue
        out.add(LyricLine(-1L, r))
    }
    while (out.isNotEmpty() && out.last().text.isEmpty()) out.removeAt(out.size - 1)
    return if (out.isEmpty()) null else Lyrics(out, false)
}

private fun strictUtf8Text(bytes: ByteArray, from: Int): String? = try {
    Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes, from, bytes.size - from))
        .toString()
} catch (e: CharacterCodingException) {
    null
}

private fun isCyrillicLetter(c: Char): Boolean = c in 'Ѐ'..'ӿ'

/**
 * The text of a lyrics file from its bytes: UTF-8 (with or without the mark at the start) or UTF-16 with its mark; a file that is none of
 * these is old, and is read as the Windows code page of Cyrillic when most of its letters come out Cyrillic, else as that of Western languages.
 */
fun decodeLyricsBytes(bytes: ByteArray): String {
    val n = bytes.size
    if (n >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
        return String(bytes, 3, n - 3, Charsets.UTF_8)
    }
    if (n >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, 2, n - 2, Charsets.UTF_16LE)
    if (n >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, 2, n - 2, Charsets.UTF_16BE)
    strictUtf8Text(bytes, 0)?.let { return it }
    val cyrillic = String(bytes, Charset.forName("windows-1251"))
    var letters = 0
    var cyr = 0
    for (c in cyrillic) {
        if (c.isLetter()) {
            letters++
            if (isCyrillicLetter(c)) cyr++
        }
    }
    return if (letters > 0 && cyr * 2 >= letters) cyrillic else String(bytes, Charset.forName("windows-1252"))
}

/** The names that the lyrics file of a song may have, the likeliest first: the name of the song's file with another ending. */
fun lyricsFileNames(fileName: String): List<String> {
    val dot = fileName.lastIndexOf('.')
    val base = if (dot > 0) fileName.substring(0, dot) else fileName
    return listOf("$base.lrc", "$base.LRC", "$base.txt", "$base.TXT")
}

/**
 * The id of a lyrics file that lies next to a song, in a folder that the person opened for the app (a tree of the storage access of Android), or null
 * when the song is not inside that folder. [treeDocId] is the id of the folder that was opened ("primary:Music", "1A2B-3C4D:Songs/Rock", "primary:" for a
 * whole storage), [volume] and [folder] are where the song is (see [Song]), and [lyricsName] is one of [lyricsFileNames].
 */
fun sidecarDocId(treeDocId: String, volume: String, folder: String, lyricsName: String): String? {
    val colon = treeDocId.indexOf(':')
    if (colon <= 0 || lyricsName.isEmpty()) return null
    val treeVolume = treeDocId.substring(0, colon)
    val treePath = treeDocId.substring(colon + 1).trim('/')
    val songVolume = if (volume == PRIMARY_VOLUME) "primary" else volume
    if (!treeVolume.equals(songVolume, ignoreCase = true)) return null
    val dir = folder.trim('/')
    if (treePath.isNotEmpty() && dir != treePath && !dir.startsWith("$treePath/")) return null
    return treeVolume + ":" + (if (dir.isEmpty()) lyricsName else "$dir/$lyricsName")
}

/**
 * Which of the words found for a song is shown. What the person gave the app for the song wins; of what lies next to the song and what the tags of the
 * file hold, the one with times is better than one without, and the file next to the song is taken before the tags.
 */
fun bestLyrics(attached: Lyrics?, nextToSong: Lyrics?, inTags: Lyrics?): Lyrics? {
    if (attached != null) return attached
    if (nextToSong == null) return inTags
    if (inTags == null) return nextToSong
    return if (!nextToSong.synced && inTags.synced) inTags else nextToSong
}
