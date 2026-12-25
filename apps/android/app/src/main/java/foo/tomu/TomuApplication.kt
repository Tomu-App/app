package foo.tomu

import android.app.Application
import android.net.ConnectivityManager
import androidx.lifecycle.ProcessLifecycleOwner
import foo.tomu.core.Tomu
import foo.tomu.core.sync.OkHttpTransport
import foo.tomu.data.RoomStore
import foo.tomu.data.openTomuDatabase
import foo.tomu.model.BinUndo
import foo.tomu.model.PendingDeletes
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import okhttp3.OkHttpClient

/** One client per process: it starts with the app and lives as long as the process does. */
open class TomuApplication : Application() {
    /** The app's scope, on the main thread: what runs in it outlives every screen. */
    val scope = MainScope()

    /** Here and not in a screen: a waiting delete and its undo stay when the screen changes or is recreated. */
    val pending = PendingDeletes(scope)
    val binUndo = BinUndo(scope) { tomu.await()?.restoreList(it) }

    /** Without logging: URLs name documents. */
    val httpClient by lazy { OkHttpClient() }

    /** Done once the stored data is loaded; null when it cannot be. */
    lateinit var tomu: Deferred<Tomu?>
        private set

    /** Open for tests, which bring a client without a server. */
    protected open suspend fun startClient(): Tomu {
        val store = RoomStore(openTomuDatabase(this))
        return Tomu.start(store, OkHttpTransport(httpClient), BuildConfig.API_URL)
    }

    override fun onCreate() {
        super.onCreate()
        tomu = scope.async { startOrNull(::startClient) }
        // Watched only once the client is started: it has to be before it can go online. An app that is in front by
        // then gets its start event right away.
        scope.launchAppLifecycle(tomu) { lifecycle ->
            ProcessLifecycleOwner.get().lifecycle.addObserver(lifecycle)
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(lifecycle.networkCallback)
        }
    }
}
