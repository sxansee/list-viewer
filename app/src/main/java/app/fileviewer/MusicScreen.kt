package app.fileviewer

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The music tab: the library of the device in seven parts (songs, albums, artists, playlists, folders, favourites, history), a search over all of it,
// and the pages of one album, one artist, one folder or one playlist. The music is read from the media store (see MusicScanner.kt) once the person
// allows it.

/** The library is read again when the tab comes back after at least this long. */
private const val RESCAN_AFTER_MS = 20_000L

// A page is one text on a stack: what it is, then its key in the library.
private const val ALBUM = "album:"
private const val ARTIST = "artist:"
private const val FOLDER = "folder:"
private const val PLAYLIST = "playlist:"

/** What a search found for the text it was made with, so that the screen can tell "nothing found" from "not looked yet". */
private class Found(val query: String, val results: SearchResults)

/**
 * What the rows of the lists need to do their work: play, put a heart, share, open a page. Made once for the screen, and it is the menu of every song
 * of it (see [SongMenu]). The texts are read from the resources when a row asks, so they follow the language of the system.
 */
private class MusicUi(
    val ctx: Context,
    val hub: MusicHub,
    val data: MusicData,
    private val push: (String) -> Unit,
    private val askList: (List<Song>) -> Unit,
    val askRename: (String) -> Unit,
    val askDelete: (String) -> Unit,
    private val askTool: (MusicTool) -> Unit
) : SongMenu {
    private val res: Resources get() = ctx.resources

    /** The page that is on the screen (null for the lists of the tab): a song is not sent to the page it is already on. Set by the screen. */
    var page: String? = null

    val unknownArtist: String get() = res.getString(R.string.music_unknown_artist)
    val unknownAlbum: String get() = res.getString(R.string.music_unknown_album)
    private val various: String get() = res.getString(R.string.music_various_artists)

    fun openAlbum(key: String) = push(ALBUM + key)

    fun openArtist(key: String) = push(ARTIST + key)

    fun openFolder(key: String) = push(FOLDER + key)

    fun openPlaylist(id: String) = push(PLAYLIST + id)

    fun songs(n: Int): String = res.getQuantityString(R.plurals.music_songs, n, n)

    fun albums(n: Int): String = res.getQuantityString(R.plurals.music_albums, n, n)

    /** The line under a song: its artist and its album. */
    fun songLine(song: Song): String = songDetail(song, unknownArtist)

    /** The line under an album: its artist and year, and how many songs it has. On the page of the artist the name of the artist is left out. */
    fun albumLine(album: Album, withArtist: Boolean = true): String {
        val parts = ArrayList<String>()
        if (withArtist) {
            parts.add(albumDetail(album, unknownArtist, various))
        } else if (album.year > 0) {
            parts.add(album.year.toString())
        }
        parts.add(songs(album.songs.size))
        return parts.joinToString("  ·  ")
    }

    /** The line of an album at the head of its page: the artist and year, then the songs and how long they are. */
    fun albumHead(album: Album): String = albumDetail(album, unknownArtist, various)

    fun artistLine(artist: Artist): String = albums(artist.albums.size) + "  ·  " + songs(artist.songs.size)

    /** The line under a playlist: how many of its songs the device has, and how long they are. */
    fun playlistLine(list: UserPlaylist): String {
        val found = songsOfPlaylist(list, data.library)
        if (found.isEmpty()) return songs(0)
        return songs(found.size) + "  ·  " + formatClock(found.sumOf { it.durationMs })
    }

    /** What is said under the songs of a playlist when [n] of them are not on the device. */
    fun missing(n: Int): String = res.getQuantityString(R.plurals.playlist_missing, n, n)

    /** The playlist that is on the screen, if the page is one. */
    private fun playlistOnPage(): UserPlaylist? = page?.takeIf { it.startsWith(PLAYLIST) }?.let { data.playlist(it.substring(PLAYLIST.length)) }

    /** The name of a storage: the memory of the device, or a card. */
    private fun storage(volume: String): String =
        res.getString(if (volume == PRIMARY_VOLUME) R.string.music_storage_primary else R.string.music_storage_card)

    private fun volumeOf(folder: MusicFolder): String = folder.songs.firstOrNull()?.volume ?: PRIMARY_VOLUME

    /** A folder is called by its own name; the top of a storage has none, so it is called by the storage. */
    fun folderName(folder: MusicFolder): String = folder.name.ifEmpty { storage(volumeOf(folder)) }

    /** The line under a folder: how many songs, and where it is (the storage is named when it is not the memory of the device). */
    fun folderLine(folder: MusicFolder): String {
        val count = songs(folder.songs.size)
        if (folder.path.isEmpty()) return count
        val volume = volumeOf(folder)
        val where = if (volume == PRIMARY_VOLUME) folderTitle(folder.path) else storage(volume) + " / " + folderTitle(folder.path)
        return count + "  ·  " + where
    }

    // ---- the menu of a song

    override fun playNext(song: Song) = queued(R.string.music_added_next) { hub.playNext(song) }

    override fun addToQueue(song: Song) = queued(R.string.music_added_queue) { hub.addToQueue(song) }

    override fun toggleHeart(song: Song) = data.toggleHeart(song)

    override fun addToPlaylist(song: Song) = askList(listOf(song))

    override fun onPlaylistPage(): Boolean = playlistOnPage() != null

    override fun removeFromPlaylist(song: Song) {
        val list = playlistOnPage() ?: return
        data.removeFromPlaylist(list.id, listOf(song.key))
    }

    override fun canMoveInPlaylist(song: Song, step: Int): Boolean {
        val list = playlistOnPage() ?: return false
        return neighbourIndex(list, data.library, song.key, step) != null
    }

    override fun moveInPlaylist(song: Song, step: Int) {
        val list = playlistOnPage() ?: return
        val to = neighbourIndex(list, data.library, song.key, step) ?: return
        data.moveInPlaylist(list.id, list.keys.indexOf(song.key), to)
    }

    override fun canGoToAlbum(song: Song): Boolean =
        song.album != null && page != ALBUM + song.albumKey && data.library.album(song.albumKey) != null

    override fun goToAlbum(song: Song) = openAlbum(song.albumKey)

    override fun canGoToArtist(song: Song): Boolean =
        song.artist != null && page != ARTIST + song.artistKey && data.library.artist(song.artistKey) != null

    override fun goToArtist(song: Song) = openArtist(song.artistKey)

    override fun share(song: Song) = shareFile(ctx, Uri.parse(song.uri), song.mime ?: "audio/*")

    override fun editTags(song: Song) = askTool(MusicTool.Tags(listOf(song)))

    override fun renameByTags(song: Song) = askTool(MusicTool.Rename(listOf(song)))

    override fun trim(song: Song) = askTool(MusicTool.Trim(song))

    /** Tools that work on all the songs of a page at once. */
    fun tagsOf(songs: List<Song>) = askTool(MusicTool.Tags(songs))

    fun renameAll(songs: List<Song>) = askTool(MusicTool.Rename(songs))

    /** Queues a song and says so; with nothing playing the song simply starts, and there is nothing to say. */
    private fun queued(message: Int, job: () -> Unit) {
        val wasPlaying = hub.active
        job()
        if (wasPlaying) toast(ctx, message)
    }
}

private fun songSortLabel(s: SongSort): Int = when (s) {
    SongSort.TITLE -> R.string.music_sort_title
    SongSort.ARTIST -> R.string.music_sort_artist
    SongSort.ALBUM -> R.string.music_sort_album
    SongSort.ADDED -> R.string.music_sort_added
    SongSort.DURATION -> R.string.music_sort_duration
}

/** The button in the top bar with the orders of the list of songs; the one in use carries a tick. */
@Composable
private fun SongSortButton(current: SongSort, onPick: (SongSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Ico(R.drawable.ic_sort, stringResource(R.string.cd_sort))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text(
                stringResource(R.string.sort_title),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            for (s in SongSort.entries) {
                DropdownMenuItem(
                    text = { Text(stringResource(songSortLabel(s))) },
                    trailingIcon = if (s == current) {
                        { Ico(R.drawable.ic_check, null, Modifier.size(20.dp), MaterialTheme.colorScheme.primary) }
                    } else {
                        null
                    },
                    onClick = { open = false; onPick(s) }
                )
            }
        }
    }
}

/** The choice of how short a piece has to be to be left out of the library: nothing, or under 15, 30 or 60 seconds. */
@Composable
private fun MinSecondsDialog(current: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.music_min_title)) },
        text = {
            Column {
                for (seconds in MIN_SECONDS_CHOICES) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = seconds == current, role = Role.RadioButton, onClick = { onPick(seconds) })
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = seconds == current, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            if (seconds == 0) stringResource(R.string.music_min_none) else stringResource(R.string.music_min_seconds, seconds)
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } }
    )
}

/** The head of the page of an album, an artist or a folder: the cover when there is one, and a few lines about what is on the page. */
@Composable
private fun PageSummary(cover: Song?, withCover: Boolean, lines: List<String>) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (withCover) {
            SongCover(cover, 96.dp, corner = 18.dp)
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            for ((i, line) in lines.withIndex()) {
                Text(
                    line,
                    style = if (i == 0) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                    color = if (i == 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

// ---- the rows of the lists

// What kind of item a row of a list is. The lazy list keeps the pieces of the rows that have scrolled away and builds the rows that come in from
// them: pieces of a row of the same kind fit, pieces of a row of another kind have to be taken apart and built over, which costs much more.
private const val KIND_SEARCH = "search"
private const val KIND_CHIPS = "chips"
private const val KIND_PLAY = "play"
private const val KIND_HEADER = "header"
private const val KIND_SONG = "song"
private const val KIND_ALBUM = "album"
private const val KIND_ARTIST = "artist"
private const val KIND_FOLDER = "folder"
private const val KIND_PLAYLIST = "playlist"
private const val KIND_NEW = "new"
private const val KIND_HEAD = "head"
private const val KIND_NOTICE = "notice"

/** The songs from [from] up to [to] of [songs] as rows. Tapping one plays the whole of [songs] from it. [detail] makes the line under a song. */
private fun LazyListScope.songRows(
    songs: List<Song>,
    from: Int,
    to: Int,
    ui: MusicUi,
    numbered: Boolean = false,
    detail: (Song) -> String
) {
    items(to - from, key = { "s-" + songs[from + it].key }, contentType = { KIND_SONG }) { i ->
        val at = from + i
        val song = songs[at]
        SongRow(
            song = song,
            detail = detail(song),
            number = if (numbered) song.track else null,
            current = ui.hub.mediaId == song.uri,
            heart = song.key in ui.data.hearts,
            onClick = { ui.hub.play(songs, at) },
            menu = ui
        )
    }
}

/** The songs of a listing under the letters that head them; without letters (by date, by length) in one run. */
private fun LazyListScope.songList(listing: SongListing, ui: MusicUi) {
    if (listing.runs.isEmpty()) {
        songRows(listing.songs, 0, listing.songs.size, ui) { ui.songLine(it) }
        return
    }
    for ((letter, range) in listing.runs) {
        item(key = "letter-songs-$letter-${range.first}", contentType = KIND_HEADER) { TextHeader(letter) }
        songRows(listing.songs, range.first, range.last + 1, ui) { ui.songLine(it) }
    }
}

private fun LazyListScope.albumRows(albums: List<Album>, from: Int, to: Int, ui: MusicUi, prefix: String, withArtist: Boolean = true) {
    items(to - from, key = { prefix + albums[from + it].key }, contentType = { KIND_ALBUM }) { i ->
        val album = albums[from + i]
        AlbumRow(album, album.title ?: ui.unknownAlbum, ui.albumLine(album, withArtist)) { ui.openAlbum(album.key) }
    }
}

private fun LazyListScope.albumList(albums: List<Album>, runs: List<Pair<String, IntRange>>, ui: MusicUi) {
    for ((letter, range) in runs) {
        item(key = "letter-albums-$letter-${range.first}", contentType = KIND_HEADER) { TextHeader(letter) }
        albumRows(albums, range.first, range.last + 1, ui, "album-")
    }
}

private fun LazyListScope.artistRows(artists: List<Artist>, from: Int, to: Int, ui: MusicUi, prefix: String) {
    items(to - from, key = { prefix + artists[from + it].key }, contentType = { KIND_ARTIST }) { i ->
        val artist = artists[from + i]
        ArtistRow(artist.name ?: ui.unknownArtist, ui.artistLine(artist)) { ui.openArtist(artist.key) }
    }
}

private fun LazyListScope.artistList(artists: List<Artist>, runs: List<Pair<String, IntRange>>, ui: MusicUi) {
    for ((letter, range) in runs) {
        item(key = "letter-artists-$letter-${range.first}", contentType = KIND_HEADER) { TextHeader(letter) }
        artistRows(artists, range.first, range.last + 1, ui, "artist-")
    }
}

private fun LazyListScope.folderRows(folders: List<MusicFolder>, ui: MusicUi, prefix: String) {
    items(folders.size, key = { prefix + folders[it].key }, contentType = { KIND_FOLDER }) { i ->
        val folder = folders[i]
        FolderRow(ui.folderName(folder), ui.folderLine(folder)) { ui.openFolder(folder.key) }
    }
}

private fun LazyListScope.playlistRows(lists: List<UserPlaylist>, ui: MusicUi, prefix: String) {
    items(lists.size, key = { prefix + lists[it].id }, contentType = { KIND_PLAYLIST }) { i ->
        val list = lists[i]
        // The line is worked out from the library when the row comes in, not on every pass of the list.
        val line = remember(list, ui.data.library) { ui.playlistLine(list) }
        PlaylistRow(
            title = list.name,
            detail = line,
            onClick = { ui.openPlaylist(list.id) },
            onRename = { ui.askRename(list.id) },
            onDelete = { ui.askDelete(list.id) }
        )
    }
}

/** The songs played lately under the headings of the days, the latest first. */
private fun LazyListScope.historyRows(played: List<Pair<Song, Long>>, ui: MusicUi) {
    val songs = played.map { it.first }
    var from = 0
    while (from < played.size) {
        val bucket = dayBucket(played[from].second)
        var to = from
        while (to + 1 < played.size && dayBucket(played[to + 1].second) == bucket) to++
        item(key = "when-$bucket-$from", contentType = KIND_HEADER) { SectionHeader(bucketTitle(bucket)) }
        songRows(songs, from, to + 1, ui) { ui.songLine(it) }
        from = to + 1
    }
}

/** What a search found: the artists, the albums, the playlists, the songs and the folders, each under its heading. */
private fun LazyListScope.searchRows(found: SearchResults, lists: List<UserPlaylist>, ui: MusicUi) {
    if (found.artists.isNotEmpty()) {
        item(key = "found-artists", contentType = KIND_HEADER) { SectionHeader(R.string.music_section_artists) }
        artistRows(found.artists, 0, found.artists.size, ui, "found-artist-")
    }
    if (found.albums.isNotEmpty()) {
        item(key = "found-albums", contentType = KIND_HEADER) { SectionHeader(R.string.music_section_albums) }
        albumRows(found.albums, 0, found.albums.size, ui, "found-album-")
    }
    if (lists.isNotEmpty()) {
        item(key = "found-playlists", contentType = KIND_HEADER) { SectionHeader(R.string.music_section_playlists) }
        playlistRows(lists, ui, "found-playlist-")
    }
    if (found.songs.isNotEmpty()) {
        item(key = "found-songs", contentType = KIND_HEADER) { SectionHeader(R.string.music_section_songs) }
        songRows(found.songs, 0, found.songs.size, ui) { ui.songLine(it) }
    }
    if (found.folders.isNotEmpty()) {
        item(key = "found-folders", contentType = KIND_HEADER) { SectionHeader(R.string.music_section_folders) }
        folderRows(found.folders, ui, "found-folder-")
    }
}

// ---- the pages

private fun LazyListScope.albumPage(album: Album, ui: MusicUi) {
    item(key = "head", contentType = KIND_HEAD) {
        PageSummary(
            cover = album.coverSong(),
            withCover = true,
            lines = listOf(ui.albumHead(album), ui.songs(album.songs.size) + "  ·  " + formatClock(album.durationMs))
        )
    }
    item(key = "play", contentType = KIND_PLAY) { PlayShuffleBar({ ui.hub.playInOrder(album.songs) }, { ui.hub.playShuffled(album.songs) }) }
    songRows(album.songs, 0, album.songs.size, ui, numbered = true) { it.artist ?: ui.unknownArtist }
}

private fun LazyListScope.artistPage(artist: Artist, ui: MusicUi) {
    item(key = "head", contentType = KIND_HEAD) {
        PageSummary(
            cover = null,
            withCover = false,
            lines = listOf(ui.artistLine(artist), formatClock(artist.songs.sumOf { it.durationMs }))
        )
    }
    item(key = "play", contentType = KIND_PLAY) { PlayShuffleBar({ ui.hub.playInOrder(artist.songs) }, { ui.hub.playShuffled(artist.songs) }) }
    if (artist.albums.isNotEmpty()) {
        item(key = "albums", contentType = KIND_HEADER) { SectionHeader(R.string.music_section_albums) }
        albumRows(artist.albums, 0, artist.albums.size, ui, "album-", withArtist = false)
        item(key = "songs", contentType = KIND_HEADER) { SectionHeader(R.string.music_section_songs) }
    }
    songRows(artist.songs, 0, artist.songs.size, ui) { it.album ?: ui.unknownAlbum }
}

private fun LazyListScope.folderPage(folder: MusicFolder, ui: MusicUi) {
    item(key = "head", contentType = KIND_HEAD) {
        PageSummary(
            cover = null,
            withCover = false,
            lines = listOf(ui.folderLine(folder), formatClock(folder.songs.sumOf { it.durationMs }))
        )
    }
    item(key = "play", contentType = KIND_PLAY) { PlayShuffleBar({ ui.hub.playInOrder(folder.songs) }, { ui.hub.playShuffled(folder.songs) }) }
    songRows(folder.songs, 0, folder.songs.size, ui) { ui.songLine(it) }
}

/** The page of a playlist: [songs] are those of its songs that the device has, in the order of the list, and [missing] is how many it has not. */
private fun LazyListScope.playlistPage(list: UserPlaylist, songs: List<Song>, missing: Int, ui: MusicUi) {
    item(key = "head", contentType = KIND_HEAD) {
        PageSummary(
            cover = songs.firstOrNull(),
            withCover = true,
            lines = if (songs.isEmpty()) {
                listOf(ui.songs(0))
            } else {
                listOf(ui.songs(songs.size) + "  ·  " + formatClock(songs.sumOf { it.durationMs }))
            }
        )
    }
    if (songs.isNotEmpty()) {
        item(key = "play", contentType = KIND_PLAY) { PlayShuffleBar({ ui.hub.playInOrder(songs) }, { ui.hub.playShuffled(songs) }) }
        songRows(songs, 0, songs.size, ui) { ui.songLine(it) }
    } else if (missing == 0) {
        item(key = "empty", contentType = KIND_NOTICE) {
            MusicNotice(
                R.drawable.ic_playlist,
                stringResource(R.string.playlist_empty_title),
                stringResource(R.string.playlist_empty_body)
            )
        }
    }
    if (missing > 0) {
        item(key = "missing", contentType = KIND_NOTICE) {
            PlaylistMissing(ui.missing(missing)) { ui.data.removeFromPlaylist(list.id, missingKeys(list, ui.data.library)) }
        }
    }
}

// ---- the screen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MusicScreen(settings: Settings, data: MusicData, hub: MusicHub, onTool: (MusicTool) -> Unit, bottomBar: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val focus = LocalFocusManager.current
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    // The list of the tab and the list of a page have a state each, so that coming back from a page lands where the list was left.
    val topState = rememberLazyListState()
    val pageState = rememberLazyListState()
    val section = settings.musicSection
    val sort = settings.musicSort
    val lib = data.library

    var query by rememberSaveable { mutableStateOf("") }
    // The pages that were opened, one on top of the other; the last one is on the screen.
    var stack by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var menu by remember { mutableStateOf(false) }
    var askMin by remember { mutableStateOf(false) }
    var askClear by remember { mutableStateOf(false) }
    // The songs that are being put into a playlist (the dialogs are in PlaylistUi.kt), the dialogs of a new, a renamed and a deleted playlist, and the menu of a page.
    var pickFor by remember { mutableStateOf<List<Song>?>(null) }
    var askNew by remember { mutableStateOf(false) }
    var renameId by remember { mutableStateOf<String?>(null) }
    var deleteId by remember { mutableStateOf<String?>(null) }
    var pageMenu by remember { mutableStateOf(false) }

    // ---- the lists as files: the list that is being written to a file (".m3u8" is not a type that every system knows, so the type is the plain "any file"
    // and the name carries the ending), and the file that a list is made from.
    val scope = rememberCoroutineScope()
    var exportId by remember { mutableStateOf<String?>(null) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { target: Uri? ->
        val list = exportId?.let { data.playlist(it) }
        exportId = null
        if (target != null && list != null) {
            val text = m3uForList(list, data.library)
            scope.launch {
                val ok = withContext(Dispatchers.IO) { writeText(ctx, target, text) }
                Toast.makeText(ctx, ctx.getString(if (ok) R.string.playlist_exported else R.string.playlist_export_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u: Uri? ->
        if (u != null) {
            scope.launch {
                val source = withContext(Dispatchers.IO) { readM3uFile(ctx, u) }
                val message = if (source == null) {
                    ctx.getString(R.string.playlist_import_failed)
                } else {
                    val songs = data.library.songs
                    val match = withContext(Dispatchers.Default) { matchM3u(source.file.entries, songs) }
                    if (match.songs.isEmpty()) {
                        ctx.getString(R.string.playlist_import_none)
                    } else {
                        val name = m3uListName(source.file, source.fileName, ctx.getString(R.string.playlist_default_name))
                        val made = data.createPlaylist(name, match.songs)
                        when {
                            made == null -> ctx.getString(R.string.playlist_limit)
                            match.missing > 0 -> ctx.getString(R.string.playlist_imported_missing, made.name, match.songs.size, match.missing)
                            else -> ctx.getString(R.string.playlist_imported, made.name, match.songs.size)
                        }
                    }
                }
                Toast.makeText(ctx, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    // ---- the permission to read the audio files
    val permission = remember { audioPermission() }
    var granted by remember { mutableStateOf(hasAudioPermission(ctx)) }
    var refused by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        if (!ok) refused = true
    }
    val activity = remember(ctx) { ctx.findActivity() }
    // After the system has refused twice it does not ask any more: the only way left is the settings of the app.
    val blocked = refused && !granted && activity != null && !activity.shouldShowRequestPermissionRationale(permission)
    // The permission may have been given (or taken back) in the settings of the system: it is looked at again whenever the app comes forward.
    val owner = remember(ctx) { ctx.findActivity() as? ComponentActivity }
    DisposableEffect(owner) {
        val observer = object : LifecycleEventObserver {
            override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
                if (event == Lifecycle.Event.ON_RESUME) {
                    val now = hasAudioPermission(ctx)
                    granted = now
                    if (now) data.scan(RESCAN_AFTER_MS)
                }
            }
        }
        owner?.lifecycle?.addObserver(observer)
        onDispose { owner?.lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(granted) {
        if (granted) {
            data.limit(settings.musicMinSeconds)
            data.scan(RESCAN_AFTER_MS)
        }
    }

    // ---- what is on the screen
    val q = query.trim()
    val found by produceState(Found("", SearchResults.NONE), lib, q) {
        if (q.isEmpty()) {
            value = Found("", SearchResults.NONE)
        } else {
            // A moment is given to finish typing before the whole library is searched.
            delay(150)
            value = Found(q, withContext(Dispatchers.Default) { searchLibrary(lib, q) })
        }
    }
    // The long lists are put in order on another thread. What was made for an older library or order is still shown (the list is whole in itself)
    // until the new one is ready; the runs of letters belong to a library, so they are used only for the one they were made for.
    val wantSongs = section == MusicSection.SONGS && q.isEmpty() && !lib.isEmpty
    val listing by produceState<SongListing?>(null, lib, sort, wantSongs) {
        if (wantSongs) value = withContext(Dispatchers.Default) { listSongs(lib.songs, sort) }
    }
    val wantRuns = !lib.isEmpty && q.isEmpty() && (section == MusicSection.ALBUMS || section == MusicSection.ARTISTS)
    val runs by produceState<Pair<Library, NameRuns>?>(null, lib, wantRuns) {
        if (wantRuns) value = withContext(Dispatchers.Default) { Pair(lib, nameRuns(lib)) }
    }
    val liked = remember(data.hearts, lib) { data.favouriteSongs() }
    val played = remember(data.played, lib) { data.playedSongs() }
    val lists = data.playlists
    val foundLists = remember(lists, q) { if (q.isEmpty()) emptyList() else searchPlaylists(lists, q) }

    val ui = remember(ctx, hub, data) {
        MusicUi(
            ctx, hub, data,
            push = { key -> stack = stack + key },
            askList = { songs -> pickFor = songs },
            askRename = { id -> renameId = id },
            askDelete = { id -> deleteId = id },
            askTool = onTool
        )
    }
    val page = stack.lastOrNull()
    SideEffect { ui.page = page }
    // "Refresh the list" says when it is done, also when there was nothing new (the lists then stay as they are, and nothing else would show that it ran).
    var rescanAsked by remember { mutableStateOf(false) }
    LaunchedEffect(data.scanning) {
        if (rescanAsked && !data.scanning) {
            rescanAsked = false
            Toast.makeText(ctx, ctx.getString(R.string.music_rescanned, ui.songs(data.library.songs.size)), Toast.LENGTH_SHORT).show()
        }
    }
    val album = page?.takeIf { it.startsWith(ALBUM) }?.let { lib.album(it.substring(ALBUM.length)) }
    val artist = page?.takeIf { it.startsWith(ARTIST) }?.let { lib.artist(it.substring(ARTIST.length)) }
    val folder = page?.takeIf { it.startsWith(FOLDER) }?.let { lib.folder(it.substring(FOLDER.length)) }
    val playlist = page?.takeIf { it.startsWith(PLAYLIST) }?.let { data.playlist(it.substring(PLAYLIST.length)) }
    // The songs of the playlist that the device has; the rest of its songs are counted as missing.
    val playlistSongs = remember(playlist, lib) { if (playlist == null) emptyList() else songsOfPlaylist(playlist, lib) }
    val onPage = album != null || artist != null || folder != null || playlist != null
    // A page that is not in the library (after a new look at the device, a file that was deleted) is closed, and so is the page of a playlist that was deleted.
    LaunchedEffect(stack, lib, data.loaded, onPage) {
        if (stack.isNotEmpty() && data.loaded && !onPage) stack = stack.dropLast(1)
    }
    BackHandler(enabled = stack.isNotEmpty()) { stack = stack.dropLast(1) }
    BackHandler(enabled = stack.isEmpty() && query.isNotEmpty()) { query = "" }
    LaunchedEffect(section, q.isEmpty()) { topState.scrollToItem(0) }
    LaunchedEffect(page) { pageState.scrollToItem(0) }

    val pageTitle = when {
        album != null -> album.title ?: ui.unknownAlbum
        artist != null -> artist.name ?: ui.unknownArtist
        folder != null -> ui.folderName(folder)
        playlist != null -> playlist.name
        else -> stringResource(R.string.music_title)
    }

    if (askMin) {
        MinSecondsDialog(
            current = settings.musicMinSeconds,
            onPick = { seconds ->
                askMin = false
                settings.updateMusicMinSeconds(seconds)
                data.limit(settings.musicMinSeconds)
            },
            onDismiss = { askMin = false }
        )
    }
    if (askClear) {
        AlertDialog(
            onDismissRequest = { askClear = false },
            title = { Text(stringResource(R.string.music_history_clear)) },
            text = { Text(stringResource(R.string.clear_body)) },
            confirmButton = {
                TextButton(onClick = { askClear = false; data.clearHistory() }) { Text(stringResource(R.string.clear)) }
            },
            dismissButton = { TextButton(onClick = { askClear = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }
    PlaylistPicker(pickFor, data) { pickFor = null }
    if (askNew) {
        PlaylistNameDialog(
            title = R.string.playlist_new,
            initial = "",
            confirm = R.string.create,
            onSave = { name ->
                askNew = false
                val made = data.createPlaylist(name, emptyList())
                val message = if (made != null) ctx.getString(R.string.playlist_created, made.name) else ctx.getString(R.string.playlist_limit)
                Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
            },
            onDismiss = { askNew = false }
        )
    }
    val renaming = renameId?.let { data.playlist(it) }
    if (renaming != null) {
        PlaylistNameDialog(
            title = R.string.playlist_rename_title,
            initial = renaming.name,
            confirm = R.string.save,
            onSave = { name ->
                renameId = null
                data.renamePlaylist(renaming.id, name)
            },
            onDismiss = { renameId = null }
        )
    }
    val deleting = deleteId?.let { data.playlist(it) }
    if (deleting != null) {
        AlertDialog(
            onDismissRequest = { deleteId = null },
            title = { Text(stringResource(R.string.playlist_delete_title)) },
            text = { Text(stringResource(R.string.playlist_delete_body, deleting.name)) },
            confirmButton = {
                TextButton(onClick = { deleteId = null; data.deletePlaylist(deleting.id) }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { deleteId = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }

    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection).washBackground(),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            LargeTopAppBar(
                title = { Text(pageTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    if (onPage) {
                        IconButton(onClick = { stack = stack.dropLast(1) }) {
                            Ico(R.drawable.ic_arrow_back, stringResource(R.string.cd_back))
                        }
                    } else {
                        LogoTile(36.dp, Modifier.padding(start = 16.dp, end = 4.dp), stringResource(R.string.cd_logo))
                    }
                },
                actions = {
                    if (onPage) {
                        // A page of songs can be put into a playlist whole; a playlist can be renamed and deleted.
                        val wholePage = album?.songs ?: artist?.songs ?: folder?.songs ?: emptyList()
                        // The songs of the page that the tools work on: those of the page, or those of the playlist that the device has.
                        val toolSongs = if (playlist != null) playlistSongs else wholePage
                        Box {
                            IconButton(onClick = { pageMenu = true }) {
                                Ico(R.drawable.ic_more_vert, stringResource(R.string.cd_more))
                            }
                            DropdownMenu(expanded = pageMenu, onDismissRequest = { pageMenu = false }) {
                                if (playlist != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_rename)) },
                                        leadingIcon = { Ico(R.drawable.ic_edit) },
                                        onClick = { pageMenu = false; renameId = playlist.id }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.playlist_export)) },
                                        leadingIcon = { Ico(R.drawable.ic_download) },
                                        onClick = { pageMenu = false; exportId = playlist.id; exporter.launch(m3uFileName(playlist.name)) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.delete)) },
                                        leadingIcon = { Ico(R.drawable.ic_trash) },
                                        onClick = { pageMenu = false; deleteId = playlist.id }
                                    )
                                } else if (wholePage.isNotEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.playlist_add)) },
                                        leadingIcon = { Ico(R.drawable.ic_playlist_add) },
                                        onClick = { pageMenu = false; pickFor = wholePage }
                                    )
                                }
                                if (toolSongs.isNotEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.page_tags)) },
                                        leadingIcon = { Ico(R.drawable.ic_tag) },
                                        onClick = { pageMenu = false; ui.tagsOf(toolSongs) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.page_rename)) },
                                        leadingIcon = { Ico(R.drawable.ic_edit) },
                                        onClick = { pageMenu = false; ui.renameAll(toolSongs) }
                                    )
                                }
                            }
                        }
                    } else if (granted) {
                        if (section == MusicSection.SONGS && q.isEmpty() && !lib.isEmpty) {
                            SongSortButton(sort) { settings.updateMusicSort(it) }
                        }
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Ico(R.drawable.ic_more_vert, stringResource(R.string.cd_more))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.music_rescan)) },
                                    leadingIcon = { Ico(R.drawable.ic_refresh) },
                                    onClick = { menu = false; rescanAsked = true; data.scan() }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.music_menu_min)) },
                                    leadingIcon = { Ico(R.drawable.ic_filter) },
                                    onClick = { menu = false; askMin = true }
                                )
                                if (section == MusicSection.HISTORY && data.played.isNotEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.music_history_clear)) },
                                        leadingIcon = { Ico(R.drawable.ic_trash) },
                                        onClick = { menu = false; askClear = true }
                                    )
                                }
                            }
                        }
                    }
                },
                scrollBehavior = scroll,
                colors = TopAppBarDefaults.largeTopAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent
                )
            )
        },
        bottomBar = bottomBar
    ) { pad ->
        when {
            !granted -> Column(
                Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.Center
            ) {
                MusicNotice(
                    R.drawable.ic_music_note,
                    stringResource(R.string.music_permission_title),
                    stringResource(if (blocked) R.string.music_permission_blocked else R.string.music_permission_body)
                ) {
                    Spacer(Modifier.height(20.dp))
                    if (blocked) {
                        Button(onClick = {
                            ctx.startActivity(
                                Intent(
                                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", ctx.packageName, null)
                                )
                            )
                        }) {
                            Text(stringResource(R.string.music_permission_settings))
                        }
                    } else {
                        Button(onClick = { ask.launch(permission) }) { Text(stringResource(R.string.music_permission_allow)) }
                    }
                }
            }

            !data.loaded -> Column(
                Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.Center
            ) {
                MusicNotice(R.drawable.ic_music_note, stringResource(R.string.music_scanning), "") {
                    Spacer(Modifier.height(20.dp))
                    CircularProgressIndicator()
                }
            }

            lib.isEmpty -> Column(
                Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.Center
            ) {
                MusicNotice(
                    R.drawable.ic_music_note,
                    stringResource(R.string.music_empty_title),
                    stringResource(R.string.music_empty_body)
                ) {
                    Spacer(Modifier.height(20.dp))
                    OutlinedButton(onClick = { rescanAsked = true; data.scan() }) { Text(stringResource(R.string.music_rescan)) }
                    TextButton(onClick = { askMin = true }) { Text(stringResource(R.string.music_menu_min)) }
                }
            }

            onPage -> LazyColumn(
                modifier = Modifier.padding(pad).fillMaxSize(),
                state = pageState,
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                when {
                    album != null -> albumPage(album, ui)
                    artist != null -> artistPage(artist, ui)
                    folder != null -> folderPage(folder, ui)
                    playlist != null -> playlistPage(playlist, playlistSongs, playlist.size - playlistSongs.size, ui)
                    else -> Unit
                }
            }

            else -> LazyColumn(
                modifier = Modifier.padding(pad).fillMaxSize(),
                state = topState,
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                item(key = "search", contentType = KIND_SEARCH) {
                    SearchField(
                        value = query,
                        hint = stringResource(R.string.music_search_hint),
                        onChange = { query = it },
                        onDone = { focus.clearFocus() }
                    )
                }
                if (q.isNotEmpty()) {
                    if (found.query == q && found.results.isEmpty && foundLists.isEmpty()) {
                        item(key = "found-none", contentType = KIND_NOTICE) { Hint(R.string.no_results, R.string.music_no_results_hint) }
                    } else {
                        searchRows(found.results, foundLists, ui)
                    }
                } else {
                    item(key = "chips", contentType = KIND_CHIPS) { SectionChips(section) { settings.updateMusicSection(it) } }
                    when (section) {
                        MusicSection.SONGS -> {
                            val l = listing
                            if (l != null) {
                                item(key = "play", contentType = KIND_PLAY) { PlayShuffleBar({ hub.playInOrder(l.songs) }, { hub.playShuffled(l.songs) }) }
                                songList(l, ui)
                            }
                        }

                        // The lists are drawn from the library the runs of letters were made for: when the library is read again, the lists stay on the
                        // screen as they are until the runs of the new one are ready (a list that were blanked in between would be torn down and built again).
                        MusicSection.ALBUMS -> {
                            val r = runs
                            if (r != null) albumList(r.first.albums, r.second.albums, ui)
                        }

                        MusicSection.ARTISTS -> {
                            val r = runs
                            if (r != null) artistList(r.first.artists, r.second.artists, ui)
                        }

                        MusicSection.PLAYLISTS -> {
                            item(key = "playlist-new", contentType = KIND_NEW) { NewPlaylistRow { askNew = true } }
                            item(key = "playlist-import", contentType = KIND_NEW) { ImportPlaylistRow { importer.launch(arrayOf("*/*")) } }
                            if (lists.isEmpty()) {
                                item(key = "playlists-empty", contentType = KIND_NOTICE) {
                                    MusicNotice(
                                        R.drawable.ic_playlist,
                                        stringResource(R.string.playlists_empty_title),
                                        stringResource(R.string.playlists_empty_body)
                                    )
                                }
                            } else {
                                playlistRows(lists, ui, "playlist-")
                            }
                        }

                        MusicSection.FOLDERS -> folderRows(lib.folders, ui, "folder-")

                        MusicSection.FAVOURITES -> {
                            if (liked.isEmpty()) {
                                item(key = "favourites-empty", contentType = KIND_NOTICE) {
                                    MusicNotice(
                                        R.drawable.ic_heart,
                                        stringResource(R.string.music_favourites_empty_title),
                                        stringResource(R.string.music_favourites_empty_body)
                                    )
                                }
                            } else {
                                item(key = "play", contentType = KIND_PLAY) { PlayShuffleBar({ hub.playInOrder(liked) }, { hub.playShuffled(liked) }) }
                                songRows(liked, 0, liked.size, ui) { ui.songLine(it) }
                            }
                        }

                        MusicSection.HISTORY -> {
                            if (played.isEmpty()) {
                                item(key = "history-empty", contentType = KIND_NOTICE) {
                                    MusicNotice(
                                        R.drawable.ic_history,
                                        stringResource(R.string.music_history_empty_title),
                                        stringResource(R.string.music_history_empty_body)
                                    )
                                }
                            } else {
                                historyRows(played, ui)
                            }
                        }
                    }
                }
            }
        }
    }
}
