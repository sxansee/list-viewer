package app.fileviewer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.util.Random

class RepairedStreamTest {
    private val frame = 960
    private val mpeg1Stereo = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0xE4.toByte(), 0x00)

    private fun putInt(b: ByteArray, at: Int, v: Long) {
        for (i in 0..3) b[at + i] = (v shr (24 - 8 * i)).toByte()
    }

    private fun join(vararg parts: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (p in parts) out.write(p)
        return out.toByteArray()
    }

    private fun sound(): ByteArray {
        val f = ByteArray(frame) { 0x55 }
        mpeg1Stereo.copyInto(f)
        return f
    }

    private fun info(frames: Long, bytes: Long): ByteArray {
        val f = ByteArray(frame)
        mpeg1Stereo.copyInto(f)
        "Info".toByteArray(Charsets.US_ASCII).copyInto(f, 36)
        putInt(f, 40, 0xF)
        putInt(f, 44, frames)
        putInt(f, 48, bytes)
        for (i in 0 until 100) f[52 + i] = (i * 256 / 100).toByte()
        return f
    }

    private fun tag(body: Int): ByteArray {
        val h = ByteArray(10)
        "ID3".toByteArray(Charsets.US_ASCII).copyInto(h)
        h[3] = 4
        for (i in 0..3) h[6 + i] = ((body shr (21 - 7 * i)) and 0x7F).toByte()
        return join(h, ByteArray(body))
    }

    /** The shape of the file that broke the player: a tag, a right Info frame, a stray tag, a wrong Info frame, the sound. */
    private fun brokenFile(tagBody: Int = 5000, realFrames: Int = 80, missing: Int = 25): ByteArray {
        val head = tag(tagBody)
        val stray = tag(34)
        val second = head.size + frame + stray.size
        val total = second + frame + realFrames * frame
        val first = info(realFrames + 1L, (total - head.size).toLong())
        val wrong = info((realFrames + missing).toLong(), (realFrames + missing + 1L) * frame)
        return join(head, first, stray, wrong, *Array(realFrames) { sound() })
    }

    /** A file whose Info frame tells the truth. */
    private fun goodFile(realFrames: Int = 60): ByteArray {
        val total = (realFrames + 1) * frame
        return join(info(realFrames.toLong(), total.toLong()), *Array(realFrames) { sound() })
    }

    private fun reader(data: ByteArray) = StreamReader { at, n ->
        if (at >= data.size) ByteArray(0) else data.copyOfRange(at.toInt(), minOf(data.size.toLong(), at + n).toInt())
    }

    /** What the stream has to look like: the file with the patches that XingRepair finds in it put in. */
    private fun expected(data: ByteArray): ByteArray {
        val list = repairedXingFrames(reader(data), data.size.toLong())
        val out = data.copyOf()
        applyStreamPatches(list, out, 0, out.size, 0)
        return out
    }

    /**
     * A data source in little: [data] is read from the place given to [open], and each read gives at most the next
     * size of [sizes] (taken in turn). [data] can be exchanged, as when a file is written between two reads.
     */
    private class Serve(var data: ByteArray, var sizes: IntArray = intArrayOf(4096)) : ByteSource {
        var at = 0
        var calls = 0
        var delivered = 0L

        fun open(from: Long) {
            at = from.toInt()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (at >= data.size) return -1
            val n = minOf(length, sizes[calls % sizes.size], data.size - at)
            calls++
            System.arraycopy(data, at, buffer, offset, n)
            at += n
            delivered += n
            return n
        }
    }

    /** Fails on the reads whose numbers (counted from 1) are in [failOn], otherwise reads through [inner]. */
    private class Failing(val inner: ByteSource, val failOn: Set<Int>, val always: Boolean = false) : ByteSource {
        var calls = 0
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            calls++
            if (always || calls in failOn) throw IOException("the source failed at read $calls")
            return inner.read(buffer, offset, length)
        }
    }

    /** Reads everything from [stream] with buffers of the sizes in [buffers] (taken in turn); each buffer has 3 bytes on both sides that must not change. */
    private fun drain(stream: RepairedStream, buffers: IntArray, limit: Int = Int.MAX_VALUE): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var turn = 0
        while (true) {
            val size = buffers[turn % buffers.size]
            turn++
            val buf = ByteArray(size + 6) { 0x7E }
            val n = stream.read(buf, 3, size)
            for (i in 0 until 3) assertEquals(0x7E.toByte(), buf[i])
            for (i in 3 + maxOf(n, 0) until buf.size) assertEquals("past the bytes that were read", 0x7E.toByte(), buf[i])
            if (n < 0) break
            assertTrue("a read of $size bytes gave $n", n in 1..size)
            out.write(buf, 3, n)
            if (out.size() > limit) fail("more bytes than the stream has")
        }
        return out.toByteArray()
    }

    /** What the data source does at an open: the source is placed, the stream is told. */
    private fun open(stream: RepairedStream, serve: Serve, key: Any, from: Long, whole: Boolean = true, remaining: Long = serve.data.size - from) {
        serve.open(from)
        stream.begin(key, from, remaining, whole)
    }

    // ---- the stream of the file that broke the player ----

    @Test
    fun theWrongInfoFrameIsPutRightInTheStreamThePlayerReads() {
        val data = brokenFile()
        val serve = Serve(data)
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 0)
        val served = drain(stream, intArrayOf(8192), data.size)
        assertArrayEquals(expected(data), served)
        assertFalse("the file is changed", data.contentEquals(served))
        assertTrue(stream.note, stream.note.startsWith("MP3 header: fixed 1 ("))
        // The numbers that the note quotes are the ones that are in the stream now.
        assertTrue(stream.note, stream.note.contains(": 80 frames, ${data.size - (10 + 5000 + frame + 44)} bytes)"))
    }

    @Test
    fun aFileThatTellsTheTruthIsServedAsItIs() {
        val data = goodFile()
        val serve = Serve(data, intArrayOf(1000))
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 0)
        assertArrayEquals(data, drain(stream, intArrayOf(4096)))
        assertEquals("MP3 header: nothing to fix", stream.note)
    }

    @Test
    fun theSizesOfThePiecesDoNotChangeWhatThePlayerGets() {
        val data = brokenFile(tagBody = 3000)
        val want = expected(data)
        val sources = listOf(intArrayOf(1), intArrayOf(3, 5, 7), intArrayOf(4096), intArrayOf(65536), intArrayOf(1, 100000), intArrayOf(960))
        val buffers = listOf(intArrayOf(1), intArrayOf(7), intArrayOf(16384), intArrayOf(1 shl 20), intArrayOf(2, 4096, 3))
        for (s in sources) {
            for (b in buffers) {
                val serve = Serve(data, s)
                val stream = RepairedStream(serve)
                open(stream, serve, "a", 0)
                assertArrayEquals("source ${s.toList()} buffers ${b.toList()}", want, drain(stream, b, data.size))
            }
        }
    }

    @Test
    fun randomFilesComeOutRightWhateverThePieces() {
        val rnd = Random(20261203)
        repeat(80) { round ->
            val tagBody = if (rnd.nextInt(4) == 0) 0 else rnd.nextInt(70000)
            val real = 5 + rnd.nextInt(60)
            val lying = rnd.nextBoolean()
            val data = when {
                tagBody == 0 && !lying -> goodFile(real)
                tagBody == 0 -> join(info((real + 40).toLong(), (real + 41L) * frame), *Array(real) { sound() })
                lying -> brokenFile(tagBody, real, 1 + rnd.nextInt(60))
                else -> join(tag(tagBody), goodFile(real))
            }
            val sizes = IntArray(1 + rnd.nextInt(4)) { 1 + rnd.nextInt(if (rnd.nextBoolean()) 50 else 70000) }
            val buffers = IntArray(1 + rnd.nextInt(3)) { 1 + rnd.nextInt(if (rnd.nextInt(4) == 0) 20 else 40000) }
            val serve = Serve(data, sizes)
            val stream = RepairedStream(serve)
            open(stream, serve, "f$round", 0)
            assertArrayEquals("round $round: tag $tagBody, $real frames, lying $lying", expected(data), drain(stream, buffers, data.size))
        }
    }

    @Test
    fun aStreamThatIsShorterThanTheLookIsServedAsItIs() {
        for (size in listOf(1, 3, 4, 9, 10, 11, 20, 100, 1000)) {
            val data = ByteArray(size) { (it * 7 + 1).toByte() }
            val serve = Serve(data, intArrayOf(3))
            val stream = RepairedStream(serve)
            open(stream, serve, "a", 0)
            assertArrayEquals("size $size", data, drain(stream, intArrayOf(2)))
        }
    }

    @Test
    fun anEmptyStreamHasNothingToGive() {
        val serve = Serve(ByteArray(0))
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 0)
        assertEquals(-1, stream.read(ByteArray(10), 0, 10))
        assertEquals("", stream.note)
    }

    @Test
    fun aTagBiggerThanTheLimitIsNotLookedPastAndNothingIsLost() {
        val data = brokenFile(tagBody = 10000)
        val serve = Serve(data, intArrayOf(512))
        val stream = RepairedStream(serve, limit = 4096)
        open(stream, serve, "a", 0)
        // The look stopped at the limit: it read no more than that, and found nothing.
        assertTrue("the look read ${serve.delivered} bytes", serve.delivered <= 4096)
        assertEquals("MP3 header: nothing to fix", stream.note)
        // What was read ahead is not lost: the stream is the file, byte for byte.
        assertArrayEquals(data, drain(stream, intArrayOf(1000), data.size))
    }

    @Test
    fun theLookReadsNoFurtherThanTheWindowBehindTheTags() {
        val data = join(tag(5000), info(10, 4_000_000), *Array(300) { sound() })
        val serve = Serve(data, intArrayOf(100000))
        val stream = RepairedStream(serve)
        // The file claims to be longer than it is read: the look must still stop after the window of 64 KB behind the tag.
        open(stream, serve, "a", 0, remaining = data.size.toLong())
        assertTrue("read ${serve.delivered}", serve.delivered <= 5010 + 64 * 1024)
        assertTrue("read ${serve.delivered}", serve.delivered > 5010)
        assertArrayEquals(expected(data), drain(stream, intArrayOf(65536), data.size))
    }

    // ---- where a read begins ----

    @Test
    fun aReadThatDoesNotBeginAtTheFirstByteDoesNotLookAtTheFile() {
        val data = brokenFile()
        val serve = Serve(data)
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 7000)
        assertEquals("", stream.note)
        assertEquals(0L, serve.delivered)
        assertArrayEquals(data.copyOfRange(7000, data.size), drain(stream, intArrayOf(5000)))
    }

    @Test
    fun theCorrectionsOfAFileHoldForLaterReadsOfTheSameFile() {
        val data = brokenFile()
        val want = expected(data)
        val serve = Serve(data)
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 0)
        drain(stream, intArrayOf(8192))
        // Later reads begin at other places, also in the middle of the numbers that were corrected.
        val numbers = 10 + 5000 + frame + 44 + 36 + 8
        for (from in listOf(numbers - 3, numbers, numbers + 4, numbers + 8, numbers + 100, data.size - 10, data.size)) {
            // The address of the file comes as an equal object each time, not as the same one.
            open(stream, serve, String("a".toCharArray()), from.toLong())
            assertArrayEquals("from $from", want.copyOfRange(from, want.size), drain(stream, intArrayOf(77, 4096)))
        }
    }

    @Test
    fun anotherFileDoesNotInheritTheCorrections() {
        val broken = brokenFile()
        val other = join(tag(5000), ByteArray(3000) { 0x33 })
        val serve = Serve(broken)
        val stream = RepairedStream(serve)
        open(stream, serve, "broken", 0)
        drain(stream, intArrayOf(8192))
        // The same stream object is given another file, which is read from the middle: nothing of the first one holds for it.
        serve.data = other
        open(stream, serve, "other", 5200)
        assertEquals("", stream.note)
        assertArrayEquals(other.copyOfRange(5200, other.size), drain(stream, intArrayOf(500)))
        // ... and back to the first, read from the middle: its corrections are not known any more.
        serve.data = broken
        val numbers = 10 + 5000 + frame + 44 + 36 + 8
        open(stream, serve, "broken", (numbers - 2).toLong())
        assertArrayEquals(broken.copyOfRange(numbers - 2, broken.size), drain(stream, intArrayOf(500)))
    }

    @Test
    fun aSecondReadFromTheStartLooksAgain() {
        val first = brokenFile(realFrames = 80, missing = 25)
        val second = brokenFile(realFrames = 50, missing = 9)
        val serve = Serve(first)
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 0)
        assertArrayEquals(expected(first), drain(stream, intArrayOf(8192)))
        // The file was written in between: the new one is looked at, not the old numbers put into it.
        serve.data = second
        open(stream, serve, "a", 0)
        assertArrayEquals(expected(second), drain(stream, intArrayOf(8192)))
        // And a file that does not need it afterwards gets nothing.
        serve.data = goodFile()
        open(stream, serve, "a", 0)
        assertArrayEquals(serve.data, drain(stream, intArrayOf(8192)))
        assertEquals("MP3 header: nothing to fix", stream.note)
    }

    @Test
    fun aReadWithAnEndOfItsOwnDoesNotLookButKeepsWhatIsKnown() {
        val data = brokenFile()
        val serve = Serve(data)
        val stream = RepairedStream(serve)
        // Nothing is known yet: a read that ends before the file does is passed on as it is.
        open(stream, serve, "a", 0, whole = false, remaining = 4000)
        assertEquals("", stream.note)
        assertEquals(0L, serve.delivered)
        assertArrayEquals(data, drain(stream, intArrayOf(3000)))
        // After a look at the whole file its corrections hold also for such a read.
        open(stream, serve, "a", 0)
        drain(stream, intArrayOf(8192))
        open(stream, serve, "a", 0, whole = false, remaining = 4000)
        assertArrayEquals(expected(data), drain(stream, intArrayOf(3000)))
    }

    @Test
    fun aSourceThatDoesNotSayHowMuchIsLeftIsNotLookedAt() {
        val data = brokenFile()
        val serve = Serve(data)
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 0, remaining = -1L)
        assertEquals("", stream.note)
        assertEquals(0L, serve.delivered)
        assertFalse(stream.isBeyondEnd("a", Long.MAX_VALUE))
        assertArrayEquals(data, drain(stream, intArrayOf(6000)))
    }

    @Test
    fun aFileWithNothingLeftIsNotLookedAt() {
        val serve = Serve(ByteArray(0))
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 0, remaining = 0L)
        assertEquals("", stream.note)
        assertEquals(0, serve.calls)
        // The length is known all the same: nothing, so every place past the first is beyond the end.
        assertFalse(stream.isBeyondEnd("a", 0))
        assertTrue(stream.isBeyondEnd("a", 1))
    }

    // ---- places past the end ----

    @Test
    fun aPlaceBeyondTheEndIsKnownOnlyForTheFileThatWasSeen() {
        val data = goodFile()
        val serve = Serve(data)
        val stream = RepairedStream(serve)
        assertFalse("nothing seen yet", stream.isBeyondEnd("a", data.size + 1L))
        open(stream, serve, "a", 0)
        assertFalse(stream.isBeyondEnd("a", 0))
        assertFalse(stream.isBeyondEnd("a", data.size - 1L))
        // The place just behind the last byte is a place of the file (nothing to read there); only past it is beyond.
        assertFalse(stream.isBeyondEnd("a", data.size.toLong()))
        assertTrue(stream.isBeyondEnd("a", data.size + 1L))
        assertTrue(stream.isBeyondEnd("a", Long.MAX_VALUE))
        assertFalse("another file", stream.isBeyondEnd("b", data.size + 1L))
        // A read that begins at the last place (nothing left) tells the length as well.
        val late = RepairedStream(serve)
        open(late, serve, "z", data.size.toLong())
        assertFalse(late.isBeyondEnd("z", data.size.toLong()))
        assertTrue(late.isBeyondEnd("z", data.size + 1L))
    }

    @Test
    fun theLengthOfAFileIsTheLastOneThatWasSaid() {
        val data = goodFile(60)
        val serve = Serve(data)
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 5000)
        assertTrue(stream.isBeyondEnd("a", data.size + 1L))
        assertFalse(stream.isBeyondEnd("a", data.size.toLong()))
        // The file changed and is longer now: the length that was said last holds.
        serve.data = goodFile(90)
        open(stream, serve, "a", 5000)
        assertFalse(stream.isBeyondEnd("a", serve.data.size.toLong()))
        assertTrue(stream.isBeyondEnd("a", serve.data.size + 1L))
        // A read with an end of its own says nothing about the length of the file.
        open(stream, serve, "a", 100, whole = false, remaining = 50)
        assertTrue(stream.isBeyondEnd("a", serve.data.size + 1L))
        assertFalse(stream.isBeyondEnd("a", serve.data.size.toLong()))
    }

    @Test
    fun aReadBeyondTheEndHasNothingToGiveAndTheNextReadIsNormal() {
        val data = brokenFile()
        val serve = Serve(data)
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 0)
        drain(stream, intArrayOf(8192))
        // The source could give bytes if it were asked (it stands at the beginning of the file).
        serve.open(0)
        val before = serve.calls
        stream.beginAtEnd("a", data.size + 5000L)
        val buf = ByteArray(10) { 0x42 }
        assertEquals(-1, stream.read(buf, 0, 10))
        assertEquals(-1, stream.read(buf, 0, 10))
        assertEquals(-1, stream.read(buf, 0, 0))
        assertArrayEquals(ByteArray(10) { 0x42 }, buf)
        assertEquals("the source is not asked", before, serve.calls)
        // The file is still known: reads of it go on, with the corrections.
        val numbers = 10 + 5000 + frame + 44 + 36 + 8
        open(stream, serve, "a", (numbers - 1).toLong())
        assertArrayEquals(expected(data).copyOfRange(numbers - 1, data.size), drain(stream, intArrayOf(4000)))
    }

    @Test
    fun beginningAtTheEndOfAnotherFileForgetsTheFirst() {
        val data = brokenFile()
        val serve = Serve(data)
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 0)
        assertTrue(stream.isBeyondEnd("a", data.size + 1L))
        stream.beginAtEnd("b", 100)
        assertFalse(stream.isBeyondEnd("a", data.size + 1L))
        assertFalse(stream.isBeyondEnd("b", data.size + 1L))
        assertEquals("", stream.note)
        assertEquals(-1, stream.read(ByteArray(4), 0, 4))
    }

    @Test
    fun anotherFileForgetsTheLengthOfTheFirst() {
        val data = goodFile()
        val serve = Serve(data)
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 0)
        assertTrue(stream.isBeyondEnd("a", data.size + 1L))
        // The second file does not say how long it is: nothing is known about its end, least of all the length of the first.
        open(stream, serve, "b", 0, remaining = -1L)
        assertFalse(stream.isBeyondEnd("b", data.size + 1L))
        assertFalse(stream.isBeyondEnd("b", Long.MAX_VALUE))
    }

    @Test
    fun aNewReadDropsWhatWasReadAheadForTheOldOne() {
        val data = brokenFile()
        val serve = Serve(data)
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 0)
        // Only a little of what was read ahead has been handed out when the player starts another read, elsewhere.
        stream.read(ByteArray(100), 0, 100)
        open(stream, serve, "a", 20000)
        val buf = ByteArray(50)
        assertEquals(50, stream.read(buf, 0, 50))
        assertArrayEquals(expected(data).copyOfRange(20000, 20050), buf)
    }

    @Test
    fun aBugInTheLookDoesNotStopThePlayback() {
        val data = brokenFile(tagBody = 30000)
        for (thrown in listOf<Throwable>(IllegalStateException("a bug"), OutOfMemoryError("no memory"))) {
            val serve = Serve(data, intArrayOf(8000))
            var calls = 0
            val source = ByteSource { buffer, offset, length ->
                calls++
                if (calls == 3) throw thrown
                serve.read(buffer, offset, length)
            }
            val stream = RepairedStream(source)
            serve.open(0)
            // Neither a bug nor a lack of memory during the look comes out of begin: the file is read as it is.
            stream.begin("a", 0, data.size.toLong(), true)
            assertEquals("MP3 header: nothing to fix", stream.note)
            val collected = java.io.ByteArrayOutputStream()
            val buf = ByteArray(10000)
            while (true) {
                val n = stream.read(buf, 0, buf.size)
                if (n < 0) break
                collected.write(buf, 0, n)
            }
            assertArrayEquals("${thrown.javaClass.simpleName}", data, collected.toByteArray())
        }
    }

    // ---- failures of the source ----

    @Test
    fun aSourceThatFailsWhileLookingIsReadAgainByThePlayer() {
        val data = brokenFile(tagBody = 70000)
        for (failAt in 1..4) {
            val serve = Serve(data, intArrayOf(9000))
            val failing = Failing(serve, setOf(failAt))
            val stream = RepairedStream(failing)
            serve.open(0)
            // The failure does not come out of begin: the player will read on and meet it (or not) by itself.
            stream.begin("a", 0, data.size.toLong(), true)
            val collected = java.io.ByteArrayOutputStream()
            var failures = 0
            val buf = ByteArray(20000)
            while (true) {
                val n = try {
                    stream.read(buf, 0, buf.size)
                } catch (e: IOException) {
                    failures++
                    continue
                }
                if (n < 0) break
                collected.write(buf, 0, n)
            }
            val out = collected.toByteArray()
            // What the look got before the failure is not lost and not repeated: the bytes are the file (maybe without the
            // correction, as the look was cut short), and a failure that falls on a later read is the player's to handle.
            assertEquals("fail at $failAt: the bytes", data.size, out.size)
            assertTrue("fail at $failAt", failures <= 1)
            val patched = expected(data)
            assertTrue("fail at $failAt", out.contentEquals(data) || out.contentEquals(patched))
        }
    }

    @Test
    fun aSourceThatNeverWorksFailsTheReadsOfThePlayer() {
        val serve = Serve(brokenFile())
        val stream = RepairedStream(Failing(serve, emptySet(), always = true))
        stream.begin("a", 0, serve.data.size.toLong(), true)
        assertEquals("MP3 header: nothing to fix", stream.note)
        try {
            stream.read(ByteArray(10), 0, 10)
            fail("the failure of the source was swallowed")
        } catch (e: IOException) {
            assertTrue(e.message!!.startsWith("the source failed"))
        }
    }

    // ---- small things ----

    @Test
    fun aReadOfNoBytesGivesNoBytes() {
        val data = goodFile()
        val serve = Serve(data)
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 0)
        val buf = ByteArray(5) { 0x11 }
        assertEquals(0, stream.read(buf, 2, 0))
        assertArrayEquals(ByteArray(5) { 0x11 }, buf)
        assertArrayEquals(data, drain(stream, intArrayOf(1000)))
    }

    @Test
    fun theEndOfTheSourceIsPassedOnAgainAndAgain() {
        val data = goodFile(2)
        val serve = Serve(data)
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 0)
        drain(stream, intArrayOf(100000))
        assertEquals(-1, stream.read(ByteArray(10), 0, 10))
        assertEquals(-1, stream.read(ByteArray(10), 0, 10))
        // A read of nothing is no read: the source is not asked, and does not say "the end".
        assertEquals(0, stream.read(ByteArray(10), 0, 0))
    }

    @Test
    fun endingAReadLetsGoOfWhatWasReadAhead() {
        val data = brokenFile()
        val serve = Serve(data)
        val stream = RepairedStream(serve)
        open(stream, serve, "a", 0)
        stream.read(ByteArray(100), 0, 100)
        stream.end()
        // The next read is the source's own: the bytes that were kept ahead are gone, not handed out again.
        serve.open(20000)
        val buf = ByteArray(50)
        assertEquals(50, stream.read(buf, 0, 50))
        assertArrayEquals(expected(data).copyOfRange(20000, 20050), buf)
    }

    @Test
    fun theNoteTellsWhatWasFound() {
        assertEquals("MP3 header: nothing to fix", describePatches(emptyList()))
        val one = StreamPatch(26434, byteArrayOf(0, 0, 0x16, 0xE8.toByte(), 0, 0x55, 0xE9.toByte(), 0xC0.toByte()))
        assertEquals("MP3 header: fixed 1 (26434: 5864 frames, 5630400 bytes)", describePatches(listOf(one)))
        val two = StreamPatch(40, byteArrayOf(0, 0, 0, 1, 0, 0, 0, 2))
        assertEquals(
            "MP3 header: fixed 2 (26434: 5864 frames, 5630400 bytes; 40: 1 frames, 2 bytes)",
            describePatches(listOf(one, two))
        )
        // Numbers of 32 bits are not read as negative.
        val big = StreamPatch(8, byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x80.toByte(), 0, 0, 0))
        assertEquals("MP3 header: fixed 1 (8: 4294967295 frames, 2147483648 bytes)", describePatches(listOf(big)))
    }

    @Test
    fun theSizeOfTheStreamIsTheLastOneThatWasSaid() {
        val serve = Serve(ByteArray(0))
        val stream = RepairedStream(serve)
        assertEquals(-1L, stream.size)
        open(stream, serve, "a", 0, remaining = 1000L)
        assertEquals(1000L, stream.size)
        // A read from a later place of the same file says the same: its place plus what is left.
        open(stream, serve, "a", 400, remaining = 600L)
        assertEquals(1000L, stream.size)
        // A read that has an end of its own says nothing about the file.
        open(stream, serve, "a", 0, whole = false, remaining = 50L)
        assertEquals(1000L, stream.size)
        // Neither does a source that does not say how much is left.
        open(stream, serve, "a", 0, remaining = -1L)
        assertEquals(1000L, stream.size)
        // Another file does not start with the size of the first.
        open(stream, serve, "b", 0, remaining = -1L)
        assertEquals(-1L, stream.size)
        open(stream, serve, "b", 0, remaining = 77L)
        assertEquals(77L, stream.size)
        stream.beginAtEnd("c", 5)
        assertEquals(-1L, stream.size)
    }

    @Test
    fun theNoteOfAFileTellsItsSize() {
        assertEquals("MP3 header: nothing to fix; file size 5656790", noteOfFile("MP3 header: nothing to fix", 5656790L))
        assertEquals("MP3 header: nothing to fix; file size 0", noteOfFile("MP3 header: nothing to fix", 0L))
        // A size that is not known is left out.
        assertEquals("MP3 header: nothing to fix", noteOfFile("MP3 header: nothing to fix", -1L))
    }

    // ---- the reader that looks ahead ----

    @Test
    fun theLookReaderGivesWhatWasAskedForAndKeepsWhatItRead() {
        val data = ByteArray(5000) { (it % 251).toByte() }
        val serve = Serve(data, intArrayOf(300))
        val r = HeadReader(serve, 4096)
        assertArrayEquals(data.copyOfRange(0, 10), r.read(0, 10))
        assertArrayEquals(data.copyOfRange(1000, 1100), r.read(1000, 100))
        assertTrue(r.size >= 1100)
        // An earlier place is given from what was kept, without reading again.
        val calls = serve.calls
        assertArrayEquals(data.copyOfRange(500, 600), r.read(500, 100))
        assertEquals(calls, serve.calls)
        // The limit cuts a read short, and nothing beyond it is read.
        assertArrayEquals(data.copyOfRange(4000, 4096), r.read(4000, 1000))
        assertTrue(r.size <= 4096)
        assertEquals(0, r.read(4096, 10).size)
        assertEquals(0, r.read(9999, 10).size)
        assertEquals(0, r.read(-1, 10).size)
        assertEquals(0, r.read(0, 0).size)
        assertEquals(0, r.read(0, -5).size)
        assertArrayEquals(data.copyOf(r.size), r.bytes.copyOf(r.size))
    }

    @Test
    fun theLookReaderGivesLessAtTheEndOfTheStream() {
        val data = ByteArray(250) { it.toByte() }
        val r = HeadReader(Serve(data, intArrayOf(64)), 4096)
        assertArrayEquals(data.copyOfRange(200, 250), r.read(200, 100))
        assertEquals(0, r.read(250, 10).size)
        assertEquals(0, r.read(1000, 10).size)
        assertEquals(250, r.size)
        // Once the stream has ended nothing more is made ready for it (the array of the first look is as it was).
        assertEquals(300, r.bytes.size)
    }

    @Test
    fun theLookReaderStopsForGoodAtAFailureOrAnEmptyRead() {
        val data = ByteArray(5000) { it.toByte() }
        val failing = Failing(Serve(data, intArrayOf(100)), setOf(3))
        val r = HeadReader(failing, 4096)
        // Two reads of 100 bytes, then the failure: what was read is given, and the reader does not try again.
        assertArrayEquals(data.copyOfRange(0, 200), r.read(0, 500))
        assertEquals(3, failing.calls)
        assertEquals(0, r.read(300, 10).size)
        assertEquals(3, failing.calls)
        // A source that answers with zero bytes does not keep the reader in a loop.
        val empty = HeadReader({ _, _, _ -> 0 }, 4096)
        assertEquals(0, empty.read(0, 10).size)
        assertEquals(0, empty.size)
    }
}
