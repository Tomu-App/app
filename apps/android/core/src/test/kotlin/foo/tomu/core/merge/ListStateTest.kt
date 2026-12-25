package foo.tomu.core.merge

import foo.tomu.core.protocol.ListOp
import foo.tomu.core.protocol.Title
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

private fun JsonObject.text(field: String) = getValue(field).jsonPrimitive.content

private fun expectedView(vector: JsonObject): ListView {
    val view = vector.getValue("view").jsonObject
    val items = view.getValue("items").jsonArray.map { it.jsonObject }
        .map { ListItem(it.text("id"), it.text("text"), it.getValue("checked").jsonPrimitive.boolean) }
    return ListView(view.text("title"), view.getValue("dropped").jsonPrimitive.boolean, items)
}

private fun run(log: List<Pair<String, ListOp>>) = ListState().also { state ->
    for ((id, op) in log) state.apply(id, op)
}

class ListStateTest {
    @Test
    fun `list merge vectors give the same result in every order and with repeats`() {
        for (vector in mergeVectors("merge-list.json")) {
            val itemOrder = vector.getValue("itemOrder").jsonArray.map { it.jsonPrimitive.content }
            for (log in arrivals<ListOp>(vector)) {
                val state = run(log)
                assertEquals(vector.name, expectedView(vector), state.view())
                assertEquals(vector.name, itemOrder, state.itemOrder())
            }
        }
    }

    @Test
    fun `state survives a JSON round trip`() {
        for (vector in mergeVectors("merge-list.json")) {
            val state = run(arrivals<ListOp>(vector)[0])
            val restored = Json.decodeFromString(ListState.serializer(), Json.encodeToString(ListState.serializer(), state))
            assertEquals(vector.name, state.view(), restored.view())
            assertEquals(vector.name, state.itemOrder(), restored.itemOrder())
            assertEquals(vector.name, state.seen, restored.seen)
        }
    }

    @Test
    fun `stamps survive a JSON round trip`() {
        val state = run(listOf("new" to Title("A".repeat(22), 5, "new")))
        val restored = Json.decodeFromString(ListState.serializer(), Json.encodeToString(ListState.serializer(), state))
        restored.apply("old", Title("B".repeat(22), 4, "old"))
        assertEquals("new", restored.view().title)
    }

    @Test
    fun `views print no content`() {
        assertEquals("ListView", ListView("secret", false, emptyList()).toString())
        assertEquals("ListItem", ListItem("id", "secret", false).toString())
    }
}
