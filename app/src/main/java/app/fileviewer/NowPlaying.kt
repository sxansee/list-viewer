package app.fileviewer

import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The player of the whole screen for the music of the library. Under the bar there is a pane with two pages, the cover and the words of the song, and
// under it the seek bar, the controls and a row of buttons: the heart, a playlist, the words, the timer of sleep, the sound, the queue. The queue and the
// sound are panels of their own that take the place of the player and give it back. It lies over the tab that is open (see App) and is closed with the
// music. It is built from the same parts as the audio screen of the viewer.

/** How wide the cover is asked for: a little more than the biggest cover on the screen needs. */
private const val COVER_PX = 800

/** What the screen shows under the bar: the player, the queue, or the settings of the sound. */
private const val PANEL_PLAYER = 0
private const val PANEL_QUEUE = 1
private const val PANEL_SOUND = 2

/** The pages of the pane of the player. */
private const val PAGE_COVER = 0
private const val PAGE_LYRICS = 1

/** Room around the cover in its page, so that the shadow of the cover is not cut by the edge of the pane. */
private val COVER_ROOM = 16.dp

/** What the buttons under the controls do; they belong to the screen, which holds the dialogs and the panels they open. */
private class PlayerActions(
    val addToPlaylist: () -> Unit,
    val toggleLyrics: () -> Unit,
    val sleep: () -> Unit,
    val sound: () -> Unit,
    val queue: () -> Unit
)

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
    val scope = rememberCoroutineScope()
    var panel by rememberSaveable { mutableStateOf(PANEL_PLAYER) }
    BackHandler { if (panel != PANEL_PLAYER) panel = PANEL_PLAYER else onClose() }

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

    // The pane opens on the page it was left on. Which page it is on is kept, so that the next song, and the next time, open on the same.
    val pager = rememberPagerState(initialPage = if (settings.playerLyrics) PAGE_LYRICS else PAGE_COVER) { 2 }
    LaunchedEffect(pager) {
        snapshotFlow { pager.currentPage }.collect { page -> settings.updatePlayerLyrics(page == PAGE_LYRICS) }
    }
    val onLyrics = pager.currentPage == PAGE_LYRICS

    // The words of the song. They are looked for only while their page is the one that is open (the search reads files), and once for each song;
    // [reload] makes the search start again after the person gave the app words or a folder to read them from.
    var reload by remember { mutableIntStateOf(0) }
    val holder = remember(song?.key, reload) { mutableStateOf<LyricsState>(LyricsState.Loading) }
    LaunchedEffect(song?.key, reload, onLyrics) {
        val target = song
        if (target == null) {
            holder.value = LyricsState.None
        } else if (onLyrics && holder.value is LyricsState.Loading) {
            holder.value = withContext(Dispatchers.IO) {
                val found = loadLyrics(ctx, target)
                if (found == null) LyricsState.None else LyricsState.Found(found, hasAttachedLyrics(ctx, target))
            }
        }
    }
    val lyrics = holder.value
    val mine = lyrics is LyricsState.Found && lyrics.mine

    // What the person gives for the words: a file, a pasted text, a folder with the .lrc files. The song they are for is kept by its key from the moment
    // the person asks, so that a song that comes on while they choose does not get the words of the one before it.
    var pickKey by rememberSaveable { mutableStateOf<String?>(null) }
    var pasteKey by remember { mutableStateOf<String?>(null) }
    val pickText = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked: Uri? ->
        val target = pickKey?.let { data.library.songByKey(it) }
        pickKey = null
        if (picked != null && target != null) {
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    val text = readLyricsDocument(ctx, picked)
                    text != null && parseLyrics(text) != null && attachLyrics(ctx, target, text)
                }
                if (saved) {
                    reload++
                    toast(ctx, R.string.lyrics_saved)
                } else {
                    toast(ctx, R.string.lyrics_unreadable)
                }
            }
        }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree: Uri? ->
        if (tree != null) {
            setLyricsFolder(ctx, tree)
            reload++
            toast(ctx, R.string.lyrics_folder_set)
        }
    }
    val folderSet = remember(reload) { lyricsFolder(ctx) != null }
    val lyricsActions = LyricsActions(
        chooseFile = {
            pickKey = song?.key
            pickText.launch(arrayOf("*/*"))
        },
        paste = { pasteKey = song?.key },
        chooseFolder = { pickFolder.launch(null) }
    )

    var sleepOpen by remember { mutableStateOf(false) }
    var addFor by remember { mutableStateOf<List<Song>?>(null) }
    var saveOpen by remember { mutableStateOf(false) }
    val actions = PlayerActions(
        addToPlaylist = { if (song != null) addFor = listOf(song) },
        toggleLyrics = {
            scope.launch { pager.animateScrollToPage(if (pager.currentPage == PAGE_LYRICS) PAGE_COVER else PAGE_LYRICS) }
        },
        sleep = { sleepOpen = true },
        sound = { panel = PANEL_SOUND },
        queue = { panel = PANEL_QUEUE }
    )
    val title = when (panel) {
        PANEL_QUEUE -> R.string.music_queue
        PANEL_SOUND -> R.string.sound_title
        else -> R.string.music_now_playing
    }

    Scaffold(
        // Whatever the screen does not use must not let a tap through to the list below it.
        modifier = Modifier.fadingWash(wash).pointerInput(Unit) { detectTapGestures { } },
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        stringResource(title),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { if (panel != PANEL_PLAYER) panel = PANEL_PLAYER else onClose() }) {
                        if (panel != PANEL_PLAYER) {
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
                            // The ways to give the words are in the menu while the words are on the screen.
                            if (panel == PANEL_PLAYER && onLyrics && song != null) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.lyrics_choose_file)) },
                                    leadingIcon = { Ico(R.drawable.ic_file) },
                                    onClick = { menu = false; lyricsActions.chooseFile() }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.lyrics_paste)) },
                                    leadingIcon = { Ico(R.drawable.ic_edit) },
                                    onClick = { menu = false; lyricsActions.paste() }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.lyrics_folder)) },
                                    leadingIcon = { Ico(R.drawable.ic_folder_open) },
                                    onClick = { menu = false; lyricsActions.chooseFolder() }
                                )
                                if (folderSet) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.lyrics_folder_forget)) },
                                        leadingIcon = { Ico(R.drawable.ic_close) },
                                        onClick = {
                                            menu = false
                                            setLyricsFolder(ctx, null)
                                            reload++
                                        }
                                    )
                                }
                                if (mine) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.lyrics_remove)) },
                                        leadingIcon = { Ico(R.drawable.ic_trash) },
                                        onClick = {
                                            menu = false
                                            detachLyrics(ctx, song)
                                            reload++
                                        }
                                    )
                                }
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.player_queue_save)) },
                                leadingIcon = { Ico(R.drawable.ic_playlist_add) },
                                onClick = { menu = false; saveOpen = true }
                            )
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
            Crossfade(targetState = panel, animationSpec = tween(180), label = "player-panel") { which ->
                when (which) {
                    PANEL_QUEUE -> QueuePage(hub, data, ui, p)
                    PANEL_SOUND -> SoundPage(Modifier.fillMaxSize())
                    else -> NowPlayingBody(hub, data, ui, p, cover, pager, lyrics, song != null, lyricsActions, actions)
                }
            }
        }
    }

    if (sleepOpen) SleepDialog { sleepOpen = false }
    PlaylistPicker(addFor, data) { addFor = null }
    if (saveOpen) {
        PlaylistNameDialog(
            title = R.string.player_queue_save,
            initial = "",
            confirm = R.string.create,
            onSave = { name ->
                saveOpen = false
                val songs = queueSongs(hub, data, p)
                if (songs.isEmpty()) {
                    toast(ctx, R.string.music_queue_empty)
                } else {
                    val made = data.createPlaylist(name, songs)
                    if (made != null) {
                        Toast.makeText(ctx, ctx.getString(R.string.playlist_created, made.name), Toast.LENGTH_SHORT).show()
                    } else {
                        toast(ctx, R.string.playlist_limit)
                    }
                }
            },
            onDismiss = { saveOpen = false }
        )
    }
    if (pasteKey != null) {
        LyricsPasteDialog(
            onSave = { text ->
                val target = pasteKey?.let { data.library.songByKey(it) }
                pasteKey = null
                if (target != null) {
                    scope.launch {
                        val saved = withContext(Dispatchers.IO) { attachLyrics(ctx, target, text) }
                        if (saved) {
                            reload++
                            toast(ctx, R.string.lyrics_saved)
                        } else {
                            toast(ctx, R.string.lyrics_unreadable)
                        }
                    }
                }
            },
            onDismiss = { pasteKey = null }
        )
    }
}

/** The songs of the library that are in the queue, in the order they play in; what the player holds that the library does not know is left out. */
private fun queueSongs(hub: MusicHub, data: MusicData, p: Player): List<Song> =
    hub.playOrder().asList().mapNotNull { pos ->
        if (pos < p.mediaItemCount) data.library.songByUri(p.getMediaItemAt(pos).mediaId) else null
    }

/**
 * The pane with the controls under it; with the phone held sideways the pane is on the left and the controls on the right. The pane is the cover or
 * the words of the song, as the person swipes.
 */
@Composable
private fun NowPlayingBody(
    hub: MusicHub,
    data: MusicData,
    ui: PlayerUi,
    p: Player,
    cover: Bitmap?,
    pager: PagerState,
    lyrics: LyricsState,
    canAdd: Boolean,
    lyricsActions: LyricsActions,
    actions: PlayerActions
) {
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
                    Column(Modifier.width(side + COVER_ROOM * 2), horizontalAlignment = Alignment.CenterHorizontally) {
                        PlayerPager(
                            pager, cover, side, ui, p, lyrics, canAdd, lyricsActions,
                            Modifier.width(side + COVER_ROOM * 2).height(side + COVER_ROOM * 2)
                        )
                        Spacer(Modifier.height(4.dp))
                        PagerDots(pager)
                    }
                    Box(Modifier.weight(1f)) { NowPlayingControls(hub, data, ui, p, pager, actions, false) }
                }
            } else {
                PlayerPager(
                    pager, cover, side, ui, p, lyrics, canAdd, lyricsActions,
                    Modifier.fillMaxWidth().height(side + COVER_ROOM * 2)
                )
                Spacer(Modifier.height(4.dp))
                NowPlayingControls(hub, data, ui, p, pager, actions, true)
            }
        }
    }
}

/** The two pages: the cover, and the words of the song; a swipe to the side goes from one to the other. */
@Composable
private fun PlayerPager(
    pager: PagerState,
    cover: Bitmap?,
    side: Dp,
    ui: PlayerUi,
    p: Player,
    lyrics: LyricsState,
    canAdd: Boolean,
    lyricsActions: LyricsActions,
    modifier: Modifier
) {
    HorizontalPager(state = pager, modifier = modifier) { page ->
        if (page == PAGE_COVER) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { AudioCover(cover, side) }
        } else {
            LyricsPane(
                state = lyrics,
                canAdd = canAdd,
                position = { ui.position },
                onSeek = { ms ->
                    p.seekTo(ms)
                    ui.sync()
                },
                actions = lyricsActions,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/** Two dots that tell which page of the pane is open. */
@Composable
private fun PagerDots(pager: PagerState, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        for (i in 0 until pager.pageCount) {
            val here = pager.currentPage == i
            Box(
                Modifier
                    .size(if (here) 8.dp else 6.dp)
                    .clip(CircleShape)
                    .background(if (here) scheme.primary else scheme.onSurface.copy(alpha = 0.25f))
            )
        }
    }
}

/**
 * The line above the name (the timer of sleep when it runs, the dots, the place in the queue), the name and the artist, the seek bar, the row of
 * buttons of the player, and under them the row of the heart and the other things the person does to the song. With [dots] the dots of the pane are
 * on the line above the name (the phone held upright); sideways they are under the pane.
 */
@Composable
private fun NowPlayingControls(
    hub: MusicHub,
    data: MusicData,
    ui: PlayerUi,
    p: Player,
    pager: PagerState,
    actions: PlayerActions,
    dots: Boolean
) {
    val scheme = MaterialTheme.colorScheme
    val title = ui.title ?: hub.title.orEmpty()
    val sub = listOfNotNull(ui.artist, ui.album).joinToString("  ·  ")
    val song = hub.currentSong()
    val liked = song != null && song.key in data.hearts
    // The place in the order of play: a shuffled queue is counted as it will be heard, so the number goes up by one with every song.
    val order = remember(hub.revision) { hub.playOrder() }
    val place = order.indexOf(ui.index - 1).let { if (it >= 0) it + 1 else ui.index }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(32.dp)) {
            SleepChip(actions.sleep, Modifier.align(Alignment.CenterStart))
            if (dots) PagerDots(pager, Modifier.align(Alignment.Center))
            Text(
                place.toString() + " / " + ui.count,
                Modifier.align(Alignment.CenterEnd),
                style = MaterialTheme.typography.labelLarge,
                color = scheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.height(8.dp))
        AudioTitles(title, sub)
        Spacer(Modifier.height(16.dp))
        AudioSeek(ui, p)
        Spacer(Modifier.height(4.dp))
        TransportRow(hub)
        Spacer(Modifier.height(4.dp))
        ActionRow(song, liked, { if (song != null) data.toggleHeart(song) }, pager, actions)
    }
}

/**
 * The heart and the playlist (they need a song that the library knows), the words, the timer of sleep, the sound (when the phone has any effect), the queue.
 * What is on at the moment (the words are the page that is open, the timer runs, the effects are on) is shown with the colour of the theme.
 */
@Composable
private fun ActionRow(song: Song?, liked: Boolean, onHeart: () -> Unit, pager: PagerState, actions: PlayerActions) {
    val scheme = MaterialTheme.colorScheme
    val off = scheme.onSurfaceVariant
    val sound = SoundFx.settings
    val hasEffects = SoundFx.hasEqualizer || SoundFx.hasBass || SoundFx.hasSurround
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        if (song != null) {
            IconButton(onClick = onHeart) {
                Ico(
                    if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart,
                    stringResource(R.string.cd_favourite),
                    tint = if (liked) scheme.primary else off
                )
            }
            IconButton(onClick = actions.addToPlaylist) {
                Ico(R.drawable.ic_playlist_add, stringResource(R.string.playlist_add), tint = off)
            }
        } else {
            // A file that is not in the library has no heart and no playlist; the space is kept so that the other buttons stay where they are.
            Spacer(Modifier.size(48.dp))
            Spacer(Modifier.size(48.dp))
        }
        IconButton(onClick = actions.toggleLyrics) {
            Ico(
                R.drawable.ic_lyrics,
                stringResource(R.string.player_lyrics),
                tint = if (pager.currentPage == PAGE_LYRICS) scheme.primary else off
            )
        }
        IconButton(onClick = actions.sleep) {
            Ico(
                R.drawable.ic_sleep,
                stringResource(R.string.sleep_title),
                tint = if (SleepTimer.kind != SleepKind.OFF) scheme.primary else off
            )
        }
        if (hasEffects) {
            IconButton(onClick = actions.sound) {
                Ico(
                    R.drawable.ic_equalizer,
                    stringResource(R.string.sound_title),
                    tint = if (sound.enabled && sound.changesSound) scheme.primary else off
                )
            }
        }
        IconButton(onClick = actions.queue) {
            Ico(R.drawable.ic_queue, stringResource(R.string.music_queue), tint = off)
        }
    }
}

/** Shuffle, the song before, play / pause, the song after, and repeat. The shuffle and the repeat show with the colour of the theme that they are on. */
@Composable
private fun TransportRow(hub: MusicHub) {
    val scheme = MaterialTheme.colorScheme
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
        PlayPauseButton(hub.showPlay, { hub.togglePlay() })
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
