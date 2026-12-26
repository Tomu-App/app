package foo.tomu.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import foo.tomu.LinkInbox
import foo.tomu.R
import foo.tomu.core.Tomu
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class LoadingTest {
    @get:Rule val rule = createComposeRule()

    private val harness = UiHarness(rule)
    private val starting = CompletableDeferred<Tomu?>()

    @After fun close() = harness.close()

    private fun open() = rule.setContent {
        val ui = harness.ui
        TomuApp(starting, ui.pending, ui.binUndo, MainScope(), LinkInbox(), BackupFlow()) {}
    }

    private fun loading() = rule.onNodeWithTag("loading")

    @Test fun showsWhileTheClientStarts() {
        open()
        loading().assertExists()
    }

    @Test fun goesOnceTheClientHasStarted() {
        open()
        starting.complete(harness.tomu)
        harness.await { rule.onAllNodesWithTag("loading").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun isNotShownForARunningClient() {
        starting.complete(harness.tomu)
        // The very first frame already has the screens.
        rule.mainClock.autoAdvance = false
        open()
        loading().assertDoesNotExist()
    }

    @Test fun aFailedStartSaysSoWithoutTheAnimation() {
        open()
        starting.complete(null)
        val text = RuntimeEnvironment.getApplication().getString(R.string.start_failed)
        harness.await { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        loading().assertDoesNotExist()
    }
}
