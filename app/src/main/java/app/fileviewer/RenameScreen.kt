package app.fileviewer

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * The screen where the files of songs are named after their tags. The names are worked out in RenameLogic.kt and shown before anything is renamed; the
 * rename itself is a change of the name that the media store holds for the file (with the right that the system gives for the files, asked once), and
 * what the person marked or made under the old names (hearts, history, playlists) follows to the new ones (see [MusicData.rekey]).
 */

/** A file that was not renamed, and the words for why. */
class RenameFailure(val name: String, val reason: Int)

/** How the renaming went. [changes] maps the key of every song that was renamed to its new key. */
class RenameReport(val changes: Map<String, String>, val failed: List<RenameFailure>)

/** The folder a song lies in, as the names are taken in it. */
private fun groupOf(song: Song): String = song.volume + "/" + song.folder

/** Renames the files; reads nothing from the screen. Slow: not for the main thread. */
private fun renameFiles(ctx: Context, jobs: List<Pair<Song, String>>): RenameReport {
    val changes = LinkedHashMap<String, String>()
    val failed = ArrayList<RenameFailure>()
    for ((song, newName) in jobs) {
        val reason = try {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, newName) }
            val rows = ctx.contentResolver.update(Uri.parse(song.uri), values, null, null)
            if (rows > 0) 0 else R.string.rename_why_refused
        } catch (e: SecurityException) {
            R.string.rename_why_denied
        } catch (e: IllegalStateException) {
            R.string.rename_why_refused
        } catch (e: IllegalArgumentException) {
            R.string.rename_why_refused
        } catch (e: Exception) {
            R.string.rename_why_other
        }
        if (reason == 0) changes[song.key] = songKey(song.volume, song.folder, newName, song.id) else failed.add(RenameFailure(song.fileName, reason))
    }
    return RenameReport(changes, failed)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RenameScreen(songs: List<Song>, data: MusicData, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    var template by rememberSaveable { mutableStateOf(NAME_PRESETS[0]) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<RenameReport?>(null) }
    var denied by remember { mutableStateOf(false) }

    // The names that the files of each folder have now, so that a new name never takes the place of another file.
    val library = data.library
    val taken = remember(library, songs) {
        val groups = songs.map { groupOf(it) }.toSet()
        library.songs.filter { groupOf(it) in groups }.groupBy({ groupOf(it) }, { it.fileName })
    }
    val usable = isUsableTemplate(template)
    val plan = remember(template, songs, taken) {
        if (!usable) {
            emptyList()
        } else {
            planRenames(songs.map { RenameSource(it.uri, groupOf(it), it.fileName, tokensOf(it)) }, template, taken)
        }
    }
    val changes = plan.count { it.state == RenameState.CHANGE }
    val supported = canAskWriteRight()

    fun startRenaming() {
        val byUri = songs.associateBy { it.uri }
        val jobs = plan.filter { it.state == RenameState.CHANGE }.mapNotNull { p -> byUri[p.key]?.let { Pair(it, p.newName) } }
        if (jobs.isEmpty() || busy) return
        busy = true
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) { renameFiles(ctx, jobs) }
            } catch (e: Exception) {
                RenameReport(emptyMap(), listOf(RenameFailure("", R.string.rename_why_other)))
            }
            // What was marked or made under the old names follows the files before the library is read again.
            data.rekey(result.changes)
            data.scan()
            busy = false
            report = result
        }
    }

    val grant = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) startRenaming() else denied = true
    }
    LaunchedEffect(denied) {
        if (denied) {
            snack.showSnackbar(ctx.getString(R.string.batch_denied))
            denied = false
        }
    }
    BackHandler { if (!busy) onClose() }

    Scaffold(
        modifier = Modifier.washBackground().imePadding(),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.rename_screen), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        Text(
                            stringResource(R.string.batch_count, songs.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { if (!busy) onClose() }) { Ico(R.drawable.ic_arrow_back, stringResource(R.string.cd_back)) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.navigationBarsPadding()) {
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth()) else Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.rename_will, changes, songs.size),
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = { confirm = true },
                        enabled = supported && usable && changes > 0 && !busy,
                        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp)
                    ) { Text(stringResource(R.string.rename_apply)) }
                }
            }
        }
    ) { pad ->
        LazyColumn(
            Modifier.padding(pad).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (!supported) {
                item(key = "old-android") { Banner(R.drawable.ic_warning, stringResource(R.string.rename_old_android), warn = true) }
            }
            item(key = "template") {
                OutlinedTextField(
                    value = template,
                    onValueChange = { template = it.take(120) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.rename_template)) },
                    supportingText = { Text(if (usable) stringResource(R.string.rename_template_hint) else stringResource(R.string.rename_unusable)) },
                    isError = !usable,
                    enabled = !busy,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done)
                )
            }
            item(key = "presets") {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (p in NAME_PRESETS) {
                        FilterChip(selected = template == p, onClick = { template = p }, label = { Text(p) }, enabled = !busy)
                    }
                }
            }
            item(key = "tokens") {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (t in NameToken.entries) {
                        AssistChip(
                            onClick = { template = (template + "{" + t.tag + "}").take(120) },
                            label = { Text("{" + t.tag + "}") },
                            enabled = !busy
                        )
                    }
                }
            }
            if (usable) {
                items(plan.size, key = { "plan-" + plan[it].key }) { i ->
                    val p = plan[i]
                    Column(Modifier.fillMaxWidth()) {
                        Text(
                            p.oldName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        when (p.state) {
                            RenameState.CHANGE -> Text(
                                p.newName,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            RenameState.SAME -> Text(
                                stringResource(R.string.rename_same),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            RenameState.EMPTY -> Text(
                                stringResource(R.string.rename_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
            item(key = "end") { Spacer(Modifier.height(8.dp)) }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.rename_confirm_title)) },
            text = { Text(stringResource(R.string.rename_confirm_body, changes)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirm = false
                        val byUri = songs.associateBy { it.uri }
                        val uris = plan.filter { it.state == RenameState.CHANGE }.mapNotNull { p -> byUri[p.key]?.let { Uri.parse(it.uri) } }
                        val request = writeRequest(ctx, uris)
                        if (request != null) grant.launch(IntentSenderRequest.Builder(request).build()) else denied = true
                    }
                ) { Text(stringResource(R.string.rename_apply)) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }
    report?.let { r ->
        AlertDialog(
            onDismissRequest = { report = null; onClose() },
            title = { Text(stringResource(if (r.failed.isEmpty()) R.string.batch_done else R.string.batch_done_trouble)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.rename_done_body, r.changes.size, r.failed.size))
                    for (f in r.failed) {
                        Text(
                            (if (f.name.isEmpty()) "" else f.name + ": ") + stringResource(f.reason),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { report = null; onClose() }) { Text(stringResource(R.string.close)) } }
        )
    }
}
