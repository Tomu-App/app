package foo.tomu.core.merge

import foo.tomu.core.protocol.Op
import foo.tomu.core.protocol.parseOp
import foo.tomu.core.protocol.vectorFile
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

internal fun mergeVectors(file: String): List<JsonObject> =
    vectorFile(file).jsonArray.map { it.jsonObject }.also { assertTrue("$file is empty", it.isNotEmpty()) }

internal val JsonObject.name: String get() = getValue("name").jsonPrimitive.content

/** Every order must name each op exactly once; then each order runs, and the first once more with repeats. */
internal inline fun <reified T : Op> arrivals(vector: JsonObject): List<List<Pair<String, T>>> {
    val ops = vector.getValue("ops").jsonArray.map { it.jsonObject }.map {
        val op = parseOp(it.getValue("op").toString())
        assertTrue(vector.name, op is T)
        it.getValue("id").jsonPrimitive.content to op as T
    }
    val orders = vector.getValue("orders").jsonArray.map { order -> order.jsonArray.map { it.jsonPrimitive.int } }
    assertTrue(vector.name, orders.size >= 4)
    assertTrue(vector.name, ops.indices.reversed().toList() in orders)
    for (order in orders) assertEquals(vector.name, ops.indices.toList(), order.sorted())
    val logs = orders.map { order -> order.map { ops[it] } }
    return logs + listOf(logs[0].flatMap { listOf(it, it) })
}
