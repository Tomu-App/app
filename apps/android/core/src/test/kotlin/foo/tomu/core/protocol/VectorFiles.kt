package foo.tomu.core.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertNotNull

private object VectorFiles

/** Reads one of the test vector files shared with the other clients, see protocol/README.md. */
fun vectorFile(name: String): JsonElement {
    val stream = VectorFiles::class.java.getResourceAsStream("/$name")
    assertNotNull("$name is not on the test classpath", stream)
    return Json.parseToJsonElement(stream!!.bufferedReader(Charsets.UTF_8).use { it.readText() })
}
