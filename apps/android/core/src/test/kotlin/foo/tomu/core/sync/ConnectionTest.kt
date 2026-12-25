// Port of apps/web/test/connection.test.ts. Socket callbacks are queued in the connection's scope, so a test runs the
// scheduler (runCurrent or advance) before it looks at their effect.
package foo.tomu.core.sync

import foo.tomu.core.FakeTransport
import foo.tomu.core.env
import foo.tomu.core.id22
import foo.tomu.core.log
import foo.tomu.core.protocol.ClientMessage
import foo.tomu.core.protocol.ServerMessage
import java.util.logging.Handler
import java.util.logging.LogRecord
import kotlin.concurrent.thread
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val U = "wss://example.test/ws"
private const val PONG = """{"type":"pong"}"""

private class Events {
    var opens = 0
    var closes = 0
    val messages = mutableListOf<ServerMessage>()
}

private fun TestScope.connection(
    transport: Transport,
    random: Double = 0.5,
    on: Events = Events(),
) = Connection(
    U,
    transport,
    backgroundScope,
    { currentTime },
    Backoff(),
    { random },
    onOpen = { on.opens++ },
    onMessage = { on.messages += it },
    onClose = { on.closes++ },
)

@OptIn(ExperimentalCoroutinesApi::class)
class ConnectionTest {
    @Test
    fun `reconnects with exponential backoff and resets after a successful open`() = runTest {
        val f = FakeTransport()
        val c = connection(f)
        c.start()
        f.last().drop()
        advance(999)
        assertEquals(1, f.sockets.size)
        advance(1)
        assertEquals(2, f.sockets.size)
        f.last().drop()
        advance(2_000)
        assertEquals(3, f.sockets.size)
        f.last().open()
        f.last().drop()
        advance(1_000)
        assertEquals(4, f.sockets.size)
    }

    @Test
    fun `backoff is capped at 10 s and jittered by +-20 %`() = runTest {
        // random 0 -> factor 0.8
        var f = FakeTransport()
        connection(f, random = 0.0).start()
        f.last().drop()
        advance(799)
        assertEquals(1, f.sockets.size)
        advance(1)
        assertEquals(2, f.sockets.size)

        // random 1 -> factor 1.2
        f = FakeTransport()
        connection(f, random = 1.0).start()
        f.last().drop()
        advance(1_199)
        assertEquals(1, f.sockets.size)
        advance(1)
        assertEquals(2, f.sockets.size)

        // after 10 failures the delay never exceeds 10 000 * 1.2 = 12 000 ms
        f = FakeTransport()
        connection(f, random = 1.0).start()
        repeat(10) {
            f.last().drop()
            advance(12_000)
        }
        assertEquals(11, f.sockets.size)
        f.last().drop()
        advance(11_999)
        assertEquals(11, f.sockets.size)
        advance(1)
        assertEquals(12, f.sockets.size)
    }

    @Test
    fun `connect throwing counts as a failed attempt`() = runTest {
        val f = FakeTransport()
        var fail = true
        var calls = 0
        val transport = object : Transport by f {
            override fun connect(url: String, listener: SocketListener): Socket {
                calls++
                if (fail) error("offline")
                return f.connect(url, listener)
            }
        }
        val c = connection(transport)
        c.start()
        assertEquals(1, calls)
        advance(999)
        assertEquals(1, calls)
        advance(1)
        assertEquals(2, calls)
        fail = false
        advance(1_999)
        assertEquals(0, f.sockets.size)
        advance(1)
        assertEquals(1, f.sockets.size)
    }

    @Test
    fun `calls onopen and onclose once per open socket`() = runTest {
        val f = FakeTransport()
        val on = Events()
        val c = connection(f, on = on)
        c.start()
        assertFalse(c.isOpen)
        f.last().open()
        runCurrent()
        assertTrue(c.isOpen)
        assertEquals(1, on.opens)
        f.last().drop()
        runCurrent()
        assertFalse(c.isOpen)
        assertEquals(1, on.closes)
    }

    @Test
    fun `pings every 30 s and closes when nothing arrives within 10 s`() = runTest {
        val f = FakeTransport()
        val c = connection(f)
        c.start()
        f.last().open()
        advance(30_000)
        assertEquals(listOf(ClientMessage.Ping), f.last().sent)
        advance(10_000)
        assertTrue(f.last().closed)
    }

    @Test
    fun `pong keeps the socket open`() = runTest {
        val f = FakeTransport()
        val c = connection(f)
        c.start()
        f.last().open()
        advance(30_000)
        assertEquals(listOf(ClientMessage.Ping), f.last().sent)
        f.last().receive(PONG)
        advance(10_000)
        assertFalse(f.last().closed)
        advance(20_000)
        assertEquals(listOf(ClientMessage.Ping, ClientMessage.Ping), f.last().sent)
    }

    @Test
    fun `ping timers are cleared when the socket closes`() = runTest {
        val f = FakeTransport()
        val on = Events()
        val c = connection(f, on = on)
        c.start()
        val first = f.last()
        first.open()
        advance(30_000)
        first.drop()
        advance(10_000)
        assertEquals(listOf(ClientMessage.Ping), first.sent)
        assertEquals(1, on.closes)
    }

    @Test
    fun `invalid server messages are dropped, valid ones are passed on`() = runTest {
        val warnings = mutableListOf<String>()
        val capture = object : Handler() {
            override fun publish(record: LogRecord) {
                warnings += record.message
            }

            override fun flush() = Unit

            override fun close() = Unit
        }
        log.addHandler(capture)
        log.useParentHandlers = false
        try {
            val f = FakeTransport()
            val on = Events()
            val c = connection(f, on = on)
            c.start()
            f.last().open()
            f.last().receive("{")
            f.last().receive("""{"type":"nope"}""")
            runCurrent()
            assertEquals(emptyList<ServerMessage>(), on.messages)
            val id = env("a").id
            f.last().receive("""{"type":"ack","doc":"${id22("doc")}","id":"$id","seq":3}""")
            runCurrent()
            assertEquals(listOf<ServerMessage>(ServerMessage.Ack(id22("doc"), id, 3)), on.messages)
            assertTrue("invalid server message" in warnings)
        } finally {
            log.removeHandler(capture)
            log.useParentHandlers = true
        }
    }

    @Test
    fun `nudge reconnects immediately while waiting for backoff`() = runTest {
        val f = FakeTransport()
        val c = connection(f)
        c.start()
        f.last().drop()
        runCurrent()
        assertEquals(1, f.sockets.size)
        c.nudge()
        assertEquals(2, f.sockets.size)
        // the pending backoff timer must be gone
        advance(60_000)
        assertEquals(2, f.sockets.size)
    }

    @Test
    fun `nudge while connecting replaces the socket at once and resets the backoff`() = runTest {
        val f = FakeTransport()
        val on = Events()
        val c = connection(f, on = on)
        c.start()
        val first = f.last()
        advance(NUDGE_REPLACE_AFTER_MS)
        c.nudge()
        assertEquals(2, f.sockets.size)
        assertTrue(first.closed)
        first.drop() // the socket is detached: no close callback, no retry
        advance(60_000)
        assertEquals(2, f.sockets.size)
        assertEquals(0, on.closes)
        // attempt counter was reset: the next failure waits the base delay again
        f.last().drop()
        advance(1_000)
        assertEquals(3, f.sockets.size)
    }

    @Test
    fun `nudge keeps a socket that started connecting less than NUDGE_REPLACE_AFTER_MS ago`() = runTest {
        val f = FakeTransport()
        val c = connection(f)
        c.start()
        advance(NUDGE_REPLACE_AFTER_MS - 1)
        c.nudge() // two nudges in a row are common: the second must not abort the first handshake
        assertEquals(1, f.sockets.size)
        assertFalse(f.last().closed)
        advance(1)
        c.nudge()
        assertEquals(2, f.sockets.size)
    }

    @Test
    fun `nudge does nothing while a socket is connected`() = runTest {
        val f = FakeTransport()
        val c = connection(f)
        c.start()
        f.last().open()
        runCurrent()
        c.nudge()
        assertEquals(1, f.sockets.size)
    }

    @Test
    fun `nudge pings an open socket at once and drops it without an answer`() = runTest {
        val f = FakeTransport()
        val c = connection(f)
        c.start()
        f.last().open()
        runCurrent()
        c.nudge()
        assertEquals(listOf(ClientMessage.Ping), f.last().sent)
        advance(PONG_TIMEOUT_MS)
        assertTrue(f.last().closed)
    }

    @Test
    fun `a nudge ping and the periodic ping share one pong deadline`() = runTest {
        val f = FakeTransport()
        val c = connection(f)
        c.start()
        f.last().open()
        advance(PING_INTERVAL_MS - 5_000)
        c.nudge()
        advance(5_000)
        assertEquals(listOf(ClientMessage.Ping, ClientMessage.Ping), f.last().sent)
        f.last().receive(PONG)
        advance(PONG_TIMEOUT_MS)
        assertFalse(f.last().closed)
    }

    @Test
    fun `send returns false while not open`() = runTest {
        val f = FakeTransport()
        val c = connection(f)
        assertFalse(c.send(ClientMessage.Ping))
        c.start()
        assertFalse(c.send(ClientMessage.Ping))
        assertEquals(emptyList<ClientMessage>(), f.last().sent)
        f.last().open()
        runCurrent()
        assertTrue(c.send(ClientMessage.Ping))
        assertEquals(listOf(ClientMessage.Ping), f.last().sent)
    }

    @Test
    fun `stop closes and never reconnects`() = runTest {
        val f = FakeTransport()
        val c = connection(f)
        c.start()
        f.last().open()
        runCurrent()
        c.stop()
        assertTrue(f.last().closed)
        assertFalse(c.isOpen)
        advance(60_000)
        assertEquals(1, f.sockets.size)
        c.nudge()
        assertEquals(1, f.sockets.size)
    }

    @Test
    fun `stop while waiting for backoff cancels the reconnect`() = runTest {
        val f = FakeTransport()
        val c = connection(f)
        c.start()
        f.last().drop()
        runCurrent()
        c.stop()
        advance(60_000)
        assertEquals(1, f.sockets.size)
    }

    @Test
    fun `pong timeout on a half-open socket reports close and reconnects without waiting for onclose`() = runTest {
        val f = FakeTransport(silentClose = true)
        val on = Events()
        val c = connection(f, on = on)
        c.start()
        val old = f.last()
        old.open()
        advance(40_000)
        assertTrue(old.closed)
        assertEquals(1, on.closes)
        assertFalse(c.isOpen)
        advance(1_000)
        assertEquals(2, f.sockets.size)
        // late onclose from the old socket must do nothing
        old.drop()
        runCurrent()
        assertEquals(1, on.closes)
        advance(60_000)
        assertEquals(2, f.sockets.size)
    }

    @Test
    fun `callbacks of a replaced socket are ignored`() = runTest {
        val f = FakeTransport()
        val on = Events()
        val c = connection(f, on = on)
        c.start()
        val first = f.last()
        advance(3_000)
        c.nudge()
        f.last().open()
        runCurrent()
        thread {
            first.listener.onOpen()
            first.listener.onMessage(PONG)
            first.listener.onClose()
        }.join()
        runCurrent()
        assertEquals(1, on.opens)
        assertEquals(emptyList<ServerMessage>(), on.messages)
        assertEquals(0, on.closes)
        assertTrue(c.isOpen)
        // Longer than any backoff delay, shorter than the first ping.
        advance(29_000)
        assertEquals(2, f.sockets.size)
    }

    @Test
    fun `a callback queued before stop is not delivered`() = runTest {
        val f = FakeTransport()
        val on = Events()
        val c = connection(f, on = on)
        c.start()
        f.last().open()
        c.stop()
        runCurrent()
        assertEquals(0, on.opens)
        assertFalse(c.isOpen)
    }

    @Test
    fun `start after stop connects again`() = runTest {
        val f = FakeTransport()
        val on = Events()
        val c = connection(f, on = on)
        c.start()
        f.last().open()
        runCurrent()
        c.stop()
        c.start()
        assertEquals(2, f.sockets.size)
        f.last().open()
        runCurrent()
        assertTrue(c.isOpen)
        assertEquals(2, on.opens)
    }
}
