// apps/web/src/lib/app/components/AddField.svelte.
package foo.tomu.ui.list

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import foo.tomu.R
import foo.tomu.core.protocol.MAX_ITEM_TEXT
import foo.tomu.core.protocol.cleanMultiline
import foo.tomu.ui.Ui
import foo.tomu.ui.theme.TomuTheme

/**
 * The field docked at the bottom. One submit is one entry: the text is never split, line breaks stay. A longer
 * draft than `maxHeight` scrolls inside the field. `onAdded` gets the new entry's id.
 */
@Composable
fun AddField(listId: String, ui: Ui, maxHeight: Dp, onAdded: (String) -> Unit) {
    val colors = TomuTheme.colors
    // Saved: the draft survives a rotation and the end of the process.
    val field = rememberTextFieldState()
    var busy by remember { mutableStateOf(false) }
    // Measured like the edit dialog: on the cleaned text, line breaks included.
    val tooLong by remember { derivedStateOf { cleanMultiline(field.text.toString()).length > MAX_ITEM_TEXT } }

    fun submit() {
        val text = field.text.toString()
        val clean = cleanMultiline(text)
        if (busy || clean.isEmpty() || clean.length > MAX_ITEM_TEXT) return
        busy = true
        ui.run {
            try {
                addItem(listId, text)?.let(onAdded)
                // What was typed in the meantime stays.
                if (field.text.toString() == text) field.clearText()
            } finally {
                busy = false
            }
        }
    }

    val label = stringResource(R.string.add_label)
    val shape = RoundedCornerShape(10.dp)
    val style = TomuTheme.type.item.copy(fontSize = 21.sp, color = colors.ink)

    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(thickness = 2.dp, color = colors.perf.copy(alpha = 0.45f))
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            BasicTextField(
                field,
                Modifier
                    .weight(1f)
                    .heightIn(min = 52.dp, max = maxHeight)
                    .semantics { contentDescription = label }
                    // Enter is a line break; Ctrl+Enter adds, like the "+" button.
                    .onPreviewKeyEvent {
                        val adds = it.key == Key.Enter && (it.isCtrlPressed || it.isMetaPressed)
                        if (adds && it.type == KeyEventType.KeyDown) submit()
                        adds
                    },
                textStyle = style,
                // No IME action: the enter key of a soft keyboard stays a line break.
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                cursorBrush = SolidColor(colors.ink),
                decorator = { input ->
                    Box(
                        Modifier.border(2.5.dp, colors.ink, shape).padding(horizontal = 14.dp, vertical = 10.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (field.text.isEmpty()) {
                            Text(stringResource(R.string.add_placeholder), color = colors.inkSoft, style = style)
                        }
                        input()
                    }
                },
            )
            val add = stringResource(R.string.add_button)
            Surface(
                ::submit,
                Modifier.size(52.dp).semantics { role = Role.Button },
                shape = shape,
                color = colors.ink,
                contentColor = colors.sheet,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_add), add, Modifier.size(28.dp))
                }
            }
        }
        if (tooLong) {
            // Gets what the field and button leave, and scrolls where large type needs more.
            Text(
                stringResource(R.string.item_too_long),
                Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold),
            )
        }
    }
}
