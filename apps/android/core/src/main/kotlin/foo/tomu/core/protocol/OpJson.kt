// Reading and writing JSON as the web client does. Fields are checked by hand: the generated serializers
// and the library's parser accept more than JSON.parse and the shared schemas do.
package foo.tomu.core.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

private val NUMBER = Regex("""-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?""")
private const val DELIMITERS = "{}[],: \t\r\n"

// The library reads any unquoted word as a value and keeps raw control characters in strings.
private fun hasStrictTokens(text: String): Boolean {
    var i = 0
    while (i < text.length) {
        if (text[i] == '"') {
            i++
            while (i < text.length && text[i] != '"') {
                if (text[i] < ' ') return false
                if (text[i] == '\\') i++
                i++
            }
            i++
        } else if (text[i] in DELIMITERS) {
            i++
        } else {
            val start = i
            while (i < text.length && text[i] != '"' && text[i] !in DELIMITERS) i++
            val word = text.substring(start, i)
            if (word != "true" && word != "false" && word != "null" && !NUMBER.matches(word)) return false
        }
    }
    return true
}

/** The JSON object in `text`; null for anything else, including what JSON.parse refuses. Never throws. */
internal fun parseObject(text: String): JsonObject? {
    if (!hasStrictTokens(text)) return null
    return try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: Exception) {
        null
    } catch (_: StackOverflowError) {
        // The library refuses JSON nested more than 400 deep, which JSON.parse accepts; no real message comes near
        // that. This catch is for a library without that limit.
        null
    }
}

internal fun JsonElement?.asString(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content

internal fun JsonObject.string(name: String): String? = this[name].asString()

/** A whole number between 0 and [MAX_SAFE_INTEGER], in any number form (`1`, `1.0`, `1e3`). */
internal fun JsonObject.integer(name: String): Long? {
    val value = (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull() ?: return null
    if (value < 0 || value > MAX_SAFE_INTEGER.toDouble() || value % 1.0 != 0.0) return null
    return value.toLong()
}

internal fun JsonObject.boolean(name: String): Boolean? =
    (this[name] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()

internal fun JsonObject.strings(name: String): List<String>? {
    val array = this[name] as? JsonArray ?: return null
    return array.map { it.asString() ?: return null }
}

/** Reads one op; null for anything the shared schema refuses. Unknown extra fields are ignored. */
fun parseOp(json: String): Op? = parseObject(json)?.let(::readOp)?.takeIf { it.isValid() }

// Checks presence and JSON types only; the values are checked by isValid().
private fun readOp(o: JsonObject): Op? {
    if (o.integer("v") != 1L) return null
    val c = o.string("c") ?: return null
    val ts = o.integer("ts") ?: return null
    return when (o.string("t")) {
        "init" -> {
            val kind = when (o.string("kind")) {
                "list" -> DocKind.LIST
                "label" -> DocKind.LABEL
                else -> return null
            }
            Init(c, ts, kind)
        }
        "title" -> Title(c, ts, o.string("text") ?: return null)
        "drop" -> Drop(c, ts)
        "add" -> {
            // Optional, but if present it must be a string.
            val pos = if ("pos" in o) o.string("pos") ?: return null else null
            Add(c, ts, o.string("item") ?: return null, o.string("text") ?: return null, pos)
        }
        "text" -> EditText(c, ts, o.string("item") ?: return null, o.string("text") ?: return null)
        "check" -> Check(c, ts, o.string("item") ?: return null, o.boolean("value") ?: return null)
        "move" -> Move(c, ts, o.string("item") ?: return null, o.string("pos") ?: return null)
        "del" -> Del(c, ts, o.string("item") ?: return null)
        "meta" -> Meta(c, ts, o.string("name") ?: return null, o.string("owner") ?: return null)
        "link" -> Link(c, ts, o.string("list") ?: return null, o.string("key") ?: return null)
        "unlink" -> Unlink(c, ts, o.string("list") ?: return null, o.strings("seen") ?: return null)
        else -> null
    }
}

/** The op as JSON, with the fields in the web client's order. */
fun Op.toJson(): String = buildJsonObject {
    put("v", 1)
    put("c", c)
    put("ts", ts)
    when (val op = this@toJson) {
        is Init -> {
            put("t", "init")
            put("kind", if (op.kind == DocKind.LIST) "list" else "label")
        }
        is Title -> {
            put("t", "title")
            put("text", op.text)
        }
        is Drop -> put("t", "drop")
        is Add -> {
            put("t", "add")
            put("item", op.item)
            put("text", op.text)
            if (op.pos != null) put("pos", op.pos)
        }
        is EditText -> {
            put("t", "text")
            put("item", op.item)
            put("text", op.text)
        }
        is Check -> {
            put("t", "check")
            put("item", op.item)
            put("value", op.value)
        }
        is Move -> {
            put("t", "move")
            put("item", op.item)
            put("pos", op.pos)
        }
        is Del -> {
            put("t", "del")
            put("item", op.item)
        }
        is Meta -> {
            put("t", "meta")
            put("name", op.name)
            put("owner", op.owner)
        }
        is Link -> {
            put("t", "link")
            put("list", op.list)
            put("key", op.key)
        }
        is Unlink -> {
            put("t", "unlink")
            put("list", op.list)
            putJsonArray("seen") { op.seen.forEach { add(it) } }
        }
    }
}.toString()
