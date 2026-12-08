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
