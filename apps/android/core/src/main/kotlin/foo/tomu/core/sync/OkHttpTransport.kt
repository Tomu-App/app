// The network of the sync engine over OkHttp.
package foo.tomu.core.sync

import foo.tomu.core.protocol.LINK_ORIGIN
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * [client] keeps OkHttp's own ping off, because [Connection] pings. It must not log requests: URLs name documents.
 * The server only accepts WebSockets of an allowed [origin], so every request carries it.
 */
class OkHttpTransport(
    private val client: OkHttpClient = OkHttpClient(),
    private val origin: String = LINK_ORIGIN,
) : Transport {
    override fun connect(url: String, listener: SocketListener): Socket =
        OkHttpSocket(client, request(url).build(), listener)

    override suspend fun post(url: String): Int = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request(url).post(ByteArray(0).toRequestBody()).build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

                override fun onResponse(call: Call, response: Response) {
                    response.close()
                    continuation.resume(response.code)
                }
            },
        )
    }

    private fun request(url: String) = Request.Builder().url(url).header("Origin", origin)
}

private class OkHttpSocket(
    client: OkHttpClient,
    request: Request,
    private val listener: SocketListener,
) : WebSocketListener(), Socket {
    @Volatile
    private var open = false
    private val gone = AtomicBoolean()

    // Last: callbacks may arrive as soon as it exists, and they use the fields above.
    private val webSocket = client.newWebSocket(request, this)

    override fun send(text: String): Boolean = webSocket.send(text)

    override fun close() {
        // Before the handshake is done, a close frame would wait for it: give up the attempt instead.
        if (open) webSocket.close(NORMAL_CLOSURE, null) else webSocket.cancel()
    }

    override fun onOpen(webSocket: WebSocket, response: Response) {
        open = true
        listener.onOpen()
    }

    override fun onMessage(webSocket: WebSocket, text: String) = listener.onMessage(text)

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(NORMAL_CLOSURE, null)
        // At once: the engine must not wait for the rest of the close handshake.
        reportGone()
    }

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = reportGone()

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = reportGone()

    private fun reportGone() {
        if (gone.compareAndSet(false, true)) listener.onClose()
    }

    private companion object {
        const val NORMAL_CLOSURE = 1000
    }
}
