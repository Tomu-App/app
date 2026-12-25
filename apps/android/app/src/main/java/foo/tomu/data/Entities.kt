// The table rows and their mapping to the records of :core. No data classes: rows hold keys and texts, which
// toString() must not print.
package foo.tomu.data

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

@Entity(tableName = "docs")
class DocEntity(
    @PrimaryKey val id: String,
    val key: String,
    val origin: Origin,
    val created: Boolean,
    val missing: Boolean,
    val full: Boolean,
    val lastSeq: Long,
    /** JSON array of label ids. */
    val labels: String,
    val folder: String?,
    val rank: Long,
    val binUntil: Long?,
    val kind: DocKind?,
    val state: String?,
) {
    fun toStored() = StoredDoc(
        id = id,
        key = key,
        origin = origin,
        created = created,
        missing = missing,
        full = full,
        lastSeq = lastSeq,
        labels = decodeLabels(),
        folder = folder,
        rank = rank,
        binUntil = binUntil,
        kind = kind,
        state = state,
    )

    // The decoder's message quotes the stored text: it is neither passed on nor kept as the cause.
    private fun decodeLabels(): List<String> = try {
        Json.decodeFromString(LABEL_IDS, labels)
    } catch (_: IllegalArgumentException) {
        throw IllegalStateException("stored labels unreadable (doc $id)")
    }
}

fun StoredDoc.toEntity() = DocEntity(
    id = id,
    key = key,
    origin = origin,
    created = created,
    missing = missing,
    full = full,
    lastSeq = lastSeq,
    labels = Json.encodeToString(LABEL_IDS, labels),
    folder = folder,
    rank = rank,
    binUntil = binUntil,
    kind = kind,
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
class TombstoneEntity(@PrimaryKey val id: String, val kind: TombstoneKind)

@Entity(tableName = "labels")
class LabelEntity(
    @PrimaryKey val id: String,
    val name: String,
    /** Creation order; a rename keeps it. */
    val position: Long,
) {
    fun toLabel() = LocalLabel(id, name)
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
    val largeView: Boolean,
    val binDays: Int,
    val clockLast: Long,
    val onboarded: Boolean,
    val stateVersion: Int,
) {
    fun toSettings() = Settings(
        clientId = clientId,
        displayName = displayName,
        largeView = largeView,
        binDays = binDays,
        clockLast = clockLast,
        onboarded = onboarded,
        stateVersion = stateVersion,
    )
}

fun Settings.toEntity() = SettingsEntity(
    id = SETTINGS_ROW,
    clientId = clientId,
    displayName = displayName,
    largeView = largeView,
    binDays = binDays,
    clockLast = clockLast,
    onboarded = onboarded,
    stateVersion = stateVersion,
)
