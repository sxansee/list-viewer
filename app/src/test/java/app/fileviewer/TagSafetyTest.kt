package app.fileviewer

import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/*
 * What the engine does with files that it must not trust: files of another kind, files that are cut or damaged, files that claim to be
 * enormous. The rules are the same everywhere: the engine either does its work or says why it cannot (a TagException), it never fails
 * in any other way, it never reads or builds more than it should, it never changes the file it reads, and a file that it writes has
 * the same sound as the one it was given.
 */
class TagSafetyTest {
    private val samples = Samples.all()

    private val fuzzEdit = edit(
        TagField.TITLE to "Fuzz", TagField.ARTIST to "Артист", TagField.TRACK to "2", TagField.COMMENT to "comment",
        cover = CoverChange.Replace(coverOf(fakePng(16, 16, 50)))
    )

    private fun formatOf(name: String): AudioFormat = when (name.substringAfterLast('.')) {
        "mp3" -> AudioFormat.MP3
        "m4a" -> AudioFormat.M4A
        "flac" -> AudioFormat.FLAC
        "opus" -> AudioFormat.OPUS
        "ogg" -> AudioFormat.OGG
        else -> AudioFormat.WAV
    }

    /* ---------- What kind of file it is ---------- */

    @Test
    fun theKindOfAFileIsFoundFromItsContentWhateverItIsCalled() {
        inTempDir { dir ->
            for ((name, bytes) in samples) {
                for (other in listOf("data.bin", "noext", "song.txt")) {
                    assertEquals("$name as $other", formatOf(name), detectFormat(dir.put(other, bytes)))
                }
            }
            // A FLAC file that is called an MP3, and the other way round.
            assertEquals(AudioFormat.FLAC, detectFormat(dir.put("x.mp3", samples.first { it.first == "usual.flac" }.second)))
            assertEquals(AudioFormat.MP3, detectFormat(dir.put("x.flac", samples.first { it.first == "v24.mp3" }.second)))
        }
    }

    @Test
    fun aFileThatIsNotAudioIsRefusedWhateverItIsCalled() {
        inTempDir { dir ->
            val things = listOf(
                "empty.bin" to ByteArray(0),
                "notes.txt" to "Just some text, nothing to listen to.".toByteArray(),
                "cover.png" to fakePng(),
                "photo.jpg" to fakeJpeg(),
                "zero.dat" to ByteArray(5000)
            )
            for ((name, bytes) in things) {
                val f = dir.put(name, bytes)
                assertEquals(name, AudioFormat.UNKNOWN, detectFormat(f))
                assertEquals(name, TagProblem.NOT_AUDIO, problemOf { readTags(f) })
                assertEquals(name, TagProblem.NOT_AUDIO, problemOf { audioDigest(f) })
                assertEquals(name, TagProblem.NOT_AUDIO, problemOf { edited(f, edit(TagField.TITLE to "x")) })
                assertFalse(name, File(dir, "edited-$name").exists())
            }
        }
    }

    /* ---------- The source stays ---------- */

    @Test
    fun theFileThatIsReadIsNeverChanged() {
        inTempDir { dir ->
            for ((name, bytes) in samples) {
                val f = dir.put(name, bytes)
                edited(f, fuzzEdit)
                assertArrayEquals(name, bytes, f.readBytes())
                readTags(f)
                audioDigest(f)
                assertArrayEquals(name, bytes, f.readBytes())
            }
        }
    }

    @Test
    fun theTargetMustNotBeTheSourceAndTheSourceSurvivesTheMistake() {
        inTempDir { dir ->
            for ((name, bytes) in samples) {
                val f = dir.put(name, bytes)
                var refused = false
                try {
                    writeTags(f, f, fuzzEdit)
                } catch (e: IllegalArgumentException) {
                    refused = true
                }
                assertTrue("$name: writing over the source is refused", refused)
                assertArrayEquals("$name: the source is as it was", bytes, f.readBytes())
            }
        }
    }

    /* ---------- Sizes that cannot be believed ---------- */

    /** A file of [length] bytes that takes almost no room: [fill] writes the few places that are not zero. */
    private fun sparse(dir: File, name: String, length: Long, fill: (RandomAccessFile) -> Unit): File {
        val f = File(dir, name)
        RandomAccessFile(f, "rw").use {
            it.setLength(length)
            fill(it)
        }
        return f
    }

    private fun RandomAccessFile.putAt(at: Long, bytes: ByteArray) {
        seek(at)
        write(bytes)
    }

    @Test
    fun anId3TagThatIsTooBigOrLongerThanTheFileIsRefused() {
        inTempDir { dir ->
            val header = Bld().ascii("ID3").u8(3).u8(0).u8(0).syncsafe(55_000_000).done()
            val huge = sparse(dir, "huge.mp3", 56_000_000L) { it.putAt(0L, header) }
            assertEquals(TagProblem.TOO_BIG, problemOf { readTags(huge) })
            assertEquals(TagProblem.TOO_BIG, problemOf { edited(huge, edit(TagField.TITLE to "x")) })
            assertFalse(File(dir, "edited-huge.mp3").exists())
            val lies = dir.put("lies.mp3", cat(Bld().ascii("ID3").u8(3).u8(0).u8(0).syncsafe(200_000_000).done(), noise(1, 1000)))
            assertEquals(TagProblem.DAMAGED, problemOf { readTags(lies) })
            assertEquals(TagProblem.DAMAGED, problemOf { edited(lies, edit(TagField.TITLE to "x")) })
        }
    }

    @Test
    fun flacMetadataThatIsTooBigIsRefusedBeforeItIsRead() {
        inTempDir { dir ->
            // The stream info, then blocks of padding of 16 MB each: the third one takes the metadata over the limit.
            val block = 0xFFFFFF
            val third = 4L + 4L + 34L + 2L * (4L + block)
            val f = sparse(dir, "huge.flac", third + 4L + 100L) {
                it.putAt(0L, Bld().ascii("fLaC").u8(FlacFx.STREAMINFO).be24(34).bytes(FlacFx.streamInfo()).done())
                it.putAt(4L + 4L + 34L, Bld().u8(FlacFx.PADDING).be24(block).done())
                it.putAt(4L + 4L + 34L + 4L + block, Bld().u8(FlacFx.PADDING).be24(block).done())
                it.putAt(third, Bld().u8(FlacFx.PADDING).be24(block).done())
            }
            assertEquals(TagProblem.TOO_BIG, problemOf { readTags(f) })
            assertEquals(TagProblem.TOO_BIG, problemOf { edited(f, edit(TagField.TITLE to "x")) })
            assertFalse(File(dir, "edited-huge.flac").exists())
        }
    }

    @Test
    fun anMp4HeaderThatIsTooBigIsRefused() {
        inTempDir { dir ->
            val ftyp = Mp4Fx.box("ftyp", Bld().ascii("M4A ").be32(0L).ascii("M4A ").done())
            val length = 52_000_000L
            val f = sparse(dir, "huge.m4a", length) {
                it.putAt(0L, ftyp)
                it.putAt(ftyp.size.toLong(), Bld().be32(length - ftyp.size).ascii("moov").done())
            }
            assertEquals(TagProblem.TOO_BIG, problemOf { readTags(f) })
            assertEquals(TagProblem.TOO_BIG, problemOf { edited(f, edit(TagField.TITLE to "x")) })
            assertFalse(File(dir, "edited-huge.m4a").exists())
        }
    }

    @Test
    fun aWavListThatIsTooBigIsRefused() {
        inTempDir { dir ->
            val format = WavFx.format()
            val sound = WavFx.chunk("data", noise(1, 100))
            val listAt = 12L + format.size
            val listSize = 50_400_000L
            val total = listAt + 8L + listSize + sound.size
            val f = sparse(dir, "huge.wav", total) {
                it.putAt(0L, Bld().ascii("RIFF").le32(total - 8L).ascii("WAVE").bytes(format).done())
                it.putAt(listAt, Bld().ascii("LIST").le32(listSize).ascii("INFO").done())
                it.putAt(listAt + 8L + listSize, sound)
            }
            assertEquals(TagProblem.TOO_BIG, problemOf { readTags(f) })
            assertEquals(TagProblem.TOO_BIG, problemOf { edited(f, edit(TagField.TITLE to "x")) })
            assertFalse(File(dir, "edited-huge.wav").exists())
        }
    }

    /* ---------- Cut and damaged files ---------- */

    /** Runs [body] in a thread and fails the test when it does not end in [millis]; [where] says what it was doing. */
    private fun withTimeout(millis: Long, where: () -> String, body: () -> Unit) {
        var failure: Throwable? = null
        val t = Thread {
            try {
                body()
            } catch (e: Throwable) {
                failure = e
            }
        }
        t.isDaemon = true
        t.start()
        t.join(millis)
        if (t.isAlive) fail("no end after $millis ms, at " + where())
        failure?.let { throw it }
    }

    /**
     * What happens when [bytes] is read and written: the problems found, as text. Only a TagException is an acceptable way to fail, and a
     * file that is written must have the sound of the file that was given.
     */
    private fun trouble(dir: File, name: String, bytes: ByteArray): List<String> {
        val source = dir.put(name, bytes)
        val target = File(dir, "out-$name")
        val found = ArrayList<String>()
        fun attempt(what: String, body: () -> Unit) {
            try {
                body()
            } catch (e: TagException) {
                // This is what a file that cannot be used should cause.
            } catch (e: Throwable) {
                found.add("$what: " + e.javaClass.simpleName + " " + (e.message ?: ""))
            }
        }
        attempt("read") { readTags(source) }
        attempt("write") { writeTags(source, target, fuzzEdit) }
        if (target.exists()) {
            val before = try {
                audioDigest(source)
            } catch (e: TagException) {
                null
            }
            if (before != null) {
                val after = try {
                    audioDigest(target)
                } catch (e: TagException) {
                    "the new file cannot be read: " + e.problem
                }
                if (before != after) found.add("the sound of the new file is not the sound of the old one ($after)")
            }
            attempt("read of the new file") { readTags(target) }
            target.delete()
        }
        return found
    }

    @Test
    fun aFileThatIsCutAnywhereIsReadOrRefusedAndNeverBreaksTheEngine() {
        var at = ""
        withTimeout(180_000L, { at }) {
            inTempDir { dir ->
                val problems = ArrayList<String>()
                for ((name, bytes) in samples) {
                    val cuts = LinkedHashSet<Int>()
                    for (n in 0 until minOf(200, bytes.size)) cuts.add(n)
                    var n = 200
                    while (n < minOf(800, bytes.size)) { cuts.add(n); n += 13 }
                    for (k in 1..20) cuts.add(bytes.size * k / 21)
                    for (cut in cuts) {
                        at = "$name cut at $cut"
                        for (p in trouble(dir, name, bytes.copyOf(cut))) problems.add("$at: $p")
                    }
                }
                assertTrue(problems.take(30).joinToString("\n"), problems.isEmpty())
            }
        }
    }

    @Test
    fun aFileWithADamagedByteIsReadOrRefusedAndNeverBreaksTheEngine() {
        var at = ""
        withTimeout(240_000L, { at }) {
            inTempDir { dir ->
                val problems = ArrayList<String>()
                for ((name, bytes) in samples) {
                    val places = LinkedHashSet<Int>()
                    for (i in 0 until minOf(300, bytes.size)) places.add(i)
                    var i = 300
                    while (i < minOf(700, bytes.size)) { places.add(i); i += 3 }
                    i = maxOf(0, bytes.size - 140)
                    while (i < bytes.size) { places.add(i); i += 5 }
                    for (place in places) {
                        for (value in intArrayOf(0x00, 0xFF)) {
                            if ((bytes[place].toInt() and 0xFF) == value) continue
                            at = "$name byte $place = $value"
                            val damaged = bytes.copyOf()
                            damaged[place] = value.toByte()
                            for (p in trouble(dir, name, damaged)) problems.add("$at: $p")
                        }
                    }
                }
                assertTrue(problems.take(30).joinToString("\n"), problems.isEmpty())
            }
        }
    }
}
