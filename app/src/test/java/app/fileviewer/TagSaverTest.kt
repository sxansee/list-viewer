package app.fileviewer

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The ways a save can go wrong are tried with documents that fail on purpose. */
class TagSaverTest {
    /** Stands for a process that is killed: it is an Error, so nothing in the code under test catches it. */
    private class Crash : Error("the process died")

    /**
     * A document in memory that fails on purpose. [faults] says what the 1st, the 2nd... time it is opened for writing does:
     * "failAfter:N" writes N bytes and then fails; "dropTail:N" loses the last N bytes without a word; "flip:N" changes the
     * byte N; "cutThenSecurity" cuts the document and then refuses; "denied" refuses without touching it; "crashAfter:N" dies
     * after N bytes; "crashOnClose" dies when the data is complete. An empty text is a write that works.
     */
    private class MemDoc(
        var bytes: ByteArray,
        private val faults: List<String> = emptyList(),
        private val writable: Boolean = true,
        private val unreadable: Boolean = false
    ) : TagDocument {
        var opens = 0
        var reads = 0
        var deleted = false

        override fun openRead(): InputStream {
            reads++
            if (unreadable) throw IOException("cannot read")
            return ByteArrayInputStream(bytes)
        }

        override fun canWrite(): Boolean = writable

        override fun delete(): Boolean {
            deleted = true
            bytes = ByteArray(0)
            return true
        }

        override fun openWrite(): OutputStream {
            val fault = faults.getOrNull(opens) ?: ""
            opens++
            val kind = fault.substringBefore(':')
            val n = fault.substringAfter(':', "0").toInt()
            if (kind == "denied") throw SecurityException("no write access")
            bytes = ByteArray(0)
            if (kind == "cutThenSecurity") throw SecurityException("no write access")
            return object : OutputStream() {
                var written = 0

                override fun write(b: Int) {
                    write(byteArrayOf(b.toByte()), 0, 1)
                }

                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (kind == "failAfter" || kind == "crashAfter") {
                        val room = n - written
                        if (len > room) {
                            if (room > 0) {
                                bytes += b.copyOfRange(off, off + room)
                                written += room
                            }
                            if (kind == "crashAfter") throw Crash() else throw IOException("the write failed")
                        }
                    }
                    val chunk = b.copyOfRange(off, off + len)
                    if (kind == "flip") {
                        val at = n - written
                        if (at in 0 until chunk.size) chunk[at] = (chunk[at].toInt() xor 0x55).toByte()
                    }
                    bytes += chunk
                    written += len
                }

                override fun close() {
                    if (kind == "dropTail" && n > 0) bytes = bytes.copyOfRange(0, maxOf(0, bytes.size - n))
                    if (kind == "crashOnClose") throw Crash()
                }
            }
        }
    }

    private fun sample(name: String): ByteArray = Samples.all().first { it.first == name }.second

    private var clock = 1_000_000L

    private fun saver(
        folder: File,
        free: () -> Long = { Long.MAX_VALUE / 4 },
        probe: (File) -> Long? = { null },
        maxEntries: Int = 8,
        maxBytes: Long = 400L * 1024 * 1024,
        maxFile: Long = 2L * 1024 * 1024 * 1024,
        engine: (File, File, TagEdit, String) -> Unit = { source, target, edit, name -> writeTags(source, target, edit, name) }
    ) = TagSaver(folder, freeSpace = free, probe = probe, now = { clock++ }, maxEntries = maxEntries, maxBytes = maxBytes, maxFile = maxFile, engine = engine)

    private fun left(folder: File): Set<String> = folder.list()?.toSet() ?: emptySet()

    /* ---------- A save that goes right ---------- */

    @Test
    fun everyKindOfFileIsSavedWithItsSoundKeptAndCanBeUndone() {
        inTempDir { dir ->
            for ((name, bytes) in Samples.all()) {
                val f = dir.put(name, bytes)
                val sound = audioDigest(f)
                val undo = File(dir, "undo-$name")
                val s = saver(undo)
                val r = s.saveInPlace(FileDocument(f), "uri:$name", name, edit(TagField.TITLE to "Новое название"), f.length())
                assertTrue("$name: $r", r is SaveResult.Saved)
                r as SaveResult.Saved
                assertEquals(name, "Новое название", readTags(f).text(TagField.TITLE))
                assertEquals(name, sound, audioDigest(f))
                assertEquals(name, bytes.size.toLong(), r.sizeBefore)
                assertEquals(name, f.length(), r.sizeAfter)
                val e = r.entry!!
                assertEquals(name, SaveState.DONE, e.state)
                assertEquals(name, "uri:$name", e.uri)
                assertArrayEquals(name, bytes, File(undo, e.id + ".orig").readBytes())
                assertEquals(name, setOf(e.id + ".orig", e.id + ".note"), left(undo))
                assertEquals(name, e.id, s.entryFor("uri:$name")!!.id)

                assertTrue(name, s.restore(e, FileDocument(f)) is RestoreResult.Restored)
                assertArrayEquals(name, bytes, f.readBytes())
                assertTrue(name, left(undo).isEmpty())
            }
        }
    }

    @Test
    fun aCoverIsPutInAndTakenOutThroughTheSameWay() {
        inTempDir { dir ->
            val jpeg = fakeJpeg(40, 40, 200, seed = 3)
            for (name in listOf("v23.mp3", "first.m4a", "usual.flac", "a.opus")) {
                val f = dir.put(name, sample(name))
                val s = saver(File(dir, "undo-$name"))
                var r = s.saveInPlace(FileDocument(f), "u", name, edit(cover = CoverChange.Replace(coverOf(jpeg))))
                assertTrue("$name: $r", r is SaveResult.Saved)
                assertArrayEquals(name, jpeg, readTags(f).cover!!.data)
                r = s.saveInPlace(FileDocument(f), "u", name, edit(cover = CoverChange.Remove))
                assertTrue("$name: $r", r is SaveResult.Saved)
                assertNull(name, readTags(f).cover)
            }
        }
    }

    @Test
    fun anEditThatChangesNothingIsNotSaved() {
        inTempDir { dir ->
            val f = dir.put("a.flac", sample("usual.flac"))
            val doc = MemDoc(f.readBytes())
            val s = saver(File(dir, "undo"))
            assertTrue(s.saveInPlace(doc, "u", "a.flac", TagEdit(emptyMap())) is SaveResult.Unchanged)
            assertEquals(0, doc.opens)
            assertTrue(left(File(dir, "undo")).isEmpty())
        }
    }

    @Test
    fun aSecondSaveOfTheSameFileKeepsTheFirstUndoToo() {
        inTempDir { dir ->
            val f = dir.put("a.flac", sample("usual.flac"))
            val original = f.readBytes()
            val s = saver(File(dir, "undo"))
            val first = s.saveInPlace(FileDocument(f), "u", "a.flac", edit(TagField.TITLE to "One")) as SaveResult.Saved
            val afterFirst = f.readBytes()
            val second = s.saveInPlace(FileDocument(f), "u", "a.flac", edit(TagField.TITLE to "Two")) as SaveResult.Saved
            assertEquals(2, s.entries().size)
            assertEquals(second.entry!!.id, s.entryFor("u")!!.id)
            assertEquals("Two", readTags(f).text(TagField.TITLE))
            // The newest undo gives back the file as it was before that save; the older one then finds the file changed since.
            assertTrue(s.restore(second.entry!!, FileDocument(f)) is RestoreResult.Restored)
            assertArrayEquals(afterFirst, f.readBytes())
            assertTrue(s.restore(first.entry!!, FileDocument(f)) is RestoreResult.Restored)
            assertArrayEquals(original, f.readBytes())
        }
    }

    /* ---------- A file the engine does not take ---------- */

    @Test
    fun aFileThatIsNotAudioIsRefusedAndNothingIsLeftBehind() {
        inTempDir { dir ->
            val original = "just some text, not a recording".toByteArray()
            val doc = MemDoc(original.copyOf())
            val undo = File(dir, "undo")
            val r = saver(undo).saveInPlace(doc, "u", "a.mp3.txt", edit(TagField.TITLE to "x"))
            r as SaveResult.Failed
            assertEquals(SaveFailure.NOT_AUDIO, r.failure)
            assertTrue(r.restored)
            assertEquals(0, doc.opens)
            assertArrayEquals(original, doc.bytes)
            assertTrue(left(undo).isEmpty())
        }
    }

    @Test
    fun aDamagedFileIsRefusedAndNothingIsLeftBehind() {
        inTempDir { dir ->
            val whole = sample("first.m4a")
            val moov = Mp4Rd.find(whole, "moov")!!
            val doc = MemDoc(whole.copyOfRange(0, moov.start + 200))
            val undo = File(dir, "undo")
            val r = saver(undo).saveInPlace(doc, "u", "a.m4a", edit(TagField.TITLE to "x"))
            r as SaveResult.Failed
            assertEquals(SaveFailure.DAMAGED, r.failure)
            assertEquals(0, doc.opens)
            assertTrue(left(undo).isEmpty())
        }
    }

    @Test
    fun aTagThatIsTooBigIsRefused() {
        inTempDir { dir ->
            val doc = MemDoc(sample("usual.flac"))
            val huge = "x".repeat(20 * 1024 * 1024)
            val r = saver(File(dir, "undo")).saveInPlace(doc, "u", "a.flac", edit(TagField.LYRICS to huge))
            // Either the engine refuses it as too big or the new file does not pass the checks: in neither case is the document touched.
            r as SaveResult.Failed
            assertTrue(r.failure == SaveFailure.TAG_TOO_BIG || r.failure == SaveFailure.VERIFY)
            assertEquals(0, doc.opens)
            assertArrayEquals(sample("usual.flac"), doc.bytes)
        }
    }

    /* ---------- An engine that goes wrong ---------- */

    private fun withEngine(engine: (File, File, TagEdit, String) -> Unit): Pair<MemDoc, SaveResult> {
        var result: SaveResult? = null
        val doc = MemDoc(sample("usual.flac"))
        inTempDir { dir ->
            val undo = File(dir, "undo")
            result = saver(undo, engine = engine).saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "Right"))
            assertTrue(left(undo).isEmpty())
        }
        return Pair(doc, result!!)
    }

    @Test
    fun aNewFileWhoseSoundIsNotTheSameIsNeverWritten() {
        val (doc, r) = withEngine { source, target, e, name ->
            writeTags(source, target, e, name)
            val b = target.readBytes()
            b[b.size - 1] = (b[b.size - 1].toInt() xor 1).toByte()
            target.writeBytes(b)
        }
        r as SaveResult.Failed
        assertEquals(SaveFailure.VERIFY, r.failure)
        assertTrue(r.detail, r.detail.contains("sound"))
        assertEquals(0, doc.opens)
        assertArrayEquals(sample("usual.flac"), doc.bytes)
    }

    @Test
    fun aNewFileThatSaysSomethingElseThanWasAskedIsNeverWritten() {
        val (doc, r) = withEngine { source, target, _, name -> writeTags(source, target, edit(TagField.TITLE to "Wrong"), name) }
        r as SaveResult.Failed
        assertEquals(SaveFailure.VERIFY, r.failure)
        assertTrue(r.detail, r.detail.contains("TITLE"))
        assertEquals(0, doc.opens)
    }

    @Test
    fun aNewFileThatDoesNotChangeTheCoverAsAskedIsNeverWritten() {
        var result: SaveResult? = null
        val doc = MemDoc(sample("first.m4a"))
        inTempDir { dir ->
            // The engine ignores the cover that it was given.
            result = saver(File(dir, "undo"), engine = { s, t, _, n -> writeTags(s, t, edit(TagField.TITLE to "x"), n) })
                .saveInPlace(doc, "u", "a.m4a", edit(TagField.TITLE to "x", cover = CoverChange.Remove))
        }
        val r = result as SaveResult.Failed
        assertEquals(SaveFailure.VERIFY, r.failure)
        assertTrue(r.detail, r.detail.contains("cover"))
        assertEquals(0, doc.opens)
    }

    @Test
    fun aNewFileThatCannotBeReadIsNeverWritten() {
        val (doc, r) = withEngine { _, target, _, _ -> target.writeText("this is not a recording") }
        r as SaveResult.Failed
        assertEquals(SaveFailure.VERIFY, r.failure)
        assertEquals(0, doc.opens)
        assertArrayEquals(sample("usual.flac"), doc.bytes)
    }

    @Test
    fun anEngineThatFailsEitherWayIsReportedAndLeavesTheDocumentAlone() {
        val cases = listOf(
            Pair({ throw IllegalStateException("a bug") }, SaveFailure.INTERNAL),
            Pair({ throw IOException("No space left on device") }, SaveFailure.NO_SPACE),
            Pair({ throw IOException("the disk is on fire") }, SaveFailure.INTERNAL),
            Pair({ throw TagException(TagProblem.TOO_BIG, "big") }, SaveFailure.TAG_TOO_BIG),
            Pair({ throw TagException(TagProblem.UNSUPPORTED, "odd") }, SaveFailure.UNSUPPORTED),
            Pair({ throw TagException(TagProblem.DAMAGED, "broken") }, SaveFailure.DAMAGED)
        )
        for ((fail, expected) in cases) {
            val (doc, r) = withEngine { _, _, _, _ -> fail() }
            r as SaveResult.Failed
            assertEquals(expected, r.failure)
            assertEquals(0, doc.opens)
            assertArrayEquals(sample("usual.flac"), doc.bytes)
        }
    }

    /* ---------- A document that cannot be read or written ---------- */

    @Test
    fun aDocumentThatCannotBeReadIsReportedAndLeavesNothingBehind() {
        inTempDir { dir ->
            val undo = File(dir, "undo")
            val r = saver(undo).saveInPlace(MemDoc(sample("usual.flac"), unreadable = true), "u", "a.flac", edit(TagField.TITLE to "x"))
            r as SaveResult.Failed
            assertEquals(SaveFailure.UNREADABLE, r.failure)
            assertTrue(left(undo).isEmpty())
        }
    }

    @Test
    fun aDocumentThatCannotBeWrittenIsNotEvenOpenedForWriting() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val doc = MemDoc(original.copyOf(), writable = false)
            val undo = File(dir, "undo")
            val r = saver(undo).saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x"))
            r as SaveResult.Failed
            assertEquals(SaveFailure.NOT_WRITABLE, r.failure)
            assertTrue(r.restored)
            assertEquals(0, doc.opens)
            assertArrayEquals(original, doc.bytes)
            assertTrue(left(undo).isEmpty())
            assertTrue(saver(undo).entries().isEmpty())
        }
    }

    @Test
    fun aProviderThatRefusesWithoutTouchingTheFileIsNotAskedAgain() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val doc = MemDoc(original.copyOf(), faults = listOf("denied"))
            val r = saver(File(dir, "undo")).saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x"))
            r as SaveResult.Failed
            assertEquals(SaveFailure.NOT_WRITABLE, r.failure)
            assertTrue(r.restored)
            // The file was found to be the original, so there was nothing to write back.
            assertEquals(1, doc.opens)
            assertArrayEquals(original, doc.bytes)
        }
    }

    @Test
    fun aProviderThatCutsTheFileAndThenRefusesGetsTheOriginalBack() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val doc = MemDoc(original.copyOf(), faults = listOf("cutThenSecurity"))
            val undo = File(dir, "undo")
            val r = saver(undo).saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x"))
            r as SaveResult.Failed
            assertEquals(SaveFailure.NOT_WRITABLE, r.failure)
            assertTrue(r.restored)
            assertEquals(2, doc.opens)
            assertArrayEquals(original, doc.bytes)
            assertTrue(left(undo).isEmpty())
        }
    }

    @Test
    fun aWriteThatFailsHalfwayIsPutBack() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val doc = MemDoc(original.copyOf(), faults = listOf("failAfter:100"))
            val undo = File(dir, "undo")
            val r = saver(undo).saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x"))
            r as SaveResult.Failed
            assertEquals(SaveFailure.WRITE, r.failure)
            assertTrue(r.restored)
            assertNull(r.rescue)
            assertArrayEquals(original, doc.bytes)
            assertTrue(left(undo).isEmpty())
        }
    }

    @Test
    fun aWriteThatLosesDataWithoutAnErrorIsFoundByReadingBack() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            for (fault in listOf("dropTail:10", "flip:50", "flip:0")) {
                val doc = MemDoc(original.copyOf(), faults = listOf(fault))
                val undo = File(dir, "undo-" + fault.replace(':', '-'))
                val r = saver(undo).saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x"))
                r as SaveResult.Failed
                assertEquals(fault, SaveFailure.READBACK, r.failure)
                assertTrue(fault, r.restored)
                assertArrayEquals(fault, original, doc.bytes)
                assertTrue(fault, left(undo).isEmpty())
            }
        }
    }

    @Test
    fun whenEvenTheOriginalCannotBePutBackTheCopyIsKeptAsARescue() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val doc = MemDoc(original.copyOf(), faults = listOf("failAfter:100", "failAfter:50", "failAfter:50"))
            val undo = File(dir, "undo")
            val s = saver(undo)
            val r = s.saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x"))
            r as SaveResult.Failed
            assertFalse(r.restored)
            val rescue = r.rescue!!
            assertEquals(SaveState.RESCUE, rescue.state)
            assertTrue(s.hasCopy(rescue))
            assertEquals(rescue.id, saver(undo).entries().single().id)
            assertEquals(SaveState.RESCUE, saver(undo).entries().single().state)
            assertFalse(doc.bytes.contentEquals(original))

            // Later, with a document that works, the person puts the original back.
            val good = MemDoc(doc.bytes)
            assertEquals(Inspection.TORN, s.inspect(rescue, good))
            assertTrue(s.restore(rescue, good) is RestoreResult.Restored)
            assertArrayEquals(original, good.bytes)
            assertTrue(left(undo).isEmpty())
        }
    }

    @Test
    fun aProcessThatDiesInTheMiddleOfTheWriteLeavesANoteThatPutsTheFileRight() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val doc = MemDoc(original.copyOf(), faults = listOf("crashAfter:100"))
            val undo = File(dir, "undo")
            try {
                saver(undo).saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x"))
                fail("the crash should have got through")
            } catch (c: Crash) {
                // The process is gone; what is on the disk is all there is.
            }
            assertFalse(doc.bytes.contentEquals(original))
            // The app starts again.
            val after = saver(undo)
            val note = after.entries().single()
            assertEquals(SaveState.PENDING, note.state)
            assertEquals(Inspection.TORN, after.inspect(note, doc))
            assertTrue(after.restore(note, doc) is RestoreResult.Restored)
            assertArrayEquals(original, doc.bytes)
            assertTrue(left(undo).isEmpty())
        }
    }

    @Test
    fun aProcessThatDiesJustAfterTheLastByteLeavesAFileThatIsFoundCompleteAndCanStillBeUndone() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val doc = MemDoc(original.copyOf(), faults = listOf("crashOnClose"))
            val undo = File(dir, "undo")
            try {
                saver(undo).saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "Written"))
                fail("the crash should have got through")
            } catch (c: Crash) {
                // Gone.
            }
            val after = saver(undo)
            val note = after.entries().single()
            assertEquals(Inspection.COMPLETE, after.inspect(note, doc))
            val done = after.markDone(note)
            assertEquals(SaveState.DONE, done.state)
            assertEquals(SaveState.DONE, saver(undo).entries().single().state)
            // The file is the new one.
            val f = dir.put("check.flac", doc.bytes)
            assertEquals("Written", readTags(f).text(TagField.TITLE))
            assertTrue(after.restore(done, doc) is RestoreResult.Restored)
            assertArrayEquals(original, doc.bytes)
        }
    }

    @Test
    fun aSaveThatNeverReachedTheDocumentIsFoundUntouched() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val doc = MemDoc(original.copyOf())
            val undo = File(dir, "undo")
            val s = saver(undo)
            val saved = s.saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x")) as SaveResult.Saved
            // Put the original back by hand, as if the write had not happened; the note says "after", the document says "before".
            doc.bytes = original.copyOf()
            assertEquals(Inspection.UNTOUCHED, s.inspect(saved.entry!!, doc))
            assertTrue(s.restore(saved.entry!!, doc) is RestoreResult.Restored)
            assertEquals(1, doc.opens)
        }
    }

    @Test
    fun aDocumentOfTheSameSizeAsOneOfTheFilesButWithOtherContentIsFoundTorn() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val doc = MemDoc(original.copyOf())
            val s = saver(File(dir, "undo"))
            val e = (s.saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x")) as SaveResult.Saved).entry!!
            assertEquals(Inspection.COMPLETE, s.inspect(e, doc))
            // A write cut in the middle can leave a file as long as the original, or as the new one, with parts of both inside.
            val likeOriginal = original.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
            val likeNew = doc.bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
            assertEquals(Inspection.TORN, s.inspect(e, MemDoc(likeOriginal)))
            assertEquals(Inspection.TORN, s.inspect(e, MemDoc(likeNew)))
            assertTrue(s.restore(e, MemDoc(likeOriginal)) is RestoreResult.Changed)
            assertTrue(s.restore(e, MemDoc(likeNew)) is RestoreResult.Changed)
        }
    }

    @Test
    fun aDocumentThatCannotBeReadIsReportedAsUnreadableWhenInspected() {
        inTempDir { dir ->
            val s = saver(File(dir, "undo"))
            val saved = s.saveInPlace(MemDoc(sample("usual.flac")), "u", "a.flac", edit(TagField.TITLE to "x")) as SaveResult.Saved
            assertEquals(Inspection.UNREADABLE, s.inspect(saved.entry!!, MemDoc(ByteArray(0), unreadable = true)))
        }
    }

    /* ---------- Settling the saves of a file when it is opened ---------- */

    @Test
    fun aSaveCutOffInTheMiddleIsLeftToThePersonWhenTheFileIsOpenedAgain() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val doc = MemDoc(original.copyOf(), faults = listOf("crashAfter:100"))
            val undo = File(dir, "undo")
            try {
                saver(undo).saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x"))
                fail("the crash should have got through")
            } catch (c: Crash) {
                // Gone.
            }
            val after = saver(undo)
            val asked = after.settle("u", doc)!!
            assertEquals(SaveState.PENDING, asked.state)
            // Nothing is decided for the person: the copy and the note stay until they answer.
            assertTrue(after.hasCopy(asked))
            assertEquals(1, after.entries().size)
            assertTrue(after.restore(asked, doc, force = true) is RestoreResult.Restored)
            assertArrayEquals(original, doc.bytes)
            assertNull(after.settle("u", doc))
        }
    }

    @Test
    fun aSaveThatNeverTouchedTheDocumentIsForgottenWhenTheFileIsOpenedAgain() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val memory = MemDoc(original.copyOf())
            // The process dies after the note is written and before the document is opened for writing.
            val dying = object : TagDocument by memory {
                override fun canWrite(): Boolean = throw Crash()
            }
            val undo = File(dir, "undo")
            try {
                saver(undo).saveInPlace(dying, "u", "a.flac", edit(TagField.TITLE to "x"))
                fail("the crash should have got through")
            } catch (c: Crash) {
                // Gone.
            }
            val after = saver(undo)
            assertEquals(SaveState.PENDING, after.entries().single().state)
            assertNull(after.settle("u", memory))
            assertTrue(left(undo).isEmpty())
            assertArrayEquals(original, memory.bytes)
        }
    }

    @Test
    fun aSaveThatWasCompleteButNotNotedBecomesOneThatCanBeUndone() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val doc = MemDoc(original.copyOf(), faults = listOf("crashOnClose"))
            val undo = File(dir, "undo")
            try {
                saver(undo).saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "Written"))
                fail("the crash should have got through")
            } catch (c: Crash) {
                // Gone.
            }
            val after = saver(undo)
            assertNull(after.settle("u", doc))
            val e = after.entryFor("u", setOf(SaveState.DONE))!!
            assertTrue(after.restore(e, doc) is RestoreResult.Restored)
            assertArrayEquals(original, doc.bytes)
        }
    }

    @Test
    fun aCutOffSaveThatAFinishedOneHasReplacedIsOutOfDateAndForgotten() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val doc = MemDoc(original.copyOf(), faults = listOf("crashAfter:100"))
            val undo = File(dir, "undo")
            try {
                saver(undo).saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x"))
                fail("the crash should have got through")
            } catch (c: Crash) {
                // Gone.
            }
            // The file was put right by other means, and a later save went through.
            doc.bytes = original.copyOf()
            val s = saver(undo)
            val later = s.saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "y")) as SaveResult.Saved
            assertEquals(2, s.entries().size)
            assertNull(s.settle("u", doc))
            assertEquals(listOf(later.entry!!.id), s.entries().map { it.id })
            assertTrue(s.hasCopy(later.entry!!))
        }
    }

    @Test
    fun theSavesOfOtherFilesAndOfADocumentThatCannotBeReadAreLeftAlone() {
        inTempDir { dir ->
            val doc = MemDoc(sample("usual.flac"), faults = listOf("crashAfter:100"))
            val undo = File(dir, "undo")
            try {
                saver(undo).saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x"))
                fail("the crash should have got through")
            } catch (c: Crash) {
                // Gone.
            }
            val after = saver(undo)
            assertNull(after.settle("another", doc))
            assertEquals(1, after.entries().size)
            assertNull(after.settle("u", MemDoc(ByteArray(0), unreadable = true)))
            assertEquals(1, after.entries().size)
        }
    }

    @Test
    fun aRescueIsLeftToThePersonUntilTheFileIsPutBack() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val doc = MemDoc(original.copyOf(), faults = listOf("failAfter:100", "failAfter:50", "failAfter:50"))
            val undo = File(dir, "undo")
            val s = saver(undo)
            val r = s.saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x")) as SaveResult.Failed
            val rescue = r.rescue!!
            val asked = s.settle("u", doc)!!
            assertEquals(rescue.id, asked.id)
            assertEquals(SaveState.RESCUE, asked.state)
            // The person finds the file right again some other way: nothing more is asked, and the copy goes.
            doc.bytes = original.copyOf()
            assertNull(s.settle("u", doc))
            assertFalse(s.hasCopy(rescue))
        }
    }

    @Test
    fun theCopyOfTheOriginalCanBeHandedOverOnlyWhileItIsIntact() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val undo = File(dir, "undo")
            val s = saver(undo)
            val e = (s.saveInPlace(MemDoc(original.copyOf()), "u", "a.flac", edit(TagField.TITLE to "x")) as SaveResult.Saved).entry!!
            val copy = s.copyOf(e)!!
            assertArrayEquals(original, copy.readBytes())
            // The copy is the one that is kept: changing it spoils it for good.
            val bytes = copy.readBytes()
            bytes[10] = (bytes[10].toInt() xor 1).toByte()
            copy.writeBytes(bytes)
            assertNull(s.copyOf(e))
            copy.delete()
            assertNull(s.copyOf(e))
        }
    }

    /* ---------- The undo ---------- */

    @Test
    fun anUndoLeavesAFileAloneThatWasChangedAfterTheSaveUnlessItIsForced() {
        inTempDir { dir ->
            val f = dir.put("a.flac", sample("usual.flac"))
            val original = f.readBytes()
            val s = saver(File(dir, "undo"))
            val saved = s.saveInPlace(FileDocument(f), "u", "a.flac", edit(TagField.TITLE to "x")) as SaveResult.Saved
            f.appendBytes(byteArrayOf(1, 2, 3))
            val changed = f.readBytes()
            assertTrue(s.restore(saved.entry!!, FileDocument(f)) is RestoreResult.Changed)
            assertArrayEquals(changed, f.readBytes())
            assertTrue(s.hasCopy(saved.entry!!))
            assertTrue(s.restore(saved.entry!!, FileDocument(f), force = true) is RestoreResult.Restored)
            assertArrayEquals(original, f.readBytes())
        }
    }

    @Test
    fun anUndoWhoseCopyIsGoneOrHasBeenChangedDoesNothing() {
        inTempDir { dir ->
            val undo = File(dir, "undo")
            val f = dir.put("a.flac", sample("usual.flac"))
            val s = saver(undo)
            val saved = s.saveInPlace(FileDocument(f), "u", "a.flac", edit(TagField.TITLE to "x")) as SaveResult.Saved
            val written = f.readBytes()
            val copy = File(undo, saved.entry!!.id + ".orig")
            val bytes = copy.readBytes()
            bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
            copy.writeBytes(bytes)
            assertTrue(s.restore(saved.entry!!, FileDocument(f)) is RestoreResult.CopyLost)
            assertArrayEquals(written, f.readBytes())
            copy.delete()
            assertFalse(s.hasCopy(saved.entry!!))
            assertTrue(s.restore(saved.entry!!, FileDocument(f), force = true) is RestoreResult.CopyLost)
            assertArrayEquals(written, f.readBytes())
        }
    }

    @Test
    fun anUndoThatCannotWriteOrCheckSaysSoAndKeepsTheCopy() {
        inTempDir { dir ->
            val undo = File(dir, "undo")
            val s = saver(undo)
            val doc = MemDoc(sample("usual.flac"))
            val saved = s.saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x")) as SaveResult.Saved
            val readOnly = MemDoc(doc.bytes, writable = false)
            assertTrue(s.restore(saved.entry!!, readOnly) is RestoreResult.Failed)
            val lossy = MemDoc(doc.bytes, faults = listOf("dropTail:5", "dropTail:5"))
            assertTrue(s.restore(saved.entry!!, lossy) is RestoreResult.Failed)
            assertTrue(s.hasCopy(saved.entry!!))
        }
    }

    /* ---------- Size and room ---------- */

    @Test
    fun aFileOverTheLimitIsNotCopiedWhetherOrNotTheSizeIsKnown() {
        inTempDir { dir ->
            val bytes = sample("usual.flac")
            for (hint in listOf(bytes.size.toLong(), -1L)) {
                val undo = File(dir, "undo$hint")
                val doc = MemDoc(bytes.copyOf())
                val r = saver(undo, maxFile = 100).saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x"), hint)
                r as SaveResult.Failed
                assertEquals(SaveFailure.TOO_LARGE, r.failure)
                assertEquals(0, doc.opens)
                // A size that is known is enough to refuse: the file is not read at all.
                if (hint >= 0L) assertEquals(0, doc.reads)
                assertTrue(left(undo).isEmpty())
            }
        }
    }

    @Test
    fun aLackOfRoomIsFoundBeforeAndAfterTheCopyAndNothingIsLeftBehind() {
        inTempDir { dir ->
            val bytes = sample("usual.flac")
            for (hint in listOf(bytes.size.toLong(), -1L)) {
                val undo = File(dir, "undo$hint")
                val doc = MemDoc(bytes.copyOf())
                val r = saver(undo, free = { 1000L }).saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x"), hint)
                r as SaveResult.Failed
                assertEquals(SaveFailure.NO_SPACE, r.failure)
                assertEquals(0, doc.opens)
                if (hint >= 0L) assertEquals(0, doc.reads)
                assertTrue(left(undo).isEmpty())
            }
        }
    }

    /* ---------- The second opinion of the system ---------- */

    @Test
    fun theSystemThatCannotReadTheNewFileStopsTheSaveBeforeTheDocumentIsTouched() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            val undo = File(dir, "undo")
            val doc = MemDoc(original.copyOf())
            val r = saver(undo, probe = { if (it.name.endsWith(".orig")) 60000L else null })
                .saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x"))
            r as SaveResult.Failed
            assertEquals(SaveFailure.VERIFY, r.failure)
            assertEquals(0, doc.opens)
            assertArrayEquals(original, doc.bytes)
            assertTrue(left(undo).isEmpty())
        }
    }

    @Test
    fun aLengthThatDiffersTooMuchStopsTheSaveAndASmallDifferenceDoesNot() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            fun run(before: Long?, after: Long?, tag: String): SaveResult {
                val doc = MemDoc(original.copyOf())
                return saver(File(dir, "undo-$tag"), probe = { if (it.name.endsWith(".orig")) before else after })
                    .saveInPlace(doc, "u", "a.flac", edit(TagField.TITLE to "x"))
            }
            val far = run(60000L, 30000L, "far") as SaveResult.Failed
            assertEquals(SaveFailure.VERIFY, far.failure)
            assertTrue(run(60000L, 60500L, "near") is SaveResult.Saved)
            assertTrue(run(60000L, 60000L, "same") is SaveResult.Saved)
            // When the system cannot read the old file either, its silence about the new one means nothing.
            assertTrue(run(null, null, "none") is SaveResult.Saved)
        }
    }

    /* ---------- Copies written to another place ---------- */

    @Test
    fun aCopyIsWrittenToANewDocumentAndTheSourceStaysAsItWas() {
        inTempDir { dir ->
            val f = dir.put("a.flac", sample("usual.flac"))
            val original = f.readBytes()
            val target = File(dir, "copy.flac")
            val undo = File(dir, "undo")
            val r = saver(undo).saveCopy(FileDocument(f), "a.flac", edit(TagField.TITLE to "Copy"), FileDocument(target), f.length())
            assertTrue(r.toString(), r is SaveResult.Saved)
            assertNull((r as SaveResult.Saved).entry)
            assertEquals("Copy", readTags(target).text(TagField.TITLE))
            assertEquals(audioDigest(f), audioDigest(target))
            assertArrayEquals(original, f.readBytes())
            assertTrue(left(undo).isEmpty())
        }
    }

    @Test
    fun aCopyThatCannotBeWrittenIsDeletedAndTheSourceStaysAsItWas() {
        inTempDir { dir ->
            val original = sample("usual.flac")
            for (fault in listOf("failAfter:100", "dropTail:10", "flip:30")) {
                val source = MemDoc(original.copyOf())
                val target = MemDoc(ByteArray(0), faults = listOf(fault))
                val undo = File(dir, "undo-" + fault.replace(':', '-'))
                val r = saver(undo).saveCopy(source, "a.flac", edit(TagField.TITLE to "x"), target)
                r as SaveResult.Failed
                assertTrue(fault, r.failure == SaveFailure.WRITE || r.failure == SaveFailure.READBACK)
                assertTrue(fault, target.deleted)
                assertArrayEquals(fault, original, source.bytes)
                assertEquals(fault, 0, source.opens)
                assertTrue(fault, left(undo).isEmpty())
            }
        }
    }

    @Test
    fun aCopyOfAFileThatCannotBeChangedIsRefusedBeforeTheTargetIsOpened() {
        inTempDir { dir ->
            val target = MemDoc(ByteArray(0))
            val r = saver(File(dir, "undo")).saveCopy(MemDoc("not audio at all".toByteArray()), "x.bin", edit(TagField.TITLE to "x"), target)
            r as SaveResult.Failed
            assertEquals(SaveFailure.NOT_AUDIO, r.failure)
            assertEquals(0, target.opens)
        }
    }

    /* ---------- The notes, the limits, the sweep ---------- */

    @Test
    fun aNoteReadsBackWhateverTheNamesAreMadeOf() {
        val e = UndoEntry(
            id = "abc-123", uri = "content://x/doc%20y?a=b\\c\nd", name = "Песня=1\\n\r.mp3", time = 12345L,
            sizeBefore = 10L, shaBefore = "aa", sizeAfter = 11L, shaAfter = "bb", state = SaveState.RESCUE
        )
        val back = noteFrom(noteText(e))!!
        assertEquals(e.id, back.id)
        assertEquals(e.uri, back.uri)
        assertEquals(e.name, back.name)
        assertEquals(e.time, back.time)
        assertEquals(e.sizeBefore, back.sizeBefore)
        assertEquals(e.shaAfter, back.shaAfter)
        assertEquals(SaveState.RESCUE, back.state)
    }

    @Test
    fun aNoteThatIsIncompleteOrNamesAFileOutsideTheFolderIsIgnored() {
        val good = UndoEntry("abc", "u", "n", 1L, 1L, "a", 2L, "b", SaveState.DONE)
        val text = noteText(good)
        assertNotNull(noteFrom(text))
        assertNull(noteFrom(text.replace("id=abc", "id=../abc")))
        assertNull(noteFrom(text.replace("id=abc", "id=")))
        assertNull(noteFrom(text.replace("state=DONE", "state=MAYBE")))
        assertNull(noteFrom(text.replace("time=1", "time=soon")))
        assertNull(noteFrom(text.lines().filter { !it.startsWith("shaBefore") }.joinToString("\n")))
        assertNull(noteFrom(""))
        assertNull(noteFrom("\u0000\u0001garbage"))
    }

    @Test
    fun aNoteIsOnlyBelievedUnderItsOwnName() {
        inTempDir { dir ->
            val undo = File(dir, "undo")
            val s = saver(undo)
            val f = dir.put("a.flac", sample("usual.flac"))
            val saved = s.saveInPlace(FileDocument(f), "u", "a.flac", edit(TagField.TITLE to "x")) as SaveResult.Saved
            File(undo, "stranger.note").writeText(noteText(saved.entry!!))
            File(undo, "broken.note").writeBytes(byteArrayOf(0, 1, 2, 3))
            assertEquals(listOf(saved.entry!!.id), s.entries().map { it.id })
        }
    }

    @Test
    fun onlyTheNewestUndoCopiesAreKeptButNeverAnUnfinishedOne() {
        inTempDir { dir ->
            val undo = File(dir, "undo")
            val s = saver(undo, maxEntries = 3)
            for (i in 1..5) {
                val f = dir.put("f$i.flac", sample("usual.flac"))
                assertTrue(s.saveInPlace(FileDocument(f), "u$i", "f$i.flac", edit(TagField.TITLE to "t$i")) is SaveResult.Saved)
            }
            assertEquals(listOf("u5", "u4", "u3"), s.entries().map { it.uri })
            assertEquals(6, left(undo).size)

            // An entry that is not finished stays, however many finished ones come after it.
            val doc = MemDoc(sample("usual.flac"), faults = listOf("failAfter:100", "failAfter:50"))
            val failed = s.saveInPlace(doc, "stuck", "a.flac", edit(TagField.TITLE to "x")) as SaveResult.Failed
            assertFalse(failed.restored)
            for (i in 6..10) {
                val f = dir.put("f$i.flac", sample("usual.flac"))
                s.saveInPlace(FileDocument(f), "u$i", "f$i.flac", edit(TagField.TITLE to "t$i"))
            }
            val uris = s.entries().map { it.uri }
            assertTrue(uris.toString(), "stuck" in uris)
            assertEquals(3, uris.count { it != "stuck" })
        }
    }

    @Test
    fun theNewestUndoCopyIsKeptEvenWhenItAloneIsOverTheLimit() {
        inTempDir { dir ->
            val s = saver(File(dir, "undo"), maxBytes = 1)
            for (i in 1..3) {
                val f = dir.put("f$i.flac", sample("usual.flac"))
                s.saveInPlace(FileDocument(f), "u$i", "f$i.flac", edit(TagField.TITLE to "t$i"))
            }
            assertEquals(listOf("u3"), s.entries().map { it.uri })
        }
    }

    @Test
    fun theSweepRemovesStrayFilesButNotWhatBelongsToANote() {
        inTempDir { dir ->
            val undo = File(dir, "undo")
            val s = saver(undo)
            val f = dir.put("a.flac", sample("usual.flac"))
            val saved = s.saveInPlace(FileDocument(f), "u", "a.flac", edit(TagField.TITLE to "x")) as SaveResult.Saved
            File(undo, "lost-1.orig").writeText("a copy whose note never came")
            File(undo, "lost-2.new").writeText("a half made file")
            File(undo, "lost-3.note.tmp").writeText("a half written note")
            File(undo, "readme.txt").writeText("not ours")
            s.sweep(minAgeMs = 60L * 60 * 1000)
            assertEquals(6, left(undo).size)
            s.sweep(minAgeMs = 0)
            assertEquals(setOf(saved.entry!!.id + ".orig", saved.entry!!.id + ".note", "readme.txt"), left(undo))
        }
    }

    /* ---------- The check of the new file ---------- */

    private fun data(
        fields: Map<TagField, String>,
        cover: TagCover? = null,
        format: AudioFormat = AudioFormat.FLAC
    ) = TagData(format, fields, cover)

    @Test
    fun theCheckOfTheNewFileAcceptsWhatWasAskedFor() {
        val before = data(mapOf(TagField.TITLE to "Old", TagField.ARTIST to "Me"))
        val after = data(mapOf(TagField.TITLE to "New", TagField.ARTIST to "Me"))
        assertNull(checkResult(before, after, edit(TagField.TITLE to "New")))
        // A text is compared the way the engine cleans it.
        assertNull(checkResult(before, after, edit(TagField.TITLE to "  New \n")))
    }

    @Test
    fun theCheckOfTheNewFileNamesWhatIsWrong() {
        val before = data(mapOf(TagField.TITLE to "Old", TagField.ARTIST to "Me"))
        assertTrue(checkResult(before, data(mapOf(TagField.TITLE to "Other", TagField.ARTIST to "Me")), edit(TagField.TITLE to "New"))!!.contains("TITLE"))
        assertTrue(checkResult(before, data(mapOf(TagField.TITLE to "New")), edit(TagField.TITLE to "New"))!!.contains("ARTIST"))
        assertTrue(checkResult(before, data(mapOf(TagField.TITLE to "New", TagField.ARTIST to "Me", TagField.ALBUM to "Surprise")), edit(TagField.TITLE to "New"))!!.contains("ALBUM"))
        assertTrue(checkResult(before, data(before.fields, format = AudioFormat.MP3), edit(TagField.TITLE to "Old"))!!.contains("format"))
    }

    @Test
    fun aDateMayComeBackAsTheYearAndAGenreGivenByNumberAsItsName() {
        val before = data(emptyMap())
        assertNull(checkResult(before, data(mapOf(TagField.YEAR to "2019")), edit(TagField.YEAR to "2019-05-03")))
        assertNull(checkResult(before, data(mapOf(TagField.YEAR to "2019-05-03")), edit(TagField.YEAR to "2019-05-03")))
        assertNotNull(checkResult(before, data(mapOf(TagField.YEAR to "2019-05-03")), edit(TagField.YEAR to "2019")))
        assertNotNull(checkResult(before, data(mapOf(TagField.YEAR to "2018")), edit(TagField.YEAR to "2019-05-03")))
        assertNotNull(checkResult(before, data(emptyMap()), edit(TagField.YEAR to "2019-05-03")))
        assertNull(checkResult(before, data(mapOf(TagField.GENRE to "Rock")), edit(TagField.GENRE to "17")))
        assertNotNull(checkResult(before, data(mapOf(TagField.GENRE to "Pop")), edit(TagField.GENRE to "17")))
    }

    @Test
    fun theCheckOfTheNewFileLooksAtTheCoverToo() {
        val one = coverOf(fakeJpeg(16, 16, 50, seed = 1))
        val two = coverOf(fakeJpeg(16, 16, 50, seed = 2))
        val plain = data(mapOf(TagField.TITLE to "T"), cover = one)
        assertNull(checkResult(plain, plain, TagEdit(emptyMap())))
        assertNotNull(checkResult(plain, data(plain.fields), TagEdit(emptyMap())))
        assertNotNull(checkResult(plain, data(plain.fields, cover = two), TagEdit(emptyMap())))
        assertNull(checkResult(plain, data(plain.fields, cover = two), TagEdit(emptyMap(), CoverChange.Replace(two))))
        assertNotNull(checkResult(plain, data(plain.fields, cover = one), TagEdit(emptyMap(), CoverChange.Replace(two))))
        assertNull(checkResult(plain, data(plain.fields), TagEdit(emptyMap(), CoverChange.Remove)))
        assertNotNull(checkResult(plain, plain, TagEdit(emptyMap(), CoverChange.Remove)))
        // A format without room for a picture is not asked about one.
        val wav = data(mapOf(TagField.TITLE to "T"), format = AudioFormat.WAV)
        assertNull(checkResult(wav, wav, TagEdit(emptyMap(), CoverChange.Replace(one))))
    }

    /* ---------- Whatever goes wrong ---------- */

    @Test
    fun whateverGoesWrongTheFileIsTheOriginalOrTheNewOneAndNeverSomethingInBetween() {
        inTempDir { dir ->
            val kinds = listOf(
                "failAfter:0", "failAfter:1", "failAfter:100", "failAfter:5000", "dropTail:1", "dropTail:50", "flip:0", "flip:77",
                "cutThenSecurity", "denied", "crashAfter:100", "crashOnClose", ""
            )
            var case = 0
            var saved = 0
            var restoredOk = 0
            var rescued = 0
            var crashed = 0
            for ((name, bytes) in Samples.all()) {
                for (first in kinds) {
                    for (second in listOf("", first, "failAfter:10")) {
                        case++
                        val undo = File(dir, "undo$case")
                        val doc = MemDoc(bytes.copyOf(), faults = listOf(first, second))
                        val s = saver(undo)
                        val label = "$name, $first then $second"
                        val result = try {
                            s.saveInPlace(doc, "u", name, edit(TagField.TITLE to "Новое название"), bytes.size.toLong())
                        } catch (c: Crash) {
                            null
                        }
                        when {
                            result is SaveResult.Saved -> {
                                saved++
                                val f = dir.put("check-$case", doc.bytes)
                                assertEquals(label, "Новое название", readTags(f, name).text(TagField.TITLE))
                                assertEquals(label, audioDigest(dir.put("orig-$case", bytes), name), audioDigest(f, name))
                            }
                            result is SaveResult.Failed && result.restored -> {
                                restoredOk++
                                assertArrayEquals(label, bytes, doc.bytes)
                                assertTrue(label, left(undo).isEmpty())
                            }
                            result is SaveResult.Failed -> {
                                rescued++
                                val rescue = result.rescue!!
                                assertTrue(label, s.hasCopy(rescue))
                                val good = MemDoc(doc.bytes)
                                assertTrue(label, s.restore(rescue, good) is RestoreResult.Restored)
                                assertArrayEquals(label, bytes, good.bytes)
                                assertTrue(label, left(undo).isEmpty())
                            }
                            else -> {
                                crashed++
                                val again = saver(undo)
                                val note = again.entries().single()
                                assertEquals(label, SaveState.PENDING, note.state)
                                val good = MemDoc(doc.bytes)
                                val state = again.inspect(note, good)
                                if (state == Inspection.COMPLETE) {
                                    assertEquals(label, "Новое название", readTags(dir.put("done-$case", good.bytes), name).text(TagField.TITLE))
                                }
                                assertTrue(label, again.restore(note, good, force = true) is RestoreResult.Restored)
                                assertArrayEquals(label, bytes, good.bytes)
                            }
                        }
                    }
                }
            }
            // The cases did cover every way out.
            assertTrue("saved $saved", saved > 0)
            assertTrue("restored $restoredOk", restoredOk > 0)
            assertTrue("rescued $rescued", rescued > 0)
            assertTrue("crashed $crashed", crashed > 0)
        }
    }
}
