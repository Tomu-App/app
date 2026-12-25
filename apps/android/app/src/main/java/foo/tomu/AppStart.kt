package foo.tomu

import android.util.Log
import foo.tomu.core.Tomu
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Null when the client cannot start, e.g. because the stored data cannot be read. A crash here would repeat at every
 * start. The data stays as it is: it exists only on this device.
 */
suspend fun startOrNull(start: suspend () -> Tomu): Tomu? = try {
    start()
} catch (e: Exception) {
    coroutineContext.ensureActive()
    // Only the kind: the message of the exception may quote content.
    Log.w("Tomu", "start failed: ${e.javaClass.simpleName}")
    null
}
