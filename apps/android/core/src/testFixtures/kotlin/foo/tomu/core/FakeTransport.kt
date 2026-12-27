// Ports of FakeWs, fakeSocket and fakeFetch in apps/web/test/helpers.ts.
package foo.tomu.core

import foo.tomu.core.protocol.ClientMessage
import foo.tomu.core.protocol.Envelope
import foo.tomu.core.sync.Socket
import foo.tomu.core.sync.SocketListener
import foo.tomu.core.sync.Transport
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** Stand-in for one WebSocket. `listener` is public so that tests can call it late or from another thread. */
class FakeSocket(val listener: SocketListener, private val silentClose: Boolean) : Socket {
    var closed = false
        private set
    val sent = mutableListOf<ClientMessage>()

    override fun send(text: String): Boolean {
        if (closed) return false
        sent += readClientMessage(text)
        return true
    }

    /** Client-initiated close. A half-open socket (`silentClose`) never reports it. */
    override fun close() {
        if (silentClose) closed = true else shut()
    }

    /** Test: connection established. */
    fun open() = listener.onOpen()

    /** Test: server sends a message. */
    fun receive(text: String) = listener.onMessage(text)

    /** Test: server closes the connection. */
    fun drop() = shut()

    private fun shut() {
        closed = true
        listener.onClose()
    }
}

class FakeTransport(private val silentClose: Boolean = false) : Transport {
    val sockets = mutableListOf<FakeSocket>()

    /** One entry per call: the URL. */
    val posts = mutableListOf<String>()

    /** The answer to all following posts: an HTTP status, or null for no response at all. */
    var postStatus: Int? = 201

    /** While set, the next post hangs until it gets its answer from here (an HTTP status, or null as above). */
    var heldPost: CompletableDeferred<Int?>? = null

    /** While a doc id is in here, the post that creates it hangs until it gets its answer, as with [heldPost]. */
    val heldDocs = mutableMapOf<String, CompletableDeferred<Int?>>()

    override fun connect(url: String, listener: SocketListener): Socket =
        FakeSocket(listener, silentClose).also { sockets += it }

    override suspend fun post(url: String): Int {
        posts += url
        val held = heldDocs.remove(url.substringAfterLast('/')) ?: heldPost.also { heldPost = null }
        val status = if (held != null) held.await() else postStatus
        return status ?: throw IOException("network error")
    }

    fun last(): FakeSocket = checkNotNull(sockets.lastOrNull()) { "no socket yet" }
}

private fun JsonElement.field(name: String): JsonElement = jsonObject.getValue(name)

private fun JsonElement.text(): String = jsonPrimitive.content

private fun readClientMessage(text: String): ClientMessage {
    val message = Json.parseToJsonElement(text)
    return when (message.field("type").text()) {
        "subscribe" -> ClientMessage.Subscribe(
            message.field("docs").jsonArray.map { it.field("doc").text() to it.field("since").jsonPrimitive.long },
        )
        "unsubscribe" -> ClientMessage.Unsubscribe(message.field("docs").jsonArray.map { it.text() })
        "op" -> ClientMessage.SendOp(
            message.field("doc").text(),
            Json.decodeFromJsonElement(Envelope.serializer(), message.field("op")),
        )
        "ping" -> ClientMessage.Ping
        else -> error("unknown client message")
    }
}
