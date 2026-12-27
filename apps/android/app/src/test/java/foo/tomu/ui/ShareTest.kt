package foo.tomu.ui

import android.content.ClipboardManager
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.content.IntentCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import foo.tomu.R
import foo.tomu.core.MemoryStore
import foo.tomu.core.id22
import foo.tomu.core.labelDoc
import foo.tomu.core.op
import foo.tomu.core.protocol.LINK_ORIGIN
import foo.tomu.core.protocol.newDocId
import foo.tomu.core.store.Change
import foo.tomu.core.sync.apply
import foo.tomu.core.sync.toStored
import foo.tomu.ui.share.qrModules
import kotlin.math.abs
import kotlin.math.max
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Links hold the key of a list, so no assertion here may print one: compare with `assertTrue`, never by value. */
@RunWith(RobolectricTestRunner::class)
class ShareTest {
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

    private fun button(id: Int) = rule.onNode(hasText(string(id)) and hasClickAction())

    private fun tap(id: Int) {
        button(id).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun shows(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().size == 1

    private fun qr() = rule.onNodeWithContentDescription(string(R.string.share_qr_alt))

    private fun awaitQr() {
        harness.await {
            rule.onAllNodes(hasContentDescription(string(R.string.share_qr_alt)))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun label(name: String) = tomu.state.value.labels.single { it.name == name }

    private fun newList(title: String = "Shopping") = runBlocking { tomu.createList(title) }

    private fun listLink(id: String) = runBlocking { tomu.shareList(id) }

    /** Changes run in the order they were asked for: once this one is done, what was asked before is too. */
    private fun settle() {
        runBlocking { tomu.createFolder("done") }
        rule.waitForIdle()
    }

    // 7 by 7: a dark ring, a light ring and a dark square of 3 by 3.
    private fun finderAt(modules: Array<BooleanArray>, left: Int, top: Int) = (0..6).all { y ->
        (0..6).all { x -> modules[top + y][left + x] == (max(abs(x - 3), abs(y - 3)) != 2) }
    }

    @Test
    fun `qr has finder patterns in three corners`() {
        val modules = qrModules("$LINK_ORIGIN/share/${"a".repeat(22)}#${"b".repeat(43)}")
        val size = modules.size

        assertTrue(modules.all { it.size == size })
        assertTrue("top left", finderAt(modules, 0, 0))
        assertTrue("top right", finderAt(modules, size - 7, 0))
        assertTrue("bottom left", finderAt(modules, 0, size - 7))
        assertTrue("no fourth one", !finderAt(modules, size - 7, size - 7))
    }

    // 100 bytes take version 6 at level M, version 5 at L and version 8 at Q.
    @Test
    fun `qr uses error correction level M`() {
        assertEquals(41, qrModules("a".repeat(100)).size)
    }

    // In the dark theme: the code keeps black on white there, with four light modules around it.
    @Test
    @Config(qualifiers = "night")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the qr code is drawn black on white with a quiet zone`() {
        val id = newList()
        harness.show(Screen.ListShare(id))
        awaitQr()
        val modules = qrModules(listLink(id))

        val image = qr().performScrollTo().captureToImage().toPixelMap()
        val cells = modules.size + 8
        val module = image.width / cells.toFloat()
        // The middle of every module, the quiet zone included; the corners of the image are rounded off.
        val wrong = (0 until cells).flatMap { y -> (0 until cells).map { x -> x to y } }.count { (x, y) ->
            val dark = modules.getOrNull(y - 4)?.getOrNull(x - 4) == true
            val corner = (x == 0 || x == cells - 1) && (y == 0 || y == cells - 1)
            val color = image[((x + 0.5f) * module).toInt(), ((y + 0.5f) * module).toInt()]
            !corner && color != if (dark) Color.Black else Color.White
        }

        assertEquals("modules drawn wrong", 0, wrong)
    }

    @Test
    fun `list share shows the link of the list`() {
        val id = newList()
        harness.show(Screen.ListShare(id))
        awaitQr()

        assertTrue("the link is shown", shows(listLink(id)))
        rule.onNodeWithText("Shopping").assertExists()
        rule.onNodeWithText(string(R.string.share_explain)).assertExists()
    }

    @Test
    fun `copy puts the link on the clipboard marked sensitive`() {
        val id = newList()
        harness.show(Screen.ListShare(id))
        awaitQr()
        rule.onNodeWithText(string(R.string.share_copied)).assertDoesNotExist()

        tap(R.string.share_copy)

        val clipboard = rule.activity.getSystemService(ClipboardManager::class.java)
        val clip = clipboard.primaryClip!!
        assertTrue("the link is copied", clip.getItemAt(0).text.toString() == listLink(id))
        assertTrue(clip.description.extras.getBoolean("android.content.extra.IS_SENSITIVE"))
        rule.onNodeWithText(string(R.string.share_copied)).assertExists()

        rule.mainClock.advanceTimeBy(3_100)
        rule.waitForIdle()
        rule.onNodeWithText(string(R.string.share_copied)).assertDoesNotExist()
    }

    @Test
    fun `share sends ACTION_SEND text`() {
        val id = newList()
        harness.show(Screen.ListShare(id))
        awaitQr()

        tap(R.string.share_native)

        val chooser = shadowOf(rule.activity).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        val send = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertTrue("the link is sent", send.getStringExtra(Intent.EXTRA_TEXT) == listLink(id))
    }

    @Test
    fun `a private label shares only on request`() {
        val id = runBlocking {
            tomu.setDisplayName("Sam")
            tomu.createLabel("Family")
        }
        harness.show(Screen.LabelShare(id))
        rule.waitForIdle()
        settle()

        assertTrue("still private", !label("Family").shared)
        qr().assertDoesNotExist()
        rule.onNodeWithText(string(R.string.share_explain_label)).assertExists()

        tap(R.string.share_label_create)
        awaitQr()

        assertTrue(label("Family").shared)
        assertTrue("the link is shown", shows(runBlocking { tomu.shareLabel(id) }))
        rule.onNodeWithText("Family").assertExists()
    }

    @Test
    fun `sharing without a name asks for it then continues`() {
        val id = runBlocking { tomu.createLabel("Family") }
        harness.show(Screen.LabelShare(id))

        tap(R.string.share_label_create)
        harness.await { shows(string(R.string.share_name_prompt)) }

        rule.onNodeWithText(string(R.string.share_label_title)).assertExists()
        rule.onNodeWithContentDescription(string(R.string.share_name_field)).assertExists()
        button(R.string.share_name_save).assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextReplacement("  ")
        button(R.string.share_name_save).assertIsNotEnabled()
        assertTrue("still private", !label("Family").shared)

        rule.onNode(hasSetTextAction()).performTextReplacement("Sam")
        tap(R.string.share_name_save)
        awaitQr()

        assertEquals("Sam", tomu.state.value.displayName)
        assertTrue(label("Family").shared)
        assertTrue("the link is shown", shows(runBlocking { tomu.shareLabel(id) }))
    }

    @Test
    fun `the name form stays through a rotation`() {
        val id = runBlocking { tomu.createLabel("Family") }
        harness.ui.nav.open(Screen.LabelShare(id))
        // Set from one place both times: what is retained is found again by where it sits.
        fun content() {
            rule.activityRule.scenario.onActivity { it.setContent { Shell(harness.ui) } }
            rule.waitForIdle()
        }
        content()
        tap(R.string.share_label_create)
        harness.await { shows(string(R.string.share_name_prompt)) }
        rule.onNode(hasSetTextAction()).performTextReplacement("Sam")

        rule.activityRule.scenario.recreate()
        content()

        rule.onNode(hasSetTextAction() and hasText("Sam")).assertExists()
    }

    // The window does not shrink for the keyboard: what scrolls has to end above it.
    @Test
    @Config(qualifiers = "w320dp-h480dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the name form ends above the keyboard`() {
        val id = runBlocking { tomu.createLabel("Family") }
        harness.show(Screen.LabelShare(id), largeView = true)
        tap(R.string.share_label_create)
        harness.await { shows(string(R.string.share_name_prompt)) }
        val window = rule.activity.window.decorView
        val keyboard = window.height / 2

        rule.runOnUiThread {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard))
                .build()
            ViewCompat.dispatchApplyWindowInsets(window, insets)
        }
        rule.waitForIdle()

        val above = window.height - keyboard
        val viewport = rule.onNode(hasScrollAction() and !hasSetTextAction()).fetchSemanticsNode().boundsInRoot
        assertTrue("what scrolls ends above the keyboard", viewport.bottom <= above)
        button(R.string.share_name_save).performScrollTo()
        val save = button(R.string.share_name_save).fetchSemanticsNode()
        assertTrue("Continue is whole above the keyboard", save.positionInRoot.y + save.size.height <= above)
    }

    @Test
    fun `a share that fails says so and can be tried again`() {
        val id = runBlocking {
            tomu.setDisplayName("Sam")
            tomu.createLabel("Family")
        }
        harness.show(Screen.LabelShare(id))
        store.failNextCommit = true

        tap(R.string.share_label_create)
        harness.await { shows(string(R.string.share_label_failed)) }
        assertTrue("still private", !label("Family").shared)

        tap(R.string.start_retry)
        awaitQr()
        assertTrue(label("Family").shared)
    }

    @Test
    fun `a shared label shows its link at once`() {
        val id = newDocId()
        val doc = labelDoc(id, emptyList()).apply {
            apply(id22("meta"), op("meta", "name" to "Family", "owner" to "Kim", ts = 5))
        }
        runBlocking { store.commit(Change(putDocs = listOf(doc.toStored()))) }

        harness.show(Screen.LabelShare(id))
        awaitQr()

        assertTrue("the link is shown", shows(runBlocking { tomu.shareLabel(id) }))
        // The web's title of this page is the name alone.
        rule.onNodeWithText("Family").assertExists()
    }

    @Test
    fun `no labels points to settings`() {
        harness.show(Screen.Labels)

        rule.onNodeWithText(string(R.string.labels_none)).assertExists()
        rule.onNodeWithText(string(R.string.labels_none_hint)).assertExists()
        rule.onNodeWithText(string(R.string.labels_share_explain)).assertDoesNotExist()
        tap(R.string.settings_button)

        assertEquals(Screen.Settings, harness.ui.nav.current)
    }

    @Test
    fun `the overview leads to the share screen of a label`() {
        val id = runBlocking { tomu.createLabel("Family") }
        harness.show(Screen.Overview)

        rule.onNodeWithContentDescription(string(R.string.labels_share_button)).performClick()
        rule.waitForIdle()
        rule.onNodeWithText(string(R.string.labels_share_explain)).assertExists()
        rule.onNodeWithContentDescription(string(R.string.settings_share_item, "Family")).performClick()
        rule.waitForIdle()

        assertEquals(Screen.LabelShare(id), harness.ui.nav.current)
        button(R.string.share_label_create).assertExists()
        rule.onNodeWithContentDescription(string(R.string.menu_back)).performClick()
        rule.waitForIdle()
        assertEquals(Screen.Labels, harness.ui.nav.current)
    }

    @Test
    fun `the list leads to its share screen`() {
        val id = newList()
        harness.show(Screen.ListDetail(id))

        rule.onNodeWithContentDescription(string(R.string.menu_share)).performClick()
        awaitQr()

        assertTrue("the link is shown", shows(listLink(id)))
        rule.onNodeWithContentDescription(string(R.string.menu_back)).performClick()
        rule.waitForIdle()
        assertEquals(Screen.ListDetail(id), harness.ui.nav.current)
    }

    @Test
    fun `a list deleted elsewhere leaves its share screen without a link`() {
        val id = newList()
        harness.show(Screen.ListShare(id))
        awaitQr()

        runBlocking { tomu.deleteList(id) }
        rule.waitForIdle()

        rule.onNodeWithText(string(R.string.list_gone)).assertExists()
        qr().assertDoesNotExist()
        button(R.string.share_copy).assertDoesNotExist()
    }

    @Test
    fun `a label deleted meanwhile leaves its share screen`() {
        val id = runBlocking { tomu.createLabel("Family") }
        harness.show(Screen.LabelShare(id))
        button(R.string.share_label_create).assertExists()

        runBlocking { tomu.deleteLabel(id) }
        rule.waitForIdle()

        rule.onNodeWithText(string(R.string.label_missing)).assertExists()
        button(R.string.share_label_create).assertDoesNotExist()
    }
}
