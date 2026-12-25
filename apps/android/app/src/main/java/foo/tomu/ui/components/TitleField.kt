package foo.tomu.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.protocol.MAX_TITLE
import foo.tomu.model.limited
import foo.tomu.ui.theme.TomuTheme

/**
 * The field for one line, by default the title of a list; the keyboard's "Done" calls `onDone`. `modifier` is that of
 * the text input itself.
 */
@Composable
fun TitleField(
    state: TextFieldState,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
    label: String = stringResource(R.string.new_list_title_field),
    maxLength: Int = MAX_TITLE,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.Sentences,
    // Without it, `modifier` has to name the field for screen readers.
    showLabel: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = TomuTheme.colors
    BasicTextField(
        state,
        modifier.fillMaxWidth().padding(bottom = 18.dp),
        inputTransformation = {
            val text = asCharSequence().toString()
            val kept = limited(text, maxLength).length
            if (kept < text.length) replace(kept, length, "")
        },
        textStyle = TomuTheme.type.body.copy(color = colors.ink),
        keyboardOptions = KeyboardOptions(
            capitalization = capitalization,
            imeAction = ImeAction.Done,
        ),
        onKeyboardAction = { onDone() },
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(colors.ink),
        decorator = { field ->
            Column {
                if (showLabel) {
                    Text(
                        label,
                        Modifier.padding(bottom = 4.dp),
                        style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold),
                    )
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 63.dp)
                        .border(3.dp, colors.ink, RoundedCornerShape(6.dp)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f).padding(14.dp)) { field() }
                    trailing?.invoke()
                }
            }
        },
    )
}
