// Port of apps/web/test/integration/harness.ts: the real server and a network that can be switched off.
package foo.tomu.core

import foo.tomu.core.protocol.LINK_ORIGIN
import foo.tomu.core.store.Change
import foo.tomu.core.store.LocalStore
import foo.tomu.core.sync.OkHttpTransport
import foo.tomu.core.sync.Socket
import foo.tomu.core.sync.SocketListener
import foo.tomu.core.sync.Transport
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.Collectors
import kotlin.concurrent.thread
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** The real server (Bun child process, in-memory DB, random port). [close] kills it and what it started. */
class TestServer private constructor(private val process: Process, port: Int) : AutoCloseable {
    val url = "http://localhost:$port"

    override fun close() = kill(process)

    companion object {
        private val LISTENING = Regex("""tomu server listening on port (\d+)""")

        // Gradle starts the tests in the module folder, apps/android/core.
        private val SERVER_DIR = File("../../server")

        // Every spawned server is killed when the test process exits, even after a failure.
        private val running = ConcurrentHashMap.newKeySet<Process>()

        init {
            Runtime.getRuntime().addShutdownHook(Thread { running.toList().forEach(::kill) })
        }

        /** Returns once the server listens. */
        fun start(): TestServer {
            val builder = ProcessBuilder("bun", "src/main.ts").directory(SERVER_DIR).redirectErrorStream(true)
            builder.environment().putAll(
                mapOf("PORT" to "0", "DB_PATH" to ":memory:", "ALLOWED_ORIGINS" to LINK_ORIGIN),
            )
            val process = builder.start()
            running += process
            val port = CompletableFuture<Int>()
            val output = StringBuffer()
            // Reads to the end, so that the server never blocks on a full pipe.
            thread(isDaemon = true) {
                try {
                    process.inputStream.bufferedReader().forEachLine { line ->
                        if (port.isDone) return@forEachLine
                        output.appendLine(line)
                        LISTENING.find(line)?.let { port.complete(it.groupValues[1].toInt()) }
                    }
                } catch (_: IOException) {
                    // Killing the server may break the pipe.
                }
                port.completeExceptionally(IOException("server exited"))
            }
            return try {
                TestServer(process, port.get(10, TimeUnit.SECONDS))
            } catch (e: Exception) {
                kill(process)
                throw IllegalStateException("server did not start: $output", e)
            }
        }

        private fun kill(process: Process) {
            // Listed first: once the parent is gone, its children can no longer be found.
            val all = process.descendants().collect(Collectors.toList()) + process.toHandle()
            all.forEach { it.destroyForcibly() }
            all.forEach { it.onExit().get(10, TimeUnit.SECONDS) }
            running -= process
        }
    }
}

/** A switchable network: while offline, `connect` and `post` throw and all open sockets are closed. */
class SwitchableTransport(private val net: Transport = OkHttpTransport()) : Transport {
    /** How many sockets have reported that they are gone. */
    val closes = AtomicInteger()

    /** What the app does when the system says that the network is back. */
    var onOnline: () -> Unit = {}

    @Volatile
    private var up = true
    private val sockets: MutableSet<Socket> = ConcurrentHashMap.newKeySet()

    override fun connect(url: String, listener: SocketListener): Socket {
        if (!up) throw IOException("offline")
        var socket: Socket? = null
        var gone = false
        val lock = Any()
        val tracking = object : SocketListener by listener {
            override fun onClose() {
                synchronized(lock) {
                    gone = true
                    socket?.let { sockets -= it }
                }
                closes.incrementAndGet()
                listener.onClose()
            }
        }
        val opened = net.connect(url, tracking)
        synchronized(lock) {
            socket = opened
            if (!gone) sockets += opened
        }
        return opened
    }

    override suspend fun post(url: String): Int {
        if (!up) throw IOException("offline")
        return net.post(url)
    }

    fun offline() {
        up = false
        sockets.toList().forEach { it.close() }
    }

    fun online() {
        up = true
        onOnline()
    }
}

/**
 * A store that suspends while it writes, as Room does and as IndexedDB does in the web tests. [MemoryStore] never
 * suspends, so without this the engine sends the link of a new list before the `POST` that creates the list has even
 * started. The other devices then subscribe too early and try again only after 60 s.
 */
class SuspendingStore(private val store: LocalStore) : LocalStore by store {
    override suspend fun commit(change: Change) {
        delay(10)
        store.commit(change)
    }
}

suspend fun waitFor(timeoutMs: Long = 1_000, cond: () -> Boolean) {
    withTimeoutOrNull(timeoutMs) {
        while (!cond()) delay(10)
    } ?: throw AssertionError("waitFor timed out after $timeoutMs ms")
}
