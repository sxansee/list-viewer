package app.fileviewer

import android.graphics.drawable.ColorDrawable
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

// The colours come from ThemeCatalog.kt (nine themes, each with a light and a dark scheme); the first theme is the teal of the
// launcher icon, with the colours the app has always had. The window colours in res/values*/colors.xml and the page colours
// in assets/viewer.html use the same background values as that theme, so nothing flashes while a screen loads.

/** Whether the dark colours are on: that is the mode the person chose in the settings, which need not be the mode of the system. */
val LocalDark = staticCompositionLocalOf { false }

/** The theme that is on. */
val LocalTheme = staticCompositionLocalOf { THEMES[0] }

private fun color(v: Int) = Color(v)

/** The colour scheme of Material 3 with the colours of these [Roles]. */
private fun Roles.toColorScheme(dark: Boolean): ColorScheme {
    val r = this
    return if (dark) {
        darkColorScheme(
            primary = color(r.primary), onPrimary = color(r.onPrimary),
            primaryContainer = color(r.primaryContainer), onPrimaryContainer = color(r.onPrimaryContainer),
            inversePrimary = color(r.inversePrimary),
            secondary = color(r.secondary), onSecondary = color(r.onSecondary),
            secondaryContainer = color(r.secondaryContainer), onSecondaryContainer = color(r.onSecondaryContainer),
            tertiary = color(r.tertiary), onTertiary = color(r.onTertiary),
            tertiaryContainer = color(r.tertiaryContainer), onTertiaryContainer = color(r.onTertiaryContainer),
            background = color(r.background), onBackground = color(r.onBackground),
            surface = color(r.surface), onSurface = color(r.onSurface),
            surfaceVariant = color(r.surfaceVariant), onSurfaceVariant = color(r.onSurfaceVariant),
            inverseSurface = color(r.inverseSurface), inverseOnSurface = color(r.inverseOnSurface),
            error = color(r.error), onError = color(r.onError),
            errorContainer = color(r.errorContainer), onErrorContainer = color(r.onErrorContainer),
            outline = color(r.outline), outlineVariant = color(r.outlineVariant),
            surfaceBright = color(r.surfaceBright), surfaceDim = color(r.surfaceDim),
            surfaceContainerLowest = color(r.surfaceContainerLowest), surfaceContainerLow = color(r.surfaceContainerLow),
            surfaceContainer = color(r.surfaceContainer), surfaceContainerHigh = color(r.surfaceContainerHigh),
            surfaceContainerHighest = color(r.surfaceContainerHighest)
        )
    } else {
        lightColorScheme(
            primary = color(r.primary), onPrimary = color(r.onPrimary),
            primaryContainer = color(r.primaryContainer), onPrimaryContainer = color(r.onPrimaryContainer),
            inversePrimary = color(r.inversePrimary),
            secondary = color(r.secondary), onSecondary = color(r.onSecondary),
            secondaryContainer = color(r.secondaryContainer), onSecondaryContainer = color(r.onSecondaryContainer),
            tertiary = color(r.tertiary), onTertiary = color(r.onTertiary),
            tertiaryContainer = color(r.tertiaryContainer), onTertiaryContainer = color(r.onTertiaryContainer),
            background = color(r.background), onBackground = color(r.onBackground),
            surface = color(r.surface), onSurface = color(r.onSurface),
            surfaceVariant = color(r.surfaceVariant), onSurfaceVariant = color(r.onSurfaceVariant),
            inverseSurface = color(r.inverseSurface), inverseOnSurface = color(r.inverseOnSurface),
            error = color(r.error), onError = color(r.onError),
            errorContainer = color(r.errorContainer), onErrorContainer = color(r.onErrorContainer),
            outline = color(r.outline), outlineVariant = color(r.outlineVariant),
            surfaceBright = color(r.surfaceBright), surfaceDim = color(r.surfaceDim),
            surfaceContainerLowest = color(r.surfaceContainerLowest), surfaceContainerLow = color(r.surfaceContainerLow),
            surfaceContainer = color(r.surfaceContainer), surfaceContainerHigh = color(r.surfaceContainerHigh),
            surfaceContainerHighest = color(r.surfaceContainerHighest)
        )
    }
}

/** The scrims of the navigation bar (when it has buttons) in the light and in the dark mode: the ones that the system uses by default. */
private val LIGHT_SCRIM = android.graphics.Color.argb(0xE6, 0xFF, 0xFF, 0xFF)
private val DARK_SCRIM = android.graphics.Color.argb(0x80, 0x1B, 0x1B, 0x1B)

/**
 * Draws behind the system bars (so the wash of a screen runs up under the status bar), gives their icons the colour that
 * suits [dark] (the dark mode of the app, not of the system) and paints the window itself with [background].
 */
fun ComponentActivity.styleWindow(dark: Boolean, background: Int) {
    enableEdgeToEdge(
        statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark },
        navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { dark }
    )
    window.setBackgroundDrawable(ColorDrawable(background))
}

/** The theme and the mode that [Settings] say are on: the dark colours are used when the mode is dark, or the system's when it is "system". */
@Composable
fun AppTheme(settings: Settings, content: @Composable () -> Unit) {
    val dark = isDarkMode(settings.themeMode, isSystemInDarkTheme())
    val theme = themeById(settings.themeId)
    val roles = remember(theme, dark) { theme.roles(dark) }
    val scheme = remember(roles, dark) { roles.toColorScheme(dark) }
    val activity = LocalContext.current as? ComponentActivity
    DisposableEffect(activity, dark, roles) {
        activity?.styleWindow(dark, roles.background)
        onDispose { }
    }
    CompositionLocalProvider(LocalDark provides dark, LocalTheme provides theme) {
        MaterialTheme(
            colorScheme = scheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content
        )
    }
}

/** Colour of list cards: white in light mode, a slightly lifted surface in dark mode. */
@Composable
fun cardColor(): Color =
    if (LocalDark.current) MaterialTheme.colorScheme.surfaceContainer
    else MaterialTheme.colorScheme.surfaceContainerLowest

/** The gradient of the theme that is on, from the upper left to the lower right of whatever is painted with it (the tile of the logo). */
@Composable
fun themeGradient(theme: ThemeDef = LocalTheme.current): Brush =
    remember(theme) { Brush.linearGradient(theme.gradient.map { Color(it) }) }

/**
 * The wash of a screen as a brush: the colour of [wash] at the top (it is held behind the top bar, so that the bar has the same colour when it
 * is pulled up over the list), fading into the background colour lower down.
 */
fun washBrush(wash: Wash): Brush = washBrush(Color(wash.top), Color(wash.bottom))

/** The wash of a screen from its two colours (the top one may be in the middle of a fade from one wash to another). */
fun washBrush(top: Color, bottom: Color): Brush = Brush.verticalGradient(
    0f to top,
    0.16f to top,
    0.7f to bottom,
    1f to bottom
)

/** The wash of the theme that is on. */
@Composable
fun themeWash(): Wash {
    val theme = LocalTheme.current
    val dark = LocalDark.current
    return remember(theme, dark) { theme.wash(dark) }
}

/** Paints the soft wash of a screen behind it; the theme's own unless [wash] is given (a song's cover has one of its own). */
@Composable
fun Modifier.washBackground(wash: Wash = themeWash()): Modifier = this.background(remember(wash) { washBrush(wash) })

/**
 * Paints the wash of a screen behind it, and fades from one wash to another when [wash] changes (a song with another cover). The two
 * colours are read only while drawing, so a fade redraws the background and does not compose the screen again.
 */
@Composable
fun Modifier.fadingWash(wash: Wash): Modifier {
    val top = animateColorAsState(Color(wash.top), tween(450), label = "wash-top")
    val bottom = animateColorAsState(Color(wash.bottom), tween(450), label = "wash-bottom")
    return this.drawBehind { drawRect(washBrush(top.value, bottom.value)) }
}
