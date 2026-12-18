package app.fileviewer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first

// The words of a song on the player: the lines, with the one that is sung marked when the words have times, and what is shown when there are none.

/** What is known about the words of the song that plays. */
sealed class LyricsState {
    /** Still being looked for. */
    object Loading : LyricsState()

    /** There are none (or the song is not in the library, so there is nothing to look them up by). */
    object None : LyricsState()

    /** [mine] is true when they are the ones that the person gave the app. */
    class Found(val lyrics: Lyrics, val mine: Boolean) : LyricsState()
}

/** What the person can do about the words: the three ways to give them, as buttons or menu items. */
class LyricsActions(val chooseFile: () -> Unit, val paste: () -> Unit, val chooseFolder: () -> Unit)

/**
 * The words of the song: the lines, or the notice with the buttons that give them when there are none. [position] says where the song is; it is a
 * function so that the screen is not drawn again at every moment of the song, only when the sung line changes.
 */
@Composable
fun LyricsPane(state: LyricsState, canAdd: Boolean, position: () -> Long, onSeek: (Long) -> Unit, actions: LyricsActions, modifier: Modifier = Modifier) {
    when (state) {
        is LyricsState.Loading -> Box(modifier)
        is LyricsState.None -> LyricsEmpty(canAdd, actions, modifier)
        is LyricsState.Found -> LyricsLines(state.lyrics, position, onSeek, modifier)
    }
}

/**
 * The lines of the words. With times, the line that is sung is brighter and bold and is kept a third of the way down the pane as the song goes, and a
 * tap on a line jumps to it; a hand on the list stops it from moving until the next line comes. Without times the words are just there to be read.
 */
@Composable
private fun LyricsLines(lyrics: Lyrics, position: () -> Long, onSeek: (Long) -> Unit, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    // Only the number of the line is read here, so that the lines are drawn again when it changes and not at every tick of the position.
    val place by rememberUpdatedState(position)
    val current by remember(lyrics) { derivedStateOf { lyrics.lineAt(place()) } }
    val listState = rememberLazyListState()
    var opening by remember(lyrics) { mutableStateOf(true) }
    LaunchedEffect(lyrics, current) {
        if (current >= 0 && !listState.isScrollInProgress) {
            // A list that has just appeared has not been measured yet: wait until it has a height to take a third of.
            val offset = snapshotFlow { listState.layoutInfo.viewportSize.height }.first { it > 0 } / 3
            if (opening) {
                // The pane has just opened at a place in the song: it is shown there at once, not scrolled to from the top.
                opening = false
                listState.scrollToItem(current, -offset)
            } else {
                listState.animateScrollToItem(current, -offset)
            }
        }
    }
    LazyColumn(
        modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(vertical = 32.dp, horizontal = 8.dp)
    ) {
        items(lyrics.lines.size, key = { it }) { i ->
            val line = lyrics.lines[i]
            val here = lyrics.synced && i == current
            val tap = if (lyrics.synced && line.timeMs >= 0L) Modifier.clickable { onSeek(line.timeMs) } else Modifier
            if (line.text.isEmpty()) {
                // A pause in the words, or a gap between verses.
                Spacer(Modifier.fillMaxWidth().height(14.dp))
            } else {
                Text(
                    line.text,
                    modifier = Modifier.fillMaxWidth().then(tap).padding(horizontal = 8.dp, vertical = 6.dp),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = if (here) FontWeight.Bold else FontWeight.Medium,
                    color = when {
                        !lyrics.synced -> scheme.onBackground.copy(alpha = 0.9f)
                        here -> scheme.onBackground
                        else -> scheme.onBackground.copy(alpha = 0.42f)
                    },
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

/** No words: what they are read from, and the buttons that give them (only when the song is in the library, so that the words can be kept for it). */
@Composable
private fun LyricsEmpty(canAdd: Boolean, actions: LyricsActions, modifier: Modifier) {
    Column(
        modifier.fillMaxSize().padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Ico(R.drawable.ic_lyrics, null, Modifier.size(36.dp), MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.lyrics_none_title), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.lyrics_none_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        if (canAdd) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = actions.chooseFile) { Text(stringResource(R.string.lyrics_choose_file)) }
            TextButton(onClick = actions.paste) { Text(stringResource(R.string.lyrics_paste)) }
            TextButton(onClick = actions.chooseFolder) { Text(stringResource(R.string.lyrics_folder)) }
        }
    }
}

/** The dialog in which the words are pasted. [onSave] gets the text as it was typed; the button works once there are words in it. */
@Composable
fun LyricsPasteDialog(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    val usable = remember(text) { parseLyrics(text) != null }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.lyrics_paste_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.length <= 100_000) text = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text(stringResource(R.string.lyrics_paste_hint)) },
                minLines = 6,
                maxLines = 12
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(text) }, enabled = usable) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}
