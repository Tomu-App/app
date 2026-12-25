// apps/web/src/lib/app/undo.svelte.ts.
package foo.tomu.model

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Deletes that wait for an undo window. Nothing is deleted before the window ends:
 * undo, drop and discarding (closing the app) all leave the data untouched.
 * Only one operation waits at a time; scheduling a new one commits the old one at once.
 *
 * Not thread safe: call it from the thread `scope` runs on.
 */
class PendingDeletes(private val scope: CoroutineScope, private val delayMs: Long = 6_000) {
    /** The waiting operation, for the undo bar. `number` tells apart two deletes that otherwise look the same. */
    data class Waiting(val listId: String, val count: Int, val number: Int)

    private class Op(
        val number: Int,
        val listId: String,
        val ids: List<String>,
        val commit: suspend (List<String>) -> Unit,
    ) {
        var timer: Job? = null
    }

    private var op: Op? = null
    private var scheduled = 0

    // Operations whose commit is running: their ids stay hidden until it settles, so rows do not flash back.
    private var committing = emptyList<Op>()

    private val _waiting = MutableStateFlow<Waiting?>(null)
    val waiting: StateFlow<Waiting?> = _waiting.asStateFlow()

    private val _hidden = MutableStateFlow<Map<String, Set<String>>>(emptyMap())

    /** Per list the ids that are waiting to be deleted and must not be shown. */
    val hidden: StateFlow<Map<String, Set<String>>> = _hidden.asStateFlow()

    /** Hides `ids` now and runs `commit` with them after the delay. */
    fun schedule(listId: String, ids: List<String>, commit: suspend (List<String>) -> Unit) {
        if (ids.isEmpty()) return
        commitNow()
        val next = Op(++scheduled, listId, ids.toList(), commit)
        next.timer = scope.launch {
            delay(delayMs)
            commitNow()
        }
        op = next
        publish()
    }

    /** Brings the hidden items back; deletes nothing. Also used when the app is closed. */
    fun undo() {
        if (take() != null) publish()
    }

    /** Ends the window now, as if its time had run out. */
    fun expire() {
        commitNow()
    }

    /** Runs the waiting operation now. It runs to its end even when the caller is cancelled. */
    suspend fun flush() {
        commitNow()?.join()
    }

    /** The list is gone: forget its waiting operation without running it. */
    fun drop(listId: String) {
        if (op?.listId == listId) undo()
    }

    private fun take(): Op? {
        val taken = op ?: return null
        taken.timer?.cancel()
        op = null
        return taken
    }

    private fun commitNow(): Job? {
        val taken = take() ?: return null
        committing = committing + taken
        publish()
        return scope.launch {
            try {
                taken.commit(taken.ids)
            } catch (_: Exception) {
                // The items stay in the list and show up again; nothing else to clean up.
            } finally {
                committing = committing - taken
                publish()
            }
        }
    }

    private fun publish() {
        _waiting.value = op?.let { Waiting(it.listId, it.ids.size, it.number) }
        _hidden.value = (committing + listOfNotNull(op))
            .groupBy { it.listId }
            .mapValues { (_, ops) -> ops.flatMapTo(HashSet()) { it.ids } }
    }
}
