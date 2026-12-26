package foo.tomu.ui

import android.util.Log
import foo.tomu.core.Tomu
import foo.tomu.model.BinUndo
import foo.tomu.model.PendingDeletes
import foo.tomu.update.UpdateCheck
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What the screens work with. `scope` is the app's: a change outlives the screen that asked for it. */
class Ui(
    val tomu: Tomu,
    val nav: Navigator,
    val pending: PendingDeletes,
    val binUndo: BinUndo,
    private val scope: CoroutineScope,
    val backup: BackupFlow,
    /** Null in a build that does not look for updates. */
    val updates: UpdateCheck? = null,
) {
    private val _failed = MutableStateFlow(false)

    /** A change did not work; shown as `save_failed` until the next change or another screen. */
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    fun run(block: suspend Tomu.() -> Unit) {
        clearFailed()
        scope.launch {
            try {
                tomu.block()
            } catch (e: Exception) {
                ensureActive()
                // Only the kind: the message of the exception may quote content.
                Log.w("Tomu", "change failed: ${e.javaClass.simpleName}")
                _failed.value = true
            }
        }
    }

    fun clearFailed() {
        _failed.value = false
    }
}
