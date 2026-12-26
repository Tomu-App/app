package foo.tomu.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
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
        decorator = { FieldFrame(label, it) },
    )
}

/** The one-line field of a password: dots, and no suggestions from the keyboard. */
@Composable
fun PasswordField(
    state: TextFieldState,
    @StringRes label: Int,
    type: ContentType,
    enabled: Boolean,
    onDone: () -> Unit,
) {
    val colors = TomuTheme.colors
    val name = stringResource(label)
    BasicSecureTextField(
        state,
        // In Compose 1.13 the field's dots are paint only: accessibility gets the password in plain text. This outer
        // value wins over the field's own. Autofill has its own property and still gets the real one.
        // A secure field that only keeps secrets from people who look.
        Modifier.fillMaxWidth().padding(bottom = 18.dp).semantics {
            contentType = type
            editableText = AnnotatedString("\u2022".repeat(state.text.length))
        },
        enabled = enabled,
        textStyle = TomuTheme.type.body.copy(color = colors.ink),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        onKeyboardAction = { onDone() },
        cursorBrush = SolidColor(colors.ink),
        decorator = { FieldFrame(name, it) },
    )
}

/** The label above the framed input. */
@Composable
private fun FieldFrame(label: String, field: @Composable () -> Unit) {
    Column {
        Text(label, Modifier.padding(bottom = 4.dp), style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold))
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 63.dp)
                .border(3.dp, TomuTheme.colors.ink, RoundedCornerShape(6.dp))
                .padding(14.dp),
            contentAlignment = Alignment.CenterStart,
        ) { field() }
    }
}
