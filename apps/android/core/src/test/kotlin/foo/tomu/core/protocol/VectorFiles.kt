package foo.tomu.core.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue

private object VectorFiles

/** Reads one of the test vector files shared with the other clients, see protocol/README.md. */
fun vectorFile(name: String): JsonElement {
    val stream = VectorFiles::class.java.getResourceAsStream("/$name")
    assertNotNull("$name is not on the test classpath", stream)
    return Json.parseToJsonElement(stream!!.bufferedReader(Charsets.UTF_8).use { it.readText() })
}

/** The vectors of one array. An emptied array would let its test pass without checking anything. */
fun JsonElement.vectors(what: String): List<JsonObject> =
    jsonArray.map { it.jsonObject }.also { assertTrue("$what is empty", it.isNotEmpty()) }
