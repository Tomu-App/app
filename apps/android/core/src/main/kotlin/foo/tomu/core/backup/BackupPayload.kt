// What a backup file holds, and its JSON. Read and written by hand: the reader has to refuse what the web
// client refuses, and a file holds every field, while the stored JSON leaves out defaults.
package foo.tomu.core.backup

import foo.tomu.core.merge.ItemState
import foo.tomu.core.merge.LabelState
import foo.tomu.core.merge.LinkEntry
import foo.tomu.core.merge.ListState
import foo.tomu.core.merge.Stamp
import foo.tomu.core.protocol.Envelope
import foo.tomu.core.protocol.MAX_SAFE_INTEGER
import foo.tomu.core.protocol.asString
import foo.tomu.core.protocol.boolean
import foo.tomu.core.protocol.hasValidShape
import foo.tomu.core.protocol.integer
import foo.tomu.core.protocol.isDocKey
import foo.tomu.core.protocol.isId22
import foo.tomu.core.protocol.isUuid
import foo.tomu.core.protocol.string
import foo.tomu.core.protocol.strings
import foo.tomu.core.store.Folder
import foo.tomu.core.store.Origin
import foo.tomu.core.store.PendingOp
import foo.tomu.core.store.TombstoneKind
import foo.tomu.core.store.VIEW_SIZES
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * One document. A list has a [listState], a label a [labelState], and one not loaded yet neither.
 * The states' `seen` is not part of a file: it is not written and reads as empty.
 */
data class BackupDoc(
    val id: String,
    val key: String,
    val origin: Origin,
    /** Known to exist on the server. */
    val created: Boolean,
    /** Private label ids. */
    val labels: List<String> = emptyList(),
    val folder: String? = null,
    val rank: Long = 0,
    val listState: ListState? = null,
    val labelState: LabelState? = null,
) {
    init {
        require(listState == null || labelState == null) { "a document holds one state at most (doc $id)" }
    }

    override fun toString() = "BackupDoc(id=$id)"
}

/** A private label. */
data class BackupLabel(val id: String, val name: String, val key: String) {
    override fun toString() = "BackupLabel(id=$id)"
}

/**
 * `largeView` is what a reader from before `viewSize` takes: everything above the normal size.
 * `viewSize` is null in a file from before it existed.
 */
data class BackupSettings(
    val displayName: String,
    val largeView: Boolean,
    val binDays: Int,
    val viewSize: Int? = null,
) {
    override fun toString() = "BackupSettings"
}

data class BackupPayload(
    val docs: List<BackupDoc>,
    /** Unsent ops, in send order. */
    val outbox: List<PendingOp>,
    val tombstones: Map<String, TombstoneKind>,
    val labels: List<BackupLabel>,
    val folders: List<Folder>,
    val settings: BackupSettings,
) {
    override fun toString() = "BackupPayload"
}

private val BIN_DAYS = listOf(0L, 7L, 30L)
private val LONE_SURROGATE = Regex("\\p{Cs}")

private fun damaged(): Nothing = throw BackupException(BackupError.DAMAGED)

// Reading. Unknown fields are ignored; a missing field or a wrong type refuses the whole file.

private fun JsonObject.text(name: String): String = string(name) ?: damaged()

private fun JsonObject.flag(name: String): Boolean = boolean(name) ?: damaged()

private fun JsonObject.obj(name: String): JsonObject = this[name] as? JsonObject ?: damaged()

private fun JsonObject.objects(name: String): List<JsonObject> =
    (this[name] as? JsonArray ?: damaged()).map { it as? JsonObject ?: damaged() }

private fun JsonObject.texts(name: String): List<String> = strings(name) ?: damaged()

/** Null only where the file says `null`: the field itself has to be there. */
private fun <T> JsonObject.nullable(name: String, read: (String) -> T): T? =
    if (this[name] == JsonNull) null else read(name)

private fun String.id22(): String = takeIf(::isId22) ?: damaged()

private fun String.docKey(): String = takeIf(::isDocKey) ?: damaged()

private fun JsonObject.stamp(name: String): Stamp {
    val stamp = obj(name)
    return Stamp(stamp.integer("ts") ?: damaged(), stamp.text("c"), stamp.text("id"))
}

private fun <T> List<T>.unique(idOf: (T) -> Any): List<T> =
    also { all -> if (all.mapTo(HashSet(), idOf).size != all.size) damaged() }

internal fun readPayload(o: JsonObject): BackupPayload {
    val labels = o.objects("labels")
        .map { BackupLabel(it.text("id").id22(), it.text("name"), it.text("key").docKey()) }
        .unique { it.id }
    val folders = o.objects("folders")
        .map { Folder(it.text("id").ifEmpty { damaged() }, it.text("name")) }
        .unique { it.id }
    val labelIds = labels.mapTo(HashSet()) { it.id }
    val folderIds = folders.mapTo(HashSet()) { it.id }
    val docs = o.objects("docs").map(::readDoc).unique { it.id }.map { doc ->
        // Ids of private labels and folders that are gone are dropped.
        doc.copy(labels = doc.labels.filter { it in labelIds }, folder = doc.folder?.takeIf { it in folderIds })
    }
    val outbox = o.objects("outbox")
        .map { entry ->
            val env = entry.obj("env")
            val envelope = Envelope(env.text("id"), env.text("n"), env.text("c"))
            if (!envelope.hasValidShape()) damaged()
            PendingOp(entry.text("doc").id22(), envelope)
        }
        .unique { it.doc to it.env.id }
    val tombstones = o.objects("tombstones")
        .map { entry ->
            val kind = entry.text("kind")
            entry.text("id").id22() to (TombstoneKind.entries.find { it.name.lowercase() == kind } ?: damaged())
        }
        .unique { it.first }
    val settings = o.obj("settings")
    val binDays = settings.integer("binDays")?.takeIf { it in BIN_DAYS } ?: damaged()
    val viewSize = if ("viewSize" in settings) {
        settings.integer("viewSize")?.let { size -> VIEW_SIZES.find { it.toLong() == size } } ?: damaged()
    } else {
        null
    }
    return BackupPayload(
        docs,
        outbox,
        tombstones.toMap(),
        labels,
        folders,
        BackupSettings(settings.text("displayName"), settings.flag("largeView"), binDays.toInt(), viewSize),
    )
}

private fun readDoc(o: JsonObject): BackupDoc {
    val origin = o.text("origin")
    // Not `integer`: a rank may be negative.
    val rank = (o["rank"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull() ?: damaged()
    if (rank % 1.0 != 0.0 || rank < -MAX_SAFE_INTEGER.toDouble() || rank > MAX_SAFE_INTEGER.toDouble()) damaged()
    var list: ListState? = null
    var label: LabelState? = null
    when (o.nullable("kind", o::text)) {
        null -> if (o["state"] != JsonNull) damaged()
        "list" -> list = readList(o.obj("state"))
        "label" -> label = readLabel(o.obj("state"))
        else -> damaged()
    }
    return BackupDoc(
        id = o.text("id").id22(),
        key = o.text("key").docKey(),
        origin = Origin.entries.find { it.name.lowercase() == origin } ?: damaged(),
        created = o.flag("created"),
        labels = o.texts("labels").map { it.id22() },
        folder = o.nullable("folder", o::text)?.ifEmpty { damaged() },
        rank = rank.toLong(),
        listState = list,
        labelState = label,
    )
}

private fun readList(o: JsonObject) = ListState(
    initialized = o.flag("initialized"),
    title = o.text("title"),
    titleStamp = o.nullable("titleStamp", o::stamp),
    dropped = o.flag("dropped"),
    items = o.obj("items").entries.associateTo(LinkedHashMap()) { (id, value) ->
        if (!isUuid(id)) damaged()
        id to readItem(value as? JsonObject ?: damaged())
    },
)

private fun readItem(o: JsonObject) = ItemState(
    text = o.text("text"),
    textStamp = o.nullable("textStamp", o::stamp),
    checked = o.flag("checked"),
    checkedStamp = o.nullable("checkedStamp", o::stamp),
    created = o.nullable("created", o::stamp),
    pos = o.nullable("pos", o::text),
    posStamp = o.nullable("posStamp", o::stamp),
    deleted = o.flag("deleted"),
)

private fun readLabel(o: JsonObject) = LabelState(
    initialized = o.flag("initialized"),
    name = o.text("name"),
    nameStamp = o.nullable("nameStamp", o::stamp),
    owner = o.text("owner"),
    ownerStamp = o.nullable("ownerStamp", o::stamp),
    links = o.obj("links").entries.associateTo(LinkedHashMap()) { (id, value) ->
        val link = value as? JsonObject ?: damaged()
        id.id22() to LinkEntry(link.text("list").id22(), link.text("key").docKey(), link.stamp("stamp"))
    },
    // A set: an entry that is there twice does no harm.
    removed = (o["removed"] as? JsonArray ?: damaged()).mapTo(LinkedHashSet()) { it.asString()?.id22() ?: damaged() },
)

// Writing: every field, `null` too, in the web client's order.

internal fun BackupPayload.toJson(): String = buildJsonObject {
    putJsonArray("docs") { docs.forEach { add(it.json()) } }
    putJsonArray("outbox") {
        outbox.forEach { entry ->
            addJsonObject {
                put("doc", entry.doc)
                putJsonObject("env") {
                    put("id", entry.env.id)
                    put("n", entry.env.n)
                    put("c", entry.env.c)
                }
            }
        }
    }
    putJsonArray("tombstones") {
        tombstones.forEach { (id, kind) ->
            addJsonObject {
                put("id", id)
                put("kind", kind.name.lowercase())
            }
        }
    }
    putJsonArray("labels") {
        labels.forEach {
            addJsonObject {
                put("id", it.id)
                put("name", it.name)
                put("key", it.key)
            }
        }
    }
    putJsonArray("folders") {
        folders.forEach {
            addJsonObject {
                put("id", it.id)
                put("name", it.name)
            }
        }
    }
    putJsonObject("settings") {
        put("displayName", settings.displayName)
        put("largeView", settings.largeView)
        settings.viewSize?.let { put("viewSize", it) }
        put("binDays", settings.binDays)
    }
// The library writes half an emoji as it is, and UTF-8 then turns it into "?". JSON.stringify escapes it, which
// keeps it, so do the same. Outside of strings there is nothing this could match.
}.toString().replace(LONE_SURROGATE) { "\\u%04x".format(it.value[0].code) }

private fun BackupDoc.json() = buildJsonObject {
    put("id", id)
    put("key", key)
    put("origin", origin.name.lowercase())
    put("created", created)
    val list = listState
    val label = labelState
    when {
        list != null -> {
            put("kind", "list")
            put("state", list.json())
        }
        label != null -> {
            put("kind", "label")
            put("state", label.json())
        }
        else -> {
            put("kind", JsonNull)
            put("state", JsonNull)
        }
    }
    putJsonArray("labels") { labels.forEach { add(it) } }
    put("folder", folder)
    put("rank", rank)
}

private fun JsonObjectBuilder.stamp(name: String, stamp: Stamp?) {
    if (stamp == null) {
        put(name, JsonNull)
    } else {
        putJsonObject(name) {
            put("ts", stamp.ts)
            put("c", stamp.c)
            put("id", stamp.id)
        }
    }
}

private fun ListState.json() = buildJsonObject {
    put("initialized", initialized)
    put("title", title)
    stamp("titleStamp", titleStamp)
    put("dropped", dropped)
    putJsonObject("items") {
        items.forEach { (id, item) ->
            putJsonObject(id) {
                put("text", item.text)
                stamp("textStamp", item.textStamp)
                put("checked", item.checked)
                stamp("checkedStamp", item.checkedStamp)
                stamp("created", item.created)
                put("pos", item.pos)
                stamp("posStamp", item.posStamp)
                put("deleted", item.deleted)
            }
        }
    }
}

private fun LabelState.json() = buildJsonObject {
    put("initialized", initialized)
    put("name", name)
    stamp("nameStamp", nameStamp)
    put("owner", owner)
    stamp("ownerStamp", ownerStamp)
    putJsonObject("links") {
        links.forEach { (id, link) ->
            putJsonObject(id) {
                put("list", link.list)
                put("key", link.key)
                stamp("stamp", link.stamp)
            }
        }
    }
    putJsonArray("removed") { removed.forEach { add(it) } }
}
