// What restoring a backup changes on this device. Pure: the caller commits `change` in one go.
// Port of apps/web/src/lib/tomu/restore.ts; both run protocol/vectors/backup-restore.json.
// The rule numbers are those of protocol/README.md.
package foo.tomu.core.backup

import foo.tomu.core.Unassigned
import foo.tomu.core.merge.Clock
import foo.tomu.core.merge.LabelState
import foo.tomu.core.merge.ListState
import foo.tomu.core.merge.members
import foo.tomu.core.protocol.DocKey
import foo.tomu.core.protocol.DocKind
import foo.tomu.core.protocol.Drop
import foo.tomu.core.protocol.Link
import foo.tomu.core.protocol.Op
import foo.tomu.core.protocol.Unlink
import foo.tomu.core.protocol.decryptOp
import foo.tomu.core.store.Change
import foo.tomu.core.store.Folder
import foo.tomu.core.store.LocalLabel
import foo.tomu.core.store.OpRef
import foo.tomu.core.store.Origin
import foo.tomu.core.store.PendingOp
import foo.tomu.core.store.Settings
import foo.tomu.core.store.SettingsPatch
import foo.tomu.core.store.TombstoneKind
import foo.tomu.core.store.viewSizeOf
import foo.tomu.core.sync.DocRecord
import foo.tomu.core.sync.apply
import foo.tomu.core.sync.interruptedShareKey
import foo.tomu.core.sync.isSharedLabel
import foo.tomu.core.sync.toRecord
import foo.tomu.core.sync.toStored
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/** What a backup is planned against. The records are read, never changed. */
class DeviceState(
    val docs: List<DocRecord>,
    /** Unsent ops, in send order. */
    val outbox: List<PendingOp>,
    val tombstones: Map<String, TombstoneKind>,
    val labels: List<LocalLabel>,
    val folders: List<Folder>,
    val settings: Settings,
) {
    override fun toString() = "DeviceState"
}

class RestorePlan(
    val change: Change,
    /** For the `link` ops of `change.addOutbox`: the list each names. It waits until that list is created. */
    val links: Map<OpRef, String>,
    /** Lists that are new on this device. */
    val added: Int,
    /** Lists that lose a private label because the label is shared. */
    val unassigned: List<Unassigned>,
    /** Every `ts` of the file's states and of the applied ops, for the engine's running clock. */
    val stamps: List<Long>,
) {
    override fun toString() = "RestorePlan"
}

/** A state of its own, so that changing one does not change the other. */
internal fun <T> copied(serializer: KSerializer<T>, state: T): T =
    Json.decodeFromString(serializer, Json.encodeToString(serializer, state))

private fun ListState.copied() = copied(ListState.serializer(), this)

private fun LabelState.copied() = copied(LabelState.serializer(), this)

/** A record for the content of `doc`, with everything else as given. */
private fun DocRecord.withContentOf(doc: BackupDoc) = DocRecord(
    id, doc.key, origin, created, missing = false, full = full, lastSeq = 0, labels = labels, folder = folder,
    rank = rank, binUntil = binUntil,
    listState = doc.listState?.copied()?.also { it.seen.clear() },
    labelState = doc.labelState?.copied()?.also { it.seen.clear() },
)

private fun recordOf(doc: BackupDoc, rank: Long): DocRecord =
    DocRecord(doc.id, doc.key, doc.origin, doc.created, labels = doc.labels, folder = doc.folder, rank = rank)
        .withContentOf(doc)

/** Rules 5 and 6: a record this device already has takes from the file only what it lacks. */
private fun fillGaps(before: DocRecord, doc: BackupDoc): DocRecord {
    // Still loading: nothing here to keep.
    val rec = if (before.kind == null) before.withContentOf(doc) else before
    // An own record without content says nothing. Raising a link record to own on its word would erase the only proof
    // that the label is shared, and the next restore would bring the private one back.
    val silent = doc.origin == Origin.OWN && doc.listState == null && doc.labelState?.initialized != true
    // OWN, LINK, LABEL: the strongest comes first.
    if (!silent && doc.origin < rec.origin) rec.origin = doc.origin
    rec.labels = (rec.labels + doc.labels).distinct()
    rec.folder = rec.folder ?: doc.folder
    rec.binUntil = null
    return rec
}

private val BackupDoc.isDroppedList get() = listState?.dropped == true

private fun stampsOf(doc: BackupDoc): List<Long> {
    val list = doc.listState
    val label = doc.labelState
    val stamps = when {
        list != null -> list.items.values.flatMap { listOf(it.textStamp, it.checkedStamp, it.created, it.posStamp) } +
            list.titleStamp
        label != null -> label.links.values.map { it.stamp } + label.nameStamp + label.ownerStamp
        else -> emptyList()
    }
    return stamps.mapNotNull { it?.ts }
}

/** The unsent ops of a backup that open with a known key, by op id. */
internal fun openOutbox(payload: BackupPayload, device: Collection<DocRecord>): Map<String, Op> {
    val filed = payload.docs.associate { it.id to it.key }
    val here = device.associate { it.id to it.key }
    val keys = HashMap<String, DocKey?>()
    val opened = HashMap<String, Op>()
    for ((doc, env) in payload.outbox) {
        // The file's key first; a record this device keeps may have another one.
        for (key in setOfNotNull(filed[doc], here[doc])) {
            val docKey = keys.getOrPut(key) { DocKey.import(key) } ?: continue
            val plain = decryptOp(doc, docKey, env) ?: continue
            opened[env.id] = plain.op
            break
        }
    }
    return opened
}

/** Plans the restore of `payload`. `opened` is what [openOutbox] gives. Neither input is changed. */
fun planRestore(device: DeviceState, payload: BackupPayload, opened: Map<String, Op>, now: Long): RestorePlan {
    val before = device.docs.associate { it.id to it.toStored() }
    val tombstones = device.tombstones
    // Rule 1.
    fun deletedHere(id: String) = tombstones[id] == TombstoneKind.DROPPED

    // Rule 2: a deletion the file's device had not sent out yet. A file never deletes, so none of it happens.
    // A list still marked as dropped is one whose device died before it wrote the tombstone.
    val fileDropped = payload.tombstones.filterValues { it == TombstoneKind.DROPPED }.keys +
        payload.docs.filter { it.isDroppedList }.map { it.id }
    val unsent = HashSet<String>()
    for ((doc, env) in payload.outbox) {
        if (doc in fileDropped) unsent += doc
        val op = opened[env.id]
        if (op is Unlink && op.list in fileDropped) unsent += op.list
    }
    val unremoved = HashMap<String, MutableSet<String>>()
    for ((doc, env) in payload.outbox) {
        val op = opened[env.id] as? Unlink ?: continue
        if (op.list in unsent) unremoved.getOrPut(doc) { HashSet() } += op.seen
    }
    val fileDocs = payload.docs.map { d ->
        val links = unremoved[d.id]
        val label = d.labelState
        if (label == null || links == null) d
        else d.copy(labelState = label.copied().also { it.removed.removeAll(links) })
    }

    // Rules 3 to 6.
    val docs = LinkedHashMap<String, DocRecord>()
    for ((id, stored) in before) docs[id] = stored.toRecord()
    val fresh = mutableListOf<BackupDoc>()
    for (doc in fileDocs) {
        if (deletedHere(doc.id) || doc.isDroppedList) continue
        val rec = docs[doc.id]
        if (rec != null) docs[doc.id] = fillGaps(rec, doc) else fresh += doc
    }
    // New docs that are or may become lists go above everything here (smaller rank is higher up).
    val ranked = fresh.count { it.labelState == null }
    var rank = (device.docs.minOfOrNull { it.rank } ?: ranked.toLong()) - ranked
    for (doc in fresh.sortedWith(compareBy<BackupDoc> { it.rank }.thenBy { it.id })) {
        docs[doc.id] = recordOf(doc, if (doc.labelState != null) 0 else rank++)
    }
    val lifted = fresh.map { it.id }.filter { it in tombstones }

    // Rule 7.
    val addTombstones = payload.tombstones.filterKeys { it !in docs && it !in tombstones && it !in unsent }

    // Rule 8.
    val stamps = payload.docs.flatMapTo(mutableListOf(), ::stampsOf)
    val queued = device.outbox.mapTo(HashSet()) { OpRef(it.doc, it.env.id) }
    val somewhere = device.docs.mapTo(HashSet()) { it.id }.apply { payload.docs.forEach { add(it.id) } }
    val addOutbox = mutableListOf<PendingOp>()
    val links = HashMap<OpRef, String>()
    for (entry in payload.outbox) {
        val (doc, env) = entry
        val ref = OpRef(doc, env.id)
        val op = opened[env.id]
        val deletion = op is Drop || (op is Unlink && op.list in unsent) || doc in unsent
        if (deletion || deletedHere(doc) || ref in queued) continue
        // There is a key for this doc and it does not open the entry: it is damaged, or not of this doc.
        if (op == null && doc in somewhere) continue
        val rec = docs[doc]
        if (rec != null && op != null) {
            rec.apply(env.id, op)
            stamps += op.ts
        }
        addOutbox += entry
        if (op is Link) links[ref] = op.list
    }

    // Rule 9.
    val records = device.docs.associateBy { it.id }
    val labels = LinkedHashMap<String, LocalLabel>()
    for (label in device.labels) labels[label.id] = label
    for (theirs in payload.labels) {
        val mine = labels[theirs.id]
        if (mine == null) {
            labels[theirs.id] = LocalLabel(theirs.id, theirs.name, theirs.key)
        } else if (mine.key.isNullOrEmpty()) {
            labels[theirs.id] = mine.copy(key = interruptedShareKey(records[theirs.id]) ?: theirs.key)
        }
    }
    val folders = device.folders.mapTo(HashSet()) { it.id }
    val putFolders = payload.folders.filter { it.id !in folders }

    // Rule 10.
    val filed = fileDocs.associateBy { it.id }
    // `docs` stands for this device's side too: its record only loses a `link` origin to a file doc that is shared.
    val shared = labels.values.filter { label ->
        val theirs = filed[label.id]
        val mine = docs[label.id]
        (theirs != null && isSharedLabel(theirs.origin, theirs.labelState)) ||
            (mine != null && isSharedLabel(mine.origin, mine.labelState))
    }
    val unassigned = mutableListOf<Unassigned>()
    for (label in shared) {
        val members = docs[label.id]?.labelState?.members().orEmpty().keys +
            filed[label.id]?.labelState?.members().orEmpty().keys
        for (rec in docs.values) {
            if (label.id !in rec.labels) continue
            rec.labels = rec.labels.filter { it != label.id }
            val list = rec.listState
            if (list != null && rec.id !in members) unassigned += Unassigned(list.title, label.name)
        }
        labels.remove(label.id)
    }
    val deleteLabels = device.labels.map { it.id }.filter { it !in labels }
    val putLabels = labels.values.filter { label -> device.labels.none { it === label } }

    // Rule 11.
    val mine = device.settings
    val theirs = payload.settings
    val onboarding = !mine.onboarded
    // An empty name in the file never takes one away.
    val name = theirs.displayName.takeIf {
        it.isNotEmpty() && it != mine.displayName && (onboarding || mine.displayName.isEmpty())
    }

    // Rule 12.
    val clock = Clock("", { now }, mine.clockLast)
    for (ts in stamps) clock.observe(ts)

    val patch = SettingsPatch(
        displayName = name,
        viewSize = (theirs.viewSize ?: viewSizeOf(theirs.largeView)).takeIf { onboarding && it != mine.viewSize },
        binDays = theirs.binDays.takeIf { onboarding && it != mine.binDays },
        clockLast = clock.last.takeIf { it > mine.clockLast },
    )
    val change = Change(
        putDocs = docs.values.map { it.toStored() }.filter { it != before[it.id] },
        addOutbox = addOutbox,
        addTombstones = addTombstones,
        deleteTombstones = lifted,
        putLabels = putLabels,
        deleteLabels = deleteLabels,
        putFolders = putFolders,
        settings = patch.takeIf { it != SettingsPatch() },
    )
    val added = fresh.count { docs[it.id]?.kind == DocKind.LIST }
    return RestorePlan(change, links, added, unassigned, stamps)
}
