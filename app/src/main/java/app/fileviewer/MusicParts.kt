package app.fileviewer

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * What the menu of a song can do. One of it serves a whole list (the rows are not given a handful of functions each): every call is told the
 * song. A song is not sent to the page it is already on, and a song without an artist (or an album) has no page to go to.
 */
@Stable
interface SongMenu {
    fun playNext(song: Song)

    fun addToQueue(song: Song)

    fun toggleHeart(song: Song)

    fun addToPlaylist(song: Song)

    /** True on the page of a playlist, where a song can be taken out of the list and moved in it. */
    fun onPlaylistPage(): Boolean

    fun removeFromPlaylist(song: Song)

    /** Whether the song has a song to pass on the page of a playlist: [step] is -1 for the one above it and 1 for the one below it. */
    fun canMoveInPlaylist(song: Song, step: Int): Boolean

    fun moveInPlaylist(song: Song, step: Int)

    fun canGoToAlbum(song: Song): Boolean

    fun goToAlbum(song: Song)

    fun canGoToArtist(song: Song): Boolean

    fun goToArtist(song: Song)

    fun share(song: Song)

    /** Opens the editor of the tags of the song. */
    fun editTags(song: Song)

    /** Opens the screen that names the file of the song after its tags. */
    fun renameByTags(song: Song)

    /** Opens the screen that cuts a piece out of the song. */
    fun trim(song: Song)
}

private fun sectionLabel(s: MusicSection): Int = when (s) {
    MusicSection.SONGS -> R.string.music_section_songs
    MusicSection.ALBUMS -> R.string.music_section_albums
    MusicSection.ARTISTS -> R.string.music_section_artists
    MusicSection.PLAYLISTS -> R.string.music_section_playlists
    MusicSection.FOLDERS -> R.string.music_section_folders
    MusicSection.FAVOURITES -> R.string.music_section_favourites
    MusicSection.HISTORY -> R.string.music_section_history
}

/**
 * The parts of the music tab as a row of chips; the one that is open has a tick. It is a plain row that scrolls sideways (there are seven chips):
 * a lazy row inside a lazy list is one more layout that has to be taken apart and put together with every row of the list around it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SectionChips(selected: MusicSection, onSelect: (MusicSection) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for (s in MusicSection.entries) {
            FilterChip(
                selected = selected == s,
                onClick = { onSelect(s) },
                label = { Text(stringResource(sectionLabel(s))) },
                leadingIcon = if (selected == s) {
                    { Ico(R.drawable.ic_check, null, Modifier.size(18.dp)) }
                } else {
                    null
                }
            )
        }
    }
}

/** "Play" and "Shuffle" side by side, above a list of songs. */
@Composable
fun PlayShuffleBar(onPlay: () -> Unit, onShuffle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Button(onClick = onPlay, modifier = Modifier.weight(1f).height(48.dp)) {
            Ico(R.drawable.ic_play, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.music_play))
        }
        FilledTonalButton(onClick = onShuffle, modifier = Modifier.weight(1f).height(48.dp)) {
            Ico(R.drawable.ic_shuffle, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.music_shuffle))
        }
    }
}

/** A heading in a list, in the style of [SectionHeader] but with a text that is not a resource (a name, a count). */
@Composable
fun TextHeader(text: String) {
    Text(
        text,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 6.dp),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary
    )
}

/** A centred panel with a round icon, a title and a text, and the buttons under them: the permission, nothing found. */
@Composable
fun MusicNotice(
    iconRes: Int,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    actions: @Composable ColumnScope.() -> Unit = {}
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(72.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Ico(iconRes, null, Modifier.size(32.dp), MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(20.dp))
        actions()
    }
}

/** The card that a row of a list is: rounded, a little lighter than the screen, and it answers a tap. */
@Composable
private fun RowCard(onClick: () -> Unit, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(cardColor())
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

/** The two lines of a row: the name above, what is to be said about it below. */
@Composable
private fun RowScope.TitleLines(title: String, detail: String) {
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
        Text(
            detail,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun AlbumRow(album: Album, title: String, detail: String, onClick: () -> Unit) {
    RowCard(onClick) {
        SongCover(album.coverSong(), 56.dp)
        Spacer(Modifier.width(14.dp))
        TitleLines(title, detail)
    }
}

@Composable
fun ArtistRow(name: String, detail: String, onClick: () -> Unit) {
    RowCard(onClick) {
        Box(
            Modifier.size(56.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Ico(R.drawable.ic_artist, null, Modifier.size(26.dp), MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.width(14.dp))
        TitleLines(name, detail)
    }
}

@Composable
fun FolderRow(title: String, detail: String, onClick: () -> Unit) {
    RowCard(onClick) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.tertiaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Ico(R.drawable.ic_folder, null, Modifier.size(26.dp), MaterialTheme.colorScheme.onTertiaryContainer)
        }
        Spacer(Modifier.width(14.dp))
        TitleLines(title, detail)
    }
}

/** A playlist in a list of them. The button at the end opens a menu to rename it or delete it. */
@Composable
fun PlaylistRow(title: String, detail: String, onClick: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    RowCard(onClick) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Ico(R.drawable.ic_playlist, null, Modifier.size(26.dp), MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Spacer(Modifier.width(14.dp))
        TitleLines(title, detail)
        Box {
            IconButton(onClick = { open = true }) {
                Ico(R.drawable.ic_more_vert, stringResource(R.string.cd_more))
            }
            if (open) {
                DropdownMenu(expanded = true, onDismissRequest = { open = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.action_rename)) },
                        leadingIcon = { Ico(R.drawable.ic_edit) },
                        onClick = {
                            open = false
                            onRename()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.delete)) },
                        leadingIcon = { Ico(R.drawable.ic_trash) },
                        onClick = {
                            open = false
                            onDelete()
                        }
                    )
                }
            }
        }
    }
}

/** The first row of the list of playlists: the one that makes a new playlist. */
@Composable
fun NewPlaylistRow(onClick: () -> Unit) {
    RowCard(onClick) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Ico(R.drawable.ic_add, null, Modifier.size(26.dp), MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.width(14.dp))
        Text(stringResource(R.string.playlist_new), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    }
}

/** The row under the one that makes a new playlist: the one that makes a playlist from a file. */
@Composable
fun ImportPlaylistRow(onClick: () -> Unit) {
    RowCard(onClick) {
        Box(
            Modifier.size(56.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Ico(R.drawable.ic_upload, null, Modifier.size(26.dp), MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.width(14.dp))
        Text(stringResource(R.string.playlist_import), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    }
}

/** What stands at the end of a playlist that has songs the device does not have: how many, and the button that takes them out of the list. */
@Composable
fun PlaylistMissing(text: String, onRemove: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = onRemove) { Text(stringResource(R.string.playlist_missing_remove)) }
    }
}

/**
 * A song in a list. A tap plays it (the screen decides what is queued with it), a long press or the button at the end opens the menu.
 * [number] is the number of the song on its album, shown in place of the cover on the page of an album; [current] marks the song that is
 * in the player, and [heart] a song that is a favourite. The menu is only put together while it is open: a list has many rows and most of them
 * never open it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongRow(
    song: Song,
    detail: String,
    number: Int?,
    current: Boolean,
    heart: Boolean,
    onClick: () -> Unit,
    menu: SongMenu
) {
    val haptic = LocalHapticFeedback.current
    var open by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(if (current) scheme.secondaryContainer else cardColor())
            .combinedClickable(
                onClick = onClick,
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    open = true
                }
            )
            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (number != null) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                if (current) {
                    Ico(R.drawable.ic_music_note, null, Modifier.size(22.dp), scheme.primary)
                } else {
                    Text(
                        if (number > 0) number.toString() else "–",
                        style = MaterialTheme.typography.labelLarge,
                        color = scheme.onSurfaceVariant
                    )
                }
            }
        } else {
            SongCover(song, 48.dp)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                song.title,
                style = MaterialTheme.typography.titleMedium,
                color = if (current) scheme.primary else scheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                detail,
                style = MaterialTheme.typography.bodyMedium,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (heart) {
            Spacer(Modifier.width(8.dp))
            Ico(R.drawable.ic_heart_filled, stringResource(R.string.cd_favourite), Modifier.size(16.dp), scheme.primary)
        }
        Text(
            formatClock(song.durationMs),
            modifier = Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onSurfaceVariant
        )
        Box {
            IconButton(onClick = { open = true }) {
                Ico(R.drawable.ic_more_vert, stringResource(R.string.cd_more))
            }
            if (open) SongMenuPopup(song, heart, menu) { open = false }
        }
    }
}

/** The menu of a song, as the list of its actions that open under the button of the row. */
@Composable
private fun SongMenuPopup(song: Song, heart: Boolean, menu: SongMenu, onDismiss: () -> Unit) {
    DropdownMenu(expanded = true, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.music_play_next)) },
            leadingIcon = { Ico(R.drawable.ic_skip_next) },
            onClick = {
                onDismiss()
                menu.playNext(song)
            }
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.music_add_queue)) },
            leadingIcon = { Ico(R.drawable.ic_queue) },
            onClick = {
                onDismiss()
                menu.addToQueue(song)
            }
        )
        DropdownMenuItem(
            text = { Text(stringResource(if (heart) R.string.music_favourite_remove else R.string.music_favourite_add)) },
            leadingIcon = { Ico(if (heart) R.drawable.ic_heart_filled else R.drawable.ic_heart) },
            onClick = {
                onDismiss()
                menu.toggleHeart(song)
            }
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.playlist_add)) },
            leadingIcon = { Ico(R.drawable.ic_playlist_add) },
            onClick = {
                onDismiss()
                menu.addToPlaylist(song)
            }
        )
        if (menu.onPlaylistPage()) {
            if (menu.canMoveInPlaylist(song, -1)) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.playlist_move_up)) },
                    leadingIcon = { Ico(R.drawable.ic_chevron_up) },
                    onClick = {
                        onDismiss()
                        menu.moveInPlaylist(song, -1)
                    }
                )
            }
            if (menu.canMoveInPlaylist(song, 1)) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.playlist_move_down)) },
                    leadingIcon = { Ico(R.drawable.ic_chevron_down) },
                    onClick = {
                        onDismiss()
                        menu.moveInPlaylist(song, 1)
                    }
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.playlist_remove_song)) },
                leadingIcon = { Ico(R.drawable.ic_trash) },
                onClick = {
                    onDismiss()
                    menu.removeFromPlaylist(song)
                }
            )
        }
        if (menu.canGoToAlbum(song)) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.music_go_album)) },
                leadingIcon = { Ico(R.drawable.ic_album) },
                onClick = {
                    onDismiss()
                    menu.goToAlbum(song)
                }
            )
        }
        if (menu.canGoToArtist(song)) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.music_go_artist)) },
                leadingIcon = { Ico(R.drawable.ic_artist) },
                onClick = {
                    onDismiss()
                    menu.goToArtist(song)
                }
            )
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.song_tags)) },
            leadingIcon = { Ico(R.drawable.ic_tag) },
            onClick = {
                onDismiss()
                menu.editTags(song)
            }
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.song_rename)) },
            leadingIcon = { Ico(R.drawable.ic_edit) },
            onClick = {
                onDismiss()
                menu.renameByTags(song)
            }
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.song_trim)) },
            leadingIcon = { Ico(R.drawable.ic_scissors) },
            onClick = {
                onDismiss()
                menu.trim(song)
            }
        )
        DropdownMenuItem(
            text = { Text(stringResource(R.string.action_share)) },
            leadingIcon = { Ico(R.drawable.ic_share) },
            onClick = {
                onDismiss()
                menu.share(song)
            }
        )
    }
}
