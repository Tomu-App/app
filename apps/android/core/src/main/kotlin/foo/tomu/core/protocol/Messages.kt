// The messages of the sync socket, see the shared message schemas.
package foo.tomu.core.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** How many documents one subscribe or unsubscribe may name. */
const val MAX_SUBSCRIBE = 500

sealed interface ClientMessage {
    /** `docs` pairs a document id with the last `seq` this device has of it. */
    data class Subscribe(val docs: List<Pair<String, Long>>) : ClientMessage
    data class Unsubscribe(val docs: List<String>) : ClientMessage
    data class SendOp(val doc: String, val op: Envelope) : ClientMessage
    data object Ping : ClientMessage
}

fun ClientMessage.toJson(): String = buildJsonObject {
    when (val message = this@toJson) {
        is ClientMessage.Subscribe -> {
            put("type", "subscribe")
            putJsonArray("docs") {
                for ((doc, since) in message.docs) {
                    addJsonObject {
                        put("doc", doc)
                        put("since", since)
                    }
                }
            }
        }
        is ClientMessage.Unsubscribe -> {
            put("type", "unsubscribe")
            putJsonArray("docs") { message.docs.forEach { add(it) } }
        }
        is ClientMessage.SendOp -> {
            put("type", "op")
            put("doc", message.doc)
            put("op", Json.encodeToJsonElement(Envelope.serializer(), message.op))
        }
        ClientMessage.Ping -> put("type", "ping")
    }
}.toString()

enum class ErrorCode { TOO_LARGE, RATE_LIMITED, NOT_FOUND, INVALID }

sealed interface ServerMessage {
    data class Ops(val doc: String, val ops: List<Sequenced>, val head: Long) : ServerMessage
    data class LiveOp(val doc: String, val seq: Long, val op: Envelope) : ServerMessage
    data class Ack(val doc: String, val id: String, val seq: Long) : ServerMessage
    data object Pong : ServerMessage
    data class Error(val doc: String?, val code: ErrorCode) : ServerMessage

    /** How many devices have a document open; no client uses it yet. */
    data object Presence : ServerMessage
}

/** Reads one message of the server; null for anything the shared schema refuses. */
fun parseServerMessage(text: String): ServerMessage? {
    val o = parseObject(text) ?: return null
    return when (o.string("type")) {
        "ops" -> {
            val doc = o.docId() ?: return null
            val array = o["ops"] as? JsonArray ?: return null
            val ops = array.map { readSequenced(it) ?: return null }
            ServerMessage.Ops(doc, ops, o.integer("head") ?: return null)
        }
        "op" -> {
            val doc = o.docId() ?: return null
            val seq = o.integer("seq") ?: return null
            ServerMessage.LiveOp(doc, seq, readEnvelope(o["op"]) ?: return null)
        }
        "ack" -> {
            val doc = o.docId() ?: return null
            val id = o.string("id")?.takeIf(::isId22) ?: return null
            ServerMessage.Ack(doc, id, o.integer("seq") ?: return null)
        }
        "pong" -> ServerMessage.Pong
        "error" -> {
            // Optional, but if present it must be a document id.
            val doc = if ("doc" in o) o.docId() ?: return null else null
            val code = when (o.string("code")) {
                "too_large" -> ErrorCode.TOO_LARGE
                "rate_limited" -> ErrorCode.RATE_LIMITED
                "not_found" -> ErrorCode.NOT_FOUND
                "invalid" -> ErrorCode.INVALID
                else -> return null
            }
            // The text is required but not kept: clients act on the code.
            if (o.string("message") == null) return null
            ServerMessage.Error(doc, code)
        }
        "presence" -> {
            if (o.docId() == null || o.integer("count") == null) return null
            ServerMessage.Presence
        }
        else -> null
    }
}

private fun JsonObject.docId(): String? = string("doc")?.takeIf(::isId22)

private fun readEnvelope(element: JsonElement?): Envelope? {
    val o = element as? JsonObject ?: return null
    val envelope = Envelope(o.string("id") ?: return null, o.string("n") ?: return null, o.string("c") ?: return null)
    return envelope.takeIf { it.hasValidShape() }
}

private fun readSequenced(element: JsonElement): Sequenced? {
    val env = readEnvelope(element) ?: return null
    val seq = (element as JsonObject).integer("seq") ?: return null
    return Sequenced(seq, env)
}
