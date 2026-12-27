// apps/web/src/lib/app/fresh.svelte.ts.
package foo.tomu.model

/**
 * Marks entries that arrive while a list is open. The first [see] after opening only records what is there. Later
 * calls mark unknown ids as fresh for `ttlMs`, unless they were reported through [own] (entries added on this
 * device). Nothing is notified when a mark ends: whoever shows it asks again.
 */
class FreshItems(private val ttlMs: Long = 10_000, private val now: () -> Long) {
    private val known = HashSet<String>()
    private val until = HashMap<String, Long>()
    private var seen = false

    fun see(ids: List<String>) {
        val first = !seen
        seen = true
        for (id in ids) {
            if (known.add(id) && !first) until[id] = now() + ttlMs
        }
    }

    /** Entries added on this device are never fresh, even when the view shows them before the caller learns the ids. */
    fun own(ids: List<String>) {
        for (id in ids) {
            known.add(id)
            until.remove(id)
        }
    }

    fun isFresh(id: String): Boolean {
        val end = until[id]
        return end != null && now() < end
    }
}
