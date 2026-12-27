package foo.tomu.core

import foo.tomu.core.protocol.newClientId
import foo.tomu.core.store.Change
import foo.tomu.core.store.Folder
import foo.tomu.core.store.LocalLabel
import foo.tomu.core.store.LocalStore
import foo.tomu.core.store.OpRef
import foo.tomu.core.store.PendingOp
import foo.tomu.core.store.Settings
import foo.tomu.core.store.Snapshot
import foo.tomu.core.store.StoredDoc
import foo.tomu.core.store.TombstoneKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A [LocalStore] in memory. [reopen] gives a new store over the same data, as after an app restart. */
class MemoryStore private constructor(private val data: Data) : LocalStore {
    constructor() : this(Data())

    /** The next commit throws and writes nothing. */
    var failNextCommit = false

    /** While set, commits wait for it before they write. */
    var gate: CompletableDeferred<Unit>? = null

    // Fair, so commits run in call order.
    private val queue = Mutex()
    private var closed = false

    fun reopen(): MemoryStore = MemoryStore(data)

    override suspend fun load(): Snapshot {
        check(!closed) { "store closed" }
        return data.snapshot()
    }

    override suspend fun commit(change: Change) = queue.withLock {
        check(!closed) { "store closed" }
        gate?.await()
        if (failNextCommit) {
            failNextCommit = false
            error("commit failed")
        }
        data.apply(change)
    }

    override suspend fun close() = queue.withLock { closed = true }

    // The maps keep insertion order, also when an entry is replaced.
    private class Data {
        private val docs = mutableMapOf<String, StoredDoc>()
        private val outbox = mutableMapOf<OpRef, PendingOp>()
        private val tombstones = mutableMapOf<String, TombstoneKind>()
        private val labels = mutableMapOf<String, LocalLabel>()
        private val folders = mutableMapOf<String, Folder>()
        private var settings = Settings(clientId = newClientId())

        fun snapshot() = Snapshot(
            docs.values.toList(),
            outbox.values.toList(),
            tombstones.toMap(),
            labels.values.toList(),
            folders.values.toList(),
            settings,
        )

        fun apply(c: Change) {
            for (d in c.putDocs) docs[d.id] = d.copy(labels = d.labels.toList())
            for (id in c.deleteDocs) docs.remove(id)
            for (op in c.addOutbox) {
                val ref = OpRef(op.doc, op.env.id)
                if (ref !in outbox) outbox[ref] = op
            }
            for (ref in c.removeOutbox) outbox.remove(ref)
            outbox.keys.removeAll { it.doc in c.clearOutbox }
            tombstones.putAll(c.addTombstones)
            for (id in c.deleteTombstones) tombstones.remove(id)
            for (l in c.putLabels) labels[l.id] = l
            for (id in c.deleteLabels) labels.remove(id)
            for (f in c.putFolders) folders[f.id] = f
            for (id in c.deleteFolders) folders.remove(id)
            c.settings?.let { settings = settings.patched(it) }
        }
    }
}
