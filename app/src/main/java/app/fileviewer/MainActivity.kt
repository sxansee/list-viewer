package app.fileviewer

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

// The screen of the app. It is called HostActivity (the file keeps its old name): the name MainActivity now belongs to the launcher
// entry with the first icon, one of the nine aliases in the manifest, so that an icon on the home screen keeps working after an update.
class HostActivity : ComponentActivity() {
    private lateinit var settings: Settings

    private var opened by mutableStateOf<Uri?>(null)

    /** The files of the list the open file came from, in the order they were shown: what the viewer can step through. */
    private var queue by mutableStateOf<List<String>>(emptyList())

    /** True while the open document was handed over by another app ("Open with", "Share"): Back then returns to that app. */
    private var external = false

    /** Ends the counting of the frames of this window (see [FrameWatch]). */
    private var stopFrameWatch: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        stopFrameWatch = FrameWatch.watch(this)
        settings = Settings(applicationContext)
        // The window is painted in the colours of the theme before the first frame, so that nothing flashes when the app starts.
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val startDark = isDarkMode(settings.themeMode, systemDark)
        styleWindow(startDark, themeById(settings.themeId).roles(startDark).background)
        if (savedInstanceState != null) {
            opened = savedInstanceState.getString(KEY_URI)?.let { Uri.parse(it) }
            external = savedInstanceState.getBoolean(KEY_EXTERNAL)
            queue = savedInstanceState.getStringArrayList(KEY_QUEUE) ?: emptyList()
        } else {
            takeIntent(intent)
            // The list is what is shown first, so the web view that documents need is got ready in the background.
            if (opened == null) warmUpWebView(applicationContext)
        }
        setContent {
            AppTheme(settings) {
                App(
                    settings = settings,
                    uri = opened,
                    queue = queue,
                    onOpen = { u, files ->
                        external = false
                        queue = files
                        opened = u
                    },
                    onNavigate = { u -> opened = u },
                    onClose = {
                        if (external) {
                            finish()
                        } else {
                            opened = null
                        }
                    }
                )
            }
        }
    }

    override fun onDestroy() {
        stopFrameWatch?.invoke()
        stopFrameWatch = null
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_URI, opened?.toString())
        outState.putBoolean(KEY_EXTERNAL, external)
        // The system keeps what is saved here in a small message; a very long list is not worth the risk of overflowing it.
        if (queue.size <= MAX_SAVED_QUEUE) outState.putStringArrayList(KEY_QUEUE, ArrayList(queue))
    }

    /**
     * Reacts to the way the app was started. A document that another app opened with us ("Open with") or shared with
     * us opens at once. Several shared documents are put into the list, and the list is shown.
     */
    private fun takeIntent(i: Intent?) {
        if (i == null) return
        when (i.action) {
            Intent.ACTION_VIEW -> {
                val u = i.data ?: return
                keepAccess(i, u)
                opened = u
                external = true
            }
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                val shared = sharedUris(i)
                for (u in shared) keepAccess(i, u)
                when {
                    shared.isEmpty() -> toast(this, R.string.share_nothing)
                    shared.size == 1 -> {
                        opened = shared[0]
                        external = true
                    }
                    else -> {
                        val store = Recents(this)
                        // The first of the shared files ends up on top.
                        for (u in shared.asReversed()) store.add(u)
                        Toast.makeText(this, getString(R.string.shared_added, shared.size), Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    /** The documents that were shared: the stream extras, or, when an app put them only there, the clip data. */
    @Suppress("DEPRECATION")
    private fun sharedUris(i: Intent): List<Uri> {
        val out = ArrayList<Uri>()
        try {
            if (i.action == Intent.ACTION_SEND_MULTIPLE) {
                val l = i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
                if (l != null) out.addAll(l)
            } else {
                val u = i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                if (u != null) out.add(u)
            }
        } catch (e: Exception) {
            // An extra of an unexpected kind: the clip data below may still have the documents.
        }
        val clip = i.clipData
        if (out.isEmpty() && clip != null) {
            for (n in 0 until clip.itemCount) {
                val u = clip.getItemAt(n).uri
                if (u != null) out.add(u)
            }
        }
        return out.filter { it.scheme == "content" || it.scheme == "file" }.distinct()
    }

    /** Keeps read access to a document that another app handed over, so it can be reopened from the recent list later. */
    private fun keepAccess(i: Intent, u: Uri) {
        if ((i.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) == 0) return
        keepRead(this, u)
    }

    private companion object {
        const val KEY_URI = "uri"
        const val KEY_EXTERNAL = "external"
        const val KEY_QUEUE = "queue"
        const val MAX_SAVED_QUEUE = 300
    }
}

/** What the screen shows: a file, the screen of the look of the app, or one of the two tabs. Whenever it changes, a transition runs (see [App]). */
private data class Place(val uri: Uri?, val appearance: Boolean, val tab: AppTab)

/**
 * The screens of the app: the viewer, and the two tabs of the home screen (the list of files and the music), with a short slide-and-fade between them
 * and the viewer; the list leads to the screen of the look of the app. The music tab has a mini player at its foot that opens the player of the
 * whole screen, which lies over whichever tab is open.
 */
@Composable
fun App(settings: Settings, uri: Uri?, queue: List<String>, onOpen: (Uri, List<String>) -> Unit, onNavigate: (Uri) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val store = remember { Recents(ctx) }
    var items by remember { mutableStateOf(store.list()) }
    var folders by remember { mutableStateOf(store.folders()) }
    // The open folder is kept here, so that coming back from a document lands in the same folder.
    var folder by rememberSaveable { mutableStateOf<String?>(null) }
    // The screen of the look of the app (themes, icon) is opened from the menu of the list and goes back to it.
    var appearance by rememberSaveable { mutableStateOf(false) }
    val refresh: () -> Unit = {
        items = store.list()
        folders = store.folders()
    }
    // The report of a crash is offered once, on the list (not on top of a document that another app has just opened).
    var crash by remember { mutableStateOf(crashStore(ctx).unseen()) }

    // The music library, and the hub that plays it through the player of the playback service. The hub follows that player while the app is on
    // the screen; the music itself goes on in the service when the app is left.
    val music = remember { MusicData.of(ctx) }
    val hub = remember { MusicHub(ctx.applicationContext, music, settings) }
    DisposableEffect(hub) {
        hub.connect()
        onDispose { hub.disconnect() }
    }
    // While a file is open its viewer looks after the failures of the player itself.
    SideEffect { hub.viewerOpen = uri != null }
    // What the music tab asked for besides playing (the tags of songs, naming their files, cutting a piece out of one): a screen that lies over the tab.
    var tool by remember { mutableStateOf<MusicTool?>(null) }
    // The player of the whole screen; it is closed when the music stops (and it is never open without music).
    var player by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(hub.active) { if (!hub.active) player = false }
    // The foot of both tabs: the mini player and the switch between the tabs.
    val chrome: @Composable () -> Unit = {
        BottomChrome(hub, settings, settings.tab, { settings.updateTab(it) }, { player = true })
    }

    LaunchedEffect(uri) {
        if (uri != null) store.add(uri)
        refresh()
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        AnimatedContent(
            targetState = Place(uri, appearance, settings.tab),
            transitionSpec = {
                val from = initialState
                val to = targetState
                if (from.uri != null && to.uri != null) {
                    // From one file straight to the next: a quick cross-fade, so that two documents are not busy sliding at once.
                    fadeIn(tween(160)) togetherWith fadeOut(tween(120))
                } else if (to.uri != null || (to.appearance && !from.appearance)) {
                    (fadeIn(tween(240)) + slideInHorizontally(tween(280)) { it / 8 }) togetherWith fadeOut(tween(140))
                } else if (from.uri != null || (from.appearance && !to.appearance)) {
                    fadeIn(tween(240)) togetherWith (fadeOut(tween(160)) + slideOutHorizontally(tween(260)) { it / 8 })
                } else {
                    // From one tab to the other: the new one fades in over the old one, which stays whole (the exit waits as long as the entrance
                    // lasts and is over in a moment) until it is covered. Both have the same bar at the foot, so the old one must not fade out
                    // under it (two half-clear bars on top of each other would flicker).
                    fadeIn(tween(200)) togetherWith fadeOut(tween(1, delayMillis = 200))
                }
            },
            label = "screen"
        ) { place ->
            val u = place.uri
            if (u != null) {
                // The viewer can rename a file, move it to a folder or note where reading stopped, so the list is reloaded on the way back.
                Viewer(u, queue, onNavigate, { refresh(); onClose() }, store, settings)
            } else if (place.appearance) {
                AppearanceScreen(settings) { appearance = false }
            } else if (place.tab == AppTab.MUSIC) {
                MusicScreen(settings, music, hub, { tool = it }, chrome)
            } else {
                HomeScreen(
                    items = items,
                    folders = folders,
                    folder = folder,
                    store = store,
                    settings = settings,
                    onFolder = { folder = it },
                    onChanged = refresh,
                    onOpen = onOpen,
                    onAppearance = { appearance = true },
                    bottomBar = chrome
                )
            }
        }
        AnimatedVisibility(
            visible = player && hub.active && uri == null,
            modifier = Modifier.fillMaxSize(),
            enter = fadeIn(tween(200)) + slideInVertically(tween(300)) { it / 6 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(260)) { it / 6 }
        ) {
            NowPlayingScreen(hub, music, settings) { player = false }
        }
        // The tools lie over everything else, with the player below them: they are screens of their own and take the whole of the window.
        val active = tool
        if (active != null && uri == null) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                MusicToolScreen(active, music) { tool = null }
            }
        }
        val report = crash
        if (report != null && uri == null) {
            CrashDialog(report) {
                crashStore(ctx).markSeen()
                crash = null
            }
        }
    }
}
