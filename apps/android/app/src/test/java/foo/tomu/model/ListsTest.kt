package foo.tomu.model

import foo.tomu.core.LabelInfo
import foo.tomu.core.ListInfo
import foo.tomu.core.merge.ListItem
import foo.tomu.core.merge.ListView
import foo.tomu.core.store.Folder
import foo.tomu.core.store.Origin
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val DAY = 86_400_000L

class ListsTest {
    private fun info(id: String, folderId: String? = null) =
        ListInfo(id, title = id, labelIds = emptyList(), folderId, Origin.OWN, binUntil = null)

    private fun label(name: String, owner: String?) = LabelInfo("l", name, shared = owner != null, owner)

    @Test
    fun `openCount counts unchecked items`() {
        val items = listOf(ListItem("a", "a", false), ListItem("b", "b", true), ListItem("c", "c", false))
        assertEquals(2, openCount(ListView("x", dropped = false, items)))
        assertEquals(0, openCount(null))
    }

    @Test
    fun `groupLists puts lists without folder first, then folders by name, and keeps the input order inside a group`() {
        val folders = listOf(Folder("f1", "Urlaub"), Folder("f2", "Arbeit"), Folder("f3", "Leer"))
        val b = info("B")
        val a = info("A")
        val c = info("C", "f1")
        val d = info("D", "f2")
        assertEquals(
            listOf(
                ListGroup(null, listOf(b, a)),
                ListGroup(folders[1], listOf(d)),
                ListGroup(folders[0], listOf(c)),
            ),
            groupLists(listOf(b, a, c, d), folders, Locale.GERMAN),
        )
    }

    @Test
    fun `folders sort by the rules of the language, not by character code`() {
        val folders = listOf(Folder("z", "Zoo"), Folder("u", "Ärzte"), Folder("a", "apfel"))
        val lists = folders.map { info(it.id, it.id) }
        assertEquals(
            listOf("apfel", "Ärzte", "Zoo"),
            groupLists(lists, folders, Locale.GERMAN).map { it.folder?.name },
        )
    }

    @Test
    fun `a list whose folder is unknown counts as without folder`() {
        val lists = listOf(info("A", "gone"), info("B"))
        assertEquals(listOf(ListGroup(null, lists)), groupLists(lists, emptyList(), Locale.GERMAN))
    }

    @Test
    fun `labelText prefixes the owner of foreign shared labels`() {
        assertEquals("Lisa / Familie", labelText(label("Familie", "Lisa")))
        assertEquals("Familie", labelText(label("Familie", null)))
        assertTrue(canRename(label("Familie", null)))
        assertFalse(canRename(label("Familie", "Lisa")))
    }

    @Test
    fun `daysLeft rounds up and never shows less than 1`() {
        assertEquals(7, daysLeft(DAY * 7, 0))
        assertEquals(7, daysLeft(DAY * 7, 1))
        assertEquals(7, daysLeft(DAY * 6 + 1, 0))
        assertEquals(1, daysLeft(5, 10))
        assertEquals(1, daysLeft(0, DAY * 3))
    }

    @Test
    fun `limited keeps a text within the limit as it is`() {
        assertEquals("", limited("", 200))
        assertEquals("abc", limited("abc", 3))
        assertEquals("ab", limited("abc", 2))
    }

    @Test
    fun `limited never cuts a surrogate pair`() {
        val head = "a".repeat(199)
        assertEquals(head, limited(head + "😀", 200))
        assertEquals(head + "b", limited(head + "bc", 200))
    }

    @Test
    fun `limited never cuts an emoji of several code points`() {
        val head = "a".repeat(199)
        // Family (joined with zero width joiners), flag, skin tone, keycap, variation selector.
        for (emoji in listOf("👨‍👩‍👧", "🇩🇪", "👍🏽", "1️⃣", "❤️")) {
            for (max in head.length + 1 until head.length + emoji.length) {
                assertEquals("$emoji at $max", head, limited(head + emoji, max))
            }
            assertEquals(head + emoji, limited(head + emoji + "b", head.length + emoji.length))
        }
        assertEquals("🇩🇪", limited("🇩🇪🇫🇷", 6))
        assertEquals("", limited("👨‍👩‍👧", 3))
    }

    @Test
    fun `legalLinks gives imprint and privacy policy in the language`() {
        assertEquals("https://tomu.foo/en/legal-notice" to "https://tomu.foo/en/privacy", legalLinks("en"))
        assertEquals("https://tomu.foo/impressum" to "https://tomu.foo/datenschutz", legalLinks("de"))
    }

    @Test
    fun `neighbours are the ids before and after the moved one`() {
        val ids = listOf("a", "b", "c")
        assertEquals(null to "b", neighbours(ids, "a"))
        assertEquals("a" to "c", neighbours(ids, "b"))
        assertEquals("b" to null, neighbours(ids, "c"))
        assertEquals(null to null, neighbours(listOf("a"), "a"))
        assertEquals(null to null, neighbours(ids, "gone"))
    }
}
