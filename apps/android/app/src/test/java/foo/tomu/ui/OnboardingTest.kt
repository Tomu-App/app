package foo.tomu.ui

import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import foo.tomu.LinkInbox
import foo.tomu.R
import foo.tomu.core.FakeTransport
import foo.tomu.core.MemoryStore
import foo.tomu.core.Tomu
import foo.tomu.core.protocol.buildLink
import foo.tomu.core.protocol.newDocId
import foo.tomu.core.protocol.newDocKey
import foo.tomu.model.BinUndo
import foo.tomu.model.PendingDeletes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The whole app, because onboarding is what it shows instead of its screens. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class OnboardingTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val tester = StateRestorationTester(rule)
    private val store = MemoryStore()
    private val scope = MainScope()
    private val links = LinkInbox()
    private val pickers = Pickers()
    private val backup = BackupFlow()
    private lateinit var tomu: Tomu

    @Before
    fun show() {
        tomu = runBlocking { Tomu.start(store, FakeTransport(), "https://api.test") }
        val client = CompletableDeferred<Tomu?>(tomu)
        val pending = PendingDeletes(scope)
        val binUndo = BinUndo(scope) { tomu.restoreList(it) }
        tester.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides pickers) {
                TomuApp(client, pending, binUndo, scope, links, backup) {}
            }
        }
        rule.waitForIdle()
    }

    @After
    fun close() {
        scope.cancel()
        runBlocking { tomu.stop() }
    }

    private fun string(id: Int, vararg args: Any) = rule.activity.getString(id, *args)

    private fun button(id: Int) = rule.onNode(hasText(string(id)) and hasClickAction())

    private fun tap(id: Int) {
        button(id).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun nameField() = rule.onNode(hasSetTextAction())

    private fun type(name: String) {
        nameField().performScrollTo().performTextReplacement(name)
        rule.waitForIdle()
    }

    /** Changes run on the main thread, which Robolectric only works off when told to. */
    private fun await(condition: () -> Boolean) = rule.waitUntil {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    private fun exists(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun onboarding() = rule.onAllNodes(hasTestTag("onboarding")).fetchSemanticsNodes().isNotEmpty()

    private fun assertStep(step: Int) {
        rule.onNodeWithText(string(R.string.onboarding_step, step, 4)).assertExists()
    }

    private fun awaitStep(step: Int) = await { exists(string(R.string.onboarding_step, step, 4)) }

    private fun toNameStep() {
        tap(R.string.onboarding_next)
        assertStep(2)
    }

    private fun toLastStep() {
        toNameStep()
        type("Sam")
        tap(R.string.onboarding_next)
        awaitStep(3)
        tap(R.string.onboarding_next)
        assertStep(4)
    }

    @Test
    fun `four steps language name large view delete buttons`() {
        rule.onNodeWithText(string(R.string.onboarding_welcome)).assertExists()
        rule.onNodeWithText(string(R.string.onboarding_later)).assertExists()
        assertStep(1)
        rule.onNodeWithText(string(R.string.settings_language_heading)).assertExists()
        button(R.string.onboarding_back).assertDoesNotExist()
        rule.onNode(hasText("English") and hasClickAction()).assertIsSelected()
        rule.onNode(hasText("Deutsch") and hasClickAction()).assertExists()

        toNameStep()
        rule.onNodeWithText(string(R.string.settings_name_heading)).assertExists()
        rule.onNodeWithText(string(R.string.settings_name_hint)).assertExists()
        type(" Sam ")
        tap(R.string.onboarding_next)

        awaitStep(3)
        assertEquals("Sam", tomu.state.value.displayName)
        rule.onNodeWithText(string(R.string.settings_size_heading)).assertExists()
        rule.onNodeWithContentDescription(string(R.string.settings_size_label))
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        await { tomu.state.value.viewSize == 14 }
        rule.waitForIdle()

        tap(R.string.onboarding_next)
        assertStep(4)
        rule.onNodeWithText(string(R.string.settings_delete_buttons_heading)).assertExists()
        rule.onNodeWithTag("deleteExamples").assertExists()
        // Icons unless asked otherwise, and the answer applies at once.
        rule.onNodeWithText(string(R.string.settings_delete_buttons_label)).assertExists()
        rule.onNode(isToggleable()).assertIsOff().performScrollTo().performClick()
        await { tomu.state.value.deleteText }
        rule.waitForIdle()
        rule.onNode(isToggleable()).assertIsOn()
        button(R.string.onboarding_next).assertDoesNotExist()

        // Back keeps what was saved.
        tap(R.string.onboarding_back)
        assertStep(3)
        tap(R.string.onboarding_back)
        assertStep(2)
        rule.onNode(hasSetTextAction() and hasText("Sam")).assertExists()
        tap(R.string.onboarding_back)
        assertStep(1)
    }

    @Test
    fun `an empty name stops at step two`() {
        toNameStep()
        type("  ")

        tap(R.string.onboarding_next)

        assertStep(2)
        rule.onNodeWithText(string(R.string.settings_name_empty)).assertExists()
        assertEquals("", tomu.state.value.displayName)
    }

    @Test
    fun `the step survives an activity recreation`() {
        toNameStep()
        type("Sa")

        tester.emulateSavedInstanceStateRestore()

        assertStep(2)
        rule.onNode(hasSetTextAction() and hasText("Sa")).assertExists()
    }

    @Test
    fun `done completes onboarding and shows the overview`() {
        toLastStep()

        tap(R.string.onboarding_done)

        await { tomu.state.value.onboarded }
        rule.waitForIdle()
        assertFalse(onboarding())
        rule.onNodeWithText(string(R.string.new_list)).assertExists()
    }

    @Test
    fun `a failed save keeps the step and says so`() {
        toNameStep()
        type("Sam")
        store.failNextCommit = true

        tap(R.string.onboarding_next)

        await { exists(string(R.string.save_failed)) }
        assertStep(2)

        // The next try works, and the note is gone.
        tap(R.string.onboarding_next)
        awaitStep(3)
        rule.onNodeWithText(string(R.string.save_failed)).assertDoesNotExist()

        tap(R.string.onboarding_next)
        store.failNextCommit = true
        tap(R.string.onboarding_done)
        await { exists(string(R.string.save_failed)) }
        assertStep(4)
        assertFalse(tomu.state.value.onboarded)

        // Another step starts without the note.
        tap(R.string.onboarding_back)
        rule.onNodeWithText(string(R.string.save_failed)).assertDoesNotExist()
    }

    @Test
    fun `a restore in the first step continues at the delete buttons`() {
        val docs = FakeDocs.create()
        val other = runBlocking { Tomu.start(MemoryStore(), FakeTransport(), "https://api.test") }
        runBlocking {
            other.setDisplayName("Kim")
            other.createList("Groceries")
            docs.file("in.tomu").writeBytes(other.exportBackup("correct horse"))
            other.stop()
        }
        tap(R.string.backup_restore)
        await { pickers.asked.isNotEmpty() }
        rule.runOnUiThread { pickers.answer(docs.uri("in.tomu")) }
        rule.waitForIdle()
        rule.onNode(hasSetTextAction()).performTextReplacement("correct horse")
        rule.onNode(hasText(string(R.string.backup_restore_button)) and hasClickAction() and hasAnyAncestor(isDialog()))
            .performClick()
        await { exists(string(R.string.backup_restored, 1)) }
        assertStep(1)

        tap(R.string.backup_close)

        awaitStep(4)
        assertFalse(tomu.state.value.onboarded)
        // The name from the file is what step two shows.
        tap(R.string.onboarding_back)
        tap(R.string.onboarding_back)
        rule.onNode(hasSetTextAction() and hasText("Kim")).assertExists()
    }

    @Test
    fun `the last step links to privacy`() {
        rule.onNodeWithText(string(R.string.onboarding_privacy)).assertDoesNotExist()
        toNameStep()
        button(R.string.settings_privacy).assertDoesNotExist()
        type("Sam")
        tap(R.string.onboarding_next)
        awaitStep(3)
        button(R.string.settings_privacy).assertDoesNotExist()
        tap(R.string.onboarding_next)
        assertStep(4)

        rule.onNodeWithText(string(R.string.onboarding_privacy)).assertExists()
        tap(R.string.settings_privacy)

        val intent = shadowOf(rule.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("https://tomu.foo/en/privacy", intent.dataString)
    }

    @Test
    fun `a share link never shows onboarding again, not even for a frame`() {
        rule.mainClock.autoAdvance = false

        rule.runOnUiThread { links.pending.value = buildLink(newDocId(), newDocKey()) }
        rule.mainClock.advanceTimeByFrame()

        assertFalse(onboarding())
    }
}
