package app.fileviewer

/*
 * The small choices of the music part that the settings keep by name: the tab of the app, the part of the music tab, what the player does
 * at the end of a song. Like the rest of the logic of the music part it knows nothing about Android, so the tests run it directly.
 */

/** The two tabs of the app: the files that were opened, and the music of the device. */
enum class AppTab { FILES, MUSIC }

/** The parts of the music tab. */
enum class MusicSection { SONGS, ALBUMS, ARTISTS, PLAYLISTS, FOLDERS, FAVOURITES, HISTORY }

/** What the player does when a song ends. The player has numbers of its own for these; [MusicHub] translates. */
enum class Repeat {
    OFF, ALL, ONE;

    /** What a tap on the button of the player leads to: nothing, then all songs, then this song, and round again. */
    fun next(): Repeat = when (this) {
        OFF -> ALL
        ALL -> ONE
        ONE -> OFF
    }
}

/** The constant of that name, or [fallback] when there is no such name (it was never saved, or it is from another version of the app). */
inline fun <reified T : Enum<T>> enumNamed(name: String?, fallback: T): T = enumValues<T>().firstOrNull { it.name == name } ?: fallback

/** The lengths in seconds that the person can choose to hide audio shorter than that; 0 hides nothing. */
val MIN_SECONDS_CHOICES: List<Int> = listOf(0, 15, 30, 60)

/** Audio shorter than this is hidden until the person says otherwise: voice messages and short sounds are not music. */
const val DEFAULT_MIN_SECONDS = 15

/** A saved length in seconds that cannot be right (negative, or hours) is brought back into the usual range. */
fun cleanMinSeconds(v: Int): Int = v.coerceIn(0, 600)
