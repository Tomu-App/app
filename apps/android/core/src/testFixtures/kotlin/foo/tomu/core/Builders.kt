// Ports of the builders in apps/web/test/helpers.ts.
package foo.tomu.core

import foo.tomu.core.protocol.Add
import foo.tomu.core.protocol.Check
import foo.tomu.core.protocol.Del
import foo.tomu.core.protocol.DocKey
import foo.tomu.core.protocol.DocKind
import foo.tomu.core.protocol.Drop
import foo.tomu.core.protocol.EditText
import foo.tomu.core.protocol.Envelope
import foo.tomu.core.protocol.Init
import foo.tomu.core.protocol.Link
import foo.tomu.core.protocol.Meta
import foo.tomu.core.protocol.Move
import foo.tomu.core.protocol.Op
import foo.tomu.core.protocol.Sequenced
import foo.tomu.core.protocol.Title
import foo.tomu.core.protocol.Unlink
import foo.tomu.core.protocol.encryptOp
import foo.tomu.core.protocol.newDocKey
import foo.tomu.core.protocol.toBase64Url
import foo.tomu.core.store.Origin
import foo.tomu.core.sync.DocRecord
import foo.tomu.core.sync.apply
import foo.tomu.core.sync.newDocRecord

val TEST_KEY = newDocKey()

/** Valid client id used by the op builders. */
val C = "c".repeat(22)

/** Valid 22-char id (doc id, op id) derived from a short label. */
fun id22(seed: String): String = seed.padEnd(22, '_').take(22)

/** Valid 43-char doc key derived from a short label. */
fun key43(seed: String): String = seed.padEnd(43, '_').take(43)

/** Valid list record with an empty state. */
fun listDoc(id: String, origin: Origin = Origin.OWN, key: String = TEST_KEY): DocRecord =
    newDocRecord(id, key, origin, DocKind.LIST).also { it.created = true }

/**
 * Op builder: fills `c` and `ts`; the caller supplies the rest, named as in the JSON form. Nothing is validated
 * here, so tests can build ops that the reducers must refuse.
 */
@Suppress("UNCHECKED_CAST")
fun op(t: String, vararg fields: Pair<String, Any>, ts: Long = 1): Op {
    val rest = fields.toMap()
    fun string(name: String) = rest.getValue(name) as String
    return when (t) {
        "init" -> Init(C, ts, DocKind.valueOf(string("kind").uppercase()))
        "title" -> Title(C, ts, string("text"))
        "drop" -> Drop(C, ts)
        "add" -> Add(C, ts, string("item"), string("text"), rest["pos"] as String?)
        "text" -> EditText(C, ts, string("item"), string("text"))
        "check" -> Check(C, ts, string("item"), rest.getValue("value") as Boolean)
        "move" -> Move(C, ts, string("item"), string("pos"))
        "del" -> Del(C, ts, string("item"))
        "meta" -> Meta(C, ts, string("name"), string("owner"))
        "link" -> Link(C, ts, string("list"), string("key"))
        "unlink" -> Unlink(C, ts, string("list"), rest.getValue("seen") as List<String>)
        else -> error("unknown op type $t")
    }
}

/** Label record built from an init op and one link op per member (listId to listKey). */
fun labelDoc(
    id: String,
    members: List<Pair<String, String>>,
    origin: Origin = Origin.LINK,
    key: String = TEST_KEY,
): DocRecord {
    val rec = newDocRecord(id, key, origin, null)
    rec.apply(id22("init"), op("init", "kind" to "label"))
    members.forEachIndexed { i, (list, k) ->
        rec.apply(id22("link$i"), op("link", "list" to list, "key" to k, ts = i + 2L))
    }
    return rec
}

/** Valid envelope whose 22-char id is derived from the seed. */
fun env(seed: String): Envelope {
    val id = toBase64Url(seed.padEnd(16, '_').take(16).encodeToByteArray())
    return Envelope(id, "A".repeat(16), "A".repeat(22))
}

/** Encrypts ops into server-side sequenced envelopes; `ops` are opId to op, seq counts up from firstSeq. */
fun encrypted(docId: String, key: String, ops: List<Pair<String, Op>>, firstSeq: Long = 1): List<Sequenced> {
    val k = requireNotNull(DocKey.import(key)) { "bad test key" }
    return ops.mapIndexed { i, (opId, o) -> Sequenced(firstSeq + i, encryptOp(docId, k, o, opId)) }
}
