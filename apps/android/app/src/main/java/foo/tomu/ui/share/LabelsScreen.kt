// apps/web/src/routes/labels/+page.svelte.
package foo.tomu.ui.share

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.LabelInfo
import foo.tomu.core.TomuState
import foo.tomu.model.labelText
import foo.tomu.ui.Screen
import foo.tomu.ui.Ui
import foo.tomu.ui.components.GhostButton
import foo.tomu.ui.components.LabelTag
import foo.tomu.ui.components.SolidButton
import foo.tomu.ui.theme.TomuTheme

/** Every label with the way to its share screen. */
@Composable
fun LabelsScreen(state: TomuState, ui: Ui) {
    val title = stringResource(R.string.labels_share_button)
    SharePage(title, ui, back = R.string.back_to_lists) {
        ShareTitle(title)
        if (state.labels.isEmpty()) {
            Hint(stringResource(R.string.labels_none))
            Hint(stringResource(R.string.labels_none_hint))
            SolidButton(stringResource(R.string.settings_button), { ui.nav.open(Screen.Settings) })
        } else {
            Hint(stringResource(R.string.labels_share_explain))
            for (label in state.labels) {
                key(label.id) { Row(label) { ui.nav.open(Screen.LabelShare(label.id)) } }
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        Modifier.padding(bottom = 12.dp),
        color = TomuTheme.colors.inkSoft,
        style = TomuTheme.type.body,
    )
}

@Composable
private fun Row(label: LabelInfo, onShare: () -> Unit) {
    val spoken = stringResource(R.string.settings_share_item, labelText(label))
    val perf = TomuTheme.colors.perf
    FlowRow(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        // The gap belongs to the tag, so that a button on a line of its own starts at the edge.
        Box(Modifier.padding(end = 16.dp)) { LabelTag(label) }
        GhostButton(
            stringResource(R.string.menu_share),
            onShare,
            Modifier.semantics { contentDescription = spoken },
        )
    }
    Canvas(Modifier.fillMaxWidth().height(1.dp)) {
        val width = size.height
        drawLine(
            perf,
            Offset(0f, center.y),
            Offset(size.width, center.y),
            width,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4 * width, 3 * width)),
        )
    }
}
