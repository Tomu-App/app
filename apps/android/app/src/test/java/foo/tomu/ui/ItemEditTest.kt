package foo.tomu.ui

import android.content.Context
import android.os.Looper
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import foo.tomu.R
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// A small phone, with real text measurement: dragging depends on where the rows are.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h640dp")
class ItemEditTest {
    @get:Rule
    val rule = createComposeRule()

    private val harness = UiHarness(rule)
    private val tomu = harness.tomu

    @After
    fun close() = harness.close()

    private fun string(id: Int, vararg args: Any) =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    private fun newList(vararg entries: String): String = runBlocking {
        val id = tomu.createList("Shopping")
        entries.forEach { tomu.addItem(id, it) }
        id
    }

    private fun show(id: String, viewSize: Int = 18) = harness.show(Screen.ListDetail(id), viewSize)

    private fun items(id: String) = tomu.state.value.views.getValue(id).items

    private fun texts(id: String) = items(id).map { it.text }

    private fun itemId(id: String, text: String) = items(id).single { it.text == text }.id

    private fun tick(id: String, text: String) = runBlocking { tomu.setChecked(id, itemId(id, text), true) }

    private fun remove(id: String, text: String) = runBlocking { tomu.deleteItem(id, itemId(id, text)) }

    private fun entry(text: String) = rule.onNode(hasText(text) and isToggleable())

    private fun hold(text: String) {
        entry(text).performTouchInput { longClick() }
        rule.waitForIdle()
    }

    private fun sheetTitle() = rule.onNodeWithText(string(R.string.item_edit_title))

    /** The field of the sheet, not the one that adds entries. */
    private fun sheetField() = rule.onNode(
        hasSetTextAction() and
            hasContentDescription(string(R.string.item_text_field)),
    )

    private fun addField() = rule.onNode(
        hasSetTextAction() and
            hasContentDescription(string(R.string.add_label)),
    )

    private fun sheets() = rule.onAllNodes(hasText(string(R.string.item_edit_title))).fetchSemanticsNodes().size

    private fun typed(): String = sheetField().fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    /** By its text, or by its description where it is an icon. */
    private fun button(id: Int) =
        rule.onNode((hasText(string(id)) or hasContentDescription(string(id))) and hasClickAction())

    private fun grip(text: String) = rule.onNodeWithContentDescription(string(R.string.item_move, text))

    private fun actions(text: String) =
        entry(text).fetchSemanticsNode().config.getOrNull(SemanticsActions.CustomActions).orEmpty()

    private fun labels(text: String) = actions(text).map { it.label }

    private fun act(text: String, label: Int) {
        val action = actions(text).single { it.label == string(label) }
        rule.runOnUiThread { action.action() }
        rule.waitForIdle()
    }

    private fun top(text: String) = entry(text).fetchSemanticsNode().boundsInRoot.top

    /** The undo window runs on the main looper, not on the clock of the screen. */
    private fun pass(millis: Long) = rule.runOnUiThread {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
    }

    /** Takes the entry by its grip and holds it `rows` rows further down. */
    private fun dragBy(text: String, rows: Float) {
        val height = entry(text).fetchSemanticsNode().size.height
        grip(text).performTouchInput { down(center) }
        rule.waitForIdle()
        val steps = 12
        repeat(steps) {
            grip(text).performTouchInput { moveBy(Offset(0f, rows * height / steps)) }
            rule.waitForIdle()
        }
    }

    private fun release(text: String) {
        grip(text).performTouchInput { up() }
        rule.waitForIdle()
    }

    /** Changes run in the order they were asked for: once this one is done, what was asked before is too. */
    private fun settle() {
        runBlocking { tomu.createFolder("done") }
        rule.waitForIdle()
    }

    @Test
    fun `long press opens the sheet with the text`() {
        val id = newList("Milk")
        show(id)

        hold("Milk")

        sheetTitle().assertIsDisplayed()
        assertEquals("Milk", typed())
        button(R.string.item_delete).assertIsDisplayed()
        button(R.string.item_save).assertIsDisplayed()
        entry("Milk").assertIsOff()
        assertTrue(items(id).none { it.checked })
    }

    @Test
    fun `holding an entry leaves the add field without focus`() {
        val id = newList("Milk")
        show(id)

        hold("Milk")
        addField().assertIsNotFocused()
        button(R.string.item_save).performClick()
        rule.waitUntil { sheets() == 0 }

        addField().assertIsNotFocused()
    }

    @Test
    fun `the add field does not get its focus back from the sheet`() {
        val id = newList("Milk")
        show(id)
        addField().performClick()
        addField().assertIsFocused()

        hold("Milk")
        addField().assertIsNotFocused()
        button(R.string.item_save).performClick()
        rule.waitUntil { sheets() == 0 }

        addField().assertIsNotFocused()
    }

    @Test
    fun `save writes the cleaned text`() {
        val id = newList("Milk")
        show(id)
        hold("Milk")

        sheetField().performTextReplacement("  Oat   milk \n\n\n two  litres \n")
        button(R.string.item_save).performClick()
        harness.await { texts(id) != listOf("Milk") }
        rule.waitForIdle()

        assertEquals(listOf("Oat milk\n\ntwo litres"), texts(id))
        sheetTitle().assertDoesNotExist()
    }

    @Test
    fun `save is off for an empty or over long text`() {
        val id = newList("Milk")
        show(id)
        hold("Milk")

        sheetField().performTextReplacement("  \n ")
        button(R.string.item_save).assertIsNotEnabled()
        sheetField().performTextReplacement("a".repeat(901))
        button(R.string.item_save).assertIsNotEnabled()
        rule.onNodeWithText(string(R.string.item_too_long)).assertExists()
        sheetField().performTextReplacement("a".repeat(900))
        button(R.string.item_save).assertIsEnabled()
        rule.onNodeWithText(string(R.string.item_too_long)).assertDoesNotExist()
    }

    @Test
    fun `the sheet opens with the cursor at the end of its field`() {
        show(newList("Milk"))
        hold("Milk")
        rule.waitForIdle()
        sheetField().assertIsFocused()
        val cursor = sheetField().fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]
        assertEquals(TextRange("Milk".length), cursor)
    }

    @Test
    fun `an entry row is at least 64 dp high`() {
        show(newList("Milk"))
        entry("Milk").assertHeightIsAtLeast(64.dp)
    }

    @Test
    fun `large view keeps both buttons reachable with a long text`() {
        val id = newList("line\n".repeat(30) + "end")
        show(id, viewSize = 24)
        hold("line\n".repeat(30) + "end")

        button(R.string.item_save).assertIsDisplayed()
        button(R.string.item_delete).assertIsDisplayed()
    }

    @Test
    fun `delete waits in the undo bar`() {
        val id = newList("Milk", "Bread")
        show(id)
        hold("Milk")

        button(R.string.item_delete).performClick()
        rule.waitForIdle()

        sheetTitle().assertDoesNotExist()
        entry("Milk").assertDoesNotExist()
        rule.onNodeWithText(string(R.string.undo_text, 1)).assertExists()
        assertEquals(listOf("Milk", "Bread"), texts(id))

        button(R.string.undo_button).performClick()
        entry("Milk").assertExists()

        hold("Milk")
        button(R.string.item_delete).performClick()
        rule.waitForIdle()
        pass(6_000)
        harness.await { texts(id) == listOf("Bread") }
    }

    @Test
    fun `a remote edit does not replace what is being typed`() {
        val id = newList("Milk")
        show(id)
        hold("Milk")
        sheetField().performTextReplacement("Oat milk")

        runBlocking { tomu.editItem(id, itemId(id, "Milk"), "Soy milk") }
        rule.waitForIdle()

        assertEquals("Oat milk", typed())
    }

    @Test
    fun `the typed text survives the screen being recreated`() {
        val id = newList("Milk")
        harness.ui.nav.open(Screen.ListDetail(id))
        val tester = StateRestorationTester(rule)
        tester.setContent { Shell(harness.ui) }
        hold("Milk")
        sheetField().performTextReplacement("Oat milk")

        tester.emulateSavedInstanceStateRestore()

        assertEquals("Oat milk", typed())
    }

    @Test
    fun `a remote delete closes the sheet`() {
        val id = newList("Milk", "Bread")
        show(id)
        hold("Milk")
        sheetField().performTextReplacement("Oat milk")

        remove(id, "Milk")
        rule.waitForIdle()

        sheetTitle().assertDoesNotExist()
        rule.onNodeWithText(string(R.string.save_failed)).assertDoesNotExist()
        assertEquals(listOf("Bread"), texts(id))
    }

    @Test
    fun `move down via accessibility action swaps the entries`() {
        val id = newList("Milk", "Bread", "Eggs")
        show(id)
        assertEquals(
            listOf(string(R.string.item_edit), string(R.string.move_down)),
            labels("Milk"),
        )

        act("Milk", R.string.move_down)
        harness.await { texts(id) == listOf("Bread", "Milk", "Eggs") }
        rule.waitForIdle()

        assertTrue(top("Bread") < top("Milk"))
        act("Milk", R.string.move_up)
        harness.await { texts(id) == listOf("Milk", "Bread", "Eggs") }
    }

    @Test
    fun `the edit action opens the sheet`() {
        val id = newList("Milk")
        show(id)

        act("Milk", R.string.item_edit)

        sheetTitle().assertIsDisplayed()
    }

    @Test
    fun `move actions stay inside open or ticked`() {
        val id = newList("Milk", "Bread", "Eggs", "Salt")
        tick(id, "Eggs")
        tick(id, "Salt")
        show(id)
        val edit = string(R.string.item_edit)
        val up = string(R.string.move_up)
        val down = string(R.string.move_down)

        assertEquals(listOf(edit, down), labels("Milk"))
        assertEquals(listOf(edit, up), labels("Bread"))
        assertEquals(listOf(edit, down), labels("Eggs"))
        assertEquals(listOf(edit, up), labels("Salt"))

        act("Salt", R.string.move_up)
        harness.await { texts(id).indexOf("Salt") < texts(id).indexOf("Eggs") }
        assertEquals(listOf("Milk", "Bread"), items(id).filter { !it.checked }.map { it.text })
    }

    @Test
    fun `dragging the grip moves the entry`() {
        val id = newList("Milk", "Bread", "Eggs")
        show(id)

        dragBy("Milk", 2f)
        // The held order shows while the entry is held; nothing is saved yet.
        assertTrue(top("Bread") < top("Eggs"))
        assertTrue(top("Eggs") < top("Milk"))
        assertEquals(listOf("Milk", "Bread", "Eggs"), texts(id))
        release("Milk")
        harness.await { texts(id) == listOf("Bread", "Eggs", "Milk") }
        rule.waitForIdle()

        assertTrue(top("Eggs") < top("Milk"))
    }

    @Test
    fun `a drag does not cross the tear line`() {
        val id = newList("Milk", "Bread", "Eggs")
        tick(id, "Eggs")
        show(id)

        val start = top("Milk")
        val row = entry("Milk").fetchSemanticsNode().size.height
        dragBy("Milk", 4f)
        // Still under the finger, over the ticked entries: they do not take part.
        assertTrue(top("Milk") - start > 3 * row)
        release("Milk")
        harness.await { texts(id).indexOf("Bread") < texts(id).indexOf("Milk") }
        rule.waitForIdle()

        assertEquals(listOf("Bread", "Milk"), items(id).filter { !it.checked }.map { it.text })
        assertEquals(listOf("Eggs"), items(id).filter { it.checked }.map { it.text })
    }

    @Test
    fun `dropping after the neighbour was deleted remotely shows no error`() {
        val id = newList("Milk", "Bread", "Eggs", "Salt")
        show(id)
        dragBy("Milk", 2f)

        // The entry it is now right behind.
        remove(id, "Eggs")
        rule.waitForIdle()
        entry("Eggs").assertDoesNotExist()
        release("Milk")
        harness.await { texts(id) == listOf("Bread", "Milk", "Salt") }
        settle()

        rule.onNodeWithText(string(R.string.save_failed)).assertDoesNotExist()
    }

    @Test
    fun `an entry deleted remotely while held goes without an error`() {
        val id = newList("Milk", "Bread", "Eggs")
        show(id)
        dragBy("Milk", 1f)

        remove(id, "Milk")
        rule.waitForIdle()
        settle()

        entry("Milk").assertDoesNotExist()
        rule.onNodeWithText(string(R.string.save_failed)).assertDoesNotExist()
        assertEquals(listOf("Bread", "Eggs"), texts(id))
        // The grip is gone, the finger of the test is still down.
        rule.onRoot().performTouchInput { up() }
        rule.waitForIdle()
        // Nothing is left held: the next drag works.
        dragBy("Bread", 1f)
        release("Bread")
        harness.await { texts(id) == listOf("Eggs", "Bread") }
    }

    @Test
    fun `a list deleted remotely while an entry is held shows no error`() {
        val id = newList("Milk", "Bread")
        show(id)
        dragBy("Milk", 1f)

        runBlocking { tomu.deleteList(id) }
        rule.waitForIdle()
        settle()

        rule.onNodeWithText(string(R.string.list_gone)).assertExists()
        rule.onNodeWithText(string(R.string.save_failed)).assertDoesNotExist()
        assertNull(harness.ui.pending.waiting.value)
    }

    @Test
    fun `hint shows once`() {
        val first = newList("Milk")
        val second = newList("Bread")
        show(first)
        val hint = string(R.string.hint_hold)
        rule.onNodeWithText(hint).assertIsDisplayed()

        // Still the same list: a change does not end it.
        runBlocking { tomu.addItem(first, "Eggs") }
        rule.onNodeWithText(hint).assertExists()

        rule.runOnUiThread { harness.ui.nav.back() }
        rule.waitForIdle()
        rule.runOnUiThread { harness.ui.nav.open(Screen.ListDetail(second)) }
        rule.waitForIdle()

        entry("Bread").assertExists()
        rule.onNodeWithText(hint).assertDoesNotExist()
    }

    @Test
    fun `opening a sheet ends the hint`() {
        val id = newList("Milk")
        show(id)
        rule.onNodeWithText(string(R.string.hint_hold)).assertExists()

        hold("Milk")

        rule.onNodeWithText(string(R.string.hint_hold)).assertDoesNotExist()
    }

    @Test
    fun `a list without entries does not use up the hint`() {
        val empty = newList()
        val full = newList("Milk")
        show(empty)
        rule.onNodeWithText(string(R.string.hint_hold)).assertDoesNotExist()

        rule.runOnUiThread { harness.ui.nav.back() }
        rule.waitForIdle()
        rule.runOnUiThread { harness.ui.nav.open(Screen.ListDetail(full)) }
        rule.waitForIdle()

        rule.onNodeWithText(string(R.string.hint_hold)).assertExists()
    }

    @Test
    fun `the hint stays when the screen is recreated`() {
        val id = newList("Milk")
        harness.ui.nav.open(Screen.ListDetail(id))
        val tester = StateRestorationTester(rule)
        tester.setContent { Shell(harness.ui) }

        tester.emulateSavedInstanceStateRestore()

        rule.onNodeWithText(string(R.string.hint_hold)).assertExists()
    }
}
