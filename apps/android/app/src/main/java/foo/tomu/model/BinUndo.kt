// apps/web/src/lib/app/bin-undo.svelte.ts.
package foo.tomu.model

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The undo bar entry after a list went to the wastebin. One list at a time; showing another
 * replaces it. Unlike [PendingDeletes], the list is already binned, so undo restores it.
 *
 * Not thread safe: call it from the thread `scope` runs on.
 */
class BinUndo(
    private val scope: CoroutineScope,
    private val delayMs: Long = 6_000,
    private val restore: suspend (String) -> Unit,
) {
    private val _current = MutableStateFlow<String?>(null)

    /** The list that can be taken out of the wastebin again, for the undo bar. */
    val current: StateFlow<String?> = _current.asStateFlow()

    private var timer: Job? = null

    /** Offers the undo for `id`, replacing any shown one and restarting the timer. */
    fun show(id: String) {
        timer?.cancel()
        _current.value = id
        timer = scope.launch {
            delay(delayMs)
            dismiss()
        }
    }

    /** Restores the shown list. A failure is swallowed: the list may already be purged. */
    fun undo() {
        val id = _current.value ?: return
        dismiss()
        scope.launch {
            try {
                restore(id)
            } catch (_: Exception) {
                // Gone for good; nothing to show.
            }
        }
    }

    /** Hides the bar entry without restoring. */
    fun dismiss() {
        timer?.cancel()
        timer = null
        _current.value = null
    }
}
