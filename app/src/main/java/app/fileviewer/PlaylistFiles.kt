package app.fileviewer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns

/*
 * The Android side of the playlist files (see M3u.kt for the files themselves): reading the one that the person chose.
 */

/** A playlist file that the person chose: what it holds, and the name of the file when its provider tells one. */
class M3uSource(val file: M3uFile, val fileName: String?)

/** The name of a document as its provider tells it; null when it does not. */
internal fun documentName(c: Context, uri: Uri): String? {
    return try {
        c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cur ->
            if (cur.moveToFirst() && !cur.isNull(0)) cur.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }
}

/** Reads the playlist file at [from]; null when it cannot be read or is too big to be a list of songs (see [M3U_MAX_BYTES]). */
fun readM3uFile(c: Context, from: Uri): M3uSource? {
    return try {
        val bytes = c.contentResolver.openInputStream(from)?.use { readLimited(it, M3U_MAX_BYTES) } ?: return null
        M3uSource(parseM3u(decodeM3u(bytes)), documentName(c, from))
    } catch (e: Exception) {
        null
    }
}
