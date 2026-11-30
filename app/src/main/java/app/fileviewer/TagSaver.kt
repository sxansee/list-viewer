package app.fileviewer

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

/*
 * Saving the tags of a file without ever losing the file. Nothing here knows about Android: the file that is edited is a
 * [TagDocument] (on the device a document of the storage access framework, in the unit tests a plain file), so every way
 * that a save can go wrong is tried in the tests with documents that fail on purpose.
 *
 * The order of a save, and why:
 *  1. The file is copied into the folder of the app. This copy is the safety net: it is kept until the save is known to be good,
 *     and then it is the undo.
 *  2. The engine writes the new file next to it, from the copy, never from the document itself.
 *  3. The new file is checked: the sound is the same ([audioDigest]), it reads back with what was asked for, and (when the
 *     system can tell) the player of the system still finds the same length in it. Nothing has been touched until this passes.
 *  4. A note that says "a save is under way" is written, then the document is overwritten with the new file.
 *  5. The document is read back and compared with the new file. If anything fails on the way, the copy from step 1 is written
 *     back and compared the same way. Only when even that fails is the copy left as the person's rescue (see [SaveState.RESCUE]).
 *  If the app is killed between 4 and 5 the note stays, and [TagSaver.inspect] finds out on the next start what state the file is in.
 */

/** A file that is edited, wherever it lives (a document of the device, or a plain file in the tests). */
interface TagDocument {
    /** A new stream with the whole content. */
    fun openRead(): InputStream

    /** Whether the file can be written; found out without changing it. */
    fun canWrite(): Boolean

    /** A stream that replaces the whole content: the file is cut to nothing as it is opened. Closing it makes the data safe. */
    fun openWrite(): OutputStream

    /** Removes the file (a copy that could not be written is not left half done). False when that is not possible. */
    fun delete(): Boolean = false
}

/** A document that is a plain file. */
class FileDocument(val file: File) : TagDocument {
    override fun openRead(): InputStream = FileInputStream(file)

    override fun canWrite(): Boolean = file.canWrite()

    override fun openWrite(): OutputStream = FileOutputStream(file)

    override fun delete(): Boolean = file.delete()
}

/** Where a save stands: [PENDING] is written before the document is touched, [DONE] when it is known to be good, [RESCUE] when the document could not be put back. */
enum class SaveState { PENDING, DONE, RESCUE }

/**
 * What is kept of a save: the copy of the file as it was ([id] names it), and what is needed to tell later in what state the file is.
 * [sizeBefore] and [shaBefore] describe the original, [sizeAfter] and [shaAfter] the file that was written.
 */
class UndoEntry(
    val id: String,
    val uri: String,
    val name: String,
    val time: Long,
    val sizeBefore: Long,
    val shaBefore: String,
    val sizeAfter: Long,
    val shaAfter: String,
    val state: SaveState
) {
    fun withState(s: SaveState): UndoEntry = UndoEntry(id, uri, name, time, sizeBefore, shaBefore, sizeAfter, shaAfter, s)
}

/** Why a save did not happen. */
enum class SaveFailure {
    /** The file could not be read. */
    UNREADABLE,

    /** The file is bigger than the app is willing to copy. */
    TOO_LARGE,

    /** There is not enough room for the copy and the new file. */
    NO_SPACE,

    /** The engine does not take the file: [TagProblem.NOT_AUDIO], [TagProblem.UNSUPPORTED], [TagProblem.DAMAGED], [TagProblem.TOO_BIG]. */
    NOT_AUDIO,
    UNSUPPORTED,
    DAMAGED,
    TAG_TOO_BIG,

    /** The new file did not pass the checks. Nothing was written. */
    VERIFY,

    /** The document cannot be written (no access, or a provider that does not allow it). */
    NOT_WRITABLE,

    /** Writing the document failed. */
    WRITE,

    /** The document does not hold what was written. */
    READBACK,

    /** Something that was not foreseen. */
    INTERNAL
}

sealed class SaveResult {
    /** Nothing to save. */
    object Unchanged : SaveResult()

    /** The file was written and read back. [entry] is the undo (null for a copy that was written elsewhere). */
    class Saved(val entry: UndoEntry?, val sizeBefore: Long, val sizeAfter: Long) : SaveResult()

    /**
     * The save did not happen. [restored] is true when the file is as it was before (it was never touched, or it was put back and
     * checked); when it is false, [rescue] holds the copy of the original that the person can put back.
     */
    class Failed(val failure: SaveFailure, val detail: String, val restored: Boolean = true, val rescue: UndoEntry? = null) : SaveResult()
}

/** What [TagSaver.inspect] finds in a document that has a note of a save. */
enum class Inspection {
    /** The document is the original: the save never began, or failed and was put back. */
    UNTOUCHED,

    /** The document is the new file: the save was finished. */
    COMPLETE,

    /** The document is neither: the save was cut off in the middle. */
    TORN,

    /** The document cannot be read now. */
    UNREADABLE
}

sealed class RestoreResult {
    /** The document is the original again (it already was, or it was written back and checked). */
    object Restored : RestoreResult()

    /** The document is not what the save wrote: somebody changed it since. Nothing was done; [TagSaver.restore] with force goes on anyway. */
    object Changed : RestoreResult()

    /** The copy of the original is gone or does not match its note. */
    object CopyLost : RestoreResult()

    /** The document could not be written, or does not hold the original after it. */
    class Failed(val detail: String) : RestoreResult()
}

/** What the new file has to be like for the save to go on; null when it is right, else what is wrong (for the technical details). */
internal fun checkResult(before: TagData, after: TagData, edit: TagEdit): String? {
    if (after.format != before.format) return "the format changed from ${before.format} to ${after.format}"
    val shown = supportedFields(after.format)
    for (f in TagField.entries) {
        if (f !in shown) continue
        val expected = if (f in edit.fields) cleanFieldText(f, edit.fields.getValue(f)) else before.text(f)
        val got = after.text(f)
        // A date comes back as the year when the tag has no place for more; a genre given as a number comes back as its name.
        val same = got == expected ||
            (f == TagField.YEAR && f in edit.fields && got.isNotEmpty() && expected.startsWith(got)) ||
            (f == TagField.GENRE && f in edit.fields && genreText(expected) == got)
        if (!same) return "$f is \"$got\" but should be \"$expected\""
    }
    if (supportsCover(after.format)) {
        val shownCover = when (val c = edit.cover) {
            is CoverChange.Remove -> null
            is CoverChange.Replace -> c.cover
            else -> before.cover
        }
        val got = after.cover
        if ((shownCover == null) != (got == null)) return if (shownCover == null) "the cover is still there" else "the cover is missing"
        if (shownCover != null && got != null && !shownCover.data.contentEquals(got.data)) return "the cover is not the one that was asked for"
    }
    return null
}

/* ---------- The note of a save ---------- */

private fun escape(s: String): String = s.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r")

private fun unescape(s: String): String {
    val out = StringBuilder()
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (c == '\\' && i + 1 < s.length) {
            i++
            when (s[i]) {
                'n' -> out.append('\n')
                'r' -> out.append('\r')
                else -> out.append(s[i])
            }
        } else {
            out.append(c)
        }
        i++
    }
    return out.toString()
}

internal fun noteText(e: UndoEntry): String = buildString {
    fun put(k: String, v: String) { append(k).append('=').append(escape(v)).append('\n') }
    put("version", "1")
    put("id", e.id)
    put("uri", e.uri)
    put("name", e.name)
    put("time", e.time.toString())
    put("sizeBefore", e.sizeBefore.toString())
    put("shaBefore", e.shaBefore)
    put("sizeAfter", e.sizeAfter.toString())
    put("shaAfter", e.shaAfter)
    put("state", e.state.name)
}

/** The note read back; null when it is not complete or does not make sense. */
internal fun noteFrom(text: String): UndoEntry? {
    val m = HashMap<String, String>()
    for (line in text.split('\n')) {
        val at = line.indexOf('=')
        if (at > 0) m[line.substring(0, at)] = unescape(line.substring(at + 1))
    }
    val id = m["id"] ?: return null
    if (id.isEmpty() || id.any { !(it.isLetterOrDigit() || it == '-') }) return null
    val state = SaveState.entries.firstOrNull { it.name == m["state"] } ?: return null
    return UndoEntry(
        id = id,
        uri = m["uri"] ?: return null,
        name = m["name"] ?: return null,
        time = m["time"]?.toLongOrNull() ?: return null,
        sizeBefore = m["sizeBefore"]?.toLongOrNull() ?: return null,
        shaBefore = m["shaBefore"] ?: return null,
        sizeAfter = m["sizeAfter"]?.toLongOrNull() ?: return null,
        shaAfter = m["shaAfter"] ?: return null,
        state = state
    )
}

/* ---------- Copying ---------- */

private class ReadFailed(cause: Throwable) : IOException(cause.message, cause)
private class WriteFailed(cause: Throwable) : IOException(cause.message, cause)
private class TooLarge : IOException("too large")

/** Thrown inside a save to leave it with a result. */
private class Stop(val failed: SaveResult.Failed) : Exception(failed.detail)

private const val BUFFER = 64 * 1024

/**
 * Copies [input] into [output] (when there is one) and counts the SHA-256 of what went through into [md]; returns the number of
 * bytes. A failure of reading is a [ReadFailed], one of writing a [WriteFailed], so that the caller can tell them apart.
 */
private fun pump(input: InputStream, output: OutputStream?, md: MessageDigest, limit: Long = Long.MAX_VALUE): Long {
    val buf = ByteArray(BUFFER)
    var total = 0L
    while (true) {
        val n = try {
            input.read(buf)
        } catch (e: IOException) {
            throw ReadFailed(e)
        }
        if (n < 0) break
        total += n
        if (total > limit) throw TooLarge()
        md.update(buf, 0, n)
        if (output != null) {
            try {
                output.write(buf, 0, n)
            } catch (e: IOException) {
                throw WriteFailed(e)
            }
        }
    }
    return total
}

/** The size and the SHA-256 (as hex) of everything [input] holds. */
private fun measure(input: InputStream): Pair<Long, String> {
    val md = MessageDigest.getInstance("SHA-256")
    val n = input.use { pump(it, null, md) }
    return Pair(n, hex(md.digest()))
}

private fun measureFile(f: File): Pair<Long, String> = measure(FileInputStream(f))

private fun looksLikeNoSpace(e: Throwable): Boolean {
    val m = (e.message ?: "").lowercase()
    return "space" in m || "enospc" in m || "quota" in m
}

/* ---------- The saver ---------- */

/**
 * Saves tags into documents and keeps what is needed to undo it. [dir] is the folder of the app where the copies, the new files
 * and the notes live. [probe] asks the system how long an audio file is (null when it cannot tell); it is a second opinion on the
 * new file. At most [maxEntries] undo copies, [maxBytes] in all, are kept (the newest one always); a file over [maxFile] is not touched.
 * [engine] writes the new file from the old one; it is [writeTags], and the tests put a faulty one in its place to see the checks work.
 */
class TagSaver(
    private val dir: File,
    private val freeSpace: () -> Long = { dir.usableSpace },
    private val probe: (File) -> Long? = { null },
    private val now: () -> Long = { System.currentTimeMillis() },
    private val maxEntries: Int = 8,
    private val maxBytes: Long = 400L * 1024 * 1024,
    private val maxFile: Long = 2L * 1024 * 1024 * 1024,
    private val engine: (File, File, TagEdit, String) -> Unit = { source, target, edit, name -> writeTags(source, target, edit, name) }
) {
    private class Prepared(
        val before: TagData,
        val sizeBefore: Long,
        val shaBefore: String,
        val sizeAfter: Long,
        val shaAfter: String
    )

    private fun ensureDir() {
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw Stop(failed(SaveFailure.INTERNAL, "the folder for the copies cannot be made"))
    }

    private fun failed(f: SaveFailure, detail: String, restored: Boolean = true, rescue: UndoEntry? = null) = SaveResult.Failed(f, detail, restored, rescue)

    private fun origOf(id: String) = File(dir, "$id.orig")

    private fun noteOf(id: String) = File(dir, "$id.note")

    /* ----- Saving ----- */

    /**
     * Writes [edit] into [doc]: the document ends up as the old file with the tags changed, or as it was. [uri] is the name that the
     * undo is found by later, [name] is the name of the file (its extension helps to tell what kind of file it is), [sizeHint]
     * the size the provider reports (-1 when unknown), used to refuse early when there is no room.
     */
    fun saveInPlace(doc: TagDocument, uri: String, name: String, edit: TagEdit, sizeHint: Long = -1L): SaveResult {
        if (edit.isEmpty()) return SaveResult.Unchanged
        val id = newId()
        val orig = origOf(id)
        val fresh = File(dir, "$id.new")
        var keep = false
        try {
            val p = prepare(doc, name, edit, sizeHint, orig, fresh)
            keep = true
            return commit(p, doc, uri, name, id, orig, fresh)
        } catch (s: Stop) {
            return s.failed
        } finally {
            fresh.delete()
            if (!keep) orig.delete()
        }
    }

    /** Writes the changed file into [target], a new document, and leaves [source] as it is. */
    fun saveCopy(source: TagDocument, name: String, edit: TagEdit, target: TagDocument, sizeHint: Long = -1L): SaveResult {
        val id = newId()
        val orig = origOf(id)
        val fresh = File(dir, "$id.new")
        try {
            val p = prepare(source, name, edit, sizeHint, orig, fresh)
            orig.delete()
            var written = false
            try {
                target.openWrite().use { out ->
                    written = true
                    FileInputStream(fresh).use { input -> pump(input, out, MessageDigest.getInstance("SHA-256")) }
                }
                val (size, sha) = measure(target.openRead())
                if (size != p.sizeAfter || sha != p.shaAfter) throw Stop(failed(SaveFailure.READBACK, "the copy does not hold what was written ($size bytes)"))
            } catch (s: Stop) {
                if (written) target.delete()
                return s.failed
            } catch (e: Exception) {
                if (written) target.delete()
                val why = if (e is WriteFailed && looksLikeNoSpace(e)) SaveFailure.NO_SPACE else if (e is SecurityException) SaveFailure.NOT_WRITABLE else SaveFailure.WRITE
                return failed(why, e.toString())
            }
            return SaveResult.Saved(null, p.sizeBefore, p.sizeAfter)
        } catch (s: Stop) {
            return s.failed
        } finally {
            fresh.delete()
            orig.delete()
        }
    }

    /** Steps 1 to 3: the copy of the original, the new file, the checks. Throws [Stop] when the save cannot go on; the document is not touched. */
    private fun prepare(doc: TagDocument, name: String, edit: TagEdit, sizeHint: Long, orig: File, fresh: File): Prepared {
        ensureDir()
        if (sizeHint > maxFile) throw Stop(failed(SaveFailure.TOO_LARGE, "the file has $sizeHint bytes"))
        if (sizeHint >= 0L && freeSpace() < 2L * sizeHint + SLACK) throw Stop(failed(SaveFailure.NO_SPACE, "the free space is ${freeSpace()} bytes"))

        val md = MessageDigest.getInstance("SHA-256")
        val sizeBefore: Long
        try {
            sizeBefore = doc.openRead().use { input -> FileOutputStream(orig).use { out -> pump(input, out, md, maxFile) } }
        } catch (e: TooLarge) {
            throw Stop(failed(SaveFailure.TOO_LARGE, "the file is over $maxFile bytes"))
        } catch (e: WriteFailed) {
            throw Stop(failed(if (looksLikeNoSpace(e)) SaveFailure.NO_SPACE else SaveFailure.INTERNAL, e.toString()))
        } catch (e: IOException) {
            throw Stop(failed(SaveFailure.UNREADABLE, e.toString()))
        } catch (e: SecurityException) {
            throw Stop(failed(SaveFailure.UNREADABLE, e.toString()))
        }
        val shaBefore = hex(md.digest())

        if (freeSpace() < sizeBefore + SLACK) throw Stop(failed(SaveFailure.NO_SPACE, "the free space is ${freeSpace()} bytes"))

        val before: TagData
        val soundBefore: String
        try {
            before = readTags(orig, name)
            soundBefore = audioDigest(orig, name)
            engine(orig, fresh, edit, name)
        } catch (e: TagException) {
            throw Stop(failed(
                when (e.problem) {
                    TagProblem.NOT_AUDIO -> SaveFailure.NOT_AUDIO
                    TagProblem.UNSUPPORTED -> SaveFailure.UNSUPPORTED
                    TagProblem.DAMAGED -> SaveFailure.DAMAGED
                    TagProblem.TOO_BIG -> SaveFailure.TAG_TOO_BIG
                },
                e.message ?: e.problem.name
            ))
        } catch (e: IOException) {
            throw Stop(failed(if (looksLikeNoSpace(e)) SaveFailure.NO_SPACE else SaveFailure.INTERNAL, e.toString()))
        } catch (e: RuntimeException) {
            // A file that the engine did not foresee: it is refused, never written.
            throw Stop(failed(SaveFailure.INTERNAL, e.toString()))
        }

        // The checks of the new file. Everything that is wrong here ends the save before the document is touched.
        try {
            if (audioDigest(fresh, name) != soundBefore) throw Stop(failed(SaveFailure.VERIFY, "the sound of the new file is not the same"))
            val after = readTags(fresh, name)
            val wrong = checkResult(before, after, edit)
            if (wrong != null) throw Stop(failed(SaveFailure.VERIFY, wrong))
        } catch (e: TagException) {
            throw Stop(failed(SaveFailure.VERIFY, "the new file cannot be read: " + e.message))
        } catch (e: IOException) {
            throw Stop(failed(SaveFailure.INTERNAL, e.toString()))
        } catch (e: RuntimeException) {
            throw Stop(failed(SaveFailure.VERIFY, "the new file cannot be read: $e"))
        }
        // The second opinion of the system, if it has one for the original: it must find the new file as long as the old one.
        val lengthBefore = probe(orig)
        if (lengthBefore != null) {
            val lengthAfter = probe(fresh)
            if (lengthAfter == null) throw Stop(failed(SaveFailure.VERIFY, "the system cannot read the new file"))
            if (kotlin.math.abs(lengthAfter - lengthBefore) > maxOf(2000L, lengthBefore / 50)) {
                throw Stop(failed(SaveFailure.VERIFY, "the system finds the length $lengthAfter ms in the new file, $lengthBefore ms in the old one"))
            }
        }
        val (sizeAfter, shaAfter) = try {
            measureFile(fresh)
        } catch (e: IOException) {
            throw Stop(failed(SaveFailure.INTERNAL, e.toString()))
        }
        return Prepared(before, sizeBefore, shaBefore, sizeAfter, shaAfter)
    }

    /** Steps 4 and 5. */
    private fun commit(p: Prepared, doc: TagDocument, uri: String, name: String, id: String, orig: File, fresh: File): SaveResult {
        val entry = UndoEntry(id, uri, name, now(), p.sizeBefore, p.shaBefore, p.sizeAfter, p.shaAfter, SaveState.PENDING)
        try {
            writeNote(entry)
        } catch (e: IOException) {
            noteOf(id).delete()
            orig.delete()
            return failed(if (looksLikeNoSpace(e)) SaveFailure.NO_SPACE else SaveFailure.INTERNAL, e.toString())
        }
        if (!doc.canWrite()) {
            forget(entry)
            return failed(SaveFailure.NOT_WRITABLE, "the document cannot be written")
        }
        try {
            doc.openWrite().use { out ->
                FileInputStream(fresh).use { input -> pump(input, out, MessageDigest.getInstance("SHA-256")) }
            }
            val (size, sha) = measure(doc.openRead())
            if (size != p.sizeAfter || sha != p.shaAfter) throw Stop(failed(SaveFailure.READBACK, "the document holds $size bytes that are not what was written"))
        } catch (e: Exception) {
            // Whatever happened, the document may be half written now: put the original back, and check that it is back.
            val why = when {
                e is Stop -> e.failed
                e is SecurityException -> failed(SaveFailure.NOT_WRITABLE, e.toString())
                e is WriteFailed && looksLikeNoSpace(e) -> failed(SaveFailure.NO_SPACE, e.toString())
                else -> failed(SaveFailure.WRITE, e.toString())
            }
            if (putBack(doc, orig, p.sizeBefore, p.shaBefore)) {
                forget(entry)
                return failed(why.failure, why.detail, restored = true)
            }
            val rescue = entry.withState(SaveState.RESCUE)
            try {
                writeNote(rescue)
            } catch (n: IOException) {
                // The copy stays in its place; the note could not be changed, and the old one says "pending", which is just as good for finding it.
            }
            return failed(why.failure, why.detail, restored = false, rescue = rescue)
        }
        val done = entry.withState(SaveState.DONE)
        try {
            writeNote(done)
        } catch (e: IOException) {
            // The file is right; the note stays "pending", and the next [inspect] finds the document complete.
        }
        trim()
        return SaveResult.Saved(done, p.sizeBefore, p.sizeAfter)
    }

    /** Writes [orig] over [doc] unless the document already is the original; true when the document is checked to be the original. */
    private fun putBack(doc: TagDocument, orig: File, size: Long, sha: String): Boolean {
        if (isNow(doc, size, sha)) return true
        try {
            doc.openWrite().use { out -> FileInputStream(orig).use { input -> pump(input, out, MessageDigest.getInstance("SHA-256")) } }
        } catch (e: Exception) {
            // Maybe the data went in anyway; the check below says.
        }
        return isNow(doc, size, sha)
    }

    private fun isNow(doc: TagDocument, size: Long, sha: String): Boolean = try {
        val (n, s) = measure(doc.openRead())
        n == size && s == sha
    } catch (e: Exception) {
        false
    }

    /* ----- The notes and the undo ----- */

    private fun writeNote(e: UndoEntry) {
        val note = noteOf(e.id)
        val tmp = File(dir, e.id + ".note.tmp")
        FileOutputStream(tmp).use { it.write(noteText(e).toByteArray(Charsets.UTF_8)) }
        if (!tmp.renameTo(note)) {
            note.delete()
            if (!tmp.renameTo(note)) {
                tmp.delete()
                throw IOException("the note of a save cannot be written")
            }
        }
    }

    /** Everything that is kept of saves, newest first. */
    fun entries(): List<UndoEntry> {
        val files = dir.listFiles { f -> f.name.endsWith(".note") } ?: return emptyList()
        val out = ArrayList<UndoEntry>()
        for (f in files) {
            val e = try {
                noteFrom(String(f.readBytes(), Charsets.UTF_8))
            } catch (x: IOException) {
                null
            }
            if (e != null && f.name == e.id + ".note") out.add(e)
        }
        return out.sortedByDescending { it.time }
    }

    /** The newest entry of the file at [uri] that is [wanted] (by default any state). */
    fun entryFor(uri: String, wanted: Set<SaveState> = SaveState.entries.toSet()): UndoEntry? =
        entries().firstOrNull { it.uri == uri && it.state in wanted }

    /** Whether the copy of the original of [e] is still there. */
    fun hasCopy(e: UndoEntry): Boolean = origOf(e.id).isFile

    /**
     * The copy of the original of [e], to be handed to the person (written to a document of their choosing) when the document could
     * not be put back; null when it is gone or is not what the note says it is. Nothing may be changed in it.
     */
    fun copyOf(e: UndoEntry): File? {
        val f = origOf(e.id)
        if (!f.isFile) return null
        val (size, sha) = try {
            measureFile(f)
        } catch (x: IOException) {
            return null
        }
        return if (size == e.sizeBefore && sha == e.shaBefore) f else null
    }

    /** Gives up an entry: its copy and its note are deleted. */
    fun forget(e: UndoEntry) {
        origOf(e.id).delete()
        noteOf(e.id).delete()
        File(dir, e.id + ".note.tmp").delete()
    }

    /** Keeps the newest entry and as many of the older finished ones as the limits allow. Entries that are not finished are never dropped here. */
    fun trim() {
        var count = 0
        var total = 0L
        for (e in entries().filter { it.state == SaveState.DONE }) {
            count++
            total += origOf(e.id).length()
            if (count > 1 && (count > maxEntries || total > maxBytes)) forget(e)
        }
    }

    /** Deletes what is left of saves that were cut off before they began to matter: files with no note that are older than [minAgeMs]. */
    fun sweep(minAgeMs: Long = 10L * 60 * 1000) {
        val files = dir.listFiles() ?: return
        val known = entries().map { it.id }.toSet()
        val cutoff = System.currentTimeMillis() - minAgeMs
        for (f in files) {
            val id = f.name.substringBefore('.')
            if (id in known) continue
            if (f.name.endsWith(".orig") || f.name.endsWith(".new") || f.name.endsWith(".tmp")) {
                if (f.lastModified() <= cutoff) f.delete()
            }
        }
    }

    /** In what state the document [doc] is, for an entry that is [SaveState.PENDING] or [SaveState.RESCUE]. */
    fun inspect(e: UndoEntry, doc: TagDocument): Inspection {
        val (size, sha) = try {
            measure(doc.openRead())
        } catch (x: Exception) {
            return Inspection.UNREADABLE
        }
        return when {
            size == e.sizeBefore && sha == e.shaBefore -> Inspection.UNTOUCHED
            size == e.sizeAfter && sha == e.shaAfter -> Inspection.COMPLETE
            else -> Inspection.TORN
        }
    }

    /** A save that was cut off and found complete becomes a finished one (it can be undone like any other). */
    fun markDone(e: UndoEntry): UndoEntry {
        val done = e.withState(SaveState.DONE)
        try {
            writeNote(done)
        } catch (x: IOException) {
            return e
        }
        return done
    }

    /**
     * Looks, when the file at [uri] is opened, at the saves of it that did not end well, and settles what can be settled without the
     * person: a save that never began, or was put back, is forgotten; one that was finished (only its note was not) becomes a finished
     * save that can be undone; a save that is older than a finished one is out of date and is forgotten. What is left is returned: the
     * newest save whose document is neither the original nor the new file, which the person has to decide about. Null when all is well
     * (or when the document cannot be read now, which the person sees anyway).
     */
    fun settle(uri: String, doc: TagDocument): UndoEntry? {
        var outdated = false
        for (e in entries().filter { it.uri == uri }) {
            if (e.state == SaveState.DONE) {
                outdated = true
                continue
            }
            if (outdated) {
                forget(e)
                continue
            }
            when (inspect(e, doc)) {
                Inspection.UNTOUCHED -> forget(e)
                Inspection.COMPLETE -> {
                    markDone(e)
                    outdated = true
                }
                Inspection.TORN -> return e
                Inspection.UNREADABLE -> return null
            }
        }
        return null
    }

    /**
     * Puts the original of [e] back into [doc]. The undo of a finished save finds out first whether the document is still what the
     * save wrote (or the original); a document that is neither was changed since, and that is reported as [RestoreResult.Changed]
     * and left alone unless [force] says to go on.
     */
    fun restore(e: UndoEntry, doc: TagDocument, force: Boolean = false): RestoreResult {
        val orig = origOf(e.id)
        if (!orig.isFile) return RestoreResult.CopyLost
        val (size, sha) = try {
            measureFile(orig)
        } catch (x: IOException) {
            return RestoreResult.CopyLost
        }
        if (size != e.sizeBefore || sha != e.shaBefore) return RestoreResult.CopyLost
        // Only an undo of a finished save asks first: a save that was cut off or could not be put back is expected to leave a document that is neither.
        if (!force && e.state == SaveState.DONE && inspect(e, doc) == Inspection.TORN) return RestoreResult.Changed
        if (!doc.canWrite()) return RestoreResult.Failed("the document cannot be written")
        if (!putBack(doc, orig, e.sizeBefore, e.shaBefore)) return RestoreResult.Failed("the document does not hold the original after it was written back")
        forget(e)
        return RestoreResult.Restored
    }

    private fun newId(): String = now().toString(36) + "-" + UUID.randomUUID().toString().replace("-", "").take(8)

    private companion object {
        /** Room that is left over when the copy and the new file are made: the notes, and a margin for the system. */
        const val SLACK = 8L * 1024 * 1024
    }
}
