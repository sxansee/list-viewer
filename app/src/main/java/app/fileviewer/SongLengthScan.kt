package app.fileviewer

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.nio.ByteBuffer

/*
 * Looking at the head of an MP3 file to tell how long the player will think it is. The media store lists a file whose header promises
 * more sound than the file holds with that longer length, while the player (which repairs the header while it reads, see XingRepair.kt)
 * plays and shows the shorter one. The numbers are worked out in XingRepair.kt; here the bytes are read.
 */

/** How much of the head of a file is read at once: the tags are skipped without reading them, so this holds the first frames, where the header lies (as much as the player looks at). */
private const val HEAD_BYTES = 64 * 1024

/** True for the files whose length can be wrong the way [repairedLengthMs] knows: MP3 files. */
fun isMp3(song: Song): Boolean = song.mime.equals("audio/mpeg", ignoreCase = true) || song.fileName.endsWith(".mp3", ignoreCase = true)

/**
 * The true length of the file of [song] in milliseconds when it is not the one the media store gives, else 0. Null when the file could not be
 * read (it is not known what it holds, so it is looked at again some other time). It reads the file: not for the main thread.
 */
fun lookAtLength(ctx: Context, song: Song): Long? {
    val pfd = try {
        ctx.contentResolver.openFileDescriptor(Uri.parse(song.uri), "r")
    } catch (e: Exception) {
        null
    } ?: return null
    return try {
        // The stream owns the descriptor and closes it.
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            val channel = input.channel
            val total = channel.size()
            val reader = StreamReader { position, length ->
                val buffer = ByteBuffer.allocate(minOf(length, HEAD_BYTES).coerceAtLeast(0))
                var at = position
                while (buffer.hasRemaining()) {
                    val n = channel.read(buffer, at)
                    if (n <= 0) break
                    at += n
                }
                buffer.array().copyOf(buffer.position())
            }
            repairedLengthMs(reader, total) ?: 0L
        }
    } catch (e: Exception) {
        null
    }
}
