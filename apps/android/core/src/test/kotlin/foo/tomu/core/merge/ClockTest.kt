package foo.tomu.core.merge

import foo.tomu.core.protocol.MAX_SAFE_INTEGER
import foo.tomu.core.protocol.Title
import kotlin.math.sign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private val A = "A".repeat(22)
private val C = "C".repeat(22)

private fun compareStamp(a: Stamp, b: Stamp) = a.compareTo(b).sign

class ClockTest {
    @Test
    fun `never goes backwards even if the wall clock does`() {
        var t = 1_000L
        val clock = Clock(A, { t })
        val a = clock.next().ts
        t = 500
        assertTrue(clock.next().ts > a)
    }

    @Test
    fun `jumps past observed remote timestamps`() {
        val clock = Clock(A, { 1_000 })
        clock.observe(9_000_000)
        assertEquals(Stamp(9_000_001, A), clock.next())
        assertEquals(9_000_001L, clock.last)
    }

    @Test
    fun `observing an older timestamp changes nothing`() {
        val clock = Clock(A, { 5_000 })
        clock.observe(10)
        assertEquals(5_000L, clock.next().ts)
    }

    @Test
    fun `ties break on the larger client id`() {
        assertEquals(1, compareStamp(Stamp(5, "b"), Stamp(5, "a")))
        assertEquals(-1, compareStamp(Stamp(5, "a"), Stamp(5, "b")))
        assertEquals(0, compareStamp(Stamp(5, "a"), Stamp(5, "a")))
        assertEquals(-1, compareStamp(Stamp(4, "z"), Stamp(5, "a")))
    }

    @Test
    fun `client ids compare by code point, not locale`() {
        // "Z" (0x5A) < "a" (0x61) by code point; a locale collator would order them the other way.
        assertEquals(1, compareStamp(Stamp(1, "a"), Stamp(1, "Z")))
        assertEquals(1, compareStamp(Stamp(1, "_"), Stamp(1, "-")))
    }

    @Test
    fun `ignores remote timestamps that are not safe integers or far in the future`() {
        val clock = Clock(A, { 1_000_000 })
        clock.observe(MAX_SAFE_INTEGER)
        // A Long has no Infinity or 1e300; its maximum stands for both.
        clock.observe(Long.MAX_VALUE)
        clock.observe(1_000_000 + MAX_SKEW_MS + 1)
        assertEquals(1_000_000L, clock.next().ts)
        clock.observe(1_000_000 + MAX_SKEW_MS)
        assertEquals(1_000_000 + MAX_SKEW_MS + 1, clock.next().ts)
    }

    @Test
    fun `restores its high-water mark after a restart`() {
        val clock = Clock(A, { 100 }, 5_000)
        assertEquals(5_001L, clock.next().ts)
    }

    @Test
    fun `op id breaks ties between otherwise equal stamps`() {
        assertEquals(1, compareStamp(Stamp(5, "a", "b"), Stamp(5, "a", "a")))
        assertEquals(0, compareStamp(Stamp(5, "a", "a"), Stamp(5, "a", "a")))
    }

    @Test
    fun `a far future op merges but does not move the clock`() {
        val clock = Clock(C, now = { 1_000 })
        val far = 1_000 + 24 * 3_600_000L + 1
        clock.observe(far)
        assertEquals(1_000L, clock.next().ts)
        clock.observe(far - 1)
        assertEquals(far, clock.next().ts)

        val state = ListState()
        state.apply("far", Title(A, far, "far"))
        state.apply("near", Title(C, 1_000, "near"))
        assertEquals("far", state.view().title)
    }
}
