package foo.tomu.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.ui.Ui
import foo.tomu.ui.theme.TomuTheme

/**
 * The ink bar at the bottom: a waiting delete or a list just binned, each with undo, and that a change did not work.
 * Takes no room while there is nothing to say.
 */
@Composable
fun UndoBar(ui: Ui) {
    val waiting by ui.pending.waiting.collectAsState()
    val binned by ui.binUndo.current.collectAsState()
    val failed by ui.failed.collectAsState()
    val deletion = waiting
    if (deletion == null && binned == null && !failed) return
    Column(
        Modifier
            .fillMaxWidth()
            .background(TomuTheme.colors.ink)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
            )
            .semantics { liveRegion = LiveRegionMode.Polite },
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
        if (onUndo != null) {
            // The ghost button of this bar: its border is the sheet's colour.
            Surface(
                onUndo,
                Modifier.semantics { role = Role.Button },
                shape = RoundedCornerShape(6.dp),
                color = Color.Transparent,
                contentColor = colors.sheet,
                border = BorderStroke(3.dp, colors.sheet),
            ) {
                Box(
                    Modifier.heightIn(min = 54.dp).widthIn(min = 54.dp).padding(horizontal = 22.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(R.string.undo_button), style = TomuTheme.type.button)
                }
            }
        }
    }
}
