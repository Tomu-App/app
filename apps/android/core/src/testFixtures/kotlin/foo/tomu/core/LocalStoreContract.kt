package foo.tomu.core

import foo.tomu.core.protocol.DocKind
import foo.tomu.core.protocol.isId22
import foo.tomu.core.store.Change
import foo.tomu.core.store.Folder
import foo.tomu.core.store.LocalLabel
import foo.tomu.core.store.LocalStore
import foo.tomu.core.store.OpRef
import foo.tomu.core.store.Origin
import foo.tomu.core.store.PendingOp
import foo.tomu.core.store.STATE_VERSION
import foo.tomu.core.store.Settings
import foo.tomu.core.store.SettingsPatch
import foo.tomu.core.store.StoredDoc
import foo.tomu.core.store.TombstoneKind
import foo.tomu.core.sync.toStored
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What every [LocalStore] must do; ported from apps/web/test/db.test.ts. */
abstract class LocalStoreContract {
    /** A store over empty storage. */
    protected abstract fun newStore(): LocalStore

    /** The storage of the closed `store`, opened again. */
    protected abstract fun reopen(store: LocalStore): LocalStore

    /** Makes the next commit that writes a folder fail, at that write where the store can. */
    protected abstract suspend fun failNextFolderWrite(store: LocalStore)

    private fun doc(id: String) = listDoc(id).toStored()

    // No field has its default, so a store that loses one cannot pass.
    private val fullDoc = StoredDoc(
        id = "L",
        key = key43("key"),
        origin = Origin.LABEL,
        created = true,
        missing = true,
        full = true,
        lastSeq = 5_000_000_000,
        labels = listOf("Q", "P"),
        folder = "F",
        rank = -3,
        binUntil = 1_800_000_000_000,
        kind = DocKind.LIST,
        state = "{\"title\":\"M\u00fcll \ud83e\uddf9\\n\"}",
    )

    @Test
    fun `first open creates settings with a client id that survives reopening`() = runTest {
        val a = newStore()
        val s1 = a.load().settings
        a.close()
        val s2 = reopen(a).load().settings
        assertTrue(isId22(s1.clientId))
        assertEquals(
            Settings(
                clientId = s1.clientId,
                displayName = "",
                largeView = false,
                binDays = 0,
                clockLast = 0,
                onboarded = false,
                stateVersion = STATE_VERSION,
            ),
            s1,
        )
        assertEquals(s1.clientId, s2.clientId)
    }

    @Test
    fun `close waits for a pending commit`() = runTest {
        val a = newStore()
        val write = async(start = CoroutineStart.UNDISPATCHED) {
            a.commit(Change(settings = SettingsPatch(largeView = true)))
        }
        a.close()
        write.await()
        assertTrue(reopen(a).load().settings.largeView)
    }

    @Test
    fun `a commit before the first load is kept`() = runTest {
        val s = newStore()
        s.commit(Change(putDocs = listOf(doc("L")), settings = SettingsPatch(displayName = "Lisa")))
        val snap = s.load()
        assertEquals(listOf("L"), snap.docs.map { it.id })
        assertEquals("Lisa", snap.settings.displayName)
        assertTrue(isId22(snap.settings.clientId))
    }

    @Test
    fun `a closed store refuses commit and load and writes nothing`() = runTest {
        val s = newStore()
        s.close()
        assertTrue(runCatching { s.commit(Change(putDocs = listOf(doc("L")))) }.isFailure)
        assertTrue(runCatching { s.load() }.isFailure)
        assertTrue(reopen(s).load().docs.isEmpty())
    }

    @Test
    fun `commit writes all stores in one transaction and load reads them back`() = runTest {
        val s = newStore()
        s.commit(
            Change(
                putDocs = listOf(doc("L")),
                addOutbox = listOf(PendingOp("L", env("a")), PendingOp("L", env("b"))),
                addTombstones = mapOf("T" to TombstoneKind.DROPPED),
                putLabels = listOf(LocalLabel("P", "Familie")),
                putFolders = listOf(Folder("F", "Haus")),
                settings = SettingsPatch(displayName = "Lisa"),
            ),
        )
        val snap = s.load()
        assertEquals(listOf("L"), snap.docs.map { it.id })
        assertEquals(listOf(env("a"), env("b")), snap.outbox.map { it.env })
        assertEquals(mapOf("T" to TombstoneKind.DROPPED), snap.tombstones)
        assertEquals(listOf(LocalLabel("P", "Familie")), snap.labels)
        assertEquals(listOf(Folder("F", "Haus")), snap.folders)
        assertEquals("Lisa", snap.settings.displayName)
    }

    @Test
    fun `every field of a doc is read back as it was put`() = runTest {
        val s = newStore()
        // The flags differ between the docs, so that mixed up fields show.
        val unknown = fullDoc.copy(
            id = "U",
            origin = Origin.LINK,
            created = false,
            full = false,
            labels = emptyList(),
            folder = null,
            binUntil = null,
            kind = null,
            state = null,
        )
        val label = fullDoc.copy(id = "B", origin = Origin.OWN, created = false, missing = false, kind = DocKind.LABEL)
        s.commit(Change(putDocs = listOf(fullDoc, unknown, label)))
        s.close()
        val docs = reopen(s).load().docs.associateBy { it.id }
        assertEquals(mapOf("L" to fullDoc, "U" to unknown, "B" to label), docs)
    }

    @Test
    fun `putting a doc again replaces it`() = runTest {
        val s = newStore()
        s.commit(Change(putDocs = listOf(fullDoc)))
        val changed = fullDoc.copy(
            origin = Origin.OWN,
            missing = false,
            lastSeq = 1,
            labels = listOf("R"),
            folder = null,
            rank = 2,
            binUntil = null,
            state = "{}",
        )
        s.commit(Change(putDocs = listOf(changed)))
        assertEquals(listOf(changed), s.load().docs)
    }

    @Test
    fun `removeOutbox removes by doc and op id, clearOutbox by doc`() = runTest {
        val s = newStore()
        s.commit(
            Change(addOutbox = listOf(PendingOp("A", env("a1")), PendingOp("A", env("a2")), PendingOp("B", env("b1")))),
        )
        s.commit(Change(removeOutbox = listOf(OpRef("A", env("a1").id))))
        assertEquals(listOf(env("a2").id, env("b1").id), s.load().outbox.map { it.env.id })
        // Same op id in another doc is untouched.
        s.commit(Change(removeOutbox = listOf(OpRef("B", env("a2").id))))
        assertEquals(2, s.load().outbox.size)
        s.commit(Change(clearOutbox = listOf("A")))
        assertEquals(listOf("B" to env("b1").id), s.load().outbox.map { it.doc to it.env.id })
    }

    @Test
    fun `an op id is unique per document in the outbox`() = runTest {
        val s = newStore()
        s.commit(Change(addOutbox = listOf(PendingOp("A", env("x")), PendingOp("A", env("y")))))
        s.commit(Change(addOutbox = listOf(PendingOp("A", env("x")), PendingOp("B", env("x")))))
        assertEquals(
            listOf("A" to env("x").id, "A" to env("y").id, "B" to env("x").id),
            s.load().outbox.map { it.doc to it.env.id },
        )
    }

    @Test
    fun `the parts of a change apply in the order of its fields`() = runTest {
        val s = newStore()
        s.commit(
            Change(
                putDocs = listOf(doc("L")),
                deleteDocs = listOf("L"),
                addOutbox = listOf(PendingOp("A", env("a")), PendingOp("B", env("b"))),
                removeOutbox = listOf(OpRef("A", env("a").id)),
                clearOutbox = listOf("B"),
                addTombstones = mapOf("T" to TombstoneKind.DROPPED),
                deleteTombstones = listOf("T"),
                putLabels = listOf(LocalLabel("P", "Familie")),
                deleteLabels = listOf("P"),
                putFolders = listOf(Folder("F", "Haus")),
                deleteFolders = listOf("F"),
            ),
        )
        val snap = s.load()
        assertTrue(snap.docs.isEmpty())
        assertTrue(snap.outbox.isEmpty())
        assertTrue(snap.tombstones.isEmpty())
        assertTrue(snap.labels.isEmpty())
        assertTrue(snap.folders.isEmpty())
    }

    @Test
    fun `labels and folders keep their creation order`() = runTest {
        val s = newStore()
        s.commit(
            Change(
                putLabels = listOf(LocalLabel("b", "1"), LocalLabel("a", "2")),
                putFolders = listOf(Folder("b", "1"), Folder("a", "2")),
            ),
        )
        s.commit(Change(putLabels = listOf(LocalLabel("b", "3")), putFolders = listOf(Folder("b", "3"))))
        val snap = s.load()
        assertEquals(listOf(LocalLabel("b", "3"), LocalLabel("a", "2")), snap.labels)
        assertEquals(listOf(Folder("b", "3"), Folder("a", "2")), snap.folders)
    }

    @Test
    fun `a label key survives a put and a rename`() = runTest {
        val s = newStore()
        s.commit(Change(putLabels = listOf(LocalLabel("a", "1", key43("a")), LocalLabel("b", "2"))))
        assertEquals(listOf(LocalLabel("a", "1", key43("a")), LocalLabel("b", "2", null)), s.load().labels)
        // A rename carries the key along, and a put may give a label the key it did not have.
        s.commit(Change(putLabels = listOf(LocalLabel("a", "3", key43("a")), LocalLabel("b", "2", key43("b")))))
        s.close()
        assertEquals(
            listOf(LocalLabel("a", "3", key43("a")), LocalLabel("b", "2", key43("b"))),
            reopen(s).load().labels,
        )
    }

    @Test
    fun `a lastBackup patch is read back`() = runTest {
        val s = newStore()
        assertEquals(0L, s.load().settings.lastBackup)
        s.commit(Change(settings = SettingsPatch(lastBackup = 5_000_000_000)))
        // A patch of something else leaves it.
        s.commit(Change(settings = SettingsPatch(displayName = "Lisa")))
        s.close()
        assertEquals(5_000_000_000, reopen(s).load().settings.lastBackup)
    }

    @Test
    fun `a failing commit writes nothing`() = runTest {
        val s = newStore()
        failNextFolderWrite(s)
        val change = Change(putDocs = listOf(doc("L")), putFolders = listOf(Folder("F", "x")))
        assertTrue(runCatching { s.commit(change) }.isFailure)
        assertTrue(s.load().docs.isEmpty())
        // The store stays usable after a failure.
        s.commit(Change(putDocs = listOf(doc("M"))))
        assertEquals(listOf("M"), s.load().docs.map { it.id })
    }

    @Test
    fun `commits are applied in call order`() = runTest {
        val s = newStore()
        launch(start = CoroutineStart.UNDISPATCHED) { s.commit(Change(settings = SettingsPatch(displayName = "A"))) }
        s.commit(Change(settings = SettingsPatch(displayName = "B")))
        assertEquals("B", s.load().settings.displayName)
    }

    @Test
    fun `fresh settings have the bin off`() = runTest {
        assertEquals(0, newStore().load().settings.binDays)
    }

    @Test
    fun `tombstones keep their kind`() = runTest {
        val s = newStore()
        s.commit(Change(addTombstones = mapOf("a" to TombstoneKind.DROPPED)))
        s.commit(Change(addTombstones = mapOf("b" to TombstoneKind.FORGOTTEN)))
        s.close()
        assertEquals(
            mapOf("a" to TombstoneKind.DROPPED, "b" to TombstoneKind.FORGOTTEN),
            reopen(s).load().tombstones,
        )
    }

    @Test
    fun `adding a tombstone again replaces its kind`() = runTest {
        val s = newStore()
        s.commit(Change(addTombstones = mapOf("a" to TombstoneKind.DROPPED, "b" to TombstoneKind.FORGOTTEN)))
        s.commit(Change(addTombstones = mapOf("a" to TombstoneKind.FORGOTTEN, "b" to TombstoneKind.DROPPED)))
        assertEquals(
            mapOf("a" to TombstoneKind.FORGOTTEN, "b" to TombstoneKind.DROPPED),
            s.load().tombstones,
        )
    }

    @Test
    fun `a settings patch keeps the fields it leaves out`() = runTest {
        val s = newStore()
        s.commit(Change(settings = SettingsPatch(displayName = "Lisa", largeView = true, deleteText = true, binDays = 30)))
        s.commit(Change(settings = SettingsPatch(clockLast = 5_000_000_000, onboarded = true)))
        val written = Settings(
            clientId = s.load().settings.clientId,
            displayName = "Lisa",
            largeView = true,
            deleteText = true,
            binDays = 30,
            clockLast = 5_000_000_000,
            onboarded = true,
        )
        s.close()
        val again = reopen(s)
        assertEquals(written, again.load().settings)
        // Off and empty are values to write, not fields left out.
        again.commit(Change(settings = SettingsPatch(displayName = "", largeView = false, deleteText = false, binDays = 0)))
        assertEquals(written.copy(displayName = "", largeView = false, deleteText = false, binDays = 0), again.load().settings)
    }

    @Test
    fun `deleteTombstones removes a tombstone`() = runTest {
        val s = newStore()
        s.commit(Change(addTombstones = mapOf("b" to TombstoneKind.FORGOTTEN)))
        s.commit(Change(deleteTombstones = listOf("b")))
        assertFalse("b" in s.load().tombstones)
    }

    @Test
    fun `binUntil round-trips and is absent on records without it`() = runTest {
        val s = newStore()
        s.commit(Change(putDocs = listOf(doc("L").copy(binUntil = 123), doc("M"))))
        val docs = s.load().docs.associateBy { it.id }
        assertEquals(123L, docs.getValue("L").binUntil)
        assertNull(docs.getValue("M").binUntil)
    }
}
