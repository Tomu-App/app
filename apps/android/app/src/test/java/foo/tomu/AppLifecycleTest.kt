package foo.tomu

import android.net.Network
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import foo.tomu.core.BACKGROUND_GRACE_MS
import foo.tomu.core.FakeTransport
import foo.tomu.core.MemoryStore
import foo.tomu.core.Tomu
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
}
