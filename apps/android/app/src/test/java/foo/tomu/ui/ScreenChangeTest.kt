package foo.tomu.ui

import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import foo.tomu.R
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Two screens are composed while one slides out and the other in. */
@RunWith(RobolectricTestRunner::class)
class ScreenChangeTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val harness = UiHarness(rule)
    private val nav = harness.ui.nav

    @After
    fun close() = harness.close()

    /** Composed, whether or not screen readers get it. */
    private fun shown(id: Int) = rule.onAllNodes(hasText(rule.activity.getString(id)), useUnmergedTree = true)
        .fetchSemanticsNodes().isNotEmpty()

    /** With the clock paused: what changed is composed, and the animation is under way. */
    private fun onTheWay() {
        rule.waitForIdle()
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(50)
        rule.waitForIdle()
    }

    /** The middle of the only node with this text or description, to tap the same place again. */
    private fun at(matcher: SemanticsMatcher) = rule.onNode(matcher).fetchSemanticsNode().boundsInRoot.center

    private fun tap(position: Offset) = rule.onRoot().performTouchInput { click(position) }

    private fun backArrow(id: Int) = hasContentDescription(rule.activity.getString(id))

    @Test
    fun `a second tap on a row does not open its list twice`() {
        val id = runBlocking { harness.tomu.createList("Shopping") }
        harness.show(Screen.Overview)
        rule.waitForIdle()
        val row = at(hasText("Shopping") and hasClickAction())
        rule.mainClock.autoAdvance = false

        tap(row)
        onTheWay()
        tap(row)
        onTheWay()

        assertEquals(Screen.ListDetail(id), nav.current)
        assertEquals(Screen.Overview, nav.previous)
    }

    @Test
    fun `a second tap on a back arrow does not go back twice`() {
        nav.open(Screen.Settings)
        harness.show(Screen.Licences)
        rule.waitForIdle()
        val arrow = at(backArrow(R.string.menu_back))
        rule.mainClock.autoAdvance = false

        tap(arrow)
        onTheWay()
        tap(arrow)
        onTheWay()

        assertEquals(Screen.Settings, nav.current)
    }

    @Test
    fun `screen readers do not reach the screen that slides out`() {
        runBlocking { harness.tomu.createList("Shopping") }
        harness.show(Screen.Overview)
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false

        rule.onNode(hasText("Shopping") and hasClickAction()).performClick()
        onTheWay()

        assertTrue("the overview is still sliding out", shown(R.string.new_list))
        rule.onNode(hasText(rule.activity.getString(R.string.new_list))).assertDoesNotExist()
    }

    @Test
    fun `a link that is stored after going back opens nothing`() {
        val id = runBlocking { harness.tomu.createList("Shopping") }
        var opening by mutableStateOf(true)
        nav.open(Screen.Link(id))
        rule.setContent { Shell(harness.ui, opening) }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false

        rule.runOnUiThread { nav.back() }
        onTheWay()
        assertTrue("the link screen is still sliding out", shown(R.string.list_loading))
        rule.runOnUiThread { opening = false }
        onTheWay()
        rule.mainClock.advanceTimeBy(2_000)

        assertEquals(Screen.Overview, nav.current)
        assertFalse(nav.canGoBack)
    }

    private val dispatcher get() = rule.activity.onBackPressedDispatcher

    private fun swipe(progress: Float) = BackEventCompat(0f, 0f, progress, BackEventCompat.EDGE_LEFT)

    /** The licences, with a back gesture held halfway. */
    private fun holdBackGesture() {
        harness.show(Screen.Licences)
        rule.waitForIdle()
        assertFalse(shown(R.string.new_list))
        rule.runOnUiThread { dispatcher.dispatchOnBackStarted(swipe(0f)) }
        rule.waitForIdle()
        rule.runOnUiThread { dispatcher.dispatchOnBackProgressed(swipe(0.5f)) }
        rule.waitForIdle()
        assertTrue("the overview shows below", shown(R.string.new_list))
        assertTrue(shown(R.string.settings_licences))
        assertEquals(Screen.Licences, nav.current)
    }

    @Test
    fun `a completed back gesture goes back`() {
        holdBackGesture()

        rule.runOnUiThread { dispatcher.onBackPressed() }
        rule.waitForIdle()

        assertEquals(Screen.Overview, nav.current)
        assertTrue(shown(R.string.new_list))
        assertFalse(shown(R.string.settings_licences))
    }

    @Test
    fun `a cancelled back gesture stays on the screen`() {
        holdBackGesture()

        rule.runOnUiThread { dispatcher.dispatchOnBackCancelled() }
        rule.waitForIdle()

        assertEquals(Screen.Licences, nav.current)
        assertTrue(shown(R.string.settings_licences))
        assertFalse(shown(R.string.new_list))

        // And back still works afterwards.
        rule.runOnUiThread { dispatcher.onBackPressed() }
        rule.waitForIdle()
        assertEquals(Screen.Overview, nav.current)
        assertFalse(shown(R.string.settings_licences))
    }
}
