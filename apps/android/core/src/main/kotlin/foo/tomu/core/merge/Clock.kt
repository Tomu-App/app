package foo.tomu.core.merge

import foo.tomu.core.protocol.MAX_SAFE_INTEGER
import kotlinx.serialization.Serializable

/**
 * A logical timestamp: `ts` from the device's clock, `c` the device's client id, `id` the op id.
 * Reducers always set `id`, so two different ops never compare equal.
 */
@Serializable
data class Stamp(val ts: Long, val c: String, val id: String = "") : Comparable<Stamp> {
    /**
     * Orders by `ts`, then client id, then op id. Strings compare by UTF-16 code unit, the same order as in
     * the web client.
     */
    override fun compareTo(other: Stamp): Int = when {
        ts != other.ts -> ts.compareTo(other.ts)
        c != other.c -> c.compareTo(other.c)
        else -> id.compareTo(other.id)
    }
}

/** Whether a field last written at `current` takes this write; `null` means it was never written. */
internal fun Stamp.isNewerThan(current: Stamp?): Boolean = current == null || this > current

/** Accept remote timestamps at most this far ahead of the local clock (24 h). */
const val MAX_SKEW_MS = 24 * 60 * 60 * 1000L

/** Logical clock: `ts = max(now, highest seen ts + 1)`. Persist `last` and pass it back in after a restart. */
class Clock(private val clientId: String, private val now: () -> Long, last: Long = 0) {
    var last: Long = last
        private set

    fun next(): Stamp {
        last = maxOf(now(), last + 1)
        return Stamp(last, clientId)
    }

    /**
     * Call for every op received from another device. Timestamps that are not safe integers or lie more than
     * [MAX_SKEW_MS] in the future are ignored here so they cannot drag this device's clock along; the op itself
     * still merges normally (rejecting it in the reducer would make the result depend on each device's local time).
     */
    fun observe(ts: Long) {
        if (ts > MAX_SAFE_INTEGER || ts > now() + MAX_SKEW_MS) return
        if (ts > last) last = ts
    }
}
