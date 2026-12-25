package foo.tomu.core.sync

import kotlin.math.ceil

const val SEND_RATE = 40
const val SEND_BURST = 400

/**
 * Token bucket like the server's (apps/server/src/limits.ts): starts full, refills `rate` tokens
 * per second up to `burst`. 40/s and 400 sit below the server limit of 50/s, burst 500.
 */
class Pacer(private val rate: Int, private val burst: Int, private val now: () -> Long) {
    private var tokens = burst.toDouble()
    private var last = now()

    private fun refill() {
        val t = now()
        // The wall clock may be corrected backwards: that must not take tokens away.
        val elapsed = (t - last).coerceAtLeast(0)
        tokens = minOf(burst.toDouble(), tokens + elapsed.toDouble() * rate / 1000)
        last = t
    }

    fun take(): Boolean {
        refill()
        if (tokens < 1) return false
        tokens -= 1
        return true
    }

    /** Milliseconds until the next token is available; 0 when one is available now. */
    fun waitMs(): Long {
        refill()
        if (tokens >= 1) return 0
        return ceil((1 - tokens) * 1000 / rate).toLong()
    }
}
