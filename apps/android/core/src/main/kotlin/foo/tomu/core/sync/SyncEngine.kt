// Port of apps/web/src/lib/tomu/sync.ts.
package foo.tomu.core.sync

import foo.tomu.core.backup.DeviceState
import foo.tomu.core.backup.RestorePlan
import foo.tomu.core.log
import foo.tomu.core.merge.Clock
import foo.tomu.core.protocol.ClientMessage
import foo.tomu.core.protocol.DocKey
import foo.tomu.core.protocol.DocKind
import foo.tomu.core.protocol.Envelope
import foo.tomu.core.protocol.ErrorCode
import foo.tomu.core.protocol.Link
import foo.tomu.core.protocol.MAX_SUBSCRIBE
import foo.tomu.core.protocol.Op
import foo.tomu.core.protocol.Sequenced
import foo.tomu.core.protocol.ServerMessage
import foo.tomu.core.protocol.decryptOp
import foo.tomu.core.protocol.encryptOp
import foo.tomu.core.store.Change
import foo.tomu.core.store.Folder
import foo.tomu.core.store.LocalLabel
import foo.tomu.core.store.LocalStore
import foo.tomu.core.store.OpRef
import foo.tomu.core.store.Origin
import foo.tomu.core.store.PendingOp
import foo.tomu.core.store.Settings
import foo.tomu.core.store.SettingsPatch
import foo.tomu.core.store.Snapshot
import foo.tomu.core.store.StoredDoc
import foo.tomu.core.store.TombstoneKind
import foo.tomu.core.store.plus
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** Delay before changed state + lastSeq pairs are written to the store (one commit for all waiting docs). */
const val STATE_FLUSH_MS = 250L

/** Pause after a `rate_limited` error before unacked ops are sent again. */
const val RATE_LIMIT_WAIT_MS = 1_000L

/** Wait before an own doc whose `POST` failed is created again. */
const val CREATE_RETRY_MS = 60_000L

/** Wait before a foreign doc the server did not know is subscribed again. */
const val MISSING_RETRY_MS = 60_000L

enum class SyncStatus { OFFLINE, SYNCING, SYNCED }

enum class DocStatus { LOADING, MISSING, LIST, LABEL, GONE, REMOVED }

/**
 * In-memory mirror of an outbox row (FIFO order). `stored` is false until the row is committed to the store.
 * `link` is the list that a `link` op names.
 */
private class Pending(val doc: String, val env: Envelope, var stored: Boolean, var link: String? = null)

/** The fields of a record that only this device knows and `updateDocs` changes. */
private data class LocalFields(
    val origin: Origin,
    val labels: List<String>,
    val folder: String?,
    val rank: Long,
    val binUntil: Long?,
)

private fun DocRecord.localFields() = LocalFields(origin, labels, folder, rank, binUntil)

/** Takes back what changed this record from `before` to `after`. What was changed since then stays. */
private fun DocRecord.takeBack(before: LocalFields, after: LocalFields) {
    if (origin == after.origin) origin = before.origin
    if (folder == after.folder) folder = before.folder
    if (rank == after.rank) rank = before.rank
    if (binUntil == after.binUntil) binUntil = before.binUntil
    if (labels === after.labels) {
        labels = before.labels
        return
    }
    // Changed since: only what this change added goes, and what it removed comes back.
    val kept = labels.filterTo(mutableListOf()) { it in before.labels || it !in after.labels }
    before.labels.forEachIndexed { i, label ->
        if (label !in after.labels && label !in kept) kept.add(minOf(i, kept.size), label)
    }
    labels = kept
}

/**
 * Sync engine. Structure:
 * - Incoming server messages are processed strictly one after another (`inbox`), because storing suspends and ops
 *   must be applied in arrival order.
 * - `handle()` dispatches by message type.
 * - Send side: the outbox (also kept in memory) is sent in FIFO order, paced, only while the socket is open and the
 *   open handler has subscribed (`ready`). `gen` counts connections: it changes synchronously when a socket drops, so
 *   a queued open handler of a dead socket is skipped.
 * - Doc records are mutated in place. State and lastSeq of a record always change without suspending in between,
 *   so a snapshot taken at any later point is a consistent pair. They are written by `flush()`.
 * - Deletions and tombstones are committed immediately (`removeDoc`).
 * - A restore ([restore]) takes the connection down, commits once and then brings memory up to it.
 *
 * There are no locks: `scope` must run one coroutine at a time and queue what is launched into it in FIFO order (so
 * never `Dispatchers.Unconfined` or `Dispatchers.Main.immediate`), and every function here is called from inside it.
 * It needs a `SupervisorJob`, so that one failing coroutine does not cancel the others. Cancelling it ends the engine.
 */
class SyncEngine(
    private val store: LocalStore,
    snapshot: Snapshot,
    private val apiUrl: String,
    private val transport: Transport,
    private val scope: CoroutineScope,
    now: () -> Long,
    backoff: Backoff = Backoff(),
    random: () -> Double = Random::nextDouble,
    private val onChange: (Set<String>) -> Unit,
    private val onStatus: (SyncStatus) -> Unit,
) {
    private val records = LinkedHashMap<String, DocRecord>()
    private val graves = LinkedHashMap<String, TombstoneKind>()
    val docs: Map<String, DocRecord> get() = records
    val tombstones: Map<String, TombstoneKind> get() = graves
    val clock: Clock

    private val conn = Connection(
        url = apiUrl.replaceFirst(Regex("^http"), "ws").trimEnd('/') + "/api/ws",
        transport = transport,
        scope = scope,
        now = now,
        backoff = backoff,
        random = random,
        onOpen = {
            val opened = gen
            enqueue {
                // The socket may have dropped while this handler waited in the queue.
                if (opened == gen) handleOpen()
            }
        },
        onMessage = { msg -> enqueue { handle(msg) } },
        onClose = { handleClose() },
    )
    private val keys = HashMap<String, DocKey?>()

    /** Docs whose first catch-up on the current socket is not finished. Cleared on every (re)connect. */
    private val catchingUp = LinkedHashSet<String>()

    /** Docs subscribed and not yet read to the head. Unlike [catchingUp] it is kept when the socket drops. */
    private val behind = HashSet<String>()

    /** Docs with a changed state + lastSeq pair that is not written yet. */
    private val pending = LinkedHashSet<String>()
    private var flushJob: Job? = null

    /** Open, close, stop and messages share one serial queue, so `catchingUp` changes in arrival order. */
    private val inbox = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private var reconcileDue = false

    /** Set by a restore: reconcile removes nothing until it has run on an open socket, with the labels caught up. */
    private var removalsHeld = false

    /** The running restore. `stop()` waits for it, and no connection is made meanwhile. */
    private var restoring: Job? = null

    /** STARTED once [start] has applied the stored outbox; STOPPED as soon as [stop] is called. */
    private enum class Phase { NEW, STARTING, STARTED, STOPPED }

    private var phase = Phase.NEW

    /** Between `goOnline()` and `goOffline()` or `stop()`: the engine wants a connection. */
    private var online = false

    /** Set by `stop()` once running local ops are done: the database closes next, so nothing may write any more. */
    private var stopped = false

    /** Local ops that are being stored. `stop()` waits for them. */
    private val localRuns = LinkedHashSet<Job>()

    private val outbox = mutableListOf<Pending>()

    /** Op ids sent on the current connection (not yet acked). Reset on every close and open. */
    private val sent = HashSet<String>()

    /** Connection generation: bumped synchronously when a socket drops or the engine disconnects. */
    private var gen = 0

    /** The open handler of the current connection has run (subscribed); false while offline. */
    private var ready = false

    /** Sending is paused after `rate_limited`. */
    private var paused = false
    private var creating = false
    private val pacer = Pacer(SEND_RATE, SEND_BURST, now)
    private var lastStatus: SyncStatus? = null

    /** Completed by [emitStatus] once nothing is unsent. */
    private var sentSignal: CompletableDeferred<Unit>? = null
    private var pumpJob: Job? = null
    private var rateJob: Job? = null
    private var createJob: Job? = null
    private var missingJob: Job? = null

    init {
        for (d in snapshot.docs) records[d.id] = d.toRecord()
        graves.putAll(snapshot.tombstones)
        clock = Clock(snapshot.settings.clientId, now, snapshot.settings.clockLast)
        for (e in snapshot.outbox) outbox += Pending(e.doc, e.env, stored = true)
        scope.launch {
            for (task in inbox) {
                try {
                    task()
                } catch (_: Exception) {
                    // A task may report a cancellation of its own (e.g. a timeout in the store):
                    // only cancelling the engine ends the queue.
                    ensureActive()
                    // The message of the exception may quote content.
                    log.warning("failed to process message")
                }
                emitStatus()
            }
        }
    }

    /** Applies the stored outbox. Does not connect. */
    suspend fun start() {
        if (phase != Phase.NEW) return
        phase = Phase.STARTING
        emitStatus()
        applyStoredOutbox()
        if (phase == Phase.STARTING) phase = Phase.STARTED
    }

    /** Connects; no effect when already online, or before [start] has returned, or after [stop]. */
    fun goOnline() {
        if (phase != Phase.STARTED || online) return
        online = true
        // A running restore connects when it is done.
        if (restoring == null) connect()
    }

    private fun connect() {
        scheduleMissing()
        conn.start()
    }

    /** Disconnects and writes pending state. Local ops keep working. */
    suspend fun goOffline() {
        disconnect()
        flush()
        emitStatus()
    }

    /** Ops still in the outbox may be newer than the stored state snapshot: apply them (idempotent via `seen`). */
    private suspend fun applyStoredOutbox() {
        val changed = LinkedHashSet<String>()
        for (e in outbox.toList()) {
            val rec = records[e.doc] ?: continue
            val plain = keyFor(rec)?.let { decryptOp(e.doc, it, e.env) }
            if (plain == null) {
                log.warning("undecryptable outbox entry skipped (doc ${e.doc})")
                continue
            }
            e.link = (plain.op as? Link)?.list
            rec.apply(plain.opId, plain.op)
            clock.observe(plain.op.ts)
            changed += e.doc
        }
        for (id in changed.toList()) {
            val rec = records[id] ?: continue
            // A local drop that was not finished before the app died: finish it, the drop op itself is still sent.
            if (rec.isDropped()) dispose(rec, TombstoneKind.DROPPED, changed, keepOutbox = true) else markDirty(id)
        }
        if (changed.isNotEmpty()) onChange(changed)
    }

    /** Closes the socket, lets running local ops finish and writes pending state. Final. */
    suspend fun stop() {
        phase = Phase.STOPPED
        disconnect()
        restoring?.join()
        while (localRuns.isNotEmpty()) localRuns.toList().joinAll()
        stopped = true
        flush()
        emitStatus()
    }

    /** Takes the connection down until the next [goOnline]; unlike [goOffline] it writes nothing. */
    fun disconnect() {
        online = false
        dropConnection()
    }

    /** Drops the socket and every timer that would talk to the server. Whether a connection is wanted stays. */
    private fun dropConnection() {
        gen++
        ready = false
        resetSending()
        createJob?.cancel()
        createJob = null
        missingJob?.cancel()
        missingJob = null
        conn.stop()
        // Cleared in queue order: messages already queued must still see the catch-up state they arrived under.
        enqueue { catchingUp.clear() }
    }

    /** Writes all pending state + lastSeq pairs (and the clock) now, after queued messages are processed. */
    suspend fun flush() {
        // Socket callbacks already launched into the scope get into the queue first.
        yield()
        drainInbox()
        flushJob?.cancel()
        flushJob = null
        if (pending.isEmpty()) return
        val ids = pending.toList()
        pending.clear()
        try {
            // Converted now so the written pair is exactly what exists at this moment.
            val putDocs = ids.mapNotNull { records[it]?.toStored() }
            store.commit(Change(putDocs = putDocs, settings = SettingsPatch(clockLast = clock.last)))
        } catch (_: Exception) {
            pending.addAll(ids)
            currentCoroutineContext().ensureActive()
            log.warning("state flush failed")
            scheduleFlush()
        }
    }

    /** Returns once everything queued up to now has run. */
    private suspend fun drainInbox() {
        val reached = CompletableDeferred<Unit>()
        enqueue { reached.complete(Unit) }
        reached.await()
    }

    /** What a backup holds and a restore is planned against: the live records, to be read and not kept. */
    fun deviceState(labels: List<LocalLabel>, folders: List<Folder>, settings: Settings) = DeviceState(
        docs = records.values.toList(),
        outbox = outbox.map { PendingOp(it.doc, it.env) },
        tombstones = graves.toMap(),
        labels = labels,
        folders = folders,
        settings = settings.copy(clockLast = clock.last),
    )

    /**
     * Applies a restore while nothing else changes: disconnects, waits for running ops and writes pending state, then
     * commits the change of `plan` in one go and takes it over in memory. When the commit fails, nothing changed.
     * The caller keeps new local changes away until this returns. `local` is [deviceState] with the caller's labels,
     * folders and settings. `applied` runs right with the memory update, without suspending in between, so that nobody
     * sees the docs without the labels, folders and settings.
     */
    suspend fun restore(
        local: () -> DeviceState,
        plan: (DeviceState) -> RestorePlan,
        applied: (RestorePlan) -> Unit,
    ): RestorePlan {
        check(phase == Phase.STARTED && restoring == null) { "sync engine cannot restore now" }
        val run = Job()
        restoring = run
        // Before anything queued runs: a restored label may be behind the file's, or half caught up.
        removalsHeld = true
        val result: RestorePlan
        try {
            dropConnection()
            emitStatus()
            while (localRuns.isNotEmpty()) localRuns.toList().joinAll()
            flush()
            result = plan(local())
            store.commit(result.change)
            adopt(result)
            applied(result)
        } finally {
            restoring = null
            run.complete()
            // Not wanted when `stop()` or `goOffline()` came meanwhile.
            if (online && phase == Phase.STARTED) connect()
        }
        // The restored labels may name lists without a record: those are added now. Removing waits for the server.
        reconcileDue = true
        enqueue {
            val changed = LinkedHashSet<String>()
            maybeReconcile(changed)
            if (changed.isNotEmpty()) onChange(changed)
        }
        drainInbox()
        emitStatus()
        return result
    }

    /** Brings memory up to the committed change of a restore. */
    private fun adopt(plan: RestorePlan) {
        val change = plan.change
        // Whole records: the key may be another one than before.
        for (stored in change.putDocs) {
            records[stored.id] = stored.toRecord()
            keys.remove(stored.id)
        }
        graves.putAll(change.addTombstones)
        for (id in change.deleteTombstones) graves.remove(id)
        for (e in change.addOutbox) {
            outbox += Pending(e.doc, e.env, stored = true, link = plan.links[OpRef(e.doc, e.env.id)])
        }
        for (ts in plan.stamps) clock.observe(ts)
        // A `POST` or flush still in flight may write its old record over the restored one: write them once more.
        for (stored in change.putDocs) markDirty(stored.id)
    }

    fun docStatus(id: String): DocStatus {
        val tomb = graves[id]
        if (tomb != null) return if (tomb == TombstoneKind.FORGOTTEN) DocStatus.REMOVED else DocStatus.GONE
        val rec = records[id]
        if (rec == null || rec.missing) return DocStatus.MISSING
        return when (rec.kind) {
            DocKind.LIST -> DocStatus.LIST
            DocKind.LABEL -> DocStatus.LABEL
            null -> DocStatus.LOADING
        }
    }

    /** Something of this device is not on the server yet: an op in the outbox or an own doc not created. */
    val hasUnsent: Boolean
        get() = outbox.isNotEmpty() || records.values.any { it.origin == Origin.OWN && !it.created }

    /** Returns once nothing is unsent. Without a connection that may be never, so the caller sets a limit. */
    suspend fun awaitSent() {
        while (hasUnsent) (sentSignal ?: CompletableDeferred<Unit>().also { sentSignal = it }).await()
    }

    /** False while a catch-up of the doc is under way or was cut off. */
    fun isCaughtUp(id: String): Boolean = id !in behind

    // ---- local changes ----

    /**
     * Stores a new or opened doc. Own docs are created on the server first (POST), others are subscribed.
     * Tombstones that `extra` deletes go from memory too, and come back if the commit fails.
     */
    suspend fun addDoc(rec: DocRecord, extra: Change = Change()) {
        check(!stopped) { "sync engine is stopped" }
        val before = records[rec.id]
        records[rec.id] = rec
        // A doc that a link brings back would otherwise still read as removed, and reconcile would skip it.
        val lifted = extra.deleteTombstones.mapNotNull { id -> graves.remove(id)?.let { id to it } }
        var saved = false
        try {
            store.commit(Change(putDocs = listOf(rec.toStored())) + extra)
            saved = true
        } finally {
            // Not stored: memory must not keep a record the database does not have.
            if (!saved) {
                if (records[rec.id] === rec) {
                    if (before != null) records[rec.id] = before else records.remove(rec.id)
                }
                // Unless something else has buried the doc meanwhile.
                for ((id, kind) in lifted) if (id !in graves) graves[id] = kind
            }
        }
        onChange(setOf(rec.id))
        enqueue {
            if (!ready || records[rec.id] !== rec) return@enqueue
            if (rec.created) {
                subscribeDocs(listOf(rec))
                pump()
            } else {
                createDocs()
            }
        }
        emitStatus()
    }

    /**
     * Applies local ops at once, stores them in the outbox (together with `extra`, in one commit) and sends them.
     * Encrypting comes first (it may throw for an invalid or too large op): nothing changes then.
     * When the commit fails, the ops stay and are sent all the same: an unsaved op is better than a lost one. With
     * `takeBack` (label docs, no `unlink`) they are removed again, for a caller that undoes its whole change.
     */
    suspend fun localOps(docId: String, ops: List<Op>, extra: Change = Change(), takeBack: Boolean = false) {
        check(!stopped) { "sync engine is stopped" }
        val run = Job()
        localRuns += run
        try {
            runLocalOps(docId, ops, extra, takeBack)
        } finally {
            localRuns -= run
            run.complete()
        }
    }

    private suspend fun runLocalOps(docId: String, ops: List<Op>, extra: Change, takeBack: Boolean) {
        val rec = checkNotNull(records[docId]) { "unknown document $docId" }
        check(!rec.full) { "document $docId is full" }
        val key = checkNotNull(keyFor(rec)) { "document $docId has no usable key" }
        val envs = ops.map { encryptOp(docId, key, it) }
        // Nothing suspends up to the commit, so no other change can interleave.
        val before = if (takeBack) rec.labelState?.unchanged() else null
        val rows = envs.mapIndexed { i, env ->
            rec.apply(env.id, ops[i])
            clock.observe(ops[i].ts)
            Pending(docId, env, stored = false, link = (ops[i] as? Link)?.list)
        }
        outbox += rows
        markDirty(docId)
        emitStatus()
        var saved = false
        try {
            store.commit(Change(addOutbox = rows.map { PendingOp(it.doc, it.env) }) + extra)
            saved = true
        } finally {
            if (saved || before == null) {
                // Sending an unsaved op beats losing it; it is only held back until the commit has settled.
                for (r in rows) r.stored = true
            } else {
                // Not sent yet: `stored` is still false.
                outbox.removeAll(rows.toSet())
                val own = outbox.filter { it.doc == docId }.mapTo(HashSet()) { it.env.id }
                if (rec.labelState?.takeBack(before, rows.mapTo(HashSet()) { it.env.id }, own) == true) refetch(rec)
                // The state may have been written meanwhile, with these ops.
                markDirty(docId)
                emitStatus()
            }
        }
        onChange(setOf(docId))
        pump()
        if (rec.kind == DocKind.LABEL) {
            // A local link or unlink changes which lists exist: check again, through the queue so the catch-up
            // gate applies.
            reconcileDue = true
            enqueue {
                val changed = LinkedHashSet<String>()
                maybeReconcile(changed)
                if (changed.isNotEmpty()) onChange(changed)
            }
        }
    }

    /** Fetches every op of the doc again. Queued, so that a message being processed cannot move lastSeq up after it. */
    private fun refetch(rec: DocRecord) = enqueue {
        if (records[rec.id] !== rec) return@enqueue
        rec.lastSeq = 0
        markDirty(rec.id)
        if (ready) subscribeDocs(listOf(rec))
    }

    /**
     * Deletes the record and unsubscribes. The outbox entries stay, so that a `drop` still goes out
     * (entries of docs without a record are sent as well).
     */
    suspend fun removeDoc(id: String, tombstone: TombstoneKind?) {
        val rec = records[id]
        if (rec != null) {
            dispose(rec, tombstone, LinkedHashSet(), keepOutbox = true)
        } else if (tombstone != null) {
            graves[id] = tombstone
            store.commit(Change(addTombstones = mapOf(id to tombstone)))
        }
        onChange(setOf(id))
        emitStatus()
    }

    /** A rank above every record, so a list that just arrived sits at the top of the overview (0 without records). */
    fun topRank(): Long = records.values.minOfOrNull { it.rank }?.let { it - 1 } ?: 0

    /**
     * Updates local fields (origin, labels, folder, rank, binUntil) of docs; server-driven state stays as it is.
     * When the commit fails, the fields are what they were before.
     */
    suspend fun updateDocs(recs: List<StoredDoc>, extra: Change = Change()) {
        val live = mutableListOf<DocRecord>()
        val changes = mutableListOf<Triple<DocRecord, LocalFields, LocalFields>>()
        for (r in recs) {
            val rec = records[r.id] ?: continue
            val before = rec.localFields()
            rec.origin = r.origin
            rec.labels = r.labels.toList()
            rec.folder = r.folder
            rec.rank = r.rank
            rec.binUntil = r.binUntil
            live += rec
            changes += Triple(rec, before, rec.localFields())
        }
        val ids = live.mapTo(LinkedHashSet()) { it.id }
        var saved = false
        try {
            store.commit(Change(putDocs = live.map { it.toStored() }) + extra)
            saved = true
        } finally {
            if (!saved) {
                for ((rec, before, after) in changes) {
                    rec.takeBack(before, after)
                    // The whole record may have been written meanwhile, with the values that failed.
                    markDirty(rec.id)
                }
                if (ids.isNotEmpty()) onChange(ids)
            }
        }
        if (ids.isNotEmpty()) onChange(ids)
    }

    /** Commits local-only data (folders, labels, settings) that does not touch docs or the outbox. */
    suspend fun commitLocal(change: Change) {
        store.commit(change)
    }

    /** Skips a pending reconnect wait, or checks that an open socket still works. See [Connection.nudge]. */
    fun nudge() {
        conn.nudge()
    }

    // ---- connection ----

    private fun handleOpen() {
        resetSending()
        catchingUp.clear()
        ready = true
        subscribeDocs(records.values.filter { it.created && !it.missing })
        scheduleMissing()
        createDocs()
        pump()
    }

    /** Runs right away when a socket that was open drops, so status and sending state never lag behind the queue. */
    private fun handleClose() {
        gen++
        ready = false
        resetSending()
        emitStatus()
        enqueue { catchingUp.clear() }
    }

    /** Subscribes docs from their lastSeq and marks them as catching up. */
    private fun subscribeDocs(recs: List<DocRecord>) {
        for (r in recs) {
            catchingUp += r.id
            behind += r.id
        }
        for (part in recs.chunked(MAX_SUBSCRIBE)) {
            conn.send(ClientMessage.Subscribe(part.map { it.id to it.lastSeq }))
        }
    }

    // ---- receiving ----

    private fun enqueue(task: suspend () -> Unit) {
        inbox.trySend(task)
    }

    private suspend fun handle(msg: ServerMessage) {
        when (msg) {
            is ServerMessage.Ops -> receive(msg.doc, msg.ops, msg.head)
            is ServerMessage.LiveOp -> receive(msg.doc, listOf(Sequenced(msg.seq, msg.op)), null)
            is ServerMessage.Ack -> onAck(msg.doc, msg.id, msg.seq)
            is ServerMessage.Error -> onError(msg.doc, msg.code)
            ServerMessage.Pong, ServerMessage.Presence -> Unit
        }
    }

    /**
     * An ack moves lastSeq only for a doc that is not catching up. Once caught up, the server has sent all older
     * foreign ops before the ack on this socket. During catch-up the page still to come contains our own op anyway,
     * and jumping ahead would skip foreign ops with a smaller seq for good.
     */
    private suspend fun onAck(doc: String, id: String, seq: Long) {
        val rec = records[doc]
        if (rec != null && doc !in catchingUp && seq > rec.lastSeq) {
            rec.lastSeq = seq
            markDirty(doc)
        }
        val i = outbox.indexOfFirst { it.doc == doc && it.env.id == id }
        if (i < 0) return
        outbox.removeAt(i)
        sent.remove(id)
        store.commit(Change(removeOutbox = listOf(OpRef(doc, id))))
    }

    private suspend fun onError(doc: String?, code: ErrorCode) {
        log.warning("server error ${code.name.lowercase()}${if (doc != null) " (doc $doc)" else ""}")
        if (code == ErrorCode.RATE_LIMITED) {
            paused = true
            pumpJob?.cancel()
            pumpJob = null
            if (rateJob == null) {
                rateJob = scope.launch {
                    delay(RATE_LIMIT_WAIT_MS)
                    rateJob = null
                    paused = false
                    sent.clear() // unacked ops may have been dropped by the server: send them all again
                    pump()
                }
            }
            return
        }
        if (doc == null) return
        val rec = records[doc]
        val changed = LinkedHashSet<String>()
        if (code == ErrorCode.TOO_LARGE) {
            // Only a full doc can cause this: its pending ops can never be accepted.
            dropOutbox(doc)
            if (rec != null) rec.full = true
            store.commit(Change(putDocs = listOfNotNull(rec?.toStored()), clearOutbox = listOf(doc)))
            if (rec != null) changed += doc
        } else if (code == ErrorCode.NOT_FOUND) {
            // The answer to the subscribe is this error, so the doc is done catching up
            // (it must not block the label gate).
            catchingUp.remove(doc)
            behind.remove(doc)
            if (rec == null) {
                dropOutbox(doc)
                store.commit(Change(clearOutbox = listOf(doc)))
            } else if (rec.origin == Origin.OWN) {
                // The server does not have our doc (e.g. creation was rate limited earlier):
                // create it again and resend.
                rec.created = false
                rec.lastSeq = 0
                for (e in outbox) if (e.doc == doc) sent.remove(e.env.id)
                markDirty(doc)
                createDocs()
            } else {
                rec.missing = true
                markDirty(doc)
                scheduleMissing()
            }
            changed += doc
            maybeReconcile(changed)
        }
        if (changed.isNotEmpty()) onChange(changed)
    }

    /** Forgets the outbox entries of a doc in memory (the caller clears them in the store). */
    private fun dropOutbox(doc: String) {
        for (e in outbox) if (e.doc == doc) sent.remove(e.env.id)
        outbox.removeAll { it.doc == doc }
    }

    private suspend fun receive(docId: String, ops: List<Sequenced>, head: Long?) {
        val rec = records[docId] ?: return
        if (rec.missing) {
            // The server knows the doc now.
            rec.missing = false
            markDirty(docId)
        }
        val key = keyFor(rec)
        val changed = LinkedHashSet<String>()
        for (e in ops) {
            val plain = key?.let { decryptOp(docId, it, e.env) }
            if (plain != null) {
                rec.apply(plain.opId, plain.op)
                clock.observe(plain.op.ts)
                changed += docId
            } else {
                log.warning("undecryptable op skipped (doc $docId, seq ${e.seq})")
            }
            // Skipped ops advance lastSeq too, so they are not fetched again forever.
            if (e.seq > rec.lastSeq) rec.lastSeq = e.seq
            markDirty(docId)
        }
        val label = rec.kind == DocKind.LABEL
        if (head != null) {
            val last = ops.lastOrNull()
            if (last == null || last.seq >= head) {
                if (catchingUp.remove(docId) && label) reconcileDue = true
                // Also without new ops: whoever waits for this label to be complete has to hear of it.
                if (behind.remove(docId) && label) changed += docId
            }
        }
        if (label && changed.isNotEmpty()) reconcileDue = true
        if (rec.isDropped()) dispose(rec, TombstoneKind.DROPPED, changed, keepOutbox = false)
        maybeReconcile(changed)
        if (changed.isNotEmpty()) onChange(changed)
    }

    /** Runs only when no label doc is catching up: a half-read label would add and remove the wrong lists. */
    private suspend fun maybeReconcile(changed: MutableSet<String>) {
        if (!reconcileDue) return
        if (catchingUp.any { records[it]?.kind == DocKind.LABEL }) return
        // Offline after a restore the labels pass the gate above without having caught up.
        if (ready) removalsHeld = false
        // Still due while removals are held, so a later run does them.
        reconcileDue = removalsHeld
        val (add, remove) = reconcile(records.values) { it in graves }
        val putDocs = mutableListOf<StoredDoc>()
        for (a in add) {
            val rec = newDocRecord(a.docId, a.key, Origin.LABEL, null, topRank())
            records[a.docId] = rec
            catchingUp += a.docId
            behind += a.docId
            putDocs += rec.toStored()
            changed += a.docId
        }
        if (putDocs.isNotEmpty()) {
            store.commit(Change(putDocs = putDocs))
            for (part in add.chunked(MAX_SUBSCRIBE)) {
                conn.send(ClientMessage.Subscribe(part.map { it.docId to 0L }))
            }
        }
        for (id in if (removalsHeld) emptyList() else remove) {
            // The list disappears locally (spec), but unsent edits stay in the outbox: pump sends entries of docs
            // without a record, so e.g. an offline edit still reaches the other members. Acks remove them.
            // A binned list that leaves its last label is forgotten (tombstone kind FORGOTTEN): it leaves the bin too.
            val rec = records[id] ?: continue
            dispose(rec, if (rec.binUntil != null) TombstoneKind.FORGOTTEN else null, changed, keepOutbox = true)
        }
    }

    /**
     * Deletes the record and its local data at once and stops its subscription; `tombstone` also leaves a tombstone.
     * `keepOutbox` leaves the doc's outbox entries so that they (e.g. a `drop`) are still sent.
     */
    private suspend fun dispose(
        rec: DocRecord,
        tombstone: TombstoneKind?,
        changed: MutableSet<String>,
        keepOutbox: Boolean,
    ) {
        val id = rec.id
        records.remove(id)
        keys.remove(id)
        pending.remove(id)
        catchingUp.remove(id)
        behind.remove(id)
        if (tombstone != null) graves[id] = tombstone
        changed += id
        // An own doc the server never had: nothing to tell it, so its queued ops go too.
        val clear = !keepOutbox || !rec.created
        if (clear) dropOutbox(id)
        // A link that waited for this list to be created can go now.
        if (!rec.created) pump()
        conn.send(ClientMessage.Unsubscribe(listOf(id)))
        store.commit(
            Change(
                deleteDocs = listOf(id),
                clearOutbox = if (clear) listOf(id) else emptyList(),
                addTombstones = if (tombstone != null) mapOf(id to tombstone) else emptyMap(),
            ),
        )
    }

    /** Null for a malformed key. */
    private fun keyFor(rec: DocRecord): DocKey? {
        if (rec.id !in keys) keys[rec.id] = DocKey.import(rec.key)
        return keys[rec.id]
    }

    // ---- sending ----

    private fun resetSending() {
        sent.clear()
        paused = false
        pumpJob?.cancel()
        rateJob?.cancel()
        pumpJob = null
        rateJob = null
    }

    /** Sends outbox entries in FIFO order until the pacer runs dry; then waits for the next token. */
    private fun pump() {
        if (!ready || paused || !conn.isOpen) return
        pumpJob?.cancel()
        pumpJob = null
        for (e in outbox) {
            if (!e.stored || e.env.id in sent) continue
            val rec = records[e.doc]
            if (rec != null && (!rec.created || rec.full)) continue
            // Others would subscribe a list the server does not have yet, and try again only much later. The link may
            // be overtaken by later ops of its label: they merge in any order.
            if (records[e.link]?.created == false) continue
            if (!pacer.take()) {
                val wait = pacer.waitMs()
                pumpJob = scope.launch {
                    delay(wait)
                    pumpJob = null
                    pump()
                }
                return
            }
            if (!conn.send(ClientMessage.SendOp(e.doc, e.env))) return
            sent += e.env.id
        }
    }

    /** Creates own docs on the server one after another; ops of a doc wait until it exists. */
    private fun createDocs() {
        if (creating) return
        creating = true
        scope.launch {
            // Refused by the server in this run: passed over, so that the docs after them are still created.
            val refused = HashSet<String>()
            var failed = false
            try {
                while (ready && phase == Phase.STARTED) {
                    val rec = records.values.firstOrNull {
                        it.origin == Origin.OWN && !it.created && it.id !in refused
                    } ?: break
                    val attempt = gen
                    val status = post(rec.id)
                    if (phase != Phase.STARTED) break
                    if (status != 201 && status != 409) {
                        log.warning("doc creation failed (doc ${rec.id}, ${status ?: "network"})")
                        // The request belongs to a connection that is gone: its failure says nothing about this one,
                        // and the open handler of this one found us busy.
                        if (attempt != gen) continue
                        failed = true
                        // No answer, or the rate limit of this address: the next doc would fare no better.
                        if (status == null || status == 429) break
                        refused += rec.id
                        continue
                    }
                    if (records[rec.id] !== rec) continue
                    rec.created = true
                    try {
                        store.commit(Change(putDocs = listOf(rec.toStored())))
                    } catch (_: Exception) {
                        ensureActive()
                        log.warning("could not save created doc ${rec.id}")
                        markDirty(rec.id)
                    }
                    // In the queue, so catchingUp and the socket state are seen in arrival order.
                    enqueue {
                        if (!ready || records[rec.id] !== rec) return@enqueue
                        // From 0, whatever the record says by now: the doc is new on the server.
                        catchingUp += rec.id
                        conn.send(ClientMessage.Subscribe(listOf(rec.id to 0L)))
                        pump()
                    }
                }
            } finally {
                creating = false
            }
            // Only now: a timer that fires while the run is still busy does nothing.
            if (failed) scheduleCreateRetry()
        }
    }

    /** The status of the `POST` that creates a doc; null when there was no response. */
    private suspend fun post(id: String): Int? = try {
        transport.post("${apiUrl.trimEnd('/')}/api/docs/$id")
    } catch (_: Exception) {
        // A request timeout may come as a cancellation too.
        currentCoroutineContext().ensureActive()
        null
    }

    private fun scheduleCreateRetry() {
        // While offline none is needed: the next open handler creates the docs.
        if (createJob != null || !online) return
        createJob = scope.launch {
            delay(CREATE_RETRY_MS)
            createJob = null
            createDocs()
        }
    }

    /** Foreign docs the server did not know are subscribed again later (the creator may have been offline). */
    private fun scheduleMissing() {
        if (missingJob != null || !online) return
        if (records.values.none { it.missing }) return
        missingJob = scope.launch {
            delay(MISSING_RETRY_MS)
            missingJob = null
            val scheduled = gen
            enqueue {
                if (scheduled != gen || !ready) {
                    scheduleMissing()
                } else {
                    // `missing` stays set until the server answers with ops; not_found sets the next retry.
                    subscribeDocs(records.values.filter { it.missing })
                }
            }
        }
    }

    // ---- status ----

    private fun emitStatus() {
        // Everything that can send or drop the last unsent thing ends up here.
        if (sentSignal != null && !hasUnsent) {
            sentSignal?.complete(Unit)
            sentSignal = null
        }
        var s = SyncStatus.OFFLINE
        if (phase == Phase.STARTED && ready && conn.isOpen) {
            s = if (catchingUp.isNotEmpty() || hasUnsent) SyncStatus.SYNCING else SyncStatus.SYNCED
        }
        if (s == lastStatus) return
        lastStatus = s
        // Called from public methods and socket handlers too: a throwing callback must not break them.
        try {
            onStatus(s)
        } catch (_: Exception) {
            log.warning("status callback failed")
        }
    }

    // ---- persistence ----

    /** Has [flush] write the record again. */
    fun markDirty(id: String) {
        pending += id
        scheduleFlush()
    }

    private fun scheduleFlush() {
        if (flushJob != null || stopped) return
        flushJob = scope.launch {
            delay(STATE_FLUSH_MS)
            flushJob = null
            flush()
        }
    }
}
