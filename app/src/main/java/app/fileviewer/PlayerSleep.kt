package app.fileviewer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

// The timer of sleep on the player (see SleepTimer.kt for what it does): the dialog in which it is set, and the small mark that shows it is running.

/**
 * The dialog of the timer. With no timer it lists the lengths and "at the end of this song"; with one running it says how long it has to go and
 * offers ten minutes more and turning it off, above the same list (a choice from it replaces the running timer).
 */
@Composable
fun SleepDialog(onDismiss: () -> Unit) {
    val kind = SleepTimer.kind
    val left = SleepTimer.remainingMs
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sleep_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (kind != SleepKind.OFF) {
                    Text(
                        if (kind == SleepKind.TIMER) stringResource(R.string.sleep_running, formatRemaining(left)) else stringResource(R.string.sleep_end_running),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (kind == SleepKind.TIMER) {
                            TextButton(onClick = { SleepTimer.addMinutes(SLEEP_ADD_MINUTES) }) {
                                Text(stringResource(R.string.sleep_more, SLEEP_ADD_MINUTES))
                            }
                        }
                        TextButton(onClick = {
                            SleepTimer.cancel()
                            onDismiss()
                        }) { Text(stringResource(R.string.sleep_off)) }
                    }
                }
                for (m in SLEEP_MINUTES) {
                    PickRow(null, stringResource(R.string.sleep_minutes, m), false, false, null) {
                        SleepTimer.startTimer(m)
                        onDismiss()
                    }
                }
                PickRow(null, stringResource(R.string.sleep_end_of_song), kind == SleepKind.END_OF_SONG, false, null) {
                    SleepTimer.startEndOfSong()
                    onDismiss()
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } }
    )
}

/** The mark on the player that tells the timer is running: a moon, and the time that is left (nothing but the moon for "at the end of the song"). A tap opens the dialog. */
@Composable
fun SleepChip(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val kind = SleepTimer.kind
    if (kind == SleepKind.OFF) return
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(scheme.primaryContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Ico(R.drawable.ic_sleep, null, Modifier.size(14.dp), scheme.onPrimaryContainer)
        if (kind == SleepKind.TIMER) {
            Spacer(Modifier.width(4.dp))
            Text(formatRemaining(SleepTimer.remainingMs), style = MaterialTheme.typography.labelMedium, color = scheme.onPrimaryContainer)
        }
    }
}
