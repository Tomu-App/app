package foo.tomu.ui

import android.util.Log
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import foo.tomu.LinkInbox
import foo.tomu.R
import foo.tomu.core.Tomu
import foo.tomu.core.protocol.parseLink
import foo.tomu.core.sync.SyncStatus
import foo.tomu.model.BinUndo
import foo.tomu.model.PendingDeletes
import foo.tomu.ui.components.Board
import foo.tomu.ui.components.LocalDeleteText
import foo.tomu.ui.components.LocalOffline
import foo.tomu.ui.components.Sheet
import foo.tomu.ui.components.UndoBar
import foo.tomu.ui.list.ListScreen
import foo.tomu.ui.overview.OverviewScreen
import foo.tomu.ui.settings.BinScreen
import foo.tomu.ui.settings.LicencesScreen
import foo.tomu.ui.settings.SettingsScreen
import foo.tomu.ui.share.LabelShareScreen
import foo.tomu.ui.share.LabelsScreen
import foo.tomu.ui.share.ListShareScreen
import foo.tomu.ui.theme.TomuTheme
import foo.tomu.update.UpdateCheck
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Offline is only said once it has lasted this long, so it does not flash at every start. */
private const val OFFLINE_AFTER_MS = 2_000L

/** The start of the client has ended; `client` is null when it failed. */
private class Started(val client: Tomu?)

/**
 * The app: a loading animation while the client starts, then its screens. A share link in `links` is stored and shown;
 * `onLinkDone` then lets go of the other copy of it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
fun TomuApp(
    tomu: Deferred<Tomu?>,
    pending: PendingDeletes,
    binUndo: BinUndo,
    scope: CoroutineScope,
    links: LinkInbox,
    backup: BackupFlow,
    updates: UpdateCheck? = null,
    onLinkDone: () -> Unit,
) {
    // Outside the branch below, so that it is restored before the client is there.
    val nav = rememberSaveable(saver = Navigator.Saver) { Navigator() }
    // A client that already runs shows at once, without an empty frame.
    val started by produceState(if (tomu.isCompleted) Started(tomu.getCompleted()) else null) {
        value = Started(tomu.await())
    }
    val link by links.pending.collectAsState()
    // Here and not on the link's screen: the link is stored even when that screen is left right away.
    LaunchedEffect(link) {
        val opening = link ?: return@LaunchedEffect
        nav.home()
        // Only the id goes into navigation, and with it into saved state.
        nav.open(Screen.Link(parseLink(opening)?.docId.orEmpty()))
        val client = tomu.await() ?: return@LaunchedEffect
        try {
            client.openLink(opening)
        } catch (e: Exception) {
            ensureActive()
            // Only the kind: the message of the exception may quote the link.
            Log.w("Tomu", "link failed: ${e.javaClass.simpleName}")
        }
        onLinkDone()
        links.pending.value = null
    }
    val client = started?.client
    if (client != null) {
        val state by client.state.collectAsState()
        val ui = remember(client, nav) { Ui(client, nav, pending, binUndo, scope, backup, updates) }
        // Who follows a link sees its list before anything else. A link that still waits counts too: it has not
        // reached the navigation yet in the first frame.
        if (!state.onboarded && !nav.viaShare && link == null) {
            TomuTheme(largeView = state.largeView) { Onboarding(state, ui, rememberOffline(state.status)) }
        } else {
            Shell(ui, opening = link != null)
        }
        BackupHost(ui)
    } else {
        TomuTheme {
            // Nothing waits for the animation: the screens replace it as soon as the client is there.
            if (started == null) {
                Loading()
            } else {
                Column(Modifier.fillMaxSize()) {
                    Board()
                    Sheet(offline = false) { Note(stringResource(R.string.start_failed)) }
                }
            }
        }
    }
}

/** The current screen and what lies over all of them. `opening` while a share link is not stored yet. */
@Composable
fun Shell(ui: Ui, opening: Boolean = false) {
    val state by ui.tomu.state.collectAsState()
    val waiting by ui.pending.waiting.collectAsState()
    val binned by ui.binUndo.current.collectAsState()
    val failed by ui.failed.collectAsState()
    // Kept here, so that the overview is where it was left.
    val overviewScroll = rememberLazyListState()
    // The same for the settings, from the wastebin and the licences. Opened from the overview, they start at the top.
    val settingsScroll = rememberScrollState()
    val seek = remember { SeekableTransitionState(ui.nav.current) }
    val transition = rememberTransition(seek, label = "screen")
    val swiping = followNavigation(ui.nav, seek)
    // Only once the overview has arrived: before, the settings are still seen sliding out.
    if (transition.currentState == Screen.Overview && transition.targetState == Screen.Overview) {
        LaunchedEffect(Unit) { settingsScroll.scrollTo(0) }
    }
    // What a list screen saves (draft, scroll position) is kept per list while another screen is on top of it.
    val lists = rememberSaveableStateHolder()
    val barShown = waiting != null || binned != null || failed

    LaunchedEffect(ui.nav.current) { ui.clearFailed() }

    TomuTheme(largeView = state.largeView) {
        CompositionLocalProvider(
            LocalOffline provides rememberOffline(state.status),
            LocalDeleteText provides state.deleteText,
        ) {
            Column(Modifier.fillMaxSize().background(TomuTheme.colors.sheet)) {
                // The bar below takes the space of the navigation bar and the keyboard, the screen must not leave it
                // free a second time.
                val bottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
                val above = if (barShown) Modifier.consumeWindowInsets(bottom) else Modifier
                transition.AnimatedContent(
                    Modifier.weight(1f).then(above),
                    transitionSpec = { screenChange(ui.nav.forward && !swiping) },
                ) { screen ->
                    // The screen that slides out is still on the display, but takes no taps and no screen reader.
                    val here = screen == ui.nav.current
                    Box(
                        (if (here) Modifier else Modifier.clearAndSetSemantics {})
                            .pointerInput(screen) { ignoreUnlessCurrent(screen, ui.nav) },
                        propagateMinConstraints = true,
                    ) {
                        when (screen) {
                            Screen.Overview -> OverviewScreen(ui, state, overviewScroll)
                            // Per id: another list starts with its own draft, marks and scroll position.
                            is Screen.ListDetail -> lists.SaveableStateProvider(screen.id) {
                                ListScreen(screen.id, state, ui)
                            }
                            is Screen.ListShare -> ListShareScreen(screen.id, state, ui)
                            Screen.Labels -> LabelsScreen(state, ui)
                            is Screen.LabelShare -> LabelShareScreen(screen.id, state, ui)
                            is Screen.Link -> LinkScreen(screen.docId, opening, state, ui)
                            Screen.Settings -> SettingsScreen(state, ui, settingsScroll)
                            Screen.Bin -> BinScreen(state, ui)
                            Screen.Licences -> LicencesScreen(ui)
                        }
                    }
                }
                UndoBar(ui)
            }
        }
    }
}

/** Takes every touch before `screen` sees it, once it is not the current one. Read per event, not per frame. */
private suspend fun PointerInputScope.ignoreUnlessCurrent(screen: Screen, nav: Navigator) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (screen != nav.current) event.changes.forEach { it.consume() }
        }
    }
}

/**
 * Moves `seek` to the current screen of `nav`. A back gesture draws the screen below along with the finger, but
 * navigates only when it is completed; cancelled, it slides back. Returns whether such a gesture is going on.
 */
@Composable
private fun followNavigation(nav: Navigator, seek: SeekableTransitionState<Screen>): Boolean {
    var swiping by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    PredictiveBackHandler(enabled = nav.canGoBack) { events ->
        progress = 0f
        try {
            // Without the gesture, as with the back button, there are no events.
            events.collect {
                progress = it.progress
                swiping = true
            }
            nav.back()
        } finally {
            swiping = false
        }
    }
    val current = nav.current
    val below = nav.previous
    if (swiping && below != null) {
        LaunchedEffect(progress, below) { seek.seekTo(progress, below) }
    } else {
        LaunchedEffect(current) {
            if (seek.currentState != current) {
                seek.animateTo(current)
            } else if (seek.targetState != current) {
                // Cancelled: the way back to where the gesture began.
                animate(seek.fraction, 0f) { value, _ -> launch { seek.seekTo(value.coerceIn(0f, 1f)) } }
                seek.snapTo(current)
            }
        }
    }
    return swiping
}

/** Forward, the next screen comes in from the end; back, the screen leaves that way. */
private fun AnimatedContentTransitionScope<Screen>.screenChange(forward: Boolean): ContentTransform {
    val towards = if (forward) SlideDirection.Start else SlideDirection.End
    return (slideIntoContainer(towards) { it / 4 } + fadeIn()) togetherWith
        (slideOutOfContainer(towards) { it / 4 } + fadeOut())
}

@Composable
private fun rememberOffline(status: SyncStatus): Boolean {
    val offline = status == SyncStatus.OFFLINE
    var lasted by remember { mutableStateOf(false) }
    LaunchedEffect(offline) {
        if (offline) delay(OFFLINE_AFTER_MS)
        lasted = offline
    }
    return offline && lasted
}

@Composable
private fun Note(text: String) {
    Text(text, Modifier.padding(horizontal = 18.dp, vertical = 32.dp), style = TomuTheme.type.item)
}
