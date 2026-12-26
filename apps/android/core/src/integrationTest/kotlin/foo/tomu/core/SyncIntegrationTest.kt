// Port of offline.test.ts, parallel.test.ts and share-label.test.ts in apps/web/test/integration, plus the tests of
// the transport itself. Every test has its own server, so the share label tests do not build on each other.
package foo.tomu.core

import foo.tomu.core.backup.openBackup
import foo.tomu.core.merge.ListItem
import foo.tomu.core.protocol.LINK_ORIGIN
import foo.tomu.core.protocol.newDocId
import foo.tomu.core.protocol.newDocKey
import foo.tomu.core.store.Change
import foo.tomu.core.store.LocalLabel
import foo.tomu.core.store.Origin
import foo.tomu.core.sync.Backoff
import foo.tomu.core.sync.DocStatus
import foo.tomu.core.sync.OkHttpTransport
import foo.tomu.core.sync.SocketListener
import foo.tomu.core.sync.SyncStatus
import foo.tomu.core.sync.Transport
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.encodeUtf8
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

class SyncIntegrationTest {
    // A hang is a failure. Covers the setup and the cleanup too.
    @get:Rule
    val limit: Timeout = Timeout.seconds(60)

    private lateinit var server: TestServer
    private val clients = mutableListOf<Tomu>()

    @Before
    fun startServer() {
        server = TestServer.start()
    }

    @After
    fun stopAll() {
        try {
            runBlocking { for (t in clients) withTimeout(5_000) { t.stop() } }
        } finally {
            server.close()
        }
    }

    /** Starts a client against the test server and connects it. */
    private suspend fun client(net: Transport = OkHttpTransport(), store: MemoryStore = MemoryStore()): Tomu {
        val t = Tomu.start(store, net, server.url, backoff = Backoff(baseMs = 20, maxMs = 100))
        clients += t
        if (net is SwitchableTransport) net.onOnline = t::nudge
        t.foreground()
        return t
    }

    private val Tomu.status get() = state.value.status
    private val Tomu.lists get() = state.value.lists
    private val Tomu.labels get() = state.value.labels
    private fun Tomu.title(id: String) = state.value.views[id]?.title
    private fun Tomu.items(id: String): List<ListItem> = state.value.views.getValue(id).items
    private fun Tomu.texts(id: String) = items(id).joinToString(",") { it.text }
    private fun Tomu.docStatus(id: String) = state.value.docStatus[id] ?: DocStatus.MISSING
    private fun Tomu.titles() = lists.map { it.title }.sorted()

    private suspend fun Tomu.addAll(listId: String, vararg texts: String) {
        for (text in texts) addItem(listId, text)
    }

    // ---- offline.test.ts ----

    @Test
    fun `harness client reaches synced against the real server`() = runBlocking {
        val t = client()
        t.createList("Probe")
        waitFor(3_000) { t.status == SyncStatus.SYNCED }
    }

    @Test
    fun `offline edits sync after reconnect`() = runBlocking {
        val net = SwitchableTransport()
        val lisa = client(net)
        val mike = client()
        val id = lisa.createList("Einkauf")
        waitFor(3_000) { lisa.status == SyncStatus.SYNCED }
        mike.openLink(lisa.shareList(id))
        waitFor(3_000) { mike.title(id) == "Einkauf" }

        net.offline()
        waitFor { lisa.status == SyncStatus.OFFLINE }
        lisa.addAll(id, "Milch", "Brot", "Eier")
        assertEquals(3, lisa.items(id).size)
        assertEquals(emptyList<ListItem>(), mike.items(id))

        net.online()
        waitFor(3_000) { mike.texts(id) == "Milch,Brot,Eier" }
        waitFor { lisa.status == SyncStatus.SYNCED }
    }

    @Test
    fun `offline edits survive a reload before reconnecting`() = runBlocking {
        val net = SwitchableTransport()
        val store = MemoryStore()
        val lisa = client(net, store)
        val mike = client()
        val id = lisa.createList("Baumarkt")
        waitFor(3_000) { lisa.status == SyncStatus.SYNCED }
        mike.openLink(lisa.shareList(id))
        waitFor(3_000) { mike.title(id) == "Baumarkt" }

        net.offline()
        waitFor { lisa.status == SyncStatus.OFFLINE }
        lisa.addAll(id, "Schrauben", "Dübel")
        lisa.stop()

        val lisa2 = client(store = store.reopen())
        assertEquals(listOf("Schrauben", "Dübel"), lisa2.items(id).map { it.text })
        waitFor(3_000) { mike.texts(id) == "Schrauben,Dübel" }
        waitFor { lisa2.status == SyncStatus.SYNCED }
    }

    // ---- parallel.test.ts ----

    @Test
    fun `two devices edit the same list at the same time changes show up within a second`() = runBlocking {
        val lisa = client()
        val mike = client()
        val id = lisa.createList("Party")
        waitFor(3_000) { lisa.status == SyncStatus.SYNCED }
        mike.openLink(lisa.shareList(id))
        waitFor(3_000) { mike.title(id) == "Party" }

        coroutineScope {
            val a = async { lisa.addAll(id, "A1", "A2", "A3") }
            val m = async { mike.addAll(id, "M1", "M2", "M3") }
            a.await()
            m.await()
        }
        waitFor(1_000) { lisa.items(id).size == 6 && lisa.texts(id) == mike.texts(id) }
        assertEquals(listOf("A1", "A2", "A3", "M1", "M2", "M3"), lisa.items(id).map { it.text }.sorted())

        val x = lisa.items(id)[0].id
        coroutineScope {
            val check = async { lisa.setChecked(id, x, true) }
            val edit = async { mike.editItem(id, x, "Neu") }
            check.await()
            edit.await()
        }
        fun view(t: Tomu) = t.items(id).find { it.id == x }
        val expected = ListItem(x, "Neu", true)
        waitFor(1_000) { listOf(lisa, mike).all { view(it) == expected } }
        assertEquals(expected, view(lisa))
        assertEquals(expected, view(mike))
    }

    // ---- share-label.test.ts ----

    private class Family(
        val lisa: Tomu,
        val mike: Tomu,
        val label: String,
        val wochenende: String,
        val geburtstag: String,
        val privat: String,
    )

    /** Lisa has shared the label "Familie" with two of her three lists, and Mike has opened it. */
    private suspend fun family(): Family {
        val lisa = client()
        val mike = client()
        lisa.setDisplayName("Lisa")
        val label = lisa.createLabel("Familie")
        val wochenende = lisa.createList("Wochenende", listOf(label))
        val geburtstag = lisa.createList("Geburtstag", listOf(label))
        val privat = lisa.createList("Privat")
        lisa.addItem(wochenende, "Milch")
        val link = lisa.shareLabel(label)
        // A link is sent after the docs exist on the server; a doc Mike subscribes to too early is retried only
        // after 60 s.
        waitFor(3_000) { lisa.status == SyncStatus.SYNCED }
        mike.openLink(link)

        waitFor(3_000) { LabelInfo(label, "Familie", true, "Lisa") in mike.labels }
        waitFor(3_000) { mike.titles() == listOf("Geburtstag", "Wochenende") }
        return Family(lisa, mike, label, wochenende, geburtstag, privat)
    }

    @Test
    fun `Lisa shares a label Mike sees Lisa Familie with all its lists`() = runBlocking {
        val f = family()
        assertTrue(LabelInfo(f.label, "Familie", true, "Lisa") in f.mike.labels)
        assertEquals(listOf("Geburtstag", "Wochenende"), f.mike.titles())
        for (l in f.mike.lists) {
            assertEquals(listOf(f.label), l.labelIds)
            assertEquals(Origin.LABEL, l.origin)
        }
        assertFalse(f.mike.lists.any { it.id == f.privat })
    }

    @Test
    fun `Mike creates a list with Lisa's label it appears at Lisa within a second`() = runBlocking {
        val f = family()
        f.mike.createList("Grillen", listOf(f.label))
        waitFor(1_000) { f.lisa.lists.any { it.title == "Grillen" } }
    }

    @Test
    fun `removing the label makes the list disappear at Mike only`() = runBlocking {
        val f = family()
        f.lisa.setListLabels(f.wochenende, emptyList())
        waitFor(3_000) { f.mike.lists.none { it.title == "Wochenende" } }
        assertNotEquals(DocStatus.LIST, f.mike.docStatus(f.wochenende))
        assertTrue(f.lisa.lists.any { it.title == "Wochenende" })
    }

    @Test
    fun `deleting a list removes it everywhere`() = runBlocking {
        val f = family()
        f.mike.deleteList(f.geburtstag)
        waitFor(3_000) { f.lisa.lists.none { it.title == "Geburtstag" } }
        waitFor(3_000) { f.lisa.docStatus(f.geburtstag) == DocStatus.GONE }
        assertFalse(f.mike.lists.any { it.title == "Geburtstag" })
    }

    @Test
    fun `removing a shared list at Mike keeps it at Lisa and the label does not bring it back`() = runBlocking {
        val f = family()
        val ausflug = f.lisa.createList("Ausflug", listOf(f.label))
        waitFor(3_000) { f.mike.lists.any { it.id == ausflug } }
        f.mike.forgetList(ausflug)
        assertFalse(f.mike.lists.any { it.id == ausflug })
        assertEquals(DocStatus.REMOVED, f.mike.docStatus(ausflug))
        assertTrue(f.lisa.lists.any { it.id == ausflug })
        f.lisa.addItem(ausflug, "Rucksack")
        assertEquals(listOf("Rucksack"), f.lisa.items(ausflug).map { it.text })
        waitFor(3_000) { f.lisa.status == SyncStatus.SYNCED }
        waitFor(3_000) { f.mike.status == SyncStatus.SYNCED }
        assertFalse(f.mike.lists.any { it.id == ausflug })
        assertEquals(DocStatus.REMOVED, f.mike.docStatus(ausflug))
    }

    @Test
    fun `two devices holding the same label and key both share it and see each other's lists`() = runBlocking {
        // One private label on two devices, as after a restore.
        val private = LocalLabel(newDocId(), "Verein", newDocKey())
        suspend fun device(name: String): Tomu {
            val store = MemoryStore()
            store.commit(Change(putLabels = listOf(private)))
            return client(store = store).also { it.setDisplayName(name) }
        }
        val anna = device("Anna")
        val ben = device("Ben")
        anna.createList("Training", listOf(private.id))
        ben.createList("Kasse", listOf(private.id))

        val first = anna.shareLabel(private.id)
        waitFor(3_000) { anna.status == SyncStatus.SYNCED }
        val second = ben.shareLabel(private.id)
        // Not assertEquals: a failure would print the link with its key.
        assertTrue(first == second)

        for (t in listOf(anna, ben)) {
            waitFor(3_000) { t.titles() == listOf("Kasse", "Training") }
            assertEquals(listOf(listOf(private.id), listOf(private.id)), t.lists.map { it.labelIds })
            assertEquals(1, t.labels.count { it.id == private.id })
            assertEquals(emptyList<Unassigned>(), t.state.value.unassigned)
        }
    }

    @Test
    fun `the server stores only ciphertext`() = runBlocking {
        val f = family()
        val http = OkHttpClient()
        for (id in listOf(f.label, f.wochenende)) {
            val request = Request.Builder().url("${server.url}/api/docs/$id/ops").header("Origin", LINK_ORIGIN).build()
            http.newCall(request).execute().use { res ->
                assertEquals(200, res.code)
                val body = res.body.string()
                assertTrue(body.length > 2)
                for (secret in listOf("Familie", "Lisa", "Wochenende", "Milch")) assertFalse(secret in body)
            }
        }
    }

    // ---- backup ----

    @Test
    fun `a restore resends ops the server already has, and no entry appears twice`() = runBlocking {
        val net = SwitchableTransport()
        val from = client(net)
        val id = from.createList("Einkauf")
        waitFor(3_000) { from.status == SyncStatus.SYNCED }
        net.offline()
        waitFor { from.status == SyncStatus.OFFLINE }
        from.addAll(id, "Milch", "Brot", "Eier")
        // The backup still holds the three ops as unsent.
        val payload = openBackup(from.exportBackup("correct horse"), "correct horse")
        assertEquals(3, payload.outbox.size)
        net.online()
        waitFor(3_000) { from.status == SyncStatus.SYNCED }

        val store = MemoryStore()
        val other = client(store = store)
        assertEquals(1, other.restoreBackup(payload).added)

        // Synced: nothing is unsent, the server has answered for every op.
        waitFor(3_000) { other.status == SyncStatus.SYNCED }
        assertEquals(emptyList<Any>(), store.load().outbox)
        assertEquals("Milch,Brot,Eier", other.texts(id))
        assertEquals("Milch,Brot,Eier", from.texts(id))
        // The server holds each op once: init, title and three entries.
        val third = MemoryStore()
        val reader = client(store = third)
        reader.openLink(from.shareList(id))
        waitFor(3_000) { reader.status == SyncStatus.SYNCED && reader.title(id) == "Einkauf" }
        assertEquals("Milch,Brot,Eier", reader.texts(id))
        reader.stop()
        assertEquals(5L, third.reopen().load().docs.single().lastSeq)
    }

    // ---- the transport ----

    @Test
    fun `a wrong origin is refused`() = runBlocking {
        val net = SwitchableTransport(OkHttpTransport(origin = "https://example.org"))
        val t = client(net)
        assertNull(withTimeoutOrNull(1_000) { t.state.first { it.status != SyncStatus.OFFLINE } })
        // Each refused handshake is reported, which keeps the reconnect going.
        assertTrue(net.closes.get() > 1)
        t.createList("Einkauf")
        assertEquals(SyncStatus.OFFLINE, t.status)
    }

    @Test
    fun `a server that goes away takes the client offline`() = runBlocking {
        val t = client()
        t.createList("Probe")
        waitFor(3_000) { t.status == SyncStatus.SYNCED }
        server.close()
        waitFor(3_000) { t.status == SyncStatus.OFFLINE }
    }

    private class Closes : SocketListener {
        val opens = AtomicInteger()
        val count = AtomicInteger()

        override fun onOpen() {
            opens.incrementAndGet()
        }

        override fun onMessage(text: String) = Unit

        override fun onClose() {
            count.incrementAndGet()
        }
    }

    @Test
    fun `a close from the server is reported once`() = runBlocking {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { raw ->
            thread(isDaemon = true) {
                raw.accept().use { peer ->
                    val input = peer.getInputStream().bufferedReader()
                    val headers = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                    val key = headers.first { it.startsWith("Sec-WebSocket-Key:") }.substringAfter(':').trim()
                    val accept = "${key}258EAFA5-E914-47DA-95CA-C5AB0DC85B11".encodeUtf8().sha1().base64()
                    val output = peer.getOutputStream()
                    output.write(
                        ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                            "Sec-WebSocket-Accept: $accept\r\n\r\n").toByteArray(),
                    )
                    // A close frame with code 1000.
                    output.write("880203e8".decodeHex().toByteArray())
                    output.flush()
                    // Held open until the client hangs up.
                    try {
                        while (input.read() >= 0) continue
                    } catch (_: IOException) {
                        // A reset is a hang up too.
                    }
                }
            }
            val closes = Closes()
            OkHttpTransport().connect("ws://127.0.0.1:${raw.localPort}", closes)
            waitFor(3_000) { closes.count.get() > 0 }
            delay(200)
            // Opened before it was closed: a handshake that failed would be reported as a close too.
            assertEquals(1, closes.opens.get())
            assertEquals(1, closes.count.get())
        }
    }

    @Test
    fun `closing before the handshake is done gives up the attempt`() = runBlocking {
        // Accepts the TCP connection (in the backlog) and never answers.
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { raw ->
            val closes = Closes()
            val socket = OkHttpTransport().connect("ws://127.0.0.1:${raw.localPort}", closes)
            delay(200)
            assertEquals(0, closes.count.get())
            socket.close()
            // Well before OkHttp's own read timeout of 10 s.
            waitFor(2_000) { closes.count.get() == 1 }
            assertEquals(0, closes.opens.get())
        }
    }
}
