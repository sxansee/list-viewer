package app.fileviewer

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * The covers of the songs for the lists: small pictures kept in memory, because a list scrolls fast and shows many at a time. A cover is
 * asked from the system, which keeps small copies of its own; a song that has none is remembered as having none, so that it is not asked again.
 */
object Covers {
    private val cache = object : LruCache<String, Bitmap>(budget()) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val missing: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Only a few covers are read at the same time: a list that is flung past would otherwise start hundreds of readings at once. */
    private val gate = Semaphore(4)

    /** A sixteenth of the memory the app may use, but not less than 4 MB and not more than 64 MB. */
    private fun budget(): Int = (Runtime.getRuntime().maxMemory() / 16L).coerceIn(4L shl 20, 64L shl 20).toInt()

    /** What a cover is kept under: albums share one picture, a song without an album has its own. */
    fun key(song: Song, px: Int): String = if (song.albumId > 0L) "a${song.albumId}@$px" else "s${song.id}@$px"

    /** The cover when it is in memory already, so that a row that scrolls back into view does not blink. */
    fun peek(key: String): Bitmap? = cache.get(key)

    /** The cover of [song] about [px] pixels wide, or null when it has none. It reads on another thread and may be called from any coroutine. */
    suspend fun load(ctx: Context, song: Song, px: Int): Bitmap? {
        val key = key(song, px)
        cache.get(key)?.let { return it }
        if (key in missing) return null
        val bitmap = gate.withPermit { withContext(Dispatchers.IO) { fetch(ctx, song, px) } }
        if (bitmap != null) cache.put(key, bitmap) else missing.add(key)
        return bitmap
    }

    private fun fetch(ctx: Context, song: Song, px: Int): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 29) {
            ctx.contentResolver.loadThumbnail(Uri.parse(song.uri), Size(px, px), null)
        } else {
            legacy(ctx, song, px)
        }
    } catch (e: Exception) {
        // The file has no cover (the system says so with an exception), or it cannot be read.
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    /** Before Android 10: the picture the media store has for the album, else the one inside the file. */
    private fun legacy(ctx: Context, song: Song, px: Int): Bitmap? {
        if (song.albumId > 0L) {
            try {
                val art = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), song.albumId)
                val data = ctx.contentResolver.openInputStream(art)?.use { it.readBytes() }
                if (data != null) {
                    val decoded = decodeCover(data, px)
                    if (decoded != null) return decoded
                }
            } catch (e: Exception) {
                // The album has no picture of its own: the one inside the file is tried.
            }
        }
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(ctx, Uri.parse(song.uri))
            val data = retriever.embeddedPicture ?: return null
            return decodeCover(data, px)
        } catch (e: Exception) {
            return null
        } finally {
            try {
                retriever.release()
            } catch (e: Exception) {
                // Nothing more can be done with it.
            }
        }
    }
}

/** The cover of a song as a rounded tile: the picture when there is one, a note on a coloured tile when there is not (or while it is coming). */
@Composable
fun SongCover(song: Song?, size: Dp, modifier: Modifier = Modifier, corner: Dp = size * 0.2f) {
    val ctx = LocalContext.current
    val px = with(LocalDensity.current) { size.roundToPx() }.coerceAtLeast(48)
    val bitmap: Bitmap? = if (song == null) {
        null
    } else {
        // The state is made again for every cover (the mini player and the head of a page show one song after another in the same place),
        // so a cover that is not the one asked for is never shown while the right one is coming.
        val key = Covers.key(song, px)
        val loaded = remember(key) { mutableStateOf(Covers.peek(key)) }
        LaunchedEffect(key) {
            if (loaded.value == null) loaded.value = Covers.load(ctx, song, px)
        }
        loaded.value
    }
    Box(
        modifier.size(size).clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.primaryContainer),
        contentAlignment = Alignment.Center
    ) {
        if (bitmap != null) {
            val image = remember(bitmap) { bitmap.asImageBitmap() }
            Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Ico(R.drawable.ic_music_note, null, Modifier.size(size * 0.45f), MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}
