package foo.tomu.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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

    private fun shown(id: Int) =
        rule.onAllNodes(hasText(rule.activity.getString(id))).fetchSemanticsNodes().isNotEmpty()

    /** With the clock paused: what changed is composed, and the animation is under way. */
    private fun onTheWay() {
        rule.waitForIdle()
        rule.mainClock.advanceTimeByFrame()
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(50)
        rule.waitForIdle()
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
}
