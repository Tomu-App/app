@file:OptIn(ExperimentalCoroutinesApi::class)

// Port of apps/web/test/restore.test.ts (the vectors) and apps/web/test/backup.test.ts (the client).
package foo.tomu.core.backup

import foo.tomu.core.C
import foo.tomu.core.FakeTransport
import foo.tomu.core.MemoryStore
import foo.tomu.core.Tomu
import foo.tomu.core.TomuState
import foo.tomu.core.encrypted
import foo.tomu.core.id22
import foo.tomu.core.labelDoc
import foo.tomu.core.listDoc
import foo.tomu.core.merge.LabelState
import foo.tomu.core.merge.ListState
import foo.tomu.core.op
import foo.tomu.core.protocol.ClientMessage
import foo.tomu.core.protocol.DocKey
import foo.tomu.core.protocol.DocKind
import foo.tomu.core.protocol.Envelope
import foo.tomu.core.protocol.Link
import foo.tomu.core.protocol.Op
import foo.tomu.core.protocol.buildLink
import foo.tomu.core.protocol.decryptOp
import foo.tomu.core.protocol.newDocId
import foo.tomu.core.protocol.newDocKey
import foo.tomu.core.protocol.string
import foo.tomu.core.protocol.vectorFile
import foo.tomu.core.protocol.vectors
import foo.tomu.core.store.Change
import foo.tomu.core.store.Folder
import foo.tomu.core.store.LocalLabel
import foo.tomu.core.store.LocalStore
import foo.tomu.core.store.OpRef
import foo.tomu.core.store.Origin
import foo.tomu.core.store.PendingOp
import foo.tomu.core.store.Settings
import foo.tomu.core.store.StoredDoc
import foo.tomu.core.store.TombstoneKind
import foo.tomu.core.store.viewSizeOf
import foo.tomu.core.sync.DocRecord
import foo.tomu.core.sync.DocStatus
import foo.tomu.core.sync.STATE_FLUSH_MS
import foo.tomu.core.sync.SyncStatus
import foo.tomu.core.sync.apply
import foo.tomu.core.sync.newDocRecord
import foo.tomu.core.sync.ops
import foo.tomu.core.sync.toRecord
import foo.tomu.core.sync.toStored
import java.text.Normalizer
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val API = "http://example.test"
private const val PASSWORD = "correct horse"
private const val EPOCH = 1_000L
private const val DAY = 86_400_000L

// ---- the vectors ----

private val json = Json {
    encodeDefaults = true
    explicitNulls = true
}

private fun JsonObject.objects(name: String) = getValue(name).jsonArray.map { it.jsonObject }
private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content
private fun JsonObject.textOrNull(name: String) = getValue(name).takeIf { it != JsonNull }?.jsonPrimitive?.content
private fun JsonObject.long(name: String) = getValue(name).jsonPrimitive.long
private fun JsonObject.flag(name: String) = text(name).toBooleanStrict()

private fun origin(name: String) = Origin.valueOf(name.uppercase())

/** A record of the vector file as the engine holds it: `seen` is empty, `removed` a set. */
private fun record(d: JsonObject): DocRecord {
    val kind = d.textOrNull("kind")
    val state = d.getValue("state").takeIf { it != JsonNull }
    return DocRecord(
        id = d.text("id"),
        key = d.text("key"),
        origin = origin(d.text("origin")),
        created = d.flag("created"),
        missing = d.flag("missing"),
        full = d.flag("full"),
        lastSeq = d.long("lastSeq"),
        labels = d.getValue("labels").jsonArray.map { it.jsonPrimitive.content },
        folder = d.textOrNull("folder"),
        rank = d.long("rank"),
        binUntil = d.textOrNull("binUntil")?.toLong(),
        listState = if (kind == "list") json.decodeFromJsonElement(ListState.serializer(), state!!) else null,
        labelState = if (kind == "label") json.decodeFromJsonElement(LabelState.serializer(), state!!) else null,
    )
}

/** Vectors from before the sizes name the normal and the largest one with `largeView`. */
private fun JsonObject.viewSize() = if ("viewSize" in this) long("viewSize").toInt() else viewSizeOf(flag("largeView"))

private fun deviceOf(case: JsonObject): DeviceState {
    val d = case.getValue("device").jsonObject
    val s = d.getValue("settings").jsonObject
    return DeviceState(
        docs = d.objects("docs").map(::record),
        outbox = d.objects("outbox").map(::pending),
        tombstones = d.objects("tombstones").associate(::tombstone),
        labels = d.objects("labels").map { LocalLabel(it.text("id"), it.text("name"), it.textOrNull("key")) },
        folders = d.objects("folders").map { Folder(it.text("id"), it.text("name")) },
        settings = Settings(
            clientId = C,
            displayName = s.text("displayName"),
            viewSize = s.viewSize(),
            binDays = s.long("binDays").toInt(),
            onboarded = s.flag("onboarded"),
            clockLast = s.long("clockLast"),
        ),
    )
}

private fun pending(o: JsonObject) = PendingOp(o.text("doc"), Json.decodeFromJsonElement(Envelope.serializer(), o.getValue("env")))

private fun tombstone(o: JsonObject) = o.text("id") to TombstoneKind.valueOf(o.text("kind").uppercase())

/** What the store does with the plan's change. */
private fun DeviceState.applied(change: Change): DeviceState {
    fun <T> upsert(all: List<T>, put: List<T>, id: (T) -> Any) =
        LinkedHashMap<Any, T>().also { m -> (all + put).forEach { m[id(it)] = it } }.values.toList()
    return DeviceState(
        docs = upsert(docs, change.putDocs.map { it.toRecord() }) { it.id },
        outbox = outbox + change.addOutbox,
        tombstones = tombstones - change.deleteTombstones.toSet() + change.addTombstones,
        labels = upsert(labels.filter { it.id !in change.deleteLabels }, change.putLabels) { it.id },
        folders = upsert(folders, change.putFolders) { it.id },
        settings = change.settings?.let(settings::patched) ?: settings,
    )
}

private fun sorted(items: JsonElement, by: (JsonElement) -> String) = JsonArray(items.jsonArray.sortedBy(by))
private fun byId(e: JsonElement) = e.jsonObject.text("id")

/** Brings a state into the form the vectors are compared in: sets sorted, no `seen`. */
private fun comparable(s: JsonObject): JsonObject {
    val docs = s.objects("docs").map { doc ->
        val state = doc.getValue("state")
        val cleaned = if (state == JsonNull) {
            state
        } else {
            val fields = state.jsonObject - "seen"
            JsonObject(
                fields.mapValues { (name, v) -> if (name == "removed") sorted(v) { it.toString() } else v },
            )
        }
        JsonObject(doc + ("labels" to sorted(doc.getValue("labels")) { it.toString() }) + ("state" to cleaned))
    }
    return JsonObject(
        mapOf(
            "docs" to sorted(JsonArray(docs), ::byId),
            "outbox" to s.getValue("outbox"),
            "tombstones" to sorted(s.getValue("tombstones"), ::byId),
            "labels" to sorted(s.getValue("labels"), ::byId),
            "folders" to sorted(s.getValue("folders"), ::byId),
        ),
    )
}

private fun obj(vararg fields: Pair<String, Any?>) = JsonObject(
    fields.associate { (name, v) ->
        name to when (v) {
            null -> JsonNull
            is JsonElement -> v
            is Boolean -> JsonPrimitive(v)
            is Number -> JsonPrimitive(v)
            else -> JsonPrimitive(v.toString())
        }
    },
)

private fun DeviceState.toJson() = obj(
    "docs" to JsonArray(
        docs.map { d ->
            obj(
                "id" to d.id,
                "key" to d.key,
                "origin" to d.origin.name.lowercase(),
                "created" to d.created,
                "kind" to d.kind?.name?.lowercase(),
                "state" to (
                    d.listState?.let { json.encodeToJsonElement(ListState.serializer(), it) }
                        ?: d.labelState?.let { json.encodeToJsonElement(LabelState.serializer(), it) }
                    ),
                "labels" to JsonArray(d.labels.map(::JsonPrimitive)),
                "folder" to d.folder,
                "rank" to d.rank,
                "lastSeq" to d.lastSeq,
                "missing" to d.missing,
                "full" to d.full,
                "binUntil" to d.binUntil,
            )
        },
    ),
    "outbox" to JsonArray(
        outbox.map { obj("doc" to it.doc, "env" to Json.encodeToJsonElement(Envelope.serializer(), it.env)) },
    ),
    "tombstones" to JsonArray(tombstones.map { (id, kind) -> obj("id" to id, "kind" to kind.name.lowercase()) }),
    "labels" to JsonArray(labels.map { obj("id" to it.id, "name" to it.name, "key" to it.key) }),
    "folders" to JsonArray(folders.map { obj("id" to it.id, "name" to it.name) }),
)

private class Restored(val plan: RestorePlan, val state: DeviceState)

private fun restore(device: DeviceState, backup: BackupPayload, now: Long): Restored {
    val before = device.toJson() to backup.toJson()
    val plan = planRestore(device, backup, openOutbox(backup, device.docs), now)
    // Pure: nothing of the input is changed, the caller commits the change or nothing.
    assertEquals(before, device.toJson() to backup.toJson())
    return Restored(plan, device.applied(plan.change))
}

private fun backupOf(case: JsonObject) = readPayload(case.getValue("backup").jsonObject)

private fun cases() = vectorFile("backup-restore.json").vectors("backup-restore.json")

class RestoreTest {
    @Test
    fun `the vectors`() {
        for (case in cases()) {
            val name = case.string("name")!!
            val backup = backupOf(case)
            assertEquals(name, case["backup"], Json.parseToJsonElement(backup.toJson()))
            val expected = case.getValue("expected").jsonObject
            val first = restore(deviceOf(case), backup, case.long("now"))

            assertEquals(name, comparable(expected), comparable(first.state.toJson()))
            val s = first.state.settings
            val settings = expected.getValue("settings").jsonObject
            assertEquals(
                name,
                settings,
                obj(
                    "displayName" to s.displayName,
                    if ("viewSize" in settings) "viewSize" to s.viewSize else "largeView" to (s.viewSize == 24),
                    "binDays" to s.binDays,
                    "onboarded" to s.onboarded,
                ),
            )
            assertEquals(
                name,
                expected.objects("unassigned").map { it.text("list") to it.text("label") }.sortedBy { "$it" },
                first.plan.unassigned.map { it.list to it.label }.sortedBy { "$it" },
            )
            assertEquals(name, expected.long("added").toInt(), first.plan.added)
            assertEquals(name, expected.long("clockLast"), s.clockLast)

            // The same file again: nothing is left to do.
            val second = restore(first.state, backup, case.long("now"))
            assertEquals(name, Change(), second.plan.change)
            assertEquals(name, 0, second.plan.added)
        }
    }

    @Test
    fun `a restored link op carries its list, so the engine can hold it back until the list exists`() {
        val case = cases().first { it.string("name")!!.startsWith("rule 8") }
        val backup = backupOf(case)
        val plan = restore(deviceOf(case), backup, case.long("now")).plan
        val opened = openOutbox(backup, deviceOf(case).docs)
        val links = plan.change.addOutbox.mapNotNull { row ->
            (opened[row.env.id] as? Link)?.let { OpRef(row.doc, row.env.id) to it.list }
        }
        assertEquals(1, links.size)
        assertEquals(links.toMap(), plan.links)
    }

    @Test
    fun `the plan lists every stamp it saw for the engine's clock`() {
        val case = cases().first { it.string("name") == "rule 12: the clock moves past applied ops" }
        val plan = restore(deviceOf(case), backupOf(case), case.long("now")).plan
        // The applied del (7000) is in the op only, the title stamp (10) in the state only.
        assertTrue(7000L in plan.stamps)
        assertTrue(10L in plan.stamps)
    }

    // ---- the client ----

    @Test
    fun `export then restore into an empty client shows the same lists, labels, folders and unsent ops`() = test {
        val from = filled()
        val other = from.t.createList("Zweite")
        val payload = backupOf(from.t)

        val store = MemoryStore()
        val t = start(store)
        assertEquals(2 to 0, t.restoreBackup(payload).let { it.added to it.unassigned.size })

        assertSameContent(from.t.state.value, t.state.value)
        assertEquals(listOf(other, from.list), t.state.value.lists.map { it.id })
        assertEquals(from.store.load().outbox, store.load().outbox)
        assertEquals(SyncStatus.OFFLINE, t.state.value.status)

        // Stored, not only in memory.
        t.stop()
        assertSameContent(from.t.state.value, start(store.reopen()).state.value)
    }

    @Test
    fun `an item stored without pos is exported with pos and posStamp null`() = test {
        val store = MemoryStore()
        val item = UUID.randomUUID().toString()
        val state = """{"initialized":true,"items":{"$item":{"text":"Alt",""" +
            """"textStamp":{"ts":1,"c":"$C","id":"${id22("o")}"},""" +
            """"created":{"ts":1,"c":"$C","id":"${id22("o")}"}}}}"""
        val list = listDoc(newDocId()).toStored().copy(state = state)
        store.commit(Change(putDocs = listOf(list)))

        val exported = backupOf(start(store)).docs.single().listState!!.items.getValue(item)

        assertNull(exported.pos)
        assertNull(exported.posStamp)
    }

    @Test
    fun `a binned list is exported and comes back out of the bin`() = test {
        val from = filled()
        from.t.binList(from.list)
        val payload = backupOf(from.t)
        assertEquals(listOf(from.list), payload.docs.map { it.id })

        val t = start()
        t.restoreBackup(payload)

        assertEquals(listOf(from.list), t.state.value.lists.map { it.id })
    }

    @Test
    fun `export refuses a short password and changes nothing`() = test {
        val store = MemoryStore()
        store.commit(Change(putLabels = listOf(LocalLabel(newDocId(), "Alt"))))
        val t = start(store)
        // Eight code points typed decomposed are still four after NFC.
        for (short in listOf("", "1234567", Normalizer.normalize("ü", Normalizer.Form.NFD).repeat(4))) {
            assertTrue(runCatching { t.exportBackup(short) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertNull(store.load().labels.single().key)
    }

    @Test
    fun `export gives keyless private labels a key and stores it, the one of an interrupted share first`() = test {
        val store = MemoryStore()
        val plain = LocalLabel(newDocId(), "Alt")
        val half = LocalLabel(newDocId(), "Halb geteilt")
        val rec = newDocRecord(half.id, newDocKey(), Origin.OWN, DocKind.LABEL)
        store.commit(Change(putDocs = listOf(rec.toStored()), putLabels = listOf(plain, half)))
        val t = start(store)

        val payload = backupOf(t)

        val keys = payload.labels.associate { it.id to it.key }
        assertEquals(rec.key, keys[half.id])
        assertNotNull(DocKey.import(keys.getValue(plain.id)))
        assertEquals(keys, store.load().labels.associate { it.id to it.key })
        // The same key at the next backup.
        assertEquals(payload.labels, backupOf(t).labels)
    }

    @Test
    fun `the last backup date is stored only when the caller says it was saved`() = test {
        val store = MemoryStore()
        val t = start(store, now = { 1_000 })
        assertEquals(0L, t.state.value.lastBackup)
        t.exportBackup(PASSWORD)
        assertEquals(0L, t.state.value.lastBackup)
        t.markBackupSaved()
        assertEquals(1_000L, t.state.value.lastBackup)
        t.stop()
        assertEquals(1_000L, start(store.reopen()).state.value.lastBackup)
    }

    @Test
    fun `a failing commit leaves memory and database unchanged, and syncing goes on`() = test {
        val payload = backupOf(filled().t)
        val store = HookedStore()
        val transport = FakeTransport()
        val t = start(store, transport)
        t.foreground()
        t.createFolder("Büro")
        t.createList("Meine")
        // The restore writes pending state first; let the timer do it before looking.
        advance(STATE_FLUSH_MS + 50)
        val before = store.load()
        val shown = t.state.value
        // Only the restore adds folders here; the store rejects all of it.
        store.hook = { if (it.putFolders.isNotEmpty()) error("commit failed") }
        val sockets = transport.sockets.size

        assertTrue(runCatching { t.restoreBackup(payload) }.isFailure)

        assertEquals(shown, t.state.value)
        val after = store.load()
        assertEquals(before, after.copy(settings = after.settings.copy(clockLast = before.settings.clockLast)))
        assertEquals(sockets + 1, transport.sockets.size)
        // Not stuck: the next change runs.
        t.createList("Danach")
        assertEquals(2, t.state.value.lists.size)
    }

    @Test
    fun `a change, purge or link made during a restore runs after it and survives`() = test {
        val payload = backupOf(filled().t)
        val store = HookedStore()
        val t = start(store)
        val mine = t.createList("Meine")
        val gone = t.createList("Weg")
        val link = buildLink(newDocId(), newDocKey())
        val release = store.holdRestore()
        val done = mutableListOf<String>()

        launch { t.restoreBackup(payload).also { done += "restore" } }
        runCurrent()
        launch { t.addItem(mine, "Neu").also { done += "add" } }
        launch { t.purgeList(gone).also { done += "purge" } }
        launch { t.openLink(link).also { done += "link" } }
        launch { t.createLabel("Später").also { done += "label" } }
        runCurrent()
        assertEquals(emptyList<String>(), done)
        release.complete(Unit)
        runCurrent()

        assertEquals("restore", done.first())
        assertEquals(5, done.size)
        t.stop()
        val again = start(store.inner.reopen()).state.value
        assertEquals(listOf("Neu"), again.views.getValue(mine).items.map { it.text })
        assertEquals(DocStatus.GONE, again.docStatus[gone])
        assertEquals(DocStatus.LOADING, again.docStatus[link.substringAfter("/share/").substringBefore('#')])
        assertEquals(listOf("Einkauf", "Meine"), again.lists.map { it.title }.sorted())
        assertEquals(listOf("Familie", "Später"), again.labels.map { it.name }.sorted())
    }

    @Test
    fun `a restore waits for running changes`() = test {
        val payload = backupOf(filled().t)
        val store = HookedStore()
        val t = start(store)
        val release = CompletableDeferred<Unit>()
        store.hook = { if (it.addOutbox.isNotEmpty() && it.putFolders.isEmpty()) release.await() }

        launch { t.createList("Gerade getippt") }
        runCurrent()
        launch { t.restoreBackup(payload) }
        runCurrent()
        assertFalse(t.state.value.lists.any { it.title == "Einkauf" })
        release.complete(Unit)
        runCurrent()

        assertEquals(listOf("Einkauf", "Gerade getippt"), t.state.value.lists.map { it.title })
    }

    @Test
    fun `a purge that falls due during a restore does not delete a list the restore takes out of the bin`() = test {
        var time = 1_000_000L
        val from = filled(now = { time })
        val payload = backupOf(from.t)
        from.t.binList(from.list)
        time += 31 * DAY

        launch { from.t.restoreBackup(payload) }
        launch { from.t.purgeDue() }
        runCurrent()

        assertEquals(listOf(from.list), from.t.state.value.lists.map { it.id })
    }

    @Test
    fun `a message applied before the flush is not overwritten`() = test {
        val id = newDocId()
        val key = newDocKey()
        val item = UUID.randomUUID().toString()
        val from = start()
        from.openLink(buildLink(id, key))
        val payload = backupOf(from)

        val store = MemoryStore()
        val transport = FakeTransport()
        val t = start(store, transport)
        t.foreground()
        t.openLink(buildLink(id, key))
        transport.last().open()
        runCurrent()
        val ops = encrypted(
            id,
            key,
            listOf(
                id22("init") to op("init", "kind" to "list"),
                id22("add") to op("add", "item" to item, "text" to "Vom Server", ts = 2),
            ),
        )
        // Not run yet when the restore starts: it is still in the queue.
        transport.last().receive(ops(id, ops, head = 2))
        t.restoreBackup(payload)

        assertEquals(listOf("Vom Server"), t.state.value.views.getValue(id).items.map { it.text })
        t.stop()
        val doc = store.reopen().load().docs.single { it.id == id }
        assertEquals(2L, doc.lastSeq)
        assertEquals("Vom Server", doc.toRecord().listState!!.items.getValue(item).text)
    }

    @Test
    fun `restored ops are sent once online, a link only after its list exists`() = test {
        val from = filled()
        from.t.shareLabel(from.label)
        val exported = backupOf(from.t)
        // Docs are created one after another, by rank then random id: the label goes first, or the list whose POST
        // hangs blocks it.
        val payload = exported.copy(docs = exported.docs.map { if (it.id == from.label) it.ranked(-1) else it })
        val link = openOutbox(payload, emptyList()).entries.single { it.value is Link }.key

        val transport = FakeTransport()
        val t = start(transport = transport)
        t.restoreBackup(payload)
        t.foreground()
        val answer = CompletableDeferred<Int?>()
        // Only the list's POST hangs; the label doc is created at once.
        transport.heldDocs[from.list] = answer
        transport.last().open()
        runCurrent()
        fun sent() = transport.last().sent.filterIsInstance<ClientMessage.SendOp>().map { it.op.id }
        // The label's own ops go out, the one that names the list does not.
        assertEquals(payload.outbox.filter { it.doc == from.label && it.env.id != link }.map { it.env.id }, sent())
        answer.complete(201)
        runCurrent()
        assertEquals(payload.outbox.map { it.env.id }.sorted(), sent().sorted())
    }

    @Test
    fun `a restore does not remove a list because this device's label is behind the file's`() = test {
        val label = newDocId()
        val list = newDocId()
        val key = newDocKey()
        val listed = listDoc(list, Origin.LABEL, key).also { it.apply(id22("init"), op("init", "kind" to "list")) }
        val theirs = MemoryStore()
        theirs.commit(Change(putDocs = listOf(labelDoc(label, listOf(list to key)).toStored(), listed.toStored())))
        val payload = backupOf(start(theirs))

        val store = MemoryStore()
        store.commit(Change(putDocs = listOf(labelDoc(label, emptyList()).toStored())))
        val t = start(store)
        t.restoreBackup(payload)
        assertEquals(DocStatus.LIST, t.state.value.docStatus[list])
        // A local label change checks the labels again, still without the server.
        t.setDisplayName("Ada")
        t.renameLabel(label, "Neu")
        t.stop()
        assertTrue(store.reopen().load().docs.any { it.id == list })

        // Once the label has caught up and still does not name it, the list goes.
        val transport = FakeTransport()
        val again = start(store.reopen(), transport)
        again.foreground()
        transport.last().open()
        runCurrent()
        again.restoreBackup(payload)
        transport.last().open()
        runCurrent()
        assertEquals(DocStatus.LIST, again.state.value.docStatus[list])
        transport.last().receive(ops(label, emptyList(), head = 0))
        runCurrent()
        assertNull(again.state.value.docStatus[list])
    }

    @Test
    fun `a restore that was connected connects again`() = test {
        // Made first: sealing runs on another thread, and virtual time runs on meanwhile, past every ping timeout.
        val payload = backupOf(filled().t)
        val transport = FakeTransport()
        val t = start(transport = transport)
        t.foreground()
        t.openLink(buildLink(newDocId(), newDocKey()))
        transport.last().open()
        runCurrent()

        t.restoreBackup(payload)

        assertEquals(2, transport.sockets.size)
        assertTrue(transport.sockets[0].closed)
        transport.last().open()
        runCurrent()
        assertTrue(transport.last().sent.any { it is ClientMessage.Subscribe })
    }

    @Test
    fun `going to the background during a restore stays offline`() = test {
        val payload = backupOf(filled().t)
        val store = HookedStore()
        val transport = FakeTransport()
        val t = start(store, transport)
        t.foreground()
        val release = store.holdRestore()
        launch { t.restoreBackup(payload) }
        runCurrent()

        launch { t.background() }
        advance(6_000)
        release.complete(Unit)
        runCurrent()

        assertEquals(1, transport.sockets.size)
    }

    @Test
    fun `coming to the front during a restore connects only after it`() = test {
        val payload = backupOf(filled().t)
        val store = HookedStore()
        val transport = FakeTransport()
        val t = start(store, transport)
        val release = store.holdRestore()
        launch { t.restoreBackup(payload) }
        runCurrent()

        launch { t.foreground() }
        runCurrent()
        assertEquals(0, transport.sockets.size)
        release.complete(Unit)
        runCurrent()

        assertEquals(1, transport.sockets.size)
    }

    @Test
    fun `stopping during a restore keeps it and does not connect again`() = test {
        val payload = backupOf(filled().t)
        val store = HookedStore()
        val transport = FakeTransport()
        val t = start(store, transport)
        t.foreground()
        val release = store.holdRestore()
        launch { t.restoreBackup(payload) }
        runCurrent()

        launch { t.stop() }
        runCurrent()
        release.complete(Unit)
        runCurrent()

        assertEquals(1, transport.sockets.size)
        assertEquals(1, store.inner.reopen().load().docs.size)
    }

    @Test
    fun `a backup also carries the size as the old switch, for older apps`() = test {
        val t = filled().t
        assertEquals(BackupSettings("Ada", false, 30, 14), backupOf(t).settings)
        t.setViewSize(21)
        assertEquals(BackupSettings("Ada", true, 30, 21), backupOf(t).settings)
    }

    @Test
    fun `a restore during onboarding takes the settings, later only an empty name`() = test {
        val payload = backupOf(filled().t)
        fun Tomu.settings() = state.value.run { Triple(displayName, viewSize, binDays) }

        val fresh = start()
        fresh.restoreBackup(payload)
        assertEquals(Triple("Ada", 14, 30), fresh.settings())

        val used = start()
        used.completeOnboarding()
        used.restoreBackup(payload)
        assertEquals(Triple("Ada", 18, 0), used.settings())

        val named = start()
        named.completeOnboarding()
        named.setDisplayName("Bo")
        named.restoreBackup(payload)
        assertEquals("Bo", named.state.value.displayName)
    }
}

// ---- helpers of the client tests ----

/** A [MemoryStore] that runs `hook` before each commit: it may wait or throw, and then nothing is written. */
private class HookedStore(val inner: MemoryStore = MemoryStore()) : LocalStore by inner {
    var hook: suspend (Change) -> Unit = {}

    override suspend fun commit(change: Change) {
        hook(change)
        inner.commit(change)
    }

    /** Holds the commit of a restore of [filled] (the one that brings a folder) until the result is completed. */
    fun holdRestore(): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { release ->
        hook = { if (it.putFolders.isNotEmpty()) release.await() }
    }
}

private val started = mutableListOf<Tomu>()

private fun test(block: suspend TestScope.() -> Unit) = runTest {
    try {
        block()
    } finally {
        val clients = started.toList()
        started.clear()
        for (t in clients) {
            val stopped = runCatching { t.stop() }
            if (stopped.isFailure) t.abandon()
        }
        clients.forEach { it.abandon() }
    }
}

private suspend fun TestScope.start(
    store: LocalStore = MemoryStore(),
    transport: FakeTransport = FakeTransport(),
    now: () -> Long = { EPOCH + currentTime },
): Tomu = Tomu.start(store, transport, API, StandardTestDispatcher(testScheduler), now).also { started += it }

private fun TestScope.advance(ms: Long) {
    advanceTimeBy(ms)
    runCurrent()
}

private class Filled(val t: Tomu, val store: MemoryStore, val label: String, val list: String)

/** A device with a private label, a folder and a list with two entries in both. */
private suspend fun TestScope.filled(now: (() -> Long)? = null): Filled {
    val store = MemoryStore()
    val t = if (now == null) start(store) else start(store, now = now)
    t.setDisplayName("Ada")
    t.setViewSize(14)
    t.setBinDays(30)
    val label = t.createLabel("Familie")
    val folder = t.createFolder("Küche")
    val list = t.createList("Einkauf", listOf(label), folder)
    t.addItem(list, "Milch")
    t.addItem(list, "Brot")
    return Filled(t, store, label, list)
}

private suspend fun backupOf(t: Tomu): BackupPayload = openBackup(t.exportBackup(PASSWORD), PASSWORD)

private fun BackupDoc.ranked(rank: Long) = copy(rank = rank)

private fun assertSameContent(expected: TomuState, actual: TomuState) {
    assertEquals(expected.lists, actual.lists)
    assertEquals(expected.labels, actual.labels)
    assertEquals(expected.folders, actual.folders)
    assertEquals(expected.views, actual.views)
}
