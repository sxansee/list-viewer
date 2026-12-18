package app.fileviewer

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Preferences of the app: how the list is sorted, the reading options, the playback of audio and the look of the app. They live in
 * SharedPreferences, and the properties are Compose state, so a screen that reads one is redrawn when it changes.
 */
class Settings(c: Context) {
    private val p = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** The order of the files on the home screen. */
    var sort by mutableStateOf(readSort())
        private set

    /** The size of text in documents shown as text and in web pages, in percent (100 = normal). */
    var textScale by mutableStateOf(readScale())
        private set

    /** Whether PDF pages are shown with inverted colors while the dark theme is on. */
    var darkPdf by mutableStateOf(p.getBoolean("dark_pdf", false))
        private set

    /**
     * Whether music goes on with the screen off and in front of other apps, with its controls in the notification and on
     * the lock screen. Off: it is played inside the app and stops when the app is left, as it did before.
     */
    var backgroundAudio by mutableStateOf(p.getBoolean("background_audio", true))
        private set

    /** The theme of the app: the id of one of the [THEMES]. An id that is not known (of a later version) stands for the first theme. */
    var themeId by mutableStateOf(themeById(p.getString("theme", null)).id)
        private set

    /** Whether the light colours are used, the dark ones, or whichever the system has on. */
    var themeMode by mutableStateOf(themeModeOf(p.getString("theme_mode", null)))
        private set

    /** Whether the screen of a song takes the colour of its background from the cover. */
    var coverBackground by mutableStateOf(p.getBoolean("cover_background", true))
        private set

    /** Whether the player of the music opens on the words of the song instead of the cover. */
    var playerLyrics by mutableStateOf(p.getBoolean("player_lyrics", false))
        private set

    /** The tab of the app that was open last: the files, or the music. */
    var tab by mutableStateOf(enumNamed(p.getString("tab", null), AppTab.FILES))
        private set

    /** Whether the songs of the music library are played in random order. */
    var musicShuffle by mutableStateOf(p.getBoolean("music_shuffle", false))
        private set

    /** What the player does when a song of the library ends. */
    var musicRepeat by mutableStateOf(enumNamed(p.getString("music_repeat", null), Repeat.OFF))
        private set

    /** The order of the songs in the music library. */
    var musicSort by mutableStateOf(enumNamed(p.getString("music_sort", null), SongSort.TITLE))
        private set

    /** Audio shorter than this many seconds is left out of the music library (voice messages, short sounds); 0 shows everything. */
    var musicMinSeconds by mutableStateOf(cleanMinSeconds(p.getInt("music_min_seconds", DEFAULT_MIN_SECONDS)))
        private set

    /** The part of the music tab that was open last. */
    var musicSection by mutableStateOf(enumNamed(p.getString("music_section", null), MusicSection.SONGS))
        private set

    /** True once the permission for notifications has been asked for; it is asked a single time. */
    val notificationsAsked: Boolean get() = p.getBoolean("notifications_asked", false)

    fun updateSort(v: Sort) {
        sort = v
        p.edit().putString("sort", v.name).apply()
    }

    fun updateTextScale(percent: Int) {
        val v = percent.coerceIn(MIN_TEXT, MAX_TEXT)
        textScale = v
        p.edit().putInt("text", v).apply()
    }

    fun updateDarkPdf(on: Boolean) {
        darkPdf = on
        p.edit().putBoolean("dark_pdf", on).apply()
    }

    fun updateBackgroundAudio(on: Boolean) {
        backgroundAudio = on
        p.edit().putBoolean("background_audio", on).apply()
    }

    fun updateTheme(id: String) {
        val v = themeById(id).id
        themeId = v
        p.edit().putString("theme", v).apply()
    }

    fun updateThemeMode(mode: ThemeMode) {
        themeMode = mode
        p.edit().putString("theme_mode", mode.name).apply()
    }

    fun updateCoverBackground(on: Boolean) {
        coverBackground = on
        p.edit().putBoolean("cover_background", on).apply()
    }

    fun updatePlayerLyrics(on: Boolean) {
        playerLyrics = on
        p.edit().putBoolean("player_lyrics", on).apply()
    }

    fun updateTab(v: AppTab) {
        tab = v
        p.edit().putString("tab", v.name).apply()
    }

    fun updateMusicShuffle(on: Boolean) {
        musicShuffle = on
        p.edit().putBoolean("music_shuffle", on).apply()
    }

    fun updateMusicRepeat(v: Repeat) {
        musicRepeat = v
        p.edit().putString("music_repeat", v.name).apply()
    }

    fun updateMusicSort(v: SongSort) {
        musicSort = v
        p.edit().putString("music_sort", v.name).apply()
    }

    fun updateMusicMinSeconds(seconds: Int) {
        val v = cleanMinSeconds(seconds)
        musicMinSeconds = v
        p.edit().putInt("music_min_seconds", v).apply()
    }

    fun updateMusicSection(v: MusicSection) {
        musicSection = v
        p.edit().putString("music_section", v.name).apply()
    }

    fun markNotificationsAsked() {
        p.edit().putBoolean("notifications_asked", true).apply()
    }

    private fun readSort(): Sort {
        val name = p.getString("sort", null) ?: return Sort.RECENT
        return Sort.entries.firstOrNull { it.name == name } ?: Sort.RECENT
    }

    private fun readScale(): Int = p.getInt("text", 100).coerceIn(MIN_TEXT, MAX_TEXT)

    companion object {
        const val MIN_TEXT = 80
        const val MAX_TEXT = 200
        const val STEP_TEXT = 10
    }
}
