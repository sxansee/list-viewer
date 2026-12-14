package app.fileviewer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import kotlinx.coroutines.delay

// The bottom of the two main screens: the mini player while something is queued, and under it the bar that switches between the files and the music.

/**
 * The mini player above the switch of the tabs. It is there for as long as something is queued, whichever tab is open; tapping it opens the
 * player of the whole screen. It also asks, once, for the permission to show the notification with the controls (Android 13 and later).
 */
@Composable
fun BottomChrome(hub: MusicHub, settings: Settings, tab: AppTab, onTab: (AppTab) -> Unit, onOpenPlayer: () -> Unit) {
    AskForNotifications(hub.active, settings)
    Column {
        AnimatedVisibility(visible = hub.active) {
            MiniPlayer(hub, onOpenPlayer)
        }
        NavigationBar {
            NavigationBarItem(
                selected = tab == AppTab.FILES,
                onClick = { onTab(AppTab.FILES) },
                icon = { Ico(R.drawable.ic_file) },
                label = { Text(stringResource(R.string.tab_files)) }
            )
            NavigationBarItem(
                selected = tab == AppTab.MUSIC,
                onClick = { onTab(AppTab.MUSIC) },
                icon = { Ico(R.drawable.ic_music_note) },
                label = { Text(stringResource(R.string.tab_music)) }
            )
        }
    }
}

/** The cover, the name and the artist of the song that is playing, the play and the next buttons, and a thin line that shows how far the song has gone. */
@Composable
private fun MiniPlayer(hub: MusicHub, onOpen: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val player = hub.player
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(scheme.surfaceContainerHigh)
            .clickable(onClickLabel = stringResource(R.string.cd_open_player), onClick = onOpen)
    ) {
        Row(
            Modifier.padding(start = 8.dp, top = 8.dp, bottom = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SongCover(hub.currentSong(), 44.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    hub.title.orEmpty(),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val artist = hub.artist
                if (!artist.isNullOrEmpty()) {
                    Text(
                        artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            IconButton(onClick = { hub.togglePlay() }) {
                Crossfade(targetState = hub.showPlay, animationSpec = tween(140), label = "mini-sign") { play ->
                    Ico(
                        if (play) R.drawable.ic_play else R.drawable.ic_pause,
                        stringResource(if (play) R.string.audio_play else R.string.audio_pause)
                    )
                }
            }
            IconButton(onClick = { hub.next() }, enabled = hub.hasNext) {
                Ico(R.drawable.ic_skip_next, stringResource(R.string.cd_next_track))
            }
        }
        if (player != null) MiniProgress(player)
    }
}

/**
 * A thin line along the bottom edge of the mini player, filled with the gradient of the theme as far as the song has gone. The player is read twice a second:
 * the line glides from one reading to the next instead of jumping, and it is only drawn (the layout of the bar is not put together again).
 */
@Composable
private fun MiniProgress(player: Player) {
    var fraction by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(player) {
        while (true) {
            val total = player.duration
            fraction = if (total > 0L) (player.currentPosition.toFloat() / total).coerceIn(0f, 1f) else 0f
            delay(500)
        }
    }
    val shown by animateFloatAsState(fraction, tween(500, easing = LinearEasing), label = "mini-progress")
    val track = MaterialTheme.colorScheme.outlineVariant
    val fill = themeGradient()
    Box(
        Modifier
            .fillMaxWidth()
            .height(3.dp)
            .drawBehind {
                drawRect(track)
                drawRect(fill, size = Size(size.width * shown, size.height))
            }
    )
}
