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
import foo.tomu.core.protocol.newDocKey
import foo.tomu.core.store.LocalLabel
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

/**
 * Whether the document with a private label's id says that the label is shared: an initialised label document, or a
 * record that is not own (it came from a link). An own record without content is an interrupted share and changes
 * nothing. [label] is the record's label state, if it has one. A label is private on a device or shared through a
 * label document with the same id; shared always wins.
 */
fun isSharedLabel(origin: Origin, label: LabelState?): Boolean = origin != Origin.OWN || label?.initialized == true

val DocRecord.isSharedLabel: Boolean get() = isSharedLabel(origin, labelState)

/**
 * The key of an interrupted share (`rec` is the record with a private label's id), which a keyless label must take:
 * the server may know that record already.
 */
fun interruptedShareKey(rec: DocRecord?): String? = rec?.takeIf { it.kind == DocKind.LABEL && !it.isSharedLabel }?.key

/** The key a private label has, or gets when it has none: that of an interrupted share, else a new one. */
fun labelKey(label: LocalLabel, rec: DocRecord?): String =
    label.key?.ifEmpty { null } ?: interruptedShareKey(rec) ?: newDocKey()

/** What [takeBack] restores; the links of a label are removed one by one. */
internal fun LabelState.unchanged() =
    LabelState(initialized, name, nameStamp, owner, ownerStamp, seen = seen.toMutableSet())

/**
 * Removes the label ops `ids` again; `before` is the state without them, `own` the ids of this device's other unsent
 * ops for the doc. What other ops brought stays. Only for ops without `unlink`.
 * True when ops of another device arrived meanwhile (one key per label, so it can share the same one). What they said
 * may have lost against the ops taken back, so they no longer count as seen and have to be fetched again.
 */
internal fun LabelState.takeBack(before: LabelState, ids: Set<String>, own: Set<String>): Boolean {
    seen.removeAll(ids)
    for (id in ids) links.remove(id)
    val theirs = seen.filter { it !in before.seen && it !in own }.toSet()
    // Another device writes label ops only into an initialised doc: theirs mean that the label is shared, whatever
    // became of ours.
    initialized = before.initialized || theirs.isNotEmpty()
    if (nameStamp?.id in ids) {
        name = before.name
        nameStamp = before.nameStamp
    }
    if (ownerStamp?.id in ids) {
        owner = before.owner
        ownerStamp = before.ownerStamp
    }
    seen.removeAll(theirs)
    return theirs.isNotEmpty()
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
