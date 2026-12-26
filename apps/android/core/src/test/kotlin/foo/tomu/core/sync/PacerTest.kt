// Port of apps/web/test/pacer.test.ts.
package foo.tomu.core.sync

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PacerTest {
    @Test
    fun `pacer allows a burst of 400, then 40 per second`() = runTest {
        val p = Pacer(SEND_RATE, SEND_BURST) { currentTime }
        assertEquals(400, List(401) { p.take() }.count { it })
        assertEquals(25L, p.waitMs())
        advanceTimeBy(1000)
        assertEquals(40, List(41) { p.take() }.count { it })
    }

    @Test
    fun `waitMs is 0 while tokens are available and shrinks as time passes`() = runTest {
        val p = Pacer(SEND_RATE, SEND_BURST) { currentTime }
        assertEquals(0L, p.waitMs())
        repeat(400) { p.take() }
        advanceTimeBy(10)
        assertEquals(15L, p.waitMs())
        advanceTimeBy(15)
        assertEquals(0L, p.waitMs())
        assertTrue(p.take())
    }

    @Test
    fun `a clock that steps back costs no tokens and the bucket recovers at once`() {
        var time = 3_600_000L
        val p = Pacer(SEND_RATE, SEND_BURST) { time }
        assertTrue(p.take())
        time = 0
        assertEquals(399, List(400) { p.take() }.count { it })
        assertEquals(25L, p.waitMs())
        time += 25
        assertTrue(p.take())
    }
}
