package foo.tomu.ui.overview

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.TomuState
import foo.tomu.core.protocol.MAX_TITLE
import foo.tomu.core.protocol.jsTrim
import foo.tomu.model.limited
import foo.tomu.ui.Screen
import foo.tomu.ui.Ui
import foo.tomu.ui.components.DialogActions
import foo.tomu.ui.components.FolderPicker
import foo.tomu.ui.components.GhostButton
import foo.tomu.ui.components.LabelPicker
import foo.tomu.ui.components.SolidButton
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

@Composable
private fun TitleField(state: TextFieldState, onDone: () -> Unit) {
    val colors = TomuTheme.colors
    BasicTextField(
        state,
        Modifier.fillMaxWidth().padding(bottom = 18.dp),
        inputTransformation = {
            val text = asCharSequence().toString()
            val kept = limited(text, MAX_TITLE).length
            if (kept < text.length) replace(kept, length, "")
        },
        textStyle = TomuTheme.type.body.copy(color = colors.ink),
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Sentences,
            imeAction = ImeAction.Done,
        ),
        onKeyboardAction = { onDone() },
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(colors.ink),
        decorator = { field ->
            Column {
                Text(
                    stringResource(R.string.new_list_title_field),
                    Modifier.padding(bottom = 4.dp),
                    style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold),
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 63.dp)
                        .border(3.dp, colors.ink, RoundedCornerShape(6.dp))
                        .padding(14.dp),
                    contentAlignment = Alignment.CenterStart,
                ) { field() }
            }
        },
    )
}
