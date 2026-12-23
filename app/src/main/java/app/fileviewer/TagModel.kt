package app.fileviewer

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * What the tag editor remembers while it is open for one file: what the file holds, what the form says, and what is going on
 * (reading, saving). The screen in TagEditor.kt only shows it and passes the taps on. Everything that decides whether a file may be
 * touched is in TagSaver.kt and TagForm.kt, where the unit tests reach it; what is left here is the order of the calls and the words.
 */

/** What the editor knows of the file. */
sealed class TagLoad {
    object Loading : TagLoad()

    class Ready(val data: TagData) : TagLoad()

    /** The file cannot be edited: [problem] says why when the engine said it, null when the file could not be read at all. */
    class Refused(val problem: TagProblem?) : TagLoad()
}

/** A short message at the bottom of the screen; [undo] offers to take back the save that it tells about. */
class Notice(val text: Int, val undo: Boolean = false)

/** Something that has to be read and answered, in a dialog. */
sealed class TagAsk {
    /**
     * A save, an undo or a copy did not happen. [reason] is the plain text of why, [detail] what a report needs; the file is as it was
     * unless [kept] is false. [access] says that the way out is to give List the right to change the file.
     */
    class Trouble(val title: Int, val reason: Int, val detail: String, val kept: Boolean, val access: Boolean) : TagAsk()

    /** The file may be damaged: a save was cut off ([cutOff]) or could not be put right, and [entry] is the copy of what the file was. */
    class Broken(val entry: UndoEntry, val cutOff: Boolean) : TagAsk()

    /** The file was changed after the save that is to be taken back. */
    class Changed(val entry: UndoEntry) : TagAsk()
}

/** The words for a save that did not happen. Every kind of failure has its own; the compiler sees to that. */
fun reasonOf(failure: SaveFailure): Int = when (failure) {
    SaveFailure.UNREADABLE -> R.string.tag_why_unreadable
    SaveFailure.TOO_LARGE -> R.string.tag_why_too_large
    SaveFailure.NO_SPACE -> R.string.tag_why_no_space
    SaveFailure.NOT_AUDIO -> R.string.tag_why_not_audio
    SaveFailure.UNSUPPORTED -> R.string.tag_why_unsupported
    SaveFailure.DAMAGED -> R.string.tag_why_damaged
    SaveFailure.TAG_TOO_BIG -> R.string.tag_why_tag_too_big
    SaveFailure.VERIFY -> R.string.tag_why_verify
    SaveFailure.NOT_WRITABLE -> R.string.tag_why_not_writable
    SaveFailure.WRITE -> R.string.tag_why_write
    SaveFailure.READBACK -> R.string.tag_why_readback
    SaveFailure.INTERNAL -> R.string.tag_why_internal
}

/** What was read of the file, all at once, so that the screen changes in one step. */
private class Snapshot(
    val name: String,
    val size: Long,
    val load: TagLoad,
    val writable: Boolean,
    val broken: UndoEntry?,
    val undoable: UndoEntry?
)

/**
 * The editor of the tags of one file, [uri]. The work that waits for the disk runs on the IO threads and its results come back to
 * the main thread, where the state that the screen shows is changed. [scope] lives as long as the screen does.
 */
class TagModel(context: Context, private val scope: CoroutineScope, val uri: Uri, private val saver: TagSaver) {
    private val app: Context = context.applicationContext
    private val key = uri.toString()
    private var size = -1L

    /** What the file holds, and whether it can be edited. */
    var load by mutableStateOf<TagLoad>(TagLoad.Loading)
        private set

    /** The form: what each field says now, and what is to happen to the cover. */
    var draft by mutableStateOf(TagDraft(emptyMap()))
        private set

    /** The name of the file on the device. */
    var fileName by mutableStateOf(uri.lastPathSegment ?: "")
        private set

    /** False when List has no right to change the file (the picker of the system gives it). */
    var writable by mutableStateOf(true)
        private set

    /** True while something is being read or written: the form waits. */
    var busy by mutableStateOf(false)
        private set

    /** True while a picture is being prepared for the cover. */
    var coverBusy by mutableStateOf(false)
        private set

    var notice by mutableStateOf<Notice?>(null)
        private set

    var ask by mutableStateOf<TagAsk?>(null)
        private set

    /** The finished save of this file that can still be taken back. */
    var undoable by mutableStateOf<UndoEntry?>(null)
        private set

    /** True when the person pressed "Save" without the right to change the file, and the save goes on when the right is given. */
    private var saveAfterAccess = false

    /** Whether the form says something that the file does not. */
    val changed: Boolean
        get() {
            val l = load
            return l is TagLoad.Ready && isChanged(l.data, draft)
        }

    /**
     * Runs [block] on the scope of the screen. Whatever it throws that nobody foresaw is said in a dialog: an error in the middle of the
     * work on a file must not end the app (a save that was cut off is found and put right the next time the file is opened).
     */
    private fun launchGuarded(block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                unforeseen(e)
            } catch (e: OutOfMemoryError) {
                unforeseen(e)
            }
        }
    }

    private fun unforeseen(e: Throwable) {
        busy = false
        coverBusy = false
        ask = TagAsk.Trouble(R.string.tag_save_failed, R.string.tag_why_internal, e.toString(), kept = false, access = false)
    }

    /* ----- Reading ----- */

    /** Reads the file for the first time. A save that was cut off earlier is looked for first: it may be the reason the file cannot be read. */
    suspend fun open() {
        val s = withContext(Dispatchers.IO) { read(true) }
        show(s)
    }

    private suspend fun refresh() {
        val s = withContext(Dispatchers.IO) { read(false) }
        show(s)
    }

    private fun show(s: Snapshot) {
        fileName = s.name
        size = s.size
        load = s.load
        writable = s.writable
        undoable = s.undoable
        val l = s.load
        if (l is TagLoad.Ready) draft = draftOf(l.data)
        if (s.broken != null) ask = TagAsk.Broken(s.broken, s.broken.state == SaveState.PENDING)
    }

    /** Never throws what a file or a provider can make it throw: what cannot be read is a file that cannot be edited. */
    private fun read(settle: Boolean): Snapshot = try {
        readFile(settle)
    } catch (e: Exception) {
        Snapshot(fileName, size, TagLoad.Refused(null), false, null, null)
    }

    private fun readFile(settle: Boolean): Snapshot {
        val info = infoOf(app, uri)
        val doc = UriDocument(app, uri)
        val broken = if (settle) saver.settle(key, doc) else null
        val load: TagLoad = if (!info.available) {
            TagLoad.Refused(null)
        } else {
            try {
                TagLoad.Ready(withLocalFile(app, uri) { f -> readTags(f, info.name) })
            } catch (e: TagException) {
                TagLoad.Refused(e.problem)
            } catch (e: IOException) {
                TagLoad.Refused(null)
            } catch (e: SecurityException) {
                TagLoad.Refused(null)
            } catch (e: RuntimeException) {
                // A file that the engine did not foresee is not touched.
                TagLoad.Refused(TagProblem.DAMAGED)
            }
        }
        val writable = info.available && (load is TagLoad.Ready || broken != null) && doc.canWrite()
        return Snapshot(info.name, info.size, load, writable, broken, saver.entryFor(key, setOf(SaveState.DONE)))
    }

    /* ----- The form ----- */

    fun type(field: TagField, text: String) {
        draft = draft.with(field, text)
    }

    /** The text of the fields read again with another code page. */
    fun fixText(how: Reread) {
        draft = draft.withAll(rereadAll(draft.values, how))
    }

    fun setCover(change: CoverChange) {
        draft = draft.withCover(change)
    }

    /** Puts the form back as the file has it. */
    fun reset() {
        val l = load
        if (l is TagLoad.Ready) draft = draftOf(l.data)
    }

    /** Makes a cover of the picture at [from] (it may be big, or of a kind that no tag holds) and puts it in the form. */
    fun pickCover(from: Uri) {
        if (coverBusy) return
        coverBusy = true
        launchGuarded {
            val r = withContext(Dispatchers.IO) { prepareCover(app, from) }
            coverBusy = false
            when (r) {
                is CoverResult.Ready -> draft = draft.withCover(CoverChange.Replace(r.cover))
                is CoverResult.TooBig -> notice = Notice(R.string.tag_cover_too_big)
                is CoverResult.Unreadable -> notice = Notice(R.string.tag_cover_unreadable)
            }
        }
    }

    /** Writes the picture that the form shows into the document the person chose. */
    fun exportCover(target: Uri) {
        val l = load as? TagLoad.Ready ?: return
        val cover = shownCover(l.data, draft) ?: return
        launchGuarded {
            val ok = withContext(Dispatchers.IO) { writeBytes(app, cover.data, target) }
            notice = Notice(if (ok) R.string.copy_saved else R.string.copy_failed)
        }
    }

    /* ----- Saving ----- */

    /**
     * Saves the form into the file. [done] is told, on the main thread, whether the file now says what the form says (true as well
     * when there was nothing to save).
     */
    fun save(done: (Boolean) -> Unit = {}) {
        val l = load as? TagLoad.Ready ?: return done(false)
        val edit = editOf(l.data, draft)
        if (edit.isEmpty()) return done(true)
        if (busy) return
        busy = true
        launchGuarded {
            // The form stays shut until the file has been read again, or what is typed in between would be put back.
            val saved = try {
                finish(withContext(Dispatchers.IO) { saver.saveInPlace(UriDocument(app, uri), key, fileName, edit, size) })
            } finally {
                busy = false
            }
            done(saved)
        }
    }

    /**
     * The save that the person asked for: straight away when the file may be changed, else it waits for the right to be given;
     * [askAccess] opens the picker that gives it.
     */
    fun requestSave(askAccess: () -> Unit) {
        if (writable) {
            save()
        } else {
            saveAfterAccess = true
            askAccess()
        }
    }

    /** What follows a save: the file is read again and the person told, or the failure is explained. True when the file says what the form says. */
    private suspend fun finish(r: SaveResult): Boolean {
        if (r is SaveResult.Failed) {
            fail(r, copy = false)
            return false
        }
        if (r is SaveResult.Saved) {
            refresh()
            notice = Notice(R.string.tag_saved, undo = r.entry != null)
        }
        return true
    }

    private fun fail(r: SaveResult.Failed, copy: Boolean) {
        val rescue = r.rescue
        if (!r.restored && rescue != null) {
            ask = TagAsk.Broken(rescue, false)
            return
        }
        val access = r.failure == SaveFailure.NOT_WRITABLE && !copy
        if (access) writable = false
        ask = TagAsk.Trouble(
            if (copy) R.string.copy_failed else R.string.tag_save_failed,
            reasonOf(r.failure),
            r.detail,
            kept = r.restored,
            access = access
        )
    }

    /** Writes the file as the form says into a new document, [target], and leaves the file as it is. */
    fun saveCopyTo(target: Uri) {
        val l = load as? TagLoad.Ready ?: return
        val edit = editOf(l.data, draft)
        if (busy) return
        busy = true
        launchGuarded {
            val r = withContext(Dispatchers.IO) {
                saver.saveCopy(UriDocument(app, uri), fileName, edit, UriDocument(app, target), size)
            }
            busy = false
            when (r) {
                is SaveResult.Failed -> fail(r, copy = true)
                else -> notice = Notice(R.string.tag_copy_saved)
            }
        }
    }

    /* ----- The right to change the file ----- */

    /** The system has no way to give the right to change this file: a song of the music tab before Android 11, which only the system itself may change. */
    fun accessUnavailable() {
        saveAfterAccess = false
        notice = Notice(R.string.tag_access_old_android)
    }

    /** The picker of the system came back with [picked] (null when it was left). */
    fun accessPicked(picked: Uri?) {
        val wanted = saveAfterAccess
        saveAfterAccess = false
        if (picked == null) return
        if (picked.toString() != key) {
            notice = Notice(R.string.tag_access_other_file)
            return
        }
        // The grant of this very pick is good for now whether or not the system agrees to keep it.
        keepWrite(app, picked)
        launchGuarded {
            val w = withContext(Dispatchers.IO) { UriDocument(app, uri).canWrite() }
            writable = w
            if (!w) notice = Notice(R.string.tag_access_denied) else if (wanted) save()
        }
    }

    /* ----- Taking a save back ----- */

    /** Takes back the last save of the file. */
    fun undoLast() {
        val e = undoable ?: return
        undo(e, false)
    }

    /** Puts the original of [e] back. [force] goes on although the file is not what the save wrote. */
    fun undo(e: UndoEntry, force: Boolean) {
        if (busy) return
        busy = true
        launchGuarded {
            val r = withContext(Dispatchers.IO) { saver.restore(e, UriDocument(app, uri), force) }
            busy = false
            when (r) {
                is RestoreResult.Restored -> {
                    refresh()
                    notice = Notice(R.string.tag_undone)
                }
                is RestoreResult.Changed -> ask = TagAsk.Changed(e)
                is RestoreResult.CopyLost -> ask = TagAsk.Trouble(R.string.tag_undo_failed, R.string.tag_undo_lost, "", kept = true, access = false)
                is RestoreResult.Failed -> {
                    val w = withContext(Dispatchers.IO) { UriDocument(app, uri).canWrite() }
                    writable = w
                    ask = TagAsk.Trouble(R.string.tag_undo_failed, if (w) R.string.tag_why_write else R.string.tag_why_not_writable, r.detail, kept = false, access = !w)
                }
            }
        }
    }

    /** Writes the copy of the original that is kept for [e] into the document the person chose. */
    fun exportOriginal(e: UndoEntry, target: Uri) {
        launchGuarded {
            val ok = withContext(Dispatchers.IO) {
                val f = saver.copyOf(e)
                f != null && writeFile(app, f, target)
            }
            notice = Notice(if (ok) R.string.copy_saved else R.string.copy_failed)
        }
    }

    /* ----- Messages ----- */

    fun dismissAsk() {
        ask = null
    }

    fun noticeShown(n: Notice) {
        if (notice === n) notice = null
    }
}

/** Writes [bytes] into the document [to], which is cut to nothing first; a half-written document is deleted. */
private fun writeBytes(c: Context, bytes: ByteArray, to: Uri): Boolean {
    val doc = UriDocument(c, to)
    return try {
        doc.openWrite().use { it.write(bytes) }
        true
    } catch (e: Exception) {
        doc.delete()
        false
    }
}

/** Writes the file [f] into the document [to], the same way. */
private fun writeFile(c: Context, f: File, to: Uri): Boolean {
    val doc = UriDocument(c, to)
    return try {
        f.inputStream().use { input -> doc.openWrite().use { out -> input.copyTo(out) } }
        true
    } catch (e: Exception) {
        doc.delete()
        false
    }
}
