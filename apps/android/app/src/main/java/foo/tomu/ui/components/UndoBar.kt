package foo.tomu.ui.components

import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import foo.tomu.R
import foo.tomu.ui.Ui
import foo.tomu.ui.theme.TomuTheme
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The ink bar at the bottom: a waiting delete or a list just binned, each with undo, and that a change did not work.
 * It can be dragged away to the left, right or down, which ends the undo window at once.
 * While there is nothing to say it is a hairline that does not show: a screen reader only reliably reads out what
 * appears in a live region it knew before.
 */
@Composable
fun UndoBar(ui: Ui) {
    val waiting by ui.pending.waiting.collectAsState()
    val binned by ui.binUndo.current.collectAsState()
    val failed by ui.failed.collectAsState()
    val deletion = waiting
    val insets = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
    val shown = deletion != null || binned != null || failed
    // Only what is on the bar: a binned list behind a waiting delete gets its turn.
    val dismiss = {
        ui.clearFailed()
        if (deletion != null) ui.pending.expire() else ui.binUndo.dismiss()
    }
    // What is on the bar: the next message starts in its place, and a drag begun on another one does not remove it.
    val content = Triple(failed, deletion, binned.takeIf { deletion == null })
    val drag = if (shown) Modifier.swipeAway(content, dismiss) else Modifier
    val place = if (shown) {
        Modifier.background(TomuTheme.colors.ink).windowInsetsPadding(insets)
    } else {
        // Above the navigation bar and the keyboard: what lies under them counts as not on screen.
        Modifier.offset { IntOffset(0, -insets.getBottom(this)) }.height(1.dp)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
            .then(drag)
            .then(place),
    ) {
        if (failed) Message(stringResource(R.string.save_failed), dismiss)
        if (deletion != null) {
            Message(stringResource(R.string.undo_text, deletion.count), dismiss) { ui.pending.undo() }
        } else if (binned != null) {
            Message(stringResource(R.string.bin_undo_text), dismiss) { ui.binUndo.undo() }
        }
    }
}

/**
 * Follows the finger left, right and down. Let go past a third of the width or half of the height it calls
 * `onAway`, else it snaps back. A tap still reaches the buttons on it. Another `content` starts over, also in the
 * middle of a drag.
 */
@Composable
private fun Modifier.swipeAway(content: Any, onAway: () -> Unit): Modifier {
    var moved by remember(content) { mutableStateOf(Offset.Zero) }
    val away by rememberUpdatedState(onAway)
    val scope = rememberCoroutineScope()
    var back by remember(content) { mutableStateOf<Job?>(null) }
    return testTag("undoBar")
        .offset { moved.round() }
        .pointerInput(content) {
            fun snapBack() {
                back = scope.launch { animate(Offset.VectorConverter, moved, Offset.Zero) { value, _ -> moved = value } }
            }
            detectDragGestures(
                onDragStart = { back?.cancel() },
                onDragEnd = {
                    if (abs(moved.x) > size.width / 3f || moved.y > size.height / 2f) away() else snapBack()
                },
                onDragCancel = ::snapBack,
            ) { change, amount ->
                change.consume()
                moved = Offset(moved.x + amount.x, (moved.y + amount.y).coerceAtLeast(0f))
            }
        }
}

@Composable
private fun Message(message: String, onDismiss: () -> Unit, onUndo: (() -> Unit)? = null) {
    val colors = TomuTheme.colors
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(9.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            message,
            Modifier.semantics {
                dismiss {
                    onDismiss()
                    true
                }
            },
            color = colors.sheet,
            style = TomuTheme.type.button,
        )
        if (onUndo != null) GhostButton(stringResource(R.string.undo_button), onUndo, color = colors.sheet)
    }
}
