package app.fileviewer

import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A single open file: top bar with the name, the actions menu and the content for the file type.
 * [queue] is the list of files the file was opened from (empty when it came from another app): the top bar then has
 * buttons to step to the previous and the next one, through [onNavigate].
 * [store] holds the name and the folder the person gave the file inside List, and the place where reading stopped;
 * the menu can change the first two, the content reports the third. [settings] has the reading options.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Viewer(uri: Uri, queue: List<String>, onNavigate: (Uri) -> Unit, back: () -> Unit, store: Recents, settings: Settings) {
    val ctx = LocalContext.current
    val opened = uri.toString()
    // A file opened from the list was just read by the list; asking the provider once more would only hold up the first frame.
    val info = remember(uri) { cachedInfo(opened)?.takeIf { it.available } ?: infoOf(ctx, uri) }
    val holder = remember(uri) { WebHolder() }
    val pdfHolder = remember(uri) { PdfHolder() }
    val net = remember(uri) { AtomicBoolean(false) }
    var netOn by remember(uri) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var finding by remember { mutableStateOf(false) }
    var found by remember { mutableStateOf("") }
    var options by remember { mutableStateOf(false) }
    // The file whose tags are being edited (null while the editor is closed). The editor takes the place of the whole screen,
    // so the player has let go of the file before anything is written; [resume] counts the returns from it, and the player that
    // comes back waits, at the place where the piece was left, for the person to start it.
    var tagUri by remember { mutableStateOf<String?>(null) }
    var resume by remember { mutableIntStateOf(0) }
    // The wash behind the screen: the theme's own, or, on the screen of a song whose cover has a colour, the wash of that colour
    // (the audio screen tells it through [coverWash]) unless the person has switched that off in the settings.
    var coverWash by remember { mutableStateOf<Wash?>(null) }
    val wash = (if (settings.coverBackground) coverWash else null) ?: themeWash()
    // Audio is played together with the rest of its queue: the player moves on by itself and the screen follows it, so the
    // name, the menu and the place that is remembered belong to the piece that is playing, not to the file opened first.
    // [playing] survives the screen being taken away by the system, so the screen comes back to the piece that was playing.
    val audio = info.available && info.route == Route.MEDIA && !info.isVideo()
    var playing by rememberSaveable { mutableStateOf(opened) }
    val key = remember(audio, playing, opened, queue) {
        if (audio && (playing == opened || queue.contains(playing))) playing else opened
    }
    val current = remember(key) { if (key == opened) uri else Uri.parse(key) }
    val currentInfo = remember(key, info) {
        if (key == opened) info else cachedInfo(key)?.takeIf { it.available } ?: infoOf(ctx, current)
    }
    var alias by remember(key) { mutableStateOf(store.aliasOf(key)) }
    // Where reading stopped last time (a page, a moment or a place in the text); it is read once, when the file opens.
    // For audio it is the place in the piece the queue starts with: the one opened, or the one that was playing.
    val start = remember(uri, resume) { store.posOf(key) }
    val savePos: (Long) -> Unit = { store.setPos(opened, it) }
    val saveCopy = rememberCopySaver()
    val shown = displayName(currentInfo, alias)
    val webLike = info.route == Route.WEB || info.route == Route.HTML
    val isPdf = info.route == Route.PDF
    val mime = currentInfo.mime ?: mimeOf(currentInfo.ext)
    val hasOptions = info.available && (webLike || isPdf || audio)
    // The audio files of the list this one was opened from, to be played one after another.
    val playlist = remember(uri, resume) {
        if (audio) {
            val aliases = store.list().filter { it.alias != null }.associate { it.uri to it.alias }
            playlistOf(queue = queue, current = key, isAudio = ::isAudioFile, titleOf = { trackTitle(it, aliases[it]) })
        } else {
            Playlist(listOf(Track(opened, "")), 0)
        }
    }
    // The text of a PDF is read for the search only when the person asks for it; the file is let go when the viewer is left.
    val pdfFind = remember(uri) { PdfSearch(ctx, uri) }
    DisposableEffect(uri) { onDispose { pdfFind.close() } }

    // The files before and after this one in the list it was opened from (a piece of audio has its queue in the player).
    val near = remember(queue, key, audio) { if (audio) null else neighbours(queue, key) }

    val typeText = stringResource(currentInfo.cat.titleRes)
    val subtitle = remember(currentInfo, typeText, near) {
        val base = if (currentInfo.size >= 0L) typeText + "  ·  " + Formatter.formatShortFileSize(ctx, currentInfo.size) else typeText
        if (near != null) base + "  ·  " + near.position + " / " + near.total else base
    }

    // Back closes the search bar first, then steps back through the pages of an HTML file, then leaves the file.
    // (While the tag editor is open it has its own.)
    BackHandler(enabled = tagUri == null) {
        val w = holder.view
        if (finding) {
            w?.clearMatches()
            finding = false
            found = ""
        } else if (webLike && w != null && w.canGoBack()) {
            w.goBack()
        } else {
            back()
        }
    }

    val editing = tagUri
    if (editing != null) {
        TagEditorScreen(
            uri = Uri.parse(editing),
            near = remember(playlist, editing) { neighbours(playlist.tracks.map { it.uri }, editing) },
            onSwitch = { tagUri = it },
            onClose = {
                // The player comes back to the piece that was edited last.
                if (playlist.positionOf(editing) > 0) playing = editing
                tagUri = null
                resume++
            }
        )
    } else {
        Scaffold(
            modifier = Modifier.fadingWash(wash),
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onBackground,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text(
                                shown,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = back) {
                            Ico(R.drawable.ic_arrow_back, stringResource(R.string.cd_back))
                        }
                    },
                    actions = {
                        if (near != null) {
                            IconButton(
                                onClick = { near.previous?.let { onNavigate(Uri.parse(it)) } },
                                enabled = near.previous != null,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Ico(R.drawable.ic_chevron_left, stringResource(R.string.cd_prev_file))
                            }
                            IconButton(
                                onClick = { near.next?.let { onNavigate(Uri.parse(it)) } },
                                enabled = near.next != null,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Ico(R.drawable.ic_chevron_right, stringResource(R.string.cd_next_file))
                            }
                        }
                        if (audio && currentInfo.available) {
                            IconButton(onClick = { tagUri = key }) {
                                Ico(R.drawable.ic_tag, stringResource(R.string.cd_edit_tags))
                            }
                        }
                        if ((webLike || isPdf) && info.available) {
                            IconButton(onClick = {
                                if (finding) holder.view?.clearMatches()
                                finding = !finding
                                found = ""
                            }) {
                                Ico(R.drawable.ic_search, stringResource(R.string.cd_search))
                            }
                        }
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Ico(R.drawable.ic_more_vert, stringResource(R.string.cd_more))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                if (currentInfo.available) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_share)) },
                                        leadingIcon = { Ico(R.drawable.ic_share) },
                                        onClick = { menu = false; shareFile(ctx, current, mime) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_open_external)) },
                                        leadingIcon = { Ico(R.drawable.ic_external) },
                                        onClick = { menu = false; openExternal(ctx, current, mime) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.action_save_copy)) },
                                        leadingIcon = { Ico(R.drawable.ic_download) },
                                        onClick = { menu = false; saveCopy(current, shown) }
                                    )
                                }
                                if (hasOptions) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(optionsTitle(audio))) },
                                        leadingIcon = { Ico(R.drawable.ic_text_size) },
                                        onClick = { menu = false; options = true }
                                    )
                                }
                                if (info.route == Route.HTML) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                stringResource(
                                                    if (netOn) R.string.action_load_online_off else R.string.action_load_online
                                                )
                                            )
                                        },
                                        leadingIcon = { Ico(R.drawable.ic_globe) },
                                        onClick = {
                                            menu = false
                                            netOn = !netOn
                                            net.set(netOn)
                                            holder.view?.reload()
                                        }
                                    )
                                }
                                if (audio && currentInfo.available) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.tag_edit)) },
                                        leadingIcon = { Ico(R.drawable.ic_tag) },
                                        onClick = { menu = false; tagUri = key }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_rename)) },
                                    leadingIcon = { Ico(R.drawable.ic_edit) },
                                    onClick = { menu = false; renaming = true }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_move)) },
                                    leadingIcon = { Ico(R.drawable.ic_folder) },
                                    onClick = { menu = false; moving = true }
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_details)) },
                                    leadingIcon = { Ico(R.drawable.ic_info) },
                                    onClick = { menu = false; details = true }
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
            Column(Modifier.padding(pad).fillMaxSize()) {
                if (finding && webLike) {
                    FindBar(holder, found) {
                        finding = false
                        found = ""
                    }
                }
                if (finding && isPdf) {
                    PdfFindBar(pdfFind, pdfHolder) { finding = false }
                }
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    if (!info.available) {
                        MessageState(
                            iconRes = R.drawable.ic_warning,
                            title = stringResource(R.string.file_unavailable_short),
                            body = stringResource(R.string.missing_body)
                        ) {
                            OutlinedButton(onClick = back) { Text(stringResource(R.string.cd_back)) }
                        }
                    } else {
                        when (info.route) {
                            Route.PDF -> PdfView(uri, start.toInt(), settings.darkPdf && LocalDark.current, pdfHolder, pdfFind) { savePos(it.toLong()) }
                            Route.IMAGE -> ZoomImage(uri, mime)
                            Route.MEDIA -> MediaView(
                                uri, info.isVideo(), start, shown, mime, playlist, settings,
                                { u, place -> store.setPos(u, place) },
                                { playing = it },
                                autoPlay = resume == 0,
                                onWash = { coverWash = it }
                            )
                            Route.HTML, Route.WEB -> WebDoc(uri, info, net, holder, start, settings.textScale, savePos) { found = it }
                        }
                    }
                }
            }
        }
    }

    if (renaming) {
        RenameDialog(
            info = currentInfo,
            alias = alias,
            onSave = { a ->
                store.setAlias(key, a)
                alias = store.aliasOf(key)
                renaming = false
            },
            onDismiss = { renaming = false }
        )
    }
    if (moving) {
        MoveDialog(
            folders = store.folders(),
            current = store.folderOf(key),
            onPick = { id ->
                store.moveTo(key, id)
                moving = false
            },
            onCreate = { name, color ->
                val f = store.createFolder(name, color)
                if (f != null) store.moveTo(key, f.id)
                moving = false
            },
            onDismiss = { moving = false }
        )
    }
    if (details) DetailsDialog(currentInfo, shown) { details = false }
    if (options) {
        ReadingOptionsDialog(
            settings = settings,
            showText = webLike,
            showPdf = info.route == Route.PDF,
            showAudio = audio,
            onDismiss = { options = false }
        )
    }
}

@Composable
private fun DetailsDialog(info: Info, shown: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val unknown = stringResource(R.string.detail_unknown)
    val format = listOfNotNull(info.ext.takeIf { it.isNotEmpty() }?.uppercase(), info.mime)
        .joinToString("  ·  ")
        .ifEmpty { unknown }
    val size = if (info.size >= 0L) Formatter.formatFileSize(ctx, info.size) else unknown
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.action_details)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                DetailRow(stringResource(R.string.detail_name), shown)
                // A name chosen in List is shown above; the file itself keeps the name it has on the device.
                if (shown != info.name) DetailRow(stringResource(R.string.detail_original), info.name)
                DetailRow(stringResource(R.string.detail_type), stringResource(info.cat.titleRes))
                DetailRow(stringResource(R.string.detail_format), format)
                DetailRow(stringResource(R.string.detail_size), size)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } }
    )
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

/** True for a file that the list has read and that is audio: it can go into the queue of the audio screen. */
private fun isAudioFile(uri: String): Boolean {
    val i = cachedInfo(uri) ?: return false
    return i.available && i.route == Route.MEDIA && !i.isVideo()
}

/** What a piece of the queue is called until its own tags say otherwise: the name chosen in List, else the name of the file, without the extension. */
private fun trackTitle(uri: String, alias: String?): String {
    val i = cachedInfo(uri)
    val name = if (i != null) displayName(i, alias) else uri.substringAfterLast('/')
    return name.substringBeforeLast('.', name)
}
