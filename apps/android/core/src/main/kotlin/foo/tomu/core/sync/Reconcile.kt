// Port of apps/web/src/lib/tomu/reconcile.ts.
package foo.tomu.core.sync

import foo.tomu.core.merge.members
import foo.tomu.core.protocol.ShareLink
import foo.tomu.core.store.Origin

data class Reconciled(val add: List<ShareLink>, val remove: List<String>)

/**
 * Compares the lists named by all known labels with the known records.
 * `add`: members without a record and without a tombstone. `remove`: lists that only came in through a label
 * and are now in no label. Labels of unknown kind contribute nothing. When this may run is up to the engine.
 */
fun reconcile(docs: Collection<DocRecord>, isTombstoned: (String) -> Boolean): Reconciled {
    val members = mutableMapOf<String, String>()
    for (rec in docs) {
        val state = rec.labelState ?: continue
        for ((list, key) in state.members()) if (list !in members) members[list] = key
    }
    val known = docs.mapTo(mutableSetOf()) { it.id }
    val add = members.filterKeys { it !in known && !isTombstoned(it) }.map { (id, key) -> ShareLink(id, key) }
    val remove = docs.filter { it.origin == Origin.LABEL && it.id !in members }.map { it.id }
    return Reconciled(add, remove)
}
