// apps/web/src/routes/labels/+page.svelte.
package foo.tomu.ui.share

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import foo.tomu.ui.components.DashedRule
import foo.tomu.ui.components.GhostButton
import foo.tomu.ui.components.Hint
import foo.tomu.ui.components.LabelTag
import foo.tomu.ui.components.Page
import foo.tomu.ui.components.PageTitle
import foo.tomu.ui.components.SolidButton

/** Every label with the way to its share screen. */
@Composable
fun LabelsScreen(state: TomuState, ui: Ui) {
    val title = stringResource(R.string.labels_share_button)
    Page(title, ui, back = R.string.back_to_lists) {
        PageTitle(title)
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
private fun Row(label: LabelInfo, onShare: () -> Unit) {
    val spoken = stringResource(R.string.settings_share_item, labelText(label))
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
    DashedRule()
}
