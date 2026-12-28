// The public client API; port of apps/web/src/lib/tomu/tomu.svelte.ts.
package foo.tomu.core

import foo.tomu.core.backup.BackupDoc
import foo.tomu.core.backup.BackupLabel
import foo.tomu.core.backup.BackupPayload
import foo.tomu.core.backup.BackupSettings
import foo.tomu.core.backup.DeviceState
import foo.tomu.core.backup.MIN_PASSWORD
import foo.tomu.core.backup.RestorePlan
import foo.tomu.core.backup.copied
import foo.tomu.core.backup.openOutbox
import foo.tomu.core.backup.planRestore
import foo.tomu.core.backup.sealBackup
import foo.tomu.core.merge.LabelState
import foo.tomu.core.merge.ListState
import foo.tomu.core.merge.ListView
import foo.tomu.core.merge.itemOrder
import foo.tomu.core.merge.liveLinkIds
import foo.tomu.core.merge.members
import foo.tomu.core.merge.view
import foo.tomu.core.protocol.Add
import foo.tomu.core.protocol.Check
import foo.tomu.core.protocol.Del
import foo.tomu.core.protocol.DocKind
import foo.tomu.core.protocol.Drop
import foo.tomu.core.protocol.EditText
import foo.tomu.core.protocol.Init
import foo.tomu.core.protocol.Link
import foo.tomu.core.protocol.MAX_ITEM_TEXT
import foo.tomu.core.protocol.MAX_LABEL_NAME
import foo.tomu.core.protocol.MAX_OWNER
import foo.tomu.core.protocol.MAX_POS
import foo.tomu.core.protocol.MAX_TITLE
import foo.tomu.core.protocol.Meta
import foo.tomu.core.protocol.Move
import foo.tomu.core.protocol.Op
import foo.tomu.core.protocol.Title
import foo.tomu.core.protocol.Unlink
import foo.tomu.core.protocol.buildLink
import foo.tomu.core.protocol.cleanMultiline
import foo.tomu.core.protocol.isValid
import foo.tomu.core.protocol.jsTrim
import foo.tomu.core.protocol.keyBetween
import foo.tomu.core.protocol.newDocId
import foo.tomu.core.protocol.newDocKey
import foo.tomu.core.protocol.parseLink
import foo.tomu.core.protocol.spreadKeys
import foo.tomu.core.store.Change
import foo.tomu.core.store.Folder
import foo.tomu.core.store.LocalLabel
import foo.tomu.core.store.LocalStore
import foo.tomu.core.store.NORMAL_VIEW
import foo.tomu.core.store.Origin
import foo.tomu.core.store.SettingsPatch
import foo.tomu.core.store.Snapshot
import foo.tomu.core.store.TombstoneKind
import foo.tomu.core.store.VIEW_SIZES
import foo.tomu.core.sync.Backoff
import foo.tomu.core.sync.DocRecord
import foo.tomu.core.sync.DocStatus
import foo.tomu.core.sync.SyncEngine
import foo.tomu.core.sync.SyncStatus
import foo.tomu.core.sync.Transport
import foo.tomu.core.sync.isSharedLabel
import foo.tomu.core.sync.labelKey
import foo.tomu.core.sync.newDocRecord
import foo.tomu.core.sync.toStored
import java.text.Normalizer
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How long [Tomu.background] waits for unsent ops before it disconnects. */
const val BACKGROUND_GRACE_MS = 5_000L

internal const val PURGE_EVERY_MS = 3_600_000L
private const val DAY_MS = 86_400_000L

/**
 * Public API of the client. All state is in [state], which is rebuilt after each change.
 *
 * Every function may be called from any thread: it switches to the engine's dispatcher itself. A change runs in the
 * client's own scope, so a caller that is cancelled does not cancel a change that has begun. Invalid input throws
 * [IllegalArgumentException] before any op is stored, a change that the current state refuses (stopped, full
 * document, wastebin off) throws [IllegalStateException].
 */
class Tomu private constructor(
    private val store: LocalStore,
    snapshot: Snapshot,
    transport: Transport,
    apiUrl: String,
    dispatcher: CoroutineDispatcher,
    private val now: () -> Long,
    backoff: Backoff,
) {
    // The fields below are only touched on the dispatcher.
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    /** Cancelled once stopped, so that nothing of the engine stays behind. */
    private val engineScope = CoroutineScope(SupervisorJob(scope.coroutineContext.job) + dispatcher)

    /** Where the changes run: [stop] waits for them. */
    private val changeScope = CoroutineScope(SupervisorJob(scope.coroutineContext.job) + dispatcher)

    private var status = SyncStatus.OFFLINE
    private var settings = snapshot.settings
    private var privateLabels: List<LocalLabel> = snapshot.labels
    private var unassigned = emptyList<Unassigned>()

    /**
     * Lists that lost a private label (by its id) whose label doc is not complete yet: who is in it is unknown. Kept in
     * memory only.
     */
    private val awaiting = LinkedHashMap<String, Awaiting>()
    private var allFolders: List<Folder> = snapshot.folders

    /** Changes that are running; a restore or export waits for them. */
    private val running = LinkedHashSet<Job>()

    /** Set while a restore or export runs; new changes wait for it. */
    private var barrier: Job? = null

    /** The one run of [stop]; later calls wait for it too. */
    private var stopping: Deferred<Unit>? = null
    private val stopped get() = stopping != null

    /** The running share of each label. */
    private val sharing = HashMap<String, Deferred<String>>()

    private var purging: Deferred<Unit>? = null
    private var purgeTimer: Job? = null

    /** The running wait of [background]. */
    private var grace: Job? = null

    /** Counts what ends a stay in the background: [foreground] and [stop]. */
    private var returns = 0

    private val flow = MutableStateFlow(
        TomuState(
            status, settings.displayName, settings.viewSize, settings.deleteText, settings.binDays,
            settings.onboarded,
            emptyList(), emptyList(), emptyList(), emptyList(), emptyMap(), emptyMap(),
            lastBackup = settings.lastBackup,
        ),
    )
    val state: StateFlow<TomuState> = flow.asStateFlow()

    private val engine = SyncEngine(
        store = store,
        snapshot = snapshot,
        apiUrl = apiUrl,
        transport = transport,
        scope = engineScope,
        now = now,
        backoff = backoff,
        onChange = { publish(it) },
        onStatus = {
            status = it
            // No label doc changed. A link's record may still be on its way into the store: nothing to settle yet.
            publish(settle = false)
        },
    )

    // ---- lists and items ----

    suspend fun createList(title: String, labelIds: List<String> = emptyList(), folderId: String? = null): String =
        change {
            val text = bounded(title, MAX_TITLE, "title")
            val privateIds = privateIds()
            val private = mutableListOf<String>()
            val shared = mutableListOf<DocRecord>()
            for (labelId in labelIds.distinct()) {
                if (labelId in privateIds) {
                    private += labelId
                } else {
                    val rec = engine.docs[labelId]?.takeIf { it.kind == DocKind.LABEL }
                    shared += requireNotNull(rec) { "unknown label $labelId" }
                }
            }
            requireFolder(folderId)
            val id = newDocId()
            val key = newDocKey()
            val ops = listOf(op { c, ts -> Init(c, ts, DocKind.LIST) }, op { c, ts -> Title(c, ts, text) })
            val links = shared.map { op { c, ts -> Link(c, ts, id, key) } }
            checkOps(ops + links)
            val rec = newDocRecord(id, key, Origin.OWN, DocKind.LIST, engine.topRank())
            rec.labels = private
            rec.folder = folderId
            engine.addDoc(rec)
            engine.localOps(id, ops)
            shared.forEachIndexed { i, label -> engine.localOps(label.id, listOf(links[i])) }
            id
        }

    suspend fun renameList(id: String, title: String) = change {
        val text = bounded(title, MAX_TITLE, "title")
        list(id)
        ops(id, listOf(op { c, ts -> Title(c, ts, text) }))
    }

    suspend fun deleteList(id: String) = change { delete(id) }

    /** Moves the list into the wastebin; it is purged at `now + binDays`. The deadline is fixed from here on. */
    suspend fun binList(id: String) = change {
        val list = list(id)
        check(settings.binDays != 0) { "the wastebin is off" }
        if (list.binUntil == null) {
            engine.updateDocs(listOf(list.toStored().copy(binUntil = now() + settings.binDays * DAY_MS)))
        }
    }

    /** Takes the list out of the wastebin; rank, folder and labels stay as they were. */
    suspend fun restoreList(id: String) = change {
        val list = list(id)
        if (list.binUntil != null) engine.updateDocs(listOf(list.toStored().copy(binUntil = null)))
    }

    /** Removes a list from others on this device only: nothing is sent, queued ops stay. */
    suspend fun forgetList(id: String) = change { forget(id) }

    /** Final removal: own lists are deleted for everyone, lists from others are forgotten. Binned or not. */
    suspend fun purgeList(id: String) = change { purge(id) }

    /**
     * Purges every list in the wastebin whose time has come, one by one. A failing purge is logged and the rest
     * still run. Overlapping calls share one run.
     */
    suspend fun purgeDue() = change { purgeShared() }

    /**
     * Adds one entry at the bottom of the list. The text is never split: line breaks stay, commas are text.
     * Returns the new entry's id, or null when nothing is left after cleaning.
     */
    suspend fun addItem(listId: String, input: String): String? = change {
        val state = list(listId).listState!!
        if (cleanMultiline(input).isEmpty()) return@change null
        val text = entryText(input)
        val item = UUID.randomUUID().toString()
        val pos = nextKey(state)
        ops(listId, listOf(op { c, ts -> Add(c, ts, item, text, pos) }))
        item
    }

    /**
     * Moves an entry between `prevId` and `nextId`, its neighbours in its zone (open or ticked) after the drop;
     * null is the edge of the zone. Sends nothing when the entry already sits there.
     */
    suspend fun moveItem(listId: String, itemId: String, prevId: String?, nextId: String?) = change {
        val state = list(listId).listState!!
        val items = state.view().items
        val item = requireNotNull(items.find { it.id == itemId }) { "unknown entry $itemId" }
        require(prevId != itemId && nextId != itemId) { "an entry cannot be its own neighbour" }
        for (id in listOfNotNull(prevId, nextId)) require(items.any { it.id == id }) { "unknown entry $id" }
        val zone = items.filter { it.checked == item.checked }.map { it.id }
        val at = zone.indexOf(itemId)
        if (zone.getOrNull(at - 1) == prevId && zone.getOrNull(at + 1) == nextId) return@change
        require(prevId != null || nextId != null) { "a move needs a neighbour" }

        val order = state.itemOrder()
        fun posOf(id: String): String? = state.items.getValue(id).pos
        if (order.all { posOf(it) != null }) {
            val prev = prevId?.let(::posOf)
            val next = nextId?.let(::posOf)
            if (prev == null || next == null || prev < next) {
                val pos = keyBetween(prev, next)
                if (pos.length <= MAX_POS) {
                    ops(listId, listOf(op { c, ts -> Move(c, ts, itemId, pos) }))
                    return@change
                }
            }
        }
        // Entries without a key, equal or crowded keys: spread fresh keys over the whole order.
        val rest = order.filter { it != itemId }.toMutableList()
        rest.add(if (prevId == null) rest.indexOf(nextId) else rest.indexOf(prevId) + 1, itemId)
        val keys = spreadKeys(rest.size)
        val moves = rest.withIndex()
            .filter { (i, id) -> posOf(id) != keys[i] }
            .map { (i, id) -> op { c, ts -> Move(c, ts, id, keys[i]) } }
        if (moves.isNotEmpty()) ops(listId, moves)
    }

    suspend fun editItem(listId: String, itemId: String, text: String) = change {
        val clean = entryText(text)
        list(listId)
        ops(listId, listOf(op { c, ts -> EditText(c, ts, itemId, clean) }))
    }

    suspend fun setChecked(listId: String, itemId: String, checked: Boolean) = change {
        list(listId)
        ops(listId, listOf(op { c, ts -> Check(c, ts, itemId, checked) }))
    }

    suspend fun deleteItem(listId: String, itemId: String) = change {
        list(listId)
        ops(listId, listOf(op { c, ts -> Del(c, ts, itemId) }))
    }

    suspend fun clearChecked(listId: String) = change {
        val done = list(listId).listState!!.view().items.filter { it.checked }
        if (done.isNotEmpty()) ops(listId, done.map { item -> op { c, ts -> Del(c, ts, item.id) } })
    }

    // ---- labels ----

    suspend fun createLabel(name: String): String = change {
        val label = LocalLabel(newDocId(), bounded(name, MAX_LABEL_NAME, "label name"), newDocKey())
        engine.commitLocal(Change(putLabels = listOf(label)))
        privateLabels = privateLabels + label
        publish()
        label.id
    }

    suspend fun renameLabel(id: String, name: String) = change {
        val text = bounded(name, MAX_LABEL_NAME, "label name")
        val private = privateLabels.find { it.id == id }
        if (private != null) {
            val next = private.copy(name = text)
            engine.commitLocal(Change(putLabels = listOf(next)))
            privateLabels = privateLabels.map { if (it.id == id) next else it }
            publish()
        } else {
            val rec = engine.docs[id]?.takeIf { it.kind == DocKind.LABEL }
            val label = requireNotNull(rec) { "unknown label $id" }.labelState!!
            val owner = label.owner.ifEmpty { settings.displayName }
            if (owner.isEmpty()) throw DisplayNameRequiredException()
            ops(id, listOf(op { c, ts -> Meta(c, ts, text, owner) }))
        }
    }

    /** Private labels only: a shared label has no delete. */
    suspend fun deleteLabel(id: String) = change {
        val at = privateLabels.indexOfFirst { it.id == id }
        require(at >= 0) { "only private labels can be deleted" }
        val label = privateLabels[at]
        val affected = engine.docs.values.filter { it.kind == DocKind.LIST && id in it.labels }
        privateLabels = privateLabels.filter { it.id != id }
        try {
            engine.updateDocs(
                affected.map { rec -> rec.toStored().copy(labels = rec.labels.filter { it != id }) },
                Change(deleteLabels = listOf(id)),
            )
        } catch (e: Exception) {
            // Only this change is taken back: other labels may have been created meanwhile.
            privateLabels = privateLabels.inserted(at, label)
            publish()
            throw e
        }
        publish()
    }

    suspend fun setListLabels(listId: String, labelIds: List<String>) = change {
        val list = list(listId)
        val desired = labelIds.distinct()
        val privateIds = privateIds()
        for (id in desired) {
            require(id in privateIds || engine.docs[id]?.kind == DocKind.LABEL) { "unknown label $id" }
        }
        val labelOps = mutableListOf<Pair<String, Op>>()
        for (rec in engine.docs.values) {
            // A label that is still private here has a doc only from an interrupted share: nothing is linked into it.
            val label = rec.labelState?.takeIf { rec.id !in privateIds } ?: continue
            val member = listId in label.members()
            val wanted = rec.id in desired
            check(!rec.full || wanted == member) { "label ${rec.id} is full" }
            if (wanted && !member) {
                labelOps += rec.id to op { c, ts -> Link(c, ts, listId, list.key) }
            } else if (!wanted && member) {
                labelOps += rec.id to op { c, ts -> Unlink(c, ts, listId, label.liveLinkIds(listId)) }
            }
        }
        checkOps(labelOps.map { it.second })
        // Links first: an unlink that leaves a label-only list in no label makes reconcile remove it (losing its
        // folder and private labels), even when a link to another label follows.
        labelOps.sortBy { it.second is Unlink }
        val private = desired.filter { it in privateIds }
        if (private != list.labels) engine.updateDocs(listOf(list.toStored().copy(labels = private)))
        for ((label, labelOp) in labelOps) engine.localOps(label, listOf(labelOp))
    }

    /** Forgets [TomuState.unassigned]. */
    suspend fun dismissUnassigned() = onDispatcher {
        unassigned = emptyList()
        publish()
    }

    // ---- sharing ----

    /** Turns a private label into a label document with the same id (once) and returns its link. */
    suspend fun shareLabel(labelId: String): String = change {
        // One share at a time: a second one would write another `init`, and taking it back after a failed commit
        // would also undo what the first one set.
        val run = sharing[labelId] ?: changeScope.async {
            try {
                share(labelId)
            } finally {
                sharing.remove(labelId)
            }
        }.also { sharing[labelId] = it }
        run.await()
    }

    private suspend fun share(labelId: String): String {
        val existing = engine.docs[labelId]
        val private = privateLabels.find { it.id == labelId }
        // Done already, here or on another device, or the private label is gone. Otherwise (first call, or a share
        // that was interrupted after the doc was stored) the ops are written now.
        if (existing != null && (existing.isSharedLabel || (private == null && existing.kind == DocKind.LABEL))) {
            return buildLink(labelId, existing.key)
        }
        requireNotNull(private) { "unknown label $labelId" }
        val owner = settings.displayName
        if (owner.isEmpty()) throw DisplayNameRequiredException()
        val rec = existing ?: newDocRecord(labelId, labelKey(private, existing), Origin.OWN, DocKind.LABEL)
        if (existing == null) engine.addDoc(rec)
        // Read only now: the label may have been renamed, and others created, while the doc was stored.
        val at = privateLabels.indexOfFirst { it.id == labelId }
        val current = privateLabels.getOrNull(at) ?: private
        val members = engine.docs.values.filter { it.kind == DocKind.LIST && labelId in it.labels }
        val ops = listOf(
            op { c, ts -> Init(c, ts, DocKind.LABEL) },
            op { c, ts -> Meta(c, ts, current.name, owner) },
        ) + members.map { m -> op { c, ts -> Link(c, ts, m.id, m.key) } }
        checkOps(ops)
        val memberAt = members.map { it.labels.indexOf(labelId) }
        privateLabels = privateLabels.filter { it.id != labelId }
        for (m in members) m.labels = m.labels.filter { it != labelId }
        try {
            // One commit: the label's ops, the removed private label and the lists without it.
            // Taken back if it fails: ops that go out later would share the label that is private again.
            engine.localOps(
                labelId,
                ops,
                Change(deleteLabels = listOf(labelId), putDocs = members.map { it.toStored() }),
                takeBack = true,
            )
        } catch (e: Exception) {
            // Only this change is taken back: other labels may have been created meanwhile.
            if (at >= 0) privateLabels = privateLabels.inserted(at, current)
            members.forEachIndexed { i, m ->
                if (memberAt[i] >= 0 && labelId !in m.labels) m.labels = m.labels.inserted(memberAt[i], labelId)
                engine.markDirty(m.id)
            }
            publish()
            throw e
        }
        return buildLink(labelId, rec.key)
    }

    suspend fun shareList(listId: String): String = change { buildLink(listId, list(listId).key) }

    /**
     * Returns the id of the list or label. Null: not a Tomu link, or a list this device deleted for everyone
     * (tombstone DROPPED). A list this device only removed from others (tombstone FORGOTTEN) comes back as a link
     * list, and a binned list comes out of the wastebin.
     */
    suspend fun openLink(url: String): String? = change {
        val (docId, key) = parseLink(url) ?: return@change null
        val tomb = engine.tombstones[docId]
        if (tomb == TombstoneKind.DROPPED) return@change null
        val known = engine.docs[docId]
        if (tomb == TombstoneKind.FORGOTTEN || known == null) {
            // Tombstone and record change in one commit.
            val lifted = if (tomb == null) emptyList() else listOf(docId)
            engine.addDoc(
                newDocRecord(docId, key, Origin.LINK, null, engine.topRank()),
                Change(deleteTombstones = lifted),
            )
        } else if (known.origin == Origin.LABEL || known.binUntil != null) {
            val origin = if (known.origin == Origin.LABEL) Origin.LINK else known.origin
            engine.updateDocs(listOf(known.toStored().copy(origin = origin, binUntil = null)))
        }
        docId
    }

    // ---- folders and settings ----

    suspend fun createFolder(name: String): String = change {
        val folder = Folder(UUID.randomUUID().toString(), bounded(name, MAX_LABEL_NAME, "folder name"))
        engine.commitLocal(Change(putFolders = listOf(folder)))
        allFolders = allFolders + folder
        publish()
        folder.id
    }

    suspend fun renameFolder(id: String, name: String) = change {
        val text = bounded(name, MAX_LABEL_NAME, "folder name")
        require(allFolders.any { it.id == id }) { "unknown folder $id" }
        val next = Folder(id, text)
        engine.commitLocal(Change(putFolders = listOf(next)))
        allFolders = allFolders.map { if (it.id == id) next else it }
        publish()
    }

    /** Lists in the folder move out of it. */
    suspend fun deleteFolder(id: String) = change {
        val at = allFolders.indexOfFirst { it.id == id }
        require(at >= 0) { "unknown folder $id" }
        val folder = allFolders[at]
        val affected = engine.docs.values.filter { it.kind == DocKind.LIST && it.folder == id }
        allFolders = allFolders.filter { it.id != id }
        try {
            engine.updateDocs(
                affected.map { it.toStored().copy(folder = null) },
                Change(deleteFolders = listOf(id)),
            )
        } catch (e: Exception) {
            // Only this change is taken back: other folders may have been created meanwhile.
            allFolders = allFolders.inserted(at, folder)
            publish()
            throw e
        }
        publish()
    }

    /**
     * Saves a new overview order. `ids` is the new order of some lists (one group in the overview): they trade
     * the rank values they hold, so lists outside `ids` keep their place. Equal ranks (records numbered next to
     * ranked ones) cannot express an order, so then the group is renumbered `min..min+n-1`.
     * Nothing changes when an id is unknown.
     */
    suspend fun reorderLists(ids: List<String>) = change {
        val recs = ids.map { list(it) }
        require(ids.toSet().size == ids.size) { "duplicate list in the new order" }
        var ranks = recs.map { it.rank }.sorted()
        if (ranks.toSet().size != ranks.size) ranks = ranks.indices.map { ranks[0] + it }
        if (recs.indices.any { recs[it].rank != ranks[it] }) {
            engine.updateDocs(recs.mapIndexed { i, rec -> rec.toStored().copy(rank = ranks[i]) })
        }
    }

    suspend fun setListFolder(listId: String, folderId: String?) = change {
        val list = list(listId)
        requireFolder(folderId)
        engine.updateDocs(listOf(list.toStored().copy(folder = folderId)))
    }

    suspend fun setDisplayName(name: String) = change {
        val displayName = bounded(name, MAX_OWNER, "display name")
        engine.commitLocal(Change(settings = SettingsPatch(displayName = displayName)))
        settings = settings.copy(displayName = displayName)
        publish()
    }

    suspend fun setViewSize(size: Int) {
        require(size in VIEW_SIZES) { "unknown view size" }
        change {
            val before = settings.viewSize
            // Change at once so a quick second step reads the new value; commits stay in call order.
            settings = settings.copy(viewSize = size)
            publish()
            try {
                engine.commitLocal(Change(settings = SettingsPatch(viewSize = size)))
            } catch (e: Exception) {
                if (settings.viewSize == size) {
                    settings = settings.copy(viewSize = before)
                    publish()
                }
                throw e
            }
        }
    }

    suspend fun setDeleteText(on: Boolean) = change {
        val before = settings.deleteText
        // Flip at once, like `setViewSize`.
        settings = settings.copy(deleteText = on)
        publish()
        try {
            engine.commitLocal(Change(settings = SettingsPatch(deleteText = on)))
        } catch (e: Exception) {
            if (settings.deleteText == on) {
                settings = settings.copy(deleteText = before)
                publish()
            }
            throw e
        }
    }

    suspend fun setBinDays(days: Int) {
        require(days == 0 || days == 7 || days == 30) { "binDays must be 0, 7 or 30" }
        change {
            val before = settings.binDays
            // Flip at once, like `setViewSize`.
            settings = settings.copy(binDays = days)
            publish()
            try {
                engine.commitLocal(Change(settings = SettingsPatch(binDays = days)))
            } catch (e: Exception) {
                if (settings.binDays == days) {
                    settings = settings.copy(binDays = before)
                    publish()
                }
                throw e
            }
        }
    }

    suspend fun completeOnboarding() = change {
        engine.commitLocal(Change(settings = SettingsPatch(onboarded = true)))
        settings = settings.copy(onboarded = true)
        publish()
    }

    // ---- backup ----

    /**
     * A backup file, encrypted with `password`; [IllegalArgumentException] for one shorter than [MIN_PASSWORD].
     * Private labels without a key get one first. Saving the file is the caller's part, then [markBackupSaved].
     */
    suspend fun exportBackup(password: String): ByteArray {
        // `sealBackup` takes any password, the empty one too, and no reader opens that file.
        require(Normalizer.normalize(password, Normalizer.Form.NFC).length >= MIN_PASSWORD) { "password too short" }
        val payload = alone { snapshotForBackup() }
        return withContext(Dispatchers.Default) { sealBackup(payload, password) }
    }

    suspend fun markBackupSaved() = change {
        val time = now()
        engine.commitLocal(Change(settings = SettingsPatch(lastBackup = time)))
        settings = settings.copy(lastBackup = time)
        publish()
    }

    /**
     * Adds what an opened backup holds to this device; nothing is replaced or deleted. The lists that lose a private
     * label are in the result, not in [TomuState.unassigned].
     */
    suspend fun restoreBackup(payload: BackupPayload): RestoreResult = alone {
        val plan = engine.restore(
            local = ::deviceState,
            plan = { device -> planRestore(device, payload, openOutbox(payload, device.docs), now()) },
            applied = ::adopt,
        )
        RestoreResult(plan.added, plan.unassigned)
    }

    private fun deviceState(): DeviceState = engine.deviceState(privateLabels, allFolders, settings)

    private suspend fun snapshotForBackup(): BackupPayload {
        val keyless = privateLabels.filter { it.key.isNullOrEmpty() }
        if (keyless.isNotEmpty()) {
            val keyed = keyless.map { it.copy(key = labelKey(it, engine.docs[it.id])) }.associateBy { it.id }
            engine.commitLocal(Change(putLabels = keyed.values.toList()))
            privateLabels = privateLabels.map { keyed[it.id] ?: it }
        }
        val device = deviceState()
        return BackupPayload(
            // States are copies: changes go on while the file is encrypted.
            docs = device.docs.map { rec ->
                BackupDoc(
                    rec.id, rec.key, rec.origin, rec.created, rec.labels, rec.folder, rec.rank,
                    rec.listState?.let { copied(ListState.serializer(), it) },
                    rec.labelState?.let { copied(LabelState.serializer(), it) },
                )
            },
            outbox = device.outbox,
            tombstones = device.tombstones,
            labels = device.labels.map { BackupLabel(it.id, it.name, it.key!!) },
            folders = device.folders,
            settings = BackupSettings(
                settings.displayName, settings.viewSize > NORMAL_VIEW, settings.binDays, settings.viewSize,
            ),
        )
    }

    /** Takes over what a restore committed besides the docs, then rebuilds the state. */
    private fun adopt(plan: RestorePlan) {
        val change = plan.change
        val put = change.putLabels.associateBy { it.id }
        val gone = change.deleteLabels.toSet()
        val known = privateIds()
        privateLabels = privateLabels.filter { it.id !in gone }.map { put[it.id] ?: it } +
            change.putLabels.filter { it.id !in known }
        allFolders = allFolders + change.putFolders
        change.settings?.let { settings = settings.patched(it) }
        publish(change.putDocs.mapTo(HashSet()) { it.id })
    }

    // ---- app lifecycle ----

    /** The app is in front: connects, and purges due lists now and every hour. No effect once stopped. */
    suspend fun foreground() = onDispatcher {
        if (stopped) return@onDispatcher
        returns++
        grace?.cancel()
        grace = null
        engine.goOnline()
        // Still connected or between two attempts: check the socket, or connect without the wait.
        engine.nudge()
        if (purgeTimer == null) {
            purgeTimer = engineScope.launch {
                while (true) {
                    delay(PURGE_EVERY_MS)
                    purgeQuietly()
                }
            }
        }
        purgeQuietly()
    }

    /**
     * The app left the front: stops purging, waits up to [BACKGROUND_GRACE_MS] for unsent ops and disconnects.
     * Returns when offline, or when [foreground] was called meanwhile. No effect once stopped.
     */
    suspend fun background() = onDispatcher {
        if (stopped) return@onDispatcher
        purgeTimer?.cancel()
        purgeTimer = null
        val before = returns
        val wait = grace ?: scope.launch { withTimeoutOrNull(BACKGROUND_GRACE_MS) { engine.awaitSent() } }
        grace = wait
        wait.join()
        if (returns == before) engine.goOffline()
    }

    /** The network came back: skips a pending reconnect wait, or checks that an open socket still works. */
    fun nudge() {
        scope.launch { if (!stopped) engine.nudge() }
    }

    /** Lets running changes finish, stops syncing, writes pending state and closes the store. Final. */
    suspend fun stop() = onDispatcher {
        val run = stopping ?: scope.async { shutDown() }.also { stopping = it }
        run.await()
    }

    // ---- internals ----

    private suspend fun shutDown() {
        returns++
        grace?.cancel()
        purgeTimer?.cancel()
        // A restore that is under way would connect again when it is done.
        if (barrier != null) engine.disconnect()
        val changes = changeScope.coroutineContext.job
        while (changes.children.any()) changes.children.toList().joinAll()
        try {
            engine.stop()
            store.close()
        } finally {
            engineScope.cancel()
        }
    }

    /** For tests: ends every coroutine without writing anything, also where [stop] can no longer do its work. */
    internal fun abandon() = scope.cancel()

    /** Runs on the dispatcher and is not a child of the caller, so cancelling the caller does not reach it. */
    private suspend fun <T> onDispatcher(block: suspend CoroutineScope.() -> T): T =
        scope.async(block = block).awaitOrLog()

    /** Like [onDispatcher], for what reads or writes documents: refused once stopped, and [stop] waits for it. */
    private suspend fun <T> change(block: suspend () -> T): T = changeScope.async {
        // Not while a restore or export runs. Waiting ones go on in the order they came.
        while (barrier != null) barrier?.join()
        check(!stopped) { "Tomu is stopped" }
        val job = currentCoroutineContext().job
        running += job
        try {
            block()
        } finally {
            running -= job
        }
    }.awaitOrLog()

    /**
     * Like [change], but while no change runs: waits for the running ones and holds new ones back. What runs in here
     * must not call [change], which would wait for this.
     */
    private suspend fun <T> alone(block: suspend () -> T): T = changeScope.async {
        while (barrier != null) barrier?.join()
        check(!stopped) { "Tomu is stopped" }
        val gate = Job()
        barrier = gate
        try {
            while (running.isNotEmpty()) running.toList().joinAll()
            block()
        } finally {
            barrier = null
            gate.complete()
        }
    }.awaitOrLog()

    /** Like [Deferred.await], but the failure of a call is not lost with a cancelled caller: then it is logged. */
    private suspend fun <T> Deferred<T>.awaitOrLog(): T = try {
        await()
    } catch (e: CancellationException) {
        invokeOnCompletion { failure ->
            if (failure != null && failure !is CancellationException) {
                // Only the kind: the message of the exception may quote content.
                log.warning("a call failed after its caller was cancelled: ${failure.javaClass.simpleName}")
            }
        }
        throw e
    }

    private fun list(id: String): DocRecord =
        requireNotNull(engine.docs[id]?.takeIf { it.kind == DocKind.LIST }) { "unknown list $id" }

    private fun privateIds(): Set<String> = privateLabels.mapTo(HashSet()) { it.id }

    private fun requireFolder(id: String?) =
        require(id == null || allFolders.any { it.id == id }) { "unknown folder $id" }

    /** Op with the next logical timestamp. */
    private fun <T : Op> op(build: (c: String, ts: Long) -> T): T {
        val stamp = engine.clock.next()
        return build(stamp.c, stamp.ts)
    }

    private suspend fun ops(docId: String, ops: List<Op>) {
        checkOps(ops)
        engine.localOps(docId, ops)
    }

    private suspend fun delete(id: String) {
        val list = list(id)
        val unlinks = mutableListOf<Pair<String, Op>>()
        for (rec in engine.docs.values) {
            // A full label accepts no more ops: the list stays linked there.
            val label = rec.labelState ?: continue
            if (rec.full || id !in label.members()) continue
            unlinks += rec.id to op { c, ts -> Unlink(c, ts, id, label.liveLinkIds(id)) }
        }
        // A full list accepts no more ops (not even a drop): it is only unlinked and removed locally.
        val drop = if (list.full) null else op { c, ts -> Drop(c, ts) }
        checkOps(listOfNotNull(drop) + unlinks.map { it.second })
        // Drop first: the last unlink can make a label-only list vanish locally (reconcile), which must not precede
        // the drop.
        if (drop != null) engine.localOps(id, listOf(drop))
        try {
            for ((label, unlink) in unlinks) engine.localOps(label, listOf(unlink))
        } finally {
            // The drop is out: a failed unlink must not leave a dropped record behind.
            engine.removeDoc(id, TombstoneKind.DROPPED)
        }
    }

    private suspend fun forget(id: String) {
        require(list(id).origin != Origin.OWN) { "own lists are deleted, not removed" }
        engine.removeDoc(id, TombstoneKind.FORGOTTEN)
    }

    private suspend fun purge(id: String) {
        if (list(id).origin == Origin.OWN) delete(id) else forget(id)
    }

    private suspend fun purgeShared() {
        val run = purging ?: changeScope.async {
            try {
                val time = now()
                val due = flow.value.bin.filter { it.binUntil!! <= time }.map { it.id }
                for (id in due) {
                    // Asked again for each: the list may have been restored (or purged) while the run was busy with
                    // others.
                    val until = engine.docs[id]?.binUntil
                    if (until == null || until > time) continue
                    try {
                        purge(id)
                    } catch (_: Exception) {
                        ensureActive()
                        // The message of the exception may quote content.
                        log.warning("purging list $id failed")
                    }
                }
            } finally {
                purging = null
            }
        }.also { purging = it }
        run.await()
    }

    /** For the lifecycle: a purge that fails must not break it. */
    private suspend fun purgeQuietly() {
        try {
            change { purgeShared() }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            log.warning("purging failed")
        }
    }

    /**
     * Removes the private labels that turned out to be shared, from the device and from their lists, and remembers
     * which lists lose one, for [reportLost]. Writes no ops: a list that was only privately under the label must not
     * reach everyone who has the link.
     */
    private fun settleLabels() {
        val gone = privateLabels.filter { engine.docs[it.id]?.isSharedLabel == true }
        if (gone.isEmpty()) return
        val ids = gone.mapTo(HashSet()) { it.id }
        val affected = engine.docs.values.filter { rec -> rec.labels.any { it in ids } }
        for (label in gone) {
            val lists = LinkedHashSet(awaiting[label.id]?.lists.orEmpty())
            for (rec in affected) if (rec.kind == DocKind.LIST && label.id in rec.labels) lists += rec.id
            if (lists.isNotEmpty()) awaiting[label.id] = Awaiting(label.name, lists)
        }
        privateLabels = privateLabels.filter { it.id !in ids }
        val without = affected.map { rec -> rec.toStored().copy(labels = rec.labels.filter { it !in ids }) }
        // Undispatched: the records must change now, before another change reads or writes them.
        changeScope.launch(start = CoroutineStart.UNDISPATCHED) {
            // A failed commit is not taken back here: the label stays shared whatever the disk says, and bringing it
            // back would settle it again at once, forever. What is still stored is settled at the next start.
            try {
                engine.updateDocs(without, Change(deleteLabels = ids.toList()))
            } catch (_: Exception) {
                ensureActive()
                log.warning("could not save the removal of a shared label")
            }
        }
    }

    /**
     * Reports the lists that lost a private label and are not in the shared one, once its doc is initialised and
     * caught up: the `init` op can arrive pages before the `link` ops.
     */
    private fun reportLost() {
        val waiting = awaiting.entries.iterator()
        while (waiting.hasNext()) {
            val (id, lost) = waiting.next()
            val label = engine.docs[id]?.labelState
            if (label == null || !label.initialized || !engine.isCaughtUp(id)) continue
            waiting.remove()
            val members = label.members()
            unassigned = unassigned + lost.lists.filter { it !in members }
                .mapNotNull { list -> engine.docs[list]?.listState?.let { Unassigned(it.title, lost.name) } }
        }
    }

    /**
     * Rebuilds [state]. Views are made anew for the lists in `changed` and for new ones only. `settle`: here, because
     * every change of a label doc ends up here, and the start too.
     */
    private fun publish(changed: Set<String> = emptySet(), settle: Boolean = true) {
        if (settle) {
            settleLabels()
            reportLost()
        }
        val privateIds = privateIds()
        val labelsOfList = HashMap<String, MutableList<String>>()
        val shared = mutableListOf<LabelInfo>()
        for (rec in engine.docs.values) {
            val label = rec.labelState ?: continue
            // Both only until the next settle: no label is ever shown twice.
            if (!label.initialized || rec.id in privateIds) continue
            val owner = if (rec.origin == Origin.OWN) null else label.owner
            shared += LabelInfo(rec.id, label.name, true, owner)
            for (list in label.members().keys) labelsOfList.getOrPut(list) { mutableListOf() } += rec.id
        }
        val ranked = mutableListOf<Pair<Long, ListInfo>>()
        val binned = mutableListOf<ListInfo>()
        val previous = flow.value.views
        val views = LinkedHashMap<String, ListView>()
        for (rec in engine.docs.values) {
            val list = rec.listState ?: continue
            if (!list.initialized || list.dropped) continue
            val info = ListInfo(
                id = rec.id,
                title = list.title,
                labelIds = rec.labels.filter { it in privateIds } + labelsOfList[rec.id].orEmpty(),
                folderId = rec.folder,
                origin = rec.origin,
                binUntil = rec.binUntil,
            )
            if (info.binUntil == null) ranked += rec.rank to info else binned += info
            views[rec.id] = previous[rec.id]?.takeIf { rec.id !in changed } ?: list.view()
        }
        val docStatus = LinkedHashMap<String, DocStatus>()
        for (id in engine.docs.keys + engine.tombstones.keys) {
            val status = engine.docStatus(id)
            if (status != DocStatus.MISSING) docStatus[id] = status
        }
        flow.value = TomuState(
            status = status,
            displayName = settings.displayName,
            viewSize = settings.viewSize,
            deleteText = settings.deleteText,
            binDays = settings.binDays,
            onboarded = settings.onboarded,
            lists = ranked.sortedBy { it.first }.map { it.second },
            bin = binned.sortedBy { it.binUntil },
            labels = privateLabels.map { LabelInfo(it.id, it.name, false, null) } + shared,
            folders = allFolders,
            views = views,
            docStatus = docStatus,
            unassigned = unassigned,
            lastBackup = settings.lastBackup,
        )
    }

    companion object {
        /**
         * Loads the store and applies what is still to be sent. Does not connect and does not purge: that is
         * [foreground]. The client owns the store from here on and closes it, also when starting fails.
         * `dispatcher` must run one coroutine at a time and queue them, so never `Dispatchers.Unconfined` or
         * `Dispatchers.Main.immediate`.
         */
        suspend fun start(
            store: LocalStore,
            transport: Transport,
            apiUrl: String,
            dispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
            now: () -> Long = System::currentTimeMillis,
            backoff: Backoff = Backoff(),
        ): Tomu {
            var created: Tomu? = null
            try {
                return withContext(dispatcher) {
                    val tomu = Tomu(store, store.load(), transport, apiUrl, dispatcher, now, backoff)
                    created = tomu
                    tomu.engine.start()
                    // Only now: the stored outbox may hold the links that put a list into a shared label.
                    tomu.publish()
                    tomu
                }
            } catch (e: Throwable) {
                withContext(NonCancellable) {
                    created?.scope?.cancel()
                    store.close()
                }
                throw e
            }
        }
    }
}

private class Awaiting(val name: String, val lists: Set<String>)

/** A copy with `item` at `index`, or at the end of a list that has become shorter. */
private fun <T> List<T>.inserted(index: Int, item: T): List<T> =
    toMutableList().also { it.add(minOf(index, it.size), item) }

/** Trims and checks the length (1..max). */
private fun bounded(input: String, max: Int, what: String): String {
    val s = jsTrim(input)
    require(s.length in 1..max) { "$what must have 1 to $max characters" }
    return s
}

/** One list entry as typed or edited, cleaned with [cleanMultiline]; line breaks stay. */
private fun entryText(input: String): String {
    val s = cleanMultiline(input)
    require(s.length in 1..MAX_ITEM_TEXT) { "entry must have 1 to $MAX_ITEM_TEXT characters" }
    return s
}

/** Throws if any op would be refused by the shared schema, before anything is stored. */
private fun checkOps(ops: List<Op>) = require(ops.all { it.isValid() }) { "invalid input" }

/**
 * The key for an entry appended to the list, or null when it must go without `pos`: some visible entry has none,
 * or the key would outgrow [MAX_POS]. Entries without `pos` sort last, so it still lands at the bottom.
 */
private fun nextKey(state: ListState): String? {
    var last: String? = null
    for (id in state.itemOrder()) {
        val pos = state.items.getValue(id).pos ?: return null
        if (last == null || pos > last) last = pos
    }
    return keyBetween(last, null).takeIf { it.length <= MAX_POS }
}
