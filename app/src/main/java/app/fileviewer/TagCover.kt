package app.fileviewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException

/*
 * Making a cover from a picture of the gallery. The tags of a file hold JPEG and PNG, a phone has pictures of every kind and size
 * and some of them lie on their side, so what the person picks is looked at, turned upright and made smaller when needed. The
 * parts that decide anything (the size, the way up) are in TagForm.kt, where the unit tests reach them.
 */

/** The longest side, in pixels, of a cover that is put into a file: more is of no use on a phone and makes every copy of the song heavier. */
const val COVER_SIDE = 1000

/** A JPEG or PNG that is within [COVER_SIDE] and this many bytes goes in just as it is, byte for byte. */
private const val COVER_KEEP_BYTES = 1_500_000

/** A picture bigger than this is not looked at: it is no cover. */
private const val COVER_SOURCE_BYTES = 40 * 1024 * 1024

/** The quality of a picture that has to be encoded again. */
private const val COVER_QUALITY = 90

sealed class CoverResult {
    class Ready(val cover: TagCover) : CoverResult()

    /** The picture is too big to be handled. */
    object TooBig : CoverResult()

    /** The picture cannot be read: it is not one, or of a kind that this device cannot show. */
    object Unreadable : CoverResult()
}

/** The cover that the picture at [from] makes, or why it makes none. Reads and decodes: not for the main thread. */
fun prepareCover(c: Context, from: Uri): CoverResult {
    val input = try {
        c.contentResolver.openInputStream(from)
    } catch (e: Exception) {
        null
    } ?: return CoverResult.Unreadable
    val bytes = try {
        input.use { readLimited(it, COVER_SOURCE_BYTES) }
    } catch (e: IOException) {
        return CoverResult.Unreadable
    } ?: return CoverResult.TooBig
    return try {
        if (isFitAsItIs(bytes)) CoverResult.Ready(TagCover(bytes, imageMime(bytes) ?: "image/jpeg")) else recode(bytes)
    } catch (e: OutOfMemoryError) {
        CoverResult.TooBig
    } catch (e: Exception) {
        CoverResult.Unreadable
    }
}

/** True for a JPEG or PNG that needs nothing done to it, and that the system can open. */
private fun isFitAsItIs(bytes: ByteArray): Boolean {
    if (imageMime(bytes) == null || bytes.size > COVER_KEEP_BYTES) return false
    val size = imageSize(bytes) ?: return false
    if (maxOf(size.first, size.second) > COVER_SIDE || exifOrientation(bytes) != 1) return false
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    return bounds.outWidth > 0 && bounds.outHeight > 0
}

/** The picture decoded, turned upright, made small enough, put on white when it is see-through, and encoded as a JPEG. */
private fun recode(bytes: ByteArray): CoverResult {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return CoverResult.Unreadable
    // The decoder can give a half, a quarter... of the picture at much less cost; the rest of the way is scaled below.
    var step = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (step * 2) >= COVER_SIDE) step *= 2
    val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = step })
        ?: return CoverResult.Unreadable
    var bitmap: Bitmap = decoded
    val turn = exifTurn(exifOrientation(bytes))
    if (turn.first != 0 || turn.second) {
        val m = Matrix()
        if (turn.first != 0) m.postRotate(turn.first.toFloat())
        if (turn.second) m.postScale(-1f, 1f)
        val turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
        if (turned !== bitmap) bitmap.recycle()
        bitmap = turned
    }
    val fit = coverSize(bitmap.width, bitmap.height, COVER_SIDE)
    if (fit.first != bitmap.width || fit.second != bitmap.height) {
        val scaled = Bitmap.createScaledBitmap(bitmap, fit.first, fit.second, true)
        if (scaled !== bitmap) bitmap.recycle()
        bitmap = scaled
    }
    if (bitmap.hasAlpha()) {
        val flat = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(flat)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
        bitmap.recycle()
        bitmap = flat
    }
    val out = ByteArrayOutputStream()
    val ok = bitmap.compress(Bitmap.CompressFormat.JPEG, COVER_QUALITY, out)
    bitmap.recycle()
    return if (ok) CoverResult.Ready(TagCover(out.toByteArray(), "image/jpeg")) else CoverResult.Unreadable
}
