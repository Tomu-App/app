package foo.tomu.core.merge

import foo.tomu.core.protocol.LabelOp
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun run(log: List<Pair<String, LabelOp>>) = LabelState().also { state ->
    for ((id, op) in log) state.apply(id, op)
}

class LabelStateTest {
    @Test
    fun `label merge vectors give the same result in every order and with repeats`() {
        for (vector in mergeVectors("merge-label.json")) {
            val members = vector.getValue("members").jsonObject.mapValues { it.value.jsonPrimitive.content }
            val live = vector.getValue("live").jsonObject
                .mapValues { (_, ids) -> ids.jsonArray.map { it.jsonPrimitive.content } }
            val ops = arrivals<LabelOp>(vector)
            for (log in ops) {
                val state = run(log)
                assertEquals(vector.name, vector.getValue("initialized").jsonPrimitive.boolean, state.initialized)
                // `name` is the vector's own name, so the label name is `name_`.
                assertEquals(vector.name, vector.getValue("name_").jsonPrimitive.content, state.name)
                assertEquals(vector.name, vector.getValue("owner").jsonPrimitive.content, state.owner)
                // Not assertEquals: the members hold link keys, which a failure would print.
                assertTrue(vector.name, members == state.members())
                for ((list, ids) in live) assertEquals(vector.name, ids, state.liveLinkIds(list))
            }
        }
    }

    @Test
    fun `state survives a JSON round trip`() {
        for (vector in mergeVectors("merge-label.json")) {
            val state = run(arrivals<LabelOp>(vector)[0])
            val restored =
                Json.decodeFromString(LabelState.serializer(), Json.encodeToString(LabelState.serializer(), state))
            assertEquals(vector.name, state.initialized, restored.initialized)
            assertEquals(vector.name, state.name, restored.name)
            assertEquals(vector.name, state.nameStamp, restored.nameStamp)
            assertEquals(vector.name, state.owner, restored.owner)
            assertEquals(vector.name, state.ownerStamp, restored.ownerStamp)
            assertTrue(vector.name, state.members() == restored.members())
            // The stamps alone: the link entries hold keys.
            assertEquals(
                vector.name,
                state.links.mapValues { it.value.stamp },
                restored.links.mapValues { it.value.stamp },
            )
            assertEquals(vector.name, state.removed, restored.removed)
            assertEquals(vector.name, state.seen, restored.seen)
            for (list in vector.getValue("live").jsonObject.keys)
                assertEquals(vector.name, state.liveLinkIds(list), restored.liveLinkIds(list))
        }
    }
}
