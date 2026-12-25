package foo.tomu.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IdsTest {
    @Test
    fun `new ids are valid and differ`() {
        assertTrue(isId22(newDocId()))
        assertTrue(isDocKey(newDocKey()))
        assertTrue(isId22(newOpId()))
        assertTrue(isId22(newClientId()))
        assertNotEquals(newOpId(), newOpId())
    }

    @Test
    fun `checks length and alphabet of the whole string`() {
        assertTrue(isId22("-_".repeat(11)))
        assertTrue(isDocKey("A".repeat(43)))
        for (n in listOf(0, 21, 23)) assertFalse("id of $n", isId22("A".repeat(n)))
        for (n in listOf(0, 42, 44)) assertFalse("key of $n", isDocKey("A".repeat(n)))
        for ((i, c) in listOf("+", "/", "=", " ", "\n", "ä").withIndex()) {
            assertFalse("id $i", isId22("A".repeat(21) + c))
            assertFalse("key $i", isDocKey("A".repeat(42) + c))
        }
        assertEquals(22, newDocId().length)
        assertEquals(43, newDocKey().length)
        assertFalse(isId22("A".repeat(22) + "\n"))
    }
}
