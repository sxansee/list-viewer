package app.fileviewer

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException

/*
 * The way the audio player reads a file. It is the ordinary way (DefaultDataSource) with two additions, both made by
 * RepairedStream: an MP3 whose Xing or Info frame promises more than the file holds (see XingRepair.kt) is read with the
 * numbers of that frame corrected, so the player shows the true length and can jump to every place of the bar; and a place
 * past the end of the file is the end of the piece, not a failure. Nothing is written to the file; every other file, and
 * every other kind of address, is passed through untouched.
 */

/**
 * What the last look at the beginning of an MP3 found, with the size of that file: the error screen shows it, so that a
 * bug report tells whether the repair ran and for which file.
 */
object RepairLog {
    @Volatile
    var last: String = ""
}

/** Reads through [upstream] and puts the corrections of the file being read into the bytes. */
@OptIn(UnstableApi::class)
class RepairingDataSource(private val upstream: DataSource) : DataSource {
    private val stream = RepairedStream(ByteSource { buffer, offset, length -> upstream.read(buffer, offset, length) })
    private var opened: Uri? = null
    private var atEnd = false

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        opened = uri
        atEnd = false
        val remaining = try {
            upstream.open(dataSpec)
        } catch (e: IOException) {
            // The bar was moved into a part that the file does not have (a header that promises more than the file holds,
            // or a place remembered from a longer version of the file): the source refuses the place. The piece is over.
            if (DataSourceException.isCausedByPositionOutOfRange(e) && stream.isBeyondEnd(uri, dataSpec.position)) {
                try {
                    upstream.close()
                } catch (ignored: IOException) {
                    // Nothing was read from it.
                }
                stream.beginAtEnd(uri, dataSpec.position)
                atEnd = true
                return 0L
            }
            throw e
        }
        stream.begin(uri, dataSpec.position, remaining, dataSpec.length == C.LENGTH_UNSET.toLong())
        if (stream.note.isNotEmpty()) RepairLog.last = noteOfFile(stream.note, stream.size)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = stream.read(buffer, offset, length)

    // The player insists on an address after a successful open, also when there is nothing to read.
    override fun getUri(): Uri? = if (atEnd) opened else upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        stream.end()
        upstream.close()
    }
}

/** Makes the [RepairingDataSource]s of the audio player, each over the ordinary source of the device (files, content, the net). */
@OptIn(UnstableApi::class)
class RepairingDataSourceFactory(ctx: android.content.Context) : DataSource.Factory {
    private val ordinary = DefaultDataSource.Factory(ctx.applicationContext)

    override fun createDataSource(): DataSource = RepairingDataSource(ordinary.createDataSource())
}
