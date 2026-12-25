package foo.tomu.ui.components

import androidx.compose.foundation.background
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.ui.Ui
import foo.tomu.ui.theme.TomuTheme

/**
 * The ink bar at the bottom: a waiting delete or a list just binned, each with undo, and that a change did not work.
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
    val place = if (deletion != null || binned != null || failed) {
        Modifier.background(TomuTheme.colors.ink).windowInsetsPadding(insets)
    } else {
        // Above the navigation bar and the keyboard: what lies under them counts as not on screen.
        Modifier.offset { IntOffset(0, -insets.getBottom(this)) }.height(1.dp)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
            .then(place),
    ) {
        if (failed) Message(stringResource(R.string.save_failed))
        if (deletion != null) {
            Message(stringResource(R.string.undo_text, deletion.count)) { ui.pending.undo() }
        } else if (binned != null) {
            Message(stringResource(R.string.bin_undo_text)) { ui.binUndo.undo() }
        }
    }
}

@Composable
private fun Message(message: String, onUndo: (() -> Unit)? = null) {
    val colors = TomuTheme.colors
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(9.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(message, color = colors.sheet, style = TomuTheme.type.button)
        if (onUndo != null) GhostButton(stringResource(R.string.undo_button), onUndo, color = colors.sheet)
    }
}
