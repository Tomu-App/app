// apps/web/src/lib/app/components/RestoreDialog.svelte, UnassignedNotice.svelte and the saving of BackupSection.svelte.
package foo.tomu.ui

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import foo.tomu.R
import foo.tomu.core.RestoreResult
import foo.tomu.core.Tomu
import foo.tomu.core.Unassigned
import foo.tomu.core.backup.BackupError
import foo.tomu.core.backup.BackupException
import foo.tomu.core.backup.BackupPayload
import foo.tomu.core.backup.MAX_BACKUP_BYTES
import foo.tomu.core.backup.MIN_PASSWORD
import foo.tomu.core.backup.openBackup
import foo.tomu.ui.components.DialogActions
import foo.tomu.ui.components.GhostButton
import foo.tomu.ui.components.PasswordField
import foo.tomu.ui.components.SolidButton
import foo.tomu.ui.components.TomuDialog
import foo.tomu.ui.settings.Status
import foo.tomu.ui.theme.TomuTheme
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.text.Normalizer
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why nothing was saved. */
enum class SaveError(@StringRes val text: Int) {
    SHORT(R.string.backup_password_short),
    DIFFERS(R.string.backup_password_differs),
    TOO_LARGE(R.string.backup_too_large),
    FAILED(R.string.save_failed),
}

/** The system picker that is to be opened. */
enum class Picker { SAVE, OPEN }

/**
 * Saving and restoring a backup. A ViewModel: both outlive the screen and a rotation, and the file's bytes have no
 * place in saved instance state. The passwords are not kept here. The parameters are for tests.
 */
class BackupFlow(
    private val export: suspend Tomu.(String) -> ByteArray = { exportBackup(it) },
    private val open: (ByteArray, String) -> BackupPayload = { bytes, password -> openBackup(bytes, password) },
    private val restoreInto: suspend Tomu.(BackupPayload) -> RestoreResult = { restoreBackup(it) },
) : ViewModel() {
    /** Set until the host has opened it. */
    var picker by mutableStateOf<Picker?>(null)

    /** A picker is up or about to be. */
    private var picking = false

    /** From the tap on save until the file is written or the picker is left. */
    var saving by mutableStateOf(false)
        private set
    var saveError by mutableStateOf<SaveError?>(null)
        private set

    /** Counts the files written: the password fields start empty again after one. */
    var saves by mutableIntStateOf(0)
        private set

    /** The sealed backup that waits for the picker. */
    private var sealed: ByteArray? = null

    /** The restore dialog is open. */
    var restoring by mutableStateOf(false)
        private set
    var reading by mutableStateOf(false)
        private set

    /** The file is being opened or restored: nothing can be tapped then. */
    var busy by mutableStateOf(false)
        private set
    var file by mutableStateOf<ByteArray?>(null)
        private set

    @get:StringRes
    var restoreError by mutableStateOf<Int?>(null)
        private set
    var result by mutableStateOf<RestoreResult?>(null)
        private set

    /** A result has been closed during onboarding, which goes on to its last step. */
    var restoredAtStart by mutableStateOf(false)

    private var read: Job? = null

    fun save(tomu: Tomu, password: String, repeat: String) {
        if (saving || picking) return
        val normal = Normalizer.normalize(password, Normalizer.Form.NFC)
        saveError = when {
            normal.length < MIN_PASSWORD -> SaveError.SHORT
            normal != Normalizer.normalize(repeat, Normalizer.Form.NFC) -> SaveError.DIFFERS
            else -> null
        }
        if (saveError != null) return
        saving = true
        viewModelScope.launch {
            try {
                sealed = tomu.export(password)
                choose(Picker.SAVE)
            } catch (e: BackupException) {
                saveFailed(if (e.reason == BackupError.TOO_LARGE) SaveError.TOO_LARGE else SaveError.FAILED, e)
            } catch (e: OutOfMemoryError) {
                saveFailed(SaveError.TOO_LARGE, e)
            } catch (e: Exception) {
                ensureActive()
                saveFailed(SaveError.FAILED, e)
            }
        }
    }

    fun chooseFile() {
        // Not while sealing either: the save picker is about to come.
        if (!saving && !picking && !restoring) choose(Picker.OPEN)
    }

    private fun choose(which: Picker) {
        picking = true
        picker = which
    }

    /** There is no app that could pick a file. */
    fun pickerFailed(which: Picker, e: Exception) {
        picking = false
        if (which == Picker.SAVE) {
            sealed = null
            saveFailed(SaveError.FAILED, e)
        } else {
            restoring = true
            restoreError = R.string.save_failed
            log(e)
        }
    }

    /**
     * The save picker has answered, with null when it was left. Without the bytes the process has died behind the
     * picker: nothing can be written then.
     */
    fun written(uri: Uri?, tomu: Tomu, resolver: ContentResolver) {
        picking = false
        val bytes = sealed
        sealed = null
        if (uri == null) {
            saving = false
            return
        }
        viewModelScope.launch {
            val written = withContext(Dispatchers.IO) { write(resolver, uri, bytes) }
            if (!written) {
                saveError = SaveError.FAILED
            } else {
                try {
                    tomu.markBackupSaved()
                    saves++
                } catch (e: Exception) {
                    ensureActive()
                    saveFailed(SaveError.FAILED, e)
                }
            }
            saving = false
        }
    }

    // The URI may be an older backup that was chosen to be overwritten, maybe the only one. So it is deleted only
    // when it was empty before. Having opened it for writing proves nothing: a provider that writes to a copy first
    // empties nothing, and "I truncated it, honest" would delete the untouched original.
    // Deletes in here and not after it: a cancelled scope would not get that far, and half a file would stay.
    private fun write(resolver: ContentResolver, uri: Uri, bytes: ByteArray?): Boolean {
        val wasEmpty = try {
            isEmpty(resolver, uri)
        } catch (e: Exception) {
            log(e)
            false
        }
        try {
            if (bytes != null) {
                // "wt": plain "w" keeps the tail of a longer file that is overwritten, on some providers.
                resolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
                return true
            }
        } catch (e: Exception) {
            log(e)
        }
        try {
            if (wasEmpty) DocumentsContract.deleteDocument(resolver, uri)
        } catch (e: Exception) {
            log(e)
        }
        return false
    }

    // Reads, because a provider's size may be unknown or wrong. A size above zero still counts: a cloud copy that did
    // not load reads as nothing. Throws when it cannot tell, and the file stays.
    private fun isEmpty(resolver: ContentResolver, uri: Uri): Boolean =
        !hasSize(resolver, uri) && resolver.openInputStream(uri)!!.use { it.read() } == -1

    private fun hasSize(resolver: ContentResolver, uri: Uri): Boolean =
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            val column = it.getColumnIndex(OpenableColumns.SIZE)
            column >= 0 && it.moveToFirst() && it.getLong(column) > 0
        } == true

    /** The open picker has answered, with null when it was left. */
    fun opened(uri: Uri?, resolver: ContentResolver) {
        picking = false
        if (uri == null) return
        clearRestore()
        restoring = true
        reading = true
        read = viewModelScope.launch {
            try {
                // One byte over the limit tells an oversize file, whatever size its provider claims.
                val bytes = withContext(Dispatchers.IO) {
                    resolver.openInputStream(uri)!!.use { readAtMost(it, MAX_BACKUP_BYTES + 1) }
                }
                if (bytes.size > MAX_BACKUP_BYTES) restoreError = R.string.backup_not_backup else file = bytes
            } catch (e: OutOfMemoryError) {
                restoreError = R.string.backup_not_backup
                log(e)
            } catch (e: Exception) {
                ensureActive()
                restoreError = R.string.save_failed
                log(e)
            }
            reading = false
        }
    }

    fun restore(tomu: Tomu, password: String) {
        val bytes = file
        if (busy || bytes == null) return
        busy = true
        restoreError = null
        viewModelScope.launch {
            try {
                val payload = withContext(Dispatchers.Default) { open(bytes, password) }
                result = tomu.restoreInto(payload)
                file = null
            } catch (e: BackupException) {
                restoreError = message(e.reason)
                log(e)
            } catch (e: OutOfMemoryError) {
                restoreError = R.string.backup_not_backup
                log(e)
            } catch (e: Exception) {
                ensureActive()
                restoreError = R.string.save_failed
                log(e)
            }
            busy = false
        }
    }

    fun closeRestore(atStart: Boolean) {
        if (busy) return
        if (atStart && result != null) restoredAtStart = true
        clearRestore()
    }

    private fun clearRestore() {
        read?.cancel()
        restoring = false
        reading = false
        file = null
        restoreError = null
        result = null
    }

    private fun saveFailed(error: SaveError, e: Throwable) {
        saveError = error
        saving = false
        log(e)
    }

    // Only the kind: the message of an exception may quote content or a file name.
    private fun log(e: Throwable) {
        Log.w("Tomu", "backup failed: ${e.javaClass.simpleName}")
    }
}

@StringRes
private fun message(reason: BackupError): Int = when (reason) {
    BackupError.WRONG_PASSWORD -> R.string.backup_wrong_password
    BackupError.NEWER_VERSION -> R.string.backup_newer
    BackupError.DAMAGED -> R.string.backup_damaged
    // Only saving has lists that are too large; a file that big is simply not one of ours.
    BackupError.NOT_BACKUP, BackupError.TOO_LARGE -> R.string.backup_not_backup
}

private fun readAtMost(input: InputStream, limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (out.size() < limit) {
        val count = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (count < 0) break
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}

/**
 * The file pickers and the dialogs of backup and restore. It lies beside the screens, in one place: a picker's result
 * finds it again after the process died, whichever screen shows then.
 */
@Composable
fun BackupHost(ui: Ui) {
    val flow = ui.backup
    val state by ui.tomu.state.collectAsState()
    val resolver = LocalContext.current.applicationContext.contentResolver
    val create = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) {
        flow.written(it, ui.tomu, resolver)
    }
    val openFile = rememberLauncherForActivityResult(OpenDocument()) { flow.opened(it, resolver) }
    LaunchedEffect(flow.picker) {
        val which = flow.picker ?: return@LaunchedEffect
        flow.picker = null
        try {
            when (which) {
                Picker.SAVE -> create.launch("tomu-backup-${LocalDate.now()}.tomu")
                Picker.OPEN -> openFile.launch(arrayOf("*/*"))
            }
        } catch (e: ActivityNotFoundException) {
            flow.pickerFailed(which, e)
        }
    }

    TomuTheme(largeView = state.largeView) {
        if (flow.restoring) {
            RestoreDialog(ui, state.largeView) { flow.closeRestore(atStart = !state.onboarded && !ui.nav.viaShare) }
        } else if (state.unassigned.isNotEmpty()) {
            val dismiss = { ui.run { dismissUnassigned() } }
            TomuDialog(stringResource(R.string.labels_heading), state.largeView, dismiss) {
                Lost(state.unassigned)
                Done(dismiss)
            }
        }
    }
}

@Composable
private fun RestoreDialog(ui: Ui, largeView: Boolean, onClose: () -> Unit) {
    val flow = ui.backup
    TomuDialog(stringResource(R.string.backup_restore), largeView, onClose, closable = !flow.busy) {
        val result = flow.result
        if (result != null) {
            Text(
                stringResource(R.string.backup_restored, result.added),
                Modifier.padding(bottom = 16.dp),
                style = TomuTheme.type.item.copy(fontWeight = FontWeight.Bold),
            )
            Lost(result.unassigned)
            Done(onClose)
            return@TomuDialog
        }
        // In memory only: it stays over a rotation and is never written to saved state.
        val password = retain { TextFieldState() }
        fun restore() = flow.restore(ui.tomu, password.text.toString())
        // Without a file there is nothing a password could open.
        if (flow.reading || flow.file != null) {
            PasswordField(password, R.string.backup_password, ContentType.Password, !flow.busy, ::restore)
        }
        if (flow.reading || flow.busy) Status(stringResource(R.string.backup_working))
        flow.restoreError?.let { Status(stringResource(it)) }
        DialogActions {
            GhostButton(stringResource(R.string.confirm_cancel), onClose, enabled = !flow.busy)
            SolidButton(
                stringResource(R.string.backup_restore_button),
                ::restore,
                enabled = flow.file != null && !flow.busy,
            )
        }
    }
}

/** The lists that lost a private label. */
@Composable
private fun Lost(items: List<Unassigned>) {
    if (items.isEmpty()) return
    Text(stringResource(R.string.backup_unassigned), Modifier.padding(bottom = 12.dp), style = TomuTheme.type.body)
    for (item in items) {
        Text(
            stringResource(R.string.backup_unassigned_item, item.list, item.label),
            Modifier.padding(bottom = 6.dp),
            style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold),
        )
    }
}

@Composable
private fun Done(onClick: () -> Unit) {
    DialogActions { SolidButton(stringResource(R.string.backup_close), onClick) }
}
