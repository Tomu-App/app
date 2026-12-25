package foo.tomu.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreshItemsTest {
    @Test
    fun `first sight marks nothing, later foreign items are fresh until ttl`() {
        var time = 1_000L
        val f = FreshItems(10_000) { time }
        f.see(listOf("a"))
        assertFalse(f.isFresh("a"))
        f.see(listOf("a", "b"))
        assertFalse(f.isFresh("a"))
        assertTrue(f.isFresh("b"))
        f.own(listOf("c"))
        f.see(listOf("a", "b", "c"))
        assertFalse(f.isFresh("c"))
        time += 9_999
        assertTrue(f.isFresh("b"))
        time += 1
        assertFalse(f.isFresh("b"))
    }

    @Test
    fun `own ids reported after they were seen lose the mark`() {
        val f = FreshItems { 0 }
        f.see(emptyList())
        f.see(listOf("x"))
        assertTrue(f.isFresh("x"))
        f.own(listOf("x"))
        assertFalse(f.isFresh("x"))
    }
}
