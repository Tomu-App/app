package foo.tomu.core.merge

import foo.tomu.core.protocol.Add
import foo.tomu.core.protocol.Check
import foo.tomu.core.protocol.Del
import foo.tomu.core.protocol.DocKind
import foo.tomu.core.protocol.Drop
import foo.tomu.core.protocol.EditText
import foo.tomu.core.protocol.Init
import foo.tomu.core.protocol.ListOp
import foo.tomu.core.protocol.Move
import foo.tomu.core.protocol.Title
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    // The view shows only a part of the state, and the vectors do not set every field.
    @Test
    fun `every stored field survives a JSON round trip`() {
        val c = "A".repeat(22)
        val item = "11111111-1111-4111-8111-111111111111"
        val state = run(
            listOf(
                "1" to Init(c, 1, DocKind.LIST),
                "2" to Title(c, 2, "title"),
                "3" to Add(c, 3, item, "added", "V"),
                "4" to EditText(c, 4, item, "edited"),
                "5" to Check(c, 5, item, true),
                "6" to Move(c, 6, item, "W"),
                "7" to Del(c, 7, item),
                "8" to Drop(c, 8),
            ),
        )
        val restored = Json.decodeFromString(ListState.serializer(), Json.encodeToString(ListState.serializer(), state))
        assertTrue("initialized", restored.initialized)
        assertTrue("dropped", restored.dropped)
        assertTrue("title", restored.title == "title")
        assertEquals(Stamp(2, c, "2"), restored.titleStamp)
        assertEquals(state.seen, restored.seen)
        val entry = restored.items.getValue(item)
        assertTrue("text", entry.text == "edited")
        assertEquals(Stamp(4, c, "4"), entry.textStamp)
        assertTrue("checked", entry.checked)
        assertEquals(Stamp(5, c, "5"), entry.checkedStamp)
        assertEquals(Stamp(3, c, "3"), entry.created)
        assertEquals("W", entry.pos)
        assertEquals(Stamp(6, c, "6"), entry.posStamp)
        assertTrue("deleted", entry.deleted)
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
