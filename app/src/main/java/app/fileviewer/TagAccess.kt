package app.fileviewer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContract
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/*
 * The part of the tag editor that talks to Android: a document of the device as a [TagDocument], the folder where the copies
 * for the undo are kept, the player of the system as a second opinion on a new file, and the picker that gives List the right
 * to change a file. Everything that decides anything is in TagSaver.kt and TagForm.kt, where the unit tests reach it.
 */

/** A document of the storage access framework (or a plain file) as the file that is edited. */
class UriDocument(private val c: Context, private val uri: Uri) : TagDocument {
    override fun openRead(): InputStream = c.contentResolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())

    override fun canWrite(): Boolean {
        if (uri.scheme == "file") return File(uri.path ?: "").canWrite()
        // A grant that says "write" is enough. Providers that give no grants (the files of the app itself, some file managers)
        // are asked by opening the document for both reading and writing, which changes nothing.
        val granted = try {
            c.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
        } catch (e: Exception) {
            false
        }
        if (granted) return true
        return try {
            val pfd = c.contentResolver.openFileDescriptor(uri, "rw")
            pfd?.close()
            pfd != null
        } catch (e: Exception) {
            false
        }
    }

    override fun openWrite(): OutputStream {
        if (uri.scheme == "file") return SyncingOutput(FileOutputStream(File(uri.path ?: "")))
        // A descriptor lets the data be forced to the disk before the document is closed; not every provider hands one out for
        // writing, and then the plain stream is used.
        val pfd = try {
            c.contentResolver.openFileDescriptor(uri, "rwt")
        } catch (e: Exception) {
            null
        }
        if (pfd != null) return SyncingOutput(ParcelFileDescriptor.AutoCloseOutputStream(pfd))
        return c.contentResolver.openOutputStream(uri, "wt") ?: throw FileNotFoundException(uri.toString())
    }

    override fun delete(): Boolean {
        return try {
            if (uri.scheme == "file") File(uri.path ?: "").delete() else DocumentsContract.deleteDocument(c.contentResolver, uri)
        } catch (e: Exception) {
            false
        }
    }
}

/** Writes to [out]; closing it first makes the system put the data on the disk (a pipe or a socket cannot, and that is no failure). */
private class SyncingOutput(private val out: FileOutputStream) : OutputStream() {
    override fun write(b: Int) = out.write(b)

    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)

    override fun flush() = out.flush()

    override fun close() {
        try {
            out.flush()
            try {
                out.fd.sync()
            } catch (e: IOException) {
                // The document is not a plain file: nothing to force.
            }
        } finally {
            out.close()
        }
    }
}

/** The saver of the app: the copies for the undo live in the private storage that the system never backs up. */
fun tagSaver(c: Context): TagSaver {
    val dir = File(c.noBackupFilesDir, "tag-undo")
    return TagSaver(dir, freeSpace = { c.noBackupFilesDir.usableSpace }, probe = { audioLength(it) })
}

/** How long the player of the system finds the recording in [f], in milliseconds; null when it cannot tell. */
private fun audioLength(f: File): Long? {
    val r = MediaMetadataRetriever()
    return try {
        r.setDataSource(f.path)
        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
    } catch (e: Exception) {
        null
    } finally {
        try {
            r.release()
        } catch (e: Exception) {
            // Nothing more to give back.
        }
    }
}

/** True when [f] can be read at any place (a pipe cannot). */
private fun seekable(f: File): Boolean = try {
    RandomAccessFile(f, "r").use { it.length() > 0L && run { it.seek(it.length() - 1L); true } }
} catch (e: IOException) {
    false
}

/**
 * Runs [body] with a file that holds what the document holds: the document itself when the system lets it be opened as a file
 * (that is quick even for a book of many hours), otherwise a copy in the cache that is deleted afterwards. [body] reads
 * the file and must not keep it.
 */
fun <T> withLocalFile(c: Context, u: Uri, body: (File) -> T): T {
    if (u.scheme == "file") return body(File(u.path ?: ""))
    val pfd = try {
        c.contentResolver.openFileDescriptor(u, "r")
    } catch (e: Exception) {
        null
    }
    if (pfd != null) {
        try {
            val f = File("/proc/self/fd/" + pfd.fd)
            if (seekable(f)) return body(f)
        } finally {
            try {
                pfd.close()
            } catch (e: IOException) {
                // Closed already.
            }
        }
    }
    val dir = File(c.cacheDir, "tag-read")
    dir.mkdirs()
    val copy = File(dir, "r" + System.nanoTime())
    try {
        (c.contentResolver.openInputStream(u) ?: throw FileNotFoundException(u.toString())).use { input ->
            FileOutputStream(copy).use { out -> input.copyTo(out) }
        }
        return body(copy)
    } finally {
        copy.delete()
    }
}

/** Removes what an earlier run left in the cache for reading (the app was stopped while it read). */
fun clearTagReadCache(c: Context) {
    File(c.cacheDir, "tag-read").listFiles()?.forEach { it.delete() }
}

/**
 * The picker of the system that grants the right to change the file that is chosen, and keeps that right: List asks for it when a
 * file is to get new tags and only had the right to read it. [input] is the file that is wanted; the picker opens at its folder.
 */
class OpenDocumentToChange : ActivityResultContract<Uri?, Uri?>() {
    override fun createIntent(context: Context, input: Uri?): Intent {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
            .addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        if (input != null && Build.VERSION.SDK_INT >= 26) i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, input)
        return i
    }

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = if (resultCode == Activity.RESULT_OK) intent?.data else null
}

/** Asks for a lasting right to read and change a document. True when the system gave it. */
fun keepWrite(c: Context, u: Uri): Boolean {
    return try {
        c.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        true
    } catch (e: Exception) {
        false
    }
}
