package foo.tomu

import android.net.Network
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import foo.tomu.core.BACKGROUND_GRACE_MS
import foo.tomu.core.FakeTransport
import foo.tomu.core.MemoryStore
import foo.tomu.core.Tomu
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowNetwork

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AppLifecycleTest {
    private val transport = FakeTransport()

    /** The observer together with the lifecycle that drives it. */
    private class App(val tomu: Tomu, val observer: AppLifecycle) : LifecycleOwner {
        // Unsafe only means that no main thread is checked.
        private val registry = LifecycleRegistry.createUnsafe(this).also { it.addObserver(observer) }
        override val lifecycle get() = registry
    }

    /** Runs what waits newest first: a scope may sit on a dispatcher that keeps no order. */
    private class NewestFirst : CoroutineDispatcher() {
        private val waiting = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            waiting.addLast(block)
        }

        fun run() {
            while (waiting.isNotEmpty()) waiting.removeLast().run()
        }
    }

    private fun appTest(block: suspend TestScope.(App) -> Unit) = runTest {
        val tomu = Tomu.start(
            MemoryStore(),
            transport,
            "http://example.test",
            StandardTestDispatcher(testScheduler),
            now = { currentTime },
        )
        // A client has no parent in the test scope: left running, its ping loop would keep the test going for ever.
        try {
            block(App(tomu, AppLifecycle(tomu, this)))
        } finally {
            tomu.stop()
        }
    }

    private fun TestScope.send(app: App, event: Lifecycle.Event) {
        app.lifecycle.handleLifecycleEvent(event)
        runCurrent()
    }

    @Test
    fun `start opens one socket`() = appTest { app ->
        assertTrue(transport.sockets.isEmpty())

        send(app, Lifecycle.Event.ON_START)

        assertEquals(1, transport.sockets.size)
        assertFalse(transport.last().closed)
    }

    @Test
    fun `stop with nothing unsent closes the socket`() = appTest { app ->
        send(app, Lifecycle.Event.ON_START)
        transport.last().open()
        runCurrent()

        send(app, Lifecycle.Event.ON_STOP)

        assertTrue(transport.last().closed)
    }

    @Test
    fun `stop then start within the grace period keeps the socket`() = appTest { app ->
        send(app, Lifecycle.Event.ON_START)
        transport.last().open()
        runCurrent()
        // Sent but never acked, so the client waits before it disconnects.
        app.tomu.createList("Einkauf")
        runCurrent()

        send(app, Lifecycle.Event.ON_STOP)
        advanceTimeBy(1_000)
        send(app, Lifecycle.Event.ON_START)
        advanceTimeBy(BACKGROUND_GRACE_MS)
        runCurrent()

        assertEquals(1, transport.sockets.size)
        assertFalse(transport.last().closed)
    }

    @Test
    fun `a returning network skips the wait for the next reconnect`() = appTest { app ->
        send(app, Lifecycle.Event.ON_START)
        transport.last().open()
        runCurrent()
        transport.last().drop()
        runCurrent()
        assertEquals(1, transport.sockets.size)

        app.observer.networkCallback.onAvailable(ShadowNetwork.newInstance(1))
        runCurrent()

        // No time has passed: the backoff would still be waiting.
        assertEquals(2, transport.sockets.size)
    }

    @Test
    fun `a stop and a start right after it arrive in that order on any dispatcher`() = appTest { app ->
        val dispatcher = NewestFirst()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val observer = AppLifecycle(app.tomu, scope)
        fun settle() {
            dispatcher.run()
            runCurrent()
        }
        observer.onStart(app)
        settle()
        transport.last().open()
        settle()

        // Nothing runs between the two: the other way round, the stop would win and the app in front be offline.
        observer.onStop(app)
        observer.onStart(app)
        settle()

        assertEquals(1, transport.sockets.size)
        assertFalse(transport.last().closed)
        scope.cancel()
    }

    @Test
    fun `events after the wiring is done run in the scope it was given`() = appTest { app ->
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        lateinit var observer: AppLifecycle
        val wiring = scope.launchAppLifecycle(CompletableDeferred(app.tomu)) { observer = it }
        runCurrent()
        assertTrue(wiring.isCompleted)
        observer.onStart(app)
        runCurrent()
        transport.last().open()
        runCurrent()
        // Sent but never acked, so the stop has something to wait for.
        app.tomu.createList("Einkauf")
        runCurrent()

        observer.onStop(app)
        runCurrent()

        // In a finished scope the wait would be born cancelled, and a failure in it would get lost.
        assertEquals(1, scope.coroutineContext.job.children.count { it.isActive })
        scope.cancel()
    }
}
