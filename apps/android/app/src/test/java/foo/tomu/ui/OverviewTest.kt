package foo.tomu.ui

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import foo.tomu.R
import foo.tomu.ui.components.LabelPicker
import foo.tomu.ui.theme.TomuTheme
import foo.tomu.update.UpdateCheck
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class OverviewTest {
    @get:Rule
    val rule = createComposeRule()

    private val updates = UpdateCheck(
        ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("update-test", Context.MODE_PRIVATE),
        versionCode = 1,
        now = { 0L },
    ) { 10100 }
    private val harness = UiHarness(rule, updates = updates)
    private val tomu = harness.tomu

    @After
    fun close() = harness.close()

    private fun string(id: Int, vararg args: Any) =
        ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    private fun newListButton() = rule.onNode(hasText(string(R.string.new_list)) and hasClickAction())

    private fun top(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    // The answer arrives after the lists are on screen: a row added above the first one would stay out of view.
    @Test
    fun `a hint that arrives later is in view until Not now`() {
        runBlocking { tomu.createList("Shopping") }
        harness.show(Screen.Overview)
        rule.onNodeWithText(string(R.string.update_hint)).assertDoesNotExist()

        runBlocking { updates.check() }

        rule.onNodeWithText(string(R.string.update_hint)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.update_open)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.update_dismiss)).performClick()
        rule.onNodeWithText(string(R.string.update_hint)).assertDoesNotExist()
    }

    @Test
    fun `empty overview offers a new list`() {
        harness.show(Screen.Overview)

        rule.onNodeWithText(string(R.string.overview_empty)).assertExists()
        newListButton().assertExists()
    }

    @Test
    fun `lists without folder come first then folders by name`() {
        runBlocking {
            val work = tomu.createFolder("Work")
            val home = tomu.createFolder("Home")
            tomu.createList("Report", folderId = work)
            tomu.createList("Garden", folderId = home)
            tomu.createList("Shopping")
        }

        harness.show(Screen.Overview)

        val tops = listOf("Shopping", "Home", "Garden", "Work", "Report").map(::top)
        assertEquals(tops.sorted(), tops)
        assertEquals(tops.size, tops.toSet().size)
    }

    @Test
    fun `row shows the open count`() {
        runBlocking {
            val id = tomu.createList("Shopping")
            tomu.addItem(id, "Milk")
            tomu.addItem(id, "Bread")
            tomu.setChecked(id, tomu.addItem(id, "Butter")!!, true)
        }

        harness.show(Screen.Overview)

        rule.onNode(hasText("Shopping") and hasText(string(R.string.list_open_count, 2))).assertExists()
    }

    @Test
    fun `tapping a row opens the list and back returns`() {
        val id = runBlocking { tomu.createList("Shopping") }
        harness.show(Screen.Overview)

        rule.onNodeWithText("Shopping").performClick()
        rule.waitForIdle()

        assertEquals(Screen.ListDetail(id), harness.ui.nav.current)
        newListButton().assertDoesNotExist()
        rule.runOnUiThread { harness.ui.nav.back() }
        rule.onNodeWithText("Shopping").assertExists()
        newListButton().assertExists()
    }

    @Test
    fun `a new list opens`() {
        harness.show(Screen.Overview)
        newListButton().performClick()

        rule.onNodeWithText(string(R.string.new_list_save)).assertExists()
        rule.onNode(hasSetTextAction()).performTextInput("Barbecue")
        rule.onNodeWithText(string(R.string.new_list_save)).performClick()

        harness.await { harness.ui.nav.current is Screen.ListDetail }
        val list = tomu.state.value.lists.single()
        assertEquals("Barbecue", list.title)
        assertEquals(Screen.ListDetail(list.id), harness.ui.nav.current)
    }

    @Test
    fun `two saves before the dialog redraws make one list`() {
        harness.show(Screen.Overview)
        newListButton().performClick()
        rule.onNode(hasSetTextAction()).performTextInput("Barbecue")
        val button = rule.onNodeWithText(string(R.string.new_list_save)).fetchSemanticsNode()
        val save = button.config[SemanticsActions.OnClick].action!!

        rule.runOnUiThread {
            save()
            save()
        }
        harness.await { tomu.state.value.lists.isNotEmpty() }
        // Changes run in the order they were asked for: once this one is done, a second list would be there too.
        runBlocking { tomu.createFolder("done") }

        assertEquals(1, tomu.state.value.lists.size)
    }

    @Test
    fun `a pasted title over the limit is cut before an emoji, never through it`() {
        harness.show(Screen.Overview)
        newListButton().performClick()

        rule.onNode(hasSetTextAction()).performTextInput("a".repeat(199) + "\uD83D\uDE00")
        rule.onNodeWithText(string(R.string.new_list_save)).performClick()

        harness.await { tomu.state.value.lists.isNotEmpty() }
        assertEquals("a".repeat(199), tomu.state.value.lists.single().title)
    }

    @Test
    fun `a change that fails says so`() {
        harness.show(Screen.Overview)

        rule.runOnUiThread { harness.ui.run { renameList("unknown", "x") } }

        harness.await { harness.ui.failed.value }
        rule.onNodeWithText(string(R.string.save_failed)).assertExists()
    }

    @Test
    fun `a waiting delete shows the bar and undo keeps the entries`() {
        harness.show(Screen.Overview)
        var deleted = false

        rule.runOnUiThread { harness.ui.pending.schedule("list", listOf("a", "b")) { deleted = true } }

        rule.onNodeWithText(string(R.string.undo_text, 2)).assertExists()
        rule.onNodeWithText(string(R.string.undo_button)).performClick()
        rule.onNodeWithText(string(R.string.undo_text, 2)).assertDoesNotExist()
        assertTrue(harness.ui.pending.hidden.value.isEmpty())
        assertFalse(deleted)
    }

    @Test
    fun `the large view reaches into the dialog`() {
        harness.show(Screen.Overview, largeView = true)

        newListButton().performClick()

        // In pixels of the screen: 54 dp, a third larger.
        val close = rule.onNodeWithContentDescription(string(R.string.dialog_close)).fetchSemanticsNode()
        assertEquals(72f * rule.density.density, close.size.height.toFloat(), 1f)
    }

    @Test
    fun `adding a shared label to an existing list asks first`() {
        val label = runBlocking {
            tomu.setDisplayName("Sam")
            tomu.createLabel("Family").also { tomu.shareLabel(it) }
        }
        val changes = mutableListOf<List<String>>()
        val labels = tomu.state.value.labels
        rule.setContent {
            TomuTheme {
                LabelPicker(labels, emptyList(), existingList = true) { changes += it }
            }
        }

        rule.onNodeWithText("Family", substring = true).performClick()

        rule.onNodeWithText(string(R.string.label_share_warning)).assertExists()
        assertTrue(changes.isEmpty())
        rule.onNodeWithText(string(R.string.menu_share)).performClick()
        rule.onNodeWithText(string(R.string.label_share_warning)).assertDoesNotExist()
        assertEquals(listOf(listOf(label)), changes)
    }

    @Test
    fun `offline shows after two seconds with text and hollow dot`() {
        rule.mainClock.autoAdvance = false
        harness.show(Screen.Overview)
        val offline = hasText(string(R.string.status_offline), substring = true)

        rule.mainClock.advanceTimeBy(1_900)
        rule.onNode(offline).assertDoesNotExist()
        rule.onNodeWithTag("hollowDot", useUnmergedTree = true).assertDoesNotExist()

        rule.mainClock.advanceTimeBy(200)
        rule.onNode(offline).assertExists()
        rule.onNodeWithTag("hollowDot", useUnmergedTree = true).assertExists()
    }
}
