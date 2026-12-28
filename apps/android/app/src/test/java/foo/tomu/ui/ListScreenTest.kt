package foo.tomu.ui

import android.content.Context
import android.os.Looper
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import foo.tomu.R
import foo.tomu.core.MemoryStore
import foo.tomu.core.protocol.buildLink
import foo.tomu.core.protocol.newDocId
import foo.tomu.core.protocol.newDocKey
import foo.tomu.core.store.Change
import foo.tomu.core.store.TombstoneKind
import java.time.Duration
import kotlin.math.abs
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock

// A small phone, with real text measurement: what fits depends on it.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h640dp")
class ListScreenTest {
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

    private fun tick(id: String, text: String) = runBlocking {
        tomu.setChecked(id, items(id).single { it.text == text }.id, true)
    }

    private fun entry(text: String) = rule.onNode(hasText(text) and isToggleable())

    private fun field() = rule.onNode(hasSetTextAction())

    private fun addButton() = rule.onNodeWithContentDescription(string(R.string.add_button))

    private fun tearButton() = rule.onNode(hasText(string(R.string.tear_off)) and hasClickAction())

    private fun top(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    private fun typed(): String =
        field().fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    /** The undo window runs on the main looper, not on the clock of the screen. */
    private fun pass(millis: Long) = rule.runOnUiThread {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
    }

    @Test
    fun `tap ticks and the entry moves below the tear line`() {
        val id = newList("Milk", "Bread")
        show(id)
        rule.onNodeWithText(string(R.string.done_count, 1)).assertDoesNotExist()

        entry("Milk").performClick()
        harness.await { items(id).any { it.checked } }

        entry("Milk").assertIsOn()
        entry("Bread").assertIsOff()
        val line = top(string(R.string.done_count, 1))
        assertTrue(top("Bread") < line)
        assertTrue(top("Milk") > line)
        rule.onNode(hasText("1") and hasText(string(R.string.open_label))).assertExists()
    }

    @Test
    fun `ticking the first entry does not take the list along`() {
        val id = newList(*Array(30) { "Entry $it" })
        show(id)
        val list = rule.onNode(hasScrollToNodeAction())
        list.performScrollToNode(hasText("Entry 10"))
        rule.waitForIdle()
        // The first row that shows completely or partly, at the top of the list.
        val listTop = list.fetchSemanticsNode().boundsInRoot.top
        val first = (0 until 30).map { "Entry $it" }.first { text ->
            val nodes = rule.onAllNodes(hasText(text) and isToggleable()).fetchSemanticsNodes()
            nodes.isNotEmpty() && nodes.single().boundsInRoot.bottom > listTop + 1
        }
        val second = "Entry ${first.substringAfter(' ').toInt() + 1}"
        fun rowTop(text: String) = entry(text).fetchSemanticsNode().positionInRoot.y
        val firstTop = rowTop(first)

        entry(first).performClick()
        harness.await { items(id).any { it.checked } }
        rule.waitForIdle()

        // The next entry moved up into its place; the list did not follow the ticked one.
        assertEquals(firstTop, rowTop(second), 1f)
    }

    @Test
    fun `add keeps the field focused and empties it`() {
        val id = newList()
        show(id)

        field().performClick()
        field().performTextInput("Milk")
        addButton().performClick()
        harness.await { items(id).size == 1 }

        assertEquals("", typed())
        field().assertIsFocused()
        entry("Milk").assertExists()
        rule.onNodeWithText(string(R.string.fresh_mark), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `an added entry below the fold is scrolled into view`() {
        val id = newList(*Array(30) { "Entry $it" })
        show(id)

        field().performTextInput("Oat milk")
        addButton().performClick()
        harness.await { items(id).size == 31 }

        entry("Oat milk").assertIsDisplayed()
    }

    @Test
    fun `an added entry that shows anyway does not move the list`() {
        val id = newList("Milk", *Array(30) { "Entry $it" })
        repeat(30) { tick(id, "Entry $it") }
        show(id)
        val milkTop = top("Milk")

        field().performTextInput("Oat milk")
        addButton().performClick()
        harness.await { items(id).size == 32 }

        entry("Oat milk").assertIsDisplayed()
        assertEquals(milkTop, top("Milk"), 1f)
    }

    @Test
    fun `a touch ends the scroll to an added entry for good`() {
        val id = newList(*Array(30) { "Entry $it" })
        show(id)
        field().performTextInput("Oat milk")
        rule.mainClock.autoAdvance = false
        addButton().performClick()
        harness.await { items(id).size == 31 }
        // Frame by frame until the list is on its way.
        var frames = 0
        while (rule.onAllNodes(hasText("Entry 3") and isToggleable()).fetchSemanticsNodes().isNotEmpty()) {
            rule.mainClock.advanceTimeByFrame()
            assertTrue(++frames < 100)
        }

        rule.onNode(hasScrollToNodeAction()).performTouchInput {
            down(center)
            up()
        }
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        // Stopped on the way there, and the touch ticked nothing.
        entry("Oat milk").assertDoesNotExist()
        entry("Entry 0").assertDoesNotExist()
        assertTrue(items(id).none { it.checked })
        // The lowest row: nodes of rows that were just scrolled past can linger above.
        val seen = (1 until 30).map { "Entry $it" }.last { text ->
            rule.onAllNodes(hasText(text) and isToggleable()).fetchSemanticsNodes().isNotEmpty()
        }
        val place = top(seen)

        // Something above the added entry changes.
        runBlocking { tomu.deleteItem(id, items(id).first().id) }
        rule.waitForIdle()

        entry("Oat milk").assertDoesNotExist()
        assertEquals(place, top(seen), 1f)
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `the keyboard starts sentences with a capital and keeps its enter key`() {
        val id = newList()
        harness.ui.nav.open(Screen.ListDetail(id))
        var asked: EditorInfo? = null
        rule.setContent {
            InterceptPlatformTextInput({ request, _ ->
                asked = EditorInfo().also { request.createInputConnection(it) }
                awaitCancellation()
            }) { Shell(harness.ui) }
        }

        field().performClick()
        rule.waitForIdle()

        val info = checkNotNull(asked)
        assertTrue(info.inputType and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES != 0)
        assertTrue(info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0)
        assertEquals(EditorInfo.IME_ACTION_UNSPECIFIED, info.imeOptions and EditorInfo.IME_MASK_ACTION)
    }

    @Test
    fun `back from sharing keeps the draft and the place in the list`() {
        val id = newList(*Array(30) { "Entry $it" })
        show(id)
        field().performTextInput("Half typed")
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Entry 20"))
        rule.waitForIdle()
        val place = top("Entry 20")

        rule.onNodeWithContentDescription(string(R.string.menu_share)).performClick()
        field().assertDoesNotExist()
        rule.runOnUiThread { harness.ui.nav.back() }

        assertEquals("Half typed", typed())
        assertEquals(place, top("Entry 20"), 1f)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun `enter is a line break`() {
        val id = newList()
        show(id)

        field().performClick()
        field().performTextInput("Eggs")
        field().performKeyInput { pressKey(Key.Enter) }
        field().performTextInput("ten")

        // No action on the soft keyboard either, so its enter key breaks the line.
        assertEquals(
            ImeAction.Default,
            field().fetchSemanticsNode().config.getOrNull(SemanticsProperties.ImeAction),
        )
        assertTrue(items(id).isEmpty())
        addButton().performClick()
        harness.await { items(id).isNotEmpty() }
        assertEquals("Eggs\nten", items(id).single().text)
    }

    @Test
    fun `over 900 units shows item_too_long and adds nothing`() {
        val id = newList()
        show(id)

        field().performTextInput("a".repeat(901))
        rule.onNodeWithText(string(R.string.item_too_long)).assertExists()
        addButton().performClick()
        // Changes run in the order they were asked for: once this one is done, an entry would be there too.
        runBlocking { tomu.createFolder("done") }

        assertTrue(items(id).isEmpty())
        assertEquals(901, typed().length)
    }

    @Test
    fun `the limit counts the cleaned text`() {
        val id = newList()
        show(id)

        field().performTextInput("  " + "a".repeat(900) + "  \n\n")
        rule.onNodeWithText(string(R.string.item_too_long)).assertDoesNotExist()
        addButton().performClick()
        harness.await { items(id).isNotEmpty() }

        assertEquals("a".repeat(900), items(id).single().text)
    }

    @Test
    fun `the draft survives the screen being recreated`() {
        val id = newList()
        harness.ui.nav.open(Screen.ListDetail(id))
        val tester = StateRestorationTester(rule)
        tester.setContent { Shell(harness.ui) }
        field().performTextInput("Milk")

        tester.emulateSavedInstanceStateRestore()

        assertEquals("Milk", typed())
    }

    @Test
    fun `an entry from elsewhere is marked new for ten seconds`() {
        val id = newList("Milk")
        show(id)
        val mark = string(R.string.fresh_mark)
        rule.onNodeWithText(mark, useUnmergedTree = true).assertDoesNotExist()

        rule.mainClock.autoAdvance = false
        runBlocking { tomu.addItem(id, "Bread") }
        rule.mainClock.advanceTimeBy(500)
        entry("Bread").assert(hasText(mark))

        ShadowSystemClock.advanceBy(Duration.ofMillis(9_000))
        rule.mainClock.advanceTimeBy(9_000)
        entry("Bread").assert(hasText(mark))

        ShadowSystemClock.advanceBy(Duration.ofMillis(1_100))
        rule.mainClock.advanceTimeBy(1_100)
        rule.onNodeWithText(mark, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `tear off hides ticked entries and undo brings them back`() {
        val id = newList("Milk", "Bread")
        tick(id, "Milk")
        show(id)

        tearButton().performClick()

        rule.onNodeWithText("Milk").assertDoesNotExist()
        rule.onNodeWithText(string(R.string.done_count, 1)).assertDoesNotExist()
        tearButton().assertDoesNotExist()
        entry("Bread").assertExists()
        rule.onNodeWithText(string(R.string.undo_text, 1)).assertExists()

        rule.onNodeWithText(string(R.string.undo_button)).performClick()

        entry("Milk").assertIsOn()
        tearButton().assertExists()
        assertEquals(2, items(id).size)
    }

    @Test
    fun `the torn entries leave within 450 ms`() {
        val id = newList("Milk")
        tick(id, "Milk")
        show(id)

        rule.mainClock.autoAdvance = false
        tearButton().performClick()
        rule.mainClock.advanceTimeBy(200)
        rule.onNodeWithText("Milk").assertExists()
        rule.onNodeWithText(string(R.string.undo_text, 1)).assertExists()

        rule.mainClock.advanceTimeBy(350)
        rule.onNodeWithText("Milk").assertDoesNotExist()
    }

    @Test
    fun `undo while the entries are still leaving keeps them`() {
        val id = newList("Milk")
        tick(id, "Milk")
        show(id)

        rule.mainClock.autoAdvance = false
        tearButton().performClick()
        rule.mainClock.advanceTimeBy(100)
        rule.onNodeWithText(string(R.string.undo_button)).performClick()
        rule.mainClock.advanceTimeBy(1_000)

        entry("Milk").assertIsDisplayed()
        tearButton().assertExists()
    }

    @Test
    fun `entry unticked during the window stays`() {
        val id = newList("Milk", "Bread")
        tick(id, "Milk")
        tick(id, "Bread")
        show(id)
        tearButton().performClick()

        // As another device would: the entry is not on screen here.
        runBlocking { tomu.setChecked(id, items(id).single { it.text == "Bread" }.id, false) }
        pass(6_000)
        harness.await { items(id).size == 1 && harness.ui.pending.hidden.value.isEmpty() }

        assertEquals("Bread", items(id).single().text)
        entry("Bread").assertIsOff()
    }

    @Test
    fun `tear off commits after six seconds`() {
        val id = newList("Milk", "Bread")
        tick(id, "Milk")
        show(id)
        tearButton().performClick()
        // The window goes on when the screen is left.
        rule.runOnUiThread { harness.ui.nav.back() }
        rule.waitForIdle()

        pass(5_000)
        assertEquals(2, items(id).size)

        pass(1_000)
        harness.await { items(id).size == 1 }
        assertEquals("Bread", items(id).single().text)
    }

    @Test
    fun `gone list shows list_gone and a way back`() {
        val id = newList("Milk")
        tick(id, "Milk")
        show(id)
        tearButton().performClick()

        runBlocking { tomu.deleteList(id) }

        rule.onNodeWithText(string(R.string.list_gone)).assertExists()
        rule.onNodeWithContentDescription(string(R.string.menu_open)).assertDoesNotExist()
        field().assertDoesNotExist()
        // The waiting delete went with the list.
        rule.onNodeWithText(string(R.string.undo_text, 1)).assertDoesNotExist()
        assertNull(harness.ui.pending.waiting.value)

        rule.onNode(hasText(string(R.string.back_to_lists)) and hasClickAction()).performClick()
        assertEquals(Screen.Overview, harness.ui.nav.current)
    }

    @Test
    fun `a list removed from this device says so`() {
        val id = newDocId()
        val store = MemoryStore()
        runBlocking { store.commit(Change(addTombstones = mapOf(id to TombstoneKind.FORGOTTEN))) }
        val other = UiHarness(rule, store)

        other.show(Screen.ListDetail(id))

        rule.onNodeWithText(string(R.string.list_removed)).assertExists()
        other.close()
    }

    @Test
    fun `loading list offline says it waits`() {
        val id = newDocId()
        runBlocking { tomu.openLink(buildLink(id, newDocKey())) }
        rule.mainClock.autoAdvance = false
        show(id)

        rule.onNodeWithText(string(R.string.list_loading)).assertExists()

        rule.mainClock.advanceTimeBy(2_100)
        rule.onNodeWithText(string(R.string.list_waiting_offline)).assertExists()
    }

    @Test
    fun `binned list is read only and can be restored`() {
        val id = newList("Milk", "Bread")
        tick(id, "Milk")
        runBlocking {
            tomu.setBinDays(7)
            tomu.binList(id)
        }
        show(id)

        rule.onNodeWithText(string(R.string.list_binned)).assertExists()
        entry("Bread").assertIsNotEnabled()
        entry("Milk").assertIsNotEnabled()
        field().assertDoesNotExist()
        tearButton().assertDoesNotExist()
        rule.onNodeWithContentDescription(string(R.string.menu_share)).assertDoesNotExist()
        rule.onNodeWithContentDescription(string(R.string.menu_open)).assertDoesNotExist()

        rule.onNodeWithText(string(R.string.bin_restore)).performClick()
        harness.await { tomu.state.value.bin.isEmpty() }

        rule.onNodeWithText(string(R.string.list_binned)).assertDoesNotExist()
        field().assertExists()
        tearButton().assertExists()
    }

    @Test
    fun `the share button opens sharing`() {
        val id = newList()
        show(id)

        rule.onNodeWithContentDescription(string(R.string.menu_share)).performClick()

        assertEquals(Screen.ListShare(id), harness.ui.nav.current)
    }

    @Test
    fun `the count moves above the title where it would squeeze it`() {
        val id = newList("Milk")
        show(id)
        val title = { rule.onNodeWithText("Shopping").fetchSemanticsNode().boundsInRoot }
        val count = { open: Int ->
            rule.onNode(hasText("$open") and hasText(string(R.string.open_label))).fetchSemanticsNode().boundsInRoot
        }
        assertTrue(count(1).left >= title().right)

        runBlocking { repeat(99) { tomu.addItem(id, "Entry $it") } }

        assertTrue(count(100).bottom <= title().top)
    }

    @Test
    fun `the header stays put while the entries scroll`() {
        val id = newList(*Array(30) { "Entry $it" })
        show(id)

        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Entry 29"))

        rule.onNodeWithText("Shopping").assertIsDisplayed()
    }

    @Test
    fun `the entries stay where they are while the keyboard opens and closes`() = staysPut()

    @Test
    fun `scrolled entries stay where they are while the keyboard opens and closes`() =
        staysPut(scrollTo = "Entry 20")

    /** The first entry that shows completely: there is still room for it in a shorter window. */
    private fun firstShown(): String {
        val listTop = rule.onNode(hasScrollToNodeAction()).fetchSemanticsNode().positionInRoot.y
        return (0 until 30).map { "Entry $it" }.first {
            val nodes = rule.onAllNodes(hasText(it) and isToggleable()).fetchSemanticsNodes()
            nodes.isNotEmpty() && nodes.single().positionInRoot.y >= listTop
        }
    }

    private fun staysPut(scrollTo: String? = null) {
        val id = newList(*Array(30) { "Entry $it" })
        var height by mutableStateOf(640.dp)
        harness.ui.nav.open(Screen.ListDetail(id))
        rule.setContent { Box(Modifier.requiredHeight(height)) { Shell(harness.ui) } }
        val list = rule.onNode(hasScrollToNodeAction())
        if (scrollTo != null) list.performScrollToNode(hasText(scrollTo))
        val text = firstShown()
        // Unlike the bounds, not clipped by the list.
        fun rowTop() = entry(text).fetchSemanticsNode().positionInRoot.y
        val before = rowTop()

        rule.mainClock.autoAdvance = false
        val seen = mutableListOf<Float>()
        // Down to where the header no longer fits above the entries, and back.
        for (step in (640 downTo 300 step 20) + (300..640 step 20)) {
            rule.runOnUiThread { height = step.dp }
            repeat(3) {
                rule.mainClock.advanceTimeByFrame()
                seen += rowTop()
            }
        }

        assertTrue("$before became $seen", seen.all { abs(it - before) <= 1f })
    }

    @Test
    fun `the list stays at its entry when a rotation leaves less room`() = staysAtEntry(640.dp, 300.dp)

    @Test
    fun `the list stays at its entry when a rotation leaves more room`() = staysAtEntry(300.dp, 640.dp)

    private fun staysAtEntry(from: Dp, to: Dp) {
        val id = newList(*Array(30) { "Entry $it" })
        // No state: only the restored screen gets the new height.
        var height = from
        val tester = StateRestorationTester(rule)
        harness.ui.nav.open(Screen.ListDetail(id))
        tester.setContent { Box(Modifier.requiredHeight(height)) { Shell(harness.ui) } }
        val list = rule.onNode(hasScrollToNodeAction())
        list.performScrollToNode(hasText("Entry 20"))
        val text = firstShown()
        fun rowTop() = entry(text).fetchSemanticsNode().positionInRoot.y -
            rule.onNode(hasScrollToNodeAction()).fetchSemanticsNode().positionInRoot.y
        val before = rowTop()

        height = to
        tester.emulateSavedInstanceStateRestore()

        assertEquals(before, rowTop(), 1f)
    }

    @Test
    fun `the header scrolls away when the window is too short for it`() {
        RuntimeEnvironment.setFontScale(2f)
        val id = newList(*Array(30) { "Entry $it" })
        show(id, viewSize = 24)

        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Entry 29"))

        rule.onNodeWithText("Shopping").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w320dp-h470dp")
    fun `add button stays on screen with a 900 unit draft at font scale 2 and large view`() {
        RuntimeEnvironment.setFontScale(2f)
        val id = newList("Milk")
        show(id, viewSize = 24)

        field().performTextInput("word ".repeat(180))

        addButton().assertIsDisplayed()
        val root = rule.onRoot().fetchSemanticsNode().boundsInRoot
        val button = addButton().fetchSemanticsNode()
        // Not clipped by the window: its bounds are as high as the button itself.
        assertEquals(button.size.height.toFloat(), button.boundsInRoot.height, 1f)
        assertTrue(button.size.height >= 48 * rule.density.density)
        assertTrue(button.boundsInRoot.bottom <= root.bottom)
        assertTrue(button.boundsInRoot.right <= root.right)
    }
}
