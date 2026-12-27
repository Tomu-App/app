package foo.tomu.core.store

import foo.tomu.core.LocalStoreContract
import foo.tomu.core.MemoryStore
import foo.tomu.core.env
import foo.tomu.core.listDoc
import foo.tomu.core.sync.toStored
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryStoreTest : LocalStoreContract() {
    override fun newStore(): LocalStore = MemoryStore()

    override fun reopen(store: LocalStore): LocalStore = (store as MemoryStore).reopen()

    override suspend fun failNextFolderWrite(store: LocalStore) {
        (store as MemoryStore).failNextCommit = true
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `commits wait at the gate and close waits for them`() = runTest {
        val store = MemoryStore()
        val gate = CompletableDeferred<Unit>()
        store.gate = gate
        val write = launch(start = CoroutineStart.UNDISPATCHED) {
            store.commit(Change(settings = SettingsPatch(displayName = "A")))
        }
        val close = launch(start = CoroutineStart.UNDISPATCHED) { store.close() }
        runCurrent()
        assertFalse(write.isCompleted)
        assertFalse(close.isCompleted)
        assertEquals("", store.load().settings.displayName)
        gate.complete(Unit)
        close.join()
        assertTrue(write.isCompleted)
        assertEquals("A", store.reopen().load().settings.displayName)
    }

    @Test
    fun `a closed store refuses commits`() = runTest {
        val store = MemoryStore()
        store.close()
        val result = runCatching { store.commit(Change()) }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun `adding changes keeps both, the later one winning`() {
        val a = Change(
            deleteDocs = listOf("a"),
            addOutbox = listOf(PendingOp("a", env("a"))),
            addTombstones = mapOf("t" to TombstoneKind.FORGOTTEN, "u" to TombstoneKind.FORGOTTEN),
            settings = SettingsPatch(displayName = "A", clockLast = 1),
        )
        val b = Change(
            putDocs = listOf(listDoc("L").toStored()),
            deleteDocs = listOf("b"),
            addOutbox = listOf(PendingOp("b", env("b"))),
            addTombstones = mapOf("t" to TombstoneKind.DROPPED),
            settings = SettingsPatch(clockLast = 2),
        )
        assertEquals(
            Change(
                putDocs = b.putDocs,
                deleteDocs = listOf("a", "b"),
                addOutbox = a.addOutbox + b.addOutbox,
                addTombstones = mapOf("t" to TombstoneKind.DROPPED, "u" to TombstoneKind.FORGOTTEN),
                settings = SettingsPatch(displayName = "A", clockLast = 2),
            ),
            a + b,
        )
        assertEquals(a, a + Change())
        assertEquals(a, Change() + a)
    }

    @Test
    fun `records and settings print no content`() {
        val doc = listDoc("L", key = "secretKey").toStored()
        val printed = listOf(
            doc,
            LocalLabel("P", "secretName"),
            Folder("F", "secretName"),
            Settings(clientId = "client", displayName = "secretName"),
            SettingsPatch(displayName = "secretName"),
            Change(
                putDocs = listOf(doc),
                putLabels = listOf(LocalLabel("P", "secretName")),
                settings = SettingsPatch(displayName = "secretName"),
            ),
        ).joinToString()
        assertFalse("secret" in printed)
    }
}
