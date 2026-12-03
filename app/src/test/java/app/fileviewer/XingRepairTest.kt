package app.fileviewer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.roundToLong

class XingRepairTest {
    /** The size of a frame of the file that broke the player: MPEG 1, Layer III, 320 kbit/s, 48 kHz, stereo. */
    private val frame = 960

    private val mpeg1Stereo = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0xE4.toByte(), 0x00)

    private fun putInt(b: ByteArray, at: Int, v: Long) {
        for (i in 0..3) b[at + i] = (v shr (24 - 8 * i)).toByte()
    }

    private fun getInt(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 0..3) v = (v shl 8) or (b[at + i].toLong() and 0xFF)
        return v
    }

    private fun join(vararg parts: ByteArray): ByteArray {
        var out = ByteArray(0)
        for (p in parts) out += p
        return out
    }

    /** A frame with sound: a header and bytes that look like nothing in particular (and never like a marker). */
    private fun sound(size: Int = frame): ByteArray {
        val f = ByteArray(size) { 0x55 }
        mpeg1Stereo.copyInto(f)
        return f
    }

    /** A Xing or Info frame: [head], then the marker at [place], the flags, the two numbers and a table of 100 bytes. */
    private fun info(
        frames: Long,
        bytes: Long,
        marker: String = "Info",
        flags: Long = 0xF,
        head: ByteArray = mpeg1Stereo,
        place: Int = 36,
        size: Int = frame
    ): ByteArray {
        val f = ByteArray(size)
        head.copyInto(f)
        marker.toByteArray(Charsets.US_ASCII).copyInto(f, place)
        putInt(f, place + 4, flags)
        putInt(f, place + 8, frames)
        putInt(f, place + 12, bytes)
        for (i in 0 until 100) f[place + 16 + i] = (i * 256 / 100).toByte()
        return f
    }

    /** An ID3v2 tag with [body] bytes after its header (and a footer of the same length as the header when asked for). */
    private fun tag(body: Int, footer: Boolean = false, version: Int = 4): ByteArray {
        val h = ByteArray(10)
        "ID3".toByteArray(Charsets.US_ASCII).copyInto(h)
        h[3] = version.toByte()
        h[5] = if (footer) 0x10 else 0
        for (i in 0..3) h[6 + i] = ((body shr (21 - 7 * i)) and 0x7F).toByte()
        return join(h, ByteArray(body), if (footer) ByteArray(10) else ByteArray(0))
    }

    private fun reader(data: ByteArray) = StreamReader { at, n ->
        if (at >= data.size) ByteArray(0) else data.copyOfRange(at.toInt(), minOf(data.size.toLong(), at + n).toInt())
    }

    private fun patches(data: ByteArray, total: Long = data.size.toLong()) = repairedXingFrames(reader(data), total)

    private fun patched(data: ByteArray, list: List<StreamPatch>): ByteArray {
        val out = data.copyOf()
        applyStreamPatches(list, out, 0, out.size, 0)
        return out
    }

    /**
     * The layout of the file from Telegram that the player could not move around in: a tag, an Info frame that is right,
     * a stray tag of 44 bytes, a second Info frame that still describes the longer stream the file was cut from, the sound.
     */
    private class Layout(val data: ByteArray, val firstInfo: Int, val secondInfo: Int, val realFrames: Int)

    private fun theFileThatBrokeThePlayer(realFrames: Int = 80, missing: Int = 25): Layout {
        val head = tag(5000)
        val stray = tag(34)
        assertEquals(44, stray.size)
        val firstInfo = head.size
        val secondInfo = firstInfo + frame + stray.size
        val total = secondInfo + frame + realFrames * frame
        val first = info(frames = realFrames + 1L, bytes = (total - firstInfo).toLong())
        val second = info(frames = (realFrames + missing).toLong(), bytes = (realFrames + missing + 1L) * frame)
        val data = join(head, first, stray, second, *Array(realFrames) { sound() })
        assertEquals(total, data.size)
        return Layout(data, firstInfo, secondInfo, realFrames)
    }

    @Test
    fun theSecondInfoFrameOfTheFileThatBrokeThePlayerGetsTheTrueNumbers() {
        val f = theFileThatBrokeThePlayer()
        val at = f.secondInfo + 36
        // Before: the frame promises a stream that reaches far past the end of the file.
        assertTrue(f.secondInfo + getInt(f.data, at + 12) > f.data.size + 1)
        val list = patches(f.data)
        assertEquals(1, list.size)
        assertEquals((at + 8).toLong(), list[0].offset)
        assertEquals(8, list[0].bytes.size)
        val fixed = patched(f.data, list)
        assertEquals(f.realFrames.toLong(), getInt(fixed, at + 8))
        assertEquals((f.data.size - f.secondInfo).toLong(), getInt(fixed, at + 12))
        // Nothing else was touched: the first frame, the tag, the flags, the table and the sound are as they were.
        for (i in f.data.indices) {
            if (i in (at + 8) until (at + 16)) continue
            assertEquals("byte $i", f.data[i], fixed[i])
        }
    }

    @Test
    fun aFirstInfoFrameThatIsRightIsLeftAloneEvenWhenASecondOneIsWrong() {
        val f = theFileThatBrokeThePlayer()
        val list = patches(f.data)
        assertTrue(list.none { it.offset in (f.firstInfo + 36 + 8).toLong() until (f.firstInfo + 36 + 16).toLong() })
    }

    @Test
    fun withTheNumbersRepairedEveryPlaceOfTheBarIsInsideTheFile() {
        // The arithmetic of ExoPlayer 1.4 with the numbers of an Info frame that has a table: the time is turned into a
        // share of the stream, the share into a byte; the end of the bar is the last byte that the frame declares.
        fun farthestPlace(data: ByteArray, frameAt: Int): Long {
            val at = frameAt + 36
            val frames = getInt(data, at + 8)
            val size = getInt(data, at + 12)
            var farthest = 0L
            for (tenth in 0..1000) {
                val percent = tenth / 10.0
                val scaled = if (percent >= 100.0) 256.0 else {
                    val i = percent.toInt()
                    val prev = (data[at + 16 + i].toInt() and 0xFF).toDouble()
                    val next = if (i == 99) 256.0 else (data[at + 16 + i + 1].toInt() and 0xFF).toDouble()
                    prev + (percent - i) * (next - prev)
                }
                val offset = ((scaled / 256.0) * size).roundToLong().coerceIn(frame.toLong(), size - 1)
                farthest = maxOf(farthest, frameAt + offset)
            }
            assertTrue(frames > 0)
            return farthest
        }

        val f = theFileThatBrokeThePlayer()
        val total = f.data.size.toLong()
        // As the file is, the end of the bar asks for a byte that is not there: that is the error of the player.
        assertTrue(farthestPlace(f.data, f.secondInfo) > total)
        val fixed = patched(f.data, patches(f.data))
        assertTrue(farthestPlace(fixed, f.secondInfo) <= total)
    }

    @Test
    fun theFrameCountThatIsWorkedOutIsTheRealOneForAConstantBitrate() {
        for (real in listOf(1, 2, 7, 80, 513)) {
            for (missing in listOf(1, 3, 100)) {
                val f = theFileThatBrokeThePlayer(real, missing)
                val fixed = patched(f.data, patches(f.data))
                assertEquals("real $real missing $missing", real.toLong(), getInt(fixed, f.secondInfo + 36 + 8))
            }
        }
    }

    @Test
    fun theFrameCountIsNeverLessThanOne() {
        // A frame that declares a huge stream over a file with nothing but that frame in it: no sound is left, a count of
        // zero would be what the arithmetic gives, and a player takes zero for "not known".
        val alone = info(frames = 1_000_000, bytes = 1_000_001L * frame)
        val fixedAlone = patched(alone, patches(alone))
        assertEquals(1L, getInt(fixedAlone, 36 + 8))
        assertEquals(frame.toLong(), getInt(fixedAlone, 36 + 12))
        // With one frame of sound behind it the count is that one frame.
        val data = join(alone, sound())
        val fixed = patched(data, patches(data))
        assertEquals(1L, getInt(fixed, 36 + 8))
        assertEquals((2 * frame).toLong(), getInt(fixed, 36 + 12))
    }

    @Test
    fun aByteCountThatEndsAtOrJustBeyondTheEndOfTheFileIsLeftAlone() {
        val sounds = 20
        val total = (sounds + 1) * frame
        // The last place that is asked for is the byte before the declared end; the byte just past the file is still a place.
        for (extra in listOf(-19_000L, -500L, -1L, 0L, 1L)) {
            val data = join(info(frames = sounds.toLong(), bytes = total + extra), *Array(sounds) { sound() })
            assertTrue("extra $extra", patches(data).isEmpty())
        }
        for (extra in listOf(2L, 3L, 960L, 100_000L)) {
            val data = join(info(frames = sounds.toLong(), bytes = total + extra), *Array(sounds) { sound() })
            assertEquals("extra $extra", 1, patches(data).size)
        }
    }

    @Test
    fun aFileThatIsRightHasNothingToRepairWithOrWithoutATag() {
        val sounds = 30
        val body = Array(sounds) { sound() }
        val bare = join(info(frames = sounds.toLong(), bytes = (sounds + 1L) * frame), *body)
        assertTrue(patches(bare).isEmpty())
        val head = tag(300)
        val tagged = join(head, info(frames = sounds.toLong(), bytes = (sounds + 1L) * frame), *body)
        assertTrue(patches(tagged).isEmpty())
        // No Info frame at all: plain sound.
        assertTrue(patches(join(*Array(10) { sound() })).isEmpty())
    }

    @Test
    fun aXingFrameOfAChangingBitrateIsRepairedLikeAnInfoFrame() {
        val sounds = 40
        val total = (sounds + 1) * frame
        val data = join(info(frames = sounds + 50L, bytes = total + 50L * frame, marker = "Xing"), *Array(sounds) { sound() })
        val list = patches(data)
        assertEquals(1, list.size)
        assertEquals((36 + 8).toLong(), list[0].offset)
        val fixed = patched(data, list)
        assertEquals(sounds.toLong(), getInt(fixed, 36 + 8))
        assertEquals(total.toLong(), getInt(fixed, 36 + 12))
        // The marker, the flags and the table stay: only the two numbers are replaced.
        assertEquals("Xing", String(fixed, 36, 4, Charsets.US_ASCII))
        assertEquals(0xFL, getInt(fixed, 36 + 4))
        assertArrayEquals(data.copyOfRange(36 + 16, 36 + 116), fixed.copyOfRange(36 + 16, 36 + 116))
    }

    @Test
    fun theMarkerIsLookedForWhereTheKindOfFrameKeepsIt() {
        val sounds = 12
        val b = { v: Int -> v.toByte() }
        // MPEG 1 stereo 36, MPEG 1 mono 21, MPEG 2 stereo 21, MPEG 2.5 stereo 21, MPEG 2 mono 13, MPEG 2.5 mono 13.
        val kinds = listOf(
            Triple("MPEG 1 stereo", byteArrayOf(b(0xFF), b(0xFB), b(0x90), b(0x00)), 36),
            Triple("MPEG 1 mono", byteArrayOf(b(0xFF), b(0xFB), b(0x90), b(0xC0)), 21),
            Triple("MPEG 2 stereo", byteArrayOf(b(0xFF), b(0xF3), b(0x90), b(0x00)), 21),
            Triple("MPEG 2.5 stereo", byteArrayOf(b(0xFF), b(0xE3), b(0x90), b(0x00)), 21),
            Triple("MPEG 2 mono", byteArrayOf(b(0xFF), b(0xF3), b(0x90), b(0xC0)), 13),
            Triple("MPEG 2.5 mono", byteArrayOf(b(0xFF), b(0xE3), b(0x90), b(0xC0)), 13)
        )
        for ((name, head, place) in kinds) {
            val total = (sounds + 1) * frame
            val tail = Array(sounds) { sound() }
            val lying = join(info(frames = sounds + 9L, bytes = total + 9L * frame, head = head, place = place), *tail)
            val list = patches(lying)
            assertEquals(name, 1, list.size)
            assertEquals(name, (place + 8).toLong(), list[0].offset)
            // The marker where another kind of frame keeps it is no marker.
            for (wrong in listOf(36, 21, 13).filter { it != place }) {
                val misplaced = join(info(frames = sounds + 9L, bytes = total + 9L * frame, head = head, place = wrong), *tail)
                assertTrue("$name with the marker at $wrong", patches(misplaced).isEmpty())
            }
        }
    }

    @Test
    fun onlyLayerThreeFramesWithAValidHeaderCarryAMarker() {
        val sounds = 12
        val total = (sounds + 1) * frame
        val tail = Array(sounds) { sound() }
        val b = { v: Int -> v.toByte() }
        val heads = mapOf(
            "layer II" to byteArrayOf(b(0xFF), b(0xFD), b(0xE4), b(0x00)),
            "layer I" to byteArrayOf(b(0xFF), b(0xFF), b(0xE4), b(0x00)),
            "reserved layer" to byteArrayOf(b(0xFF), b(0xF9), b(0xE4), b(0x00)),
            "reserved version" to byteArrayOf(b(0xFF), b(0xEB), b(0xE4), b(0x00)),
            "free bitrate" to byteArrayOf(b(0xFF), b(0xFB), b(0x04), b(0x00)),
            "bad bitrate" to byteArrayOf(b(0xFF), b(0xFB), b(0xF4), b(0x00)),
            "bad sampling rate" to byteArrayOf(b(0xFF), b(0xFB), b(0xEC), b(0x00)),
            "no sync" to byteArrayOf(b(0xFF), b(0xDB), b(0xE4), b(0x00))
        )
        for ((name, head) in heads) {
            // Such a frame cannot start the stream, so it follows a tag. The marker is put at every place that some kind of
            // frame keeps it at, for a stereo and for a mono header alike: none of them makes the bytes a frame with a marker.
            for (channels in listOf(0x00, 0xC0)) {
                val h = head.copyOf().also { it[3] = b(channels) }
                for (place in listOf(36, 21, 13)) {
                    val data = join(tag(20), info(frames = sounds + 9L, bytes = total + 9L * frame, head = h, place = place), *tail)
                    assertTrue("$name, channels $channels, marker at $place", patches(data).isEmpty())
                }
            }
        }
        // The same stream with a good header is repaired: the fixture is not what stops the others.
        val good = join(tag(20), info(frames = sounds + 9L, bytes = total + 9L * frame), *tail)
        assertEquals(1, patches(good).size)
    }

    @Test
    fun theFirstByteOfAFrameHasToBeTheSyncByte() {
        val sounds = 12
        val total = (sounds + 1) * frame
        val tail = Array(sounds) { sound() }
        val b = { v: Int -> v.toByte() }
        // The other three bytes are those of a good header and the marker is where such a frame keeps it. A tag is in front of
        // it, so that the stream itself may begin with anything.
        for (first in listOf(0x00, 0x7F, 0xFE, 0xEF)) {
            val head = byteArrayOf(b(first), b(0xFB), b(0xE4), b(0x00))
            val data = join(tag(20), info(frames = sounds + 9L, bytes = total + 9L * frame, head = head), *tail)
            assertTrue("first byte $first", patches(data).isEmpty())
        }
    }

    @Test
    fun aFrameWithoutBothNumbersIsLeftAlone() {
        val sounds = 20
        val total = (sounds + 1) * frame
        for (flags in listOf(0L, 1L, 2L, 4L, 5L, 6L, 8L)) {
            val data = join(info(frames = sounds + 9L, bytes = total + 9L * frame, flags = flags), *Array(sounds) { sound() })
            assertTrue("flags $flags", patches(data).isEmpty())
        }
        for (flags in listOf(3L, 7L, 0xFL, 0xFFFFFFFFL)) {
            val data = join(info(frames = sounds + 9L, bytes = total + 9L * frame, flags = flags), *Array(sounds) { sound() })
            assertEquals("flags $flags", 1, patches(data).size)
        }
    }

    @Test
    fun aFrameWithANumberOfZeroIsLeftAlone() {
        val sounds = 20
        val tail = Array(sounds) { sound() }
        assertTrue(patches(join(info(frames = 0, bytes = 99L * frame), *tail)).isEmpty())
        assertTrue(patches(join(info(frames = 99, bytes = 0), *tail)).isEmpty())
    }

    @Test
    fun numbersOfThirtyTwoBitsAreReadAndWrittenWholeAndNothingIsLostInABigStream() {
        // A long recording has big numbers: every one of the four bytes matters, the top bit included (no sign must creep in).
        // The stream is only a frame at its start and zero bytes after it; its length is what the caller says it is.
        class Case(val frames: Long, val bytes: Long, val total: Long, val fixedFrames: Long)
        val cases = listOf(
            // 4.27 GB declared, 3 GB there: every byte of the numbers is 0x80 or more.
            Case(0xF1234567L, 0xFEDCBA98L, 3_000_000_000L, 2_838_448_660L),
            // The largest number there is, a file of 300 MB.
            Case(0x7FFFFFF0L, 0xFFFFFFFFL, 300_000_000L, 149_999_998L)
        )
        for (c in cases) {
            val frameBytes = info(frames = c.frames, bytes = c.bytes)
            val huge = StreamReader { at, n ->
                val end = minOf(c.total, at + n)
                if (at >= end) ByteArray(0)
                else ByteArray((end - at).toInt()) { i -> if (at + i < frameBytes.size) frameBytes[(at + i).toInt()] else 0 }
            }
            val list = repairedXingFrames(huge, c.total)
            assertEquals("${c.total}", 1, list.size)
            assertEquals(c.fixedFrames, getInt(list[0].bytes, 0))
            assertEquals(c.total, getInt(list[0].bytes, 4))
        }
    }

    @Test
    fun aStreamThatDoesNotBeginLikeMp3IsNotLookedAt() {
        val sounds = 12
        val total = (sounds + 1) * frame
        val lying = info(frames = sounds + 9L, bytes = total + 9L * frame)
        val tail = Array(sounds) { sound() }
        // Something else in front of the frame, and no tag: a different kind of file.
        val other = join(byteArrayOf(0x52, 0x49, 0x46, 0x46), ByteArray(60), lying, *tail)
        assertTrue(patches(other).isEmpty())
        assertTrue(patches(join(byteArrayOf(0x66, 0x4C, 0x61, 0x43), lying, *tail)).isEmpty())
        // The same bytes that begin with the frame are repaired.
        assertEquals(1, patches(join(lying, *tail)).size)
    }

    @Test
    fun withoutATagTheStreamHasToBeginWithTheSyncOfAFrame() {
        val sounds = 12
        val total = (sounds + 1) * frame
        val lying = info(frames = sounds + 9L, bytes = total + 9L * frame)
        val tail = Array(sounds) { sound() }
        assertEquals(1, patches(join(lying, *tail)).size)
        // One byte of anything in front of the frame: the stream does not begin with it.
        assertTrue(patches(join(byteArrayOf(0x00), lying, *tail)).isEmpty())
        // The first byte of a sync, and a second one that lacks one of its three top bits (or all of them).
        for (second in listOf(0x00, 0x1F, 0x80, 0xA0, 0xC0, 0xDF)) {
            assertTrue("second byte $second", patches(join(byteArrayOf(0xFF.toByte(), second.toByte()), lying, *tail)).isEmpty())
        }
    }

    @Test
    fun paddingBehindATagDoesNotStopTheSearchForTheFrame() {
        val sounds = 12
        val total = (sounds + 1) * frame
        val lying = info(frames = sounds + 9L, bytes = total + 9L * frame)
        val tail = Array(sounds) { sound() }
        // Tags are often followed by a few bytes of nothing before the first frame.
        for (padding in listOf(0, 1, 7, 300)) {
            val data = join(tag(20), ByteArray(padding), lying, *tail)
            val list = patches(data)
            assertEquals("padding $padding", 1, list.size)
            assertEquals("padding $padding", (30 + padding + 36 + 8).toLong(), list[0].offset)
        }
    }

    @Test
    fun theAudioStartsBehindEveryTagAtTheHead() {
        val sounds = 14
        val tail = Array(sounds) { sound() }
        for (footer in listOf(false, true)) {
            val tags = join(tag(100), tag(0), tag(700, footer = footer))
            val total = tags.size + (sounds + 1) * frame
            val data = join(tags, info(frames = sounds + 9L, bytes = (sounds + 10L) * frame), *tail)
            assertEquals(total, data.size)
            val list = patches(data)
            assertEquals("footer $footer", 1, list.size)
            assertEquals("footer $footer", (tags.size + 36 + 8).toLong(), list[0].offset)
            assertEquals("footer $footer", (data.size - tags.size).toLong(), getInt(patched(data, list), tags.size + 36 + 12))
        }
    }

    @Test
    fun aFooterIsOnlyCountedInATagOfVersionFour() {
        val tail = Array(5) { sound() }
        val body = 50
        // Version 3 has no footer: the flag bit that means one in version 4 is nothing there.
        val v3 = tag(body, footer = false, version = 3).also { it[5] = 0x10 }
        assertEquals(10L + body, audioStartOf(reader(join(v3, info(5, 6L * frame), *tail)), 100_000L))
        val v4 = tag(body, footer = true, version = 4)
        assertEquals(10L + body + 10, audioStartOf(reader(join(v4, info(5, 6L * frame), *tail)), 100_000L))
    }

    @Test
    fun aBrokenTagIsNoTagAndTheStreamIsLeftAlone() {
        val sounds = 14
        val tail = Array(sounds) { sound() }
        val lying = info(frames = sounds + 9L, bytes = (sounds + 10L) * frame)
        // A size byte of 0x80 or more cannot be part of a size of 7 bits per byte.
        val bad = tag(100).also { it[8] = 0x80.toByte() }
        assertEquals(0L, audioStartOf(reader(join(bad, lying, *tail)), 100_000L))
        assertTrue(patches(join(bad, lying, *tail)).isEmpty())
        // A tag that says it is longer than the stream.
        val long = tag(100).also { it[7] = 0x7F; it[8] = 0x7F }
        assertEquals(0L, audioStartOf(reader(join(long, lying, *tail)), 20_000L))
        // Only the header is there.
        assertEquals(0L, audioStartOf(reader(tag(100).copyOf(9)), 100L))
    }

    @Test
    fun aHeaderThatOnlyLooksLikeATagIsNoTag() {
        val sounds = 14
        val tail = Array(sounds) { sound() }
        val lying = info(frames = sounds + 9L, bytes = (sounds + 10L) * frame)
        // Each of the three letters matters: with a size that would fit, the bytes are still not a tag.
        for (word in listOf("XD3", "IX3", "IDX", "id3", "ID2")) {
            val fake = tag(100)
            word.toByteArray(Charsets.US_ASCII).copyInto(fake)
            val data = join(fake, lying, *tail)
            assertEquals(word, 0L, audioStartOf(reader(data), 100_000L))
            assertTrue(word, patches(data).isEmpty())
        }
        // The real one, with the same size, is a tag, and what is behind it is repaired.
        assertEquals(1, patches(join(tag(100), lying, *tail)).size)
    }

    @Test
    fun aSizeThatUsesTheLargestValueOfEveryByteIsRead() {
        // 0x7F is the largest value of a byte of 7 bits: a size made of such bytes is a size, not a broken tag.
        for (body in listOf(0x7F, 0x7F * 128, 0x7F * 128 + 0x7F, 0x7F * 128 * 128 + 0x7F)) {
            val t = tag(body)
            assertEquals("body $body", 10L + body, audioStartOf(reader(t), t.size + 100L))
        }
        val t = tag(0x7F * 128 + 0x7F)
        val sounds = 14
        val data = join(t, info(frames = sounds + 9L, bytes = (sounds + 10L) * frame), *Array(sounds) { sound() })
        assertEquals((t.size + 36 + 8).toLong(), patches(data)[0].offset)
    }

    @Test
    fun onlyTheFooterBitMakesAFooter() {
        val body = 50
        val total = 100_000L
        // The other flag bits of a tag of version 4 (unsynchronisation, extended header, experimental, and the unused ones).
        for (flags in listOf(0x80, 0x40, 0x20, 0xE0, 0x0F, 0xEF)) {
            val t = tag(body, version = 4).also { it[5] = flags.toByte() }
            assertEquals("flags $flags", 10L + body, audioStartOf(reader(t), total))
        }
        for (flags in listOf(0x10, 0x30, 0xF0, 0x1F)) {
            val t = tag(body, version = 4).also { it[5] = flags.toByte() }
            assertEquals("flags $flags", 10L + body + 10, audioStartOf(reader(t), total))
        }
    }

    @Test
    fun aStreamThatIsOnlyTagsHasNoAudioAndTheAudioStartsAtItsEnd() {
        val tags = join(tag(100), tag(20))
        // A tag that ends exactly where the stream ends is a tag: the audio would start behind it, and there is none.
        assertEquals(tags.size.toLong(), audioStartOf(reader(tags), tags.size.toLong()))
        // One byte less and the last tag does not fit into the stream: it is no tag, and the audio starts in front of it.
        assertEquals(110L, audioStartOf(reader(tags), tags.size - 1L))
        // What looks like a frame inside the last tag is part of the tag, not audio.
        val fake = info(frames = 500, bytes = 501L * frame)
        val inner = tag(frame).also { fake.copyInto(it, 10) }
        val data = join(tag(10), inner)
        assertEquals(data.size.toLong(), audioStartOf(reader(data), data.size.toLong()))
        assertTrue(patches(data).isEmpty())
    }

    @Test
    fun noMoreThanEightTagsAreSkipped() {
        val tags = Array(12) { tag(0) }
        assertEquals(80L, audioStartOf(reader(join(*tags, sound())), 100_000L))
    }

    @Test
    fun onlyTheStartOfTheAudioIsSearched() {
        val tail = { n: Int -> Array(n) { sound() } }
        // 62 frames are 59,520 bytes: the Info frame is inside the 64 KB that are searched ...
        val near = 62
        val total1 = (near + 1 + 5) * frame
        val inside = join(tag(10), *tail(near), info(frames = 3, bytes = 4L * frame + total1), *tail(5))
        assertEquals(1, patches(inside).size)
        // ... and 70 frames (67,200 bytes) are not.
        val far = 70
        val total2 = (far + 1 + 5) * frame
        val outside = join(tag(10), *tail(far), info(frames = 3, bytes = 4L * frame + total2), *tail(5))
        assertTrue(patches(outside).isEmpty())
    }

    @Test
    fun everyLyingFrameIsRepaired() {
        val sounds = 30
        val head = join(info(frames = 100, bytes = 101L * frame), info(frames = 200, bytes = 201L * frame))
        val data = join(head, *Array(sounds) { sound() })
        val list = patches(data)
        // Both sit at the start, so both are found: the first at 0, the second at one frame in.
        assertEquals(listOf(44L, (frame + 44).toLong()), list.map { it.offset })
        val fixed = patched(data, list)
        // The second frame has the sound behind it and nothing else: 30 frames in 31 frames' worth of bytes (itself included).
        assertEquals(sounds.toLong(), getInt(fixed, frame + 36 + 8))
        assertEquals((data.size - frame).toLong(), getInt(fixed, frame + 36 + 12))
        assertEquals(data.size.toLong(), getInt(fixed, 36 + 12))
    }

    @Test
    fun aStreamThatChangedWhileItWasReadIsNotPatchedWithNonsense() {
        val f = theFileThatBrokeThePlayer()
        // The stream is said to end where the second frame begins (or before it): there is nothing left to count in it.
        for (total in listOf(f.secondInfo.toLong(), f.secondInfo - 1L, f.firstInfo.toLong() + 100L)) {
            val list = patches(f.data, total)
            assertTrue("total $total", list.none { it.offset == (f.secondInfo + 36 + 8).toLong() })
            for (p in list) assertTrue("total $total", getInt(p.bytes, 0) >= 1L && getInt(p.bytes, 4) >= 1L)
        }
        assertTrue(patches(f.data, 0L).isEmpty())
        assertTrue(patches(f.data, -5L).isEmpty())
    }

    @Test
    fun emptyAndTruncatedStreamsAreFine() {
        assertTrue(patches(ByteArray(0), 0L).isEmpty())
        assertTrue(patches(ByteArray(0), 100L).isEmpty())
        assertTrue(patches(byteArrayOf(0xFF.toByte()), 1L).isEmpty())
        val f = theFileThatBrokeThePlayer()
        // Cut at every length around the second frame: nothing throws, and a cut inside the numbers is not repaired.
        for (cut in (f.secondInfo + 30)..(f.secondInfo + 60)) {
            val part = f.data.copyOf(cut)
            val list = patches(part, cut.toLong())
            for (p in list) assertTrue(p.end <= cut)
        }
        val inNumbers = f.data.copyOf(f.secondInfo + 36 + 15)
        assertTrue(patches(inNumbers, inNumbers.size.toLong()).none { it.offset == (f.secondInfo + 36 + 8).toLong() })
        val whole = f.data.copyOf(f.secondInfo + 36 + 16)
        assertEquals(1, patches(whole, f.data.size.toLong()).count { it.offset == (f.secondInfo + 36 + 8).toLong() })
    }

    @Test
    fun randomBytesNeverThrowAndPatchesStayInsideTheStream() {
        val rnd = Random(20261202)
        repeat(3000) {
            val len = rnd.nextInt(3000)
            val data = ByteArray(len)
            rnd.nextBytes(data)
            // Sprinkle frames, markers and tags into the noise.
            repeat(rnd.nextInt(6)) {
                if (len > 200) {
                    val at = rnd.nextInt(len - 100)
                    when (rnd.nextInt(4)) {
                        0 -> mpeg1Stereo.copyInto(data, at)
                        1 -> "Info".toByteArray().copyInto(data, at)
                        2 -> "Xing".toByteArray().copyInto(data, at)
                        else -> "ID3".toByteArray().copyInto(data, at)
                    }
                }
            }
            if (len > 100 && rnd.nextBoolean()) {
                mpeg1Stereo.copyInto(data, 0)
                "Info".toByteArray().copyInto(data, 36)
                putInt(data, 40, rnd.nextInt(16).toLong())
                putInt(data, 44, rnd.nextInt(1000).toLong())
                putInt(data, 48, rnd.nextInt(1_000_000).toLong())
            }
            val total = len + rnd.nextInt(5) - 1L
            val list = repairedXingFrames(reader(data), total)
            for (p in list) {
                assertEquals(8, p.bytes.size)
                assertTrue(p.offset >= 0 && p.end <= len)
            }
        }
    }

    @Test
    fun readsOfAnySizeFromAnyPlaceGiveTheSameBytesAsOneWholeRead() {
        val f = theFileThatBrokeThePlayer()
        val list = patches(f.data)
        val whole = patched(f.data, list)
        val rnd = Random(7)
        repeat(400) {
            val from = rnd.nextInt(f.data.size)
            val to = minOf(f.data.size, from + 1 + rnd.nextInt(5000))
            // The bytes are read in pieces of every size, each put through the patches at its own place.
            val got = f.data.copyOfRange(from, to)
            var at = 0
            while (at < got.size) {
                val n = minOf(got.size - at, 1 + rnd.nextInt(40))
                applyStreamPatches(list, got, at, n, (from + at).toLong())
                at += n
            }
            assertArrayEquals("from $from to $to", whole.copyOfRange(from, to), got)
        }
        // Reads that end or begin exactly at the edges of the patch.
        val p = list[0]
        for (cut in 0..8) {
            val a = f.data.copyOfRange((p.offset - 5).toInt(), (p.offset + cut).toInt())
            applyStreamPatches(list, a, 0, a.size, p.offset - 5)
            assertArrayEquals("end $cut", whole.copyOfRange((p.offset - 5).toInt(), (p.offset + cut).toInt()), a)
            val c = f.data.copyOfRange((p.offset + cut).toInt(), (p.offset + 20).toInt())
            applyStreamPatches(list, c, 0, c.size, p.offset + cut)
            assertArrayEquals("start $cut", whole.copyOfRange((p.offset + cut).toInt(), (p.offset + 20).toInt()), c)
        }
    }

    @Test
    fun aReadIntoTheMiddleOfABufferChangesOnlyItsOwnPart() {
        val patch = StreamPatch(100, byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        val buffer = ByteArray(20) { 9 }
        // 10 bytes read from place 96 land at offset 5 of the buffer: places 100..105 are buffer offsets 9..14.
        applyStreamPatches(listOf(patch), buffer, 5, 10, 96)
        val expected = ByteArray(20) { 9 }
        for (i in 0 until 6) expected[9 + i] = (i + 1).toByte()
        assertArrayEquals(expected, buffer)
        // Nothing to do for reads that do not touch the patch, for no patches and for empty reads.
        val untouched = ByteArray(20) { 9 }
        applyStreamPatches(listOf(patch), untouched, 0, 20, 0)
        applyStreamPatches(listOf(patch), untouched, 0, 20, 108)
        applyStreamPatches(emptyList(), untouched, 0, 20, 100)
        applyStreamPatches(listOf(patch), untouched, 0, 0, 100)
        assertArrayEquals(ByteArray(20) { 9 }, untouched)
        assertEquals(108L, patch.end)
        assertFalse(patch.bytes.isEmpty())
    }
}
