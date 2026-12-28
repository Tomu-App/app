// The stored records and what a store must do with them; port of apps/web/src/lib/tomu/types.ts and db.ts.
package foo.tomu.core.store

import foo.tomu.core.protocol.DocKind
import foo.tomu.core.protocol.Envelope

/**
 * Version of the derived local state. Bump it when older clients may have dropped ops they could not parse.
 * The web client's version 1 added `move` ops and multi-line `text`; Android has had both from the start.
 */
const val STATE_VERSION = 1

/** OWN: created here; LINK: opened via a single link; LABEL: only reachable via shared labels. */
enum class Origin { OWN, LINK, LABEL }

/** DROPPED: deleted for everyone; FORGOTTEN: removed on this device only (a link may bring it back). */
enum class TombstoneKind { DROPPED, FORGOTTEN }

/**
 * Private label; id from newDocId(). [key] is the document key that sharing uses, so that one label shared from two
 * devices is one label. Never shown; null on labels made before labels had one.
 */
data class LocalLabel(val id: String, val name: String, val key: String? = null) {
    override fun toString() = "LocalLabel(id=$id)"
}

data class Folder(val id: String, val name: String) {
    override fun toString() = "Folder(id=$id)"
}

/** Immutable form of a record, state as JSON text (null while the kind is unknown). */
data class StoredDoc(
    val id: String,
    val key: String,
    val origin: Origin,
    /** Known to exist on the server; false only for own docs before POST. */
    val created: Boolean,
    /** Server said not_found for a foreign doc. */
    val missing: Boolean,
    /** Server said too_large (doc reached 50,000 ops). */
    val full: Boolean,
    val lastSeq: Long,
    /** Private label ids (lists only). */
    val labels: List<String>,
    /** Lists only. */
    val folder: String?,
    /** Position in the overview, local only: smaller is higher up. Lists only (other records hold 0). */
    val rank: Long,
    /** Local only: purge time in ms since the epoch. Null means the list is not in the bin. Lists only. */
    val binUntil: Long?,
    val kind: DocKind?,
    val state: String?,
) {
    override fun toString() = "StoredDoc(id=$id)"
}

/** An envelope waiting in the outbox. */
data class PendingOp(val doc: String, val env: Envelope)

/** Names one outbox entry. */
data class OpRef(val doc: String, val id: String)

/** The steps of the size setting, named as on the web: pixels of its root font. */
val VIEW_SIZES = listOf(14, 16, 18, 21, 24)
const val NORMAL_VIEW = 18

/** The size the old switch between normal and large stands for. */
fun viewSizeOf(largeView: Boolean): Int = if (largeView) 24 else NORMAL_VIEW

data class Settings(
    val clientId: String,
    val displayName: String = "",
    /** One of [VIEW_SIZES]. */
    val viewSize: Int = NORMAL_VIEW,
    /** Delete buttons show their text instead of an icon. */
    val deleteText: Boolean = false,
    /** How many days a deleted list stays in the local bin; 0 = bin off. */
    val binDays: Int = 0,
    val clockLast: Long = 0,
    val onboarded: Boolean = false,
    /** Version of the derived list state, see [STATE_VERSION]. */
    val stateVersion: Int = STATE_VERSION,
    /** When the last backup was saved (ms); 0: never. */
    val lastBackup: Long = 0,
) {
    override fun toString() = "Settings"

    /** These settings with the fields of `patch` that are set. */
    fun patched(patch: SettingsPatch): Settings = copy(
        displayName = patch.displayName ?: displayName,
        viewSize = patch.viewSize ?: viewSize,
        deleteText = patch.deleteText ?: deleteText,
        binDays = patch.binDays ?: binDays,
        clockLast = patch.clockLast ?: clockLast,
        onboarded = patch.onboarded ?: onboarded,
        lastBackup = patch.lastBackup ?: lastBackup,
    )
}

/** The settings to change; null leaves a field as it is. */
data class SettingsPatch(
    val displayName: String? = null,
    val viewSize: Int? = null,
    val deleteText: Boolean? = null,
    val binDays: Int? = null,
    val clockLast: Long? = null,
    val onboarded: Boolean? = null,
    val lastBackup: Long? = null,
) {
    override fun toString() = "SettingsPatch"
}

/**
 * One atomic write. A store applies the parts in the order of the fields.
 * Every put inserts or replaces by id, and a tombstone added again takes the new kind.
 */
data class Change(
    val putDocs: List<StoredDoc> = emptyList(),
    val deleteDocs: List<String> = emptyList(),
    /** An op id is unique per document: a pair that is already in the outbox is ignored. */
    val addOutbox: List<PendingOp> = emptyList(),
    val removeOutbox: List<OpRef> = emptyList(),
    /** Documents whose outbox entries all go. */
    val clearOutbox: List<String> = emptyList(),
    val addTombstones: Map<String, TombstoneKind> = emptyMap(),
    val deleteTombstones: List<String> = emptyList(),
    val putLabels: List<LocalLabel> = emptyList(),
    val deleteLabels: List<String> = emptyList(),
    val putFolders: List<Folder> = emptyList(),
    val deleteFolders: List<String> = emptyList(),
    val settings: SettingsPatch? = null,
)

/**
 * Both changes as one write. Lists are concatenated; where both put the same doc, label or folder, or set the same
 * tombstone or setting, `other` wins. An outbox op that both add is added once.
 *
 * This is not the same as committing one after the other: the parts still apply in the order of the fields. So a
 * delete, remove or clear in either change also takes away what the other one puts or adds.
 */
operator fun Change.plus(other: Change): Change = Change(
    putDocs = putDocs + other.putDocs,
    deleteDocs = deleteDocs + other.deleteDocs,
    addOutbox = addOutbox + other.addOutbox,
    removeOutbox = removeOutbox + other.removeOutbox,
    clearOutbox = clearOutbox + other.clearOutbox,
    addTombstones = addTombstones + other.addTombstones,
    deleteTombstones = deleteTombstones + other.deleteTombstones,
    putLabels = putLabels + other.putLabels,
    deleteLabels = deleteLabels + other.deleteLabels,
    putFolders = putFolders + other.putFolders,
    deleteFolders = deleteFolders + other.deleteFolders,
    settings = merge(settings, other.settings),
)

private fun merge(a: SettingsPatch?, b: SettingsPatch?): SettingsPatch? {
    if (a == null) return b
    if (b == null) return a
    return SettingsPatch(
        displayName = b.displayName ?: a.displayName,
        viewSize = b.viewSize ?: a.viewSize,
        deleteText = b.deleteText ?: a.deleteText,
        binDays = b.binDays ?: a.binDays,
        clockLast = b.clockLast ?: a.clockLast,
        onboarded = b.onboarded ?: a.onboarded,
        lastBackup = b.lastBackup ?: a.lastBackup,
    )
}

data class Snapshot(
    /** In no particular order; the overview order is [StoredDoc.rank]. */
    val docs: List<StoredDoc>,
    /** In the order the ops were added. */
    val outbox: List<PendingOp>,
    val tombstones: Map<String, TombstoneKind>,
    /** Labels and folders in the order they were created. */
    val labels: List<LocalLabel>,
    val folders: List<Folder>,
    val settings: Settings,
)

interface LocalStore {
    /** Everything stored. Creates the settings with a new client id on first use. Fails after [close]. */
    suspend fun load(): Snapshot

    /**
     * Applies the change atomically; calls run in call order. It may come before the first [load]. After [close] it
     * throws and writes nothing. A caller that is cancelled cannot tell whether the change was written: it is
     * written whole or not at all.
     */
    suspend fun commit(change: Change)

    /** Closes after the queued commits ran, so a write started just before stop still lands. */
    suspend fun close()
}
