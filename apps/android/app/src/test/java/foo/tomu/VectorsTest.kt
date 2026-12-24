package foo.tomu

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** The test vectors shared with the other clients, see protocol/README.md. */
class VectorsTest {
    private fun vectors(): String {
        val stream = javaClass.getResourceAsStream("/aes-gcm.json")
        assertNotNull("aes-gcm.json is not on the test classpath", stream)
        return stream!!.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    @Test
    fun readsTheSharedVectors() {
        val vectors = Json.parseToJsonElement(vectors()).jsonArray.map { it.jsonObject }
        assertEquals(3, vectors.size)
        for (vector in vectors) {
            val envelope = vector.getValue("envelope").jsonObject
            assertEquals(vector.getValue("opId"), envelope.getValue("id"))
            assertEquals(vector.getValue("nonce"), envelope.getValue("n"))
            val plaintext = vector.getValue("plaintext").jsonPrimitive.content
            assertEquals(vector.getValue("op"), Json.parseToJsonElement(plaintext))
        }
    }
}
