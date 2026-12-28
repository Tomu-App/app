// The table rows and their mapping to the records of :core. No data classes: rows hold keys and texts, which
// toString() must not print.
package foo.tomu.data

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import foo.tomu.core.protocol.DocKind
import foo.tomu.core.protocol.Envelope
import foo.tomu.core.store.Folder
import foo.tomu.core.store.LocalLabel
import foo.tomu.core.store.Origin
import foo.tomu.core.store.PendingOp
import foo.tomu.core.store.Settings
import foo.tomu.core.store.StoredDoc
import foo.tomu.core.store.TombstoneKind
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private val LABEL_IDS = ListSerializer(String.serializer())

// The JSON decoder and valueOf quote the text they cannot read, and so does Room's own enum converter, which is why
// the enum columns are Strings here. The message is neither passed on nor kept as the cause.
private fun <T> readStored(what: String, decode: () -> T): T = try {
    decode()
} catch (_: IllegalArgumentException) {
    throw IllegalStateException("stored $what unreadable")
}

@Entity(tableName = "docs")
class DocEntity(
    @PrimaryKey val id: String,
    val key: String,
    /** An [Origin] name. */
    val origin: String,
    val created: Boolean,
    val missing: Boolean,
    val full: Boolean,
    val lastSeq: Long,
    /** JSON array of label ids. */
    val labels: String,
    val folder: String?,
    val rank: Long,
    val binUntil: Long?,
    /** A [DocKind] name. */
    val kind: String?,
    val state: String?,
) {
    fun toStored() = StoredDoc(
        id = id,
        key = key,
        origin = readStored("origin (doc $id)") { Origin.valueOf(origin) },
        created = created,
        missing = missing,
        full = full,
        lastSeq = lastSeq,
        labels = readStored("labels (doc $id)") { Json.decodeFromString(LABEL_IDS, labels) },
        folder = folder,
        rank = rank,
        binUntil = binUntil,
        kind = kind?.let { readStored("kind (doc $id)") { DocKind.valueOf(it) } },
        state = state,
    )
}

fun StoredDoc.toEntity() = DocEntity(
    id = id,
    key = key,
    origin = origin.name,
    created = created,
    missing = missing,
    full = full,
    lastSeq = lastSeq,
    labels = Json.encodeToString(LABEL_IDS, labels),
    folder = folder,
    rank = rank,
    binUntil = binUntil,
    kind = kind?.name,
    state = state,
)

@Entity(tableName = "outbox", indices = [Index("doc", "opId", unique = true)])
class OutboxEntity(
    /** Grows with every insert, so it is the order in which the ops were added. */
    @PrimaryKey(autoGenerate = true) val n: Long = 0,
    val doc: String,
    val opId: String,
    val nonce: String,
    val cipher: String,
) {
    fun toPending() = PendingOp(doc, Envelope(opId, nonce, cipher))
}

fun PendingOp.toEntity() = OutboxEntity(doc = doc, opId = env.id, nonce = env.n, cipher = env.c)

@Entity(tableName = "tombstones")
class TombstoneEntity(
    @PrimaryKey val id: String,
    /** A [TombstoneKind] name. */
    val kind: String,
) {
    fun toKind() = readStored("tombstone (id $id)") { TombstoneKind.valueOf(kind) }
}

@Entity(tableName = "labels")
class LabelEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** Creation order; a rename keeps it. */
    val position: Long,
    val key: String?,
) {
    fun toLabel() = LocalLabel(id, name, key)
}

@Entity(tableName = "folders")
class FolderEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** Creation order; a rename keeps it. */
    val position: Long,
) {
    fun toFolder() = Folder(id, name)
}

/** The only row of the settings table. */
const val SETTINGS_ROW = 0

@Entity(tableName = "settings")
class SettingsEntity(
    @PrimaryKey val id: Int,
    val clientId: String,
    val displayName: String,
    @ColumnInfo(defaultValue = "18") val viewSize: Int,
    @ColumnInfo(defaultValue = "0") val deleteText: Boolean,
    val binDays: Int,
    val clockLast: Long,
    val onboarded: Boolean,
    val stateVersion: Int,
    @ColumnInfo(defaultValue = "0") val lastBackup: Long,
) {
    fun toSettings() = Settings(
        clientId = clientId,
        displayName = displayName,
        viewSize = viewSize,
        deleteText = deleteText,
        binDays = binDays,
        clockLast = clockLast,
        onboarded = onboarded,
        stateVersion = stateVersion,
        lastBackup = lastBackup,
    )
}

fun Settings.toEntity() = SettingsEntity(
    id = SETTINGS_ROW,
    clientId = clientId,
    displayName = displayName,
    viewSize = viewSize,
    deleteText = deleteText,
    binDays = binDays,
    clockLast = clockLast,
    onboarded = onboarded,
    stateVersion = stateVersion,
    lastBackup = lastBackup,
)
