package app.fileviewer

private var lastSongId = 0L

/** A song for the tests: only what a test cares about is given, the rest is filled in. Every song gets a number of its own. */
fun song(
    title: String,
    artist: String? = null,
    album: String? = null,
    albumArtist: String? = null,
    albumId: Long = 0L,
    track: Int = 0,
    disc: Int = 1,
    durationMs: Long = 180_000L,
    added: Long = 0L,
    year: Int = 0,
    folder: String = "Music/",
    volume: String = PRIMARY_VOLUME,
    fileName: String = "$title.mp3"
): Song {
    lastSongId += 1L
    val id = lastSongId
    return Song(
        id = id,
        uri = "content://media/external/audio/media/$id",
        title = title,
        artist = artist,
        album = album,
        albumArtist = albumArtist,
        albumId = albumId,
        durationMs = durationMs,
        track = track,
        disc = disc,
        year = year,
        size = durationMs * 16L,
        added = added,
        volume = volume,
        folder = folder,
        fileName = fileName,
        mime = "audio/mpeg"
    )
}
