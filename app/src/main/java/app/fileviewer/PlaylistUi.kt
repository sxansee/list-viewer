package app.fileviewer

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction

// The dialogs of the playlists (see Playlists.kt): the name of a list, and the choice of the list that songs are put in. They are used by the
// music tab and by the player, which is why they are not part of either.

/** Asks for the name of a playlist: a new one, or one that is renamed. [title] and [confirm] are string resources; [onSave] gets the name as it will be kept. */
@Composable
fun PlaylistNameDialog(title: Int, initial: String, confirm: Int, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(selectAll(initial)) }
    val focus = remember { FocusRequester() }
    val name = cleanPlaylistName(text.text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            Column {
                AutoFocus(focus)
                OutlinedTextField(
                    value = text,
                    onValueChange = { if (it.text.length <= PLAYLIST_NAME_MAX) text = it },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                    label = { Text(stringResource(R.string.playlist_name_hint)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (name.isNotEmpty()) onSave(name) })
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name) }, enabled = name.isNotEmpty()) { Text(stringResource(confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

/** The choice of the playlist for some songs: a new one at the top, then the lists of the person; [haveIt] holds the ids of the lists that have the song already (they carry a tick). */
@Composable
private fun AddToPlaylistDialog(
    lists: List<UserPlaylist>,
    haveIt: Set<String>,
    onPick: (UserPlaylist) -> Unit,
    onNew: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.playlist_add_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                PickRow(R.drawable.ic_playlist_add, stringResource(R.string.playlist_new), false, true, null) { onNew() }
                for (l in lists) {
                    PickRow(R.drawable.ic_playlist, l.name, l.id in haveIt, false, null) { onPick(l) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

/**
 * Puts [songs] into a playlist of the person's choice, or into a new one, and says what was done. It shows its dialogs while [songs] is not
 * null and not empty; [onDone] is called when it is over, whether the songs were put in or the person gave up.
 */
@Composable
fun PlaylistPicker(songs: List<Song>?, data: MusicData, onDone: () -> Unit) {
    if (songs.isNullOrEmpty()) return
    val ctx = LocalContext.current
    var naming by remember(songs) { mutableStateOf(false) }
    if (naming) {
        PlaylistNameDialog(
            title = R.string.playlist_new,
            initial = "",
            confirm = R.string.create,
            onSave = { name ->
                val made = data.createPlaylist(name, songs)
                val message = if (made != null) ctx.getString(R.string.playlist_created, made.name) else ctx.getString(R.string.playlist_limit)
                Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
                onDone()
            },
            onDismiss = { naming = false }
        )
        return
    }
    // The ticks are for the choice of one song: a list that has some of several songs is not "the list that has them".
    val haveIt = if (songs.size == 1) data.playlistsWith(songs[0]) else emptySet()
    AddToPlaylistDialog(
        lists = data.playlists,
        haveIt = haveIt,
        onPick = { list ->
            val added = data.addToPlaylist(list.id, songs)
            val message = when {
                added > 0 -> ctx.getString(R.string.playlist_added, list.name)
                list.keys.toHashSet().containsAll(songs.map { it.key }) -> ctx.getString(R.string.playlist_already, list.name)
                else -> ctx.getString(R.string.playlist_full, list.name)
            }
            Toast.makeText(ctx, message, Toast.LENGTH_SHORT).show()
            onDone()
        },
        onNew = { naming = true },
        onDismiss = onDone
    )
}
