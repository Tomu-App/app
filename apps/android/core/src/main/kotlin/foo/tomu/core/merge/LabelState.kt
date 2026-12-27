package foo.tomu.core.merge

import foo.tomu.core.protocol.Init
import foo.tomu.core.protocol.LabelOp
import foo.tomu.core.protocol.Link
import foo.tomu.core.protocol.Meta
import foo.tomu.core.protocol.Unlink
import kotlinx.serialization.Serializable

/** One `link` op as it stays in the state. */
@Serializable
class LinkEntry(val list: String, val key: String, val stamp: Stamp)

@Serializable
class LabelState(
    var initialized: Boolean = false,
    var name: String = "",
    var nameStamp: Stamp? = null,
    var owner: String = "",
    var ownerStamp: Stamp? = null,
    /** Every `link` op, keyed by its op id (one OR-set entry each). */
    val links: MutableMap<String, LinkEntry> = mutableMapOf(),
    /** Link op ids removed by some `unlink`; may name links that have not arrived yet. */
    val removed: MutableSet<String> = mutableSetOf(),
    val seen: MutableSet<String> = mutableSetOf(),
)

/**
 * Applies one op of a shared label. Changes the state in place.
 * Membership is an add-wins set: `unlink` removes only the link ops it names, so a concurrent re-add survives.
 */
fun LabelState.apply(opId: String, op: LabelOp) {
    if (!seen.add(opId)) return
    val stamp = Stamp(op.ts, op.c, opId)
    when (op) {
        is Init -> initialized = true
        is Meta -> {
            if (stamp.isNewerThan(nameStamp)) {
                name = op.name
                nameStamp = stamp
            }
            if (stamp.isNewerThan(ownerStamp)) {
                owner = op.owner
                ownerStamp = stamp
            }
        }
        is Link -> links[opId] = LinkEntry(op.list, op.key, stamp)
        is Unlink -> removed.addAll(op.seen)
    }
}

/** Lists currently in the label: listId to listKey. A list linked several times uses the newest link's key. */
fun LabelState.members(): Map<String, String> {
    val best = mutableMapOf<String, LinkEntry>()
    for ((linkId, link) in links) {
        if (linkId in removed) continue
        if (link.stamp.isNewerThan(best[link.list]?.stamp)) best[link.list] = link
    }
    return best.mapValues { it.value.key }
}

/** Link op ids a new `unlink` of `listId` must name in `seen`. */
fun LabelState.liveLinkIds(listId: String): List<String> =
    links.filter { (linkId, link) -> link.list == listId && linkId !in removed }.keys.sorted()
