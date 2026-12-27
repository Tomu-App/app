package foo.tomu.model

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BinUndoTest {
    private val restored = mutableListOf<String>()

    @Test
    fun `bin undo shows, restores on undo and clears after the delay`() = runTest {
        val b = BinUndo(this) { restored += it }
        assertNull(b.current.value)
        b.show("L")
        assertEquals("L", b.current.value)
        b.undo()
        assertNull(b.current.value)
        runCurrent()
        assertEquals(listOf("L"), restored)
        b.show("L")
        advanceTimeBy(6_000)
        runCurrent()
        assertNull(b.current.value)
        assertEquals(listOf("L"), restored)
    }

    @Test
    fun `showing another list replaces the shown one and restarts the timer`() = runTest {
        val b = BinUndo(this) { restored += it }
        b.show("L")
        advanceTimeBy(4_000)
        b.show("M")
        advanceTimeBy(5_999)
        runCurrent()
        assertEquals("M", b.current.value)
        b.undo()
        runCurrent()
        assertEquals(listOf("M"), restored)
    }

    @Test
    fun `dismiss hides the entry and undo then restores nothing`() = runTest {
        val b = BinUndo(this) { restored += it }
        b.show("L")
        b.dismiss()
        assertNull(b.current.value)
        b.undo()
        runCurrent()
        assertTrue(restored.isEmpty())
    }

    @Test
    fun `bin undo swallows a failing restore`() = runTest {
        val b = BinUndo(this) { throw IllegalStateException("purged") }
        b.show("L")
        b.undo()
        runCurrent()
        assertNull(b.current.value)
    }
}
