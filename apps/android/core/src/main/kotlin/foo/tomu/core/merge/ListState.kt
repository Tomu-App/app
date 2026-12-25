package foo.tomu.core.merge

import foo.tomu.core.protocol.Add
import foo.tomu.core.protocol.Check
import foo.tomu.core.protocol.Del
import foo.tomu.core.protocol.Drop
import foo.tomu.core.protocol.EditText
import foo.tomu.core.protocol.Init
import foo.tomu.core.protocol.ListOp
import foo.tomu.core.protocol.Move
import foo.tomu.core.protocol.Title
import kotlinx.serialization.Serializable

@Serializable
class ItemState(
    var text: String = "",
    var textStamp: Stamp? = null,
    var checked: Boolean = false,
    var checkedStamp: Stamp? = null,
    /** Stamp of the earliest `add`; null while the item is provisional (an op arrived before its `add`). */
    var created: Stamp? = null,
    /** Fractional-index key set by `move` (or `add`); null for entries without one. */
    var pos: String? = null,
    var posStamp: Stamp? = null,
    var deleted: Boolean = false,
)

@Serializable
class ListState(
    var initialized: Boolean = false,
    var title: String = "",
    var titleStamp: Stamp? = null,
    var dropped: Boolean = false,
    val items: MutableMap<String, ItemState> = mutableMapOf(),
    /** Op ids already applied; makes applying an op twice a no-op. */
    val seen: MutableSet<String> = mutableSetOf(),
)

data class ListView(val title: String, val dropped: Boolean, val items: List<ListItem>) {
    override fun toString() = "ListView"
}

data class ListItem(val id: String, val text: String, val checked: Boolean) {
    override fun toString() = "ListItem"
}

private fun ListState.item(id: String): ItemState = items.getOrPut(id) { ItemState() }

private fun ItemState.write(newText: String, stamp: Stamp) {
    if (stamp.isNewerThan(textStamp)) {
        text = newText
        textStamp = stamp
    }
}

private fun ItemState.place(newPos: String, stamp: Stamp) {
    if (stamp.isNewerThan(posStamp)) {
        pos = newPos
        posStamp = stamp
    }
}

/**
 * Applies one op. Changes the state in place (replaying tens of thousands of ops must stay linear).
 * Every op is applied even after `del`/`drop`; tombstones are sticky flags and the view hides them, which keeps
 * the result independent of arrival order.
 */
fun ListState.apply(opId: String, op: ListOp) {
    if (!seen.add(opId)) return
    val stamp = Stamp(op.ts, op.c, opId)
    when (op) {
        is Init -> initialized = true
        is Title -> if (stamp.isNewerThan(titleStamp)) {
            title = op.text
            titleStamp = stamp
        }
        is Drop -> dropped = true
        is Add -> {
            val item = item(op.item)
            val created = item.created
            if (created == null || stamp < created) item.created = stamp
            item.write(op.text, stamp)
            if (op.pos != null) item.place(op.pos, stamp)
        }
        is EditText -> item(op.item).write(op.text, stamp)
        is Check -> {
            val item = item(op.item)
            if (stamp.isNewerThan(item.checkedStamp)) {
                item.checked = op.value
                item.checkedStamp = stamp
            }
        }
        is Move -> item(op.item).place(op.pos, stamp)
        is Del -> item(op.item).deleted = true
    }
}

/** Entries with `pos` by `pos` (ties by id), then entries without by creation. Only for visible entries. */
private val ORDER = Comparator<Map.Entry<String, ItemState>> { (idA, a), (idB, b) ->
    val posA = a.pos
    val posB = b.pos
    val order = when {
        // Keys sort by code unit, never by locale.
        posA != null && posB != null -> posA.compareTo(posB)
        posA != null -> -1
        posB != null -> 1
        else -> a.created!!.compareTo(b.created!!)
    }
    if (order != 0) order else idA.compareTo(idB)
}

private fun ListState.visibleEntries() = items.entries.filter { !it.value.deleted && it.value.created != null }

/** Ids of the visible entries in global order; `checked` plays no role. */
fun ListState.itemOrder(): List<String> = visibleEntries().sortedWith(ORDER).map { it.key }

/** What the UI shows: no deleted or provisional items; open ones in [itemOrder] order, checked ones below. */
fun ListState.view(): ListView {
    if (dropped) return ListView(title, true, emptyList())
    val visible = visibleEntries()
        .sortedWith(compareBy<Map.Entry<String, ItemState>> { it.value.checked }.then(ORDER))
    return ListView(title, false, visible.map { (id, item) -> ListItem(id, item.text, item.checked) })
}
