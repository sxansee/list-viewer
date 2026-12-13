package app.fileviewer

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// The player of the whole screen for the music of the library: the cover, the seek bar, the controls, the heart, and the queue on a page of its own.
// It lies over the tab that is open (see App) and is closed with the music. It is built from the same parts as the audio screen of the viewer.

/** How wide the cover is asked for: a little more than the biggest cover on the screen needs. */
private const val COVER_PX = 800

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlayingScreen(hub: MusicHub, data: MusicData, settings: Settings, onClose: () -> Unit) {
    val p = hub.player
    if (p == null) {
        // The music has just been stopped: the screen is going away.
        Box(Modifier.fillMaxSize())
        return
    }
    val ctx = LocalContext.current
    var queue by rememberSaveable { mutableStateOf(false) }
    BackHandler { if (queue) queue = false else onClose() }

    val ui = remember(p) { PlayerUi(p) }
    DisposableEffect(p) {
        ui.sync()
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                ui.sync()
            }
        }
        p.addListener(listener)
        onDispose { p.removeListener(listener) }
    }
    LaunchedEffect(ui) {
        while (true) {
            ui.sync()
            delay(250)
        }
    }

    // The cover: the one the library has for the song, else the picture inside the file that the player has read. It stays until the next is ready.
    val song = hub.currentSong()
    val art = ui.art
    val cover by produceState<Bitmap?>(null, song, art) {
        val fromLibrary = if (song == null) null else Covers.load(ctx, song, COVER_PX)
        value = fromLibrary ?: if (art == null) null else withContext(Dispatchers.IO) { decodeCover(art, 1024) }
    }
    // The screen is painted with a wash of the colour of the cover while the person wants it (see the settings of the look); else with the wash of the theme.
    val tint by produceState<Tint?>(null, cover) {
        val b = cover
        value = if (b == null) null else withContext(Dispatchers.Default) { tintOfBitmap(b) }
    }
    val dark = LocalDark.current
    val theme = LocalTheme.current
    val fromCover = remember(tint, dark, theme) { tint?.let { coverWash(it, dark, theme.roles(dark).background) } }
    val wash = (if (settings.coverBackground) fromCover else null) ?: themeWash()
    var menu by remember { mutableStateOf(false) }

    Scaffold(
        // Whatever the screen does not use must not let a tap through to the list below it.
        modifier = Modifier.fadingWash(wash).pointerInput(Unit) { detectTapGestures { } },
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(if (queue) R.string.music_queue else R.string.music_now_playing),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { if (queue) queue = false else onClose() }) {
                        if (queue) {
                            Ico(R.drawable.ic_arrow_back, stringResource(R.string.cd_back))
                        } else {
                            Ico(R.drawable.ic_chevron_down, stringResource(R.string.close))
                        }
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = { menu = true }) {
                            Ico(R.drawable.ic_more_vert, stringResource(R.string.cd_more))
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.music_stop)) },
                                leadingIcon = { Ico(R.drawable.ic_close) },
                                onClick = { menu = false; hub.stop() }
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent
                )
            )
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            if (queue) {
                QueuePage(hub, data, ui, p)
            } else {
                NowPlayingBody(hub, data, ui, p, cover) { queue = true }
            }
        }
    }
}

/** The cover with the controls under it; with the phone held sideways the cover is on the left and the controls on the right. */
@Composable
private fun NowPlayingBody(hub: MusicHub, data: MusicData, ui: PlayerUi, p: Player, cover: Bitmap?, onQueue: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth > maxHeight
        // Held upright the cover is as wide as the screen allows, but not so tall that the controls are pushed off a small screen.
        val side = if (wide) maxHeight * 0.7f else minOf(maxWidth - 64.dp, 340.dp, maxHeight * 0.42f)
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (wide) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(32.dp)
                ) {
                    AudioCover(cover, side)
                    Box(Modifier.weight(1f)) { NowPlayingControls(hub, data, ui, p, onQueue) }
                }
            } else {
                AudioCover(cover, side)
                Spacer(Modifier.height(24.dp))
                NowPlayingControls(hub, data, ui, p, onQueue)
            }
        }
    }
}

/** The name and the artist, the seek bar, the row of buttons, and under them the heart, the place in the queue and the button of the queue. */
@Composable
private fun NowPlayingControls(hub: MusicHub, data: MusicData, ui: PlayerUi, p: Player, onQueue: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val title = ui.title ?: hub.title.orEmpty()
    val sub = listOfNotNull(ui.artist, ui.album).joinToString("  ·  ")
    val song = hub.currentSong()
    val liked = song != null && song.key in data.hearts
    // The place in the order of play: a shuffled queue is counted as it will be heard, so the number goes up by one with every song.
    val order = remember(hub.revision) { hub.playOrder() }
    val place = order.indexOf(ui.index - 1).let { if (it >= 0) it + 1 else ui.index }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        AudioTitles(title, sub)
        Spacer(Modifier.height(16.dp))
        AudioSeek(ui, p)
        Spacer(Modifier.height(4.dp))
        TransportRow(hub)
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            if (song != null) {
                IconButton(onClick = { data.toggleHeart(song) }) {
                    Ico(
                        if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart,
                        stringResource(R.string.cd_favourite),
                        tint = if (liked) scheme.primary else scheme.onSurfaceVariant
                    )
                }
            } else {
                // A file that is not in the library has no heart; the space is kept so that the place in the queue stays in the middle.
                Spacer(Modifier.size(48.dp))
            }
            Text(
                place.toString() + " / " + ui.count,
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurfaceVariant
            )
            IconButton(onClick = onQueue) {
                Ico(R.drawable.ic_queue, stringResource(R.string.music_queue))
            }
        }
    }
}

/** Shuffle, the song before, play / pause, the song after, and repeat. The shuffle and the repeat show with the colour of the theme that they are on. */
@Composable
private fun TransportRow(hub: MusicHub) {
    val scheme = MaterialTheme.colorScheme
    val playText = stringResource(R.string.audio_play)
    val pauseText = stringResource(R.string.audio_pause)
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        IconButton(onClick = { hub.toggleShuffle() }) {
            Ico(
                R.drawable.ic_shuffle,
                stringResource(if (hub.shuffle) R.string.music_shuffle_on else R.string.music_shuffle_off),
                tint = if (hub.shuffle) scheme.primary else scheme.onSurfaceVariant
            )
        }
        IconButton(onClick = { hub.previous() }, modifier = Modifier.size(52.dp)) {
            Ico(R.drawable.ic_skip_previous, stringResource(R.string.cd_prev_track), Modifier.size(32.dp))
        }
        Box(
            Modifier
                .size(72.dp)
                .clip(CircleShape)
                .background(scheme.primary)
                .clickable(role = Role.Button, onClickLabel = if (hub.showPlay) playText else pauseText) { hub.togglePlay() },
            contentAlignment = Alignment.Center
        ) {
            Ico(
                if (hub.showPlay) R.drawable.ic_play else R.drawable.ic_pause,
                if (hub.showPlay) playText else pauseText,
                Modifier.size(36.dp),
                scheme.onPrimary
            )
        }
        IconButton(onClick = { hub.next() }, enabled = hub.hasNext, modifier = Modifier.size(52.dp)) {
            Ico(R.drawable.ic_skip_next, stringResource(R.string.cd_next_track), Modifier.size(32.dp))
        }
        IconButton(onClick = { hub.cycleRepeat() }) {
            Ico(
                if (hub.repeat == Repeat.ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat,
                stringResource(
                    when (hub.repeat) {
                        Repeat.OFF -> R.string.music_repeat_off
                        Repeat.ALL -> R.string.music_repeat_all
                        Repeat.ONE -> R.string.music_repeat_one
                    }
                ),
                tint = if (hub.repeat == Repeat.OFF) scheme.onSurfaceVariant else scheme.primary
            )
        }
    }
}

/**
 * The queue in the order it plays in (a shuffled queue is listed as it will be heard): tap a song to jump to it, the cross takes it out of
 * the queue. The one that is playing is marked, and the list opens at it.
 */
@Composable
private fun QueuePage(hub: MusicHub, data: MusicData, ui: PlayerUi, p: Player) {
    val scheme = MaterialTheme.colorScheme
    // The queue is read again whenever the player says it changed (see MusicHub.revision).
    val order = remember(hub.revision) { hub.playOrder() }
    val here = ui.index - 1
    val state = rememberLazyListState()
    LaunchedEffect(Unit) {
        val at = order.indexOf(here)
        if (at > 1) state.scrollToItem(at - 1)
    }
    if (order.isEmpty()) {
        Text(
            stringResource(R.string.music_queue_empty),
            Modifier.fillMaxWidth().padding(32.dp),
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    } else {
        val unknownArtist = stringResource(R.string.music_unknown_artist)
        LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(bottom = 24.dp)) {
            items(order.size, key = { order[it] }) { i ->
                val pos = order[i]
                // The queue may have changed since the order was read; a position that is gone is skipped until the list is read again.
                if (pos < p.mediaItemCount) {
                    val item = p.getMediaItemAt(pos)
                    val song = data.library.songByUri(item.mediaId)
                    val title = song?.title ?: item.mediaMetadata.title?.toString().orEmpty()
                    val sub = if (song != null) songDetail(song, unknownArtist) else item.mediaMetadata.artist?.toString().orEmpty()
                    val current = pos == here
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 2.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(if (current) scheme.secondaryContainer else Color.Transparent)
                            .clickable { hub.jumpTo(pos) }
                            .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SongCover(song, 44.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                title,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (sub.isNotEmpty()) {
                                Text(
                                    sub,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = scheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        IconButton(onClick = { hub.removeAt(pos) }) {
                            Ico(R.drawable.ic_close, stringResource(R.string.music_queue_remove))
                        }
                    }
                }
            }
        }
    }
}
