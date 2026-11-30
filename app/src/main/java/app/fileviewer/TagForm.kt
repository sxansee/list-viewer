package app.fileviewer

/*
 * What the tag editor shows and what it makes of it. Nothing here knows about Android, so the unit tests run it directly.
 * The screen holds a [TagDraft], the text of every field as it stands in the form and what is to happen to the cover;
 * [editOf] turns it into the smallest [TagEdit] that makes the file say the same, which is what the engine writes.
 */

/** The text of every field as the person has it on the screen, and what is to happen to the cover. */
class TagDraft(val values: Map<TagField, String>, val cover: CoverChange = CoverChange.Keep) {
    fun text(field: TagField): String = values[field] ?: ""

    fun with(field: TagField, text: String): TagDraft = TagDraft(values + (field to text), cover)

    /** Several fields at once (the repair of a text that was read with the wrong code page). */
    fun withAll(texts: Map<TagField, String>): TagDraft = TagDraft(values + texts, cover)

    fun withCover(change: CoverChange): TagDraft = TagDraft(values, change)
}

/** The form for what [data] carries: a field the format cannot hold is not in it. */
fun draftOf(data: TagData): TagDraft {
    val shown = supportedFields(data.format)
    val values = LinkedHashMap<TagField, String>()
    for (f in TagField.entries) if (f in shown) values[f] = data.text(f)
    return TagDraft(values)
}

private val NUMBER_AND_TOTAL = listOf(TagField.TRACK to TagField.TRACK_TOTAL, TagField.DISC to TagField.DISC_TOTAL)

/** True when both pictures are the same bytes. */
private fun sameCover(a: TagCover?, b: TagCover?): Boolean =
    (a == null && b == null) || (a != null && b != null && a.data.contentEquals(b.data))

/**
 * What has to be written so that the file says what [draft] says. A field whose text is the same as in the file (once it is
 * cleaned the way the engine cleans it) is left out, so what the person did not touch stays exactly as it was. A picture that
 * is the one the file already has is not replaced.
 */
fun editOf(original: TagData, draft: TagDraft): TagEdit {
    val changed = LinkedHashMap<TagField, String>()
    for (f in supportedFields(original.format)) {
        val now = cleanFieldText(f, draft.text(f))
        if (now != cleanFieldText(f, original.text(f))) changed[f] = now
    }
    for ((number, total) in NUMBER_AND_TOTAL) {
        if (number !in supportedFields(original.format) || total !in supportedFields(original.format)) continue
        val numberNow = cleanFieldText(number, draft.text(number))
        if (numberNow.isNotEmpty()) continue
        val totalBefore = cleanFieldText(total, original.text(total))
        if (numberNow != cleanFieldText(number, original.text(number))) {
            // The number was taken away: the total goes with it.
            if (totalBefore.isNotEmpty()) changed[total] = "" else changed.remove(total)
        } else if (original.format == AudioFormat.MP3 && totalBefore.isEmpty()) {
            // A tag of ID3 has no place for a total without the number it belongs to.
            changed.remove(total)
        }
    }
    var cover = draft.cover
    if (!supportsCover(original.format)) {
        cover = CoverChange.Keep
    } else if (cover is CoverChange.Replace && sameCover(cover.cover, original.cover)) {
        cover = CoverChange.Keep
    } else if (cover is CoverChange.Remove && original.cover == null) {
        cover = CoverChange.Keep
    }
    return TagEdit(changed, cover)
}

/** Whether saving the form would change the file. */
fun isChanged(original: TagData, draft: TagDraft): Boolean = !editOf(original, draft).isEmpty()

/** The picture the form stands for: the one that is to be put in, the one the file has, or none when it is to be taken away. */
fun shownCover(original: TagData, draft: TagDraft): TagCover? = when (val c = draft.cover) {
    is CoverChange.Replace -> c.cover
    is CoverChange.Remove -> null
    else -> original.cover
}

/** What is not quite right in the form (a note next to the field), or null. Nothing here stops the saving: it is only advice. */
enum class FieldNote { YEAR_SHAPE }

private val YEAR_SHAPES = Regex("""\d{4}(-\d{2}(-\d{2})?)?""")

fun noteFor(field: TagField, text: String): FieldNote? {
    if (field == TagField.YEAR && text.isNotBlank() && !YEAR_SHAPES.matches(text.trim())) return FieldNote.YEAR_SHAPE
    return null
}

/** The genres from the common list that start like [typed] (or contain it), at most [limit]; none for an empty text or a genre that is already complete. */
fun genreSuggestions(typed: String, limit: Int = 6): List<String> {
    val t = typed.trim()
    if (t.isEmpty()) return emptyList()
    val starts = COMMON_GENRES.filter { it.startsWith(t, ignoreCase = true) }
    val contains = COMMON_GENRES.filter { !it.startsWith(t, ignoreCase = true) && it.contains(t, ignoreCase = true) }
    return (starts + contains).filter { !it.equals(t, ignoreCase = true) }.take(limit)
}

/**
 * The size an image gets when it becomes a cover: the longer side is at most [maxSide] pixels, the shape is kept. An image that
 * is small enough keeps its size (nothing is made bigger).
 */
fun coverSize(width: Int, height: Int, maxSide: Int): Pair<Int, Int> {
    if (width <= 0 || height <= 0) return Pair(maxOf(width, 1), maxOf(height, 1))
    val longest = maxOf(width, height)
    if (longest <= maxSide) return Pair(width, height)
    val scale = maxSide.toDouble() / longest
    return Pair(maxOf(1, Math.round(width * scale).toInt()), maxOf(1, Math.round(height * scale).toInt()))
}

/**
 * Which way up a JPEG is meant to be seen, from the EXIF block that cameras put in it: 1 (as it is) to 8, as the EXIF standard numbers
 * them. 1 too for a picture without such a block and for one whose block cannot be read; nothing here ever throws.
 */
fun exifOrientation(jpeg: ByteArray): Int {
    if (imageMime(jpeg) != "image/jpeg") return 1
    var i = 2
    while (i + 4 <= jpeg.size) {
        if (u8(jpeg, i) != 0xFF) return 1
        val marker = u8(jpeg, i + 1)
        if (marker == 0xFF) {
            i++
            continue
        }
        if (marker == 0x01 || marker in 0xD0..0xD8) {
            i += 2
            continue
        }
        // The picture itself (or its end) comes before any block that was not seen: there is none.
        if (marker == 0xDA || marker == 0xD9) return 1
        val length = be16(jpeg, i + 2)
        if (length < 2 || i + 2 + length > jpeg.size) return 1
        if (marker == 0xE1 && length >= 16 && jpeg.ascii(i + 4, 4) == "Exif" && u8(jpeg, i + 8) == 0 && u8(jpeg, i + 9) == 0) {
            return tiffOrientation(jpeg, i + 10, i + 2 + length)
        }
        i += 2 + length
    }
    return 1
}

/** The orientation in the TIFF structure that starts at [base] and ends at [end]; 1 when it has none or is damaged. */
private fun tiffOrientation(b: ByteArray, base: Int, end: Int): Int {
    if (end - base < 8) return 1
    val little = when (b.ascii(base, 2)) {
        "II" -> true
        "MM" -> false
        else -> return 1
    }
    fun u16(at: Int): Int = if (little) le16(b, at) else be16(b, at)
    if (u16(base + 2) != 42) return 1
    val offset = if (little) le32(b, base + 4) else be32(b, base + 4)
    if (offset < 8L || offset > (end - base - 2).toLong()) return 1
    val first = base + offset.toInt()
    val count = u16(first)
    for (n in 0 until count) {
        val entry = first + 2 + n * 12
        if (entry + 12 > end) return 1
        if (u16(entry) != 0x0112) continue
        // The value is one SHORT; it stands in the first two bytes of the field that holds it.
        if (u16(entry + 2) != 3 || (if (little) le32(b, entry + 4) else be32(b, entry + 4)) != 1L) return 1
        val v = u16(entry + 8)
        return if (v in 1..8) v else 1
    }
    return 1
}

/**
 * What it takes to turn a picture of the given EXIF orientation upright: a turn clockwise by 0, 90, 180 or 270 degrees, and then, when
 * the second value is true, a mirror image (left and right swapped).
 */
fun exifTurn(orientation: Int): Pair<Int, Boolean> = when (orientation) {
    2 -> Pair(0, true)
    3 -> Pair(180, false)
    4 -> Pair(180, true)
    5 -> Pair(90, true)
    6 -> Pair(90, false)
    7 -> Pair(270, true)
    8 -> Pair(270, false)
    else -> Pair(0, false)
}
