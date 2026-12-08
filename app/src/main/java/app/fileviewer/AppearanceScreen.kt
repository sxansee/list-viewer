package app.fileviewer

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** The name of a theme, which is also the name of its icon. */
fun themeNameRes(id: String): Int = when (id) {
    "ocean" -> R.string.theme_ocean
    "aurora" -> R.string.theme_aurora
    "forest" -> R.string.theme_forest
    "sunset" -> R.string.theme_sunset
    "amber" -> R.string.theme_amber
    "berry" -> R.string.theme_berry
    "blossom" -> R.string.theme_blossom
    "graphite" -> R.string.theme_graphite
    else -> R.string.theme_teal
}

/**
 * The look of the app: the theme (a gradient and the colours made from it), light or dark, whether the screen of a song takes
 * its colour from the cover, and the icon on the launcher. Every choice applies at once: the screen itself is the preview.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceScreen(settings: Settings, onBack: () -> Unit) {
    val ctx = LocalContext.current
    BackHandler(onBack = onBack)
    // What the launcher shows is kept by the system (see AppIcons), so it is asked for, not remembered.
    var icon by remember { mutableStateOf(AppIcons.current(ctx)) }
    val failed = stringResource(R.string.icon_failed)
    Box(Modifier.fillMaxSize().washBackground()) {
        Scaffold(
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onBackground,
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.appearance_title)) },
                    navigationIcon = {
                        IconButton(onClick = onBack) { Ico(R.drawable.ic_arrow_back, stringResource(R.string.cd_back)) }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent
                    )
                )
            }
        ) { pad ->
            Column(
                Modifier
                    .padding(pad)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 24.dp)
            ) {
                SectionTitle(R.string.appearance_theme)
                ThemeGrid(selected = settings.themeId, onPick = { settings.updateTheme(it) }) { theme, on ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .clip(RoundedCornerShape(15.dp))
                            .background(themeGradient(theme)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (on) Ico(R.drawable.ic_check, null, Modifier.size(26.dp), Color.White)
                    }
                }

                SectionTitle(R.string.appearance_mode)
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for ((mode, label) in MODE_LABELS) {
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { settings.updateThemeMode(mode) },
                            label = { Text(stringResource(label)) }
                        )
                    }
                }

                Spacer(Modifier.height(20.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.appearance_cover), style = MaterialTheme.typography.titleSmall)
                        Text(
                            stringResource(R.string.appearance_cover_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = settings.coverBackground, onCheckedChange = { settings.updateCoverBackground(it) })
                }

                SectionTitle(R.string.appearance_icon)
                ThemeGrid(
                    selected = icon,
                    onPick = { id ->
                        if (AppIcons.apply(ctx, id)) icon = AppIcons.current(ctx)
                        else Toast.makeText(ctx, failed, Toast.LENGTH_SHORT).show()
                    }
                ) { theme, _ ->
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        LogoTile(64.dp, themeId = theme.id)
                    }
                }
                Text(
                    stringResource(R.string.appearance_icon_hint),
                    modifier = Modifier.padding(top = 12.dp, start = 4.dp, end = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private val MODE_LABELS = listOf(
    ThemeMode.SYSTEM to R.string.mode_system,
    ThemeMode.LIGHT to R.string.mode_light,
    ThemeMode.DARK to R.string.mode_dark
)

@Composable
private fun SectionTitle(res: Int) {
    Text(
        stringResource(res),
        modifier = Modifier.padding(top = 24.dp, bottom = 8.dp, start = 4.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary
    )
}

/**
 * The nine themes in rows of three, each with its name below; the one whose id is [selected] has a ring around it. [swatch] draws
 * what stands for a theme (and whether it is the selected one). A tap on a theme calls [onPick] with its id.
 */
@Composable
private fun ThemeGrid(selected: String, onPick: (String) -> Unit, swatch: @Composable (ThemeDef, Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in THEMES.chunked(3)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (theme in row) {
                    val on = theme.id == selected
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(20.dp))
                            .selectable(selected = on, role = Role.RadioButton, onClick = { onPick(theme.id) })
                            .padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .border(3.dp, if (on) MaterialTheme.colorScheme.primary else Color.Transparent, RoundedCornerShape(20.dp))
                                .padding(5.dp)
                        ) {
                            swatch(theme, on)
                        }
                        Text(
                            stringResource(themeNameRes(theme.id)),
                            modifier = Modifier.padding(top = 2.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}
