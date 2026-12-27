package foo.tomu.core.protocol

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val CLIENT = "AbCdEfGhIjKlMnOpQrStUv"
private const val ITEM = "0b6f3c2e-8a4d-4c1e-9f7a-2d5b6e8c9a10"
private const val LIST = "f3K9xQ2mLp7RvT1bN8cZaw"
private const val KEY = "Qm8T0vXkJ2pLs9aB3cD4eF5gH6iJ7kL8mN9oP0qR1sT"
private const val OP_ID = "Zx9Yw8Vu7Ts6Rq5Po4Nm3L"
private const val TS = 1793900000000L
private const val HEAD = """"v":1,"c":"$CLIENT","ts":$TS"""

private fun add(text: String) = Add(CLIENT, TS, ITEM, text, null)

private class OpVector(val name: String, val json: String, val kind: String?)

private fun opVectors(): List<OpVector> = vectorFile("ops.json").vectors("ops.json").map { v ->
    val kind = v.getValue("kind")
    OpVector(
        v.getValue("name").jsonPrimitive.content,
        v.getValue("json").jsonPrimitive.content,
        if (kind is JsonNull) null else kind.jsonPrimitive.content,
    )
}

class OpTest {
    @Test
    fun `matches the op vectors`() {
        for (v in opVectors()) {
            val op = parseOp(v.json)
            val kind = when {
                op == null -> null
                op is ListOp && op is LabelOp -> "both"
                op is ListOp -> "list"
                else -> "label"
            }
            assertEquals(v.name, v.kind, kind)
        }
    }

    @Test
    fun `entry length counts UTF-16 units`() {
        assertTrue("450 emoji", add("\uD83D\uDE00".repeat(450)).isValid())
        assertFalse("451 emoji", add("\uD83D\uDE00".repeat(451)).isValid())
        assertFalse("899 letters and half an emoji", add("a".repeat(899) + "\uD83D").isValid())
    }

    @Test
    fun `ops survive a JSON round trip`() {
        for (v in opVectors().filter { it.kind != null }) {
            val op = parseOp(v.json)!!
            assertTrue(v.name, parseOp(op.toJson()) == op)
        }
        assertFalse("add without pos", add("Milch").toJson().contains("\"pos\""))
    }

    @Test
    fun `rejects bad ids, keys and missing fields`() {
        val link = """{$HEAD,"t":"link","list":"$LIST","key":"$KEY"}"""
        val unlink = """{$HEAD,"t":"unlink","list":"$LIST","seen":["$OP_ID"]}"""
        assertTrue("good link", parseOp(link) != null)
        assertTrue("good unlink", parseOp(unlink) != null)
        val rejected = mapOf(
            "link list id" to link.replace(LIST, LIST.dropLast(1)),
            "link key" to link.replace(KEY, KEY.dropLast(1)),
            "unlink list id" to unlink.replace(LIST, "$LIST!"),
            "id in seen" to unlink.replace(OP_ID, "x"),
            "number in seen" to unlink.replace("\"$OP_ID\"", "1"),
            "link without key" to """{$HEAD,"t":"link","list":"$LIST"}""",
            "unlink without seen" to """{$HEAD,"t":"unlink","list":"$LIST"}""",
            "move without pos" to """{$HEAD,"t":"move","item":"$ITEM"}""",
            "op without v" to """{"c":"$CLIENT","ts":$TS,"t":"drop"}""",
            "op without ts" to """{"v":1,"c":"$CLIENT","t":"drop"}""",
            "init with another kind" to """{$HEAD,"t":"init","kind":"LIST"}""",
        )
        for ((case, json) in rejected) assertTrue(case, parseOp(json) == null)
    }

    // The web client reads ops with JSON.parse, which is stricter than the Kotlin JSON library.
    @Test
    fun `rejects what JSON parse rejects`() {
        val drop = """{$HEAD,"t":"drop"}"""
        val check = """{$HEAD,"t":"check","item":"$ITEM","value":true}"""
        val rejected = mapOf(
            "unquoted word" to drop.replace("}", ""","x":abc}"""),
            "number with a leading zero" to drop.replace("\"v\":1", "\"v\":01"),
            "number with a plus" to drop.replace("\"v\":1", "\"v\":+1"),
            "upper case boolean" to check.replace("true", "TRUE"),
            "raw tab in a string" to drop.replace("}", ",\"x\":\"a\tb\"}"),
            "trailing comma" to drop.replace("}", ",}"),
            "byte order mark" to "\uFEFF$drop",
        )
        for ((case, json) in rejected) assertTrue(case, parseOp(json) == null)
        assertTrue("escaped quote before a word", parseOp(drop.replace("}", ""","x":"a\" abc"}""")) != null)
        assertTrue("ts of minus zero", parseOp(drop.replace("$TS", "-0")) != null)
    }

    // Here the two differ the other way: JSON.parse reads this, the library stops at a depth of 400.
    @Test
    fun `refuses nesting deeper than the library reads`() {
        val drop = """{$HEAD,"t":"drop"}"""
        fun nested(depth: Int) = drop.replace("}", ""","x":${"[".repeat(depth)}${"]".repeat(depth)}}""")
        assertTrue("300 deep", parseOp(nested(300)) != null)
        assertTrue("500 deep", parseOp(nested(500)) == null)
        assertTrue("100000 deep", parseOp(nested(100_000)) == null)
    }

    @Test
    fun `ops do not print their content`() {
        val ops = listOf(
            Init(CLIENT, TS, DocKind.LIST),
            Title(CLIENT, TS, "secret"),
            Drop(CLIENT, TS),
            add("secret"),
            EditText(CLIENT, TS, ITEM, "secret"),
            Check(CLIENT, TS, ITEM, true),
            Move(CLIENT, TS, ITEM, "V"),
            Del(CLIENT, TS, ITEM),
            Meta(CLIENT, TS, "secret", "secret"),
            Link(CLIENT, TS, LIST, KEY),
            Unlink(CLIENT, TS, LIST, listOf(OP_ID)),
        )
        for (op in ops) assertTrue(op.javaClass.simpleName, op.toString() == op.javaClass.simpleName)
    }
}
