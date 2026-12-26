package foo.tomu.core.protocol

import kotlin.random.Random
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderingTest {
    private val vectors = vectorFile("order.json").jsonObject

    @Test
    fun `keyBetween gives the vector keys`() {
        vectors.getValue("keyBetween").vectors("order.json keyBetween").forEachIndexed { i, v ->
            val a = v.getValue("a").jsonPrimitive.contentOrNull
            val b = v.getValue("b").jsonPrimitive.contentOrNull
            val key = v.getValue("key").jsonPrimitive.content
            assertEquals("order.json keyBetween[$i]", key, keyBetween(a, b))
        }
    }

    @Test
    fun `spreadKeys gives the vector keys`() {
        for (v in vectors.getValue("spreadKeys").vectors("order.json spreadKeys")) {
            val n = v.getValue("n").jsonPrimitive.int
            val keys = v.getValue("keys").jsonArray.map { it.jsonPrimitive.content }
            assertEquals("order.json spreadKeys n=$n", keys, spreadKeys(n))
        }
    }

    @Test
    fun `keys always fit between their neighbours`() {
        val random = Random(1)
        val keys = mutableListOf<String>()
        repeat(5_000) {
            val i = random.nextInt(keys.size + 1)
            val a = keys.getOrNull(i - 1)
            val b = keys.getOrNull(i)
            val k = keyBetween(a, b)
            assertTrue((a == null || k > a) && (b == null || k < b))
            assertTrue(isPos(k) || k.length > MAX_POS)
            keys.add(i, k)
        }
    }

    @Test
    fun `keyBetween throws on inverted or equal bounds`() {
        assertThrows(IllegalArgumentException::class.java) { keyBetween("b", "a") }
        assertThrows(IllegalArgumentException::class.java) { keyBetween("a", "a") }
    }

    @Test
    fun `a position has 1 to 64 digits and no trailing 0`() {
        assertEquals(64, MAX_POS)
        for (s in listOf("V", "a01", "1".repeat(64))) assertTrue(s, isPos(s))
        for (s in listOf("", "0", "a0", "a-b", "V\n", "1".repeat(65))) assertFalse(s, isPos(s))
    }
}
