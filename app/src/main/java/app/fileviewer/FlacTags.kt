package app.fileviewer

import java.io.File
import java.io.RandomAccessFile

/*
 * FLAC tags: a FLAC file starts with the marker "fLaC" and a row of metadata blocks (the stream info, the Vorbis comments, the
 * pictures, padding, the seek table and others) before the sound. Only the comment block and the picture blocks are changed; every
 * other block is written back as it was. The seek table and the cue sheet count from the first frame of sound, so they stay right
 * when the blocks in front change their size.
 *
 * Some programs put an ID3v2 tag in front of the marker. It is kept in step with the blocks: when the blocks say nothing the editor
 * shows what the tag says, and a change is made in both, so that no player is left looking at the old text.
 */

private const val STREAMINFO = 0
private const val PADDING = 1
private const val COMMENT = 4
private const val PICTURE = 6

/** More blocks than this are not a FLAC file's metadata but a stream read the wrong way. */
private const val MAX_BLOCKS = 2048

private class FlacBlock(val type: Int, var data: ByteArray)

/** The start of a file: the ID3 tag that may be in front, where the marker is, the metadata blocks and where the sound begins. */
private class FlacHead(val id3: Id3Found?, val markerAt: Long, val blocks: MutableList<FlacBlock>, val audioStart: Long)

private fun readFlacHead(f: RandomAccessFile): FlacHead {
    val id3 = readLeadingId3(f)
    val markerAt = id3?.end ?: 0L
    val marker = readUpTo(f, markerAt, 4)
    if (marker.size < 4 || marker.ascii(0, 4) != "fLaC") throw TagException(TagProblem.NOT_AUDIO, "no FLAC marker")
    var pos = markerAt + 4
    var total = 0L
    val blocks = ArrayList<FlacBlock>()
    while (true) {
        val h = readExactly(f, pos, 4)
        val last = (u8(h, 0) and 0x80) != 0
        val type = u8(h, 0) and 0x7F
        val length = (u8(h, 1) shl 16) or (u8(h, 2) shl 8) or u8(h, 3)
        if (type == 127) throw TagException(TagProblem.DAMAGED, "a metadata block of an invalid kind")
        if (blocks.size >= MAX_BLOCKS) throw TagException(TagProblem.DAMAGED, "too many metadata blocks")
        total += length
        if (total > MAX_TAG_BYTES) throw TagException(TagProblem.TOO_BIG, "the metadata is too big")
        pos += 4
        blocks.add(FlacBlock(type, readExactly(f, pos, length)))
        pos += length
        if (last) break
    }
    if (blocks[0].type != STREAMINFO || blocks[0].data.size != 34) throw TagException(TagProblem.DAMAGED, "the stream info is not first")
    return FlacHead(id3, markerAt, blocks, pos)
}

/** The index of the block whose picture is shown as the cover: the front cover, else a picture of no kind, else the first. */
private fun coverBlock(blocks: List<FlacBlock>): Int {
    var firstOther = -1
    var first = -1
    for ((i, b) in blocks.withIndex()) {
        if (b.type != PICTURE) continue
        val p = parseFlacPicture(b.data) ?: continue
        if (imageMime(p.data) == null) continue
        if (first < 0) first = i
        if (p.type == 3) return i
        if (p.type == 0 && firstOther < 0) firstOther = i
    }
    return if (firstOther >= 0) firstOther else first
}

private fun coverOf(b: FlacBlock): TagCover? {
    val p = parseFlacPicture(b.data) ?: return null
    val mime = imageMime(p.data) ?: return null
    return TagCover(p.data, mime)
}

private fun pictureType(b: FlacBlock): Int? = if (b.type == PICTURE) parseFlacPicture(b.data)?.type else null

private fun commentsOf(blocks: List<FlacBlock>): VorbisComments? {
    val b = blocks.firstOrNull { it.type == COMMENT } ?: return null
    return parseVorbisComments(b.data, 0, b.data.size)
}

/** Where a new picture goes into the row: in front of the padding, else at the end. */
private fun pictureSlot(blocks: List<FlacBlock>): Int {
    val padding = blocks.indexOfFirst { it.type == PADDING }
    return if (padding < 0) blocks.size else padding
}

private fun blockBytes(blocks: List<FlacBlock>): ByteArray {
    val out = Buf()
    for ((i, b) in blocks.withIndex()) {
        if (b.data.size > 0xFFFFFF) throw TagException(TagProblem.TOO_BIG, "a metadata block would be too big (a FLAC block holds at most 16 MB)")
        out.u8((if (i == blocks.size - 1) 0x80 else 0) or b.type)
        out.u8(b.data.size shr 16).u8(b.data.size shr 8).u8(b.data.size)
        out.bytes(b.data)
    }
    if (out.size > MAX_TAG_BYTES) throw TagException(TagProblem.TOO_BIG, "the metadata would be too big")
    return out.toByteArray()
}

internal object FlacCodec : TagCodec {
    override fun read(file: File): TagData = RandomAccessFile(file, "r").use { f ->
        val head = readFlacHead(f)
        val id3 = head.id3?.tag
        val comments = commentsOf(head.blocks)
        var fields: Map<TagField, String> = if (comments != null) vorbisFields(comments) else emptyMap()
        val ci = coverBlock(head.blocks)
        var cover = if (ci >= 0) coverOf(head.blocks[ci]) else null
        // What the blocks do not say may still be in an ID3 tag in front of them.
        if (id3 != null) {
            if (fields.isEmpty()) fields = id3Fields(id3)
            if (cover == null) cover = id3Cover(id3)
        }
        TagData(AudioFormat.FLAC, fields, cover)
    }

    override fun write(source: File, target: File, edit: TagEdit) {
        rewrite(source, target) { src, out ->
            val head = readFlacHead(src)
            val blocks = head.blocks
            val id3 = head.id3?.tag
            if (!edit.isEmpty()) {
                val commentAt = blocks.indexOfFirst { it.type == COMMENT }
                val parsed = commentsOf(blocks)
                val comments = parsed ?: VorbisComments("List".toByteArray(UTF8), ArrayList())
                val before = if (parsed != null) buildVorbisComments(parsed, framingBit = false) else null
                var commentsChanged = false
                if (id3 != null) {
                    // What the editor showed from the ID3 tag becomes part of the blocks, so that changing one field loses no other.
                    if (vorbisFields(comments).isEmpty()) {
                        val old = id3Fields(id3)
                        if (old.isNotEmpty()) {
                            vorbisApply(comments, old)
                            commentsChanged = true
                        }
                    }
                    if (coverBlock(blocks) < 0) {
                        id3Cover(id3)?.let { blocks.add(pictureSlot(blocks), FlacBlock(PICTURE, buildFlacPicture(3, it.mime, it.data))) }
                    }
                }
                if (edit.fields.isNotEmpty()) {
                    vorbisApply(comments, edit.fields)
                    commentsChanged = true
                }
                if (commentsChanged) {
                    val bytes = buildVorbisComments(comments, framingBit = false)
                    if (commentAt >= 0) {
                        // A block whose content stays the same is not touched (what follows the comments in it stays too).
                        if (!bytes.contentEquals(before)) blocks[commentAt].data = bytes
                    } else if (comments.lines.isNotEmpty()) {
                        // The comments go right behind the stream info.
                        blocks.add(1, FlacBlock(COMMENT, bytes))
                    }
                }
                when (val c = edit.cover) {
                    is CoverChange.Keep -> {}
                    is CoverChange.Remove -> {
                        val shown = blocks.getOrNull(coverBlock(blocks))
                        // The picture that shows and the front covers go; what is left (a back cover, say) is not what the editor calls the cover.
                        blocks.removeAll { b -> b.type == PICTURE && (b === shown || pictureType(b).let { it == 3 || it == 0 }) }
                    }
                    is CoverChange.Replace -> {
                        val shown = blocks.getOrNull(coverBlock(blocks))
                        val fresh = FlacBlock(PICTURE, buildFlacPicture(3, c.cover.mime, c.cover.data))
                        // The new picture takes the place of the old one; the front covers that are still there would compete with it.
                        val at = if (shown != null) blocks.indexOf(shown) else pictureSlot(blocks)
                        val keep = ArrayList<FlacBlock>()
                        for ((i, b) in blocks.withIndex()) {
                            if (i == at) keep.add(fresh)
                            val goes = b.type == PICTURE && (b === shown || pictureType(b).let { it == 3 || it == 0 })
                            if (!goes) keep.add(b)
                        }
                        if (at >= blocks.size) keep.add(fresh)
                        blocks.clear()
                        blocks.addAll(keep)
                    }
                }
            }
            if (id3 != null) {
                if (edit.isEmpty()) {
                    copyRange(src, 0L, head.markerAt, out)
                } else {
                    id3Apply(id3, edit)
                    if (id3.frames.isNotEmpty()) out.write(buildId3(id3))
                }
            }
            out.write(nameBytes("fLaC"))
            out.write(if (edit.isEmpty()) blockBytesOf(src, head) else blockBytes(blocks))
            copyRange(src, head.audioStart, src.length(), out)
        }
    }

    /** The sound: the stream info (it holds the MD5 of the decoded sound) and everything from the first frame on. */
    override fun digest(file: File): String = RandomAccessFile(file, "r").use { f ->
        val head = readFlacHead(f)
        // The stream info is the first block: its header is four bytes behind the marker.
        val info = head.markerAt + 8L
        digestRanges(f, listOf(longArrayOf(info, info + 34L), longArrayOf(head.audioStart, f.length())))
    }

    /** The blocks exactly as they stand in [src]: nothing was changed. */
    private fun blockBytesOf(src: RandomAccessFile, head: FlacHead): ByteArray =
        readExactly(src, head.markerAt + 4L, (head.audioStart - head.markerAt - 4L).toInt())
}
