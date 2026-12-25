package foo.tomu.core.sync

import foo.tomu.core.log
import foo.tomu.core.protocol.ClientMessage
import foo.tomu.core.protocol.ServerMessage
import foo.tomu.core.protocol.parseServerMessage
import foo.tomu.core.protocol.toJson
import kotlin.math.pow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

const val PING_INTERVAL_MS = 30_000L
const val PONG_TIMEOUT_MS = 10_000L

/** A connecting socket younger than this survives a nudge (several "try now" signals often arrive together). */
const val NUDGE_REPLACE_AFTER_MS = 3_000L

data class Backoff(val baseMs: Long = 1_000, val maxMs: Long = 10_000)

/**
 * One WebSocket with reconnect (exponential backoff, +-20 % jitter) and ping/pong liveness.
 *
 * There are no locks: `scope` must run one coroutine at a time and queue what is launched into it in FIFO order (so
 * never `Dispatchers.Unconfined`), and every function here is called from inside it. It needs a `SupervisorJob`, so
 * that one failing handler does not cancel the reconnect and ping timers. Only the socket callbacks may come from other
 * threads.
 */
class Connection(
    private val url: String,
    private val transport: Transport,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val backoff: Backoff,
    private val random: () -> Double,
    private val onOpen: () -> Unit,
    private val onMessage: (ServerMessage) -> Unit,
    private val onClose: () -> Unit,
) {
    private var socket: Socket? = null

    // The listener of `socket`. Callbacks of any other listener are stale.
    private var listener: SocketListener? = null
    private var opened = false
    private var stopped = true
    private var attempt = 0
    private var connectStartedAt = 0L
    private var retryJob: Job? = null
    private var pingJob: Job? = null
    private var pongJob: Job? = null

    val isOpen: Boolean get() = opened && socket != null

    fun start() {
        if (!stopped) return
        stopped = false
        // A start after stop() does not inherit the backoff of the old connection.
        attempt = 0
        attemptConnect()
    }

    /** Closes the socket and stops reconnecting. Handlers are not called after this. */
    fun stop() {
        stopped = true
        clearTimers()
        closeSocket()
    }

    /**
     * Reconnects now (the network came back, the app came to the front): skips a pending backoff wait and replaces a
     * socket that has been connecting for [NUDGE_REPLACE_AFTER_MS] (it may hang on a dead server). A fresh socket is
     * left alone. An open one is pinged at once: after a device sleep it may be dead and still count as open. (The web
     * client leaves an open socket alone.)
     */
    fun nudge() {
        if (stopped) return
        if (opened) {
            ping()
            return
        }
        val connecting = socket != null
        if (!connecting && retryJob == null) return
        if (connecting && now() - connectStartedAt < NUDGE_REPLACE_AFTER_MS) return
        attempt = 0
        // Never opened: detached quietly, so neither a close callback nor a retry follows.
        closeSocket()
        attemptConnect()
    }

    fun send(msg: ClientMessage): Boolean = isOpen && socket?.send(msg.toJson()) == true

    private fun attemptConnect() {
        clearTimers()
        val next = Listener()
        socket = try {
            transport.connect(url, next)
        } catch (_: Exception) {
            scheduleRetry()
            return
        }
        listener = next
        opened = false
        connectStartedAt = now()
    }

    private fun handleOpen() {
        opened = true
        attempt = 0
        schedulePing()
        onOpen()
    }

    private fun handleMessage(text: String) {
        // Any traffic proves liveness.
        clearPong()
        val message = parseServerMessage(text)
        if (message != null) onMessage(message) else log.warning("invalid server message")
    }

    /** Local close path: used for server close events and for pong timeouts (a half-open socket may never report). */
    private fun dropSocket() {
        val wasOpen = opened
        closeSocket()
        clearTimers()
        if (wasOpen) onClose()
        if (!stopped) scheduleRetry()
    }

    // Detaches before closing, so that whatever close() reports is already stale.
    private fun closeSocket() {
        val old = socket ?: return
        socket = null
        listener = null
        opened = false
        try {
            old.close()
        } catch (_: Exception) {
            // already closed
        }
    }

    private fun scheduleRetry() {
        val base = minOf(backoff.maxMs.toDouble(), backoff.baseMs * 2.0.pow(attempt))
        val wait = base * (0.8 + 0.4 * random())
        attempt++
        retryJob = scope.launch {
            delay(wait.toLong())
            retryJob = null
            if (!stopped) attemptConnect()
        }
    }

    private fun schedulePing() {
        pingJob = scope.launch {
            while (true) {
                delay(PING_INTERVAL_MS)
                if (!ping()) break
            }
        }
    }

    /** Pings and drops the socket when nothing arrives in time. False when the ping could not be sent. */
    private fun ping(): Boolean {
        if (!send(ClientMessage.Ping)) return false
        // A deadline that is already running stays: an answer could not cancel a second one.
        if (pongJob == null) {
            pongJob = scope.launch {
                delay(PONG_TIMEOUT_MS)
                pongJob = null
                dropSocket()
            }
        }
        return true
    }

    private fun clearPong() {
        pongJob?.cancel()
        pongJob = null
    }

    private fun clearTimers() {
        retryJob?.cancel()
        pingJob?.cancel()
        retryJob = null
        pingJob = null
        clearPong()
    }

    private inner class Listener : SocketListener {
        override fun onOpen() = ifCurrent { handleOpen() }

        override fun onMessage(text: String) = ifCurrent { handleMessage(text) }

        override fun onClose() = ifCurrent { dropSocket() }

        // Whether this socket is still the current one can only be asked inside `scope`.
        private fun ifCurrent(block: () -> Unit) {
            scope.launch { if (listener === this@Listener) block() }
        }
    }
}
