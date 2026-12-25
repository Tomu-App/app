package foo.tomu.model

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PendingDeletesTest {
    private val commits = mutableListOf<List<String>>()
    private val commit: suspend (List<String>) -> Unit = { commits += it }

    @Test
    fun `tear off hides ticked items at once and deletes them after 6 s`() = runTest {
        val p = PendingDeletes(this)
        p.schedule("a", listOf("1", "2"), commit)
        assertEquals("a" to 2, p.waiting.value?.let { it.listId to it.count })
        assertEquals(mapOf("a" to setOf("1", "2")), p.hidden.value)
        advanceTimeBy(5_999)
        runCurrent()
        assertTrue(commits.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(listOf("1", "2")), commits)
        assertNull(p.waiting.value)
        assertTrue(p.hidden.value.isEmpty())
    }

    @Test
    fun `undo brings the items back and deletes nothing`() = runTest {
        val p = PendingDeletes(this)
        p.schedule("a", listOf("1"), commit)
        p.undo()
        assertNull(p.waiting.value)
        assertTrue(p.hidden.value.isEmpty())
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue(commits.isEmpty())
    }

    @Test
    fun `a second tear commits the first immediately`() = runTest {
        val p = PendingDeletes(this)
        p.schedule("a", listOf("1", "2"), commit)
        advanceTimeBy(3_000)
        p.schedule("a", listOf("3"), commit)
        assertEquals("a" to 1, p.waiting.value?.let { it.listId to it.count })
        runCurrent()
        assertEquals(listOf(listOf("1", "2")), commits)
        // The second one has its own full window.
        advanceTimeBy(5_999)
        runCurrent()
        assertEquals(1, commits.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(listOf("1", "2"), listOf("3")), commits)
    }

    @Test
    fun `scheduling nothing leaves the waiting operation alone`() = runTest {
        val p = PendingDeletes(this)
        p.schedule("a", listOf("1"), commit)
        p.schedule("a", emptyList(), commit)
        runCurrent()
        assertEquals("a" to 1, p.waiting.value?.let { it.listId to it.count })
        assertTrue(commits.isEmpty())
        p.undo()
    }

    @Test
    fun `ids stay hidden until the commit settles`() = runTest {
        val p = PendingDeletes(this, delayMs = 100)
        val finish = CompletableDeferred<Unit>()
        p.schedule("a", listOf("1", "2")) { finish.await() }
        val done = launch { p.flush() }
        runCurrent()
        assertNull(p.waiting.value) // the bar goes at once
        assertEquals(mapOf("a" to setOf("1", "2")), p.hidden.value) // the rows must not flash back
        assertTrue(done.isActive)
        finish.complete(Unit)
        done.join()
        assertTrue(p.hidden.value.isEmpty())
    }

    @Test
    fun `ids of a running commit and of the waiting operation are hidden together`() = runTest {
        val p = PendingDeletes(this)
        val finish = CompletableDeferred<Unit>()
        p.schedule("a", listOf("1")) { finish.await() }
        p.schedule("a", listOf("2"), commit)
        runCurrent()
        assertEquals(mapOf("a" to setOf("1", "2")), p.hidden.value)
        finish.complete(Unit)
        runCurrent()
        assertEquals(mapOf("a" to setOf("2")), p.hidden.value)
        p.undo()
    }

    @Test
    fun `a commit still runs when the caller of flush is cancelled`() = runTest {
        val p = PendingDeletes(this)
        val finish = CompletableDeferred<Unit>()
        p.schedule("a", listOf("1")) {
            finish.await()
            commits += it
        }
        val caller = launch { p.flush() }
        runCurrent()
        caller.cancelAndJoin()
        finish.complete(Unit)
        runCurrent()
        assertEquals(listOf(listOf("1")), commits)
        assertTrue(p.hidden.value.isEmpty())
    }

    @Test
    fun `a failing commit shows the ids again`() = runTest {
        val p = PendingDeletes(this, delayMs = 100)
        p.schedule("a", listOf("1")) { throw IllegalStateException("boom") }
        p.flush()
        assertTrue(p.hidden.value.isEmpty())
    }

    @Test
    fun `drop never calls commit, a failing commit is swallowed`() = runTest {
        val p = PendingDeletes(this, delayMs = 100)
        p.schedule("a", listOf("1"), commit)
        p.drop("b")
        assertEquals(setOf("1"), p.hidden.value["a"])
        p.drop("a")
        advanceTimeBy(500)
        runCurrent()
        assertTrue(commits.isEmpty())
        assertNull(p.waiting.value)
        assertTrue(p.hidden.value.isEmpty())
        p.schedule("a", listOf("1")) { throw IllegalStateException("boom") }
        advanceTimeBy(500)
        runCurrent()
        assertNull(p.waiting.value)
        assertTrue(p.hidden.value.isEmpty())
    }
}
