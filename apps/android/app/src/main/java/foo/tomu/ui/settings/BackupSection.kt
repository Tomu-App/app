// apps/web/src/lib/app/components/BackupSection.svelte; the file and its dialogs are in ui/BackupFlow.kt.
package foo.tomu.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.TomuState
import foo.tomu.currentLanguage
import foo.tomu.ui.Ui
import foo.tomu.ui.components.GhostButton
import foo.tomu.ui.components.Hint
import foo.tomu.ui.components.PasswordField
import foo.tomu.ui.components.SolidButton
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

@Composable
internal fun BackupSection(state: TomuState, ui: Ui) {
    val flow = ui.backup
    // Retained, not saved: a password stays over a rotation and goes nowhere else.
    val password = retain(flow.saves) { TextFieldState() }
    val repeat = retain(flow.saves) { TextFieldState() }
    fun save() = flow.save(ui.tomu, password.text.toString(), repeat.text.toString())

    Hint(stringResource(R.string.backup_warning))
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
