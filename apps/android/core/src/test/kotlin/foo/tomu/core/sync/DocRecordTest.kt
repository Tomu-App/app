package foo.tomu.core.sync

import foo.tomu.core.id22
import foo.tomu.core.key43
import foo.tomu.core.merge.LabelState
import foo.tomu.core.merge.ListState
import foo.tomu.core.merge.view
import foo.tomu.core.op
import foo.tomu.core.protocol.DocKind
import foo.tomu.core.store.Origin
import foo.tomu.core.store.StoredDoc
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private val D = id22("doc")
private val K = key43("key")
private const val ITEM = "11111111-1111-4111-8111-111111111111"

private val EMPTY_LIST = Json.encodeToString(ListState.serializer(), ListState())
private val EMPTY_LABEL = Json.encodeToString(LabelState.serializer(), LabelState())

class DocRecordTest {
    private val logger = Logger.getLogger("foo.tomu.core")
    private val warnings = mutableListOf<String>()
    private val capture = object : Handler() {
        override fun publish(record: LogRecord) {
            warnings += record.message
        }

        override fun flush() = Unit
        override fun close() = Unit
    }

    @Before
    fun captureLog() {
        logger.addHandler(capture)
        logger.useParentHandlers = false
    }

    @After
    fun releaseLog() {
        logger.removeHandler(capture)
        logger.useParentHandlers = true
    }

    @Test
    fun `kindOf maps label ops to label and the rest to list`() {
        assertEquals(DocKind.LABEL, kindOf(op("init", "kind" to "label")))
        assertEquals(DocKind.LIST, kindOf(op("init", "kind" to "list")))
        assertEquals(DocKind.LABEL, kindOf(op("meta", "name" to "x", "owner" to "y")))
        assertEquals(DocKind.LABEL, kindOf(op("link", "list" to D, "key" to K)))
        assertEquals(DocKind.LABEL, kindOf(op("unlink", "list" to D, "seen" to emptyList<String>())))
        assertEquals(DocKind.LIST, kindOf(op("add", "item" to ITEM, "text" to "x")))
        assertEquals(DocKind.LIST, kindOf(op("drop")))
    }

    @Test
    fun `newDocRecord sets defaults and an empty state matching the kind`() {
        val own = newDocRecord(D, K, Origin.OWN, DocKind.LIST)
        assertEquals(
            StoredDoc(
                id = D,
                key = K,
                origin = Origin.OWN,
                created = false,
                missing = false,
                full = false,
                lastSeq = 0,
                labels = emptyList(),
                folder = null,
                rank = 0,
                binUntil = null,
                kind = DocKind.LIST,
                state = EMPTY_LIST,
            ),
            own.toStored(),
        )
        assertNull(own.labelState)
        assertEquals(-4L, newDocRecord(D, K, Origin.OWN, DocKind.LIST, -4).rank)

        val label = newDocRecord(D, K, Origin.LINK, DocKind.LABEL)
        assertTrue(label.created)
        assertEquals(DocKind.LABEL, label.kind)
        assertNull(label.listState)
        assertEquals(EMPTY_LABEL, label.toStored().state)

        val unknown = newDocRecord(D, K, Origin.LABEL, null)
        assertTrue(unknown.created)
        assertNull(unknown.kind)
        assertNull(unknown.listState)
        assertNull(unknown.labelState)
        assertNull(unknown.toStored().state)
    }

    @Test
    fun `a record cannot hold both states`() {
        assertThrows(IllegalArgumentException::class.java) {
            DocRecord(D, K, Origin.OWN, created = false, listState = ListState(), labelState = LabelState())
        }
    }

    @Test
    fun `first op decides the kind init carries it`() {
        val rec = newDocRecord(D, K, Origin.LINK, null)
        rec.apply(id22("1"), op("init", "kind" to "label"))
        assertEquals(DocKind.LABEL, rec.kind)
        assertTrue(rec.labelState!!.initialized)
    }

    @Test
    fun `a list op before init still makes it a list`() {
        val rec = newDocRecord(D, K, Origin.LINK, null)
        rec.apply(id22("1"), op("add", "item" to ITEM, "text" to "Milch"))
        assertEquals(DocKind.LIST, rec.kind)
        val state = rec.listState!!
        assertFalse(state.initialized)
        assertEquals("Milch", state.items.getValue(ITEM).text)
        assertNotNull(state.items.getValue(ITEM).created)
        rec.apply(id22("2"), op("init", "kind" to "list"))
        assertTrue(state.initialized)
    }

    @Test
    fun `ops of the other kind are ignored`() {
        val rec = newDocRecord(D, K, Origin.OWN, DocKind.LIST)
        rec.apply(id22("1"), op("meta", "name" to "x", "owner" to "y"))
        assertEquals(EMPTY_LIST, rec.toStored().state)
        assertEquals(1, warnings.size)
        assertTrue(D in warnings.single())

        val label = newDocRecord(D, K, Origin.OWN, DocKind.LABEL)
        label.apply(id22("2"), op("drop"))
        assertEquals(EMPTY_LABEL, label.toStored().state)
        assertEquals(2, warnings.size)
    }

    @Test
    fun `invalid ops are ignored`() {
        val rec = newDocRecord(D, K, Origin.OWN, DocKind.LIST)
        rec.apply(id22("1"), op("add", "item" to "not-a-uuid", "text" to "x"))
        assertEquals(EMPTY_LIST, rec.toStored().state)
    }

    @Test
    fun `drop marks the record dropped`() {
        val rec = newDocRecord(D, K, Origin.OWN, DocKind.LIST)
        assertFalse(rec.isDropped())
        rec.apply(id22("1"), op("drop"))
        assertTrue(rec.isDropped())
    }

    @Test
    fun `labels and unknown kinds are never dropped`() {
        assertFalse(newDocRecord(D, K, Origin.LINK, null).isDropped())
        assertFalse(newDocRecord(D, K, Origin.LINK, DocKind.LABEL).isDropped())
    }

    @Test
    fun `a record survives storing`() {
        val rec = newDocRecord(D, K, Origin.LINK, null, 3)
        rec.apply(id22("1"), op("add", "item" to ITEM, "text" to "Milch"))
        rec.missing = true
        rec.full = true
        rec.lastSeq = 7
        rec.labels = listOf("P")
        rec.folder = "F"
        rec.binUntil = 99
        val stored = rec.toStored()
        val back = stored.toRecord()
        assertEquals(stored, back.toStored())
        assertEquals(rec.listState!!.view(), back.listState!!.view())

        val label = newDocRecord(D, K, Origin.OWN, DocKind.LABEL)
        label.apply(id22("2"), op("link", "list" to D, "key" to K))
        assertEquals(label.toStored(), label.toStored().toRecord().toStored())

        val unknown = newDocRecord(D, K, Origin.LINK, null).toStored()
        assertNull(unknown.toRecord().kind)
    }

    @Test
    fun `a stored record does not change with the record`() {
        val rec = newDocRecord(D, K, Origin.OWN, DocKind.LIST)
        val labels = mutableListOf("P")
        rec.labels = labels
        val stored = rec.toStored()
        labels += "Q"
        rec.apply(id22("1"), op("drop"))
        assertEquals(listOf("P"), stored.labels)
        assertEquals(EMPTY_LIST, stored.state)
    }

    @Test
    fun `unreadable stored state fails without quoting it`() {
        val stored = newDocRecord(D, K, Origin.OWN, DocKind.LIST).toStored().copy(state = """{"title":"secret",""")
        val error = assertThrows(IllegalStateException::class.java) { stored.toRecord() }
        assertTrue(D in error.message!!)
        assertFalse("secret" in error.stackTraceToString())
    }

    @Test
    fun `records print no content`() {
        val rec = newDocRecord(D, "secretKey", Origin.OWN, DocKind.LIST)
        rec.apply(id22("1"), op("title", "text" to "secretTitle"))
        assertFalse("secret" in rec.toString())
        assertFalse("secret" in rec.toStored().toString())
    }
}
