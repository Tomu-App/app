package foo.tomu.data

import foo.tomu.core.store.Change
import foo.tomu.core.store.LocalStore
import foo.tomu.core.store.Snapshot
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The client data in [db]. The store owns the database and closes it. */
class RoomStore(private val db: TomuDatabase) : LocalStore {
    // Fair, so calls run in call order and close() comes after every commit that was made before it.
    private val queue = Mutex()
    private var closed = false

    override suspend fun load(): Snapshot = whileOpen { db.dao().snapshot() }

    override suspend fun commit(change: Change) = whileOpen { db.dao().applyChange(change) }

    override suspend fun close() = queue.withLock {
        closed = true
        db.close()
    }

    private suspend fun <T> whileOpen(block: suspend () -> T): T = queue.withLock {
        check(!closed) { "store closed" }
        block()
    }
}
