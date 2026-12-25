package foo.tomu

import android.app.Application
import android.net.ConnectivityManager
import androidx.lifecycle.ProcessLifecycleOwner
import foo.tomu.core.Tomu
import foo.tomu.core.sync.OkHttpTransport
import foo.tomu.data.RoomStore
import foo.tomu.data.openTomuDatabase
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** One client per process: it starts with the app and lives as long as the process does. */
class TomuApplication : Application() {
    private val scope = MainScope()

    /** Without logging: URLs name documents. */
    val httpClient by lazy { OkHttpClient() }

    /** Done once the stored data is loaded. */
    lateinit var tomu: Deferred<Tomu>
        private set

    override fun onCreate() {
        super.onCreate()
        tomu = scope.async {
            val store = RoomStore(openTomuDatabase(this@TomuApplication))
            Tomu.start(store, OkHttpTransport(httpClient), BuildConfig.API_URL)
        }
        scope.launch {
            // Watched only now: the client has to be started before it can go online. An app that is in front by
            // then gets its start event right away.
            val lifecycle = AppLifecycle(tomu.await(), this)
            ProcessLifecycleOwner.get().lifecycle.addObserver(lifecycle)
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(lifecycle.networkCallback)
        }
    }
}
