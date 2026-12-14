package app.fileviewer

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.os.Build
import android.provider.MediaStore

/*
 * Reading the music of the device from the media store of the system: every audio file it has indexed, with the tags it has
 * read. Nothing is read from the files themselves, so the whole library is listed in a moment. Android 13 and later guard it
 * with the permission to read audio files, older versions with the one to read the storage.
 */

/** The permission that lets the app list the audio files of the device. */
fun audioPermission(): String =
    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE

fun hasAudioPermission(ctx: Context): Boolean =
    ctx.checkSelfPermission(audioPermission()) == PackageManager.PERMISSION_GRANTED

private fun Cursor.text(i: Int): String? = if (i < 0 || isNull(i)) null else getString(i)

private fun Cursor.long(i: Int): Long = if (i < 0 || isNull(i)) 0L else getLong(i)

private fun Cursor.int(i: Int): Int = if (i < 0 || isNull(i)) 0 else getInt(i)

/**
 * The audio files that the media store knows, as songs. Ringtones, notification sounds and alarms are left out, everything else
 * (music, podcasts, audiobooks, files that were sent in a messenger) is kept; very short pieces can be hidden later by their length.
 * Returns an empty list when the permission is missing or the store cannot be read. It reads the store, so it must not run on the main thread.
 */
fun scanMusic(ctx: Context): List<Song> {
    if (!hasAudioPermission(ctx)) return emptyList()
    val sdk = Build.VERSION.SDK_INT
    val columns = ArrayList<String>()
    columns.add(MediaStore.Audio.Media._ID)
    columns.add(MediaStore.Audio.Media.TITLE)
    columns.add(MediaStore.Audio.Media.ARTIST)
    columns.add(MediaStore.Audio.Media.ALBUM)
    columns.add(MediaStore.Audio.Media.ALBUM_ID)
    columns.add(MediaStore.Audio.Media.DURATION)
    columns.add(MediaStore.Audio.Media.TRACK)
    columns.add(MediaStore.Audio.Media.YEAR)
    columns.add(MediaStore.Audio.Media.SIZE)
    columns.add(MediaStore.Audio.Media.DATE_ADDED)
    columns.add(MediaStore.Audio.Media.DISPLAY_NAME)
    columns.add(MediaStore.Audio.Media.MIME_TYPE)
    if (sdk >= 29) {
        // Where the file is, without its full path: the folder inside the storage and the storage.
        columns.add(MediaStore.MediaColumns.RELATIVE_PATH)
        columns.add(MediaStore.MediaColumns.VOLUME_NAME)
    } else {
        // Before Android 10 the only way to tell the folder is the path of the file.
        @Suppress("DEPRECATION")
        columns.add(MediaStore.Audio.Media.DATA)
    }
    // The artist of the album (not of the song) is a column from Android 11.
    if (sdk >= 30) columns.add(MediaStore.Audio.Media.ALBUM_ARTIST)

    // A flag that was never filled in counts as "not": the file is kept.
    val selection = listOf(
        MediaStore.Audio.Media.IS_RINGTONE,
        MediaStore.Audio.Media.IS_NOTIFICATION,
        MediaStore.Audio.Media.IS_ALARM
    ).joinToString(" AND ") { "($it = 0 OR $it IS NULL)" }
    val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    val out = ArrayList<Song>()
    try {
        val cursor = ctx.contentResolver.query(base, columns.toTypedArray(), selection, null, null) ?: return emptyList()
        cursor.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val iTitle = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
            val iArtist = c.getColumnIndex(MediaStore.Audio.Media.ARTIST)
            val iAlbum = c.getColumnIndex(MediaStore.Audio.Media.ALBUM)
            val iAlbumId = c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
            val iDuration = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
            val iTrack = c.getColumnIndex(MediaStore.Audio.Media.TRACK)
            val iYear = c.getColumnIndex(MediaStore.Audio.Media.YEAR)
            val iSize = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
            val iAdded = c.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
            val iName = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
            val iMime = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
            val iRelative = if (sdk >= 29) c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH) else -1
            val iVolume = if (sdk >= 29) c.getColumnIndex(MediaStore.MediaColumns.VOLUME_NAME) else -1
            @Suppress("DEPRECATION")
            val iData = if (sdk < 29) c.getColumnIndex(MediaStore.Audio.Media.DATA) else -1
            val iAlbumArtist = if (sdk >= 30) c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ARTIST) else -1
            while (c.moveToNext()) {
                val id = c.getLong(iId)
                val display = c.text(iName).orEmpty()
                val data = c.text(iData)
                val place = if (data != null) splitDevicePath(data) else Pair(c.text(iVolume) ?: PRIMARY_VOLUME, c.text(iRelative).orEmpty())
                val fileName = display.ifEmpty { data?.substringAfterLast('/').orEmpty() }
                val title = cleanTag(c.text(iTitle)) ?: fileName.substringBeforeLast('.', fileName).trim().ifEmpty { "?" }
                val raw = c.int(iTrack)
                val track = trackNumber(raw)
                val tagAlbum = cleanTag(c.text(iAlbum))
                // The store names the album of a file that has no album tag after its folder; that is no album, and the folder is not told under the song.
                val folderAlbum = isFolderAlbum(tagAlbum, place.second, track)
                out.add(
                    Song(
                        id = id,
                        uri = ContentUris.withAppendedId(base, id).toString(),
                        title = title,
                        artist = cleanTag(c.text(iArtist)),
                        album = if (folderAlbum) null else tagAlbum,
                        albumArtist = cleanTag(c.text(iAlbumArtist)),
                        albumId = if (folderAlbum) 0L else c.long(iAlbumId),
                        durationMs = c.long(iDuration).coerceAtLeast(0L),
                        track = track,
                        disc = discNumber(raw),
                        year = c.int(iYear).coerceAtLeast(0),
                        size = c.long(iSize),
                        added = c.long(iAdded),
                        volume = place.first,
                        folder = place.second,
                        fileName = fileName,
                        mime = c.text(iMime)
                    )
                )
            }
        }
    } catch (e: Exception) {
        // The store could not be read (a permission taken back, a store that is being rebuilt): what was read so far is the library.
    }
    return out
}
