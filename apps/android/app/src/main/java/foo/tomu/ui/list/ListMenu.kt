// apps/web/src/lib/app/components/ListMenuDialog.svelte.
package foo.tomu.ui.list

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.ListInfo
import foo.tomu.core.Tomu
import foo.tomu.core.TomuState
import foo.tomu.core.protocol.jsTrim
import foo.tomu.core.store.Origin
import foo.tomu.model.finalRemovalText
import foo.tomu.ui.Screen
import foo.tomu.ui.Ui
import foo.tomu.ui.components.ConfirmDialog
import foo.tomu.ui.components.DialogActions
import foo.tomu.ui.components.FolderPicker
import foo.tomu.ui.components.GhostButton
import foo.tomu.ui.components.LabelPicker
import foo.tomu.ui.components.SolidButton
import foo.tomu.ui.components.TitleField
import foo.tomu.ui.components.TomuDialog
import foo.tomu.ui.theme.TomuTheme
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** What the menu shows. */
enum class MenuPage { MENU, RENAME, LABELS, FOLDER }

/**
 * The menu of one list, for as long as the caller composes it. `onClose` asks the caller to stop that, `onRemoved`
 * runs once the list was moved to the wastebin or removed for good. `onChangeOrder` is null where lists do not move.
 */
@Composable
fun ListMenu(
    listId: String,
    state: TomuState,
    ui: Ui,
    start: MenuPage,
    onChangeOrder: (() -> Unit)?,
    onClose: () -> Unit,
    onRemoved: () -> Unit,
) {
    val info = state.lists.find { it.id == listId }
    // Deleted elsewhere: nothing is left to act on, so the menu and its question go.
    if (info == null) {
        SideEffect { onClose() }
        return
    }
    // Retained, not saved: they survive a rotation, and a title never reaches saved instance state.
    var page by retain { mutableStateOf(start) }
    var asking by retain { mutableStateOf(false) }
    val title = retain { TextFieldState(info.title) }

    fun remove() = ui.run {
        if (!has(listId)) return@run
        purgeList(listId)
        ui.pending.drop(listId)
        onRemoved()
    }

    // With the wastebin on, the list goes there at once and the undo bar offers it back; otherwise ask first.
    fun choose() {
        if (state.binDays == 0) {
            asking = true
            return
        }
        onClose()
        ui.run {
            // A waiting delete of an entry would hide the undo of the wastebin on the bar, so it goes now.
            ui.pending.flush()
            if (!has(listId)) return@run
            binList(listId)
            ui.binUndo.show(listId)
            onRemoved()
        }
    }

    if (asking) {
        val text = finalRemovalText(info.origin)
        ConfirmDialog(
            title = stringResource(text.title),
            body = stringResource(text.body),
            confirm = stringResource(text.confirm),
            onConfirm = { remove() },
            onClose = onClose,
            deletes = true,
        )
        return
    }

    val heading = when (page) {
        MenuPage.MENU -> R.string.menu_title
        MenuPage.RENAME -> R.string.rename_title
        MenuPage.LABELS -> R.string.menu_labels
        MenuPage.FOLDER -> R.string.menu_folder
    }
    TomuDialog(stringResource(heading), TomuTheme.largeView, onClose) {
        when (page) {
            MenuPage.MENU -> {
                MenuRow(stringResource(R.string.menu_share)) {
                    onClose()
                    ui.nav.open(Screen.ListShare(listId))
                }
                MenuRow(stringResource(R.string.menu_rename)) {
                    title.setTextAndPlaceCursorAtEnd(info.title)
                    page = MenuPage.RENAME
                }
                MenuRow(stringResource(R.string.menu_labels)) { page = MenuPage.LABELS }
                MenuRow(stringResource(R.string.menu_folder)) { page = MenuPage.FOLDER }
                if (onChangeOrder != null) {
                    MenuRow(stringResource(R.string.change_order)) {
                        onClose()
                        onChangeOrder()
                    }
                }
                val last = if (info.origin == Origin.OWN) R.string.menu_delete else R.string.menu_remove
                MenuRow(stringResource(last), deletes = true, onClick = ::choose)
            }
            MenuPage.RENAME -> Rename(listId, title, ui, onBack = { page = MenuPage.MENU }, onDone = onClose)
            MenuPage.LABELS -> {
                Labels(info, state, ui)
                Back { page = MenuPage.MENU }
            }
            MenuPage.FOLDER -> {
                // Saved at once, like the labels.
                FolderPicker(state.folders, info.folderId) { folderId ->
                    ui.run { if (has(listId)) setListFolder(listId, folderId) }
                }
                Back { page = MenuPage.MENU }
            }
        }
    }
}

/** Whether the list is still there to act on: not deleted elsewhere, not already in the wastebin. */
private fun Tomu.has(listId: String): Boolean = state.value.lists.any { it.id == listId }

@Composable
private fun Rename(listId: String, title: TextFieldState, ui: Ui, onBack: () -> Unit, onDone: () -> Unit) {
    var busy by retain { mutableStateOf(false) }
    var tried by retain { mutableStateOf(false) }
    val failed by ui.failed.collectAsState()
    // Read when called, not taken from the last composition: a second tap can come before the next one.
    fun valid() = jsTrim(title.text.toString()).isNotEmpty() && !busy

    fun save() {
        if (!valid()) return
        busy = true
        tried = true
        val text = title.text.toString()
        ui.run {
            var saved = false
            try {
                if (has(listId)) renameList(listId, text)
                saved = true
                onDone()
            } finally {
                if (!saved) busy = false
            }
        }
    }

    TitleField(title, ::save)
    if (tried && failed) {
        Text(stringResource(R.string.save_failed), Modifier.padding(bottom = 8.dp), style = TomuTheme.type.body)
    }
    DialogActions {
        GhostButton(stringResource(R.string.menu_back), onBack)
        SolidButton(stringResource(R.string.new_list_save), ::save, enabled = valid())
    }
}

/** The choice is saved at once. A label that takes no more lists leaves the saved state, which keeps showing. */
@Composable
private fun Labels(info: ListInfo, state: TomuState, ui: Ui) {
    LabelPicker(state.labels, info.labelIds, existingList = true) { ids ->
        ui.run {
            if (!has(info.id)) return@run
            try {
                setListLabels(info.id, ids)
            } catch (_: IllegalStateException) {
                // A cancellation is one of these too.
                currentCoroutineContext().ensureActive()
            }
        }
    }
}

@Composable
private fun Back(onClick: () -> Unit) {
    DialogActions { GhostButton(stringResource(R.string.menu_back), onClick) }
}

@Composable
private fun MenuRow(text: String, deletes: Boolean = false, onClick: () -> Unit) {
    val color = if (deletes) TomuTheme.colors.danger else TomuTheme.colors.ink
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (deletes) Icon(painterResource(R.drawable.ic_delete), null, Modifier.size(26.dp), tint = color)
        Text(text, color = color, style = TomuTheme.type.button)
    }
    HorizontalDivider(thickness = 2.dp, color = TomuTheme.colors.perf)
}
