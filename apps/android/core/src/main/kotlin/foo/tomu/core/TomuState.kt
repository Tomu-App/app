// What the UI sees of [Tomu]; the types of apps/web/src/lib/tomu/tomu.svelte.ts.
package foo.tomu.core

import foo.tomu.core.merge.ListView
import foo.tomu.core.store.Folder
import foo.tomu.core.store.Origin
import foo.tomu.core.sync.DocStatus
import foo.tomu.core.sync.SyncStatus

/** `owner` is null for private labels and for labels this device shares. */
data class LabelInfo(val id: String, val name: String, val shared: Boolean, val owner: String?) {
    override fun toString() = "LabelInfo(id=$id)"
}

data class ListInfo(
    val id: String,
    val title: String,
    val labelIds: List<String>,
    val folderId: String?,
    val origin: Origin,
    /** When the wastebin purges the list (ms); null: not in the bin. */
    val binUntil: Long?,
) {
    override fun toString() = "ListInfo(id=$id)"
}

/** A list (title) that lost a private label (name) because the label is shared. */
data class Unassigned(val list: String, val label: String) {
    override fun toString() = "Unassigned"
}

/** What [Tomu.restoreBackup] did: `added` counts the lists that are new on this device. */
data class RestoreResult(val added: Int, val unassigned: List<Unassigned>)

/** One snapshot: a change makes a new one, an old one keeps its content. */
data class TomuState(
    val status: SyncStatus,
    val displayName: String,
    /** One of `VIEW_SIZES`. */
    val viewSize: Int,
    /** Delete buttons show their text instead of an icon. */
    val deleteText: Boolean,
    val binDays: Int,
    val onboarded: Boolean,
    /** Lists that are not in the wastebin, in overview order. */
    val lists: List<ListInfo>,
    /** Lists in the wastebin, the one purged first at the top. */
    val bin: List<ListInfo>,
    val labels: List<LabelInfo>,
    val folders: List<Folder>,
    /** The entries of every list, binned or not. A list that did not change keeps its instance. */
    val views: Map<String, ListView>,
    /** An id that is absent is MISSING. GONE: deleted for everyone. REMOVED: this device forgot a list of others. */
    val docStatus: Map<String, DocStatus>,
    /** Until [Tomu.dismissUnassigned]; in memory only. */
    val unassigned: List<Unassigned> = emptyList(),
    /** When the last backup was saved (ms); 0: never. */
    val lastBackup: Long = 0,
) {
    override fun toString() = "TomuState(status=$status)"
}

class DisplayNameRequiredException : Exception("a display name is required to share")
