// Port of apps/web/test/tomu.svelte.test.ts, plus the tests for foreground, background and threads. Not ported: the
// tab lock, the browser events and the state rebuild, which exist on the web only. The web client opens its socket in
// startTomu and purges there; here foreground() does both, and a Tomu without it is offline.
package foo.tomu.core

import foo.tomu.core.merge.ListItem
import foo.tomu.core.merge.ListView
import foo.tomu.core.protocol.ClientMessage
import foo.tomu.core.protocol.DocKey
import foo.tomu.core.protocol.DocKind
import foo.tomu.core.protocol.MAX_ITEM_TEXT
import foo.tomu.core.protocol.MAX_POS
import foo.tomu.core.protocol.MAX_TITLE
import foo.tomu.core.protocol.Add
import foo.tomu.core.protocol.Link
import foo.tomu.core.protocol.Meta
import foo.tomu.core.protocol.Move
import foo.tomu.core.protocol.Op
import foo.tomu.core.protocol.Unlink
import foo.tomu.core.protocol.buildLink
import foo.tomu.core.protocol.decryptOp
import foo.tomu.core.protocol.encryptOp
import foo.tomu.core.protocol.newDocId
import foo.tomu.core.protocol.newDocKey
import foo.tomu.core.protocol.parseLink
import foo.tomu.core.protocol.spreadKeys
import foo.tomu.core.store.Change
import foo.tomu.core.store.Folder
import foo.tomu.core.store.LocalLabel
import foo.tomu.core.store.LocalStore
import foo.tomu.core.store.Origin
import foo.tomu.core.store.PendingOp
import foo.tomu.core.store.Snapshot
import foo.tomu.core.sync.DocRecord
import foo.tomu.core.sync.DocStatus
import foo.tomu.core.sync.STATE_FLUSH_MS
import foo.tomu.core.sync.SyncStatus
import foo.tomu.core.sync.ack
import foo.tomu.core.sync.apply
import foo.tomu.core.sync.isSharedLabel
import foo.tomu.core.sync.labelKey
import foo.tomu.core.sync.newDocRecord
import foo.tomu.core.sync.ops
import foo.tomu.core.sync.toStored
import java.util.UUID
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

private const val API = "http://example.test"
private const val DAY = 86_400_000L

// Seeded ops carry small timestamps; like a real device, the clock is past them.
private const val EPOCH = 1_000L

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun TestScope.startTomu(
    store: LocalStore = MemoryStore(),
    transport: FakeTransport = FakeTransport(),
    now: () -> Long = { EPOCH + currentTime },
): Tomu = Tomu.start(store, transport, API, StandardTestDispatcher(testScheduler), now).also { started += it }

private val started = mutableListOf<Tomu>()

/**
 * `runTest` that ends every client, also when the test fails. A client has no parent in the [TestScope], so a purge
 * timer or ping loop that is left over would keep `runTest` advancing the virtual clock forever.
 */
private fun tomuTest(block: suspend TestScope.() -> Unit) = runTest {
    var stopFailure: Throwable? = null
    try {
        block()
    } finally {
        // Taken over first: whatever fails below, no later test gets a client of this one.
        val clients = started.toList()
        started.clear()
        // A failed test may have cancelled its scope, and a client may no longer be able to stop.
        withContext(NonCancellable) {
            for (t in clients) {
                try {
                    withTimeout(1_000) { t.stop() }
                } catch (e: Throwable) {
                    // Dropped below.
                    if (stopFailure == null) stopFailure = e
                }
            }
        }
        clients.forEach { it.abandon() }
    }
    // Only reached when the test body passed: a failed test keeps its own failure.
    stopFailure?.let { throw AssertionError("a client failed to stop", it) }
}

/** What :core logs while `block` runs; nothing of it reaches the test output. */
private suspend fun warningsOf(block: suspend () -> Unit): List<String> {
    val warnings = mutableListOf<String>()
    val capture = object : Handler() {
        override fun publish(record: LogRecord) {
            warnings += record.message
        }

        override fun flush() = Unit

        override fun close() = Unit
    }
    val logger = Logger.getLogger("foo.tomu.core")
    logger.addHandler(capture)
    logger.useParentHandlers = false
    try {
        block()
    } finally {
        logger.removeHandler(capture)
        logger.useParentHandlers = true
    }
    return warnings
}

private class FakeClock(var time: Long) {
    val now: () -> Long = { time }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun TestScope.advance(ms: Long) {
    advanceTimeBy(ms)
    runCurrent()
}

private suspend inline fun <reified T : Throwable> assertFails(block: () -> Unit): T {
    val failure = runCatching { block() }.exceptionOrNull()
    assertTrue("expected ${T::class.simpleName}, got ${failure?.javaClass?.simpleName}", failure is T)
    return failure as T
}

// ---- reading the state ----

private val Tomu.lists get() = state.value.lists
private val Tomu.bin get() = state.value.bin
private val Tomu.labels get() = state.value.labels
private val Tomu.folders get() = state.value.folders
private fun Tomu.view(id: String): ListView? = state.value.views[id]
private fun Tomu.info(id: String): ListInfo? = (lists + bin).find { it.id == id }
private fun Tomu.docStatus(id: String): DocStatus = state.value.docStatus[id] ?: DocStatus.MISSING
private fun Tomu.texts(id: String): List<String> = view(id)!!.items.map { it.text }
private fun Tomu.titles(): List<String> = lists.map { it.title }
private suspend fun Tomu.keyOf(listId: String): String = parseLink(shareList(listId))!!.key

/** Adds one entry per text, in order (each `addItem` makes exactly one entry), and returns their ids. */
private suspend fun Tomu.addAll(listId: String, vararg texts: String): List<String> =
    texts.map { addItem(listId, it)!! }

// ---- reading the store ----

private data class Out(val doc: String, val opId: String, val op: Op) {
    /** The class name of the op. */
    val type get() = op.toString()
}

/** All outbox entries of a store, decrypted, in send order. */
private suspend fun MemoryStore.outbox(keys: Map<String, String> = emptyMap()): List<Out> {
    val snap = load()
    return snap.outbox.map { e ->
        val key = keys[e.doc] ?: snap.docs.first { it.id == e.doc }.key
        val plain = decryptOp(e.doc, DocKey.import(key)!!, e.env)!!
        Out(e.doc, plain.opId, plain.op)
    }
}

private fun List<Out>.types() = map { it.type }

private suspend fun MemoryStore.ranks(): Map<String, Long> = load().docs.associate { it.id to it.rank }

private suspend fun MemoryStore.put(vararg recs: DocRecord) = commit(Change(putDocs = recs.map { it.toStored() }))

/** A list record that has had its `init` (and title). */
private fun seeded(id: String, origin: Origin = Origin.OWN, key: String = newDocKey(), title: String? = null) =
    listDoc(id, origin, key).also {
        it.apply(id22("i1"), op("init", "kind" to "list"))
        if (title != null) it.apply(id22("i2"), op("title", "text" to title, ts = 2))
    }

private fun FakeSocket.opMsgs() = sent.filterIsInstance<ClientMessage.SendOp>()

@OptIn(ExperimentalCoroutinesApi::class)
class TomuTest {
    @Test
    fun `create a list, add items, check, edit, delete, clear checked`() = tomuTest {
        val t = startTomu()
        val id = t.createList("Einkauf")
        val (milch, brot) = t.addAll(id, "Milch", "Brot", "Eier")
        t.setChecked(id, milch, true)
        t.editItem(id, brot, "Vollkornbrot")
        val eier = t.view(id)!!.items[1].id
        assertEquals(
            ListView(
                "Einkauf",
                false,
                listOf(
                    ListItem(brot, "Vollkornbrot", false),
                    ListItem(eier, "Eier", false),
                    ListItem(milch, "Milch", true),
                ),
            ),
            t.view(id),
        )
        t.clearChecked(id)
        assertEquals(listOf("Vollkornbrot", "Eier"), t.texts(id))
        t.deleteItem(id, brot)
        assertEquals(listOf("Eier"), t.texts(id))
        assertEquals(listOf(ListInfo(id, "Einkauf", emptyList(), null, Origin.OWN, null)), t.lists)
        t.renameList(id, "Wocheneinkauf")
        assertEquals("Wocheneinkauf", t.lists[0].title)
        assertEquals(DocStatus.LIST, t.docStatus(id))
        assertEquals(DocStatus.MISSING, t.docStatus(newDocId()))
        t.stop()
    }

    @Test
    fun `editing keeps line breaks`() = tomuTest {
        val t = startTomu()
        val id = t.createList("Einkauf")
        val milch = t.addItem(id, "Milch")!!
        t.editItem(id, milch, "Milch\nHafer")
        assertEquals(listOf("Milch\nHafer"), t.texts(id))
        assertFails<IllegalArgumentException> { t.editItem(id, milch, "\n \n") }
        t.stop()
    }

    @Test
    fun `addItem makes one entry per call line breaks stay, commas are text, the text is cleaned`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        val id = t.createList("Einkauf")
        val a = t.addItem(id, "  Milch, Brot \r\n\r\n\r\n\tEier  \n")!!
        assertEquals(listOf(ListItem(a, "Milch, Brot\n\nEier", false)), t.view(id)!!.items)
        assertEquals(1, store.outbox().count { it.type == "Add" })
        // Nothing left after cleaning: nothing is added.
        assertNull(t.addItem(id, " \n\u0007 \r\n "))
        assertEquals(1, t.view(id)!!.items.size)
        // Exactly the limit is fine; line breaks count.
        val max = "x".repeat(MAX_ITEM_TEXT - 2) + "\ny"
        assertNotNull(t.addItem(id, max))
        assertEquals(max, t.texts(id).last())
        t.stop()
    }

    @Test
    fun `invalid input throws before any op is stored`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        val id = t.createList("A")
        val before = store.outbox()
        assertFails<IllegalArgumentException> { t.createList("") }
        assertFails<IllegalArgumentException> { t.createList("   ") }
        assertFails<IllegalArgumentException> { t.createList("x".repeat(MAX_TITLE + 1)) }
        assertFails<IllegalArgumentException> { t.renameList(id, "") }
        assertFails<IllegalArgumentException> { t.addItem(id, "ok" + "y".repeat(MAX_ITEM_TEXT)) }
        assertFails<IllegalArgumentException> { t.editItem(id, UUID.randomUUID().toString(), "") }
        assertFails<IllegalArgumentException> { t.createLabel("") }
        assertFails<IllegalArgumentException> { t.createLabel("l".repeat(101)) }
        assertFails<IllegalArgumentException> { t.setDisplayName("  ") }
        assertFails<IllegalArgumentException> { t.setDisplayName("n".repeat(51)) }
        assertFails<IllegalArgumentException> { t.createFolder("") }
        assertEquals(1, t.lists.size)
        assertEquals(emptyList<LabelInfo>(), t.labels)
        assertEquals("", t.state.value.displayName)
        assertNull(t.addItem(id, " \n\u0007 "))
        assertEquals(before, store.outbox())
        t.stop()
    }

    @Test
    fun `private labels are local only`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        val label = t.createLabel("Familie")
        val id = t.createList("A", listOf(label))
        assertEquals(listOf(LabelInfo(label, "Familie", false, null)), t.labels)
        assertEquals(listOf(label), t.lists[0].labelIds)
        val out = store.outbox()
        assertTrue(out.all { it.doc == id })
        assertEquals(listOf("Init", "Title"), out.types())
        t.renameLabel(label, "Verwandte")
        assertEquals("Verwandte", t.labels[0].name)
        t.deleteLabel(label)
        assertEquals(emptyList<LabelInfo>(), t.labels)
        assertEquals(emptyList<String>(), t.lists[0].labelIds)
        assertEquals(2, store.outbox().size)
        t.stop()
    }

    /** The first commit that [holds] picks hangs until the gate is opened, then fails. All others run. */
    private class FailingStore(private val store: MemoryStore, private val holds: (Change) -> Boolean) :
        LocalStore by store {
        val gate = CompletableDeferred<Unit>()
        private var held = false

        override suspend fun commit(change: Change) {
            if (held || !holds(change)) return store.commit(change)
            held = true
            gate.await()
            error("commit failed")
        }
    }

    private suspend fun TestScope.failingKeepsNewLabel(change: suspend Tomu.(String) -> Unit) {
        val store = FailingStore(MemoryStore()) { it.deleteLabels.isNotEmpty() }
        val t = startTomu(store)
        t.setDisplayName("Lisa")
        val a = t.createLabel("A")
        t.createLabel("B")
        val id = t.createList("Liste", listOf(a))
        var failure: Throwable? = null
        val failing = launch { failure = runCatching { t.change(a) }.exceptionOrNull() }
        runCurrent()
        t.createLabel("C")
        store.gate.complete(Unit)
        failing.join()
        assertEquals("commit failed", failure?.message)
        assertEquals(listOf("A", "B", "C"), t.labels.map { it.name })
        assertTrue(t.labels.none { it.shared })
        assertTrue(a in t.info(id)!!.labelIds)
    }

    @Test
    fun `a failing shareLabel keeps a label that was created during its commit`() = tomuTest {
        failingKeepsNewLabel { shareLabel(it) }
    }

    @Test
    fun `a failing deleteLabel keeps a label that was created during its commit`() = tomuTest {
        val store = FailingStore(MemoryStore()) { it.deleteLabels.isNotEmpty() }
        val t = startTomu(store)
        val a = t.createLabel("A")
        t.createLabel("B")
        var failure: Throwable? = null
        val failing = launch { failure = runCatching { t.deleteLabel(a) }.exceptionOrNull() }
        runCurrent()
        t.createLabel("C")
        store.gate.complete(Unit)
        failing.join()
        assertEquals("commit failed", failure?.message)
        assertEquals(listOf("A", "B", "C"), t.labels.map { it.name })
    }

    @Test
    fun `a failing deleteFolder keeps a folder that was created during its commit`() = tomuTest {
        val store = FailingStore(MemoryStore()) { it.deleteFolders.isNotEmpty() }
        val t = startTomu(store)
        val a = t.createFolder("A")
        t.createFolder("B")
        var failure: Throwable? = null
        val failing = launch { failure = runCatching { t.deleteFolder(a) }.exceptionOrNull() }
        runCurrent()
        t.createFolder("C")
        store.gate.complete(Unit)
        failing.join()
        assertEquals("commit failed", failure?.message)
        assertEquals(listOf("A", "B", "C"), t.folders.map { it.name })
    }

    private fun failingLeavesTheLists(change: suspend Tomu.(label: String, folder: String) -> Unit) = tomuTest {
        val memory = MemoryStore()
        val store = FailingStore(memory) { it.deleteLabels.isNotEmpty() || it.deleteFolders.isNotEmpty() }
        val t = startTomu(store)
        val label = t.createLabel("Familie")
        val folder = t.createFolder("Küche")
        val id = t.createList("Liste", listOf(label), folder)
        var failure: Throwable? = null
        val failing = launch { failure = runCatching { t.change(label, folder) }.exceptionOrNull() }
        runCurrent()
        // A change of the list meanwhile makes the engine write the whole record, as it is in memory then.
        t.addItem(id, "Milch")
        advance(STATE_FLUSH_MS)
        store.gate.complete(Unit)
        failing.join()
        assertEquals("commit failed", failure?.message)
        assertEquals(listOf(label), t.info(id)!!.labelIds)
        assertEquals(folder, t.info(id)!!.folderId)
        t.stop()
        val again = startTomu(memory.reopen())
        assertEquals(listOf(label), again.info(id)!!.labelIds)
        assertEquals(folder, again.info(id)!!.folderId)
    }

    @Test
    fun `a failing deleteLabel leaves the lists where they were, also after a restart`() =
        failingLeavesTheLists { label, _ -> deleteLabel(label) }

    @Test
    fun `a failing deleteFolder leaves the lists where they were, also after a restart`() =
        failingLeavesTheLists { _, folder -> deleteFolder(folder) }

    @Test
    fun `a failing deleteFolder does not undo a move made during its commit`() = tomuTest {
        val store = FailingStore(MemoryStore()) { it.deleteFolders.isNotEmpty() }
        val t = startTomu(store)
        val a = t.createFolder("A")
        val b = t.createFolder("B")
        val id = t.createList("Liste", folderId = a)
        val failing = launch { runCatching { t.deleteFolder(a) } }
        runCurrent()
        t.setListFolder(id, b)
        store.gate.complete(Unit)
        failing.join()
        assertEquals(b, t.info(id)!!.folderId)
    }

    @Test
    fun `a failing deleteLabel does not undo a label given during its commit`() = tomuTest {
        val store = FailingStore(MemoryStore()) { it.deleteLabels.isNotEmpty() }
        val t = startTomu(store)
        val a = t.createLabel("A")
        val b = t.createLabel("B")
        val id = t.createList("Liste", listOf(a))
        val failing = launch { runCatching { t.deleteLabel(a) } }
        runCurrent()
        t.setListLabels(id, listOf(b))
        store.gate.complete(Unit)
        failing.join()
        assertEquals(listOf(a, b), t.info(id)!!.labelIds)
    }

    /** Renames a private label while `shareLabel` stores the label doc, then lets the share succeed or fail. */
    private fun renamedWhileShared(failing: Boolean) = tomuTest {
        val memory = MemoryStore()
        val docGate = CompletableDeferred<Unit>()
        var sharing = false
        val store = object : LocalStore by memory {
            override suspend fun commit(change: Change) {
                if (change.deleteLabels.isNotEmpty() && failing) error("commit failed")
                if (sharing && change.putDocs.isNotEmpty() && change.deleteLabels.isEmpty()) docGate.await()
                memory.commit(change)
            }
        }
        val t = startTomu(store)
        t.setDisplayName("Lisa")
        val a = t.createLabel("A")
        sharing = true
        var failure: Throwable? = null
        val share = launch { failure = runCatching { t.shareLabel(a) }.exceptionOrNull() }
        runCurrent()
        t.renameLabel(a, "Neu")
        docGate.complete(Unit)
        share.join()
        assertEquals(if (failing) "commit failed" else null, failure?.message)
        // Private again after a failure, else shared. Never both.
        assertEquals(listOf(LabelInfo(a, "Neu", !failing, null)), t.labels)
    }

    @Test
    fun `shareLabel shares the name the label has once the label doc is stored`() = renamedWhileShared(false)

    @Test
    fun `a failing shareLabel brings back the label with the name it has now`() = renamedWhileShared(true)

    @Test
    fun `a failed shareLabel leaves only the private label, and it can be shared again`() = tomuTest {
        val memory = MemoryStore()
        val store = FailingStore(memory) { it.deleteLabels.isNotEmpty() }
        val t = startTomu(store)
        t.setDisplayName("Lisa")
        val a = t.createLabel("A")
        val id = t.createList("Liste", listOf(a))
        var failure: Throwable? = null
        val failing = launch { failure = runCatching { t.shareLabel(a) }.exceptionOrNull() }
        runCurrent()
        // The state timer writes the label doc with the ops applied.
        advance(STATE_FLUSH_MS)
        store.gate.complete(Unit)
        failing.join()
        assertEquals("commit failed", failure?.message)
        val only = listOf(LabelInfo(a, "A", false, null))
        assertEquals(only, t.labels)
        t.stop()

        val again = startTomu(memory.reopen())
        assertEquals(only, again.labels)
        assertEquals(listOf(a), again.info(id)!!.labelIds)
        assertEquals(emptyList<Out>(), memory.reopen().outbox().filter { it.doc == a })
        assertEquals(a, parseLink(again.shareLabel(a))!!.docId)
        assertEquals(listOf(LabelInfo(a, "A", true, null)), again.labels)
        assertEquals(listOf("Init", "Meta", "Link"), memory.reopen().outbox().filter { it.doc == a }.types())
    }

    @Test
    fun `two shareLabel calls at once share the label once`() = tomuTest {
        val memory = MemoryStore()
        val docGate = CompletableDeferred<Unit>()
        var shares = 0
        var sharing = false
        val store = object : LocalStore by memory {
            override suspend fun commit(change: Change) {
                // A second commit of the label's ops would fail and take them back, with the `init` of the first.
                if (change.deleteLabels.isNotEmpty() && ++shares > 1) error("commit failed")
                // Holds the first call while it stores the label doc, so that the second one overlaps it.
                if (sharing && change.putDocs.isNotEmpty() && change.deleteLabels.isEmpty()) docGate.await()
                memory.commit(change)
            }
        }
        val t = startTomu(store)
        t.setDisplayName("Lisa")
        val a = t.createLabel("A")
        sharing = true
        val results = mutableListOf<Result<String>>()
        val calls = List(2) { launch { results += runCatching { t.shareLabel(a) } } }
        runCurrent()
        docGate.complete(Unit)
        calls.joinAll()
        assertEquals(listOf(null, null), results.map { it.exceptionOrNull()?.message })
        // Not assertEquals: a failure would print the link with its key.
        assertTrue(results[0].getOrThrow() == results[1].getOrThrow())
        assertEquals(listOf(LabelInfo(a, "A", true, null)), t.labels)
        assertEquals(listOf("Init", "Meta"), memory.reopen().outbox().filter { it.doc == a }.types())
    }

    @Test
    fun `calls that waited for a failed share both fail, and the label can be shared again`() = tomuTest {
        val memory = MemoryStore()
        val store = FailingStore(memory) { it.deleteLabels.isNotEmpty() }
        val t = startTomu(store)
        t.setDisplayName("Lisa")
        val a = t.createLabel("A")
        val failures = mutableListOf<String?>()
        val calls = List(2) { launch { failures += runCatching { t.shareLabel(a) }.exceptionOrNull()?.message } }
        runCurrent()
        store.gate.complete(Unit)
        calls.joinAll()
        assertEquals(listOf("commit failed", "commit failed"), failures)
        assertEquals(listOf(LabelInfo(a, "A", false, null)), t.labels)
        assertTrue(parseLink(t.shareLabel(a))!!.docId == a)
        assertEquals(listOf("Init", "Meta"), memory.reopen().outbox().filter { it.doc == a }.types())
    }

    @Test
    fun `shareLabel needs a display name`() = tomuTest {
        val t = startTomu()
        val label = t.createLabel("Familie")
        assertFails<DisplayNameRequiredException> { t.shareLabel(label) }
        assertEquals(listOf(LabelInfo(label, "Familie", false, null)), t.labels)
        t.stop()
    }

    @Test
    fun `sharing a private label turns it into a label doc with the same id`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        t.setDisplayName("Lisa")
        val label = t.createLabel("Familie")
        val a = t.createList("A", listOf(label))
        val b = t.createList("B", listOf(label))
        val link = t.shareLabel(label)
        assertEquals(label, parseLink(link)!!.docId)
        assertEquals(listOf(LabelInfo(label, "Familie", true, null)), t.labels)
        assertEquals(listOf(listOf(label), listOf(label)), t.lists.map { it.labelIds })
        val out = store.outbox().filter { it.doc == label }
        assertEquals(listOf("Init", "Meta", "Link", "Link"), out.types())
        val meta = out[1].op as Meta
        assertEquals("Familie" to "Lisa", meta.name to meta.owner)
        assertEquals(
            listOf(a to t.keyOf(a), b to t.keyOf(b)),
            out.drop(2).map { it.op as Link }.map { it.list to it.key },
        )
        val count = store.outbox().size
        assertEquals(link, t.shareLabel(label))
        assertEquals(count, store.outbox().size)
        // renaming a shared label keeps the owner
        t.renameLabel(label, "Clan")
        assertEquals("Clan", t.labels[0].name)
        val last = store.outbox().last().op as Meta
        assertEquals("Clan" to "Lisa", last.name to last.owner)
        assertFails<IllegalArgumentException> { t.deleteLabel(label) }
        t.stop()
    }

    @Test
    fun `setListLabels links and unlinks shared labels`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        t.setDisplayName("Lisa")
        val label = t.createLabel("Familie")
        t.shareLabel(label)
        val privateLabel = t.createLabel("Privat")
        val id = t.createList("A")
        t.setListLabels(id, listOf(label, privateLabel))
        assertEquals(listOf(label, privateLabel).sorted(), t.lists[0].labelIds.sorted())
        var out = store.outbox().filter { it.doc == label }
        assertEquals(listOf("Init", "Meta", "Link"), out.types())
        val linked = out[2].op as Link
        assertEquals(id to t.keyOf(id), linked.list to linked.key)
        val linkOpId = out[2].opId

        t.setListLabels(id, listOf(label, privateLabel)) // unchanged: no new ops
        assertEquals(3, store.outbox().count { it.doc == label })

        t.setListLabels(id, listOf(privateLabel))
        assertEquals(listOf(privateLabel), t.lists[0].labelIds)
        out = store.outbox().filter { it.doc == label }
        assertEquals(listOf("Init", "Meta", "Link", "Unlink"), out.types())
        val unlinked = out[3].op as Unlink
        assertEquals(id to listOf(linkOpId), unlinked.list to unlinked.seen)

        assertFails<IllegalArgumentException> { t.setListLabels(id, listOf(newDocId())) }
        t.stop()
    }

    @Test
    fun `deleteList drops the list, unlinks it from shared labels and tombstones it`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        t.setDisplayName("Lisa")
        val label = t.createLabel("Familie")
        val id = t.createList("A", listOf(label))
        val other = t.createList("B")
        val listLink = t.shareList(id)
        val listKey = t.keyOf(id)
        val labelKey = parseLink(t.shareLabel(label))!!.key
        t.deleteList(id)
        val out = store.outbox(mapOf(id to listKey, label to labelKey))
        // The list never reached the server (offline), so nothing about it is sent; the label still hears about it.
        assertEquals(emptyList<Out>(), out.filter { it.doc == id })
        val labelOps = out.filter { it.doc == label }
        assertEquals(listOf("Init", "Meta", "Link", "Unlink"), labelOps.types())
        val link = labelOps.first { it.type == "Link" }
        val unlinked = labelOps[3].op as Unlink
        assertEquals(id to listOf(link.opId), unlinked.list to unlinked.seen)
        assertEquals(listOf(other), t.lists.map { it.id })
        assertNull(t.view(id))
        assertEquals(DocStatus.GONE, t.docStatus(id))
        assertNull(t.openLink(listLink))
        assertEquals(DocStatus.GONE, t.docStatus(id))
        t.stop()
    }

    @Test
    fun `openLink invalid links give null, known lists from a label become origin link`() = tomuTest {
        val store = MemoryStore()
        // A list that came in through a label (origin "label"), seeded before start.
        val known = id22("known")
        val knownKey = newDocKey()
        store.put(seeded(known, Origin.LABEL, knownKey, "Von Lisa"))

        val t = startTomu(store)
        assertEquals(listOf(ListInfo(known, "Von Lisa", emptyList(), null, Origin.LABEL, null)), t.lists)
        assertNull(t.openLink("hello"))
        assertNull(t.openLink("https://example.com/abc#def"))
        assertNull(t.openLink("https://app.tomu.foo/share/$known#short"))

        assertEquals(known, t.openLink(" ${buildLink(known, knownKey)} "))
        assertEquals(Origin.LINK, t.lists[0].origin)

        val fresh = newDocId()
        val freshLink = buildLink(fresh, newDocKey())
        assertEquals(fresh, t.openLink(freshLink))
        assertEquals(DocStatus.LOADING, t.docStatus(fresh))
        assertEquals(fresh, t.openLink(freshLink))

        val own = t.createList("Meine")
        assertEquals(own, t.openLink(t.shareList(own)))
        assertEquals(Origin.OWN, t.info(own)!!.origin)
        t.stop()
    }

    @Test
    fun `folders create, assign, rename, delete moves lists out`() = tomuTest {
        val t = startTomu()
        val f = t.createFolder("Küche")
        val a = t.createList("A", folderId = f)
        val b = t.createList("B")
        assertEquals(listOf(Folder(f, "Küche")), t.folders)
        assertEquals(listOf(null, f), t.lists.map { it.folderId })
        t.setListFolder(b, f)
        assertEquals(listOf(f, f), t.lists.map { it.folderId })
        t.renameFolder(f, "Keller")
        assertEquals(listOf(Folder(f, "Keller")), t.folders)
        t.setListFolder(b, null)
        assertNull(t.info(b)!!.folderId)
        assertFails<IllegalArgumentException> { t.setListFolder(a, "nope") }
        t.deleteFolder(f)
        assertEquals(emptyList<Folder>(), t.folders)
        assertEquals(listOf(null, null), t.lists.map { it.folderId })
        t.stop()
    }

    @Test
    fun `settings and data survive a restart`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        t.setDisplayName("Lisa")
        t.setLargeView(true)
        assertEquals("Lisa", t.state.value.displayName)
        assertTrue(t.state.value.largeView)
        assertFalse(t.state.value.onboarded)
        t.completeOnboarding()
        val label = t.createLabel("Familie")
        val f = t.createFolder("Küche")
        val id = t.createList("Einkauf", listOf(label), f)
        t.addAll(id, "Milch", "Brot")
        val lists = t.lists
        val view = t.view(id)
        t.stop()

        val again = startTomu(store.reopen())
        assertEquals("Lisa", again.state.value.displayName)
        assertTrue(again.state.value.largeView)
        assertTrue(again.state.value.onboarded)
        assertEquals(lists, again.lists)
        assertEquals(view, again.view(id))
        assertEquals(listOf(LabelInfo(label, "Familie", false, null)), again.labels)
        assertEquals(listOf(Folder(f, "Küche")), again.folders)
        again.stop()
    }

    @Test
    fun `two quick large view toggles both count and persist`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        val gate = CompletableDeferred<Unit>()
        store.gate = gate
        val first = launch { t.setLargeView(!t.state.value.largeView) }
        runCurrent()
        assertTrue(t.state.value.largeView)
        val second = launch { t.setLargeView(!t.state.value.largeView) }
        runCurrent()
        assertFalse(t.state.value.largeView)
        gate.complete(Unit)
        first.join()
        second.join()
        assertFalse(t.state.value.largeView)
        t.stop()
        val again = startTomu(store.reopen())
        assertFalse(again.state.value.largeView)
        again.stop()
    }

    @Test
    fun `views are replaced, not mutated, so effects rerun`() = tomuTest {
        val t = startTomu()
        val other = t.createList("B")
        val id = t.createList("A")
        val before = t.state.value
        t.addItem(id, "Milch")
        assertEquals(0, before.views.getValue(id).items.size)
        assertEquals(1, t.view(id)!!.items.size)
        // An unchanged list keeps its view instance.
        assertSame(before.views.getValue(other), t.view(other))
        t.createFolder("Haus")
        assertSame(before.views.getValue(other), t.view(other))
        t.stop()
    }

    @Test
    fun `shareLabel resumes a share that was interrupted after the label doc was stored`() = tomuTest {
        val store = MemoryStore()
        val labelId = newDocId()
        store.commit(
            Change(
                putDocs = listOf(newDocRecord(labelId, newDocKey(), Origin.OWN, DocKind.LABEL).toStored()),
                putLabels = listOf(LocalLabel(labelId, "Familie")),
            ),
        )
        val t = startTomu(store)
        t.setDisplayName("Lisa")
        val link = t.shareLabel(labelId)
        assertEquals(labelId, parseLink(link)!!.docId)
        assertEquals(listOf("Init", "Meta"), store.outbox().types())
        assertEquals(listOf(LabelInfo(labelId, "Familie", true, null)), t.labels)
        val count = store.outbox().size
        assertEquals(link, t.shareLabel(labelId))
        assertEquals(count, store.outbox().size)
        t.stop()
    }

    @Test
    fun `deleteList of a list the server never had clears its outbox and still tombstones it`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        val id = t.createList("A")
        t.deleteList(id)
        assertEquals(emptyList<Out>(), store.outbox())
        assertEquals(DocStatus.GONE, t.docStatus(id))
        assertEquals(SyncStatus.OFFLINE, t.state.value.status)
        t.stop()
    }

    @Test
    fun `deleteList of a created list keeps the drop in the outbox after the record is gone`() = tomuTest {
        val store = MemoryStore()
        val id = id22("created")
        val key = newDocKey()
        store.put(seeded(id, Origin.OWN, key, "A"))
        val t = startTomu(store)
        t.deleteList(id)
        assertEquals(emptyList<ListInfo>(), t.lists)
        assertEquals(DocStatus.GONE, t.docStatus(id))
        assertEquals(listOf("Drop"), store.outbox(mapOf(id to key)).types())
        val snap = store.load()
        assertNull(snap.docs.find { it.id == id })
        assertTrue(id in snap.tombstones)
        t.stop()
    }

    @Test
    fun `setListLabels removing the only shared label of a label-only list makes the list disappear`() = tomuTest {
        val store = MemoryStore()
        val a = id22("labelA")
        val l = id22("listL")
        val kl = newDocKey()
        store.put(labelDoc(a, listOf(l to kl), Origin.LINK, newDocKey()), seeded(l, Origin.LABEL, kl))
        val t = startTomu(store)
        assertEquals(listOf(l), t.lists.map { it.id })
        t.setListLabels(l, emptyList())
        runCurrent()
        assertEquals(emptyList<ListInfo>(), t.lists)
        assertTrue(t.docStatus(l) != DocStatus.LIST)
        t.stop()
    }

    @Test
    fun `deleteList works for a full list no drop op, removed with a tombstone`() = tomuTest {
        val store = MemoryStore()
        val id = id22("fulllist")
        val key = newDocKey()
        store.put(seeded(id, Origin.OWN, key).also { it.full = true })
        val t = startTomu(store)
        t.deleteList(id)
        assertEquals(emptyList<ListInfo>(), t.lists)
        assertEquals(DocStatus.GONE, t.docStatus(id))
        assertEquals(emptyList<Out>(), store.outbox(mapOf(id to key)))
        assertTrue(id in store.load().tombstones)
        t.stop()
    }

    @Test
    fun `setListLabels moving a label-only list from shared label A to B keeps it (links go out before unlinks)`() =
        tomuTest {
            val store = MemoryStore()
            val a = id22("labelA")
            val b = id22("labelB")
            val l = id22("listL")
            val kl = newDocKey()
            val ka = newDocKey()
            val kb = newDocKey()
            val labelB = labelDoc(b, emptyList(), Origin.LINK, kb)
            labelB.apply(id22("metaB"), op("meta", "name" to "B", "owner" to "Max", ts = 2))
            store.put(labelDoc(a, listOf(l to kl), Origin.LINK, ka), labelB, seeded(l, Origin.LABEL, kl))
            val t = startTomu(store)
            val folder = t.createFolder("Haus")
            t.setListFolder(l, folder)
            val priv = t.createLabel("Privat")
            t.setListLabels(l, listOf(a, priv))

            t.setListLabels(l, listOf(b, priv))
            advance(50) // let the queued reconcile run
            assertEquals(DocStatus.LIST, t.docStatus(l))
            assertEquals(1, t.lists.size)
            assertEquals(l to folder, t.lists[0].id to t.lists[0].folderId)
            assertEquals(listOf(b, priv).sorted(), t.lists[0].labelIds.sorted())
            val out = store.outbox(mapOf(a to ka, b to kb))
            assertEquals(listOf(b to "Link", a to "Unlink"), out.map { it.doc to it.type })
            t.stop()
        }

    @Test
    fun `deleteList skips full labels no unlink is queued there, the list is still removed`() = tomuTest {
        val store = MemoryStore()
        val a = id22("fulllabel")
        val l = id22("listL")
        val kl = newDocKey()
        val ka = newDocKey()
        val label = labelDoc(a, listOf(l to kl), Origin.LINK, ka).also { it.full = true }
        store.put(label, seeded(l, Origin.OWN, kl))
        val t = startTomu(store)
        t.deleteList(l)
        assertEquals(DocStatus.GONE, t.docStatus(l))
        val out = store.outbox(mapOf(a to ka, l to kl))
        assertEquals(listOf(l to "Drop"), out.map { it.doc to it.type })
        t.stop()
    }

    @Test
    fun `setListLabels refuses to link or unlink at a full label before changing anything`() = tomuTest {
        val store = MemoryStore()
        val a = id22("fulllabel")
        val l = id22("listL")
        val kl = newDocKey()
        val label = labelDoc(a, listOf(l to kl), Origin.LINK, newDocKey())
        label.apply(id22("metaA"), op("meta", "name" to "A", "owner" to "Max", ts = 2))
        label.full = true
        store.put(label, seeded(l, Origin.OWN, kl))
        val t = startTomu(store)
        val priv = t.createLabel("Privat")
        val failure = assertFails<IllegalStateException> { t.setListLabels(l, listOf(priv)) }
        assertTrue("full" in failure.message!!)
        assertEquals(listOf(a), t.lists[0].labelIds)
        t.stop()
    }

    // ---- label keys and "shared wins" (port of apps/web/test/shared-labels.test.ts) ----

    private suspend fun MemoryStore.labelKeyOf(id: String): String? = load().labels.first { it.id == id }.key

    /** An initialised list under the private labels `labels`. */
    private fun titledList(id: String, title: String, vararg labels: String) =
        seeded(id, title = title).also { it.labels = labels.toList() }

    private suspend fun MemoryStore.seed(docs: List<DocRecord>, vararg labels: LocalLabel) =
        commit(Change(putDocs = docs.map { it.toStored() }, putLabels = labels.toList()))

    @Test
    fun `a new label has a key, renaming keeps it and sharing uses it`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        t.setDisplayName("Lisa")
        val id = t.createLabel("Familie")
        val key = store.labelKeyOf(id)
        assertTrue(key != null && DocKey.import(key) != null)
        t.renameLabel(id, "Verwandte")
        // Not assertEquals: a failure would print the key.
        assertTrue(store.labelKeyOf(id) == key)
        assertTrue(parseLink(t.shareLabel(id))!!.key == key)
        assertEquals(emptyList<Unassigned>(), t.state.value.unassigned)
    }

    @Test
    fun `a label from before labels had keys keeps none when renamed, and can be shared`() = tomuTest {
        val store = MemoryStore()
        val id = newDocId()
        store.seed(emptyList(), LocalLabel(id, "Alt"))
        val t = startTomu(store)
        t.setDisplayName("Lisa")
        t.renameLabel(id, "Neu")
        assertEquals(listOf(LocalLabel(id, "Neu")), store.load().labels)
        assertNotNull(DocKey.import(parseLink(t.shareLabel(id))!!.key))
    }

    @Test
    fun `labelKey is the label's own key, else that of an interrupted share, else a new one`() {
        val id = newDocId()
        val key = newDocKey()
        val own = newDocRecord(id, newDocKey(), Origin.OWN, DocKind.LABEL)
        assertTrue(labelKey(LocalLabel(id, "A", key), own) == key)
        assertTrue(labelKey(LocalLabel(id, "A"), own) == own.key)
        val fresh = labelKey(LocalLabel(id, "A"), null)
        assertNotNull(DocKey.import(fresh))
        assertFalse(fresh == own.key)
        // Shared records are not an interrupted share: their key is not the private label's to take.
        assertFalse(labelKey(LocalLabel(id, "A"), labelDoc(id, emptyList(), Origin.OWN, own.key)) == own.key)
        assertFalse(labelKey(LocalLabel(id, "A"), newDocRecord(id, own.key, Origin.LINK, null)) == own.key)
    }

    @Test
    fun `a label is shared with an initialised label doc, or a record that is not own`() {
        val id = newDocId()
        assertFalse(newDocRecord(id, TEST_KEY, Origin.OWN, DocKind.LABEL).isSharedLabel)
        assertFalse(newDocRecord(id, TEST_KEY, Origin.OWN, null).isSharedLabel)
        assertTrue(labelDoc(id, emptyList(), Origin.OWN).isSharedLabel)
        assertTrue(newDocRecord(id, TEST_KEY, Origin.LINK, null).isSharedLabel)
        assertTrue(newDocRecord(id, TEST_KEY, Origin.LABEL, DocKind.LABEL).isSharedLabel)
    }

    @Test
    fun `opening the link of a private label removes it and writes no ops, nothing is reported yet`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        val id = t.createLabel("Familie")
        val other = t.createLabel("Arbeit")
        val a = t.createList("Wochenende", listOf(id, other))
        val b = t.createList("Geburtstag", listOf(id))
        t.createList("Privat")
        val before = store.outbox()

        t.openLink(buildLink(id, newDocKey()))
        assertEquals(listOf(other), t.labels.map { it.id })
        assertEquals(listOf(other), t.info(a)!!.labelIds)
        assertEquals(emptyList<String>(), t.info(b)!!.labelIds)
        // Who is in the label is unknown until it arrives.
        assertEquals(emptyList<Unassigned>(), t.state.value.unassigned)
        t.stop()

        val again = store.reopen()
        // Without the entries of the link's record, which has no key to read them with: there are none.
        assertEquals(before, again.outbox())
        assertEquals(listOf(other), again.load().labels.map { it.id })
        assertTrue(again.load().docs.none { id in it.labels })
    }

    @Test
    fun `lists are reported only once the opened label has caught up, without those in it`() = tomuTest {
        val store = MemoryStore()
        val transport = FakeTransport()
        val id = newDocId()
        val key = newDocKey()
        val inside = id22("inside")
        val outside = id22("outside")
        store.seed(
            listOf(titledList(inside, "Drin", id), titledList(outside, "Draussen", id)),
            LocalLabel(id, "Familie", key),
        )
        val t = startTomu(store, transport)
        t.foreground()
        transport.last().open()
        runCurrent()
        t.openLink(buildLink(id, key))
        runCurrent()
        assertEquals(emptyList<LabelInfo>(), t.labels)
        assertEquals(emptyList<String>(), t.info(inside)!!.labelIds)
        assertEquals(emptyList<Unassigned>(), t.state.value.unassigned)
        val theirs = encrypted(
            id,
            key,
            listOf(
                id22("init") to op("init", "kind" to "label"),
                id22("meta") to op("meta", "name" to "Sippe", "owner" to "Max", ts = 2),
                id22("link") to op("link", "list" to inside, "key" to TEST_KEY, ts = 3),
            ),
        )

        // The first page holds the init, not yet the links.
        transport.last().receive(ops(id, theirs.take(2), 3))
        runCurrent()
        assertEquals(listOf("Sippe"), t.labels.map { it.name })
        assertEquals(emptyList<Unassigned>(), t.state.value.unassigned)
        // Losing the connection in the middle is not catching up.
        t.background()
        t.createFolder("Neu")
        assertEquals(emptyList<Unassigned>(), t.state.value.unassigned)

        t.foreground()
        runCurrent()
        transport.last().open()
        runCurrent()
        transport.last().receive(ops(id, theirs.drop(2), 3))
        runCurrent()
        assertEquals(listOf(Unassigned("Draussen", "Familie")), t.state.value.unassigned)
        assertEquals(listOf(id), t.info(inside)!!.labelIds)
        // Reported once: later changes of the label add nothing.
        t.createList("Spaeter", listOf(id))
        assertEquals(listOf(Unassigned("Draussen", "Familie")), t.state.value.unassigned)
        t.dismissUnassigned()
        assertEquals(emptyList<Unassigned>(), t.state.value.unassigned)
    }

    @Test
    fun `at start an initialised label doc removes the private label, lists in the label are not reported`() =
        tomuTest {
            val store = MemoryStore()
            val id = newDocId()
            val inside = id22("inside")
            val outside = id22("outside")
            store.seed(
                listOf(
                    labelDoc(id, listOf(inside to newDocKey()), Origin.OWN),
                    titledList(inside, "Drin", id),
                    titledList(outside, "Draussen", id),
                ),
                LocalLabel(id, "Familie", newDocKey()),
            )
            val t = startTomu(store)
            assertEquals(listOf(id to true), t.labels.map { it.id to it.shared })
            assertEquals(listOf(id), t.info(inside)!!.labelIds)
            assertEquals(emptyList<String>(), t.info(outside)!!.labelIds)
            assertEquals(listOf(Unassigned("Draussen", "Familie")), t.state.value.unassigned)
            t.stop()
            val snap = store.reopen().load()
            assertTrue(snap.labels.isEmpty())
            assertTrue(snap.docs.all { it.labels.isEmpty() })
            assertTrue(snap.outbox.isEmpty())
        }

    @Test
    fun `ops of another device that shared the label remove the private label`() = tomuTest {
        val store = MemoryStore()
        val transport = FakeTransport()
        val id = newDocId()
        val key = newDocKey()
        val list = id22("list")
        // An interrupted share: the record is here and on the server, without content.
        val rec = newDocRecord(id, key, Origin.OWN, DocKind.LABEL).also { it.created = true }
        store.seed(listOf(rec, titledList(list, "Liste", id)), LocalLabel(id, "Familie", key))
        val t = startTomu(store, transport)
        assertEquals(listOf(LabelInfo(id, "Familie", false, null)), t.labels)
        t.foreground()
        transport.last().open()
        runCurrent()
        val theirs = encrypted(
            id,
            key,
            listOf(
                id22("init") to op("init", "kind" to "label"),
                id22("meta") to op("meta", "name" to "Sippe", "owner" to "Max", ts = 2),
            ),
        )
        transport.last().receive(ops(id, theirs, 2))
        runCurrent()
        assertEquals(listOf(Unassigned("Liste", "Familie")), t.state.value.unassigned)
        assertEquals(listOf(LabelInfo(id, "Sippe", true, null)), t.labels)
        assertEquals(emptyList<String>(), t.info(list)!!.labelIds)
        t.stop()
        val snap = store.reopen().load()
        assertTrue(snap.labels.isEmpty())
        assertTrue(snap.outbox.isEmpty())
    }

    @Test
    fun `an own record without content keeps the private label, and nothing is linked into it`() = tomuTest {
        val store = MemoryStore()
        val id = newDocId()
        val key = newDocKey()
        val list = id22("list")
        store.seed(
            listOf(newDocRecord(id, key, Origin.OWN, DocKind.LABEL), titledList(list, "Liste")),
            LocalLabel(id, "Familie", key),
        )
        val t = startTomu(store)
        assertEquals(listOf(LabelInfo(id, "Familie", false, null)), t.labels)
        t.setListLabels(list, listOf(id))
        assertEquals(listOf(id), t.info(list)!!.labelIds)
        val other = t.createList("Neu", listOf(id))
        assertEquals(listOf(id), t.info(other)!!.labelIds)
        assertTrue(store.outbox().none { it.doc == id })
        assertEquals(emptyList<Unassigned>(), t.state.value.unassigned)
    }

    @Test
    fun `a failing settle keeps the label gone, without a retry loop, and settles at the next start`() = tomuTest {
        val memory = MemoryStore()
        val id = newDocId()
        val list = id22("list")
        memory.seed(listOf(titledList(list, "Liste", id)), LocalLabel(id, "Familie", newDocKey()))
        var tries = 0
        val store = object : LocalStore by memory {
            override suspend fun commit(change: Change) {
                if (change.deleteLabels.isEmpty()) return memory.commit(change)
                tries++
                error("commit failed")
            }
        }
        // The label never arrives, so there is nothing to report.
        val none = emptyList<Unassigned>()
        val warnings = warningsOf {
            val t = startTomu(store)
            t.openLink(buildLink(id, newDocKey()))
            advance(1_000)
            assertEquals(1, tries)
            assertEquals(emptyList<LabelInfo>(), t.labels)
            assertEquals(emptyList<String>(), t.info(list)!!.labelIds)
            assertEquals(none, t.state.value.unassigned)
            t.stop()
        }
        assertEquals(listOf("could not save the removal of a shared label"), warnings)

        val again = startTomu(memory.reopen())
        assertEquals(emptyList<LabelInfo>(), again.labels)
        assertEquals(none, again.state.value.unassigned)
        again.stop()
        assertTrue(memory.reopen().load().labels.isEmpty())
    }

    @Test
    fun `shareLabel writes nothing into a doc that came from a link`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        t.setDisplayName("Lisa")
        val id = t.createLabel("Familie")
        val key = newDocKey()
        // Shared while the link's record is still being stored.
        val gate = CompletableDeferred<Unit>()
        store.gate = gate
        val opening = launch { t.openLink(buildLink(id, key)) }
        runCurrent()
        var link = ""
        val sharing = launch { link = t.shareLabel(id) }
        runCurrent()
        gate.complete(Unit)
        opening.join()
        sharing.join()
        assertTrue(parseLink(link)!!.key == key)
        assertTrue(store.load().outbox.isEmpty())
        assertEquals(emptyList<LabelInfo>(), t.labels)
    }

    private class Sharing(
        val tomu: Tomu,
        val memory: MemoryStore,
        val store: FailingStore,
        val socket: FakeSocket,
        val id: String,
        val key: String,
        val list: String,
    )

    /** A client with the private label "Familie" over one list, ready to share it, on an open fake socket. */
    private suspend fun TestScope.sharing(): Sharing {
        val memory = MemoryStore()
        val id = newDocId()
        val key = newDocKey()
        val list = id22("list")
        memory.seed(listOf(titledList(list, "Liste", id)), LocalLabel(id, "Familie", key))
        // The commit that removes the private label (the one of the share) hangs, then fails.
        val store = FailingStore(memory) { it.deleteLabels.isNotEmpty() }
        val transport = FakeTransport()
        val t = startTomu(store, transport)
        t.setDisplayName("Lisa")
        t.foreground()
        transport.last().open()
        runCurrent()
        return Sharing(t, memory, store, transport.last(), id, key, list)
    }

    @Test
    fun `a failing share keeps the label shared when another device shared it meanwhile`() = tomuTest {
        val s = sharing()
        val t = s.tomu
        var failure: Throwable? = null
        val failing = launch { failure = runCatching { t.shareLabel(s.id) }.exceptionOrNull() }
        runCurrent()
        // The other device's ops are older than ours, so ours win over its name while they last.
        val theirs = encrypted(
            s.id,
            s.key,
            listOf(
                id22("init") to op("init", "kind" to "label"),
                id22("meta") to op("meta", "name" to "Sippe", "owner" to "Max"),
            ),
        )
        s.socket.receive(ops(s.id, theirs, 2))
        // Long enough for the state timer to write the doc with lastSeq past those ops.
        advance(STATE_FLUSH_MS)
        val sent = s.socket.sent.size
        s.store.gate.complete(Unit)
        failing.join()
        runCurrent()

        assertEquals("commit failed", failure?.message)
        assertEquals(listOf(s.id to true), t.labels.map { it.id to it.shared })
        assertEquals(emptyList<String>(), t.info(s.list)!!.labelIds)
        // Its name lost against ours, which are gone: everything is fetched again.
        assertTrue(ClientMessage.Subscribe(listOf(s.id to 0L)) in s.socket.sent.drop(sent))
        s.socket.receive(ops(s.id, theirs, 2))
        runCurrent()
        val shared = listOf(LabelInfo(s.id, "Sippe", true, null))
        assertEquals(shared, t.labels)
        // Only now is it known who is in the label.
        assertEquals(listOf(Unassigned("Liste", "Familie")), t.state.value.unassigned)
        t.stop()

        val again = startTomu(s.memory.reopen())
        assertEquals(shared, again.labels)
        again.stop()
        assertTrue(s.memory.reopen().load().labels.isEmpty())
    }

    @Test
    fun `an own op written during a failing share does not count as another device's`() = tomuTest {
        val s = sharing()
        val t = s.tomu
        var failure: Throwable? = null
        val failing = launch { failure = runCatching { t.shareLabel(s.id) }.exceptionOrNull() }
        runCurrent()
        val renaming = launch { t.renameLabel(s.id, "Neu") }
        runCurrent()
        s.store.gate.complete(Unit)
        failing.join()
        renaming.join()
        assertEquals("commit failed", failure?.message)
        assertEquals(listOf(LabelInfo(s.id, "Familie", false, null)), t.labels)
        assertEquals(emptyList<Unassigned>(), t.state.value.unassigned)
    }

    // ---- entry order ----

    /** Stores a list whose entries come from `add` ops with the given pos (null: an entry from before ordering). */
    private suspend fun seedOrdered(store: MemoryStore, vararg entries: Pair<String, String?>): String {
        val id = id22("ordered")
        val rec = seeded(id, title = "Alt")
        entries.forEachIndexed { n, (item, pos) ->
            val fields = listOfNotNull("item" to item, "text" to item, pos?.let { "pos" to it })
            rec.apply(id22("a$n"), op("add", *fields.toTypedArray(), ts = 3L + n))
        }
        store.put(rec)
        return id
    }

    private fun uuid() = UUID.randomUUID().toString()

    private fun Tomu.itemIds(id: String) = view(id)!!.items.map { it.id }

    @Test
    fun `moveItem on a new list sends one move`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        val id = t.createList("Einkauf")
        val (a, b, c) = t.addAll(id, "a", "b", "c")
        assertEquals(listOf("a", "b", "c"), t.texts(id))
        assertTrue(store.outbox().filter { it.type == "Add" }.all { (it.op as Add).pos != null })
        val before = store.outbox().size
        t.moveItem(id, c, null, a)
        assertEquals(listOf("c", "a", "b"), t.texts(id))
        val out = store.outbox()
        assertEquals(before + 1, out.size)
        assertEquals(c, (out.last().op as Move).item)
        t.moveItem(id, a, b, null)
        assertEquals(listOf("c", "b", "a"), t.texts(id))
        t.stop()
    }

    @Test
    fun `entries without pos a new entry goes last, the first move gives every entry a pos`() = tomuTest {
        val store = MemoryStore()
        val (x, y, z) = listOf(uuid(), uuid(), uuid())
        val id = seedOrdered(store, x to null, y to null, z to null)
        val t = startTomu(store)
        assertEquals(listOf(x, y, z), t.itemIds(id))
        val neu = t.addItem(id, "neu")!!
        assertEquals(listOf(x, y, z, neu), t.itemIds(id))
        val adds = store.outbox().filter { it.type == "Add" }
        assertEquals(1, adds.size)
        assertNull((adds[0].op as Add).pos)

        t.moveItem(id, neu, null, x)
        assertEquals(listOf(neu, x, y, z), t.itemIds(id))
        val moves = store.outbox().filter { it.type == "Move" }
        assertEquals(listOf(neu, x, y, z).sorted(), moves.map { (it.op as Move).item }.sorted())
        t.stop()
    }

    @Test
    fun `moving within the ticked zone uses the global order`() = tomuTest {
        val t = startTomu()
        val id = t.createList("Einkauf")
        val (a, b, c) = t.addAll(id, "a", "b", "c")
        t.setChecked(id, a, true)
        t.setChecked(id, b, true)
        assertEquals(listOf("c" to false, "a" to true, "b" to true), t.view(id)!!.items.map { it.text to it.checked })
        t.moveItem(id, b, null, a)
        assertEquals(listOf("c", "b", "a"), t.texts(id))
        t.setChecked(id, b, false)
        assertEquals(listOf("b", "c", "a"), t.texts(id))
        assertNotNull(c)
        t.stop()
    }

    @Test
    fun `equal keys from concurrent moves a drag between them gives distinct ordered keys`() = tomuTest {
        val store = MemoryStore()
        val (p, q, x) = listOf(uuid(), uuid(), uuid())
        val id = seedOrdered(store, p to "V", q to "V", x to "m")
        val t = startTomu(store)
        val (first, second) = t.itemIds(id)
        assertEquals(listOf(first, second, x), t.itemIds(id))
        t.moveItem(id, x, first, second)
        assertEquals(listOf(first, x, second), t.itemIds(id))
        val pos = mutableMapOf(p to "V", q to "V", x to "m")
        for (e in store.outbox()) (e.op as? Move)?.let { pos[it.item] = it.pos }
        val ordered = listOf(first, x, second).map { pos.getValue(it) }
        assertEquals(3, ordered.toSet().size)
        assertEquals(ordered.sorted(), ordered)
        t.stop()
    }

    @Test
    fun `no key fits between long neighbours reassign keeps every key within the limit`() = tomuTest {
        val store = MemoryStore()
        val (p, q, x) = listOf(uuid(), uuid(), uuid())
        val longPos = "1" + "0".repeat(62) + "1"
        val id = seedOrdered(store, p to "1", q to longPos, x to "m")
        val t = startTomu(store)
        assertEquals(listOf(p, q, x), t.itemIds(id))
        t.moveItem(id, x, p, q)
        assertEquals(listOf(p, x, q), t.itemIds(id))
        val moves = store.outbox().mapNotNull { it.op as? Move }
        assertTrue(moves.size > 1)
        for (m in moves) assertTrue(m.pos.length <= MAX_POS)
        t.stop()
    }

    @Test
    fun `moveItem rejects unknown input and ignores a move to the current place`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        val id = t.createList("Einkauf")
        val (a, b, c) = t.addAll(id, "a", "b", "c")
        val count = store.outbox().size
        assertFails<IllegalArgumentException> { t.moveItem(id, uuid(), null, a) }
        assertFails<IllegalArgumentException> { t.moveItem(newDocId(), a, null, b) }
        assertFails<IllegalArgumentException> { t.moveItem(id, a, uuid(), b) }
        assertFails<IllegalArgumentException> { t.moveItem(id, a, a, b) }
        assertFails<IllegalArgumentException> { t.moveItem(id, a, null, a) }
        t.deleteItem(id, c)
        assertFails<IllegalArgumentException> { t.moveItem(id, c, null, a) }
        val afterDel = store.outbox().size
        assertEquals(count + 1, afterDel)
        t.moveItem(id, b, a, null)
        t.moveItem(id, a, null, b)
        assertEquals(afterDel, store.outbox().size)
        assertEquals(listOf("a", "b"), t.texts(id))
        t.stop()
    }

    // ---- overview order ----

    @Test
    fun `new lists go first, reorderLists renumbers a group, and the next list goes above it`() = tomuTest {
        val t = startTomu()
        val a = t.createList("A")
        val b = t.createList("B")
        assertEquals(listOf("B", "A"), t.titles())
        t.reorderLists(listOf(a, b))
        assertEquals(listOf("A", "B"), t.titles())
        t.createList("C")
        assertEquals(listOf("C", "A", "B"), t.titles())
        t.stop()
    }

    @Test
    fun `reorderLists reuses the rank values of its group and leaves other lists alone`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        val f = t.createFolder("Küche")
        val a = t.createList("A", folderId = f)
        val x = t.createList("X")
        val b = t.createList("B", folderId = f)
        val before = store.ranks()
        t.reorderLists(listOf(a, b))
        val after = store.ranks()
        assertEquals(before[b], after[a])
        assertEquals(before[a], after[b])
        assertEquals(before[x], after[x])
        t.stop()
    }

    @Test
    fun `the order survives a restart`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        val a = t.createList("A")
        val b = t.createList("B")
        t.reorderLists(listOf(a, b))
        t.stop()
        val again = startTomu(store.reopen())
        assertEquals(listOf("A", "B"), again.titles())
        again.stop()
    }

    @Test
    fun `openLink gives a new list the top rank a list that is already known keeps its place`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        val a = t.createList("A")
        val b = t.createList("B")
        val id = newDocId()
        t.openLink(buildLink(id, newDocKey()))
        val ranks = store.ranks()
        assertTrue(ranks.getValue(id) < minOf(ranks.getValue(a), ranks.getValue(b)))
        assertEquals(a, t.openLink(t.shareList(a)))
        assertEquals(ranks, store.ranks())
        t.stop()
    }

    @Test
    fun `setListFolder keeps the order`() = tomuTest {
        val t = startTomu()
        val f = t.createFolder("Küche")
        val a = t.createList("A")
        t.createList("B")
        t.setListFolder(a, f)
        t.setListFolder(a, null)
        assertEquals(listOf("B", "A"), t.titles())
        t.stop()
    }

    @Test
    fun `reorderLists rejects an unknown id and changes nothing`() = tomuTest {
        val t = startTomu()
        val a = t.createList("A")
        val b = t.createList("B")
        assertFails<IllegalArgumentException> { t.reorderLists(listOf(a, "unknown")) }
        assertFails<IllegalArgumentException> { t.reorderLists(listOf("unknown")) }
        assertEquals(listOf("B", "A"), t.titles())
        t.reorderLists(listOf(b, a))
        assertEquals(listOf("B", "A"), t.titles())
        t.stop()
    }

    @Test
    fun `reorderLists renumbers a group whose ranks are equal, so the drag is not lost`() = tomuTest {
        val store = MemoryStore()
        val ids = listOf(id22("tieA"), id22("tieB"), id22("tieC"))
        store.put(*ids.mapIndexed { n, id -> seeded(id, title = "L$n").also { it.rank = 7 } }.toTypedArray())
        val t = startTomu(store)
        val wanted = t.lists.map { it.id }.reversed()
        t.reorderLists(wanted)
        assertEquals(wanted, t.lists.map { it.id })
        val ranks = store.ranks()
        assertEquals(listOf(7L, 8L, 9L), wanted.map { ranks[it] })
        t.stop()
    }

    @Test
    fun `moveItem commits nothing when the fresh keys equal the stored ones`() = tomuTest {
        val memory = MemoryStore()
        var commits = 0
        val counting = object : LocalStore by memory {
            override suspend fun commit(change: Change) {
                commits++
                memory.commit(change)
            }
        }
        val items = listOf(uuid(), uuid(), uuid(), uuid())
        val (a, b, c) = items
        val keys = spreadKeys(4)
        val id = seedOrdered(memory, *items.mapIndexed { i, item -> item to keys[i] }.toTypedArray())
        val t = startTomu(counting)
        commits = 0
        // Neighbours out of order (a stale drop): the entry lands where it already is, with the keys it already has.
        t.moveItem(id, c, b, a)
        assertEquals(0, commits)
        assertEquals(items, t.itemIds(id))
        t.stop()
    }

    // ---- wastebin ----

    @Test
    fun `binList moves a list from lists to bin with a fixed purge time restoreList brings it back in place`() =
        tomuTest {
            val clock = FakeClock(1000)
            val t = startTomu(now = clock.now)
            t.setBinDays(7)
            val a = t.createList("A")
            val b = t.createList("B")
            val c = t.createList("C")
            val order = t.lists.map { it.id }
            assertEquals(3, order.size)
            val middle = order[1]
            assertTrue(middle in listOf(a, b, c))
            t.binList(middle)
            assertEquals(listOf(order[0], order[2]), t.lists.map { it.id })
            assertEquals(1, t.bin.size)
            assertEquals(middle, t.bin[0].id)
            assertEquals(1000 + 7 * DAY, t.bin[0].binUntil)
            assertNotNull(t.view(middle))
            assertEquals(1000 + 7 * DAY, t.info(middle)!!.binUntil)
            assertNull(t.info(order[0])!!.binUntil)
            assertNull(t.info(newDocId()))
            // Binning again does not move the deadline.
            clock.time += 5000
            t.binList(middle)
            assertEquals(1000 + 7 * DAY, t.bin[0].binUntil)
            t.restoreList(middle)
            assertEquals(order, t.lists.map { it.id })
            assertEquals(emptyList<ListInfo>(), t.bin)
            assertNull(t.info(middle)!!.binUntil)
            // Restoring a list that is not binned does nothing.
            t.restoreList(middle)
            assertEquals(order, t.lists.map { it.id })
            t.stop()
        }

    @Test
    fun `bin lists the soonest deadline first`() = tomuTest {
        val clock = FakeClock(0)
        val t = startTomu(now = clock.now)
        t.setBinDays(30)
        val a = t.createList("A")
        val b = t.createList("B")
        t.binList(a)
        clock.time += 1000
        t.setBinDays(7)
        t.binList(b)
        // b: 1000 + 7 days is sooner than a: 0 + 30 days.
        assertEquals(listOf(b, a), t.bin.map { it.id })
        t.stop()
    }

    @Test
    fun `changing binDays does not move an existing deadline`() = tomuTest {
        val t = startTomu(now = { 5000 })
        t.setBinDays(30)
        val id = t.createList("A")
        t.binList(id)
        assertEquals(5000 + 30 * DAY, t.bin[0].binUntil)
        t.setBinDays(7)
        assertEquals(5000 + 30 * DAY, t.bin[0].binUntil)
        t.setBinDays(0)
        assertEquals(0, t.state.value.binDays)
        assertEquals(listOf(id), t.bin.map { it.id })
        assertEquals(5000 + 30 * DAY, t.bin[0].binUntil)
        t.stop()
    }

    @Test
    fun `setBinDays rejects values other than 0, 7 and 30`() = tomuTest {
        val t = startTomu()
        assertFails<IllegalArgumentException> { t.setBinDays(5) }
        assertEquals(0, t.state.value.binDays)
        t.stop()
    }

    @Test
    fun `binList refuses while the bin is off`() = tomuTest {
        val t = startTomu()
        val id = t.createList("A")
        val failure = assertFails<IllegalStateException> { t.binList(id) }
        assertEquals("the wastebin is off", failure.message)
        assertEquals(listOf(id), t.lists.map { it.id })
        assertEquals(emptyList<ListInfo>(), t.bin)
        t.stop()
    }

    @Test
    fun `bin state and binDays survive a restart`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store, now = { 1000 })
        t.setBinDays(7)
        val id = t.createList("A")
        t.binList(id)
        t.stop()
        val again = startTomu(store.reopen(), now = { 1000 })
        assertEquals(7, again.state.value.binDays)
        assertEquals(emptyList<ListInfo>(), again.lists)
        assertEquals(listOf(id), again.bin.map { it.id })
        assertEquals(1000 + 7 * DAY, again.bin[0].binUntil)
        again.stop()
    }

    /** Seeds a list from others with one queued op in the outbox. */
    private suspend fun seedLinkList(store: MemoryStore, id: String, key: String) {
        val env = encryptOp(id, DocKey.import(key)!!, op("title", "text" to "Fremd", ts = 3))
        store.commit(
            Change(
                putDocs = listOf(seeded(id, Origin.LINK, key, "Fremd").toStored()),
                addOutbox = listOf(PendingOp(id, env)),
            ),
        )
    }

    @Test
    fun `forgetList removes a list from others locally, sends nothing new and keeps queued ops`() = tomuTest {
        val store = MemoryStore()
        val l = id22("listL")
        val key = newDocKey()
        seedLinkList(store, l, key)
        val t = startTomu(store)
        val before = store.outbox(mapOf(l to key))
        assertEquals(1, before.size)
        t.forgetList(l)
        assertEquals(emptyList<ListInfo>(), t.lists)
        assertNull(t.view(l))
        assertEquals(DocStatus.REMOVED, t.docStatus(l))
        assertEquals(before, store.outbox(mapOf(l to key)))
        t.stop()
    }

    @Test
    fun `forgetList refuses own lists`() = tomuTest {
        val t = startTomu()
        val id = t.createList("A")
        val failure = assertFails<IllegalArgumentException> { t.forgetList(id) }
        assertEquals("own lists are deleted, not removed", failure.message)
        assertEquals(listOf(id), t.lists.map { it.id })
        t.stop()
    }

    @Test
    fun `purgeList deletes own lists for everyone and forgets lists from others`() = tomuTest {
        val store = MemoryStore()
        val own = id22("created")
        val ownKey = newDocKey()
        val l = id22("listL")
        val linkKey = newDocKey()
        store.put(seeded(own, Origin.OWN, ownKey, "A"))
        seedLinkList(store, l, linkKey)
        val t = startTomu(store)
        t.setBinDays(7)
        t.binList(own)
        val before = store.outbox(mapOf(l to linkKey))
        t.purgeList(own)
        assertEquals(emptyList<ListInfo>(), t.bin)
        assertEquals(DocStatus.GONE, t.docStatus(own))
        val out = store.outbox(mapOf(own to ownKey))
        assertEquals(listOf("Drop"), out.filter { it.doc == own }.types())
        assertEquals(1, out.count { it.doc == l })
        // A binned list from others: forgotten, nothing new queued.
        t.binList(l)
        assertEquals(listOf(l), t.bin.map { it.id })
        t.purgeList(l)
        assertEquals(emptyList<ListInfo>(), t.bin)
        assertEquals(DocStatus.REMOVED, t.docStatus(l))
        assertEquals(before, store.outbox(mapOf(own to ownKey, l to linkKey)).filter { it.doc == l })
        t.stop()
    }

    // ---- purge and links that bring lists back ----

    /** Stores an initialised list with a bin time. */
    private suspend fun seedBinned(
        store: MemoryStore,
        id: String,
        origin: Origin,
        binUntil: Long,
        key: String = newDocKey(),
        dropped: Boolean = false,
    ) {
        val rec = seeded(id, origin, key, id.take(4))
        if (dropped) rec.apply(id22("i3"), op("drop", ts = 3))
        rec.binUntil = binUntil
        store.put(rec)
    }

    @Test
    fun `a list whose bin time has passed is purged on start`() = tomuTest {
        val store = MemoryStore()
        val own = id22("ownbin")
        val link = id22("linkbin")
        seedBinned(store, own, Origin.OWN, 5)
        seedBinned(store, link, Origin.LINK, 5)
        val t = startTomu(store, now = { 10 })
        t.foreground()
        assertEquals(emptyList<ListInfo>(), t.lists)
        assertEquals(emptyList<ListInfo>(), t.bin)
        assertEquals(DocStatus.GONE, t.docStatus(own))
        assertEquals(DocStatus.REMOVED, t.docStatus(link))
        t.stop()
    }

    @Test
    fun `purgeDue leaves lists whose time has not come`() = tomuTest {
        val clock = FakeClock(10)
        val store = MemoryStore()
        val link = id22("linkbin")
        seedBinned(store, link, Origin.LINK, 20)
        val t = startTomu(store, now = clock.now)
        assertEquals(listOf(link), t.bin.map { it.id })
        t.purgeDue()
        assertEquals(listOf(link), t.bin.map { it.id })
        clock.time += 10
        t.purgeDue()
        assertEquals(emptyList<ListInfo>(), t.bin)
        assertEquals(DocStatus.REMOVED, t.docStatus(link))
        t.stop()
    }

    @Test
    fun `a list restored while a purge run is on its way is kept`() = tomuTest {
        val clock = FakeClock(10)
        val store = MemoryStore()
        val first = id22("firstbin")
        val own = id22("ownbin")
        seedBinned(store, first, Origin.LINK, 20)
        seedBinned(store, own, Origin.OWN, 21)
        val t = startTomu(store, now = clock.now)
        clock.time = 30
        val gate = CompletableDeferred<Unit>()
        store.gate = gate
        val run = launch { t.purgeDue() }
        runCurrent()
        // The purge of the first list hangs in its commit; the second is still to come.
        val restoring = launch { t.restoreList(own) }
        runCurrent()
        gate.complete(Unit)
        run.join()
        restoring.join()
        assertEquals(DocStatus.REMOVED, t.docStatus(first))
        assertEquals(listOf(own), t.lists.map { it.id })
        assertEquals(emptyList<Out>(), store.outbox())
        t.stop()
    }

    @Test
    fun `one failing purge does not stop the others or the start`() = tomuTest {
        val store = MemoryStore()
        val bad = id22("badbin")
        val link = id22("linkbin")
        seedBinned(store, bad, Origin.OWN, 5, key = "x")
        seedBinned(store, link, Origin.LINK, 5)
        val warnings = warningsOf {
            val t = startTomu(store, now = { 10 })
            t.foreground()
            assertEquals(DocStatus.REMOVED, t.docStatus(link))
            assertEquals(listOf(bad), t.bin.map { it.id })
            t.stop()
        }
        assertTrue("purging list $bad failed" in warnings)
    }

    @Test
    fun `a binned own list dropped elsewhere leaves the bin and purgeDue does not throw`() = tomuTest {
        val store = MemoryStore()
        seedBinned(store, id22("dropbin"), Origin.OWN, 5, dropped = true)
        val t = startTomu(store, now = { 10 })
        t.foreground()
        assertEquals(emptyList<ListInfo>(), t.bin)
        t.purgeDue()
        t.stop()
    }

    @Test
    fun `opening the link of a forgotten list brings it back as a link list a deleted list stays blocked`() = tomuTest {
        val store = MemoryStore()
        val l = id22("labell")
        val key = newDocKey()
        store.put(seeded(l, Origin.LABEL, key, "Von Lisa"))
        val t = startTomu(store)
        t.forgetList(l)
        assertEquals(DocStatus.REMOVED, t.docStatus(l))
        assertEquals(l, t.openLink(buildLink(l, key)))
        assertEquals(DocStatus.LOADING, t.docStatus(l))
        t.stop()
        val snap = store.reopen().load()
        assertFalse(l in snap.tombstones)
        assertEquals(Origin.LINK, snap.docs.first { it.id == l }.origin)

        val again = startTomu(store.reopen())
        val mine = again.createList("Weg")
        val link = again.shareList(mine)
        again.deleteList(mine)
        assertNull(again.openLink(link))
        assertEquals(DocStatus.GONE, again.docStatus(mine))
        again.stop()
    }

    @Test
    fun `opening the link of a binned list restores it`() = tomuTest {
        val store = MemoryStore()
        val l = id22("listL")
        val key = newDocKey()
        seedLinkList(store, l, key)
        val t = startTomu(store)
        t.setBinDays(7)
        t.binList(l)
        assertEquals(listOf(l), t.bin.map { it.id })
        assertEquals(l, t.openLink(buildLink(l, key)))
        assertEquals(emptyList<ListInfo>(), t.bin)
        assertEquals(listOf(l), t.lists.map { it.id })
        t.stop()
    }

    // ---- foreground, background and threads ----

    /** A started Tomu in front with an open socket and one list that the server already has. */
    private suspend fun TestScope.connected(store: MemoryStore, transport: FakeTransport): Pair<Tomu, String> {
        val id = id22("online")
        store.put(seeded(id, title = "A"))
        val t = startTomu(store, transport)
        t.foreground()
        transport.last().open()
        runCurrent()
        return t to id
    }

    @Test
    fun `background waits for unsent ops, at most five seconds`() = tomuTest {
        for (acked in listOf(true, false)) {
            val store = MemoryStore()
            val transport = FakeTransport()
            val (t, id) = connected(store, transport)
            t.addItem(id, "Milch")
            runCurrent()
            val socket = transport.last()
            val start = currentTime
            var returnedAt: Long? = null
            val leaving = launch {
                t.background()
                returnedAt = currentTime - start
            }
            advance(999)
            assertFalse(socket.closed)
            advance(1)
            if (acked) {
                val sent = socket.opMsgs().single()
                socket.receive(ack(id, sent.op.id, 1))
                runCurrent()
            } else {
                advance(BACKGROUND_GRACE_MS - 1_001)
                assertFalse(socket.closed)
                assertNull(returnedAt)
                advance(1)
            }
            leaving.join()
            assertEquals(if (acked) 1_000L else BACKGROUND_GRACE_MS, returnedAt)
            assertTrue(socket.closed)
            assertEquals(SyncStatus.OFFLINE, t.state.value.status)
            assertEquals(if (acked) 0 else 1, store.load().outbox.size)
            t.stop()
        }
    }

    @Test
    fun `returning within the grace period keeps the connection`() = tomuTest {
        val transport = FakeTransport()
        val (t, id) = connected(MemoryStore(), transport)
        t.addItem(id, "Milch")
        runCurrent()
        val leaving = launch { t.background() }
        advance(1_000)
        t.foreground()
        runCurrent()
        assertTrue(leaving.isCompleted)
        advance(BACKGROUND_GRACE_MS)
        assertEquals(1, transport.sockets.size)
        assertFalse(transport.last().closed)
        assertEquals(1, transport.last().opMsgs().size)
        t.stop()
    }

    @Test
    fun `foreground during a reconnect wait connects at once`() = tomuTest {
        val transport = FakeTransport()
        val (t, _) = connected(MemoryStore(), transport)
        transport.last().drop()
        runCurrent()
        assertEquals(1, transport.sockets.size)
        t.foreground()
        runCurrent()
        assertEquals(2, transport.sockets.size)
        t.stop()
    }

    @Test
    fun `foreground pings a socket that is still open`() = tomuTest {
        val transport = FakeTransport()
        val (t, _) = connected(MemoryStore(), transport)
        assertFalse(ClientMessage.Ping in transport.last().sent)
        t.foreground()
        runCurrent()
        assertEquals(1, transport.sockets.size)
        assertEquals(1, transport.last().sent.count { it == ClientMessage.Ping })
        t.stop()
    }

    @Test
    fun `a second visit to the background gets its own grace period`() = tomuTest {
        val transport = FakeTransport()
        val (t, id) = connected(MemoryStore(), transport)
        t.addItem(id, "Milch")
        runCurrent()
        launch { t.background() }
        advance(4_000)
        launch { t.foreground() }
        val leaving = launch { t.background() }
        advance(BACKGROUND_GRACE_MS - 1)
        assertFalse(transport.last().closed)
        advance(1)
        assertTrue(leaving.isCompleted)
        assertTrue(transport.last().closed)
        t.stop()
    }

    @Test
    fun `nothing is purged in the background`() = tomuTest {
        val clock = FakeClock(10)
        val store = MemoryStore()
        val link = id22("linkbin")
        seedBinned(store, link, Origin.LINK, 20)
        val t = startTomu(store, now = clock.now)
        t.foreground()
        t.background()
        clock.time = 30
        advance(2 * PURGE_EVERY_MS)
        assertEquals(listOf(link), t.bin.map { it.id })
        t.foreground()
        assertEquals(emptyList<ListInfo>(), t.bin)
        t.stop()
    }

    @Test
    fun `due lists are purged every hour while in front`() = tomuTest {
        val clock = FakeClock(10)
        val store = MemoryStore()
        val link = id22("linkbin")
        seedBinned(store, link, Origin.LINK, 20)
        val t = startTomu(store, now = clock.now)
        t.foreground()
        clock.time = 30
        advance(PURGE_EVERY_MS - 1)
        assertEquals(listOf(link), t.bin.map { it.id })
        advance(1)
        assertEquals(emptyList<ListInfo>(), t.bin)
        t.stop()
    }

    @Test
    fun `a cancelled caller does not lose the entry`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        val id = t.createList("A")
        val gate = CompletableDeferred<Unit>()
        store.gate = gate
        val caller = launch { t.addItem(id, "Milch") }
        runCurrent()
        caller.cancel()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertTrue(caller.isCancelled)
        assertEquals(listOf("Init", "Title", "Add"), store.outbox().types())
        assertEquals(listOf("Milch"), t.texts(id))
        t.stop()
    }

    /** Holds commits and `close` until their gates are opened, so that one held call does not block the other. */
    private class GatedStore(val memory: MemoryStore = MemoryStore()) : LocalStore by memory {
        var commitGate: CompletableDeferred<Unit>? = null
        var closeGate: CompletableDeferred<Unit>? = null

        /** Set as soon as `close` is called, whether or not it has returned. */
        var closing = false
            private set

        override suspend fun commit(change: Change) {
            commitGate?.await()
            memory.commit(change)
        }

        override suspend fun close() {
            closing = true
            closeGate?.await()
            memory.close()
        }
    }

    @Test
    fun `stop lets a running change finish before it closes the store`() = tomuTest {
        val store = GatedStore()
        val t = startTomu(store)
        val gate = CompletableDeferred<Unit>()
        store.commitGate = gate
        // Held in the commit of the new doc, which only the wait for running changes covers.
        val creating = launch { t.createList("A") }
        runCurrent()
        val stopping = launch { t.stop() }
        runCurrent()
        assertFalse(store.closing)
        gate.complete(Unit)
        stopping.join()
        creating.join()
        assertTrue(store.closing)
        assertEquals(listOf("Init", "Title"), store.memory.reopen().outbox().types())
    }

    @Test
    fun `a second stop returns only when the first is done`() = tomuTest {
        val store = GatedStore()
        val t = startTomu(store)
        val gate = CompletableDeferred<Unit>()
        store.closeGate = gate
        val first = launch { t.stop() }
        runCurrent()
        val second = launch { t.stop() }
        runCurrent()
        assertFalse(first.isCompleted)
        assertFalse(second.isCompleted)
        gate.complete(Unit)
        runCurrent()
        assertTrue(first.isCompleted)
        assertTrue(second.isCompleted)
    }

    @Test
    fun `a cancelled caller of stop does not leave the store open`() = tomuTest {
        val store = GatedStore()
        val t = startTomu(store)
        val gate = CompletableDeferred<Unit>()
        store.commitGate = gate
        val creating = launch { t.createList("A") }
        runCurrent()
        val caller = launch { t.stop() }
        runCurrent()
        caller.cancel()
        runCurrent()
        assertTrue(caller.isCompleted)
        gate.complete(Unit)
        runCurrent()
        creating.join()
        assertTrue(store.closing)
    }

    @Test
    fun `a cancelled caller of background does not keep the client connected`() = tomuTest {
        val transport = FakeTransport()
        val (t, id) = connected(MemoryStore(), transport)
        t.addItem(id, "Milch")
        runCurrent()
        val caller = launch { t.background() }
        advance(1_000)
        caller.cancel()
        runCurrent()
        assertTrue(caller.isCompleted)
        assertFalse(transport.last().closed)
        advance(BACKGROUND_GRACE_MS - 1_000)
        assertTrue(transport.last().closed)
        assertEquals(SyncStatus.OFFLINE, t.state.value.status)
    }

    @Test
    fun `a change that fails after its caller was cancelled is logged without content`() = tomuTest {
        val memory = MemoryStore()
        val gate = CompletableDeferred<Unit>()
        var failing = false
        val store = object : LocalStore by memory {
            override suspend fun commit(change: Change) {
                if (!failing) return memory.commit(change)
                gate.await()
                error("could not save Milch")
            }
        }
        val t = startTomu(store)
        val id = t.createList("Geheim")
        failing = true
        val warnings = warningsOf {
            val caller = launch { t.addItem(id, "Milch") }
            runCurrent()
            caller.cancel()
            runCurrent()
            gate.complete(Unit)
            runCurrent()
        }
        assertEquals(listOf("a call failed after its caller was cancelled: IllegalStateException"), warnings)
    }

    @Test
    fun `a change that fails for a waiting caller is not logged`() = tomuTest {
        val store = MemoryStore()
        val t = startTomu(store)
        val id = t.createList("A")
        store.failNextCommit = true
        val warnings = warningsOf { assertFails<IllegalStateException> { t.addItem(id, "Milch") } }
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `a start that cannot load closes the store`() = tomuTest {
        var closed = false
        val store = object : LocalStore by MemoryStore() {
            override suspend fun load(): Snapshot = error("unreadable")

            override suspend fun close() {
                closed = true
            }
        }
        val failure = assertFails<IllegalStateException> { startTomu(store) }
        assertEquals("unreadable", failure.message)
        assertTrue(closed)
    }

    @Test
    fun `a start that cannot write closes the store`() = tomuTest {
        // A drop that was still to be sent is finished at start, which writes.
        val id = id22("dropped")
        val key = newDocKey()
        val store = GatedStore()
        store.memory.put(seeded(id, key = key))
        val drop = encryptOp(id, DocKey.import(key)!!, op("drop", ts = 3))
        store.commit(Change(addOutbox = listOf(PendingOp(id, drop))))
        store.memory.failNextCommit = true
        val failure = assertFails<IllegalStateException> { startTomu(store) }
        assertEquals("commit failed", failure.message)
        assertTrue(store.closing)
    }

    @Test
    fun `a stopped client refuses changes and ignores the app lifecycle`() = tomuTest {
        val transport = FakeTransport()
        val t = startTomu(transport = transport)
        t.stop()
        val failure = assertFails<IllegalStateException> { t.createList("A") }
        assertEquals("Tomu is stopped", failure.message)
        t.foreground()
        t.background()
        t.nudge()
        t.stop()
        assertEquals(0, transport.sockets.size)
    }

    @Test
    fun `the state prints no content`() = tomuTest {
        val t = startTomu()
        t.setDisplayName("Geheim")
        val label = t.createLabel("Geheim")
        val id = t.createList("Geheim", listOf(label), t.createFolder("Geheim"))
        t.addItem(id, "Geheim")
        val state = t.state.value
        val printed = listOf(state, state.lists, state.labels, state.folders, state.views).joinToString()
        assertFalse("Geheim" in printed)
        t.stop()
    }

    // Real threads and no virtual clock: the limit makes a hang a failure.
    @Test(timeout = 60_000)
    fun `calls from many threads`(): Unit = runBlocking {
        val store = MemoryStore()
        val id = id22("threads")
        store.put(seeded(id, title = "A"))
        val t = Tomu.start(store, FakeTransport(), API)
        val failures = mutableListOf<Throwable>()
        val threads = List(8) {
            thread(isDaemon = true) {
                runCatching { runBlocking { repeat(50) { n -> t.addItem(id, "x$n") } } }
                    .onFailure { synchronized(failures) { failures += it } }
            }
        }
        threads.forEach { it.join() }
        assertEquals(emptyList<Throwable>(), failures)
        assertEquals(400, t.view(id)!!.items.size)
        t.stop()
        assertEquals(400, store.reopen().load().outbox.size)
    }
}
