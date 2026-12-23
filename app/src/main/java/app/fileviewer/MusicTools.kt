package app.fileviewer

import android.content.Context
import android.content.IntentSender
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/*
 * What can be done with the songs of the music tab besides playing them: changing their tags (one song in the editor of the files, several at once in
 * the screen of a batch), naming the files after their tags, and cutting a piece out of a song. The songs are files of the media store; to change one the system
 * has to be asked, and a single request (one dialog of the system) covers a whole batch. This file holds what those screens share.
 */

/** What the person asked the music tab to do. */
sealed class MusicTool {
    /** Change the tags of [songs]: one song opens the editor, several the screen of a batch. */
    class Tags(val songs: List<Song>) : MusicTool()

    /** Name the files of [songs] after their tags. */
    class Rename(val songs: List<Song>) : MusicTool()

    /** Cut a piece out of [song] and save it as a new file. */
    class Trim(val song: Song) : MusicTool()
}

/** True for an address of the media store of the device, which is what the songs of the music tab are. */
fun isMediaUri(uri: Uri): Boolean = uri.scheme == "content" && uri.authority == MediaStore.AUTHORITY

/** True when the system can be asked for the right to change several media files at once (Android 11 and newer). */
fun canAskWriteRight(): Boolean = Build.VERSION.SDK_INT >= 30

/**
 * The request that asks the person, in one dialog of the system, for the right to change [uris]; it is started with the contract that starts an intent sender.
 * Null where the system has no such request (before Android 11) or cannot make it.
 */
fun writeRequest(ctx: Context, uris: List<Uri>): IntentSender? {
    if (Build.VERSION.SDK_INT < 30 || uris.isEmpty()) return null
    return try {
        MediaStore.createWriteRequest(ctx.contentResolver, uris).intentSender
    } catch (e: Exception) {
        null
    }
}

/** Where the file of [song] lies in the file system of the device, as far as the media store tells; null when it does not tell. */
@Suppress("DEPRECATION")
fun songFile(song: Song): File? {
    if (song.fileName.isEmpty()) return null
    val root = if (song.volume == PRIMARY_VOLUME) Environment.getExternalStorageDirectory() else File("/storage/" + song.volume)
    return File(root, song.folder + song.fileName)
}

/**
 * Asks the system to look at the files of [songs] again (the media store learns the new tags) and calls [done] on the main thread when it has, or after a
 * wait that is long enough for the number of files if it never answers.
 */
fun rescanSongs(ctx: Context, songs: List<Song>, done: () -> Unit) {
    val main = Handler(Looper.getMainLooper())
    val paths = songs.mapNotNull { songFile(it)?.path }
    if (paths.isEmpty()) {
        main.post(done)
        return
    }
    val finished = AtomicBoolean(false)
    val finish = { if (finished.compareAndSet(false, true)) main.post(done) }
    val left = AtomicInteger(paths.size)
    try {
        MediaScannerConnection.scanFile(ctx.applicationContext, paths.toTypedArray(), null) { _, _ ->
            if (left.decrementAndGet() <= 0) finish()
        }
    } catch (e: Exception) {
        finish()
    }
    main.postDelayed({ finish() }, (4000L + 120L * paths.size).coerceAtMost(60_000L))
}

/** The screen that answers [tool]. [onClose] leaves it; [data] is told to look at the music again when the songs were changed. */
@Composable
fun MusicToolScreen(tool: MusicTool, data: MusicData, onClose: () -> Unit) {
    val ctx = LocalContext.current
    when (tool) {
        is MusicTool.Tags ->
            if (tool.songs.size == 1) {
                // The media store looks at the file again before the library is read, so that the new tags are in it.
                TagEditorScreen(Uri.parse(tool.songs[0].uri), null, {}, { rescanSongs(ctx, tool.songs) { data.scan() }; onClose() })
            } else {
                BatchTagsScreen(tool.songs, data, onClose)
            }
        is MusicTool.Rename -> RenameScreen(tool.songs, data, onClose)
        is MusicTool.Trim -> TrimScreen(tool.song, data, onClose)
    }
}
