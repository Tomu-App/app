package foo.tomu.data

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import foo.tomu.core.protocol.newClientId
import foo.tomu.core.store.Change
import foo.tomu.core.store.Settings
import foo.tomu.core.store.Snapshot

@Dao
interface TomuDao {
    /** Everything stored; creates the settings on first use. */
    @Transaction
    suspend fun snapshot(): Snapshot {
        val settings = settings()?.toSettings() ?: Settings(clientId = newClientId()).also { putSettings(it.toEntity()) }
        return Snapshot(
            docs = docs().map { it.toStored() },
            outbox = outbox().map { it.toPending() },
            tombstones = tombstones().associate { it.id to it.toKind() },
            labels = labels().map { it.toLabel() },
            folders = folders().map { it.toFolder() },
            settings = settings,
        )
    }

    /** The whole change or nothing, its parts in the order of the fields of [Change]. */
    @Transaction
    suspend fun applyChange(change: Change) {
        putDocs(change.putDocs.map { it.toEntity() })
        for (id in change.deleteDocs) deleteDoc(id)
        addOutbox(change.addOutbox.map { it.toEntity() })
        for (ref in change.removeOutbox) removeOutbox(ref.doc, ref.id)
        for (doc in change.clearOutbox) clearOutbox(doc)
        putTombstones(change.addTombstones.map { (id, kind) -> TombstoneEntity(id, kind.name) })
        for (id in change.deleteTombstones) deleteTombstone(id)
        for (label in change.putLabels) {
            if (updateLabel(label.id, label.name, label.key) == 0) appendLabel(label.id, label.name, label.key)
        }
        for (id in change.deleteLabels) deleteLabel(id)
        for (folder in change.putFolders) {
            if (renameFolder(folder.id, folder.name) == 0) appendFolder(folder.id, folder.name)
        }
        for (id in change.deleteFolders) deleteFolder(id)
        change.settings?.let { patch ->
            // A patch may come before the first load, when there is no row yet.
            val current = settings()?.toSettings() ?: Settings(clientId = newClientId())
            putSettings(current.patched(patch).toEntity())
        }
    }

    @Query("SELECT * FROM docs")
    suspend fun docs(): List<DocEntity>

    @Upsert
    suspend fun putDocs(docs: List<DocEntity>)

    @Query("DELETE FROM docs WHERE id = :id")
    suspend fun deleteDoc(id: String)

    @Query("SELECT * FROM outbox ORDER BY n")
    suspend fun outbox(): List<OutboxEntity>

    // IGNORE: a (doc, opId) pair that is already waiting keeps its place.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addOutbox(ops: List<OutboxEntity>)

    @Query("DELETE FROM outbox WHERE doc = :doc AND opId = :opId")
    suspend fun removeOutbox(doc: String, opId: String)

    @Query("DELETE FROM outbox WHERE doc = :doc")
    suspend fun clearOutbox(doc: String)

    @Query("SELECT * FROM tombstones")
    suspend fun tombstones(): List<TombstoneEntity>

    @Upsert
    suspend fun putTombstones(tombstones: List<TombstoneEntity>)

    @Query("DELETE FROM tombstones WHERE id = :id")
    suspend fun deleteTombstone(id: String)

    @Query("SELECT * FROM labels ORDER BY position")
    suspend fun labels(): List<LabelEntity>

    @Query("UPDATE labels SET name = :name, `key` = :key WHERE id = :id")
    suspend fun updateLabel(id: String, name: String, key: String?): Int

    @Query(
        "INSERT INTO labels (id, name, `key`, position) " +
            "SELECT :id, :name, :key, COALESCE(MAX(position), 0) + 1 FROM labels",
    )
    suspend fun appendLabel(id: String, name: String, key: String?)

    @Query("DELETE FROM labels WHERE id = :id")
    suspend fun deleteLabel(id: String)

    @Query("SELECT * FROM folders ORDER BY position")
    suspend fun folders(): List<FolderEntity>

    @Query("UPDATE folders SET name = :name WHERE id = :id")
    suspend fun renameFolder(id: String, name: String): Int

    @Query("INSERT INTO folders (id, name, position) SELECT :id, :name, COALESCE(MAX(position), 0) + 1 FROM folders")
    suspend fun appendFolder(id: String, name: String)

    @Query("DELETE FROM folders WHERE id = :id")
    suspend fun deleteFolder(id: String)

    @Query("SELECT * FROM settings WHERE id = $SETTINGS_ROW")
    suspend fun settings(): SettingsEntity?

    @Upsert
    suspend fun putSettings(settings: SettingsEntity)
}
