package foo.tomu

import android.app.Application
import android.net.ConnectivityManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import foo.tomu.core.Tomu
import foo.tomu.core.sync.OkHttpTransport
import foo.tomu.data.RoomStore
import foo.tomu.data.openTomuDatabase
import foo.tomu.model.BinUndo
import foo.tomu.model.PendingDeletes
import foo.tomu.update.UpdateCheck
import foo.tomu.update.fetchLatestCode
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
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

    /** Null in a build that does not look for updates. */
    val updates: UpdateCheck? by lazy {
        if (!BuildConfig.UPDATE_CHECK) return@lazy null
        val prefs = getSharedPreferences("update", MODE_PRIVATE)
        UpdateCheck(prefs, BuildConfig.VERSION_CODE, System::currentTimeMillis) {
            fetchLatestCode(httpClient, BuildConfig.UPDATE_URL)
        }
    }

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
        updates?.let { updates ->
            ProcessLifecycleOwner.get().lifecycle.addObserver(
                object : DefaultLifecycleObserver {
                    override fun onStart(owner: LifecycleOwner) {
                        scope.launch { updates.check() }
                    }
                },
            )
        }
        // Watched only once the client is started: it has to be before it can go online. An app that is in front by
        // then gets its start event right away.
        scope.launchAppLifecycle(tomu) { lifecycle ->
            ProcessLifecycleOwner.get().lifecycle.addObserver(lifecycle)
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(lifecycle.networkCallback)
        }
    }
}
