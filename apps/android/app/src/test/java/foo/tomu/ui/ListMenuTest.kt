package foo.tomu.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import foo.tomu.R
import foo.tomu.core.MemoryStore
import foo.tomu.core.TEST_KEY
import foo.tomu.core.id22
import foo.tomu.core.labelDoc
import foo.tomu.core.listDoc
import foo.tomu.core.op
import foo.tomu.core.protocol.newDocId
import foo.tomu.core.store.Change
import foo.tomu.core.store.Origin
import foo.tomu.core.sync.apply
import foo.tomu.core.sync.toStored
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// A small phone, with real text measurement: dragging depends on where the rows are.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h640dp")
class ListMenuTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val store = MemoryStore()
    private var started: UiHarness? = null

    /** Started on first use, so that a test can put records into the store before. */
    private val harness get() = started ?: UiHarness(rule, store).also { started = it }
    private val tomu get() = harness.tomu

    @After
    fun close() {
        started?.close()
    }

    private fun string(id: Int, vararg args: Any) = rule.activity.getString(id, *args)

    private fun newList(title: String = "Shopping", folderId: String? = null) =
        runBlocking { tomu.createList(title, folderId = folderId) }

    /** A list of someone else, as if it had come through its link or through a shared label. */
    private fun foreignList(origin: Origin): String {
        val id = newDocId()
        val list = listDoc(id, origin).apply {
            apply(id22("init"), op("init", "kind" to "list"))
            apply(id22("title"), op("title", "text" to "Theirs", ts = 2))
        }
        val label = if (origin == Origin.LABEL) labelDoc(newDocId(), listOf(id to TEST_KEY)).toStored() else null
        runBlocking { store.commit(Change(putDocs = listOfNotNull(list.toStored(), label))) }
        return id
    }

    /** A label in the picker; a tag says its kind along with the name. */
    private fun labelChoice(name: String) = rule.onNode(hasText(name, substring = true) and isToggleable())

    private fun titles() = tomu.state.value.lists.map { it.title }

    private fun button(id: Int) = rule.onNode(hasText(string(id)) and hasClickAction())

    private fun row(title: String) = rule.onNode(hasText(title) and hasClickAction())

    private fun holdRow(title: String) {
        row(title).performTouchInput { longClick() }
        rule.waitForIdle()
    }

    private fun tap(id: Int) {
        button(id).performClick()
        rule.waitForIdle()
    }

    private fun openListMenu() {
        rule.onNodeWithContentDescription(string(R.string.menu_open)).performClick()
        rule.waitForIdle()
    }

    private fun startOrdering(title: String) {
        holdRow(title)
        tap(R.string.change_order)
    }

    private fun grip(title: String) = rule.onNodeWithContentDescription(string(R.string.list_move, title))

    private fun actions(title: String) =
        row(title).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()

    private fun actionLabels(title: String) = actions(title).map { it.label }

    private fun act(title: String, label: Int) {
        val action = actions(title).single { it.label == string(label) }
        rule.runOnUiThread { action.action() }
        rule.waitForIdle()
    }

    private fun top(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    /** Takes the list by its grip and holds it `rows` rows further down. */
    private fun dragBy(title: String, rows: Float) {
        val height = row(title).fetchSemanticsNode().size.height
        grip(title).performTouchInput { down(center) }
        rule.waitForIdle()
        val steps = 12
        repeat(steps) {
            grip(title).performTouchInput { moveBy(Offset(0f, rows * height / steps)) }
            rule.waitForIdle()
        }
    }

    private fun release(title: String) {
        grip(title).performTouchInput { up() }
        rule.waitForIdle()
    }

    /** Changes run in the order they were asked for: once this one is done, what was asked before is too. */
    private fun settle() {
        runBlocking { tomu.createFolder("done") }
        rule.waitForIdle()
    }

    private fun assertNoSaveError() = rule.onNodeWithText(string(R.string.save_failed)).assertDoesNotExist()

    @Test
    fun `own list asks delete_list_body`() {
        val id = newList()
        harness.show(Screen.ListDetail(id))
        openListMenu()

        tap(R.string.menu_delete)

        rule.onNodeWithText(string(R.string.delete_list_title)).assertExists()
        rule.onNodeWithText(string(R.string.delete_list_body)).assertExists()
        tap(R.string.confirm_cancel)
        rule.onNodeWithText(string(R.string.delete_list_body)).assertDoesNotExist()
        assertEquals(listOf("Shopping"), titles())

        openListMenu()
        tap(R.string.menu_delete)
        tap(R.string.delete_list_confirm)
        harness.await { harness.ui.nav.current == Screen.Overview }

        assertTrue(titles().isEmpty())
        rule.onNodeWithText(string(R.string.bin_undo_text)).assertDoesNotExist()
    }

    @Test
    fun `linked list asks remove_list_body_link`() {
        foreignList(Origin.LINK)
        harness.show(Screen.Overview)
        holdRow("Theirs")
        button(R.string.menu_delete).assertDoesNotExist()

        tap(R.string.menu_remove)

        rule.onNodeWithText(string(R.string.remove_list_title)).assertExists()
        rule.onNodeWithText(string(R.string.remove_list_body_link)).assertExists()
        tap(R.string.remove_list_confirm)
        harness.await { titles().isEmpty() }
    }

    @Test
    fun `label list asks remove_list_body_label`() {
        foreignList(Origin.LABEL)
        harness.show(Screen.Overview)
        holdRow("Theirs")

        tap(R.string.menu_remove)

        rule.onNodeWithText(string(R.string.remove_list_body_label)).assertExists()
        tap(R.string.remove_list_confirm)
        harness.await { titles().isEmpty() }
    }

    @Test
    fun `with the wastebin on there is no question and undo restores`() {
        runBlocking { tomu.setBinDays(7) }
        val id = newList()
        val milk = runBlocking { tomu.addItem(id, "Milk")!!.also { tomu.addItem(id, "Bread") } }
        harness.show(Screen.ListDetail(id))
        // An entry delete that still waits: it is sent first, so that the bar offers the list.
        rule.runOnUiThread {
            harness.ui.pending.schedule(id, listOf(milk)) { ids -> ids.forEach { tomu.deleteItem(id, it) } }
        }
        openListMenu()

        tap(R.string.menu_delete)
        harness.await { harness.ui.nav.current == Screen.Overview }
        rule.waitForIdle()

        rule.onNodeWithText(string(R.string.delete_list_body)).assertDoesNotExist()
        assertTrue(titles().isEmpty())
        assertEquals(listOf("Bread"), tomu.state.value.views.getValue(id).items.map { it.text })
        rule.onNodeWithText(string(R.string.bin_undo_text)).assertExists()

        tap(R.string.undo_button)
        harness.await { titles() == listOf("Shopping") }
        rule.onNodeWithText("Shopping").assertExists()
        assertNoSaveError()
    }

    @Test
    fun `tapping the title renames`() {
        val id = newList()
        harness.show(Screen.ListDetail(id))

        rule.onNodeWithContentDescription(string(R.string.rename_list_named, "Shopping")).performClick()
        rule.waitForIdle()

        rule.onNodeWithText(string(R.string.rename_title)).assertExists()
        rule.onNode(hasSetTextAction() and hasText("Shopping")).performTextReplacement("  ")
        button(R.string.new_list_save).performClick()
        rule.onNode(hasSetTextAction() and hasText("  ")).performTextReplacement("Barbecue")
        tap(R.string.new_list_save)
        harness.await { titles() == listOf("Barbecue") }
        rule.waitForIdle()

        rule.onNodeWithText(string(R.string.rename_title)).assertDoesNotExist()
        rule.onNodeWithText("Barbecue").assertExists()
    }

    @Test
    fun `back from renaming shows the menu without change order`() {
        val id = newList()
        harness.show(Screen.ListDetail(id))
        openListMenu()
        button(R.string.change_order).assertDoesNotExist()

        tap(R.string.menu_rename)
        tap(R.string.menu_back)

        rule.onNodeWithText(string(R.string.menu_title)).assertExists()
        tap(R.string.menu_share)
        assertEquals(Screen.ListShare(id), harness.ui.nav.current)
    }

    @Test
    fun `labels and folder are saved at once`() {
        val (label, folder) = runBlocking { tomu.createLabel("Family") to tomu.createFolder("Home") }
        newList()
        harness.show(Screen.Overview)

        holdRow("Shopping")
        tap(R.string.menu_labels)
        labelChoice("Family").performClick()
        harness.await { tomu.state.value.lists.single().labelIds == listOf(label) }
        tap(R.string.menu_back)
        tap(R.string.menu_folder)
        rule.onNode(hasText("Home") and hasClickAction()).performClick()
        harness.await { tomu.state.value.lists.single().folderId == folder }
        assertNoSaveError()
    }

    @Test
    fun `a label that takes no more lists leaves the choice as it was`() {
        val labelId = newDocId()
        val label = labelDoc(labelId, emptyList(), Origin.OWN).apply {
            apply(id22("meta"), op("meta", "name" to "Family", "owner" to "Sam", ts = 5))
            full = true
        }
        runBlocking { store.commit(Change(putDocs = listOf(label.toStored()))) }
        newList()
        harness.show(Screen.Overview)

        holdRow("Shopping")
        tap(R.string.menu_labels)
        labelChoice("Family").performClick()
        // Sharing the list with the label is asked about first.
        tap(R.string.menu_share)
        settle()

        labelChoice("Family").assertIsOff()
        assertTrue(tomu.state.value.lists.single().labelIds.isEmpty())
        assertNoSaveError()
    }

    @Test
    fun `change order shows grips until done`() {
        newList("Shopping")
        newList("Garden")
        harness.show(Screen.Overview)
        grip("Shopping").assertDoesNotExist()
        assertTrue(actionLabels("Shopping").isEmpty())

        startOrdering("Shopping")

        rule.onNodeWithText(string(R.string.menu_title)).assertDoesNotExist()
        grip("Shopping").assertExists()
        grip("Garden").assertExists()
        button(R.string.new_list).assertDoesNotExist()

        tap(R.string.onboarding_done)

        grip("Shopping").assertDoesNotExist()
        button(R.string.new_list).assertExists()

        // System back ends it too.
        startOrdering("Garden")
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()

        grip("Garden").assertDoesNotExist()
        button(R.string.new_list).assertExists()
    }

    @Test
    fun `lists move only inside their folder`() {
        val folder = runBlocking { tomu.createFolder("Home") }
        // A new list goes on top.
        newList("Tools", folder)
        newList("Garden", folder)
        newList("Work")
        newList("Shopping")
        harness.show(Screen.Overview)
        startOrdering("Shopping")
        fun shown() = listOf("Shopping", "Work", "Home", "Garden", "Tools").sortedBy(::top)
        fun inGroup(folderId: String?) = tomu.state.value.lists.filter { it.folderId == folderId }.map { it.title }

        assertEquals(listOf(string(R.string.move_down)), actionLabels("Shopping"))
        assertEquals(listOf(string(R.string.move_up)), actionLabels("Work"))
        assertEquals(listOf(string(R.string.move_down)), actionLabels("Garden"))

        // Far into the other folder: only the lists of its own give way.
        dragBy("Shopping", 4f)
        assertEquals(listOf("Shopping", "Work"), inGroup(null))
        release("Shopping")
        harness.await { inGroup(null) == listOf("Work", "Shopping") }
        rule.waitForIdle()

        assertEquals(listOf("Garden", "Tools"), inGroup(folder))
        assertEquals(listOf("Work", "Shopping", "Home", "Garden", "Tools"), shown())

        act("Tools", R.string.move_up)
        harness.await { inGroup(folder) == listOf("Tools", "Garden") }
        assertEquals(listOf("Work", "Shopping"), inGroup(null))
        assertNoSaveError()
    }

    @Test
    fun `a list deleted elsewhere while it is held shows no error`() {
        newList("Tools")
        newList("Garden")
        val id = newList("Shopping")
        harness.show(Screen.Overview)
        startOrdering("Shopping")
        dragBy("Shopping", 1f)

        runBlocking { tomu.deleteList(id) }
        rule.waitForIdle()
        settle()

        rule.onNodeWithText("Shopping").assertDoesNotExist()
        assertEquals(listOf("Garden", "Tools"), titles())
        assertNoSaveError()
        // The grip is gone, the finger of the test is still down.
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        // Nothing is left held: the screen follows changes, and the next drag works.
        runBlocking { tomu.reorderLists(tomu.state.value.lists.map { it.id }.reversed()) }
        rule.waitForIdle()
        assertTrue(top("Tools") < top("Garden"))
        dragBy("Tools", 1f)
        release("Tools")
        harness.await { titles() == listOf("Garden", "Tools") }
    }

    @Test
    fun `menu closes when the list vanishes`() {
        runBlocking { tomu.createLabel("Family") }
        val first = newList("Shopping")
        val second = newList("Garden")
        harness.show(Screen.Overview)

        holdRow("Shopping")
        tap(R.string.menu_labels)
        labelChoice("Family").assertExists()
        runBlocking { tomu.deleteList(first) }
        rule.waitForIdle()

        labelChoice("Family").assertDoesNotExist()
        rule.onNodeWithContentDescription(string(R.string.dialog_close)).assertDoesNotExist()
        assertNoSaveError()

        // The question goes too.
        holdRow("Garden")
        tap(R.string.menu_delete)
        runBlocking { tomu.deleteList(second) }
        rule.waitForIdle()

        rule.onNodeWithText(string(R.string.delete_list_body)).assertDoesNotExist()
        assertNoSaveError()
    }
}
