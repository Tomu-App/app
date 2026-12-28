// apps/web/src/lib/app/components/BackupSection.svelte; the file and its dialogs are in ui/BackupFlow.kt.
package foo.tomu.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.TomuState
import foo.tomu.currentLanguage
import foo.tomu.ui.Ui
import foo.tomu.ui.components.DialogActions
import foo.tomu.ui.components.GhostButton
import foo.tomu.ui.components.PasswordField
import foo.tomu.ui.components.SolidButton
import foo.tomu.ui.components.TomuDialog
import foo.tomu.ui.theme.TomuTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private val questions = listOf(
    R.string.backup_about_why to R.string.backup_about_why_text,
    R.string.backup_about_password to R.string.backup_about_password_text,
    R.string.backup_about_forgot to R.string.backup_about_forgot_text,
    R.string.backup_about_keep to R.string.backup_about_keep_text,
    R.string.backup_about_restore to R.string.backup_about_restore_text,
)

/** Explains what a backup and its password are for. */
@Composable
private fun AboutBackup(onClose: () -> Unit) {
    TomuDialog(stringResource(R.string.backup_about_title), TomuTheme.viewSize, onClose) {
        for ((question, answer) in questions) {
            Text(
                stringResource(question),
                Modifier.padding(bottom = 4.dp).semantics { heading() },
                style = TomuTheme.type.button,
            )
            Text(stringResource(answer), Modifier.padding(bottom = 18.dp), style = TomuTheme.type.body)
        }
        DialogActions { SolidButton(stringResource(R.string.backup_close), onClose) }
    }
}

@Composable
internal fun BackupSection(state: TomuState, ui: Ui) {
    val flow = ui.backup
    // Retained, not saved: a password stays over a rotation and goes nowhere else.
    val password = retain(flow.saves) { TextFieldState() }
    val repeat = retain(flow.saves) { TextFieldState() }
    fun save() = flow.save(ui.tomu, password.text.toString(), repeat.text.toString())

    var about by retain { mutableStateOf(false) }

    // A link in the text would be the obvious way, but Compose gives it a node without a name, and screen readers are
    // left to guess what "nothing, button" does. So the whole sentence opens the dialog: more thumb for free.
    val more = SpanStyle(TomuTheme.colors.ink, fontWeight = FontWeight.Bold, textDecoration = TextDecoration.Underline)
    Text(
        buildAnnotatedString {
            append(stringResource(R.string.backup_hint))
            append(" ")
            withStyle(more) { append(stringResource(R.string.backup_more)) }
        },
        Modifier
            .clickable(onClickLabel = stringResource(R.string.backup_about_title), role = Role.Button) { about = true }
            .heightIn(min = 54.dp)
            .wrapContentHeight()
            .padding(bottom = 12.dp),
        color = TomuTheme.colors.inkSoft,
        style = TomuTheme.type.body,
    )
    if (about) AboutBackup { about = false }
    PasswordField(password, R.string.backup_password, ContentType.NewPassword, !flow.saving, ::save)
    PasswordField(repeat, R.string.backup_password_repeat, ContentType.NewPassword, !flow.saving, ::save)
    // Wraps instead of clipping where the two do not fit side by side.
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SolidButton(stringResource(R.string.backup_save), ::save, enabled = !flow.saving)
        GhostButton(stringResource(R.string.backup_restore_button), flow::chooseFile, enabled = !flow.saving)
    }
    if (flow.saving) Status(stringResource(R.string.backup_working))
    flow.saveError?.let { Status(stringResource(it.text)) }
    if (state.lastBackup > 0) {
        val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
            .withLocale(Locale.forLanguageTag(currentLanguage(LocalContext.current)))
            .format(Instant.ofEpochMilli(state.lastBackup).atZone(ZoneId.systemDefault()))
        Status(stringResource(R.string.backup_last, date))
    }
}
