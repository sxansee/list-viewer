package app.fileviewer

import android.app.Activity
import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * The screen where the tags of several songs are changed at once. What it knows and does is kept by [BatchModel]; what is written, and how, is decided in
 * BatchTags.kt (what each file gets) and TagSaver.kt (the safe write, one file after the other, each read back and checked).
 */

/** A file that could not be written, and the words for why. */
class BatchFailure(val name: String, val reason: Int)

/** How a batch went: the songs that were written, how many were already as asked, the files that failed, and whether the person stopped it. */
class BatchReport(val saved: List<Song>, val unchanged: Int, val failed: List<BatchFailure>, val stopped: Boolean)

/**
 * The tags of [songs] as the screen of a batch holds them. The files are read on the IO threads, and the results come back to the main thread, where the
 * state that the screen shows is changed. [scope] lives as long as the screen does.
 */
class BatchModel(context: Context, private val scope: CoroutineScope, val songs: List<Song>, private val saver: TagSaver) {
    private val app: Context = context.applicationContext
    private val byUri = songs.associateBy { it.uri }

    /** True while the files are being read. */
    var loading by mutableStateOf(true)
        private set

    /** The files that can be edited, in the order of the list. */
    var files by mutableStateOf<List<BatchFile>>(emptyList())
        private set

    /** How many files could not be read as audio with tags (they are left out). */
    var skipped by mutableStateOf(0)
        private set

    /** What the files say of each field. */
    var view by mutableStateOf<Map<TagField, BatchValue>>(emptyMap())
        private set

    var draft by mutableStateOf(BatchDraft())
        private set

    /** The picture that is to become the cover of every song, as it was made from what the person picked. */
    var newCover by mutableStateOf<TagCover?>(null)
        private set

    var coverBusy by mutableStateOf(false)
        private set

    /** True while the files are being written. */
    var busy by mutableStateOf(false)
        private set

    /** How many files the writing has got through. */
    var done by mutableStateOf(0)
        private set

    var report by mutableStateOf<BatchReport?>(null)
        private set

    /** A short message for the bottom of the screen (a string resource), and the way to take it down. */
    var notice by mutableStateOf<Int?>(null)
        private set

    /** True once the system has given the right to change the files. */
    var granted by mutableStateOf(false)
        private set

    @Volatile
    private var stop = false

    /** Reads the files. */
    suspend fun open() {
        val read = withContext(Dispatchers.IO) { songs.map { readOne(it) } }
        files = read.filterNotNull()
        skipped = read.count { it == null }
        view = batchView(files)
        loading = false
    }

    /** What a file holds, or null when it cannot be edited; never throws what a file or a provider can make it throw. */
    private fun readOne(song: Song): BatchFile? = try {
        val data = withLocalFile(app, Uri.parse(song.uri)) { f -> readTags(f, song.fileName) }
        BatchFile(song.uri, song.fileName, data.format, data.fields - TagField.LYRICS, data.cover != null)
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    // ---- the form

    fun type(field: TagField, text: String) {
        draft = draft.with(field, text, view[field])
    }

    fun clear(field: TagField) {
        draft = draft.clear(field)
    }

    fun setNumbering(on: Boolean) {
        draft = draft.copy(number = on)
    }

    fun setNumberFrom(n: Int) {
        draft = draft.copy(numberFrom = n.coerceIn(0, 9999))
    }

    fun setNumberTotal(on: Boolean) {
        draft = draft.copy(numberTotal = on)
    }

    fun removeCovers() {
        newCover = null
        draft = draft.copy(cover = CoverChange.Remove)
    }

    fun keepCovers() {
        newCover = null
        draft = draft.copy(cover = CoverChange.Keep)
    }

    fun pickCover(from: Uri) {
        if (coverBusy) return
        coverBusy = true
        scope.launch {
            val r = try {
                withContext(Dispatchers.IO) { prepareCover(app, from) }
            } catch (e: Exception) {
                CoverResult.Unreadable
            }
            coverBusy = false
            when (r) {
                is CoverResult.Ready -> {
                    newCover = r.cover
                    draft = draft.copy(cover = CoverChange.Replace(r.cover))
                }
                is CoverResult.TooBig -> notice = R.string.tag_cover_too_big
                is CoverResult.Unreadable -> notice = R.string.tag_cover_unreadable
            }
        }
    }

    fun reset() {
        newCover = null
        draft = BatchDraft()
    }

    /** How many files the form would change. */
    val changes: Int get() = batchChangeCount(files, draft)

    // ---- the right to change the files

    fun accessResult(ok: Boolean) {
        if (ok) {
            granted = true
            save()
        } else {
            notice = R.string.batch_denied
        }
    }

    fun noticeShown() {
        notice = null
    }

    fun dismissReport() {
        report = null
    }

    fun stopSaving() {
        stop = true
    }

    // ---- saving

    /** Writes the form into the files, one after the other; the report comes when the last is done (or the person has stopped it). */
    fun save() {
        if (busy || !granted) return
        val list = files
        val asked = draft
        if (batchChangeCount(list, asked) == 0) return
        busy = true
        stop = false
        done = 0
        scope.launch {
            val result = try {
                withContext(Dispatchers.IO) { writeAll(list, asked) }
            } catch (e: Exception) {
                BatchReport(emptyList(), 0, listOf(BatchFailure("", R.string.tag_why_internal)), false)
            }
            busy = false
            report = result
        }
    }

    private suspend fun writeAll(list: List<BatchFile>, asked: BatchDraft): BatchReport {
        val saved = ArrayList<Song>()
        val failed = ArrayList<BatchFailure>()
        var unchanged = 0
        var stopped = false
        for ((i, f) in list.withIndex()) {
            if (stop) {
                stopped = true
                break
            }
            val edit = batchEditOf(f, asked, i, list.size)
            if (edit.isEmpty()) {
                unchanged++
            } else {
                val song = byUri[f.key]
                val r = try {
                    saver.saveInPlace(UriDocument(app, Uri.parse(f.key)), f.key, f.name, edit, song?.size ?: -1L)
                } catch (e: Exception) {
                    SaveResult.Failed(SaveFailure.INTERNAL, e.toString())
                }
                when (r) {
                    is SaveResult.Saved -> if (song != null) saved.add(song)
                    is SaveResult.Unchanged -> unchanged++
                    is SaveResult.Failed -> failed.add(BatchFailure(f.name, reasonOf(r.failure)))
                }
            }
            withContext(Dispatchers.Main) { done = i + 1 }
        }
        return BatchReport(saved, unchanged, failed, stopped)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BatchTagsScreen(songs: List<Song>, data: MusicData, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val saver = remember { tagSaver(ctx) }
    val model = remember(songs) { BatchModel(ctx, scope, songs, saver) }
    val snack = remember { SnackbarHostState() }
    var leaving by remember { mutableStateOf(false) }

    LaunchedEffect(model) { model.open() }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            saver.sweep()
            clearTagReadCache(ctx)
        }
    }
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        model.accessResult(result.resultCode == Activity.RESULT_OK)
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked: Uri? ->
        if (picked != null) model.pickCover(picked)
    }
    val notice = model.notice
    val noticeText = if (notice != null) stringResource(notice) else null
    LaunchedEffect(notice) {
        if (notice != null && noticeText != null) {
            snack.showSnackbar(noticeText)
            model.noticeShown()
        }
    }
    // The songs that were written are looked at again by the system; the music tab follows once it has.
    val report = model.report
    LaunchedEffect(report) {
        if (report != null && report.saved.isNotEmpty()) rescanSongs(ctx, report.saved) { data.scan() }
    }

    val supported = canAskWriteRight()
    val askAccess: () -> Unit = {
        val request = writeRequest(ctx, model.files.map { Uri.parse(it.key) })
        if (request != null) grant.launch(IntentSenderRequest.Builder(request).build()) else model.accessResult(false)
    }
    val guardedClose: () -> Unit = {
        if (!model.busy) {
            if (!model.draft.isEmpty) leaving = true else onClose()
        }
    }
    BackHandler { guardedClose() }

    Scaffold(
        modifier = Modifier.washBackground().imePadding(),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.batch_screen), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        Text(
                            stringResource(R.string.batch_count, model.songs.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = guardedClose) { Ico(R.drawable.ic_arrow_back, stringResource(R.string.cd_back)) }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)
            )
        },
        bottomBar = {
            if (!model.loading) {
                BatchBar(
                    changes = model.changes,
                    total = model.files.size,
                    busy = model.busy,
                    done = model.done,
                    canSave = supported && model.changes > 0,
                    onReset = { model.reset() },
                    onStop = { model.stopSaving() },
                    onSave = { if (model.granted) model.save() else askAccess() }
                )
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            if (model.loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else if (model.files.isEmpty()) {
                MessageState(R.drawable.ic_warning, stringResource(R.string.batch_none_title), stringResource(R.string.batch_none_body)) {
                    OutlinedButton(onClick = onClose) { Text(stringResource(R.string.cd_back)) }
                }
            } else {
                BatchForm(model, supported, onPickCover = { pickImage.launch(arrayOf("image/*")) })
            }
        }
    }

    report?.let { r ->
        BatchReportDialog(r, onClose = {
            model.dismissReport()
            onClose()
        })
    }
    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            title = { Text(stringResource(R.string.batch_leave_title)) },
            text = { Text(stringResource(R.string.batch_leave_body)) },
            confirmButton = {
                TextButton(onClick = { leaving = false; onClose() }) { Text(stringResource(R.string.tag_discard)) }
            },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }
}

/** The bar at the bottom: how many files would change, and the buttons. While the files are written it shows how far it has got and lets it be stopped. */
@Composable
private fun BatchBar(
    changes: Int,
    total: Int,
    busy: Boolean,
    done: Int,
    canSave: Boolean,
    onReset: () -> Unit,
    onStop: () -> Unit,
    onSave: () -> Unit
) {
    Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.navigationBarsPadding()) {
            if (busy) {
                LinearProgressIndicator(progress = { done.toFloat() / total.coerceAtLeast(1) }, modifier = Modifier.fillMaxWidth())
            } else {
                Spacer(Modifier.height(4.dp))
            }
            Text(
                if (busy) stringResource(R.string.batch_saving, done, total) else stringResource(R.string.batch_changes, changes, total),
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (busy) {
                    OutlinedButton(onClick = onStop, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.batch_stop)) }
                } else {
                    OutlinedButton(onClick = onReset, enabled = changes > 0) { Text(stringResource(R.string.tag_reset)) }
                    Button(onClick = onSave, enabled = canSave, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.save)) }
                }
            }
        }
    }
}

/** The form: a note, the cover, the fields, the numbering and the songs in their order. */
@Composable
private fun BatchForm(model: BatchModel, supported: Boolean, onPickCover: () -> Unit) {
    val enabled = !model.busy
    val view = model.view
    val draft = model.draft
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!supported) {
            item(key = "old-android") { Banner(R.drawable.ic_warning, stringResource(R.string.batch_old_android), warn = true) }
        }
        item(key = "intro") {
            Text(
                stringResource(R.string.batch_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (model.skipped > 0) {
            item(key = "skipped") { Banner(R.drawable.ic_info, stringResource(R.string.batch_skipped, model.skipped), warn = false) }
        }
        item(key = "cover") { BatchCover(model, enabled, onPickCover) }
        for (row in BATCH_ROWS) {
            val shown = row.filter { it in view }
            if (shown.isEmpty()) continue
            item(key = "row-" + shown.joinToString("-") { it.name }) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (f in shown) BatchInput(model, f, Modifier.weight(1f), enabled)
                }
            }
        }
        if (TagField.YEAR in view && noteFor(TagField.YEAR, draft.typed[TagField.YEAR] ?: "") == FieldNote.YEAR_SHAPE) {
            item(key = "year-hint") {
                Text(
                    stringResource(R.string.tag_year_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        item(key = "numbering") { BatchNumbering(model, enabled) }
        item(key = "order-title") {
            Text(stringResource(R.string.batch_order_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        }
        val shownFiles = model.files.take(ORDER_SHOWN)
        items(shownFiles.size, key = { "file-" + shownFiles[it].key }) { i ->
            val f = shownFiles[i]
            val track = if (draft.number) batchTrackOf(i, draft.numberFrom).toString() + ".  " else ""
            Text(
                track + f.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (model.files.size > ORDER_SHOWN) {
            item(key = "more") {
                Text(
                    stringResource(R.string.batch_more, model.files.size - ORDER_SHOWN),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        item(key = "end") { Spacer(Modifier.height(8.dp)) }
    }
}

/** How many songs the list at the foot of the form names; a longer list is told by its length. */
private const val ORDER_SHOWN = 60

/** The fields in the rows they stand in: the pairs that belong together share a row. */
private val BATCH_ROWS: List<List<TagField>> = listOf(
    listOf(TagField.ARTIST),
    listOf(TagField.ALBUM_ARTIST),
    listOf(TagField.ALBUM),
    listOf(TagField.YEAR, TagField.GENRE),
    listOf(TagField.DISC, TagField.DISC_TOTAL),
    listOf(TagField.TRACK_TOTAL),
    listOf(TagField.COMPOSER),
    listOf(TagField.COMMENT)
)

/** One field of the form: what the songs have in common, or "different"; a cross takes the field away from every song. */
@Composable
private fun BatchInput(model: BatchModel, field: TagField, modifier: Modifier, enabled: Boolean) {
    val shown = model.view[field]
    val typed = model.draft.typed[field]
    val numeric = field == TagField.DISC || field == TagField.DISC_TOTAL || field == TagField.TRACK_TOTAL
    val text = typed ?: (if (shown is BatchValue.Same) shown.text else "")
    val clearing = typed != null && typed.isEmpty()
    val hasSomething = text.isNotEmpty() || shown is BatchValue.Mixed
    OutlinedTextField(
        value = text,
        onValueChange = { v -> model.type(field, if (numeric) v.filter { c -> c in '0'..'9' }.take(9) else v) },
        modifier = modifier,
        label = { Text(stringResource(labelOf(field)), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        placeholder = {
            if (clearing) {
                Text(stringResource(R.string.batch_will_clear), maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else if (shown is BatchValue.Mixed) {
                Text(stringResource(R.string.batch_different), maxLines = 1)
            }
        },
        trailingIcon = {
            if (hasSomething && !clearing) {
                IconButton(onClick = { model.clear(field) }, enabled = enabled) {
                    Ico(R.drawable.ic_close, stringResource(R.string.batch_clear_field), Modifier.size(18.dp))
                }
            }
        },
        enabled = enabled,
        singleLine = field != TagField.COMMENT,
        maxLines = if (field == TagField.COMMENT) 6 else 1,
        keyboardOptions = KeyboardOptions(
            capitalization = if (numeric || field == TagField.YEAR) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
            keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text,
            imeAction = ImeAction.Next
        )
    )
}

/** The numbering of the tracks in the order of the list. */
@Composable
private fun BatchNumbering(model: BatchModel, enabled: Boolean) {
    val d = model.draft
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.batch_numbering), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Switch(checked = d.number, onCheckedChange = { model.setNumbering(it) }, enabled = enabled)
            }
            if (d.number) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = d.numberFrom.toString(),
                        onValueChange = { v -> model.setNumberFrom(v.filter { c -> c in '0'..'9' }.take(4).toIntOrNull() ?: 0) },
                        modifier = Modifier.weight(0.4f),
                        label = { Text(stringResource(R.string.batch_number_from), maxLines = 1) },
                        enabled = enabled,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    Row(Modifier.weight(0.6f), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = d.numberTotal, onCheckedChange = { model.setNumberTotal(it) }, enabled = enabled)
                        Text(stringResource(R.string.batch_number_total), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

/** The cover of the songs: how many have one, the picture that is to be put in all of them, and the buttons. */
@Composable
private fun BatchCover(model: BatchModel, enabled: Boolean, onPick: () -> Unit) {
    val files = model.files
    val have = coverCount(files)
    val change = model.draft.cover
    val cover = model.newCover
    val bitmap by produceState<android.graphics.Bitmap?>(null, cover) {
        value = if (cover == null) null else withContext(Dispatchers.IO) { decodeCover(cover.data, 512) }
    }
    val remark = when (change) {
        is CoverChange.Replace -> stringResource(R.string.batch_cover_new)
        is CoverChange.Remove -> stringResource(R.string.batch_cover_going)
        else -> stringResource(R.string.batch_cover_have, have, files.size)
    }
    val canHold = files.any { supportsCover(it.format) }
    if (!canHold) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(
            Modifier.size(96.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            val shown = bitmap
            if (shown != null) {
                Image(shown.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            } else if (model.coverBusy) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            } else {
                Ico(R.drawable.ic_music_note, null, Modifier.size(40.dp), MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.tag_cover), style = MaterialTheme.typography.titleSmall)
            Text(remark, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(4.dp))
            Row {
                OutlinedButton(onClick = onPick, enabled = enabled && !model.coverBusy) { Text(stringResource(R.string.tag_cover_choose)) }
                if (change is CoverChange.Keep) {
                    if (have > 0) {
                        TextButton(onClick = { model.removeCovers() }, enabled = enabled) { Text(stringResource(R.string.tag_cover_remove)) }
                    }
                } else {
                    TextButton(onClick = { model.keepCovers() }, enabled = enabled) { Text(stringResource(R.string.batch_cover_undo)) }
                }
            }
        }
    }
}

/** What came of the batch: how many were written, how many were already right, and which failed and why. */
@Composable
private fun BatchReportDialog(r: BatchReport, onClose: () -> Unit) {
    val trouble = r.failed.isNotEmpty()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(if (trouble) R.string.batch_done_trouble else R.string.batch_done)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.batch_done_body, r.saved.size, r.unchanged, r.failed.size))
                if (r.stopped) Text(stringResource(R.string.batch_stopped))
                for (f in r.failed) {
                    Text(
                        (if (f.name.isEmpty()) "" else f.name + ": ") + stringResource(f.reason),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (trouble) Text(stringResource(R.string.tag_file_unchanged), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } }
    )
}
