package app.fileviewer

import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * The screen where a piece is cut out of a song. The shape of the sound is drawn with two handles on it; what lies between them is the piece. The piece can be heard
 * before it is made (with its fades), and is saved as a new file: the original is never touched. How it is made (the sound copied as it is, or encoded again) is in
 * AudioCut.kt and TrimCodec.kt, and the screen says which of the two it will be.
 */

/** How many steps the shape of the sound has. */
private const val WAVE_BUCKETS = 480

/** How the work of saving ended. */
private sealed class TrimEnd {
    class Done(val name: String, val folder: String, val lengthMs: Long, val lossless: Boolean) : TrimEnd()

    class Failed(val reason: Int) : TrimEnd()

    object Stopped : TrimEnd()
}

/** The steps by which the buttons move an edge of the piece: the change in milliseconds and the number that the button shows (in seconds). */
private val EDGE_STEPS = listOf(-1000L to "−1", -100L to "−0.1", 100L to "+0.1", 1000L to "+1")

@Composable
private fun fadeText(ms: Long): String =
    if (ms <= 0L) stringResource(R.string.trim_off) else stringResource(R.string.trim_seconds, formatTrimSeconds(ms))

/**
 * The shape of the sound with the two edges of the piece on it. [playheadMs] is where the preview is (below 0: it is not playing). [onGrab] is called when a
 * finger takes an edge, and [onStart] and [onEnd] with the time the finger puts that edge at (the screen keeps it inside the song).
 */
@Composable
private fun TrimWave(
    peaks: FloatArray?,
    durationMs: Long,
    startMs: Long,
    endMs: Long,
    playheadMs: Long,
    description: String,
    onGrab: () -> Unit,
    onStart: (Long) -> Unit,
    onEnd: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val barColor = MaterialTheme.colorScheme.primary
    val dimColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
    val edgeColor = MaterialTheme.colorScheme.tertiary
    val headColor = MaterialTheme.colorScheme.onSurface
    val startNow by rememberUpdatedState(startMs)
    val endNow by rememberUpdatedState(endMs)
    val durationNow by rememberUpdatedState(durationMs)
    val grabNow by rememberUpdatedState(onGrab)
    val startMover by rememberUpdatedState(onStart)
    val endMover by rememberUpdatedState(onEnd)
    Canvas(
        modifier
            .semantics { contentDescription = description }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val width = size.width.toFloat()
                    val total = durationNow
                    if (width <= 0f || total <= 0L) return@awaitEachGesture
                    val xs = startNow.toFloat() / total * width
                    val xe = endNow.toFloat() / total * width
                    val takesStart = abs(down.position.x - xs) <= abs(down.position.x - xe)
                    val grabbedAt = down.position.x - (if (takesStart) xs else xe)
                    fun moveTo(x: Float) {
                        val ms = ((x - grabbedAt) / width * total).toLong()
                        if (takesStart) startMover(ms) else endMover(ms)
                    }
                    // Only a sideways movement takes an edge; a movement up or down is left to the page, which scrolls.
                    val first = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() } ?: return@awaitEachGesture
                    grabNow()
                    moveTo(first.position.x)
                    horizontalDrag(first.id) { change ->
                        change.consume()
                        moveTo(change.position.x)
                    }
                }
            }
    ) {
        val w = size.width
        val h = size.height
        val mid = h / 2f
        val bar = 3.dp.toPx()
        val step = bar + 2.dp.toPx()
        val count = maxOf(1, (w / step).toInt())
        val xs = if (durationMs > 0L) startMs.toFloat() / durationMs * w else 0f
        val xe = if (durationMs > 0L) endMs.toFloat() / durationMs * w else w
        val room = h / 2f - 12.dp.toPx()
        for (i in 0 until count) {
            val x = i * step + bar / 2f
            val level = if (peaks == null || peaks.isEmpty()) {
                0.06f
            } else {
                // The loudest step among those that this bar stands for.
                val a = (i.toLong() * peaks.size / count).toInt()
                val b = maxOf(a + 1, ((i + 1).toLong() * peaks.size / count).toInt()).coerceAtMost(peaks.size)
                var top = 0f
                for (k in a until b) if (peaks[k] > top) top = peaks[k]
                top
            }
            val half = maxOf(2.dp.toPx(), level * room)
            drawLine(
                color = if (x >= xs && x <= xe) barColor else dimColor,
                start = Offset(x, mid - half),
                end = Offset(x, mid + half),
                strokeWidth = bar,
                cap = StrokeCap.Round
            )
        }
        if (playheadMs >= 0L && durationMs > 0L) {
            val x = playheadMs.toFloat() / durationMs * w
            drawLine(headColor, Offset(x, 0f), Offset(x, h), strokeWidth = 2.dp.toPx())
        }
        for (x in floatArrayOf(xs, xe)) {
            drawLine(edgeColor, Offset(x, 0f), Offset(x, h), strokeWidth = 3.dp.toPx())
            drawCircle(edgeColor, radius = 9.dp.toPx(), center = Offset(x, 10.dp.toPx()))
            drawCircle(edgeColor, radius = 9.dp.toPx(), center = Offset(x, h - 10.dp.toPx()))
        }
    }
}

/** One edge of the piece: its time and the buttons that move it by a step. */
@Composable
private fun EdgeEditor(label: String, timeMs: Long, enabled: Boolean, onNudge: (Long) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(formatTrim(timeMs), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((delta, number) in EDGE_STEPS) {
                OutlinedButton(
                    onClick = { onNudge(delta) },
                    enabled = enabled,
                    contentPadding = PaddingValues(horizontal = 4.dp),
                    modifier = Modifier.weight(1f)
                ) { Text(stringResource(R.string.trim_seconds, number), maxLines = 1) }
            }
        }
    }
}

/** The length of a fade, from 0 to [max] in steps of a tenth of a second. */
@Composable
private fun FadeSlider(label: String, value: Long, max: Long, enabled: Boolean, onChange: (Long) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(Math.round(it / 100f) * 100L) },
            valueRange = 0f..maxOf(max, 100L).toFloat(),
            enabled = enabled && max >= 100L
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrimScreen(song: Song, data: MusicData, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snack = remember { SnackbarHostState() }
    val stopWork = remember { AtomicBoolean(false) }

    var source by remember { mutableStateOf<TrimSource?>(null) }
    var unreadable by remember { mutableStateOf(false) }
    var peaks by remember { mutableStateOf<FloatArray?>(null) }
    var waveProgress by remember { mutableFloatStateOf(0f) }
    var waveFailed by remember { mutableStateOf(false) }
    var startMs by remember { mutableLongStateOf(0L) }
    var endMs by remember { mutableLongStateOf(0L) }
    var fadeIn by remember { mutableLongStateOf(0L) }
    var fadeOut by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var playhead by remember { mutableLongStateOf(0L) }
    var prepared by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var finished by remember { mutableStateOf<TrimEnd.Done?>(null) }
    var failure by remember { mutableStateOf<Int?>(null) }

    // What the song is: how it can be cut and how long it really is; then the shape of its sound.
    LaunchedEffect(song.uri) {
        val found = withContext(Dispatchers.IO) {
            // What an earlier run could not clear away (the app was stopped while it worked).
            File(ctx.cacheDir, "trim").deleteRecursively()
            analyzeSong(ctx, song)
        }
        if (found == null) {
            unreadable = true
            return@LaunchedEffect
        }
        source = found
        startMs = 0L
        endMs = found.durationMs
        val uri = Uri.parse(song.uri)
        val shape = withContext(Dispatchers.Default) {
            val wav = found.wav
            if (wav != null) {
                try {
                    withLocalFile(ctx, uri) { f -> wavPeaks(f, wav, WAVE_BUCKETS) }
                } catch (e: Exception) {
                    null
                }
            } else {
                decodePeaks(ctx, uri, found.durationMs, WAVE_BUCKETS, { waveProgress = it }, { !isActive })
            }
        }
        peaks = shape
        if (shape == null) waveFailed = true
    }

    // The preview is a player of its own: it takes the audio focus, so the music that was playing is paused.
    val player = remember { newPreviewPlayer(ctx) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                playing = false
                // A player that failed has to be prepared again.
                prepared = false
                scope.launch { snack.showSnackbar(ctx.getString(R.string.trim_preview_failed)) }
            }
        }
        player.addListener(listener)
        onDispose {
            stopWork.set(true)
            player.removeListener(listener)
            player.release()
        }
    }

    val duration = source?.durationMs ?: 0L
    val length = (endMs - startMs).coerceAtLeast(0L)
    val maxFade = minOf(TRIM_FADE_MAX_MS, length)
    val fadeInNow = fadeIn.coerceAtMost(maxFade)
    val fadeOutNow = fadeOut.coerceAtMost(maxFade)
    val fades = fadeInNow > 0L || fadeOutNow > 0L
    val method = source?.methodFor(fades)

    fun stopPreview() {
        if (playing) {
            player.pause()
            playing = false
        }
    }

    fun startPreview() {
        if (!prepared) {
            player.setMediaItem(MediaItem.fromUri(Uri.parse(song.uri)))
            player.prepare()
            prepared = true
        }
        player.volume = fadeGain(0L, length, fadeInNow, fadeOutNow)
        player.seekTo(startMs)
        player.play()
        playhead = startMs
        playing = true
    }

    // While the preview plays: follow it, ramp the volume the way the fades say, and stop at the end of the piece.
    LaunchedEffect(playing) {
        while (playing) {
            val position = player.currentPosition
            playhead = position
            // The sound may be taken away (a call, another player): the preview is over then too.
            if (position >= endMs || player.playbackState == Player.STATE_ENDED || !player.playWhenReady) {
                player.pause()
                playing = false
                break
            }
            val now = (endMs - startMs).coerceAtLeast(0L)
            player.volume = fadeGain((position - startMs).coerceAtLeast(0L), now, fadeIn.coerceAtMost(now), fadeOut.coerceAtMost(now))
            delay(30)
        }
    }

    fun moveStart(ms: Long) {
        startMs = moveTrimStart(ms, endMs, duration)
    }

    fun moveEnd(ms: Long) {
        endMs = moveTrimEnd(ms, startMs, duration)
    }

    /** Makes the piece and puts it away: in the music of the device when [target] is null, else into the document at [target]. */
    fun save(target: Uri?) {
        val src = source ?: return
        if (busy) return
        stopPreview()
        busy = true
        progress = 0f
        stopWork.set(false)
        val from = startMs
        val to = endMs
        val inMs = fadeInNow
        val outMs = fadeOutNow
        scope.launch {
            val result: TrimEnd = withContext(Dispatchers.IO) {
                val work = File(ctx.cacheDir, "trim/" + System.nanoTime())
                try {
                    val made = makePiece(ctx, song, src, from, to, inMs, outMs, work, { stopWork.get() }, { progress = it })
                    val wanted = trimFileName(song.fileName, made.method)
                    val folder: String
                    val written: Uri
                    if (target == null) {
                        folder = trimFolderFor(song.folder)
                        written = saveToMusic(ctx, made.file, wanted, trimMime(made.method), folder)
                    } else {
                        folder = ""
                        written = target
                        copyToDocument(ctx, made.file, target)
                    }
                    // The system may have given the file another name (one with a number when the name was taken).
                    TrimEnd.Done(documentName(ctx, written) ?: wanted, folder, to - from, isLossless(made.method))
                } catch (e: TrimCancelled) {
                    TrimEnd.Stopped
                } catch (e: TrimException) {
                    TrimEnd.Failed(e.reason)
                } catch (e: Exception) {
                    TrimEnd.Failed(R.string.trim_why_write)
                } finally {
                    work.deleteRecursively()
                }
            }
            busy = false
            when (result) {
                is TrimEnd.Done -> {
                    if (target == null) data.scan()
                    finished = result
                }
                is TrimEnd.Failed -> failure = result.reason
                TrimEnd.Stopped -> Unit
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) save(uri)
    }

    BackHandler { if (busy) stopWork.set(true) else onClose() }

    Scaffold(
        modifier = Modifier.washBackground(),
        containerColor = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = { SnackbarHost(snack) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.trim_screen), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        Text(
                            song.title,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { if (busy) stopWork.set(true) else onClose() }) {
                        Ico(R.drawable.ic_arrow_back, stringResource(R.string.cd_back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surface) {
                Column(
                    Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (busy) {
                        if (method == TrimMethod.TRANSCODE) {
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.trim_working),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { stopWork.set(true) }) { Text(stringResource(R.string.cancel)) }
                        }
                    } else {
                        val ready = source != null && length >= minOf(TRIM_MIN_MS, duration)
                        val inMusic = Build.VERSION.SDK_INT >= 29
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (inMusic) {
                                Button(onClick = { save(null) }, enabled = ready, modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.trim_save_music), maxLines = 1)
                                }
                                OutlinedButton(
                                    onClick = { picker.launch(trimFileName(song.fileName, method ?: TrimMethod.TRANSCODE)) },
                                    enabled = ready,
                                    modifier = Modifier.weight(1f)
                                ) { Text(stringResource(R.string.trim_save_as), maxLines = 1) }
                            } else {
                                Button(
                                    onClick = { picker.launch(trimFileName(song.fileName, method ?: TrimMethod.TRANSCODE)) },
                                    enabled = ready,
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text(stringResource(R.string.trim_save_as), maxLines = 1) }
                            }
                        }
                    }
                }
            }
        }
    ) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            val s = source
            if (unreadable) {
                Banner(R.drawable.ic_warning, stringResource(R.string.trim_unreadable), warn = true)
            } else if (s == null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    Text(stringResource(R.string.trim_loading), style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                TrimWave(
                    peaks = peaks,
                    durationMs = s.durationMs,
                    startMs = startMs,
                    endMs = endMs,
                    playheadMs = if (playing) playhead else -1L,
                    description = stringResource(R.string.trim_cd_wave),
                    onGrab = { stopPreview() },
                    onStart = { moveStart(it) },
                    onEnd = { moveEnd(it) },
                    modifier = Modifier.fillMaxWidth().height(150.dp)
                )
                if (peaks == null && !waveFailed) {
                    LinearProgressIndicator(progress = { waveProgress }, modifier = Modifier.fillMaxWidth())
                    Text(stringResource(R.string.trim_wave_loading), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (waveFailed) {
                    Text(stringResource(R.string.trim_wave_missing), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilledTonalButton(onClick = { if (playing) stopPreview() else startPreview() }, enabled = !busy) {
                        Ico(if (playing) R.drawable.ic_pause else R.drawable.ic_play, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(if (playing) R.string.trim_stop else R.string.trim_play))
                    }
                    Text(
                        formatTrim(if (playing) (playhead - startMs).coerceAtLeast(0L) else 0L) + " / " + formatTrim(length),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                EdgeEditor(stringResource(R.string.trim_start), startMs, !busy) {
                    stopPreview()
                    moveStart(startMs + it)
                }
                EdgeEditor(stringResource(R.string.trim_end), endMs, !busy) {
                    stopPreview()
                    moveEnd(endMs + it)
                }
                FadeSlider(stringResource(R.string.trim_fade_in, fadeText(fadeInNow)), fadeInNow, maxFade, !busy) { fadeIn = it }
                FadeSlider(stringResource(R.string.trim_fade_out, fadeText(fadeOutNow)), fadeOutNow, maxFade, !busy) { fadeOut = it }
                val how = s.methodFor(fades)
                val note = when (how) {
                    TrimMethod.MP3_FRAMES -> R.string.trim_note_mp3
                    TrimMethod.WAV_PCM -> R.string.trim_note_wav
                    TrimMethod.M4A_COPY -> R.string.trim_note_m4a
                    TrimMethod.TRANSCODE -> if (fades) R.string.trim_note_fade else R.string.trim_note_other
                }
                Text(stringResource(note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (Build.VERSION.SDK_INT < 29) {
                    Text(stringResource(R.string.trim_old_android), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }

    finished?.let { done ->
        AlertDialog(
            onDismissRequest = { finished = null },
            title = { Text(stringResource(R.string.trim_done_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        stringResource(
                            R.string.trim_done_body,
                            done.name,
                            formatTrim(done.lengthMs),
                            stringResource(if (done.lossless) R.string.trim_done_lossless else R.string.trim_done_encoded)
                        )
                    )
                    if (done.folder.isNotEmpty()) Text(stringResource(R.string.trim_done_where, done.folder), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { finished = null; onClose() }) { Text(stringResource(R.string.trim_done_leave)) } },
            dismissButton = { TextButton(onClick = { finished = null }) { Text(stringResource(R.string.trim_done_more)) } }
        )
    }
    failure?.let { reason ->
        AlertDialog(
            onDismissRequest = { failure = null },
            title = { Text(stringResource(R.string.trim_failed_title)) },
            text = { Text(stringResource(reason)) },
            confirmButton = { TextButton(onClick = { failure = null }) { Text(stringResource(R.string.close)) } }
        )
    }
}
