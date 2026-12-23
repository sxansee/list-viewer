package app.fileviewer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.File
import java.io.IOException

/*
 * Where the words of a song come from (the reading of the text itself is in Lyrics.kt). Three places, in this order:
 *   1. what the person gave the app for that song: a lyrics file they picked or a text they pasted, kept in the app's own folder, one file for a song;
 *   2. a lyrics file that lies next to the song (song.lrc, song.txt), in a folder that the person opened for the app once (the system does not let an
 *      app read other files next to the music without that);
 *   3. the lyrics that the tags of the song's file hold (USLT of ID3, ©lyr of MP4, LYRICS of Vorbis comments).
 * Everything here may be slow (files are read), so it is called from a worker thread, never from the screen.
 */

/** A lyrics file is a few kilobytes; one that is bigger than this is not one. */
private const val MAX_LYRICS_BYTES = 1_000_000

private fun lyricsDir(ctx: Context): File = File(ctx.filesDir, "lyrics")

/** The file with the words that the person gave for [song]: its name is a number made of the key of the song, so that it can be found again and never clashes with a path. */
private fun attachedFile(ctx: Context, song: Song): File = attachedFileOf(ctx, song.key)

private fun attachedFileOf(ctx: Context, key: String): File = File(lyricsDir(ctx), java.lang.Long.toHexString(textHash(key)) + ".txt")

/** The words that were given for the song under the key [from] are given for the one under [to]: a renamed file is still the same song. What [to] has already is kept. */
fun moveAttachedLyrics(ctx: Context, from: String, to: String) {
    if (from == to) return
    try {
        val old = attachedFileOf(ctx, from)
        val target = attachedFileOf(ctx, to)
        if (old.isFile && !target.exists()) old.renameTo(target)
    } catch (e: Exception) {
        // The words stay where they were; the song only loses them.
    }
}

fun hasAttachedLyrics(ctx: Context, song: Song): Boolean = attachedFile(ctx, song).isFile

/** Keeps [text] as the words of [song]; false when it could not be written. */
fun attachLyrics(ctx: Context, song: Song, text: String): Boolean = try {
    lyricsDir(ctx).mkdirs()
    attachedFile(ctx, song).writeText(text, Charsets.UTF_8)
    true
} catch (e: IOException) {
    false
}

fun detachLyrics(ctx: Context, song: Song) {
    attachedFile(ctx, song).delete()
}

/** The text of a file that the system gave an address of (one the person picked, or one found in the opened folder); null when it is missing, too big or cannot be read. */
fun readLyricsDocument(ctx: Context, uri: Uri): String? = try {
    ctx.contentResolver.openInputStream(uri)?.use { input -> readLimited(input, MAX_LYRICS_BYTES) }?.let { decodeLyricsBytes(it) }
} catch (e: Exception) {
    null
}

// ---- the folder that was opened for the lyrics files

private fun lyricsPrefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("lyrics", Context.MODE_PRIVATE)

/** The folder that the person opened for the app to look for lyrics files in, or null when none was. */
fun lyricsFolder(ctx: Context): Uri? = lyricsPrefs(ctx).getString("tree", null)?.let { Uri.parse(it) }

/** Keeps the folder that was opened, and the right to read it; null forgets it. */
fun setLyricsFolder(ctx: Context, tree: Uri?) {
    val old = lyricsFolder(ctx)
    if (old != null && old != tree) {
        try {
            ctx.contentResolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            // It was not held any more.
        }
    }
    if (tree != null) {
        try {
            ctx.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            // The right lasts as long as the app runs, which is enough for now.
        }
    }
    lyricsPrefs(ctx).edit().apply {
        if (tree == null) remove("tree") else putString("tree", tree.toString())
    }.apply()
}

/** The text of the lyrics file that lies next to [song] in the folder that was opened; null when no folder was opened, the song is not inside it, or there is no such file. */
private fun readNextToSong(ctx: Context, song: Song): String? {
    val tree = lyricsFolder(ctx) ?: return null
    val treeDoc = try {
        DocumentsContract.getTreeDocumentId(tree)
    } catch (e: Exception) {
        return null
    }
    for (name in lyricsFileNames(song.fileName)) {
        // The song is either inside the opened folder, for every name, or it is not.
        val docId = sidecarDocId(treeDoc, song.volume, song.folder, name) ?: return null
        val text = try {
            readLyricsDocument(ctx, DocumentsContract.buildDocumentUriUsingTree(tree, docId))
        } catch (e: Exception) {
            null
        }
        if (text != null) return text
    }
    return null
}

/** The lyrics in the tags of the file of [song]; null when it has none or the tags cannot be read. */
private fun readFromTags(ctx: Context, song: Song): String? = try {
    withLocalFile(ctx, Uri.parse(song.uri)) { f -> readTags(f, song.fileName).text(TagField.LYRICS) }.takeIf { it.isNotBlank() }
} catch (e: Exception) {
    null
}

/** What the person gave for [song], if anything. */
private fun readAttached(ctx: Context, song: Song): Lyrics? {
    val f = attachedFile(ctx, song)
    if (!f.isFile) return null
    return try {
        parseLyrics(decodeLyricsBytes(f.readBytes()))
    } catch (e: IOException) {
        null
    }
}

/** The words of [song] from wherever they are found first (see the top of this file); null when there are none. Slow: call it away from the main thread. */
fun loadLyrics(ctx: Context, song: Song): Lyrics? {
    val given = readAttached(ctx, song)
    if (given != null) return given
    val next = readNextToSong(ctx, song)?.let { parseLyrics(it) }
    // Words with times are the best there is; the tags are only read when there is something better to hope for.
    val inTags = if (next != null && next.synced) null else readFromTags(ctx, song)?.let { parseLyrics(it) }
    return bestLyrics(null, next, inTags)
}
