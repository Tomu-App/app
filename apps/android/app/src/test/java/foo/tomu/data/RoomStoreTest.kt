package foo.tomu.data

import android.content.Context
import androidx.room3.useWriterConnection
import androidx.test.core.app.ApplicationProvider
import foo.tomu.core.LocalStoreContract
import foo.tomu.core.env
import foo.tomu.core.id22
import foo.tomu.core.listDoc
import foo.tomu.core.op
import foo.tomu.core.store.Change
import foo.tomu.core.store.LocalStore
import foo.tomu.core.store.PendingOp
import foo.tomu.core.store.SettingsPatch
import foo.tomu.core.store.TombstoneKind
import foo.tomu.core.sync.apply
import foo.tomu.core.sync.toStored
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RoomStoreTest : LocalStoreContract() {
    @get:Rule
    val folder = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = mutableListOf<TomuDatabase>()
    private lateinit var file: String

    // All databases close before the folder is deleted; Windows cannot delete open files.
    @After
    fun closeDatabases() = opened.forEach { it.close() }

    private fun open(): RoomStore = RoomStore(openTomuDatabase(context, file).also { opened += it })

    override fun newStore(): LocalStore {
        file = folder.newFolder().resolve("tomu.db").absolutePath
        return open()
    }

    override fun reopen(store: LocalStore): LocalStore = open()

    // A trigger fails the write inside SQLite, so the rollback is the database's own.
    override suspend fun failNextFolderWrite(store: LocalStore) =
        sql("CREATE TRIGGER fail_folder BEFORE INSERT ON folders BEGIN SELECT RAISE(ABORT, 'folder'); END")

    private suspend fun sql(statement: String) {
        opened.last().useWriterConnection { connection -> connection.usePrepared(statement) { it.step() } }
    }

    @Test
    fun `a large list round-trips`() = runTest {
        val rec = listDoc("L")
        repeat(20_000) { i ->
            val item = "00000000-0000-4000-8000-%012d".format(i % 5_000)
            val o = if (i < 5_000) {
                op("add", "item" to item, "text" to "entry $i ".padEnd(200, 'x'), ts = i + 1L)
            } else {
                op("check", "item" to item, "value" to (i % 2 == 0), ts = i + 1L)
            }
            rec.apply(id22("op$i"), o)
        }
        assertEquals(5_000, rec.listState!!.items.size)
        assertEquals(20_000, rec.listState!!.seen.size)
        val stored = rec.toStored()
        // More than the 2 MB that a cursor window of the framework's SQLite can hold.
        assertTrue(stored.state!!.length > 2 * 1024 * 1024)

        val s = newStore()
        s.commit(Change(putDocs = listOf(stored)))
        s.close()
        val docs = reopen(s).load().docs
        // Not assertEquals on the lists: a failure would print nothing useful for a doc this large.
        assertEquals(1, docs.size)
        assertTrue(docs.single() == stored)
    }

    @Test
    fun `the outbox keeps its order`() = runTest {
        // Ids that do not sort in the order they are added, over two documents and several commits.
        val ops = (0 until 1_000).map { PendingOp(if (it % 3 == 0) "B" else "A", env("op${999 - it}")) }
        val s = newStore()
        for (chunk in ops.chunked(70)) s.commit(Change(addOutbox = chunk))
        s.close()
        assertEquals(ops, reopen(s).load().outbox)
    }

    @Test
    fun `close lets queued commits run and refuses later ones`() = runTest {
        val s = newStore()
        for (name in listOf("A", "B", "C")) {
            launch(start = CoroutineStart.UNDISPATCHED) { s.commit(Change(settings = SettingsPatch(displayName = name))) }
        }
        s.close()
        assertTrue(runCatching { s.commit(Change(settings = SettingsPatch(displayName = "D"))) }.isFailure)
        assertTrue(runCatching { s.load() }.isFailure)
        assertEquals("C", reopen(s).load().settings.displayName)
    }

    @Test
    fun `a settings patch before the first load is kept`() = runTest {
        val s = newStore()
        s.commit(Change(settings = SettingsPatch(displayName = "Lisa")))
        assertEquals("Lisa", s.load().settings.displayName)
    }

    @Test
    fun `unreadable stored data is reported without its content`() = runTest {
        val corruptions = mapOf(
            "labels" to "UPDATE docs SET labels = 'secret text'",
            "origin" to "UPDATE docs SET origin = 'secret text'",
            "kind" to "UPDATE docs SET kind = 'secret text'",
            "tombstone" to "UPDATE tombstones SET kind = 'secret text'",
        )
        for ((column, corruption) in corruptions) {
            val s = newStore()
            s.commit(
                Change(
                    putDocs = listOf(listDoc("L").toStored()),
                    addTombstones = mapOf("T" to TombstoneKind.DROPPED),
                ),
            )
            sql(corruption)
            val error = runCatching { s.load() }.exceptionOrNull()!!
            val trace = error.stackTraceToString()
            // The trace includes the causes, so none of them quotes the stored text either.
            assertFalse(column, "secret" in trace)
            assertTrue(column, error is IllegalStateException && "stored $column" in error.message!!)
        }
    }

    @Test
    fun `the app database is the file tomu db`() = runTest {
        val s = RoomStore(openTomuDatabase(context).also { opened += it })
        s.load()
        s.close()
        assertTrue(context.getDatabasePath("tomu.db").isFile)
    }
}
