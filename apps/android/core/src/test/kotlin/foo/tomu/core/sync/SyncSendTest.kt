// Port of apps/web/test/sync-send.test.ts, plus the two sync-receive tests that need localOps. The harness is in
// SyncReceiveTest.kt. runCurrent() runs everything that is due now: queued messages, commits and posts.
package foo.tomu.core.sync

import foo.tomu.core.FakeSocket
import foo.tomu.core.FakeTransport
import foo.tomu.core.MemoryStore
import foo.tomu.core.encrypted
import foo.tomu.core.id22
import foo.tomu.core.key43
import foo.tomu.core.labelDoc
import foo.tomu.core.listDoc
import foo.tomu.core.op
import foo.tomu.core.protocol.ClientMessage
import foo.tomu.core.protocol.DocKind
import foo.tomu.core.protocol.MAX_SUBSCRIBE
import foo.tomu.core.protocol.Op
import foo.tomu.core.store.Change
import foo.tomu.core.store.LocalStore
import foo.tomu.core.store.Origin
import foo.tomu.core.store.TombstoneKind
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val D = id22("doc")
private val K = key43("kd")
private val D2 = id22("doc2")
private val K2 = key43("kd2")
private val A = id22("labelA")
private val KA = key43("ka")
private val B = id22("labelB")
private val KB = key43("kb")
private val L = id22("listL")
private val KL = key43("kl")
private val URL_D = "http://example.test/api/docs/$D"
private val URL_D2 = "http://example.test/api/docs/$D2"

private fun init() = op("init", "kind" to "list")
private fun title(text: String, ts: Long = 2) = op("title", "text" to text, ts = ts)
private fun add(text: String, ts: Long = 3) = op("add", "item" to UUID.randomUUID().toString(), "text" to text, ts = ts)
private fun unlink(list: String, seen: String, ts: Long = 9) =
    op("unlink", "list" to list, "seen" to listOf(seen), ts = ts)

private fun own() = newDocRecord(D, K, Origin.OWN, DocKind.LIST)

private fun FakeSocket.subs() = sent.filterIsInstance<ClientMessage.Subscribe>()
private fun FakeSocket.opMsgs() = sent.filterIsInstance<ClientMessage.SendOp>()
private fun FakeSocket.opIds() = opMsgs().map { it.op.id }
private fun FakeSocket.noPing() = sent.filter { it != ClientMessage.Ping }
private fun FakeSocket.types() = noPing().map { it::class.simpleName }
private fun subscribe(doc: String, since: Long) = ClientMessage.Subscribe(listOf(doc to since))
private const val SUB = "Subscribe"
private const val OP = "SendOp"

private const val RATE_LIMITED = """{"type":"error","code":"rate_limited","message":"slow down"}"""

/** Advances fake time in small steps and answers pings, so the socket stays up. */
@OptIn(ExperimentalCoroutinesApi::class)
private fun TestScope.advanceAnswering(h: Harness, ms: Long) {
    var left = ms
    while (left > 0) {
        advance(minOf(5_000, left))
        h.ws().receive("""{"type":"pong"}""")
        runCurrent()
        left -= 5_000
    }
}

private suspend inline fun <reified T : Throwable> assertFails(block: () -> Unit): T {
    val failure = runCatching { block() }.exceptionOrNull()
    assertTrue("expected ${T::class.simpleName}, got ${failure?.javaClass?.simpleName}", failure is T)
    return failure as T
}

private fun link(list: String) = op("link", "list" to list, "key" to K, ts = 5)
private fun meta() = op("meta", "name" to "Familie", "owner" to "Lisa", ts = 6)
private fun FakeSocket.sentTo() = opMsgs().map { it.doc }

/** A shared label the server has, and a new own list `D` whose `POST` is answered by the test. */
private suspend fun TestScope.newListInLabel(): Pair<Harness, CompletableDeferred<Int?>> {
    val h = startEngine(listOf(labelDoc(A, emptyList(), Origin.LINK, KA)))
    val answer = CompletableDeferred<Int?>()
    h.transport.heldPost = answer
    h.engine.addDoc(own())
    h.engine.localOps(D, listOf(init(), title("Einkauf")))
    h.engine.localOps(A, listOf(link(D)))
    runCurrent()
    return h to answer
}

/** A new own list `D` with its `init` waiting, the `POST` not answered yet. */
private suspend fun TestScope.postInFlight(): Pair<Harness, CompletableDeferred<Int?>> {
    val h = startEngine()
    val answer = CompletableDeferred<Int?>()
    h.transport.heldPost = answer
    h.engine.addDoc(own())
    h.engine.localOps(D, listOf(init()))
    runCurrent()
    assertEquals(listOf(URL_D), h.transport.posts)
    return h to answer
}

@OptIn(ExperimentalCoroutinesApi::class)
class SyncSendTest {
    // Encrypting does not suspend here, so the op is held in its commit instead.
    @Test
    fun `stop waits for a local op that is still being encrypted, so it is saved`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)))
        val gate = CompletableDeferred<Unit>()
        h.store.gate = gate
        val saved = async { h.engine.localOps(D, listOf(title("Einkauf"))) }
        // The state timer takes the changed state: stop() has nothing left to write and only the local op to wait for.
        advance(STATE_FLUSH_MS)
        val stopping = launch { h.engine.stop() }
        runCurrent()
        assertFalse(stopping.isCompleted)
        gate.complete(Unit)
        stopping.join()
        assertEquals(1, h.store.load().outbox.size)
        assertEquals("Einkauf", h.stored(D)!!.toRecord().listState!!.title)
        saved.await()
    }

    @Test
    fun `a stopped engine does not write to the closed database any more`() = runTest {
        val memory = MemoryStore()
        memory.commit(Change(putDocs = listOf(listDoc(D, Origin.OWN, K).toStored())))
        var commits = 0
        val counting = object : LocalStore by memory {
            override suspend fun commit(change: Change) {
                commits++
                memory.commit(change)
            }
        }
        val engine = SyncEngine(
            store = counting,
            snapshot = memory.load(),
            apiUrl = "http://example.test",
            transport = FakeTransport(),
            scope = backgroundScope,
            now = { currentTime },
            onChange = {},
            onStatus = {},
        )
        engine.start()
        val gate = CompletableDeferred<Unit>()
        memory.gate = gate
        val saved = async { engine.localOps(D, listOf(title("Einkauf"))) }
        val stopping = launch { engine.stop() }
        runCurrent()
        gate.complete(Unit)
        stopping.join()
        memory.close()
        saved.await()
        val failure = assertFails<IllegalStateException> { engine.localOps(D, listOf(title("Zu spät"))) }
        assertTrue("stopped" in failure.message!!)
        val before = commits
        advance(2 * STATE_FLUSH_MS + 50)
        assertEquals(before, commits)
    }

    @Test
    fun `local op is applied at once, stored in the outbox and sent when open`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)))
        h.engine.localOps(D, listOf(title("Einkauf")))
        assertEquals("Einkauf", h.engine.docs.getValue(D).listState!!.title)
        assertEquals(1, h.store.load().outbox.size)
        assertEquals(D, (h.ws().sent.last() as ClientMessage.SendOp).doc)
    }

    @Test
    fun `ack removes the outbox entry`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)))
        h.engine.localOps(D, listOf(title("Einkauf")))
        h.ws().receive(ack(D, h.ws().opIds().first(), 1))
        h.engine.flush()
        assertEquals(0, h.store.load().outbox.size)
    }

    @Test
    fun `outbox is resent after reconnect, after subscribe, in FIFO order`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)), autoOpen = false)
        h.engine.localOps(D, listOf(title("a")))
        h.engine.localOps(D, listOf(title("b", 3)))
        h.engine.localOps(D, listOf(title("c", 4)))
        assertEquals(emptyList<ClientMessage>(), h.ws().sent)
        h.ws().open()
        h.engine.flush()
        val ids = h.store.load().outbox.map { it.env.id }
        assertEquals(3, ids.size)
        assertEquals(listOf(SUB, OP, OP, OP), h.ws().types())
        assertEquals(ids, h.ws().opIds())
    }

    @Test
    fun `the sent set is per connection a reconnect resends every unacked op`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)), backoff = Backoff(1, 1))
        h.engine.localOps(D, listOf(title("a"), title("b", 3)))
        val first = h.ws()
        assertEquals(2, first.opMsgs().size)
        first.drop()
        advance(2)
        assertNotSame(first, h.ws())
        h.ws().open()
        h.engine.flush()
        assertEquals(first.opIds(), h.ws().opIds())
    }

    @Test
    fun `own doc is POSTed before its ops 201 counts as created`() = ownDocIsPosted(201)

    @Test
    fun `own doc is POSTed before its ops 409 counts as created`() = ownDocIsPosted(409)

    private fun ownDocIsPosted(status: Int) = runTest {
        val h = startEngine()
        h.transport.postStatus = status
        h.engine.addDoc(own())
        h.engine.localOps(D, listOf(init(), title("Einkauf")))
        runCurrent()
        assertEquals(listOf(URL_D), h.transport.posts)
        // POST first, then subscribe since 0, then the ops.
        assertEquals(listOf(SUB, OP, OP), h.ws().types())
        assertEquals(listOf(subscribe(D, 0)), h.ws().subs())
        assertTrue(h.stored(D)!!.created)
    }

    @Test
    fun `addDoc that cannot be saved does not leave the record in memory`() = runTest {
        val h = startEngine()
        h.store.failNextCommit = true
        val failure = assertFails<IllegalStateException> {
            h.engine.addDoc(newDocRecord(D, K, Origin.LINK, null))
        }
        assertEquals("commit failed", failure.message)
        assertFalse(D in h.engine.docs)
        h.engine.addDoc(newDocRecord(D, K, Origin.LINK, null))
        assertTrue(D in h.engine.docs)
    }

    // The web client removes the tombstone itself before addDoc; here the map is read-only, so addDoc does it.
    @Test
    fun `addDoc lifts the tombstones it deletes, and keeps them when the commit fails`() = runTest {
        val h = startEngine()
        h.engine.removeDoc(D, TombstoneKind.FORGOTTEN)
        val back = Change(deleteTombstones = listOf(D))
        h.store.failNextCommit = true
        assertFails<IllegalStateException> { h.engine.addDoc(newDocRecord(D, K, Origin.LINK, null), back) }
        assertEquals(DocStatus.REMOVED, h.engine.docStatus(D))
        h.engine.addDoc(newDocRecord(D, K, Origin.LINK, null), back)
        assertEquals(DocStatus.LOADING, h.engine.docStatus(D))
        assertTrue(h.engine.tombstones.isEmpty())
        assertTrue(h.store.load().tombstones.isEmpty())
    }

    @Test
    fun `awaitSent returns once the last op is acked`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)))
        h.engine.localOps(D, listOf(title("a")))
        val sent = async { h.engine.awaitSent() }
        runCurrent()
        assertFalse(sent.isCompleted)
        h.ws().receive(ack(D, h.ws().opIds().single(), 1))
        runCurrent()
        assertTrue(sent.isCompleted)
    }

    @Test
    fun `POST failing with 429 is retried after CREATE_RETRY_MS, ops wait`() = postIsRetried(429)

    @Test
    fun `POST failing with network is retried after CREATE_RETRY_MS, ops wait`() = postIsRetried(null)

    private fun postIsRetried(failure: Int?) = runTest {
        val h = startEngine()
        h.transport.postStatus = failure
        h.engine.addDoc(own())
        h.engine.localOps(D, listOf(init(), title("Einkauf")))
        runCurrent()
        assertEquals(1, h.transport.posts.size)
        assertEquals(emptyList<ClientMessage>(), h.ws().noPing())

        advanceAnswering(h, CREATE_RETRY_MS - 1)
        assertEquals(1, h.transport.posts.size)
        advanceAnswering(h, 1)
        assertEquals(2, h.transport.posts.size)
        assertEquals(emptyList<ClientMessage>(), h.ws().noPing())

        h.transport.postStatus = 201
        advanceAnswering(h, CREATE_RETRY_MS)
        assertEquals(3, h.transport.posts.size)
        assertEquals(listOf(SUB, OP, OP), h.ws().types())
    }

    @Test
    fun `not_found for an op of an own doc posts it again and resends`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)))
        h.engine.localOps(D, listOf(title("Einkauf")))
        val first = h.ws().opIds().single()
        h.ws().receive(serverError("not_found", D))
        runCurrent()
        assertEquals(listOf(URL_D), h.transport.posts)
        assertEquals(listOf(first, first), h.ws().opIds())
        assertEquals(subscribe(D, 0), h.ws().subs().last())
        assertTrue(h.stored(D)!!.created)
    }

    @Test
    fun `missing foreign doc is retried`() = runTest {
        val h = startEngine(listOf(newDocRecord(D, K, Origin.LABEL, null)))
        assertEquals(1, h.ws().subs().size)
        h.ws().receive(serverError("not_found", D))
        runCurrent()
        assertEquals(DocStatus.MISSING, h.engine.docStatus(D))
        assertTrue(h.engine.docs.getValue(D).missing)
        assertEquals(emptyList<String>(), h.transport.posts)

        advanceAnswering(h, MISSING_RETRY_MS)
        assertEquals(2, h.ws().subs().size)
        assertEquals(subscribe(D, 0), h.ws().subs().last())

        // The doc exists now but has no ops yet: no longer missing, kind still unknown.
        h.ws().receive(nothing(D))
        runCurrent()
        assertFalse(h.engine.docs.getValue(D).missing)
        assertEquals(DocStatus.LOADING, h.engine.docStatus(D))

        h.ws().receive(live(D, K, id22("o1"), init(), 1))
        runCurrent()
        assertEquals(DocStatus.LIST, h.engine.docStatus(D))
        assertEquals(emptyList<String>(), h.transport.posts)
    }

    @Test
    fun `a missing label doc stops blocking the reconcile gate`() = runTest {
        val h = startEngine(
            listOf(labelDoc(A, listOf(L to KL), Origin.LINK, KA), labelDoc(B, emptyList(), Origin.LINK, KB)),
        )
        h.ws().receive(nothing(A))
        h.engine.flush()
        // B is still catching up, so L is not added yet.
        assertFalse(L in h.engine.docs)
        h.ws().receive(serverError("not_found", B))
        runCurrent()
        assertTrue(L in h.engine.docs)
        assertEquals(subscribe(L, 0), h.ws().subs().last())
    }

    @Test
    fun `rate_limited pauses sending and resends unacked ops after RATE_LIMIT_WAIT_MS`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)))
        h.engine.localOps(D, listOf(title("a"), title("b", 3)))
        val ids = h.ws().opIds()
        assertEquals(2, ids.size)
        h.ws().receive(RATE_LIMITED)
        runCurrent()
        h.engine.localOps(D, listOf(title("c", 4)))
        assertEquals(2, h.ws().opMsgs().size)

        advance(RATE_LIMIT_WAIT_MS - 1)
        assertEquals(2, h.ws().opMsgs().size)
        advance(1)
        val after = h.ws().opIds().drop(2)
        assertEquals(ids, after.take(2))
        assertEquals(3, after.size)
    }

    @Test
    fun `too_large marks the doc full and drops its outbox entries`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K), listDoc(D2, Origin.OWN, K2)))
        h.engine.localOps(D, listOf(title("a")))
        h.engine.localOps(D2, listOf(title("b")))
        h.ws().receive(serverError("too_large", D))
        h.engine.flush()
        val snap = h.store.load()
        assertTrue(h.engine.docs.getValue(D).full)
        assertTrue(snap.docs.first { it.id == D }.full)
        assertFalse(snap.docs.first { it.id == D2 }.full)
        assertEquals(listOf(D2), snap.outbox.map { it.doc })
    }

    @Test
    fun `localOps throws for a full doc and changes nothing`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)))
        h.engine.localOps(D, listOf(title("a")))
        h.ws().receive(serverError("too_large", D))
        h.engine.flush()
        val failure = assertFails<IllegalStateException> { h.engine.localOps(D, listOf(title("b"))) }
        assertTrue("full" in failure.message!!)
        assertEquals(0, h.store.load().outbox.size)
        assertEquals("a", h.engine.docs.getValue(D).listState!!.title)
    }

    @Test
    fun `sending is paced 400 at once, then 40 per second`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)), autoOpen = false)
        h.engine.localOps(D, List(500) { add("item $it", it + 2L) })
        h.ws().open()
        runCurrent()
        assertEquals(400, h.ws().opMsgs().size)
        advance(1_000)
        assertEquals(440, h.ws().opMsgs().size)
    }

    @Test
    fun `local op survives a restart before the state flush`() = runTest {
        val first = startEngine(listOf(listDoc(D, Origin.OWN, K)))
        first.engine.localOps(D, listOf(add("Milch")))
        // The state timer has not fired: the store still holds the old state but the outbox entry.
        val snapshot = first.store.load()
        assertEquals(1, snapshot.outbox.size)
        assertEquals(0, snapshot.docs.single().toRecord().listState!!.items.size)

        val second = startEngine(store = first.store)
        val items = second.engine.docs.getValue(D).listState!!.items.values
        assertEquals(listOf("Milch"), items.map { it.text })
        assertEquals(1, second.ws().opMsgs().size)
    }

    @Test
    fun `status offline without socket, syncing while catching up or outbox not empty, synced otherwise`() = runTest {
        val statuses = mutableListOf<SyncStatus>()
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)), onStatus = { statuses += it })
        assertEquals(listOf(SyncStatus.OFFLINE, SyncStatus.SYNCING), statuses)
        h.ws().receive(nothing(D))
        h.engine.flush()
        h.engine.localOps(D, listOf(title("a")))
        h.ws().receive(ack(D, h.ws().opIds().first(), 1))
        h.engine.flush()
        h.ws().drop()
        runCurrent()
        assertEquals(
            listOf("OFFLINE", "SYNCING", "SYNCED", "SYNCING", "SYNCED", "OFFLINE"),
            statuses.map { it.name },
        )
    }

    // The web test makes decrypting slow. Here decrypting does not suspend, so the queue is held instead.
    @Test
    fun `queue lag longer than the backoff one subscribe round and one send per op on the new socket`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)), backoff = Backoff(1, 1))
        h.engine.localOps(D, listOf(title("a"), title("b", 3)))
        val sockets = h.transport.sockets
        // Slow work at the head of the queue; the next opens and closes pile up behind it.
        val gate = h.holdQueue()
        sockets[0].receive(ops(D, encrypted(D, K, listOf(id22("x1") to title("x"))), 1))
        sockets[0].drop()
        advance(2)
        assertEquals(2, sockets.size)
        sockets[1].open() // open1: queued behind the slow work
        runCurrent()
        sockets[1].drop() // close1
        advance(2)
        assertEquals(3, sockets.size)
        sockets[2].open() // open2
        runCurrent()
        gate.complete(Unit)
        h.engine.flush()
        assertEquals(1, sockets[2].subs().size)
        assertEquals(2, sockets[2].opMsgs().size)
        assertEquals(listOf(SUB, OP, OP), sockets[2].types())
        assertEquals(emptyList<ClientMessage>(), sockets[1].sent)
    }

    @Test
    fun `status goes offline at once on a drop, even while a slow decrypt is pending`() = runTest {
        val statuses = mutableListOf<SyncStatus>()
        val h = startEngine(listOf(listDoc(D, Origin.LINK, K)), onStatus = { statuses += it })
        assertEquals(SyncStatus.SYNCING, statuses.last())
        val gate = h.holdQueue()
        h.ws().receive(ops(D, encrypted(D, K, listOf(id22("x1") to title("x"))), 1))
        h.ws().drop()
        runCurrent()
        assertEquals(SyncStatus.OFFLINE, statuses.last())
        gate.complete(Unit)
    }

    // ---- left over from sync-receive.test.ts ----

    @Test
    fun `reconcile remove keeps the outbox an unsent offline edit still reaches the server`() = runTest {
        val h = startEngine(
            listOf(labelDoc(A, listOf(L to KL), Origin.LINK, KA), listDoc(L, Origin.LABEL, KL)),
            backoff = Backoff(1, 1),
        )
        h.ws().receive(nothing(A))
        h.ws().receive(nothing(L))
        h.engine.localOps(L, listOf(title("Milch")))
        val sentId = h.ws().opIds().single()
        // Lisa removes the label link: the list disappears locally, the outbox entry stays.
        h.ws().receive(live(A, KA, id22("o1"), unlink(L, id22("link0")), 1))
        h.engine.flush()
        assertFalse(L in h.engine.docs)
        assertEquals(listOf(sentId), h.store.load().outbox.map { it.env.id })
        // After a reconnect the entry of the record-less doc is sent again, and its ack clears it.
        val first = h.ws()
        first.drop()
        advance(2)
        assertNotSame(first, h.ws())
        h.ws().open()
        h.engine.flush()
        assertEquals(listOf(sentId), h.ws().opIds())
        h.ws().receive(ack(L, sentId, 1))
        h.engine.flush()
        assertEquals(0, h.store.load().outbox.size)
    }

    @Test
    fun `local unlink removes a label-only list at once, unsubscribes it and keeps its outbox`() = runTest {
        val h = startEngine(listOf(labelDoc(A, listOf(L to KL), Origin.LINK, KA), listDoc(L, Origin.LABEL, KL)))
        h.ws().receive(nothing(A))
        h.ws().receive(nothing(L))
        h.engine.localOps(L, listOf(title("Milch")))
        h.engine.localOps(A, listOf(unlink(L, id22("link0"))))
        h.engine.flush()
        assertFalse(L in h.engine.docs)
        assertTrue(ClientMessage.Unsubscribe(listOf(L)) in h.ws().sent)
        val outbox = h.store.load().outbox
        assertEquals(1, outbox.count { it.doc == L })
        assertEquals(1, outbox.count { it.doc == A })
    }

    // ---- beyond the web files ----

    @Test
    fun `local ops made offline are sent once after goOnline`() = runTest {
        val h = startEngine()
        h.engine.addDoc(own())
        runCurrent()
        assertEquals(listOf(URL_D), h.transport.posts)
        h.engine.goOffline()
        h.engine.localOps(D, listOf(title("a")))
        h.engine.localOps(D, listOf(title("b", 3)))
        h.engine.goOnline()
        h.ws().open()
        h.engine.flush()
        advance(1_000)
        assertEquals(listOf(URL_D), h.transport.posts)
        assertEquals(listOf(SUB, OP, OP), h.ws().types())
        assertEquals(listOf(subscribe(D, 0)), h.ws().subs())
        assertEquals(h.store.load().outbox.map { it.env.id }, h.ws().opIds())
    }

    @Test
    fun `no doc is created while offline, goOnline creates it`() = runTest {
        val h = startEngine()
        h.transport.postStatus = null
        h.engine.addDoc(own())
        runCurrent()
        h.engine.goOffline()
        advance(2 * CREATE_RETRY_MS)
        assertEquals(1, h.transport.posts.size)
        h.transport.postStatus = 201
        h.engine.goOnline()
        h.ws().open()
        h.engine.flush()
        runCurrent()
        assertEquals(2, h.transport.posts.size)
        assertEquals(listOf(subscribe(D, 0)), h.ws().subs())
    }

    @Test
    fun `a POST from before goOffline that fails late is tried again at once`() = runTest {
        val h = startEngine()
        val answer = CompletableDeferred<Int?>()
        h.transport.heldPost = answer
        h.engine.addDoc(own())
        runCurrent()
        h.engine.goOffline()
        h.engine.goOnline()
        h.ws().open()
        h.engine.flush()
        runCurrent()
        assertEquals(listOf(URL_D), h.transport.posts)
        answer.complete(null)
        runCurrent()
        assertEquals(listOf(URL_D, URL_D), h.transport.posts)
        assertEquals(listOf(subscribe(D, 0)), h.ws().subs())
    }

    @Test
    fun `hasUnsent covers the outbox and own docs not created yet`() = runTest {
        val statuses = mutableListOf<SyncStatus>()
        val h = startEngine(onStatus = { statuses += it })
        assertFalse(h.engine.hasUnsent)
        h.transport.postStatus = 429
        h.engine.addDoc(own())
        runCurrent()
        assertTrue(h.engine.hasUnsent)
        assertEquals(SyncStatus.SYNCING, statuses.last())
        h.engine.removeDoc(D, null)
        assertFalse(h.engine.hasUnsent)
        h.engine.addDoc(listDoc(D2, Origin.LINK, K2))
        h.engine.localOps(D2, listOf(title("a")))
        assertTrue(h.engine.hasUnsent)
        runCurrent()
        h.ws().receive(ack(D2, h.ws().opIds().single(), 1))
        runCurrent()
        assertFalse(h.engine.hasUnsent)
    }

    @Test
    fun `localOps and addDoc refuse an unknown doc, a bad op and a stopped engine`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)))
        assertFails<IllegalStateException> { h.engine.localOps(D2, listOf(title("a"))) }
        // One bad op: the good one before it is not applied either.
        val bad: Op = op("title", "text" to " ")
        assertFails<IllegalArgumentException> { h.engine.localOps(D, listOf(title("a"), bad)) }
        assertEquals("", h.engine.docs.getValue(D).listState!!.title)
        assertFalse(h.engine.hasUnsent)
        assertEquals(0, h.store.load().outbox.size)
        h.engine.stop()
        assertFails<IllegalStateException> { h.engine.addDoc(listDoc(D2, Origin.LINK, K2)) }
        assertEquals(null, h.stored(D2))
    }

    @Test
    fun `an op is not sent before it is stored`() = runTest {
        val h = startEngine(listOf(listDoc(D, Origin.OWN, K)), autoOpen = false)
        val gate = CompletableDeferred<Unit>()
        h.store.gate = gate
        val saved = async { h.engine.localOps(D, listOf(title("a"))) }
        runCurrent()
        h.ws().open() // the open handler sends what is in the outbox
        runCurrent()
        assertEquals(listOf(SUB), h.ws().types())
        gate.complete(Unit)
        saved.await()
        assertEquals(listOf(SUB, OP), h.ws().types())
    }

    @Test
    fun `lists that arrive through a label are subscribed in chunks of 500`() = runTest {
        val members = List(MAX_SUBSCRIBE + 1) { id22("m$it") to KL }
        val h = startEngine(listOf(labelDoc(A, members, Origin.LINK, KA)))
        val before = h.ws().subs().size
        h.ws().receive(nothing(A))
        runCurrent()
        assertEquals(listOf(MAX_SUBSCRIBE, 1), h.ws().subs().drop(before).map { it.docs.size })
    }

    @Test
    fun `a link to a new list is sent only once the list exists on the server`() = runTest {
        val (h, answer) = newListInLabel()
        assertEquals(emptyList<String>(), h.ws().sentTo())
        answer.complete(201)
        runCurrent()
        assertEquals(listOf(D, D, A), h.ws().sentTo())
    }

    @Test
    fun `a list that cannot be created does not hold back other ops of its label`() = runTest {
        val (h, answer) = newListInLabel()
        h.transport.postStatus = 429
        answer.complete(429)
        runCurrent()
        h.engine.localOps(A, listOf(meta()))
        assertEquals(listOf(A), h.ws().sentTo())
        h.transport.postStatus = 201
        advanceAnswering(h, CREATE_RETRY_MS)
        assertEquals(listOf(A, D, D, A), h.ws().sentTo())
    }

    @Test
    fun `after a restart the link of a list not yet created is still held back`() = runTest {
        // The app dies here: nothing was sent, and the `POST` has no answer.
        val (first, _) = newListInLabel()
        val second = startEngine(store = first.store, autoOpen = false)
        val answer = CompletableDeferred<Int?>()
        second.transport.heldPost = answer
        second.ws().open()
        second.engine.flush()
        runCurrent()
        assertEquals(emptyList<String>(), second.ws().sentTo())
        answer.complete(201)
        runCurrent()
        assertEquals(listOf(D, D, A), second.ws().sentTo())
    }

    @Test
    fun `removing a list that was never created releases the link that waited for it`() = runTest {
        val (h, _) = newListInLabel()
        h.engine.removeDoc(D, TombstoneKind.DROPPED)
        assertEquals(listOf(A), h.ws().sentTo())
    }

    @Test
    fun `ops that are taken back when they cannot be saved are never sent`() = runTest {
        val memory = MemoryStore()
        val gate = CompletableDeferred<Unit>()
        var fail = false
        val store = object : LocalStore by memory {
            override suspend fun commit(change: Change) {
                if (!fail) return memory.commit(change)
                fail = false
                gate.await()
                error("commit failed")
            }
        }
        memory.commit(Change(putDocs = listOf(newDocRecord(A, KA, Origin.LINK, DocKind.LABEL).toStored())))
        val transport = FakeTransport()
        val engine = SyncEngine(
            store = store,
            snapshot = memory.load(),
            apiUrl = "http://example.test",
            transport = transport,
            scope = backgroundScope,
            now = { currentTime },
            onChange = {},
            onStatus = {},
        )
        engine.start()
        engine.goOnline()
        transport.last().open()
        engine.flush()
        fail = true
        val failing = async {
            runCatching { engine.localOps(A, listOf(op("init", "kind" to "label"), meta()), takeBack = true) }
        }
        runCurrent()
        // Another change of the label while the commit is on its way: it stays, and is the only one sent.
        engine.localOps(A, listOf(link(D)))
        gate.complete(Unit)
        assertEquals("commit failed", failing.await().exceptionOrNull()?.message)
        engine.flush()
        val sent = transport.last().opIds()
        assertEquals(1, sent.size)
        val state = engine.docs.getValue(A).labelState!!
        assertFalse(state.initialized)
        assertEquals("" to "", state.name to state.owner)
        assertEquals(null to null, state.nameStamp to state.ownerStamp)
        assertEquals(listOf(D), state.links.values.map { it.list })
        assertEquals(sent.toSet(), state.seen.toSet())
    }

    /** Two own lists the server does not have yet, `D2` first. */
    private fun twoNewLists() = listOf(newDocRecord(D2, K2, Origin.OWN, DocKind.LIST), own())

    @Test
    fun `a list the server refuses does not keep later lists from being created`() = runTest {
        val h = startEngine(twoNewLists() + labelDoc(A, emptyList(), Origin.LINK, KA), autoOpen = false)
        h.engine.localOps(D, listOf(init()))
        h.engine.localOps(A, listOf(link(D)))
        h.transport.heldPost = CompletableDeferred<Int?>(400)
        h.ws().open()
        h.engine.flush()
        runCurrent()
        assertEquals(listOf(URL_D2, URL_D), h.transport.posts)
        assertEquals(listOf(D, A), h.ws().sentTo())

        // Only the refused one is asked again, and only after the wait.
        h.transport.postStatus = 400
        advanceAnswering(h, CREATE_RETRY_MS - 1)
        assertEquals(2, h.transport.posts.size)
        advanceAnswering(h, 1)
        assertEquals(listOf(URL_D2, URL_D, URL_D2), h.transport.posts)
    }

    @Test
    fun `a 429 answer ends the round the next list would fare no better`() = endsTheRound(429)

    @Test
    fun `a network answer ends the round the next list would fare no better`() = endsTheRound(null)

    private fun endsTheRound(failure: Int?) = runTest {
        val h = startEngine(twoNewLists(), autoOpen = false)
        h.transport.postStatus = failure
        h.ws().open()
        h.engine.flush()
        runCurrent()
        assertEquals(listOf(URL_D2), h.transport.posts)
        h.transport.postStatus = 201
        advanceAnswering(h, CREATE_RETRY_MS)
        assertEquals(listOf(URL_D2, URL_D2, URL_D), h.transport.posts)
    }

    @Test
    fun `stop does not wait for a POST, and its late answer changes nothing`() = runTest {
        val (h, answer) = postInFlight()
        val stopping = launch { h.engine.stop() }
        runCurrent()
        assertTrue(stopping.isCompleted)
        h.store.close()
        answer.complete(201)
        runCurrent()
        advance(2 * CREATE_RETRY_MS)
        assertFalse(h.engine.docs.getValue(D).created)
        assertEquals(listOf(URL_D), h.transport.posts)
        assertEquals(emptyList<ClientMessage>(), h.ws().noPing())
        // The next start creates the doc and sends the stored op.
        val second = startEngine(store = h.store.reopen())
        runCurrent()
        assertEquals(listOf(URL_D), second.transport.posts)
        assertEquals(listOf(SUB, OP), second.ws().types())
    }

    @Test
    fun `a doc added during a POST is created after it, not beside it`() = runTest {
        val (h, answer) = postInFlight()
        h.engine.addDoc(newDocRecord(D2, K2, Origin.OWN, DocKind.LIST))
        h.engine.localOps(D2, listOf(init()))
        runCurrent()
        assertEquals(listOf(URL_D), h.transport.posts)
        answer.complete(201)
        runCurrent()
        assertEquals(listOf(URL_D, URL_D2), h.transport.posts)
        assertEquals(listOf(subscribe(D, 0), subscribe(D2, 0)), h.ws().subs())
        assertEquals(listOf(D, D2), h.ws().sentTo())
    }

    @Test
    fun `a doc removed during its POST stays removed when the answer arrives`() = runTest {
        val (h, answer) = postInFlight()
        h.engine.addDoc(newDocRecord(D2, K2, Origin.OWN, DocKind.LIST))
        h.engine.removeDoc(D, TombstoneKind.DROPPED)
        answer.complete(201)
        runCurrent()
        h.engine.flush()
        assertFalse(D in h.engine.docs)
        assertNull(h.stored(D))
        assertEquals(DocStatus.GONE, h.engine.docStatus(D))
        assertTrue(h.store.load().outbox.isEmpty())
        assertEquals(listOf(URL_D, URL_D2), h.transport.posts)
        assertEquals(listOf(subscribe(D2, 0)), h.ws().subs())
    }
}
