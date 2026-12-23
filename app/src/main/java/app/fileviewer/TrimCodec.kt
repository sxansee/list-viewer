package app.fileviewer

import android.content.ContentValues
import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/*
 * The part of cutting a song that needs the codecs of the system: reading the shape of the sound, copying the packets of an AAC recording, and encoding a piece
 * again when it has to fade or the format cannot be cut as it is. The cutting that needs none (the frames of an MP3 file, the samples of a WAV file) is
 * in AudioCut.kt, which the tests run; this file is only run on a device.
 */

/** A piece that could not be made; [reason] is the words for why (a string resource). */
class TrimException(val reason: Int) : Exception("the piece could not be made: $reason")

/** The person stopped the work. */
class TrimCancelled : Exception("the work was stopped")

/** The sound is AAC when its type is this. */
private const val AAC_MIME = "audio/mp4a-latm"

/** The value of the encoding that says the samples of a decoder are 32-bit floating point numbers (AudioFormat.ENCODING_PCM_FLOAT; the name is that of a type of this app). */
private const val PCM_FLOAT = 4

private fun MediaFormat.intOr(key: String, fallback: Int): Int = if (containsKey(key)) getInteger(key) else fallback

/** The first track of [extractor] that holds sound, or -1. */
private fun audioTrackOf(extractor: MediaExtractor): Int {
    for (i in 0 until extractor.trackCount) {
        val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
        if (mime.startsWith("audio/")) return i
    }
    return -1
}

// ---- what is known of a song

/**
 * What is known of a song that is to be cut: the [format] that decides how (UNKNOWN for a file whose frames or samples this code cannot read, which is then
 * encoded again), its real [durationMs], and for the two formats that are cut by hand the [mp3] or [wav] layout. [aac] is true when the sound is AAC.
 */
class TrimSource(val format: AudioFormat, val durationMs: Long, val mp3: Mp3Layout?, val wav: WavInfo?, val aac: Boolean) {
    fun methodFor(fades: Boolean): TrimMethod = trimMethodFor(format, fades, aac)
}

private class Probe(val format: AudioFormat, val mp3: Mp3Layout?, val wav: WavInfo?)

/** What the system knows of the sound in a file. */
private class SoundInfo(val mime: String, val durationMs: Long)

private fun soundInfo(ctx: Context, uri: Uri): SoundInfo? {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(ctx, uri, null)
        val track = audioTrackOf(extractor)
        if (track < 0) return null
        val format = extractor.getTrackFormat(track)
        val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
        val us = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        return SoundInfo(mime, us / 1000L)
    } catch (e: Exception) {
        return null
    } finally {
        try {
            extractor.release()
        } catch (e: Exception) {
            // Nothing to give back.
        }
    }
}

/** Looks into the file of [song] to see how it can be cut. Null when nothing can read its sound. Slow: not for the main thread. */
fun analyzeSong(ctx: Context, song: Song): TrimSource? {
    val uri = Uri.parse(song.uri)
    val probe = try {
        withLocalFile(ctx, uri) { f ->
            val format = detectFormat(f, song.fileName)
            Probe(format, if (format == AudioFormat.MP3) scanMp3(f) else null, if (format == AudioFormat.WAV) scanWav(f) else null)
        }
    } catch (e: Exception) {
        null
    }
    val mp3 = probe?.mp3
    if (mp3 != null) return TrimSource(AudioFormat.MP3, mp3.durationMs, mp3, null, false)
    val wav = probe?.wav
    if (wav != null) return TrimSource(AudioFormat.WAV, wav.durationMs, null, wav, false)
    val sound = soundInfo(ctx, uri) ?: return null
    val duration = if (sound.durationMs > 0L) sound.durationMs else song.durationMs
    if (duration <= 0L) return null
    // An MP3 or WAV file that the code above could not read is encoded again, like any other format.
    val format = probe?.format?.takeIf { it != AudioFormat.MP3 && it != AudioFormat.WAV } ?: AudioFormat.UNKNOWN
    return TrimSource(format, duration, null, null, sound.mime == AAC_MIME)
}

// ---- the sound as samples

/** Sound that was decoded: [frames] samples of each of the [channels], interleaved in [samples], the first one at [startUs]. */
private class PcmBlock(val samples: ShortArray, val frames: Int, val channels: Int, val rate: Int, val startUs: Long)

/** Decodes the sound of a file to 16-bit samples with the codecs of the system. [start] opens it; [close] must always be called. */
private class PcmDecoder(private val ctx: Context, private val uri: Uri) : Closeable {
    private val extractor = MediaExtractor()
    private var codec: MediaCodec? = null
    private val info = MediaCodec.BufferInfo()
    private var inputDone = false
    private var outputDone = false
    private var rate = 44100
    private var channels = 2
    private var floats = false
    private var idle = 0

    /** The length of the sound as the file says, in microseconds (0 when it does not say). */
    var durationUs = 0L
        private set

    /** The type of the sound ("audio/mpeg", for example). */
    var mime = ""
        private set

    fun start() {
        try {
            extractor.setDataSource(ctx, uri, null)
        } catch (e: Exception) {
            throw TrimException(R.string.trim_why_open)
        }
        val track = audioTrackOf(extractor)
        if (track < 0) throw TrimException(R.string.trim_why_open)
        val format = extractor.getTrackFormat(track)
        val type = format.getString(MediaFormat.KEY_MIME) ?: throw TrimException(R.string.trim_why_open)
        mime = type
        extractor.selectTrack(track)
        durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        rate = format.intOr(MediaFormat.KEY_SAMPLE_RATE, 44100)
        channels = format.intOr(MediaFormat.KEY_CHANNEL_COUNT, 2)
        try {
            val c = MediaCodec.createDecoderByType(type)
            codec = c
            c.configure(format, null, null, 0)
            c.start()
        } catch (e: Exception) {
            throw TrimException(R.string.trim_why_codec)
        }
    }

    /** Moves to the start of the packet at or before [us], so that the first sound that comes is a little before it. */
    fun seekTo(us: Long) {
        extractor.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
    }

    /** The next block of sound, or null when the sound is over. */
    fun next(): PcmBlock? {
        val c = codec ?: return null
        while (!outputDone) {
            if (!inputDone) feed(c)
            val o = c.dequeueOutputBuffer(info, 10_000L)
            if (o >= 0) {
                idle = 0
                var block: PcmBlock? = null
                val buffer = c.getOutputBuffer(o)
                if (buffer != null && info.size > 0) block = read(buffer)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                c.releaseOutputBuffer(o, false)
                if (block != null) return block
            } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val f = c.outputFormat
                rate = f.intOr(MediaFormat.KEY_SAMPLE_RATE, rate)
                channels = f.intOr(MediaFormat.KEY_CHANNEL_COUNT, channels)
                floats = f.intOr(MediaFormat.KEY_PCM_ENCODING, 2) == PCM_FLOAT
            } else if (o == MediaCodec.INFO_TRY_AGAIN_LATER) {
                // A codec that has all its input and gives nothing for this long is stuck.
                if (inputDone) {
                    idle++
                    if (idle > 500) throw TrimException(R.string.trim_why_codec)
                }
            }
        }
        return null
    }

    private fun feed(c: MediaCodec) {
        val i = c.dequeueInputBuffer(0L)
        if (i < 0) return
        val buffer = c.getInputBuffer(i)
        val n = if (buffer == null) -1 else extractor.readSampleData(buffer, 0)
        if (n < 0) {
            c.queueInputBuffer(i, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            inputDone = true
        } else {
            c.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
            extractor.advance()
        }
    }

    private fun read(buffer: ByteBuffer): PcmBlock {
        buffer.position(info.offset)
        buffer.limit(info.offset + info.size)
        buffer.order(ByteOrder.nativeOrder())
        val count: Int
        val samples: ShortArray
        if (floats) {
            val f = buffer.asFloatBuffer()
            count = f.remaining()
            samples = ShortArray(count)
            for (k in 0 until count) samples[k] = (f.get().coerceIn(-1f, 1f) * 32767f).toInt().toShort()
        } else {
            val s = buffer.asShortBuffer()
            count = s.remaining()
            samples = ShortArray(count)
            s.get(samples)
        }
        val ch = channels.coerceAtLeast(1)
        return PcmBlock(samples, count / ch, ch, rate, info.presentationTimeUs)
    }

    override fun close() {
        try {
            codec?.stop()
        } catch (e: Exception) {
            // Stopped already.
        }
        try {
            codec?.release()
        } catch (e: Exception) {
            // Released already.
        }
        try {
            extractor.release()
        } catch (e: Exception) {
            // Released already.
        }
    }
}

/**
 * The loudness of the song in [buckets] steps (see [PeakBuilder]), read by decoding it; null when the system cannot decode the file or [cancelled] says stop.
 * [durationMs] is how long the song is. [onProgress] is told how far the decoding is (0 to 1). Slow: not for the main thread.
 */
fun decodePeaks(ctx: Context, uri: Uri, durationMs: Long, buckets: Int, onProgress: (Float) -> Unit, cancelled: () -> Boolean): FloatArray? {
    return try {
        PcmDecoder(ctx, uri).use { d ->
            d.start()
            var builder: PeakBuilder? = null
            var shown = -1
            while (true) {
                if (cancelled()) return@use null
                val b = d.next() ?: break
                val pb = builder ?: PeakBuilder(buckets, maxOf(1L, durationMs * b.rate / 1000L)).also { builder = it }
                var i = 0
                while (i + b.channels <= b.samples.size) {
                    var top = 0
                    for (c in 0 until b.channels) {
                        val v = b.samples[i + c].toInt()
                        val a = if (v < 0) -v else v
                        if (a > top) top = a
                    }
                    pb.add(top / 32768f)
                    i += b.channels
                }
                val total = if (d.durationUs > 0L) d.durationUs else durationMs * 1000L
                if (total > 0L) {
                    val pct = (b.startUs * 100L / total).toInt().coerceIn(0, 100)
                    if (pct != shown) {
                        shown = pct
                        onProgress(pct / 100f)
                    }
                }
            }
            builder?.result()
        }
    } catch (e: Exception) {
        null
    }
}

// ---- the pieces

/** Copies the AAC packets of the song from [startMs] to [endMs] into the M4A file [out]: the sound is not touched. */
private fun copyAacPiece(ctx: Context, uri: Uri, startMs: Long, endMs: Long, out: File, cancelled: () -> Boolean) {
    val extractor = MediaExtractor()
    var muxer: MediaMuxer? = null
    var started = false
    try {
        try {
            extractor.setDataSource(ctx, uri, null)
        } catch (e: Exception) {
            throw TrimException(R.string.trim_why_open)
        }
        val track = audioTrackOf(extractor)
        if (track < 0) throw TrimException(R.string.trim_why_open)
        val format = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        val m = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer = m
        val target = m.addTrack(format)
        m.start()
        started = true
        val startUs = startMs * 1000L
        val endUs = endMs * 1000L
        extractor.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        val buffer = ByteBuffer.allocateDirect(maxOf(format.intOr(MediaFormat.KEY_MAX_INPUT_SIZE, 0), 256 * 1024))
        val info = MediaCodec.BufferInfo()
        var first = -1L
        var written = 0
        while (true) {
            if (cancelled()) throw TrimCancelled()
            buffer.clear()
            val n = extractor.readSampleData(buffer, 0)
            if (n < 0) break
            val time = extractor.sampleTime
            if (time >= endUs) break
            if (first < 0L) first = time
            val key = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            info.set(0, n, time - first, key)
            m.writeSampleData(target, buffer, info)
            written++
            extractor.advance()
        }
        if (written == 0) throw TrimException(R.string.trim_why_empty)
        m.stop()
        started = false
    } catch (e: TrimException) {
        throw e
    } catch (e: TrimCancelled) {
        throw e
    } catch (e: Exception) {
        throw TrimException(R.string.trim_why_codec)
    } finally {
        try {
            if (started) muxer?.stop()
        } catch (e: Exception) {
            // The work failed already.
        }
        try {
            muxer?.release()
        } catch (e: Exception) {
            // Released already.
        }
        try {
            extractor.release()
        } catch (e: Exception) {
            // Released already.
        }
    }
}

/** Encodes samples as AAC into an M4A file. [finish] ends the file; [close] must always be called. */
private class AacWriter private constructor(
    private val encoder: MediaCodec,
    private val muxer: MediaMuxer,
    private val rate: Int,
    private val channels: Int,
    private val cancelled: () -> Boolean
) : Closeable {
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var muxing = false
    private var framesIn = 0L

    companion object {
        fun open(out: File, rate: Int, channels: Int, cancelled: () -> Boolean): AacWriter {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels)
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            format.setInteger(MediaFormat.KEY_BIT_RATE, if (channels >= 2) 192_000 else 96_000)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            val encoder = try {
                MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            } catch (e: Exception) {
                throw TrimException(R.string.trim_why_codec)
            }
            try {
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                encoder.start()
                val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                return AacWriter(encoder, muxer, rate, channels, cancelled)
            } catch (e: Exception) {
                try {
                    encoder.release()
                } catch (x: Exception) {
                    // Released already.
                }
                throw TrimException(R.string.trim_why_codec)
            }
        }
    }

    /** Hands [count] samples (all channels, interleaved) of [samples] to the encoder. */
    fun write(samples: ShortArray, count: Int) {
        var at = 0
        var waits = 0
        while (at < count) {
            if (cancelled()) throw TrimCancelled()
            val i = encoder.dequeueInputBuffer(10_000L)
            if (i < 0) {
                drain(false)
                waits++
                if (waits > 1000) throw TrimException(R.string.trim_why_codec)
                continue
            }
            waits = 0
            val buffer = encoder.getInputBuffer(i) ?: throw TrimException(R.string.trim_why_codec)
            buffer.clear()
            buffer.order(ByteOrder.nativeOrder())
            val room = buffer.capacity() / 2
            val n = minOf(count - at, room - room % channels)
            buffer.asShortBuffer().put(samples, at, n)
            encoder.queueInputBuffer(i, 0, n * 2, framesIn * 1_000_000L / rate, 0)
            framesIn += (n / channels).toLong()
            at += n
            drain(false)
        }
    }

    /** Ends the sound and waits until the file is complete. */
    fun finish() {
        var waits = 0
        while (true) {
            val i = encoder.dequeueInputBuffer(10_000L)
            if (i >= 0) {
                encoder.queueInputBuffer(i, 0, 0, framesIn * 1_000_000L / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                break
            }
            drain(false)
            waits++
            if (waits > 1000) throw TrimException(R.string.trim_why_codec)
        }
        waits = 0
        while (!drain(true)) {
            if (cancelled()) throw TrimCancelled()
            waits++
            if (waits > 1000) throw TrimException(R.string.trim_why_codec)
        }
        if (!muxing) throw TrimException(R.string.trim_why_empty)
        muxer.stop()
        muxing = false
    }

    /** Moves what the encoder has made into the file. True when the end of the sound was reached. */
    private fun drain(wait: Boolean): Boolean {
        while (true) {
            val o = encoder.dequeueOutputBuffer(info, if (wait) 10_000L else 0L)
            if (o >= 0) {
                val buffer = encoder.getOutputBuffer(o)
                val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                if (buffer != null && info.size > 0 && !config) {
                    if (!muxing) throw TrimException(R.string.trim_why_codec)
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    muxer.writeSampleData(track, buffer, info)
                }
                val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                encoder.releaseOutputBuffer(o, false)
                if (end) return true
            } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                track = muxer.addTrack(encoder.outputFormat)
                muxer.start()
                muxing = true
            } else {
                return false
            }
        }
    }

    override fun close() {
        try {
            encoder.stop()
        } catch (e: Exception) {
            // Stopped already.
        }
        try {
            encoder.release()
        } catch (e: Exception) {
            // Released already.
        }
        try {
            if (muxing) muxer.stop()
        } catch (e: Exception) {
            // The file was not finished.
        }
        try {
            muxer.release()
        } catch (e: Exception) {
            // Released already.
        }
    }
}

/**
 * Decodes the song from [startMs] to [endMs], fades it in over [fadeInMs] and out over [fadeOutMs] and encodes it as AAC into the M4A file [out]. [onProgress]
 * is told how far the work is (0 to 1).
 */
private fun transcodePiece(
    ctx: Context, uri: Uri, startMs: Long, endMs: Long, fadeInMs: Long, fadeOutMs: Long, out: File, cancelled: () -> Boolean, onProgress: (Float) -> Unit
) {
    val startUs = startMs * 1000L
    val endUs = endMs * 1000L
    PcmDecoder(ctx, uri).use { decoder ->
        decoder.start()
        // An MP3 is read from its start: a jump in one without a table for seeking only guesses the place, and the piece would be the wrong one.
        val origin = if (decoder.mime == MediaFormat.MIMETYPE_AUDIO_MPEG) 0L else startUs
        if (origin > 0L) decoder.seekTo(origin)
        var writer: AacWriter? = null
        try {
            var kept = 0L
            var total = 0L
            var fadeIn = 0L
            var fadeOut = 0L
            var shown = -1
            while (true) {
                if (cancelled()) throw TrimCancelled()
                val b = decoder.next() ?: break
                if (b.startUs >= endUs) break
                val outChannels = minOf(2, b.channels)
                var w = writer
                if (w == null) {
                    w = AacWriter.open(out, b.rate, outChannels, cancelled)
                    writer = w
                    total = ((endUs - startUs) * b.rate + 500_000L) / 1_000_000L
                    fadeIn = fadeInMs * b.rate / 1000L
                    fadeOut = fadeOutMs * b.rate / 1000L
                }
                // The frames of this block that lie inside the piece.
                val from = Math.floorDiv((startUs - b.startUs) * b.rate + 999_999L, 1_000_000L).coerceIn(0L, b.frames.toLong()).toInt()
                val to = Math.floorDiv((endUs - b.startUs) * b.rate + 999_999L, 1_000_000L).coerceIn(0L, b.frames.toLong()).toInt()
                if (to > from) {
                    val samples = ShortArray((to - from) * outChannels)
                    var k = 0
                    for (f in from until to) {
                        val g = fadeGain(kept, total, fadeIn, fadeOut)
                        for (c in 0 until outChannels) {
                            val v = b.samples[f * b.channels + c].toInt()
                            samples[k++] = (if (g >= 1f) v else Math.round(v * g)).toShort()
                        }
                        kept++
                    }
                    w.write(samples, samples.size)
                }
                val span = endUs - origin
                if (span > 0L) {
                    val pct = ((b.startUs - origin).coerceAtLeast(0L) * 100L / span).toInt().coerceIn(0, 99)
                    if (pct != shown) {
                        shown = pct
                        onProgress(pct / 100f)
                    }
                }
            }
            val done = writer ?: throw TrimException(R.string.trim_why_empty)
            done.finish()
        } finally {
            writer?.close()
        }
    }
}

// ---- making the file

/** A piece that was made: the [file] (in the work folder) and the [method] that made it. */
class MadePiece(val file: File, val method: TrimMethod)

/** Carries the tags of the song over to the new file as far as the format of the new file can hold them. The piece is good without them, so nothing fails here. */
private fun carryTags(ctx: Context, song: Song, piece: File, workDir: File): File {
    return try {
        val tags = withLocalFile(ctx, Uri.parse(song.uri)) { readTags(it, song.fileName) }
        val format = detectFormat(piece)
        val allowed = supportedFields(format)
        val fields = tags.fields.filter { it.key in allowed && it.value.isNotEmpty() }
        val cover = if (supportsCover(format)) tags.cover else null
        if (fields.isEmpty() && cover == null) return piece
        val tagged = File(workDir, "tagged-" + piece.name)
        writeTags(piece, tagged, TagEdit(fields, if (cover != null) CoverChange.Replace(cover) else CoverChange.Keep))
        piece.delete()
        tagged
    } catch (e: Exception) {
        piece
    } catch (e: OutOfMemoryError) {
        piece
    }
}

/**
 * Makes the piece of [song] from [startMs] to [endMs] with the fades in a new file inside [workDir], the way [TrimSource.methodFor] says. Slow: not for the main
 * thread. [onProgress] is told how far the work is (0 to 1); [cancelled] makes it stop with [TrimCancelled].
 */
fun makePiece(
    ctx: Context, song: Song, source: TrimSource, startMs: Long, endMs: Long, fadeInMs: Long, fadeOutMs: Long, workDir: File,
    cancelled: () -> Boolean, onProgress: (Float) -> Unit
): MadePiece {
    workDir.mkdirs()
    val method = source.methodFor(fadeInMs > 0L || fadeOutMs > 0L)
    val uri = Uri.parse(song.uri)
    val out = File(workDir, "piece" + trimEnding(method))
    var tagsAreIn = false
    try {
        when (method) {
            TrimMethod.MP3_FRAMES -> {
                val layout = source.mp3 ?: throw TrimException(R.string.trim_why_open)
                var frames = 0
                BufferedOutputStream(FileOutputStream(out), 64 * 1024).use { o ->
                    frames = withLocalFile(ctx, uri) { f -> cutMp3(f, layout, startMs, endMs, o) }
                }
                if (frames == 0) throw TrimException(R.string.trim_why_empty)
                // The tag at the start of the song went with the frames.
                tagsAreIn = layout.tagLength > 0L
            }
            TrimMethod.WAV_PCM -> {
                val info = source.wav ?: throw TrimException(R.string.trim_why_open)
                var count = 0L
                BufferedOutputStream(FileOutputStream(out), 64 * 1024).use { o ->
                    count = withLocalFile(ctx, uri) { f -> cutWav(f, info, startMs, endMs, fadeInMs, fadeOutMs, o) }
                }
                if (count == 0L) throw TrimException(R.string.trim_why_empty)
            }
            TrimMethod.M4A_COPY -> copyAacPiece(ctx, uri, startMs, endMs, out, cancelled)
            TrimMethod.TRANSCODE -> transcodePiece(ctx, uri, startMs, endMs, fadeInMs, fadeOutMs, out, cancelled, onProgress)
        }
    } catch (e: TrimException) {
        throw e
    } catch (e: TrimCancelled) {
        throw e
    } catch (e: java.io.IOException) {
        throw TrimException(R.string.trim_why_write)
    } catch (e: Exception) {
        throw TrimException(R.string.trim_why_codec)
    }
    return MadePiece(if (tagsAreIn) out else carryTags(ctx, song, out, workDir), method)
}

// ---- putting the file away

/**
 * Puts [piece] into the music of the device as [name] in [folder] (relative to the storage, with a slash at the end) and returns its address. The media store
 * learns of it by itself. Android 10 and newer.
 */
fun saveToMusic(ctx: Context, piece: File, name: String, mime: String, folder: String): Uri {
    val resolver = ctx.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val uri = try {
        resolver.insert(collection, values)
    } catch (e: Exception) {
        null
    } ?: throw TrimException(R.string.trim_why_write)
    try {
        val stream = resolver.openOutputStream(uri) ?: throw TrimException(R.string.trim_why_write)
        stream.use { o -> FileInputStream(piece).use { it.copyTo(o, 64 * 1024) } }
        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        resolver.update(uri, done, null, null)
    } catch (e: Exception) {
        try {
            resolver.delete(uri, null, null)
        } catch (x: Exception) {
            // Nothing more can be done.
        }
        throw if (e is TrimException) e else TrimException(R.string.trim_why_write)
    }
    return uri
}

/** Copies [piece] into the document at [uri] (one that the person made with the file picker). */
fun copyToDocument(ctx: Context, piece: File, uri: Uri) {
    try {
        val stream = ctx.contentResolver.openOutputStream(uri, "w") ?: throw TrimException(R.string.trim_why_write)
        stream.use { o -> FileInputStream(piece).use { it.copyTo(o, 64 * 1024) } }
    } catch (e: TrimException) {
        throw e
    } catch (e: Exception) {
        throw TrimException(R.string.trim_why_write)
    }
}
