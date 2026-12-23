package app.fileviewer

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * The screen where the tags and the cover of a sound file are changed. It takes the place of the player while it is open, so the
 * player has let go of the file before anything is written. What the screen shows and does is kept by [TagModel]; what may be
 * written, and how, is decided in TagSaver.kt and TagForm.kt.
 */

/**
 * The editor of the tags of the file [uri]. [near] says which files of the queue come before and after it (the buttons at the top
 * go to them); [onSwitch] is called with the address of the one that was chosen. [onClose] leaves the editor.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagEditorScreen(uri: Uri, near: Neighbours?, onSwitch: (String) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val saver = remember { tagSaver(ctx) }
    val model = remember(uri) { TagModel(ctx, scope, uri, saver) }
    val snack = remember { SnackbarHostState() }
    var menu by remember { mutableStateOf(false) }
    var fixing by remember { mutableStateOf(false) }
    var undoing by remember { mutableStateOf(false) }
    // What is to be done once the person has said what becomes of the tags that were not saved.
    var leaving by remember { mutableStateOf<(() -> Unit)?>(null) }
    // The save whose copy of the original is being written to a document of the person's choosing.
    var original by remember { mutableStateOf<UndoEntry?>(null) }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked: Uri? ->
        if (picked != null) model.pickCover(picked)
    }
    val grant = rememberLauncherForActivityResult(remember { OpenDocumentToChange() }) { picked: Uri? ->
        model.accessPicked(picked)
    }
    val copyTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { target: Uri? ->
        if (target != null) model.saveCopyTo(target)
    }
    val coverTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { target: Uri? ->
        if (target != null) model.exportCover(target)
    }
    val originalTo = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { target: Uri? ->
        val e = original
        original = null
        if (target != null && e != null) model.exportOriginal(e, target)
    }
    // A song of the music tab is a file of the media store: the system asks the person itself (one dialog), and the same address comes back as the right.
    val mediaGrant = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        model.accessPicked(if (result.resultCode == Activity.RESULT_OK) uri else null)
    }
    val askAccess = {
        if (isMediaUri(uri)) {
            // The picker cannot grant the right to a file of the media store (what it hands back is another address).
            val request = writeRequest(ctx, listOf(uri))
            if (request != null) mediaGrant.launch(IntentSenderRequest.Builder(request).build()) else model.accessUnavailable()
        } else {
            grant.launch(uri)
        }
    }

    LaunchedEffect(model) { model.open() }
    // Whatever an earlier run left behind (copies that nobody can use any more) is cleared once.
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            saver.sweep()
            clearTagReadCache(ctx)
        }
    }

    val notice = model.notice
    val noticeText = if (notice != null) stringResource(notice.text) else null
    val undoLabel = stringResource(R.string.undo)
    LaunchedEffect(notice) {
        if (notice != null && noticeText != null) {
            val r = snack.showSnackbar(
                message = noticeText,
                actionLabel = if (notice.undo) undoLabel else null,
                duration = if (notice.undo) SnackbarDuration.Long else SnackbarDuration.Short
            )
            model.noticeShown(notice)
            if (notice.undo && r == SnackbarResult.ActionPerformed) model.undoLast()
        }
    }

    // Leaving with tags that were not saved asks first; while something is being written nothing is left.
    val guard: (() -> Unit) -> Unit = { action ->
        if (!model.busy) {
            if (model.changed) leaving = action else action()
        }
    }
    BackHandler { guard(onClose) }

    val ready = model.load is TagLoad.Ready
    val subtitle = listOfNotNull(
        model.fileName.takeIf { it.isNotEmpty() },
        near?.let { it.position.toString() + " / " + it.total }
    ).joinToString("  ·  ")

    Scaffold(
        modifier = Modifier.washBackground().imePadding(),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.tag_screen), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        if (subtitle.isNotEmpty()) {
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { guard(onClose) }) { Ico(R.drawable.ic_arrow_back, stringResource(R.string.cd_back)) }
                },
                actions = {
                    if (near != null) {
                        IconButton(
                            onClick = { near.previous?.let { target -> guard { onSwitch(target) } } },
                            enabled = near.previous != null && !model.busy
                        ) { Ico(R.drawable.ic_chevron_left, stringResource(R.string.cd_prev_track)) }
                        IconButton(
                            onClick = { near.next?.let { target -> guard { onSwitch(target) } } },
                            enabled = near.next != null && !model.busy
                        ) { Ico(R.drawable.ic_chevron_right, stringResource(R.string.cd_next_track)) }
                    }
                    Box {
                        IconButton(onClick = { menu = true }) { Ico(R.drawable.ic_more_vert, stringResource(R.string.cd_more)) }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.tag_fix_title)) },
                                enabled = ready && !model.busy,
                                onClick = {
                                    menu = false
                                    fixing = true
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.tag_copy_menu)) },
                                enabled = ready && !model.busy,
                                onClick = {
                                    menu = false
                                    copyTo.launch(safeFileName(model.fileName))
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.tag_undo_menu)) },
                                enabled = model.undoable != null && !model.busy,
                                onClick = {
                                    menu = false
                                    undoing = true
                                }
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent
                )
            )
        },
        bottomBar = {
            if (ready) {
                SaveBar(
                    changed = model.changed,
                    busy = model.busy,
                    onReset = { model.reset() },
                    onSave = { model.requestSave(askAccess) }
                )
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (val l = model.load) {
                is TagLoad.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                is TagLoad.Refused -> Refusal(l.problem, onClose)
                is TagLoad.Ready -> key(model) {
                    TagForm(
                        model = model,
                        data = l.data,
                        onPickCover = { pickImage.launch(arrayOf("image/*")) },
                        onSaveCover = { cover ->
                            val base = model.fileName.substringBeforeLast('.', model.fileName).ifEmpty { "cover" }
                            coverTo.launch(safeFileName(base + if (cover.mime == "image/png") ".png" else ".jpg"))
                        },
                        onGrant = askAccess,
                        onSaveCopy = { copyTo.launch(safeFileName(model.fileName)) },
                        onFix = { fixing = true }
                    )
                }
            }
        }
    }

    when (val a = model.ask) {
        is TagAsk.Trouble -> TroubleDialog(a, onGrant = askAccess, onClose = { model.dismissAsk() })
        is TagAsk.Broken -> BrokenDialog(
            a,
            onRestore = {
                model.dismissAsk()
                model.undo(a.entry, true)
            },
            onSaveOriginal = {
                model.dismissAsk()
                original = a.entry
                originalTo.launch(safeFileName(model.fileName))
            },
            onLater = { model.dismissAsk() }
        )
        is TagAsk.Changed -> AlertDialog(
            onDismissRequest = { model.dismissAsk() },
            title = { Text(stringResource(R.string.tag_changed_title)) },
            text = { Text(stringResource(R.string.tag_changed_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        model.dismissAsk()
                        model.undo(a.entry, true)
                    }
                ) { Text(stringResource(R.string.tag_changed_do)) }
            },
            dismissButton = { TextButton(onClick = { model.dismissAsk() }) { Text(stringResource(R.string.cancel)) } }
        )
        null -> {}
    }

    if (fixing) FixDialog(model, onClose = { fixing = false })

    if (undoing) {
        AlertDialog(
            onDismissRequest = { undoing = false },
            title = { Text(stringResource(R.string.tag_undo_title)) },
            text = { Text(stringResource(R.string.tag_undo_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        undoing = false
                        model.undoLast()
                    }
                ) { Text(stringResource(R.string.tag_restore)) }
            },
            dismissButton = { TextButton(onClick = { undoing = false }) { Text(stringResource(R.string.cancel)) } }
        )
    }

    val pending = leaving
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { leaving = null },
            title = { Text(stringResource(R.string.tag_unsaved_title)) },
            text = { Text(stringResource(R.string.tag_unsaved_body)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        leaving = null
                        // Without the right to change the file the save waits for it: nothing is left behind unasked.
                        if (model.writable) model.save { saved -> if (saved) pending() } else model.requestSave(askAccess)
                    }
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        leaving = null
                        pending()
                    }
                ) { Text(stringResource(R.string.tag_discard)) }
            }
        )
    }
}

/** The bar at the bottom: puts the form back, or saves it. A thin line runs along its top while the file is being written. */
@Composable
private fun SaveBar(changed: Boolean, busy: Boolean, onReset: () -> Unit, onSave: () -> Unit) {
    Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.navigationBarsPadding()) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth()) else Spacer(Modifier.height(4.dp))
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(onClick = onReset, enabled = changed && !busy) { Text(stringResource(R.string.tag_reset)) }
                Button(onClick = onSave, enabled = changed && !busy, modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.save))
                }
            }
        }
    }
}

/** The words for a field. */
internal fun labelOf(field: TagField): Int = when (field) {
    TagField.TITLE -> R.string.tag_title
    TagField.ARTIST -> R.string.tag_artist
    TagField.ALBUM -> R.string.tag_album
    TagField.ALBUM_ARTIST -> R.string.tag_album_artist
    TagField.YEAR -> R.string.tag_year
    TagField.TRACK -> R.string.tag_track
    TagField.TRACK_TOTAL -> R.string.tag_track_total
    TagField.DISC -> R.string.tag_disc
    TagField.DISC_TOTAL -> R.string.tag_disc_total
    TagField.GENRE -> R.string.tag_genre
    TagField.COMPOSER -> R.string.tag_composer
    TagField.COMMENT -> R.string.tag_comment
    TagField.LYRICS -> R.string.tag_lyrics
}

/** The words for a way of reading a broken text again. */
private fun labelOf(how: Reread): Int = when (how) {
    Reread.LATIN1_AS_WIN1251 -> R.string.tag_fix_1251
    Reread.LATIN1_AS_KOI8R -> R.string.tag_fix_koi8
    Reread.LATIN1_AS_CP866 -> R.string.tag_fix_866
    Reread.LATIN1_AS_UTF8 -> R.string.tag_fix_utf8
    Reread.WIN1251_AS_UTF8 -> R.string.tag_fix_1251_utf8
}

/** The form: what is wrong with the file at the top, the cover, and the fields that this kind of file can hold. */
@Composable
private fun TagForm(
    model: TagModel,
    data: TagData,
    onPickCover: () -> Unit,
    onSaveCover: (TagCover) -> Unit,
    onGrant: () -> Unit,
    onSaveCopy: () -> Unit,
    onFix: () -> Unit
) {
    val d = model.draft
    val enabled = !model.busy
    val focus = LocalFocusManager.current
    var genreFocused by remember { mutableStateOf(false) }
    val garbled = remember(d.values) { d.values.values.any { looksBroken(it) } && rereadOptions(d.values).isNotEmpty() }
    fun has(f: TagField): Boolean = f in d.values

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!model.writable) {
            Banner(R.drawable.ic_warning, stringResource(R.string.tag_readonly), warn = true) {
                TextButton(onClick = onGrant, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer)) {
                    Text(stringResource(R.string.tag_grant))
                }
                TextButton(onClick = onSaveCopy, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onErrorContainer)) {
                    Text(stringResource(R.string.tag_copy))
                }
            }
        }
        if (data.fromOldTag) Banner(R.drawable.ic_info, stringResource(R.string.tag_old_tag), warn = false)
        if (garbled) {
            Banner(R.drawable.ic_info, stringResource(R.string.tag_broken_text), warn = false) {
                TextButton(onClick = onFix, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSecondaryContainer)) {
                    Text(stringResource(R.string.tag_fix))
                }
            }
        }

        CoverSection(model, data, onPickCover, onSaveCover)

        if (has(TagField.TITLE)) TagInput(model, TagField.TITLE, Modifier.fillMaxWidth(), enabled)
        if (has(TagField.ARTIST)) TagInput(model, TagField.ARTIST, Modifier.fillMaxWidth(), enabled)
        if (has(TagField.ALBUM)) TagInput(model, TagField.ALBUM, Modifier.fillMaxWidth(), enabled)
        if (has(TagField.ALBUM_ARTIST)) TagInput(model, TagField.ALBUM_ARTIST, Modifier.fillMaxWidth(), enabled)

        if (has(TagField.YEAR) || has(TagField.GENRE)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (has(TagField.YEAR)) TagInput(model, TagField.YEAR, Modifier.weight(0.42f), enabled)
                if (has(TagField.GENRE)) {
                    TagInput(model, TagField.GENRE, Modifier.weight(0.58f), enabled, onFocus = { genreFocused = it })
                }
            }
        }
        if (noteFor(TagField.YEAR, d.text(TagField.YEAR)) == FieldNote.YEAR_SHAPE) {
            Text(
                stringResource(R.string.tag_year_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        val suggestions = if (genreFocused && has(TagField.GENRE)) genreSuggestions(d.text(TagField.GENRE)) else emptyList()
        if (suggestions.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (g in suggestions) {
                    SuggestionChip(
                        onClick = {
                            model.type(TagField.GENRE, g)
                            focus.clearFocus()
                        },
                        label = { Text(g) }
                    )
                }
            }
        }

        if (has(TagField.TRACK) || has(TagField.TRACK_TOTAL)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (has(TagField.TRACK)) TagInput(model, TagField.TRACK, Modifier.weight(1f), enabled, numeric = true)
                if (has(TagField.TRACK_TOTAL)) TagInput(model, TagField.TRACK_TOTAL, Modifier.weight(1f), enabled, numeric = true)
            }
        }
        if (has(TagField.DISC) || has(TagField.DISC_TOTAL)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (has(TagField.DISC)) TagInput(model, TagField.DISC, Modifier.weight(1f), enabled, numeric = true)
                if (has(TagField.DISC_TOTAL)) TagInput(model, TagField.DISC_TOTAL, Modifier.weight(1f), enabled, numeric = true)
            }
        }

        if (has(TagField.COMPOSER)) TagInput(model, TagField.COMPOSER, Modifier.fillMaxWidth(), enabled)
        if (has(TagField.COMMENT)) TagInput(model, TagField.COMMENT, Modifier.fillMaxWidth(), enabled, minLines = 2, maxLines = 6)
        if (has(TagField.LYRICS)) TagInput(model, TagField.LYRICS, Modifier.fillMaxWidth(), enabled, minLines = 4, maxLines = 12)
        Spacer(Modifier.height(8.dp))
    }
}

/** One field of the form. A number takes digits only, so that the form shows what will be written. */
@Composable
private fun TagInput(
    model: TagModel,
    field: TagField,
    modifier: Modifier,
    enabled: Boolean,
    numeric: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = 1,
    onFocus: ((Boolean) -> Unit)? = null
) {
    val multi = maxLines > 1
    OutlinedTextField(
        value = model.draft.text(field),
        onValueChange = { v -> model.type(field, if (numeric) v.filter { c -> c in '0'..'9' }.take(9) else v) },
        modifier = if (onFocus != null) modifier.onFocusChanged { onFocus(it.isFocused) } else modifier,
        label = { Text(stringResource(labelOf(field)), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        enabled = enabled,
        singleLine = !multi,
        minLines = minLines,
        maxLines = maxLines,
        keyboardOptions = KeyboardOptions(
            capitalization = if (numeric || field == TagField.YEAR) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
            keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text,
            imeAction = if (multi) ImeAction.Default else ImeAction.Next
        )
    )
}

/** A notice at the top of the form, with the buttons that answer it. */
@Composable
internal fun Banner(icon: Int, text: String, warn: Boolean, actions: @Composable RowScope.() -> Unit = {}) {
    val background = if (warn) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer
    val content = if (warn) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer
    Surface(shape = RoundedCornerShape(14.dp), color = background, contentColor = content) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Ico(icon, null, Modifier.size(22.dp))
                Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { actions() }
        }
    }
}

/** The cover: the picture the file will have once it is saved, and what can be done with it. */
@Composable
private fun CoverSection(model: TagModel, data: TagData, onPick: () -> Unit, onSave: (TagCover) -> Unit) {
    if (!supportsCover(data.format)) {
        Text(
            stringResource(R.string.tag_cover_wav),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    val ctx = LocalContext.current
    val draft = model.draft
    val shown = shownCover(data, draft)
    val bytes = shown?.data
    val bitmap by produceState<Bitmap?>(null, bytes) {
        value = if (bytes == null) null else withContext(Dispatchers.IO) { decodeCover(bytes, 512) }
    }
    val details = if (shown == null) {
        null
    } else {
        val size = imageSize(shown.data)
        listOfNotNull(
            size?.let { it.first.toString() + " × " + it.second },
            shown.mime.substringAfter('/').uppercase(),
            Formatter.formatShortFileSize(ctx, shown.data.size.toLong())
        ).joinToString(" · ")
    }
    val change = draft.cover
    val before = data.cover
    val remark = when {
        change is CoverChange.Replace && (before == null || !before.data.contentEquals(change.cover.data)) -> stringResource(R.string.tag_cover_new)
        change is CoverChange.Remove && before != null -> stringResource(R.string.tag_cover_going)
        else -> null
    }
    val enabled = !model.busy && !model.coverBusy

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(
            Modifier.size(120.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            val shownBitmap = bitmap
            if (shownBitmap != null) {
                Image(shownBitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            } else if (model.coverBusy) {
                CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
            } else {
                Ico(R.drawable.ic_music_note, null, Modifier.size(44.dp), MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.tag_cover), style = MaterialTheme.typography.titleSmall)
            Text(
                remark ?: details ?: stringResource(R.string.tag_cover_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (remark != null && details != null) {
                Text(details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(4.dp))
            OutlinedButton(onClick = onPick, enabled = enabled) {
                Text(stringResource(if (shown == null) R.string.tag_cover_choose else R.string.tag_cover_replace))
            }
            if (shown != null) {
                Row {
                    TextButton(onClick = { model.setCover(CoverChange.Remove) }, enabled = enabled) {
                        Text(stringResource(R.string.tag_cover_remove))
                    }
                    TextButton(onClick = { onSave(shown) }, enabled = enabled) { Text(stringResource(R.string.tag_cover_save)) }
                }
            }
        }
    }
}

/** What the screen says when the file cannot be edited at all. */
@Composable
private fun Refusal(problem: TagProblem?, onBack: () -> Unit) {
    val title = when (problem) {
        null -> R.string.tag_no_read_title
        TagProblem.NOT_AUDIO -> R.string.tag_no_audio_title
        TagProblem.UNSUPPORTED -> R.string.tag_unsupported_title
        TagProblem.DAMAGED -> R.string.tag_damaged_title
        TagProblem.TOO_BIG -> R.string.tag_too_big_title
    }
    val body = when (problem) {
        null -> R.string.tag_no_read_body
        TagProblem.NOT_AUDIO -> R.string.tag_no_audio_body
        TagProblem.UNSUPPORTED -> R.string.tag_unsupported_body
        TagProblem.DAMAGED -> R.string.tag_damaged_body
        TagProblem.TOO_BIG -> R.string.tag_too_big_body
    }
    MessageState(R.drawable.ic_warning, stringResource(title), stringResource(body)) {
        OutlinedButton(onClick = onBack) { Text(stringResource(R.string.cd_back)) }
    }
}

/** A save, an undo or a copy that did not happen, said plainly; the way out is a button when there is one. */
@Composable
private fun TroubleDialog(a: TagAsk.Trouble, onGrant: () -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(a.title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(a.reason))
                if (a.kept) Text(stringResource(R.string.tag_file_unchanged), fontWeight = FontWeight.SemiBold)
                if (a.detail.isNotEmpty()) {
                    Text(a.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            if (a.access) {
                TextButton(
                    onClick = {
                        onClose()
                        onGrant()
                    }
                ) { Text(stringResource(R.string.tag_grant)) }
            } else {
                TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
            }
        },
        dismissButton = {
            if (a.access) TextButton(onClick = onClose) { Text(stringResource(R.string.close)) }
        }
    )
}

/** A file that may be damaged: put the original back, keep a copy of it as a file, or leave the decision for later. */
@Composable
private fun BrokenDialog(a: TagAsk.Broken, onRestore: () -> Unit, onSaveOriginal: () -> Unit, onLater: () -> Unit) {
    AlertDialog(
        onDismissRequest = onLater,
        title = { Text(stringResource(R.string.tag_broken_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(if (a.cutOff) R.string.tag_broken_cut else R.string.tag_broken_failed))
                TextButton(onClick = onSaveOriginal, modifier = Modifier.align(Alignment.End)) {
                    Text(stringResource(R.string.tag_save_original))
                }
            }
        },
        confirmButton = { TextButton(onClick = onRestore) { Text(stringResource(R.string.tag_restore_original)) } },
        dismissButton = { TextButton(onClick = onLater) { Text(stringResource(R.string.tag_later)) } }
    )
}

/** The ways to read the broken text again, each with a sample of what it gives: the person picks the one that reads well. */
@Composable
private fun FixDialog(model: TagModel, onClose: () -> Unit) {
    val options = remember { rereadOptions(model.draft.values) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.tag_fix_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (options.isEmpty()) {
                    Text(stringResource(R.string.tag_fix_nothing))
                } else {
                    Text(stringResource(R.string.tag_fix_body))
                    for (o in options) {
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                            Column(
                                Modifier.fillMaxWidth()
                                    .clickable {
                                        model.fixText(o.how)
                                        onClose()
                                    }
                                    .padding(12.dp)
                            ) {
                                Text(stringResource(labelOf(o.how)), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    stringResource(R.string.tag_fix_sample, o.before, o.after),
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) } }
    )
}
