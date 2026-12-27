package foo.tomu.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import foo.tomu.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class UndoBarTest {
    @get:Rule val rule = createComposeRule()

    private val harness = UiHarness(rule)
    private val commits = mutableListOf<List<String>>()
    private val app get() = RuntimeEnvironment.getApplication()

    @After fun close() = harness.close()

    private fun delete(vararg ids: String) {
        rule.runOnIdle { harness.ui.pending.schedule("list", ids.toList()) { commits += it } }
        rule.waitForIdle()
    }

    private fun message(count: Int) = rule.onNodeWithText(app.getString(R.string.undo_text, count))

    private fun drag(gesture: TouchInjectionScope.() -> Unit) {
        rule.onNodeWithTag("undoBar").performTouchInput(gesture)
        rule.waitForIdle()
    }

    private fun open() {
        harness.show(Screen.Overview)
        delete("a")
    }

    private fun assertCommitted() {
        harness.await { commits.isNotEmpty() }
        assertEquals(listOf(listOf("a")), commits)
        message(1).assertDoesNotExist()
    }

    @Test fun draggedLeftItCommitsNow() {
        open()
        drag { swipeLeft() }
        assertCommitted()
    }

    @Test fun draggedRightItCommitsNow() {
        open()
        drag { swipeRight() }
        assertCommitted()
    }

    @Test fun draggedDownItCommitsNow() {
        open()
        drag { swipeDown(startY = top + 1, endY = bottom + height) }
        assertCommitted()
    }

    @Test fun aShortDragSnapsBack() {
        open()
        val before = message(1).fetchSemanticsNode().positionInRoot
        drag { swipe(center, center + Offset(width / 8f, 0f)) }
        assertEquals(before, message(1).fetchSemanticsNode().positionInRoot)
        assertEquals(emptyList<List<String>>(), commits)
    }

    @Test fun theNextMessageShowsInItsPlace() {
        open()
        val before = message(1).fetchSemanticsNode().positionInRoot
        drag { swipeLeft() }
        delete("b", "c")
        assertEquals(before.x, message(2).fetchSemanticsNode().positionInRoot.x)
    }

    @Test fun aBinnedListStaysBinned() {
        harness.show(Screen.Overview)
        rule.runOnIdle { harness.ui.binUndo.show("list") }
        drag { swipeRight() }
        assertNull(harness.ui.binUndo.current.value)
    }

    @Test fun theBinEntryBehindASwipedDeleteCanBeSwipedToo() {
        harness.show(Screen.Overview)
        rule.runOnIdle { harness.ui.binUndo.show("list") }
        delete("a")
        drag { swipeLeft() }
        assertCommitted()
        drag { swipeLeft() }
        assertNull(harness.ui.binUndo.current.value)
    }

    @Test fun aDeleteThatReplacesATouchedOneStillFollowsTheFinger() {
        open()
        drag { swipe(center, center + Offset(width / 8f, 0f)) }
        delete("b", "c")
        val before = message(2).fetchSemanticsNode().positionInRoot.x
        drag {
            down(center)
            moveBy(Offset(width / 2f, 0f))
        }
        assertTrue(message(2).fetchSemanticsNode().positionInRoot.x > before)
        drag { up() }
        harness.await { commits.size == 2 }
        assertEquals(listOf("b", "c"), commits.last())
    }

    @Test fun aDragBegunOnOneDeleteDoesNotRemoveTheNext() {
        open()
        drag {
            down(center)
            moveBy(Offset(width / 2f, 0f))
        }
        // Same list, same count: only the identity of the delete tells them apart.
        delete("b")
        drag { up() }
        harness.await { commits.isNotEmpty() }
        assertEquals(listOf(listOf("a")), commits)
        message(1).assertExists()
    }

    @Test fun aScreenReaderCanDismissIt() {
        open()
        message(1).performSemanticsAction(SemanticsActions.Dismiss)
        assertCommitted()
    }

    @Test fun undoStillWorks() {
        open()
        rule.onNodeWithText(app.getString(R.string.undo_button)).performClick()
        rule.waitForIdle()
        message(1).assertDoesNotExist()
        assertEquals(emptyList<List<String>>(), commits)
    }
}
