package foo.tomu.ui.overview

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.TomuState
import foo.tomu.core.protocol.jsTrim
import foo.tomu.ui.Screen
import foo.tomu.ui.Ui
import foo.tomu.ui.components.DialogActions
import foo.tomu.ui.components.FolderPicker
import foo.tomu.ui.components.GhostButton
import foo.tomu.ui.components.LabelPicker
import foo.tomu.ui.components.SolidButton
import foo.tomu.ui.components.TitleField
import foo.tomu.ui.components.TomuDialog
import foo.tomu.ui.theme.TomuTheme

/** Creates a list and opens it. */
@Composable
fun NewListDialog(ui: Ui, state: TomuState, onClose: () -> Unit) {
    // Retained, not saved: they survive a rotation, and a title never reaches saved instance state.
    val title = retain { TextFieldState() }
    var labelIds by retain { mutableStateOf(emptyList<String>()) }
    var folderId by retain { mutableStateOf<String?>(null) }
    var busy by retain { mutableStateOf(false) }
    var tried by retain { mutableStateOf(false) }
    val failed by ui.failed.collectAsState()
    // Read when called, not taken from the last composition: a second tap can come before the next one.
    fun valid() = jsTrim(title.text.toString()).isNotEmpty() && !busy

    fun save() {
        if (!valid()) return
        busy = true
        tried = true
        ui.run {
            try {
                val id = createList(title.text.toString(), labelIds, folderId)
                onClose()
                ui.nav.open(Screen.ListDetail(id))
            } finally {
                busy = false
            }
        }
    }

    TomuDialog(stringResource(R.string.new_list), TomuTheme.largeView, onClose) {
        TitleField(title, ::save)
        LabelPicker(state.labels, labelIds, existingList = false) { labelIds = it }
        FolderPicker(state.folders, folderId) { folderId = it }
        if (tried && failed) {
            Text(stringResource(R.string.save_failed), Modifier.padding(bottom = 8.dp), style = TomuTheme.type.body)
        }
        DialogActions {
            GhostButton(stringResource(R.string.new_list_cancel), onClose)
            SolidButton(stringResource(R.string.new_list_save), ::save, enabled = valid())
        }
    }
}
