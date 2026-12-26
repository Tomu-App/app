package foo.tomu

import android.net.ConnectivityManager
import android.net.Network
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import foo.tomu.core.Tomu
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Hands [observe] the observer once the client is started, and never when it cannot start. Its events run in this scope
 * and not in the coroutine that waits for the client: that one is finished long before the first of them.
 */
fun CoroutineScope.launchAppLifecycle(tomu: Deferred<Tomu?>, observe: (AppLifecycle) -> Unit): Job =
    launch { observe(AppLifecycle(tomu.await() ?: return@launch, this@launchAppLifecycle)) }

/** Ties the client to the app: in front it syncs, behind it sends what waits and disconnects. */
class AppLifecycle(private val tomu: Tomu, private val scope: CoroutineScope) : DefaultLifecycleObserver {
    /** For the default network: a network that returns skips the wait for the next reconnect. */
    val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = tomu.nudge()
    }

    // Undispatched: each call is in the client's queue before the next event arrives, whatever `scope` runs on.
    // A start that overtook a stop would leave the app offline while it is in front.
    override fun onStart(owner: LifecycleOwner) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { tomu.foreground() }
    }

    override fun onStop(owner: LifecycleOwner) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { tomu.background() }
    }
}
