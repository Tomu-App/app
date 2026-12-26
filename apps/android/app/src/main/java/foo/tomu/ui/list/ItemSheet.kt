// apps/web/src/lib/app/components/ItemDialog.svelte.
package foo.tomu.ui.list

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.merge.ListItem
import foo.tomu.core.protocol.MAX_ITEM_TEXT
import foo.tomu.core.protocol.cleanMultiline
import foo.tomu.ui.Ui
import foo.tomu.ui.components.DeleteButton
import foo.tomu.ui.components.SolidButton
import foo.tomu.ui.theme.LargeScale
import foo.tomu.ui.theme.TomuTheme
import kotlinx.coroutines.launch

/** Changes or deletes one entry. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemSheet(listId: String, item: ListItem, ui: Ui, onClose: () -> Unit) {
    // Filled once: a change from elsewhere must not replace what is being typed. Saved, so it survives a rotation.
    val field = rememberTextFieldState(item.text)
    var busy by remember { mutableStateOf(false) }
    var tried by remember { mutableStateOf(false) }
    val failed by ui.failed.collectAsState()
    val sheet = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded))
    val scope = rememberCoroutineScope()
    val clean by remember { derivedStateOf { cleanMultiline(field.text.toString()) } }
    val tooLong = clean.length > MAX_ITEM_TEXT

    fun close() {
        scope.launch { sheet.hide() }.invokeOnCompletion { onClose() }
    }

    fun save() {
        // Read when called, not taken from the last composition: a second tap can come before the next one.
        val text = field.text.toString()
        val now = cleanMultiline(text)
        if (busy || now.isEmpty() || now.length > MAX_ITEM_TEXT) return
        busy = true
        tried = true
        ui.run {
            var saved = false
            try {
                editItem(listId, item.id, text)
                saved = true
                close()
            } finally {
                if (!saved) busy = false
            }
        }
    }

    // Once only: a second delete would end the undo window of the first.
    fun delete() {
        if (busy) return
        busy = true
        deleteLater(ui, listId, item.id)
        close()
    }

    // The sheet is a window of its own, which the large view of the screen behind it does not reach.
    val largeView = TomuTheme.largeView
    val lightSheet = TomuTheme.colors.sheet.luminance() > 0.5f
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = sheet,
        // Material's own handle is narrower than a finger needs.
        dragHandle = {
            Box(Modifier.width(48.dp), contentAlignment = Alignment.Center) { BottomSheetDefaults.DragHandle() }
        },
        // The status bar lies over the dimmed blue board, so its icons stay light.
        properties = ModalBottomSheetProperties(
            isAppearanceLightStatusBars = false,
            isAppearanceLightNavigationBars = lightSheet,
        ),
    ) {
        LargeScale(largeView) {
            val colors = TomuTheme.colors
            val label = stringResource(R.string.item_text_field)
            // Typing can start at once. The focus brings up the keyboard, the state puts the cursor at the end.
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(start = 18.dp, end = 18.dp, bottom = 18.dp),
            ) {
                Text(
                    stringResource(R.string.item_edit_title),
                    Modifier.padding(bottom = 14.dp).semantics { heading() },
                    style = TomuTheme.type.rowTitle,
                )
                // The field says it itself.
                Text(
                    label,
                    Modifier.padding(bottom = 4.dp).clearAndSetSemantics {},
                    style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold),
                )
                BasicTextField(
                    field,
                    Modifier
                        .fillMaxWidth()
                        .focusRequester(focus)
                        // A long text scrolls inside the field, so the buttons stay near.
                        .heightIn(min = 63.dp, max = 180.dp)
                        .semantics { contentDescription = label }
                        // Enter is a line break; Ctrl+Enter saves, like the button.
                        .onPreviewKeyEvent {
                            val saves = it.key == Key.Enter && (it.isCtrlPressed || it.isMetaPressed)
                            if (saves && it.type == KeyEventType.KeyDown) save()
                            saves
                        },
                    textStyle = TomuTheme.type.item.copy(color = colors.ink),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    cursorBrush = SolidColor(colors.ink),
                    decorator = { input ->
                        Box(Modifier.border(3.dp, colors.ink, RoundedCornerShape(6.dp)).padding(14.dp)) { input() }
                    },
                )
                val note = when {
                    tooLong -> R.string.item_too_long
                    tried && failed -> R.string.save_failed
                    else -> null
                }
                if (note != null) {
                    Text(
                        stringResource(note),
                        Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold),
                    )
                }
                FlowRow(
                    Modifier.fillMaxWidth().padding(top = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DeleteButton(stringResource(R.string.item_delete), ::delete)
                    SolidButton(
                        stringResource(R.string.item_save),
                        ::save,
                        enabled = clean.isNotEmpty() && !tooLong && !busy,
                    )
                }
            }
        }
    }
}

/** A deleted entry waits in the undo bar first. Outlives the screen, so it takes nothing from it. */
private fun deleteLater(ui: Ui, listId: String, itemId: String) {
    val tomu = ui.tomu
    ui.pending.schedule(listId, listOf(itemId)) { ids -> ids.forEach { tomu.deleteItem(listId, it) } }
}
