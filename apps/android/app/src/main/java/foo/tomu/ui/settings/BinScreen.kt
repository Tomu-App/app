// apps/web/src/routes/bin/+page.svelte.
package foo.tomu.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.ListInfo
import foo.tomu.core.TomuState
import foo.tomu.core.store.Origin
import foo.tomu.model.daysLeft
import foo.tomu.model.finalRemovalText
import foo.tomu.ui.Ui
import foo.tomu.ui.components.ConfirmDialog
import foo.tomu.ui.components.DashedRule
import foo.tomu.ui.components.DeleteButton
import foo.tomu.ui.components.GhostButton
import foo.tomu.ui.components.Hint
import foo.tomu.ui.components.Page
import foo.tomu.ui.components.PageTitle
import foo.tomu.ui.theme.TomuTheme

/** The lists in the wastebin: each can come back, or go for good after a question. */
@Composable
fun BinScreen(state: TomuState, ui: Ui) {
    // The list the question is about.
    var asked by retain { mutableStateOf<String?>(null) }
    val now = remember { System.currentTimeMillis() }
    val title = stringResource(R.string.bin_title)

    Page(title, ui, back = R.string.settings_title) {
        PageTitle(title)
        if (state.bin.isEmpty()) Hint(stringResource(R.string.bin_empty))
        for (list in state.bin) {
            key(list.id) {
                Row(list, daysLeft(list.binUntil ?: now, now), onRestore = { restore(list.id, ui) }) {
                    asked = list.id
                }
            }
        }
    }

    asked?.let { id ->
        val list = state.bin.find { it.id == id }
        // Restored or purged meanwhile: there is nothing left to ask about.
        if (list == null) {
            SideEffect { asked = null }
            return@let
        }
        val text = finalRemovalText(list.origin)
        ConfirmDialog(
            title = stringResource(text.title),
            body = stringResource(text.body),
            confirm = stringResource(text.confirm),
            onConfirm = { purge(id, ui) },
            onClose = { asked = null },
            deletes = true,
        )
    }
}

private fun restore(listId: String, ui: Ui) {
    // The bar's undo would do the same.
    if (ui.binUndo.current.value == listId) ui.binUndo.dismiss()
    ui.run { if (state.value.bin.any { it.id == listId }) restoreList(listId) }
}

private fun purge(listId: String, ui: Ui) = ui.run {
    if (state.value.bin.none { it.id == listId }) return@run
    purgeList(listId)
    ui.pending.drop(listId)
    // Nothing is left to take out of the wastebin.
    if (ui.binUndo.current.value == listId) ui.binUndo.dismiss()
}

@Composable
private fun Row(list: ListInfo, days: Int, onRestore: () -> Unit, onPurge: () -> Unit) {
    val own = list.origin == Origin.OWN
    val colors = TomuTheme.colors
    FlowRow(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.padding(end = 16.dp)) {
            Text(list.title, style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold))
            Text(
                stringResource(if (own) R.string.bin_own else R.string.bin_others),
                color = colors.inkSoft,
                style = TomuTheme.type.body,
            )
            Text(
                if (days == 1) {
                    stringResource(R.string.bin_days_left_one)
                } else {
                    stringResource(R.string.bin_days_left_other, days)
                },
                color = colors.inkSoft,
                style = TomuTheme.type.body,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val restore = stringResource(R.string.bin_restore_named, list.title)
            GhostButton(
                stringResource(R.string.bin_restore),
                onRestore,
                Modifier.semantics { contentDescription = restore },
            )
            val purge = stringResource(if (own) R.string.bin_delete_named else R.string.bin_remove_named, list.title)
            DeleteButton(
                stringResource(if (own) R.string.bin_delete_now else R.string.bin_remove_now),
                onPurge,
                spoken = purge,
            )
        }
    }
    DashedRule()
}
