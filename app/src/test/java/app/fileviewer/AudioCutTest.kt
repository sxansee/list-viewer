package app.fileviewer

import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioCutTest {
    // ---- helpers

    /** A frame of MPEG-1 Layer III at 44.1 kHz with the given header (the four bytes) and [length] bytes in all, the rest noise. */
    private fun frame(h0: Int, h1: Int, h2: Int, h3: Int, length: Int, seed: Int): ByteArray =
        Bld().u8(h0).u8(h1).u8(h2).u8(h3).bytes(noise(seed, length - 4)).done()

    /** A frame of 128 kbit/s: 417 bytes. */
    private fun f128(seed: Int) = frame(0xFF, 0xFB, 0x90, 0x00, 417, seed)

    /** A frame of 160 kbit/s: 522 bytes. */
    private fun f160(seed: Int) = frame(0xFF, 0xFB, 0xA0, 0x00, 522, seed)

    /** A frame like the one a program puts first: the header and a mark of Xing or Info where players look for it. */
    private fun markFrame(word: String): ByteArray {
        val b = Bld().u8(0xFF).u8(0xFB).u8(0x90).u8(0x00).zeros(32).ascii(word).be32(3L).be32(1000L).be32(400_000L)
        return b.zeros(417 - b.size).done()
    }

    private fun cbr(count: Int, seed: Int = 1): ByteArray = cat(*Array(count) { f128(seed + it) })

    private fun layoutOf(bytes: ByteArray): Mp3Layout? = inTempDir { d -> scanMp3(d.put("a.mp3", bytes)) }

    private fun cut(bytes: ByteArray, startMs: Long, endMs: Long): Pair<ByteArray, Int> = inTempDir { d ->
        val f = d.put("a.mp3", bytes)
        val layout = scanMp3(f)!!
        val out = ByteArrayOutputStream()
        val n = cutMp3(f, layout, startMs, endMs, out)
        Pair(out.toByteArray(), n)
    }

    private fun textFrame(id: String, value: String) = Id3Frame(id, 0, byteArrayOf(0) + value.toByteArray(Charsets.ISO_8859_1))

    private fun tagOf(bytes: ByteArray): List<String> = inTempDir { d ->
        java.io.RandomAccessFile(d.put("t.mp3", bytes), "r").use { f -> readLeadingId3(f)?.tag?.frames?.map { it.id } ?: emptyList() }
    }

    private fun be32(b: ByteArray, at: Int): Long =
        ((b[at].toLong() and 0xFF) shl 24) or ((b[at + 1].toLong() and 0xFF) shl 16) or ((b[at + 2].toLong() and 0xFF) shl 8) or (b[at + 3].toLong() and 0xFF)

    // ---- time

    @Test
    fun aPieceIsKeptInsideTheSong() {
        assertEquals(Pair(1000L, 5000L), clampTrim(1000L, 5000L, 10_000L))
        assertEquals(Pair(0L, 10_000L), clampTrim(-50L, 99_999L, 10_000L))
        assertEquals(Pair(9_500L, 10_000L), clampTrim(9_900L, 10_000L, 10_000L))
        assertEquals(Pair(3_600L, 4_100L), clampTrim(4_000L, 4_100L, 10_000L))
        assertEquals(Pair(0L, 300L), clampTrim(0L, 5L, 300L))
        assertEquals(Pair(0L, 0L), clampTrim(5L, 5L, 0L))
    }

    @Test
    fun theStartMovesAndTheEndStaysWhere() {
        assertEquals(1_000L, moveTrimStart(1_000L, 5_000L, 10_000L))
        assertEquals(0L, moveTrimStart(-300L, 5_000L, 10_000L))
        assertEquals(4_500L, moveTrimStart(4_900L, 5_000L, 10_000L))
        assertEquals(4_500L, moveTrimStart(99_000L, 5_000L, 10_000L))
        // A song shorter than the shortest piece: the whole song is the piece.
        assertEquals(0L, moveTrimStart(200L, 300L, 300L))
        assertEquals(0L, moveTrimStart(5L, 0L, 0L))
    }

    @Test
    fun theEndMovesAndTheStartStaysWhere() {
        assertEquals(5_000L, moveTrimEnd(5_000L, 1_000L, 10_000L))
        assertEquals(10_000L, moveTrimEnd(50_000L, 1_000L, 10_000L))
        assertEquals(1_500L, moveTrimEnd(1_100L, 1_000L, 10_000L))
        assertEquals(1_500L, moveTrimEnd(-1L, 1_000L, 10_000L))
        // The start is near the end of the song: the end cannot go further than the song.
        assertEquals(10_000L, moveTrimEnd(9_000L, 9_900L, 10_000L))
        assertEquals(300L, moveTrimEnd(100L, 0L, 300L))
        assertEquals(0L, moveTrimEnd(5L, 0L, 0L))
    }

    @Test
    fun aTimeIsWrittenWithTenths() {
        assertEquals("0:00.0", formatTrim(0L))
        assertEquals("0:09.9", formatTrim(9_950L))
        assertEquals("2:05.3", formatTrim(125_345L))
        assertEquals("61:01.0", formatTrim(3_661_000L))
        assertEquals("0:00.0", formatTrim(-5L))
    }

    @Test
    fun aFadeIsWrittenInSeconds() {
        assertEquals("0.0", formatTrimSeconds(0L))
        assertEquals("0.5", formatTrimSeconds(550L))
        assertEquals("2.5", formatTrimSeconds(2_500L))
        assertEquals("10.0", formatTrimSeconds(10_000L))
        assertEquals("0.0", formatTrimSeconds(-3L))
    }

    @Test
    fun aFadeIsAStraightLine() {
        assertEquals(0f, fadeGain(0L, 100L, 10L, 10L), 0.0001f)
        assertEquals(0.5f, fadeGain(5L, 100L, 10L, 10L), 0.0001f)
        assertEquals(1f, fadeGain(10L, 100L, 10L, 10L), 0.0001f)
        assertEquals(1f, fadeGain(50L, 100L, 10L, 10L), 0.0001f)
        assertEquals(0.5f, fadeGain(94L, 100L, 10L, 10L), 0.0001f)
        assertEquals(0f, fadeGain(99L, 100L, 10L, 10L), 0.0001f)
        assertEquals(1f, fadeGain(0L, 100L, 0L, 0L), 0.0001f)
        // The two fades of a short piece meet: the quieter one wins.
        assertEquals(0.2f, fadeGain(2L, 11L, 10L, 10L), 0.0001f)
    }

    // ---- the way

    @Test
    fun theWayOfCuttingFollowsTheFileAndTheFades() {
        assertEquals(TrimMethod.MP3_FRAMES, trimMethodFor(AudioFormat.MP3, false))
        assertEquals(TrimMethod.TRANSCODE, trimMethodFor(AudioFormat.MP3, true))
        assertEquals(TrimMethod.M4A_COPY, trimMethodFor(AudioFormat.M4A, false))
        assertEquals(TrimMethod.TRANSCODE, trimMethodFor(AudioFormat.M4A, true))
        assertEquals(TrimMethod.WAV_PCM, trimMethodFor(AudioFormat.WAV, false))
        assertEquals(TrimMethod.WAV_PCM, trimMethodFor(AudioFormat.WAV, true))
        for (f in listOf(AudioFormat.FLAC, AudioFormat.OGG, AudioFormat.OPUS, AudioFormat.UNKNOWN)) {
            assertEquals(TrimMethod.TRANSCODE, trimMethodFor(f, false))
        }
        assertTrue(isLossless(TrimMethod.MP3_FRAMES))
        assertFalse(isLossless(TrimMethod.TRANSCODE))
    }

    @Test
    fun aPieceDoesNotCarryTheLengthOfTheWholeSong() {
        val song = cat(buildId3(Id3Tag(3, mutableListOf(textFrame("TIT2", "Name"), textFrame("TLEN", "60000")))), cbr(200))
        val (piece, frames) = cut(song, 1000L, 2000L)
        assertTrue(frames > 0)
        assertEquals(listOf("TIT2"), tagOf(piece))
    }

    @Test
    fun aTagThatSaysNothingOfTheWholeSongIsCopiedAsItIs() {
        val tag = buildId3(Id3Tag(3, mutableListOf(textFrame("TIT2", "Name"), textFrame("TPE1", "Artist"))))
        val (piece, _) = cut(cat(tag, cbr(200)), 1000L, 2000L)
        assertArrayEquals(tag, piece.copyOfRange(0, tag.size))
    }

    @Test
    fun aTagWithOnlyTheLengthIsLeftOut() {
        val (piece, frames) = cut(cat(buildId3(Id3Tag(3, mutableListOf(textFrame("TLEN", "60000")))), cbr(200)), 1000L, 2000L)
        assertTrue(frames > 0)
        assertTrue(tagOf(piece).isEmpty())
    }

    @Test
    fun anM4aThatIsNotAacIsEncodedAgain() {
        assertEquals(TrimMethod.TRANSCODE, trimMethodFor(AudioFormat.M4A, false, aac = false))
        assertEquals(TrimMethod.M4A_COPY, trimMethodFor(AudioFormat.M4A, false, aac = true))
        assertEquals(TrimMethod.MP3_FRAMES, trimMethodFor(AudioFormat.MP3, false, aac = false))
    }

    @Test
    fun aPieceIsPutWhereTheMediaStoreTakesAudio() {
        assertEquals("Music/", trimFolderFor("Music/"))
        assertEquals("Music/Telegram/", trimFolderFor("Music/Telegram/"))
        assertEquals("Podcasts/Show/", trimFolderFor("Podcasts/Show/"))
        assertEquals("Music/", trimFolderFor("Download/"))
        assertEquals("Music/", trimFolderFor("Telegram/Audio/"))
        assertEquals("Music/", trimFolderFor(""))
        assertEquals("Music/", trimFolderFor("MusicOther/"))
        assertEquals("Music/", trimFolderFor("Music"))
    }

    @Test
    fun theFileOfAPieceIsNamedAfterTheSong() {
        assertEquals("Song (cut).mp3", trimFileName("Song.mp3", TrimMethod.MP3_FRAMES))
        assertEquals("Song (cut).m4a", trimFileName("Song.flac", TrimMethod.TRANSCODE))
        assertEquals("a.b (cut).wav", trimFileName("a.b.wav", TrimMethod.WAV_PCM))
        assertEquals("noending (cut).m4a", trimFileName("noending", TrimMethod.M4A_COPY))
        assertEquals("audio (cut).mp3", trimFileName("", TrimMethod.MP3_FRAMES))
        assertEquals("a_b (cut).mp3", trimFileName("a/b.mp3", TrimMethod.MP3_FRAMES))
        assertEquals("audio/mpeg", trimMime(TrimMethod.MP3_FRAMES))
        assertEquals(".wav", trimEnding(TrimMethod.WAV_PCM))
    }

    // ---- the shape of the sound

    @Test
    fun peaksAreTheLoudestSampleOfEachStep() {
        val b = PeakBuilder(4, 8L)
        for (v in floatArrayOf(0.1f, -0.2f, 0.05f, 0.05f, 0.4f, 0.1f, -0.8f, 0.2f)) b.add(v)
        val p = b.result()
        assertEquals(4, p.size)
        assertEquals(0.25f, p[0], 0.0001f)
        assertEquals(0.0625f, p[1], 0.0001f)
        assertEquals(0.5f, p[2], 0.0001f)
        assertEquals(1f, p[3], 0.0001f)
    }

    @Test
    fun aQuietSongIsNotMadeToLookLoud() {
        val b = PeakBuilder(2, 4L)
        for (v in floatArrayOf(0.01f, 0.01f, 0.02f, 0.02f)) b.add(v)
        val p = b.result()
        assertTrue(p.all { it <= 0.4f + 0.0001f })
        assertEquals(0.4f, p[1], 0.0001f)
    }

    @Test
    fun moreOrFewerSamplesThanExpectedDoNoHarm() {
        val more = PeakBuilder(3, 6L)
        for (i in 0 until 20) more.add(if (i == 19) 1f else 0.1f)
        assertEquals(1f, more.result()[2], 0.0001f)
        val fewer = PeakBuilder(5, 100L)
        for (i in 0 until 10) fewer.add(0.5f)
        val p = fewer.result()
        assertEquals(1f, p[0], 0.0001f)
        assertEquals(0f, p[4], 0.0001f)
        assertEquals(1, PeakBuilder(0, 0L).result().size)
    }

    // ---- MP3: what is in the file

    @Test
    fun everyFrameIsFoundAndTheTagsAreNotFrames() {
        val tag = Id3Fx.tag(3, Id3Fx.usualFrames(3))
        val bytes = cat(tag, cbr(40), Id3Fx.v1("T", "A", "B", "1999", "c", 1, 1))
        val l = layoutOf(bytes)!!
        assertEquals(40, l.count)
        assertEquals(tag.size.toLong(), l.tagLength)
        assertEquals(tag.size.toLong(), l.offsets[0])
        assertEquals(44100, l.sampleRate)
        assertEquals(1152, l.samplesPerFrame)
        assertEquals(2, l.channels)
        assertFalse(l.vbr)
        assertTrue(l.lengths.all { it == 417 })
        assertEquals(Math.round(40 * 1152 * 1000.0 / 44100), l.durationMs)
        for (i in 1 until l.count) assertEquals(l.offsets[i - 1] + 417, l.offsets[i])
    }

    @Test
    fun theFrameThatDescribesTheFileIsNotSound() {
        for (word in listOf("Xing", "Info")) {
            val l = layoutOf(cat(markFrame(word), cbr(30)))!!
            assertEquals(word, 30, l.count)
            assertEquals(word, 417L, l.offsets[0])
        }
    }

    @Test
    fun aFileWhoseBitRateChangesIsVariable() {
        val l = layoutOf(cat(f128(1), f160(2), f128(3), f160(4), f128(5)))!!
        assertTrue(l.vbr)
        assertEquals(listOf(417, 522, 417, 522, 417), l.lengths.toList())
    }

    @Test
    fun junkBetweenFramesIsSkipped() {
        val junk = ByteArray(100) { 0x11 }
        val l = layoutOf(cat(cbr(5, 1), junk, cbr(5, 100)))!!
        assertEquals(10, l.count)
        assertEquals(5 * 417L + 100L, l.offsets[5])
    }

    @Test
    fun aByteThatLooksLikeTheStartOfAHeaderIsNotAFrame() {
        val almost = Bld().u8(0xFF).u8(0xFB).u8(0xF0).u8(0x00).zeros(50).done() // a bit rate that does not exist
        val l = layoutOf(cat(cbr(4, 1), almost, cbr(4, 50)))!!
        assertEquals(8, l.count)
    }

    @Test
    fun aFileWithoutFramesOfLayerThreeGivesNothing() {
        assertNull(layoutOf(ByteArray(0)))
        assertNull(layoutOf(noise(3, 5000)))
        assertNull(layoutOf(Id3Fx.tag(3, Id3Fx.usualFrames(3))))
        // Layer II has other frames, which this does not cut.
        val layer2 = cat(*Array(10) { frame(0xFF, 0xFD, 0x90, 0x00, 417, it) })
        assertNull(layoutOf(layer2))
    }

    @Test
    fun aFileThatEndsInTheMiddleOfAFrameKeepsTheWholeOnes() {
        val bytes = cat(cbr(6), f128(99).copyOf(200))
        assertEquals(6, layoutOf(bytes)!!.count)
    }

    @Test
    fun framesAreAtTheTimesTheyPlayAt() {
        val l = layoutOf(cbr(100))!!
        assertEquals(0, l.frameAt(0L))
        assertEquals(0, l.frameAt(-5L))
        assertEquals(100, l.frameAt(10_000_000L))
        assertEquals(38, l.frameAt(1000L))
        assertTrue(Math.abs(l.timeOf(38) - 1000L) <= 14L)
        assertEquals(l.count, l.frameAt(l.durationMs))
    }

    // ---- MP3: a piece

    @Test
    fun aPieceHasTheTagAFrameThatTellsItsLengthAndTheFramesAsTheyWere() {
        val tag = Id3Fx.tag(3, Id3Fx.usualFrames(3))
        val frames = Array(100) { f128(it + 1) }
        val source = cat(tag, *frames)
        val (piece, n) = cut(source, 1000L, 2000L)
        val from = 38
        val to = 77
        assertEquals(to - from, n)
        // The tag first, then the frame that describes the piece, then the frames.
        assertArrayEquals(tag, piece.copyOf(tag.size))
        val info = tag.size
        assertEquals("Info", String(piece, info + 36, 4, Charsets.US_ASCII))
        assertEquals(3L, be32(piece, info + 40))
        assertEquals((to - from).toLong(), be32(piece, info + 44))
        assertEquals((to - from) * 417L + 417L, be32(piece, info + 48))
        val sound = piece.copyOfRange(info + 417, piece.size)
        assertArrayEquals(cat(*frames.copyOfRange(from, to)), sound)
        assertEquals(tag.size + 417 + (to - from) * 417, piece.size)
    }

    @Test
    fun aPieceIsFoundAgainWithTheLengthItWasAskedFor() {
        val source = cat(Id3Fx.tag(3, Id3Fx.usualFrames(3)), cbr(200))
        val (piece, _) = cut(source, 1000L, 3000L)
        val l = layoutOf(piece)!!
        assertEquals(77, l.count)
        assertTrue(Math.abs(l.durationMs - 2000L) <= 27L)
        // The description of the piece is not counted: the first frame of sound comes after the tag and after it.
        assertEquals(source.size.toLong() - 200L * 417L + 417L, l.offsets[0])
    }

    @Test
    fun aVariablePieceGetsATableForSeeking() {
        val source = cat(*Array(120) { if (it % 3 == 0) f160(it + 1) else f128(it + 1) })
        val (piece, n) = cut(source, 0L, 2000L)
        assertEquals(77, n)
        assertEquals("Xing", String(piece, 36, 4, Charsets.US_ASCII))
        assertEquals(7L, be32(piece, 40))
        assertEquals(77L, be32(piece, 44))
        val toc = piece.copyOfRange(52, 152).map { it.toInt() and 0xFF }
        assertEquals(0, toc[0])
        assertTrue(toc.zipWithNext().all { (a, b) -> a <= b })
        assertTrue(toc.last() in 200..255)
        val l = layoutOf(piece)!!
        assertEquals(77, l.count)
        assertTrue(l.vbr)
    }

    @Test
    fun theCutDoesNotCarryTheTagOfTheEndOrTheOldDescription() {
        val v1 = Id3Fx.v1("T", "A", "B", "1999", "c", 1, 1)
        val source = cat(markFrame("Xing"), cbr(60), v1)
        val (piece, n) = cut(source, 0L, 1000L)
        assertEquals(38, n)
        assertEquals("Info", String(piece, 36, 4, Charsets.US_ASCII))
        assertFalse(String(piece, Charsets.ISO_8859_1).contains("TAG"))
        // Only the new description is there: Xing is gone.
        assertFalse(String(piece, Charsets.ISO_8859_1).contains("Xing"))
    }

    @Test
    fun anEmptyPieceWritesNothing() {
        val (piece, n) = cut(cbr(50), 1000L, 1000L)
        assertEquals(0, n)
        assertEquals(0, piece.size)
        val (backwards, m) = cut(cbr(50), 2000L, 1000L)
        assertEquals(0, m)
        assertEquals(0, backwards.size)
    }

    @Test
    fun theWholeFileCutIsTheSameSound() {
        val frames = Array(30) { f128(it + 1) }
        val (piece, n) = cut(cat(*frames), 0L, 60_000L)
        assertEquals(30, n)
        assertArrayEquals(cat(*frames), piece.copyOfRange(417, piece.size))
    }

    @Test
    fun aPieceOfAFileWithJunkInItHoldsOnlyFrames() {
        val junk = ByteArray(77) { 0x22 }
        val source = cat(cbr(20, 1), junk, cbr(20, 500))
        val (piece, n) = cut(source, 0L, 60_000L)
        assertEquals(40, n)
        assertEquals(417 + 40 * 417, piece.size)
    }

    @Test
    fun theInfoFrameNeedsRoomAndGetsItInEveryUsualStream() {
        // 128 kbit/s at 44.1 kHz: room enough. A stream of tiny frames (MPEG 2 at 8 kbit/s and 24 kHz: 24 bytes) gets none.
        assertNotNull(infoFrame(0xFFFB9000.toInt(), 10, 4170L, false, null))
        assertNull(infoFrame(0xFFF31400.toInt(), 10, 100L, false, null))
        assertNull(infoFrame(0x00000000, 10, 100L, false, null))
        // The table for seeking needs 100 bytes more than a frame of 128 kbit/s at 8 kHz has... and fits one of 160 kbit/s at 44.1 kHz.
        assertNotNull(infoFrame(0xFFFBA000.toInt(), 10, 4170L, true, ByteArray(100)))
        assertNull(infoFrame(0xFFF31400.toInt(), 10, 100L, true, ByteArray(100)))
    }

    @Test
    fun aStreamOfMpegTwoIsCutTheSameWay() {
        // MPEG 2, 24 kHz, 64 kbit/s: 192 bytes and 24 milliseconds to a frame.
        val frames = Array(100) { frame(0xFF, 0xF3, 0x84, 0x00, 192, it + 1) }
        val l = layoutOf(cat(*frames))!!
        assertEquals(100, l.count)
        assertEquals(24000, l.sampleRate)
        assertEquals(576, l.samplesPerFrame)
        assertEquals(2400L, l.durationMs)
        val (piece, n) = cut(cat(*frames), 1000L, 2000L)
        assertEquals(41, n)
        // The mark sits where a player of MPEG 2 looks for it: after the side information of 17 bytes.
        assertEquals("Info", String(piece, 21, 4, Charsets.US_ASCII))
        assertEquals(41L, be32(piece, 29))
        assertArrayEquals(cat(*frames.copyOfRange(42, 83)), piece.copyOfRange(192, piece.size))
    }

    @Test
    fun aMonoStreamKeepsTheMarkWhereAMonoStreamHasIt() {
        // MPEG 1, 44.1 kHz, mono, 64 kbit/s: 208 bytes to a frame, the mark 17 bytes after the header.
        val frames = Array(60) { frame(0xFF, 0xFB, 0x50, 0xC0, 208, it + 1) }
        val l = layoutOf(cat(*frames))!!
        assertEquals(60, l.count)
        assertEquals(1, l.channels)
        val (piece, n) = cut(cat(*frames), 0L, 1000L)
        assertEquals(38, n)
        assertEquals("Info", String(piece, 21, 4, Charsets.US_ASCII))
        assertArrayEquals(cat(*frames.copyOfRange(0, 38)), piece.copyOfRange(208, piece.size))
    }

    @Test
    fun aTagWithAFooterAndSeveralTagsInARowAreSkipped() {
        val a = Id3Fx.tag(3, listOf(Id3Fx.text(3, "TIT2", "One")))
        val b = Id3Fx.tag(4, listOf(Id3Fx.text(4, "TIT2", "Two")), padding = 20)
        val l = layoutOf(cat(a, b, cbr(10)))!!
        assertEquals((a.size + b.size).toLong(), l.tagLength)
        assertEquals(10, l.count)
        val (piece, _) = cut(cat(a, b, cbr(10)), 0L, 100L)
        // The tags of the song are in front of the piece, as they are: its title and the rest go with it.
        assertArrayEquals(cat(a, b), piece.copyOf(a.size + b.size))
    }

    // ---- WAV

    private fun wav(
        frames: Int,
        channels: Int = 2,
        rate: Int = 8000,
        bits: Int = 16,
        tag: Int = 1,
        extensible: Boolean = false,
        dataSize: Long? = null,
        sample: (Int, Int) -> Int = { i, c -> if (c == 0) i - frames / 2 else -(i - frames / 2) }
    ): ByteArray {
        val per = bits / 8
        val body = Bld()
        for (i in 0 until frames) for (c in 0 until channels) {
            val v = sample(i, c)
            when (bits) {
                8 -> body.u8(v + 128)
                16 -> body.le16(v)
                24 -> { body.u8(v); body.u8(v shr 8); body.u8(v shr 16) }
                else -> if (tag == 3) body.le32(java.lang.Float.floatToRawIntBits(v / 32768f).toLong() and 0xFFFFFFFFL) else body.le32(v.toLong() and 0xFFFFFFFFL)
            }
        }
        val fmt = if (extensible) {
            Bld().le16(0xFFFE).le16(channels).le32(rate.toLong()).le32((rate * channels * per).toLong()).le16(channels * per).le16(bits)
                .le16(22).le16(bits).le32(3L).le16(tag).bytes(ByteArray(14)).done()
        } else {
            Bld().le16(tag).le16(channels).le32(rate.toLong()).le32((rate * channels * per).toLong()).le16(channels * per).le16(bits).done()
        }
        val data = body.done()
        val dataChunk = Bld().ascii("data").le32(dataSize ?: data.size.toLong()).bytes(data).done()
        return WavFx.file(listOf(WavFx.chunk("fmt ", fmt), dataChunk))
    }

    private fun scan(bytes: ByteArray): WavInfo? = inTempDir { d -> scanWav(d.put("a.wav", bytes)) }

    private fun cutW(bytes: ByteArray, from: Long, to: Long, fadeIn: Long = 0L, fadeOut: Long = 0L): Pair<ByteArray, Long> = inTempDir { d ->
        val f = d.put("a.wav", bytes)
        val info = scanWav(f)!!
        val out = ByteArrayOutputStream()
        val n = cutWav(f, info, from, to, fadeIn, fadeOut, out)
        Pair(out.toByteArray(), n)
    }

    private fun sample16(file: ByteArray, info: WavInfo, frame: Int, channel: Int): Int {
        val at = (info.dataStart + frame * info.blockAlign + channel * 2).toInt()
        return (file[at].toInt() and 0xFF) or (file[at + 1].toInt() shl 8)
    }

    @Test
    fun theHeaderOfAWavFileIsRead() {
        val i = scan(wav(8000))!!
        assertEquals(1, i.format)
        assertEquals(2, i.channels)
        assertEquals(8000, i.sampleRate)
        assertEquals(16, i.bits)
        assertEquals(4, i.blockAlign)
        assertEquals(8000L, i.frames)
        assertEquals(1000L, i.durationMs)
        assertEquals(4000L, i.frameAt(500L))
        assertEquals(8000L, i.frameAt(99_000L))
        assertEquals(0L, i.frameAt(-5L))
    }

    @Test
    fun aWavFileOfAnyUsualKindIsRead() {
        for (bits in listOf(8, 16, 24, 32)) assertNotNull(bits.toString(), scan(wav(100, bits = bits)))
        assertEquals(3, scan(wav(100, bits = 32, tag = 3))!!.format)
        val ext = scan(wav(100, extensible = true))!!
        assertEquals(1, ext.format)
        assertEquals(100L, ext.frames)
        assertEquals(3, scan(wav(100, bits = 32, tag = 3, extensible = true))!!.format)
    }

    @Test
    fun aWavFileThatIsNotPlainSamplesIsRefused() {
        assertNull(scan(wav(100, tag = 2)))
        assertNull(scan(wav(100, bits = 12)))
        assertNull(scan(ByteArray(0)))
        assertNull(scan(noise(1, 1000)))
        assertNull(scan(cat("RIFF".toByteArray(), ByteArray(4), "AVI ".toByteArray(), ByteArray(40))))
        // The data before the format: nothing to say how to read it.
        val data = Bld().ascii("data").le32(4L).zeros(4).done()
        assertNull(scan(WavFx.file(listOf(data, WavFx.format()))))
    }

    @Test
    fun aSizeThatRunsPastTheEndMeansTheRestOfTheFile() {
        val i = scan(wav(1000, dataSize = 0xFFFFFFFFL))!!
        assertEquals(1000L, i.frames)
        val zero = scan(wav(1000, dataSize = 0L))!!
        assertEquals(1000L, zero.frames)
    }

    @Test
    fun aPieceOfAWavFileIsAWavFileWithTheSamplesThatWereThere() {
        val source = wav(8000)
        val (piece, n) = cutW(source, 250L, 750L)
        assertEquals(4000L, n)
        val info = scan(piece)!!
        assertEquals(4000L, info.frames)
        assertEquals(8000, info.sampleRate)
        assertEquals(500L, info.durationMs)
        // Sample 0 of the piece is sample 2000 of the song (250 ms at 8000 Hz): 2000 - 4000.
        assertEquals(-2000, sample16(piece, info, 0, 0))
        assertEquals(2000, sample16(piece, info, 0, 1))
        assertEquals(-2000 + 3999, sample16(piece, info, 3999, 0))
        assertEquals(piece.size.toLong() % 2, 0L)
    }

    @Test
    fun theSizesInTheHeaderOfAPieceAreRight() {
        val (piece, _) = cutW(wav(8000), 0L, 500L)
        val riff = (piece[4].toLong() and 0xFF) or ((piece[5].toLong() and 0xFF) shl 8) or ((piece[6].toLong() and 0xFF) shl 16) or ((piece[7].toLong() and 0xFF) shl 24)
        assertEquals(piece.size - 8L, riff)
        assertEquals("RIFF", String(piece, 0, 4, Charsets.ISO_8859_1))
        assertEquals("WAVE", String(piece, 8, 4, Charsets.ISO_8859_1))
    }

    @Test
    fun anOddLengthDataChunkIsPadded() {
        // 11025 Hz: one millisecond is 11 samples, and a sample is a byte: 11 bytes of data.
        val source = wav(1000, channels = 1, rate = 11025, bits = 8, sample = { i, _ -> i % 100 })
        val (piece, n) = cutW(source, 0L, 1L)
        assertEquals(11L, n)
        assertEquals(0, piece.size % 2)
        val riff = (piece[4].toLong() and 0xFF) or ((piece[5].toLong() and 0xFF) shl 8) or ((piece[6].toLong() and 0xFF) shl 16) or ((piece[7].toLong() and 0xFF) shl 24)
        assertEquals(piece.size - 8L, riff)
        assertEquals(11L, scan(piece)!!.frames)
        assertEquals(0, piece[piece.size - 1].toInt())
    }

    @Test
    fun aPieceFadesInAndOutInStraightLines() {
        val loud = wav(8000, sample = { _, c -> if (c == 0) 10_000 else -10_000 })
        val (piece, n) = cutW(loud, 0L, 1000L, fadeIn = 100L, fadeOut = 100L)
        assertEquals(8000L, n)
        val info = scan(piece)!!
        // 100 ms at 8000 Hz are 800 samples.
        assertEquals(0, sample16(piece, info, 0, 0))
        assertEquals(5000, sample16(piece, info, 400, 0))
        assertEquals(-5000, sample16(piece, info, 400, 1))
        assertEquals(10_000, sample16(piece, info, 800, 0))
        assertEquals(10_000, sample16(piece, info, 4000, 0))
        assertEquals(5000, sample16(piece, info, 8000 - 1 - 400, 0))
        assertEquals(0, sample16(piece, info, 7999, 0))
        assertEquals(0, sample16(piece, info, 7999, 1))
    }

    @Test
    fun withoutFadesTheSamplesAreNotTouched() {
        val source = wav(2000, sample = { i, c -> (i * 7 + c * 3) % 30000 - 15000 })
        val (piece, _) = cutW(source, 0L, 250L)
        val a = scan(source)!!
        val b = scan(piece)!!
        for (i in 0 until 2000) for (c in 0 until 2) assertEquals(sample16(source, a, i, c), sample16(piece, b, i, c))
    }

    @Test
    fun otherKindsOfSamplesFadeToo() {
        // 8 bits: 0 is the middle (128), the fade goes toward it.
        val eight = wav(1000, channels = 1, bits = 8, sample = { _, _ -> 100 })
        val (p8, _) = cutW(eight, 0L, 125L, fadeIn = 62L)
        val i8 = scan(p8)!!
        val first = p8[(i8.dataStart).toInt()].toInt() and 0xFF
        assertEquals(128, first)
        assertEquals(228, p8[(i8.dataStart + 900).toInt()].toInt() and 0xFF)
        // 24 bits.
        val t24 = wav(1000, channels = 1, bits = 24, sample = { _, _ -> 1_000_000 })
        val (p24, _) = cutW(t24, 0L, 125L, fadeIn = 62L)
        val i24 = scan(p24)!!
        val at = (i24.dataStart + 3 * 250).toInt()
        val mid = (p24[at].toInt() and 0xFF) or ((p24[at + 1].toInt() and 0xFF) shl 8) or (p24[at + 2].toInt() shl 16)
        assertEquals(Math.round(1_000_000 * (250f / 496f)).toInt(), mid)
        // 32 bits of floating point.
        val fl = wav(1000, channels = 1, bits = 32, tag = 3, sample = { _, _ -> 16384 })
        val (pf, _) = cutW(fl, 0L, 125L, fadeIn = 62L)
        val inf = scan(pf)!!
        val atf = (inf.dataStart + 4 * 248).toInt()
        val value = java.lang.Float.intBitsToFloat(
            (pf[atf].toInt() and 0xFF) or ((pf[atf + 1].toInt() and 0xFF) shl 8) or ((pf[atf + 2].toInt() and 0xFF) shl 16) or (pf[atf + 3].toInt() shl 24)
        )
        assertEquals(0.5f * (248f / 496f), value, 0.0001f)
    }

    @Test
    fun anEmptyWavPieceWritesNothing() {
        val (piece, n) = cutW(wav(8000), 500L, 500L)
        assertEquals(0L, n)
        assertEquals(0, piece.size)
    }

    @Test
    fun theShapeOfAWavFileIsItsLoudness() {
        // The first half is silence, the second half is as loud as it gets.
        val source = wav(8000, channels = 1, sample = { i, _ -> if (i < 4000) 0 else 32767 })
        val peaks = inTempDir { d ->
            val f = d.put("a.wav", source)
            wavPeaks(f, scanWav(f)!!, 10)
        }
        assertEquals(10, peaks.size)
        for (i in 0 until 5) assertEquals(0f, peaks[i], 0.0001f)
        for (i in 5 until 10) assertEquals(1f, peaks[i], 0.0001f)
    }

    @Test
    fun aPieceCutFromAWavFileAtTheEdgesOfTheSong() {
        val source = wav(8000)
        val (a, n) = cutW(source, 0L, 60_000L)
        assertEquals(8000L, n)
        assertEquals(scan(source)!!.frames, scan(a)!!.frames)
        val (b, m) = cutW(source, 900L, 1000L)
        assertEquals(800L, m)
        assertEquals(800L, scan(b)!!.frames)
    }

    @Test
    fun theFormatChunkOfTheSourceIsKeptForAnyKindOfFile() {
        val source = wav(500, extensible = true)
        val (piece, _) = cutW(source, 0L, 30L)
        val info = scan(piece)!!
        assertEquals(40, info.formatChunk.size)
        assertEquals(scan(source)!!.formatChunk.toList(), info.formatChunk.toList())
    }
}
