// Port of apps/web/test/sync-receive.test.ts. Socket callbacks are queued in the engine's scope: flush() waits for
// them, otherwise a test runs the scheduler before it looks at their effect.
package foo.tomu.core.sync

import foo.tomu.core.FakeSocket
import foo.tomu.core.FakeTransport
import foo.tomu.core.MemoryStore
import foo.tomu.core.encrypted
import foo.tomu.core.id22
import foo.tomu.core.key43
import foo.tomu.core.labelDoc
import foo.tomu.core.listDoc
import foo.tomu.core.log
import foo.tomu.core.op
import foo.tomu.core.protocol.ClientMessage
import foo.tomu.core.protocol.Envelope
import foo.tomu.core.protocol.Op
import foo.tomu.core.protocol.Sequenced
import foo.tomu.core.store.Change
import foo.tomu.core.store.Origin
import foo.tomu.core.store.PendingOp
import foo.tomu.core.store.StoredDoc
import foo.tomu.core.store.TombstoneKind
import java.util.logging.Handler
import java.util.logging.LogRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private val D = id22("doc")
private val K = key43("kd")
private val A = id22("labelA")
private val KA = key43("ka")
private val L = id22("listL")
private val KL = key43("kl")
private val L1 = id22("list1")
private val K1 = key43("k1")
private val L2 = id22("list2")
private val K2 = key43("k2")
private val o1 = id22("o1")
private val o2 = id22("o2")
private val o3 = id22("o3")
private val o4 = id22("o4")
private val o5 = id22("o5")

private fun init(kind: String) = op("init", "kind" to kind)
private fun title(text: String, ts: Long = 2) = op("title", "text" to text, ts = ts)
private fun link(list: String, key: String, ts: Long = 5) = op("link", "list" to list, "key" to key, ts = ts)
private fun unlink(list: String, seen: String, ts: Long = 9) =
    op("unlink", "list" to list, "seen" to listOf(seen), ts = ts)

// ---- server messages ----

private fun json(env: Envelope): JsonObject = Json.encodeToJsonElement(Envelope.serializer(), env).jsonObject

internal fun ops(doc: String, ops: List<Sequenced>, head: Long): String = buildJsonObject {
    put("type", "ops")
    put("doc", doc)
    putJsonArray("ops") {
        for (e in ops) {
            addJsonObject {
                put("seq", e.seq)
                for ((name, value) in json(e.env)) put(name, value)
            }
        }
    }
    put("head", head)
}.toString()

internal fun nothing(doc: String, head: Long = 0): String = ops(doc, emptyList(), head)

internal fun live(doc: String, key: String, opId: String, o: Op, seq: Long): String = buildJsonObject {
    put("type", "op")
    put("doc", doc)
    put("seq", seq)
    put("op", json(encrypted(doc, key, listOf(opId to o), seq).single().env))
}.toString()

internal fun ack(doc: String, id: String, seq: Long): String = buildJsonObject {
    put("type", "ack")
    put("doc", doc)
    put("id", id)
    put("seq", seq)
}.toString()

internal fun serverError(code: String, doc: String): String = buildJsonObject {
    put("type", "error")
    put("doc", doc)
    put("code", code)
    put("message", "m")
}.toString()

// ---- harness (port of startEngine in apps/web/test/helpers.ts) ----

internal class Harness(
    val engine: SyncEngine,
    val store: MemoryStore,
    val transport: FakeTransport,
    val changes: MutableList<List<String>>,
) {
    fun ws(): FakeSocket = transport.last()

    suspend fun stored(id: String): StoredDoc? = store.load().docs.find { it.id == id }
}

/** Fresh (or given) store, engine started and online on a fake socket that is opened right away (`autoOpen`). */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun TestScope.startEngine(
    docs: List<DocRecord> = emptyList(),
    store: MemoryStore = MemoryStore(),
    backoff: Backoff = Backoff(),
    now: () -> Long = { currentTime },
    online: Boolean = true,
    autoOpen: Boolean = true,
    onStatus: (SyncStatus) -> Unit = {},
): Harness {
    if (docs.isNotEmpty()) store.commit(Change(putDocs = docs.map { it.toStored() }))
    val transport = FakeTransport()
    val changes = mutableListOf<List<String>>()
    val engine = SyncEngine(
        store = store,
        snapshot = store.load(),
        apiUrl = "http://example.test",
        transport = transport,
        scope = backgroundScope,
        now = now,
        backoff = backoff,
        onChange = { changes += it.toList() },
        onStatus = onStatus,
    )
    engine.start()
    if (online) {
        engine.goOnline()
        if (autoOpen) {
            transport.last().open()
            engine.flush() // lets the queued open handler subscribe
        }
    }
    return Harness(engine, store, transport, changes)
}

/** Like vi.advanceTimersByTime: also runs what is due exactly at the end. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun TestScope.advance(ms: Long) {
    advanceTimeBy(ms)
    runCurrent()
}

/**
 * Stops the engine's message queue: handling this error waits for its commit until the returned gate is completed.
 * What the socket delivers meanwhile stays queued.
 */
internal fun Harness.holdQueue(): CompletableDeferred<Unit> {
    val gate = CompletableDeferred<Unit>()
    store.gate = gate
    ws().receive(serverError("not_found", id22("unknown")))
    return gate
}

private fun Harness.subs(): List<ClientMessage.Subscribe> = ws().sent.filterIsInstance<ClientMessage.Subscribe>()

private fun subscribe(doc: String, since: Long) = ClientMessage.Subscribe(listOf(doc to since))

@OptIn(ExperimentalCoroutinesApi::class)
class SyncReceiveTest {
    private val warnings = mutableListOf<String>()
    private val capture = object : Handler() {
        override fun publish(record: LogRecord) {
            warnings += record.message
        }

        override fun flush() = Unit

        override fun close() = Unit
    }

    @Before
    fun captureLog() {
        log.addHandler(capture)
        log.useParentHandlers = false
    }

    @After
    fun releaseLog() {
        log.removeHandler(capture)
        log.useParentHandlers = true
    }

    @Test
    fun `subscribes all known docs with their lastSeq, in chunks of 500`() = runTest {
        val docs = List(1200) { i -> listDoc(id22("d$i")).also { it.lastSeq = i.toLong() } }
        val h = startEngine(docs)
        val s = h.subs()
        assertEquals(listOf(500, 500, 200), s.map { it.docs.size })
        assertTrue((id22("d3") to 3L) in s.flatMap { it.docs })
    }

    @Test
    fun `own docs not yet created are not subscribed`() = runTest {
        val h = startEngine(listOf(listDoc(D).also { it.created = false }, listDoc(L)))
        assertEquals(listOf(L to 0L), h.subs().flatMap { it.docs })
    }

    @Test
    fun `catch-up page is decrypted, applied, and state + lastSeq persist together`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)))
        h.ws().receive(ops(D, encrypted(D, K, listOf(o1 to init("list"), o2 to title("Einkauf"))), 2))
        h.engine.flush()
        val rec = h.stored(D)!!
        assertEquals(2L, rec.lastSeq)
        assertEquals("Einkauf", rec.toRecord().listState!!.title)
    }

    @Test
    fun `undecryptable op is skipped, lastSeq still advances`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)))
        h.ws().receive(ops(D, encrypted(D, key43("wrong"), listOf(o1 to title("x"))), 1))
        h.engine.flush()
        val rec = h.stored(D)!!
        assertEquals(1L, rec.lastSeq)
        assertEquals(listDoc(D).toStored().state, rec.state)
        assertTrue(warnings.any { D in it })
    }

    @Test
    fun `live op is applied and advances lastSeq`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)))
        h.ws().receive(nothing(D))
        h.ws().receive(live(D, K, o1, title("Live"), 1))
        h.engine.flush()
        val rec = h.engine.docs.getValue(D)
        assertEquals(1L, rec.lastSeq)
        assertEquals("Live", rec.listState!!.title)
        assertEquals(listOf(D), h.changes.last())
    }

    @Test
    fun `ack during catch-up does not move lastSeq`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)))
        val all = encrypted(
            D,
            K,
            listOf(
                o1 to init("list"),
                o2 to title("a"),
                o3 to title("b", 3),
                o4 to title("c", 4),
                o5 to title("d", 5),
            ),
        )
        h.ws().receive(ops(D, all.take(2), 5))
        h.ws().receive(ack(D, id22("own1"), 6))
        h.engine.flush()
        assertEquals(2L, h.engine.docs.getValue(D).lastSeq)
        h.ws().receive(ops(D, all.drop(2), 5))
        h.ws().receive(ack(D, id22("own2"), 7))
        h.engine.flush()
        assertEquals(7L, h.engine.docs.getValue(D).lastSeq)
    }

    @Test
    fun `remote ts is observed by the clock`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)), now = { 1000 })
        h.ws().receive(ops(D, encrypted(D, K, listOf(o1 to title("x", 6000))), 1))
        h.engine.flush()
        assertEquals(6001L, h.engine.clock.next().ts)
    }

    @Test
    fun `label link adds the unknown list as origin label and subscribes it from 0`() = runTest {
        val h = startEngine(listOf(labelDoc(A, emptyList(), Origin.LINK, KA)))
        h.ws().receive(ops(A, encrypted(A, KA, listOf(o1 to init("label"), o2 to link(L, KL))), 2))
        h.engine.flush()
        val rec = h.engine.docs.getValue(L)
        assertEquals(Origin.LABEL, rec.origin)
        assertEquals(KL, rec.key)
        assertNull(rec.kind)
        assertEquals(subscribe(L, 0), h.ws().sent.last())
    }

    @Test
    fun `lists that arrive through a label get ranks above every known record, one after the other`() = runTest {
        val own = listDoc(D).also { it.rank = 4 }
        val h = startEngine(listOf(labelDoc(A, emptyList(), Origin.LINK, KA), own))
        val page = encrypted(A, KA, listOf(o1 to init("label"), o2 to link(L1, K1, 2), o3 to link(L2, K2, 3)))
        h.ws().receive(ops(A, page, 3))
        h.engine.flush()
        // The label record has rank 0, so the first arrival gets -1 and the next one -2.
        assertEquals(listOf(-2L, -1L), listOf(L1, L2).map { h.engine.docs.getValue(it).rank }.sorted())
        assertEquals(-3L, h.engine.topRank())
    }

    @Test
    fun `reconcile waits until every label doc is caught up`() = runTest {
        val h = startEngine(listOf(labelDoc(A, emptyList(), Origin.LINK, KA)))
        val sentBefore = h.ws().sent.size
        val all = encrypted(A, KA, listOf(o1 to init("label"), o2 to link(L1, K1, 2), o3 to unlink(L1, o2, 3)))
        h.ws().receive(ops(A, all.take(2), 3))
        h.engine.flush()
        assertFalse(L1 in h.engine.docs)
        h.ws().receive(ops(A, all.drop(2), 3))
        h.engine.flush()
        assertFalse(L1 in h.engine.docs)
        assertEquals(emptyList<ClientMessage>(), h.ws().sent.drop(sentBefore))
    }

    @Test
    fun `reconcile also runs when the last label doc finishes catching up`() = runTest {
        val h = startEngine(listOf(labelDoc(A, listOf(L to KL), Origin.LINK, KA)))
        h.ws().receive(nothing(A))
        h.engine.flush()
        assertTrue(L in h.engine.docs)
    }

    @Test
    fun `unlink removes a label-only list and unsubscribes it own lists stay`() = runTest {
        val a = labelDoc(A, listOf(L1 to K1, L2 to K2), Origin.LINK, KA)
        val h = startEngine(listOf(a, listDoc(L1, Origin.LABEL, K1), listDoc(L2, Origin.OWN, K2)))
        h.ws().receive(nothing(A))
        h.ws().receive(nothing(L1))
        h.ws().receive(nothing(L2))
        h.ws().receive(live(A, KA, o1, unlink(L1, id22("link0")), 1))
        h.ws().receive(live(A, KA, o2, unlink(L2, id22("link1")), 2))
        h.engine.flush()
        assertFalse(L1 in h.engine.docs)
        assertTrue(L2 in h.engine.docs)
        assertEquals(setOf(A, L2), h.store.load().docs.map { it.id }.toSet())
        assertTrue(ClientMessage.Unsubscribe(listOf(L1)) in h.ws().sent)
    }

    @Test
    fun `updateDocs sets and clears binUntil`() = runTest {
        val rec = listDoc(D)
        val h = startEngine(listOf(rec))
        h.engine.updateDocs(listOf(rec.toStored().copy(binUntil = 5)))
        assertEquals(5L, h.engine.docs.getValue(D).binUntil)
        assertEquals(5L, h.stored(D)!!.binUntil)
        h.engine.updateDocs(listOf(rec.toStored()))
        assertNull(h.engine.docs.getValue(D).binUntil)
        assertNull(h.stored(D)!!.binUntil)
    }

    @Test
    fun `a binned label-only list that leaves its last label is removed with a forgotten tombstone`() = runTest {
        val binned = listDoc(L, Origin.LABEL, KL).also { it.binUntil = 1 }
        val h = startEngine(listOf(labelDoc(A, listOf(L to KL), Origin.LINK, KA), binned))
        h.ws().receive(nothing(A))
        h.ws().receive(nothing(L))
        h.ws().receive(live(A, KA, o1, unlink(L, id22("link0")), 1))
        h.engine.flush()
        assertFalse(L in h.engine.docs)
        assertEquals(TombstoneKind.FORGOTTEN, h.engine.tombstones[L])
        assertEquals(TombstoneKind.FORGOTTEN, h.store.load().tombstones[L])
    }

    @Test
    fun `a label-only list that is not binned is still removed without a tombstone`() = runTest {
        val h = startEngine(listOf(labelDoc(A, listOf(L to KL), Origin.LINK, KA), listDoc(L, Origin.LABEL, KL)))
        h.ws().receive(nothing(A))
        h.ws().receive(nothing(L))
        h.ws().receive(live(A, KA, o1, unlink(L, id22("link0")), 1))
        h.engine.flush()
        assertFalse(L in h.engine.docs)
        assertFalse(L in h.engine.tombstones)
        assertFalse(L in h.store.load().tombstones)
    }

    @Test
    fun `a binned list dropped by someone else is gone with a dropped tombstone`() = runTest {
        val h = startEngine(listOf(listDoc(L, Origin.OWN, KL).also { it.binUntil = 1 }))
        h.ws().receive(ops(L, encrypted(L, KL, listOf(o1 to init("list"), o2 to op("drop", ts = 3))), 2))
        h.engine.flush()
        assertFalse(L in h.engine.docs)
        assertEquals(TombstoneKind.DROPPED, h.engine.tombstones[L])
        assertEquals(TombstoneKind.DROPPED, h.store.load().tombstones[L])
    }

    @Test
    fun `drop removes the list, tombstones it, and a later link does not bring it back`() = runTest {
        val h = startEngine(listOf(labelDoc(A, listOf(L to KL), Origin.LINK, KA), listDoc(L, Origin.LABEL, KL)))
        // The label doc is still catching up: a drop is applied anyway.
        h.ws().receive(ops(L, encrypted(L, KL, listOf(o1 to init("list"), o2 to op("drop", ts = 3))), 2))
        h.engine.flush()
        assertFalse(L in h.engine.docs)
        assertEquals(DocStatus.GONE, h.engine.docStatus(L))
        assertTrue(ClientMessage.Unsubscribe(listOf(L)) in h.ws().sent)
        assertTrue(L in h.store.load().tombstones)
        h.ws().receive(nothing(A))
        h.ws().receive(live(A, KA, o3, link(L, KL, 9), 1))
        h.engine.flush()
        assertFalse(L in h.engine.docs)
        assertEquals(listOf(A), h.store.load().docs.map { it.id })
    }

    @Test
    fun `reconnect resubscribes with the stored lastSeq`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)), backoff = Backoff(1, 1))
        val page = encrypted(D, K, listOf(o1 to init("list"), o2 to title("a"), o3 to title("b", 3)))
        h.ws().receive(ops(D, page, 3))
        h.engine.flush()
        val first = h.ws()
        first.drop()
        advance(2)
        assertNotSame(first, h.ws())
        h.ws().open()
        h.engine.flush()
        assertEquals(listOf(subscribe(D, 3)), h.subs())
    }

    @Test
    fun `restart resumes from the persisted lastSeq`() = runTest {
        val a = startEngine(listOf(listDoc(D, Origin.LINK, K)))
        val page = encrypted(D, K, listOf(o1 to init("list"), o2 to title("a"), o3 to title("b", 3)))
        a.ws().receive(ops(D, page, 3))
        a.engine.flush()
        a.engine.stop()
        val b = startEngine(store = a.store.reopen())
        assertEquals(listOf(subscribe(D, 3)), b.subs())
    }

    @Test
    fun `docStatus reports loading, list, label, missing and gone`() = runTest {
        val first = startEngine(
            listOf(
                newDocRecord(D, K, Origin.LINK, null),
                listDoc(L, Origin.LINK),
                labelDoc(A, emptyList(), Origin.LINK),
                listDoc(L1, Origin.LINK).also { it.missing = true },
            ),
        )
        first.store.commit(Change(addTombstones = mapOf(L2 to TombstoneKind.DROPPED)))
        val e = startEngine(store = first.store.reopen()).engine
        assertEquals(DocStatus.LOADING, e.docStatus(D))
        assertEquals(DocStatus.LIST, e.docStatus(L))
        assertEquals(DocStatus.LABEL, e.docStatus(A))
        assertEquals(DocStatus.MISSING, e.docStatus(L1))
        assertEquals(DocStatus.MISSING, e.docStatus(id22("unknown")))
        assertEquals(DocStatus.GONE, e.docStatus(L2))
    }

    // A page and an ack that are still queued when the caller goes on.
    private fun TestScope.pageThenAck(h: Harness): CompletableDeferred<Unit> {
        val all = encrypted(
            D,
            K,
            listOf(
                o1 to init("list"),
                o2 to title("a"),
                o3 to title("b", 3),
                o4 to title("c", 4),
                o5 to title("d", 5),
            ),
        )
        val gate = h.holdQueue()
        h.ws().receive(ops(D, all.take(2), 5))
        h.ws().receive(ack(D, id22("own1"), 6))
        runCurrent()
        assertEquals(0L, h.engine.docs.getValue(D).lastSeq)
        return gate
    }

    @Test
    fun `socket drop right after page and ack does not let the ack move lastSeq`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)), backoff = Backoff(1, 1))
        val gate = pageThenAck(h)
        val first = h.ws()
        first.drop()
        runCurrent()
        gate.complete(Unit)
        h.engine.flush()
        assertEquals(2L, h.engine.docs.getValue(D).lastSeq)
        advance(2)
        assertNotSame(first, h.ws())
        h.ws().open()
        h.engine.flush()
        assertEquals(listOf(subscribe(D, 2)), h.subs())
    }

    @Test
    fun `stop right after page and ack persists lastSeq 2`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)))
        val gate = pageThenAck(h)
        val stopping = launch { h.engine.stop() }
        runCurrent()
        gate.complete(Unit)
        stopping.join()
        assertEquals(2L, h.stored(D)!!.lastSeq)
    }

    @Test
    fun `old-socket page queued when the new socket opens does not leave the new catch-up`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)), backoff = Backoff(1, 1))
        val first = h.ws()
        val gate = h.holdQueue()
        // Page would finish catch-up (last seq >= head), but is still queued when the socket changes.
        first.receive(ops(D, encrypted(D, K, listOf(o1 to init("list"), o2 to title("a"))), 2))
        first.drop()
        advance(2)
        assertNotSame(first, h.ws())
        h.ws().open()
        h.ws().receive(ack(D, id22("own1"), 9))
        runCurrent()
        assertEquals(0L, h.engine.docs.getValue(D).lastSeq)
        gate.complete(Unit)
        h.engine.flush()
        assertEquals(2L, h.engine.docs.getValue(D).lastSeq)
    }

    @Test
    fun `a throwing onStatus does not stall the message queue`() = runTest {
        var armed = false
        var threw = false
        val h = startEngine(
            listOf(listDoc(D, Origin.LINK, K)),
            onStatus = {
                if (armed && !threw) {
                    threw = true
                    error("boom")
                }
            },
        )
        armed = true
        h.ws().receive(ops(D, encrypted(D, K, listOf(o1 to init("list"), o2 to title("a"))), 2))
        h.ws().receive(live(D, K, o3, title("b", 3), 3))
        h.engine.flush()
        assertEquals("b", h.engine.docs.getValue(D).listState!!.title)
        assertTrue(threw)
    }

    @Test
    fun `a throwing onStatus does not escape a socket close handler`() = runTest {
        var armed = false
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)), onStatus = { if (armed) error("boom") })
        armed = true
        h.ws().drop()
        runCurrent() // emits "offline" right in the close handler
        assertTrue("status callback failed" in warnings)
        // The close handler went on: the reconnect is scheduled.
        advance(1_300)
        assertEquals(2, h.transport.sockets.size)
    }

    // ---- beyond the web file ----

    @Test
    fun `goOffline writes pending state and goOnline resumes from it`() = runTest {
        val statuses = mutableListOf<SyncStatus>()
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)), onStatus = { statuses += it })
        h.ws().receive(ops(D, encrypted(D, K, listOf(o1 to init("list"), o2 to title("a"))), 2))
        val first = h.ws()
        runCurrent()
        assertEquals(0L, h.stored(D)!!.lastSeq) // not written yet
        h.engine.goOffline()
        assertEquals(2L, h.stored(D)!!.lastSeq)
        assertEquals(SyncStatus.OFFLINE, statuses.last())
        assertTrue(first.closed)
        advance(60_000)
        assertEquals(1, h.transport.sockets.size)
        h.engine.goOnline()
        h.engine.goOnline()
        assertEquals(2, h.transport.sockets.size)
        h.ws().open()
        h.engine.flush()
        assertEquals(listOf(subscribe(D, 2)), h.subs())
        h.ws().receive(nothing(D, 2))
        h.engine.flush()
        assertEquals(SyncStatus.SYNCED, statuses.last())
    }

    @Test
    fun `goOnline after goOffline starts the backoff anew`() = runTest {
        val h = startEngine()
        repeat(3) {
            h.ws().drop()
            advance(12_000)
        }
        h.ws().drop()
        runCurrent()
        h.engine.goOffline()
        h.engine.goOnline()
        val count = h.transport.sockets.size
        h.ws().drop()
        advance(1_300)
        assertEquals(count + 1, h.transport.sockets.size)
    }

    @Test
    fun `stop is final`() = runTest {
        val h = startEngine()
        h.engine.stop()
        h.engine.goOnline()
        h.engine.start()
        h.engine.goOnline()
        assertEquals(1, h.transport.sockets.size)
    }

    @Test
    fun `the open handler of a dead socket is skipped`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)), backoff = Backoff(1, 1))
        val gate = h.holdQueue()
        h.ws().drop()
        advance(2)
        h.ws().open() // its handler waits in the queue
        runCurrent()
        h.ws().drop()
        advance(2)
        h.ws().open()
        runCurrent()
        assertEquals(3, h.transport.sockets.size)
        gate.complete(Unit)
        h.engine.flush()
        assertEquals(listOf(subscribe(D, 0)), h.subs())
    }

    @Test
    fun `start applies the stored outbox and finishes a drop that was cut off`() = runTest {
        val store = MemoryStore()
        val edit = encrypted(D, K, listOf(o1 to title("Milch"))).single().env
        val drop = encrypted(L, KL, listOf(o2 to op("drop", ts = 3))).single().env
        store.commit(Change(addOutbox = listOf(PendingOp(D, edit), PendingOp(L, drop))))
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K), listDoc(L, Origin.OWN, KL)), store, online = false)
        assertEquals("Milch", h.engine.docs.getValue(D).listState!!.title)
        assertFalse(L in h.engine.docs)
        assertEquals(TombstoneKind.DROPPED, h.engine.tombstones[L])
        assertEquals(0, h.transport.sockets.size)
        assertEquals(setOf(D, L), h.changes.single().toSet())
        h.engine.flush()
        assertEquals("Milch", h.stored(D)!!.toRecord().listState!!.title)
        // The drop op itself is still to be sent.
        assertEquals(listOf(D, L), h.store.load().outbox.map { it.doc })
    }

    @Test
    fun `removeDoc keeps the outbox of a created doc and an ack clears it`() = runTest {
        val store = MemoryStore()
        val drop = encrypted(D, K, listOf(o1 to title("x"))).single().env
        store.commit(Change(addOutbox = listOf(PendingOp(D, drop))))
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)), store)
        h.engine.removeDoc(D, TombstoneKind.FORGOTTEN)
        assertEquals(DocStatus.REMOVED, h.engine.docStatus(D))
        assertNull(h.stored(D))
        assertTrue(ClientMessage.Unsubscribe(listOf(D)) in h.ws().sent)
        assertEquals(1, h.store.load().outbox.size)
        h.ws().receive(ack(D, o1, 1))
        h.engine.flush()
        assertEquals(0, h.store.load().outbox.size)
    }

    @Test
    fun `too_large marks the doc full and clears its outbox`() = runTest {
        val store = MemoryStore()
        val edit = encrypted(D, K, listOf(o1 to title("x"))).single().env
        store.commit(Change(addOutbox = listOf(PendingOp(D, edit))))
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)), store)
        h.ws().receive(serverError("too_large", D))
        h.engine.flush()
        assertTrue(h.stored(D)!!.full)
        assertEquals(0, h.store.load().outbox.size)
        assertEquals(listOf(D), h.changes.last())
        assertTrue("server error too_large (doc $D)" in warnings)
    }

    @Test
    fun `a missing doc is asked for again only after the wait, also across goOffline`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)))
        h.ws().receive(serverError("not_found", D))
        h.engine.flush()
        assertEquals(DocStatus.MISSING, h.engine.docStatus(D))
        h.engine.goOffline()
        h.engine.goOnline()
        h.ws().open()
        h.engine.flush()
        assertEquals(emptyList<ClientMessage>(), h.subs())
        advance(PING_INTERVAL_MS)
        h.ws().receive("""{"type":"pong"}""") // or the ping timeout drops the socket
        advance(MISSING_RETRY_MS - PING_INTERVAL_MS - 1)
        assertEquals(emptyList<ClientMessage>(), h.subs())
        advance(1)
        assertEquals(listOf(subscribe(D, 0)), h.subs())
    }

    @Test
    fun `goOnline during a suspended goOffline keeps the new connection`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)))
        h.ws().receive(ops(D, encrypted(D, K, listOf(o1 to init("list"), o2 to title("a"))), 2))
        runCurrent() // applied, not written yet
        val gate = CompletableDeferred<Unit>()
        h.store.gate = gate
        val offline = launch { h.engine.goOffline() }
        runCurrent()
        assertFalse(offline.isCompleted) // the state is being written
        h.engine.goOnline()
        h.ws().open()
        runCurrent()
        gate.complete(Unit)
        offline.join()
        assertEquals(2, h.transport.sockets.size)
        assertFalse(h.ws().closed)
        assertEquals(listOf(subscribe(D, 2)), h.subs())
        assertEquals(2L, h.stored(D)!!.lastSeq)
    }

    @Test
    fun `changed state is written after STATE_FLUSH_MS`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)))
        h.ws().receive(ops(D, encrypted(D, K, listOf(o1 to init("list"), o2 to title("a"))), 2))
        advance(STATE_FLUSH_MS - 1)
        assertEquals(0L, h.stored(D)!!.lastSeq)
        advance(1)
        assertEquals(2L, h.stored(D)!!.lastSeq)
    }

    @Test
    fun `a failed state flush is retried`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)))
        h.ws().receive(ops(D, encrypted(D, K, listOf(o1 to init("list"), o2 to title("a"))), 2))
        h.store.failNextCommit = true
        advance(STATE_FLUSH_MS)
        assertEquals(0L, h.stored(D)!!.lastSeq)
        assertTrue("state flush failed" in warnings)
        advance(STATE_FLUSH_MS)
        assertEquals(2L, h.stored(D)!!.lastSeq)
    }

    @Test
    fun `a commit that reports a cancellation does not end the message queue`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)))
        h.store.gate = CompletableDeferred<Unit>().apply { cancel() }
        h.ws().receive(serverError("not_found", id22("unknown")))
        runCurrent()
        h.store.gate = null
        h.ws().receive(ops(D, encrypted(D, K, listOf(o1 to init("list"), o2 to title("a"))), 2))
        runCurrent()
        assertEquals(2L, h.engine.docs.getValue(D).lastSeq)
    }

    @Test
    fun `a state flush whose commit reports a cancellation is retried`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)))
        h.ws().receive(ops(D, encrypted(D, K, listOf(o1 to init("list"), o2 to title("a"))), 2))
        h.store.gate = CompletableDeferred<Unit>().apply { cancel() }
        advance(STATE_FLUSH_MS)
        h.store.gate = null
        assertEquals(0L, h.stored(D)!!.lastSeq)
        advance(STATE_FLUSH_MS)
        assertEquals(2L, h.stored(D)!!.lastSeq)
    }

    @Test
    fun `goOnline before start has applied the stored outbox does not connect`() = runTest {
        val store = MemoryStore()
        val drop = encrypted(L, KL, listOf(o1 to op("drop", ts = 3))).single().env
        val doc = listDoc(L, Origin.OWN, KL).toStored()
        store.commit(Change(putDocs = listOf(doc), addOutbox = listOf(PendingOp(L, drop))))
        val transport = FakeTransport()
        val engine = SyncEngine(
            store = store,
            snapshot = store.load(),
            apiUrl = "http://example.test",
            transport = transport,
            scope = backgroundScope,
            now = { currentTime },
            onChange = {},
            onStatus = {},
        )
        val gate = CompletableDeferred<Unit>()
        store.gate = gate // finishing the drop waits here
        val starting = launch { engine.start() }
        runCurrent()
        assertFalse(starting.isCompleted)
        engine.goOnline()
        assertEquals(0, transport.sockets.size)
        gate.complete(Unit)
        starting.join()
        assertEquals(0, transport.sockets.size)
        engine.goOnline()
        assertEquals(1, transport.sockets.size)
    }

    @Test
    fun `stop while start is still applying the stored outbox stays stopped`() = runTest {
        val store = MemoryStore()
        val drop = encrypted(L, KL, listOf(o1 to op("drop", ts = 3))).single().env
        val doc = listDoc(L, Origin.OWN, KL).toStored()
        store.commit(Change(putDocs = listOf(doc), addOutbox = listOf(PendingOp(L, drop))))
        val transport = FakeTransport()
        val engine = SyncEngine(
            store = store,
            snapshot = store.load(),
            apiUrl = "http://example.test",
            transport = transport,
            scope = backgroundScope,
            now = { currentTime },
            onChange = {},
            onStatus = {},
        )
        val gate = CompletableDeferred<Unit>()
        store.gate = gate
        val starting = launch { engine.start() }
        runCurrent()
        val stopping = launch { engine.stop() }
        runCurrent()
        gate.complete(Unit)
        starting.join()
        stopping.join()
        engine.goOnline()
        assertEquals(0, transport.sockets.size)
    }
}
