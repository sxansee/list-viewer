package app.fileviewer

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * The icon of the app on the launcher. Every icon is a launcher entry of its own (an activity alias in the manifest, named by
 * [iconAliasName]) and the one that is switched on is the icon that the launcher shows. Which one is on is kept by the system, so it
 * is asked for ([current]) and not remembered by the app.
 */
object AppIcons {
    /** The component of the launcher entry with the icon of theme [id]: the aliases live in the package of the app's classes. */
    private fun component(c: Context, id: String) =
        ComponentName(c, HostActivity::class.java.name.substringBeforeLast('.') + "." + iconAliasName(id))

    /** The id of the theme whose icon is on now: the first theme when none is switched on, or when the system cannot be asked. */
    fun current(c: Context): String {
        return try {
            val pm = c.packageManager
            for (t in THEMES) {
                val on = when (pm.getComponentEnabledSetting(component(c, t.id))) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED -> true
                    // Never changed: what the manifest says, and there only the first entry is on.
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT -> t.id == DEFAULT_THEME
                    else -> false
                }
                if (on) return t.id
            }
            DEFAULT_THEME
        } catch (e: Exception) {
            DEFAULT_THEME
        }
    }

    /**
     * Switches to the icon of theme [id]. The new entry is turned on before the others are turned off, so that the app is never
     * without a launcher entry. Returns false when the system refused. Some launchers need a moment to show the change, and a few
     * close the app when the entry that started it is turned off.
     */
    fun apply(c: Context, id: String): Boolean {
        val target = themeById(id).id
        return try {
            val pm = c.packageManager
            pm.setComponentEnabledSetting(component(c, target), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP)
            for (t in THEMES) {
                if (t.id == target) continue
                pm.setComponentEnabledSetting(component(c, t.id), PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
            }
            true
        } catch (e: Exception) {
            false
        }
    }
}

/** The mark of the launcher icon (the sheet and the list, without the tile behind it) in the colours of the icon of this theme. */
fun logoMarkRes(themeId: String): Int = when (themeId) {
    "ocean" -> R.drawable.ic_logo_mark_ocean
    "aurora" -> R.drawable.ic_logo_mark_aurora
    "forest" -> R.drawable.ic_logo_mark_forest
    "sunset" -> R.drawable.ic_logo_mark_sunset
    "amber" -> R.drawable.ic_logo_mark_amber
    "berry" -> R.drawable.ic_logo_mark_berry
    "blossom" -> R.drawable.ic_logo_mark_blossom
    "graphite" -> R.drawable.ic_logo_mark_graphite
    else -> R.drawable.ic_logo_mark
}
