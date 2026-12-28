package foo.tomu.core.backup

import foo.tomu.core.merge.ItemState
import foo.tomu.core.merge.LabelState
import foo.tomu.core.merge.LinkEntry
import foo.tomu.core.merge.ListState
import foo.tomu.core.merge.Stamp
import foo.tomu.core.protocol.Envelope
import foo.tomu.core.protocol.MAX_SAFE_INTEGER
import foo.tomu.core.protocol.string
import foo.tomu.core.protocol.vectorFile
import foo.tomu.core.protocol.vectors
import foo.tomu.core.store.Folder
import foo.tomu.core.store.Origin
import foo.tomu.core.store.PendingOp
import foo.tomu.core.store.TombstoneKind
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private const val PASSWORD = "correct horse"

private fun id(prefix: String) = prefix.padEnd(22, 'A')

private fun key(prefix: String) = prefix.padEnd(43, 'A')

private val stamp = Stamp(1_793_900_000_000, "client", "op")

private fun listState() = ListState(
    initialized = true,
    title = "Wochenende",
    titleStamp = stamp,
    items = mutableMapOf(
        "0b6f3c2e-8a4d-4c1e-9f7a-2d5b6e8c9a10" to
            ItemState("Brötchen 🥐\nund \"Käse\" \\ \u0001", stamp, true, stamp, stamp, "V", stamp, false),
        "1c7a4d3f-9b5e-4d2f-8a8b-3e6c7f9dab21" to ItemState(deleted = true),
    ),
    seen = mutableSetOf("op"),
// Half an emoji: a file may hold one in a text, and it must not turn into "?".
).also { it.items.getValue("1c7a4d3f-9b5e-4d2f-8a8b-3e6c7f9dab21").text = "\uD83E" }

private fun labelState() = LabelState(
    initialized = true,
    name = "Familie",
    nameStamp = stamp,
    owner = "Lisa",
    ownerStamp = stamp,
    links = mutableMapOf(id("link") to LinkEntry(id("list1"), key("listkey1"), stamp)),
    removed = mutableSetOf(id("gone")),
    seen = mutableSetOf("op"),
)

private fun full() = BackupPayload(
    docs = listOf(
        BackupDoc(
            id("list1"), key("listkey1"), Origin.OWN, true, listOf(id("private")), "folder-1",
            -MAX_SAFE_INTEGER, listState = listState(),
        ),
        BackupDoc(id("label1"), key("labelkey"), Origin.LINK, true, rank = MAX_SAFE_INTEGER, labelState = labelState()),
        BackupDoc(id("loading"), key("loadkey"), Origin.LABEL, false),
    ),
    outbox = listOf(
        PendingOp(id("list1"), Envelope(id("op7"), "AAAAAAAAAAAAAAAA", "c2VjcmV0")),
        PendingOp(id("list1"), Envelope(id("op8"), "BBBBBBBBBBBBBBBB", "c2VjcmV0")),
    ),
    tombstones = mapOf(id("gone1") to TombstoneKind.DROPPED, id("gone2") to TombstoneKind.FORGOTTEN),
    labels = listOf(BackupLabel(id("private"), "Einkauf", key("privatekey"))),
    folders = listOf(Folder("folder-1", "Zuhause")),
    settings = BackupSettings("Mike", true, 30, 21),
)

class BackupFormatTest {
    private val keys = HashMap<String, ByteArray>()

    // Most vectors share password and salt, so the slow derivation runs once for each.
    private val cached: Derive = { password, salt, iterations ->
        keys.getOrPut("${password.toList()}${salt.toList()}$iterations") { pbkdf2(password, salt, iterations) }
    }

    private val never: Derive = { _, _, _ -> throw AssertionError("derived a key") }

    private fun failure(block: () -> Unit) = assertThrows(BackupException::class.java) { block() }.reason

    @Test
    fun `the vectors`() {
        vectorFile("backup.json").vectors("backup.json").forEach { case ->
            val name = case.string("name")!!
            val bytes = case.string("file")!!.encodeToByteArray()
            fun open() = openBackup(bytes, case.string("password")!!, cached)
            val error = case.string("error")
            if (error == null) {
                val payload = try {
                    open()
                } catch (e: BackupException) {
                    fail("$name: ${e.reason}")
                    return@forEach
                }
                assertEquals(name, case["payload"], Json.parseToJsonElement(payload.toJson()))
            } else {
                assertEquals(name, BackupError.valueOf(error.uppercase()), failure { open() })
            }
        }
    }

    @Test
    fun `a payload with every field survives a round trip`() {
        val opened = openBackup(sealBackup(full(), PASSWORD), PASSWORD, cached)

        assertEquals(Json.parseToJsonElement(full().toJson()), Json.parseToJsonElement(opened.toJson()))
        assertEquals("\uD83E", opened.docs[0].listState!!.items.values.last().text)
        assertEquals(-MAX_SAFE_INTEGER, opened.docs[0].rank)
        assertEquals(emptySet<String>(), opened.docs[0].listState!!.seen)
        assertEquals(emptySet<String>(), opened.docs[1].labelState!!.seen)
    }

    @Test
    fun `salt and nonce are written as given`() {
        val file = sealBackup(full(), PASSWORD, ByteArray(16), ByteArray(12)).decodeToString()

        assertTrue(
            file.startsWith(
                """{"format":"tomu-backup","version":1,"kdf":{"name":"PBKDF2-HMAC-SHA256","iterations":600000,""" +
                    """"salt":"AAAAAAAAAAAAAAAAAAAAAA"},"nonce":"AAAAAAAAAAAAAAAA","content":"""",
            ),
        )
    }

    @Test
    fun `sealing drops folder and label ids that point nowhere`() {
        val payload = full().copy(labels = emptyList(), folders = emptyList())

        val opened = openBackup(sealBackup(payload, PASSWORD), PASSWORD, cached)

        assertEquals(emptyList<String>(), opened.docs[0].labels)
        assertEquals(null, opened.docs[0].folder)
    }

    @Test
    fun `sealing refuses what the reader would refuse`() {
        val payload = full()
        listOf(
            payload.copy(docs = payload.docs + payload.docs[0]),
            payload.copy(docs = listOf(BackupDoc("short", key("k"), Origin.OWN, true))),
            payload.copy(outbox = payload.outbox + payload.outbox[0]),
            payload.copy(settings = BackupSettings("", false, 8)),
            payload.copy(settings = BackupSettings("", false, 0, 15)),
        ).forEach { assertEquals(BackupError.DAMAGED, failure { sealBackup(it, PASSWORD) }) }
    }

    @Test
    fun `a view size that would only fit after losing its upper half is refused`() {
        val json = full().copy(settings = BackupSettings("", false, 0, 18)).toJson()
        // 2^32 + 18: as an Int it is 18.
        val wrapped = json.replace(""""viewSize":18""", """"viewSize":4294967314""")

        assertThrows(BackupException::class.java) { readPayload(Json.parseToJsonElement(wrapped).jsonObject) }
        assertEquals(18, readPayload(Json.parseToJsonElement(json).jsonObject).settings.viewSize)
    }

    @Test
    fun `a file over the limit is neither written nor read`() {
        val huge = full().copy(settings = BackupSettings("a".repeat(MAX_BACKUP_BYTES * 3 / 4), false, 0))

        assertEquals(BackupError.TOO_LARGE, failure { sealBackup(huge, PASSWORD) })
        assertEquals(BackupError.TOO_LARGE, failure { openBackup(ByteArray(MAX_BACKUP_BYTES + 1), PASSWORD, never) })
    }

    @Test
    fun `everything before the password is checked without a key`() {
        val file = sealBackup(full(), PASSWORD).decodeToString()
        fun open(text: String) = failure { openBackup(text.encodeToByteArray(), PASSWORD, never) }

        assertEquals(BackupError.NOT_BACKUP, open("\u0000\u0001video"))
        assertEquals(BackupError.NOT_BACKUP, open("\uFEFF\uFEFF$file"))
        assertEquals(BackupError.NEWER_VERSION, open(file.replace("\"version\":1", "\"version\":2")))
        assertEquals(BackupError.DAMAGED, open(file.replace("600000", "5000001")))
        assertEquals(BackupError.WRONG_PASSWORD, failure { openBackup(file.encodeToByteArray(), "", never) })
    }

    @Test
    fun `one byte order mark before the file is dropped`() {
        val file = sealBackup(full(), PASSWORD)
        val marked = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + file

        assertEquals(3, openBackup(marked, PASSWORD, cached).docs.size)
    }

    @Test
    fun `key derivation matches the platform's PBKDF2`() {
        val salt = ByteArray(16) { it.toByte() }
        val platform = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(PASSWORD.toCharArray(), salt, 1000, 256))
            .encoded

        assertArrayEquals(platform, pbkdf2(PASSWORD.encodeToByteArray(), salt, 1000))
    }

    @Test
    fun `no toString shows content`() {
        val payload = full()
        val shown = listOf(payload, payload.docs[0], payload.labels[0], payload.settings).joinToString()

        assertEquals("BackupPayload, BackupDoc(id=${id("list1")}), BackupLabel(id=${id("private")}), BackupSettings", shown)
    }
}
