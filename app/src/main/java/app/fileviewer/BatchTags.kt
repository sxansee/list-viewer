package app.fileviewer

/*
 * The tags of several files at once. The screen shows each field once: what all the files agree on is shown as it is, what they do not is shown as "different".
 * Only what the person touches is written, and it is written to every file; whatever else a file has stays exactly as it was. For every file [batchEditOf] makes
 * the smallest [TagEdit], with the same care that the editor of one file takes ([editOf]). Nothing here knows about Android, so the unit tests run it directly.
 */

/**
 * The fields that the screen of several files offers. The title is not one of them (the same title for many songs is almost never what is meant, and
 * a slip would spoil all of them), and neither are the words of the song, which are different for every song.
 */
val BATCH_FIELDS: List<TagField> = listOf(
    TagField.ARTIST, TagField.ALBUM_ARTIST, TagField.ALBUM, TagField.YEAR, TagField.GENRE, TagField.COMPOSER,
    TagField.DISC, TagField.DISC_TOTAL, TagField.TRACK_TOTAL, TagField.COMMENT
)

/** One file of the batch as the screen knows it: what it holds (the pictures are not kept, only whether it has one). [key] says which file it is. */
class BatchFile(val key: String, val name: String, val format: AudioFormat, val fields: Map<TagField, String>, val hasCover: Boolean)

/** What the files say of one field. */
sealed class BatchValue {
    /** Every file that can hold the field has this text (it may be empty). */
    class Same(val text: String) : BatchValue()

    /** The files differ. */
    object Mixed : BatchValue()
}

/** What the [files] say of each field of [BATCH_FIELDS] that at least one of them can hold; a file that cannot hold a field does not count for it. */
fun batchView(files: List<BatchFile>): Map<TagField, BatchValue> {
    val out = LinkedHashMap<TagField, BatchValue>()
    for (f in BATCH_FIELDS) {
        var seen: String? = null
        var mixed = false
        var any = false
        for (file in files) {
            if (f !in supportedFields(file.format)) continue
            val text = cleanFieldText(f, file.fields[f] ?: "")
            if (!any) {
                any = true
                seen = text
            } else if (text != seen) {
                mixed = true
            }
        }
        if (any) out[f] = if (mixed) BatchValue.Mixed else BatchValue.Same(seen ?: "")
    }
    return out
}

/** The files that have a cover, and how many there are: the screen tells whether a cover is shared by all, by some or by none. */
fun coverCount(files: List<BatchFile>): Int = files.count { it.hasCover }

/**
 * What the person asked for. [typed] holds the fields that were touched with the text they were given (an empty text takes the field away from every file);
 * the others are not written. [number] numbers the files from [numberFrom] in the order of the list, and with [numberTotal] also writes the highest number as the
 * number of tracks. [cover] is what happens to the pictures.
 */
data class BatchDraft(
    val typed: Map<TagField, String> = emptyMap(),
    val cover: CoverChange = CoverChange.Keep,
    val number: Boolean = false,
    val numberFrom: Int = 1,
    val numberTotal: Boolean = false
) {
    /** True when nothing was asked for. */
    val isEmpty: Boolean get() = typed.isEmpty() && cover is CoverChange.Keep && !number

    /**
     * The field now says [text]. A field that showed "different" and is emptied again goes back to being untouched (nobody means to wipe the field of every
     * file by deleting what they just typed); [clear] is what wipes it.
     */
    fun with(field: TagField, text: String, shown: BatchValue?): BatchDraft =
        if (shown is BatchValue.Mixed && text.isEmpty()) copy(typed = typed - field) else copy(typed = typed + (field to text))

    /** The field is taken away from every file. */
    fun clear(field: TagField): BatchDraft = copy(typed = typed + (field to ""))

    /** The field is left as the files have it. */
    fun untouch(field: TagField): BatchDraft = copy(typed = typed - field)
}

/** The number of the file at [index] when the files are numbered from [from]. */
fun batchTrackOf(index: Int, from: Int): Int = (from + index).coerceIn(0, 99_999)

/** The smallest change that does what [draft] asks to [file], which is at [index] of [count] files; empty when the file would stay as it is. */
fun batchEditOf(file: BatchFile, draft: BatchDraft, index: Int, count: Int): TagEdit {
    val shown = supportedFields(file.format)
    val values = LinkedHashMap<TagField, String>()
    for (f in TagField.entries) if (f in shown) values[f] = file.fields[f] ?: ""
    for ((f, text) in draft.typed) if (f in shown) values[f] = text
    if (draft.number && TagField.TRACK in shown) {
        values[TagField.TRACK] = batchTrackOf(index, draft.numberFrom).toString()
        if (draft.numberTotal && TagField.TRACK_TOTAL in shown) {
            values[TagField.TRACK_TOTAL] = batchTrackOf(count - 1, draft.numberFrom).toString()
        }
    }
    // The pictures are not kept, so the file is described with an empty stand-in for its cover: enough for the checks that ask only whether there is one.
    val original = TagData(file.format, file.fields, if (file.hasCover) TagCover(ByteArray(0), "image/jpeg") else null)
    return editOf(original, TagDraft(values, draft.cover))
}

/** How many of the [files] would change. */
fun batchChangeCount(files: List<BatchFile>, draft: BatchDraft): Int {
    if (draft.isEmpty) return 0
    var n = 0
    for ((i, f) in files.withIndex()) if (!batchEditOf(f, draft, i, files.size).isEmpty()) n++
    return n
}
