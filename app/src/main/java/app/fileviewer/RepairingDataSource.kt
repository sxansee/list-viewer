package app.fileviewer

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/*
 * The way the audio player reads a file. It is the ordinary way (DefaultDataSource) with one addition: an MP3 whose Xing or
 * Info frame promises more than the file holds (see XingRepair.kt) is read with the numbers of that frame corrected, so the
 * player shows the true length and can jump to every place of the bar. Nothing is written to the file; every other file,
 * and every other kind of address, is passed through untouched.
 */

/** [length] bytes of the file behind this channel from [position]: fewer at the end, none beyond it. */
internal fun FileChannel.readFrom(position: Long, length: Int): ByteArray {
    val buffer = ByteBuffer.allocate(length)
    var at = position
    while (buffer.hasRemaining()) {
        val n = read(buffer, at)
        if (n <= 0) break
        at += n
    }
    return buffer.array().copyOf(buffer.position())
}

/**
 * The patches for the file behind [uri], which is [total] bytes long: none for anything but a file of the device, and none
 * when the file cannot be read a second time (the player's own read goes on in any case).
 */
internal fun xingPatchesFor(ctx: Context, uri: Uri, total: Long): List<StreamPatch> {
    val scheme = uri.scheme
    if (scheme != "content" && scheme != "file") return emptyList()
    return try {
        val fd = ctx.contentResolver.openFileDescriptor(uri, "r") ?: return emptyList()
        ParcelFileDescriptor.AutoCloseInputStream(fd).use { stream ->
            val channel = stream.channel
            repairedXingFrames(StreamReader { at, n -> channel.readFrom(at, n) }, total)
        }
    } catch (e: Exception) {
        emptyList()
    }
}

/** Reads through [upstream] and puts the patches of the file being read into the bytes. */
@OptIn(UnstableApi::class)
class RepairingDataSource(private val ctx: Context, private val upstream: DataSource) : DataSource {
    private var probed: Uri? = null
    private var patches: List<StreamPatch> = emptyList()
    private var position = 0L

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val remaining = upstream.open(dataSpec)
        position = dataSpec.position
        // The file is looked at once, whatever place the player starts to read from.
        if (dataSpec.uri != probed) {
            probed = dataSpec.uri
            // The length of the whole file is known when the read has no end of its own and the source says how much is left.
            val open = dataSpec.length == C.LENGTH_UNSET.toLong() && remaining != C.LENGTH_UNSET.toLong()
            patches = if (open) xingPatchesFor(ctx, dataSpec.uri, dataSpec.position + remaining) else emptyList()
        }
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val n = upstream.read(buffer, offset, length)
        if (n > 0) {
            applyStreamPatches(patches, buffer, offset, n, position)
            position += n
        }
        return n
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        upstream.close()
    }
}

/** Makes the [RepairingDataSource]s of the audio player, each over the ordinary source of the device (files, content, the net). */
@OptIn(UnstableApi::class)
class RepairingDataSourceFactory(ctx: Context) : DataSource.Factory {
    private val app = ctx.applicationContext
    private val ordinary = DefaultDataSource.Factory(app)

    override fun createDataSource(): DataSource = RepairingDataSource(app, ordinary.createDataSource())
}
