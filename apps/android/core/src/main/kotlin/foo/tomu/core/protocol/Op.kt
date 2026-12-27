package foo.tomu.core.protocol

// Own limits so one op always fits into a 4 KB envelope (spec: "Max. Größe einer Envelope 4 KB").
// 900 so that even 3-byte characters (e.g. Japanese) stay under 4 KB after encryption and base64url.
// All lengths are UTF-16 units, as in the web client.
const val MAX_ITEM_TEXT = 900
const val MAX_TITLE = 200
const val MAX_LABEL_NAME = 100
const val MAX_OWNER = 50
const val MAX_SEEN = 100

/** The largest integer every client can read exactly (JavaScript's `Number.MAX_SAFE_INTEGER`). */
internal const val MAX_SAFE_INTEGER = 9007199254740991L

// The UUIDs the web client accepts: versions 1 to 8, the nil UUID and the all-f UUID.
private val UUID = Regex(
    "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}" +
        "|00000000-0000-0000-0000-000000000000|ffffffff-ffff-ffff-ffff-ffffffffffff",
)

enum class DocKind { LIST, LABEL }

/**
 * One change to a list or a label, `ts` and `c` being its logical timestamp.
 * Ops carry texts and keys, so every `toString` gives the class name only.
 */
sealed interface Op {
    val c: String
    val ts: Long
}

sealed interface ListOp : Op

sealed interface LabelOp : Op

data class Init(override val c: String, override val ts: Long, val kind: DocKind) : ListOp, LabelOp {
    override fun toString() = "Init"
}

data class Title(override val c: String, override val ts: Long, val text: String) : ListOp {
    override fun toString() = "Title"
}

data class Drop(override val c: String, override val ts: Long) : ListOp {
    override fun toString() = "Drop"
}

data class Add(override val c: String, override val ts: Long, val item: String, val text: String, val pos: String?) :
    ListOp {
    override fun toString() = "Add"
}

data class EditText(override val c: String, override val ts: Long, val item: String, val text: String) : ListOp {
    override fun toString() = "EditText"
}

data class Check(override val c: String, override val ts: Long, val item: String, val value: Boolean) : ListOp {
    override fun toString() = "Check"
}

data class Move(override val c: String, override val ts: Long, val item: String, val pos: String) : ListOp {
    override fun toString() = "Move"
}

data class Del(override val c: String, override val ts: Long, val item: String) : ListOp {
    override fun toString() = "Del"
}

data class Meta(override val c: String, override val ts: Long, val name: String, val owner: String) : LabelOp {
    override fun toString() = "Meta"
}

data class Link(override val c: String, override val ts: Long, val list: String, val key: String) : LabelOp {
    override fun toString() = "Link"
}

data class Unlink(override val c: String, override val ts: Long, val list: String, val seen: List<String>) : LabelOp {
    override fun toString() = "Unlink"
}

/** Whether the shared schema accepts this op. */
fun Op.isValid(): Boolean = isId22(c) && ts in 0..MAX_SAFE_INTEGER && when (this) {
    is Init, is Drop -> true
    is Title -> isText(text, MAX_TITLE)
    is Add -> isUuid(item) && isText(text, MAX_ITEM_TEXT, multiline = true) && (pos == null || isPos(pos))
    is EditText -> isUuid(item) && isText(text, MAX_ITEM_TEXT, multiline = true)
    is Check -> isUuid(item)
    is Move -> isUuid(item) && isPos(pos)
    is Del -> isUuid(item)
    is Meta -> isText(name, MAX_LABEL_NAME) && isText(owner, MAX_OWNER)
    is Link -> isId22(list) && isDocKey(key)
    is Unlink -> isId22(list) && seen.size <= MAX_SEEN && seen.all(::isId22)
}

internal fun isUuid(s: String): Boolean = UUID.matches(s)

// No control characters: JSON escapes them to 6 bytes each. Entry text may contain "\n" (`multiline`),
// which costs 2 bytes in JSON, so 900 characters still fit into 4 KB.
private fun isText(s: String, max: Int, multiline: Boolean = false): Boolean =
    s.length <= max && jsTrim(s).isNotEmpty() && isWellFormed(s) &&
        s.none { (it < ' ' && !(multiline && it == '\n')) || it == '\u007F' }

// Lone surrogates (e.g. from a cut emoji) would be escaped to 6 bytes each and break the 4 KB limit.
private fun isWellFormed(s: String): Boolean {
    var i = 0
    while (i < s.length) {
        if (s[i].isHighSurrogate() && s.getOrNull(i + 1)?.isLowSurrogate() == true) {
            i += 2
        } else if (s[i].isSurrogate()) {
            return false
        } else {
            i++
        }
    }
    return true
}
