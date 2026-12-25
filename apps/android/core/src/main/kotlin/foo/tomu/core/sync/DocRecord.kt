// The record of one document as the engine holds it; port of apps/web/src/lib/tomu/docs.ts.
package foo.tomu.core.sync

import foo.tomu.core.log
import foo.tomu.core.merge.LabelState
import foo.tomu.core.merge.ListState
import foo.tomu.core.merge.apply
import foo.tomu.core.protocol.DocKind
import foo.tomu.core.protocol.Init
import foo.tomu.core.protocol.LabelOp
import foo.tomu.core.protocol.Link
import foo.tomu.core.protocol.ListOp
import foo.tomu.core.protocol.Meta
import foo.tomu.core.protocol.Op
import foo.tomu.core.protocol.Unlink
import foo.tomu.core.protocol.isValid
import foo.tomu.core.store.Origin
import foo.tomu.core.store.StoredDoc
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/**
 * A record that changes in place. Engine-internal: the fields mean what they mean in [StoredDoc].
 * It holds [listState] or [labelState], never both, and neither while the kind is unknown.
 */
class DocRecord(
    val id: String,
    val key: String,
    var origin: Origin,
    var created: Boolean,
    var missing: Boolean = false,
    var full: Boolean = false,
    var lastSeq: Long = 0,
    var labels: List<String> = emptyList(),
    var folder: String? = null,
    var rank: Long = 0,
    var binUntil: Long? = null,
    listState: ListState? = null,
    labelState: LabelState? = null,
) {
    /** Null unless this record is a list. */
    var listState: ListState? = listState
        private set

    /** Null unless this record is a label. */
    var labelState: LabelState? = labelState
        private set

    /** Null while unknown. */
    val kind: DocKind?
        get() = when {
            listState != null -> DocKind.LIST
            labelState != null -> DocKind.LABEL
            else -> null
        }

    init {
        require(listState == null || labelState == null) { "a record holds one state at most (doc $id)" }
    }

    internal fun initState(kind: DocKind) {
        check(this.kind == null) { "kind already set" }
        when (kind) {
            DocKind.LIST -> listState = ListState()
            DocKind.LABEL -> labelState = LabelState()
        }
    }

    override fun toString() = "DocRecord(id=$id)"
}

/** Which kind of document an op belongs to: `init` says so itself, label-only ops imply a label. */
fun kindOf(op: Op): DocKind = when (op) {
    is Init -> op.kind
    is Meta, is Link, is Unlink -> DocKind.LABEL
    else -> DocKind.LIST
}

fun newDocRecord(id: String, key: String, origin: Origin, kind: DocKind?, rank: Long = 0): DocRecord {
    val rec = DocRecord(id, key, origin, created = origin != Origin.OWN, rank = rank)
    if (kind != null) rec.initState(kind)
    return rec
}

/**
 * Applies one op to the record in place. The first op decides the kind of a record whose kind is still unknown.
 * Ops that are invalid or of the other kind are ignored.
 */
fun DocRecord.apply(opId: String, op: Op) {
    if (kind == null) initState(kindOf(op))
    val list = listState
    val label = labelState
    if (list != null) {
        if (op is ListOp && op.isValid()) list.apply(opId, op)
        else log.warning("ignored op not valid for a list (doc $id)")
    } else if (label != null) {
        if (op is LabelOp && op.isValid()) label.apply(opId, op)
        else log.warning("ignored op not valid for a label (doc $id)")
    }
}

/** What [takeBack] restores; the links of a label are removed one by one. */
internal fun LabelState.unchanged() = LabelState(initialized, name, nameStamp, owner, ownerStamp)

/**
 * Removes the label ops `ids` again; `before` is the state without them. What other ops brought stays.
 * Only for ops without `unlink`.
 */
internal fun LabelState.takeBack(before: LabelState, ids: Set<String>) {
    seen.removeAll(ids)
    for (id in ids) links.remove(id)
    // Only the first ops of a label hold an `init`, so no other one can have set this meanwhile.
    initialized = before.initialized
    if (nameStamp?.id in ids) {
        name = before.name
        nameStamp = before.nameStamp
    }
    if (ownerStamp?.id in ids) {
        owner = before.owner
        ownerStamp = before.ownerStamp
    }
}

fun DocRecord.isDropped(): Boolean = listState?.dropped == true

fun DocRecord.toStored(): StoredDoc = StoredDoc(
    id = id,
    key = key,
    origin = origin,
    created = created,
    missing = missing,
    full = full,
    lastSeq = lastSeq,
    labels = labels.toList(),
    folder = folder,
    rank = rank,
    binUntil = binUntil,
    kind = kind,
    state = listState?.let { Json.encodeToString(ListState.serializer(), it) }
        ?: labelState?.let { Json.encodeToString(LabelState.serializer(), it) },
)

fun StoredDoc.toRecord(): DocRecord = DocRecord(
    id = id,
    key = key,
    origin = origin,
    created = created,
    missing = missing,
    full = full,
    lastSeq = lastSeq,
    labels = labels.toList(),
    folder = folder,
    rank = rank,
    binUntil = binUntil,
    listState = if (kind == DocKind.LIST) decodeState(ListState.serializer()) else null,
    labelState = if (kind == DocKind.LABEL) decodeState(LabelState.serializer()) else null,
)

// The decoder's message quotes the state, so texts and keys: it is neither passed on nor kept as the cause.
private fun <T> StoredDoc.decodeState(serializer: KSerializer<T>): T = try {
    Json.decodeFromString(serializer, checkNotNull(state) { "stored state missing (doc $id)" })
} catch (_: IllegalArgumentException) {
    throw IllegalStateException("stored state unreadable (doc $id)")
}
