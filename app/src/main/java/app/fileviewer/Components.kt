package app.fileviewer

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Icon from the app's own vector set (res/drawable/ic_*.xml). */
@Composable
fun Ico(res: Int, desc: String? = null, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) {
    Icon(painterResource(res), desc, modifier, tint)
}

/** The launcher icon as a view: teal gradient tile with the sheet-and-list mark. */
@Composable
fun LogoTile(size: Dp, modifier: Modifier = Modifier, desc: String? = null) {
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.22f))
            .background(Brush.linearGradient(listOf(Color(0xFF0E7C7B), Color(0xFF063F44)))),
        contentAlignment = Alignment.Center
    ) {
        Image(painterResource(R.drawable.ic_logo_mark), desc, Modifier.fillMaxSize())
    }
}

/** Rounded tile with a short label (the file extension), tinted with the colour of the file family. */
@Composable
fun ExtTile(label: String, color: Color, size: Dp = 46.dp) {
    val dark = isSystemInDarkTheme()
    val fg = if (dark) lerp(color, Color.White, 0.45f) else color
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(14.dp))
            .background(color.copy(alpha = if (dark) 0.22f else 0.13f)),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = fg, maxLines = 1)
    }
}

@Composable
fun FileTile(info: Info, size: Dp = 46.dp) {
    ExtTile(info.ext.ifEmpty { "?" }.uppercase().take(4), info.cat.color, size)
}

/** The colors a folder can have, by index; null (index 0) is the app's own color. [Recents.COLORS] is the size of this list. */
val FOLDER_COLORS: List<Color?> = listOf(
    null,
    Color(0xFFC62828),
    Color(0xFFE65100),
    Color(0xFFF9A825),
    Color(0xFF2E7D32),
    Color(0xFF1565C0),
    Color(0xFF6A1B9A),
    Color(0xFFAD1457)
)

/** The color shown for a folder with this [color] index: its own, or the app's main color. */
@Composable
fun folderColor(color: Int): Color = FOLDER_COLORS.getOrNull(color) ?: MaterialTheme.colorScheme.primary

/** Background and icon color of the tile of a folder with this [color] index. */
@Composable
fun folderTile(color: Int): Pair<Color, Color> {
    val c = FOLDER_COLORS.getOrNull(color)
    if (c == null) {
        return Pair(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer)
    }
    val dark = isSystemInDarkTheme()
    return Pair(c.copy(alpha = if (dark) 0.22f else 0.13f), if (dark) lerp(c, Color.White, 0.45f) else c)
}

/** The mark on a selected row: a filled circle with a tick, the size of a file tile. */
@Composable
fun CheckBadge(size: Dp = 46.dp) {
    Box(
        Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center
    ) {
        Ico(R.drawable.ic_check, null, Modifier.size(size * 0.5f), MaterialTheme.colorScheme.onPrimary)
    }
}

/** Centered "something went wrong" panel with optional action buttons below the text. */
@Composable
fun MessageState(
    iconRes: Int,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    note: String? = null,
    actions: @Composable ColumnScope.() -> Unit = {}
) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.errorContainer),
            contentAlignment = Alignment.Center
        ) {
            Ico(iconRes, null, Modifier.size(32.dp), MaterialTheme.colorScheme.onErrorContainer)
        }
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            body, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(20.dp))
        actions()
        // Small print under the buttons (the technical side of a failure); it can be selected and copied.
        if (note != null) {
            Spacer(Modifier.height(24.dp))
            SelectionContainer {
                Text(
                    note, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center
                )
            }
        }
    }
}
