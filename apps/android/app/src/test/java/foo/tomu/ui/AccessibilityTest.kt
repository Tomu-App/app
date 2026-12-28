package foo.tomu.ui

import android.os.Looper
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.toSize
import foo.tomu.R
import foo.tomu.core.MemoryStore
import foo.tomu.core.RestoreResult
import foo.tomu.core.Unassigned
import foo.tomu.core.backup.BackupPayload
import foo.tomu.core.backup.BackupSettings
import foo.tomu.core.id22
import foo.tomu.core.labelDoc
import foo.tomu.core.op
import foo.tomu.core.protocol.newDocId
import foo.tomu.core.store.Change
import foo.tomu.core.sync.apply
import foo.tomu.core.sync.toStored
import foo.tomu.ui.theme.TomuTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every screen and dialog in the hardest case, in light and dark: a small phone, the system's largest font and the
 * large view. And what a screen reader needs beyond that.
 *
 * On Android 10: from 14 on, large text grows less than the factor says, so here it is largest.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "w360dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AccessibilityTest(private val dark: Boolean) {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "dark={0}")
        fun schemes() = listOf(arrayOf(false), arrayOf(true))
    }

    // Before the activity starts: it reads both once.
    @get:Rule(order = 0)
    val device = object : ExternalResource() {
        override fun before() {
            RuntimeEnvironment.setFontScale(2f)
            if (dark) RuntimeEnvironment.setQualifiers("+night")
        }
    }

    @get:Rule(order = 1)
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

    private fun show(screen: Screen) {
        harness.show(screen, viewSize = 24)
        rule.waitForIdle()
    }

    private fun button(id: Int) = rule.onNode(hasText(string(id)) and hasClickAction())

    private fun row(text: String) = rule.onNode(hasText(text) and hasClickAction())

    private fun icon(id: Int, vararg args: Any) = rule.onNode(hasContentDescription(string(id, *args)))

    private fun tap(id: Int) {
        button(id).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun tapIcon(id: Int) {
        icon(id).performClick()
        rule.waitForIdle()
    }

    private fun exists(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun nameOf(node: SemanticsNode): String = (
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        ).joinToString(" ")

    private fun withId(id: Int) = SemanticsMatcher("is node $id") { it.id == id }

    /** A node that is cut off, by the window or by what scrolls, shows less than its size. */
    private fun whole(node: SemanticsNode) = node.boundsInRoot.size.let { shown: Size ->
        shown.width >= node.size.toSize().width - 1 && shown.height >= node.size.toSize().height - 1
    }

    /** Brings the node into view where it sits in something that scrolls, and says whether all of it shows then. */
    private fun reachable(node: SemanticsNode): Boolean {
        val scrolls = generateSequence(node.parent) { it.parent }.any { SemanticsActions.ScrollBy in it.config }
        // A lazy list drops what has left its view; such a node is not judged.
        fun now() = rule.onAllNodes(withId(node.id)).fetchSemanticsNodes().singleOrNull()
        if (scrolls && now() != null) {
            rule.onNode(withId(node.id)).performScrollTo()
            rule.waitForIdle()
        }
        return now()?.let(::whole) ?: true
    }

    /** Every clickable node: large enough to hit, named, and in view once scrolled to. */
    private fun check() {
        rule.waitForIdle()
        val density = rule.activity.resources.displayMetrics.density
        val nodes = rule.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue("nothing to click", nodes.isNotEmpty())
        val problems = mutableListOf<String>()
        // All read first: scrolling a lazy list takes nodes away, and their text with them.
        val names = nodes.associateWith(::nameOf)
        for ((node, name) in names) {
            val width = node.size.width / density
            val height = node.size.height / density
            if (name.isBlank()) problems += "no name, $width x $height dp"
            if (width < 48 || height < 48) problems += "$name: $width x $height dp"
        }
        for ((node, name) in names) {
            if (!reachable(node)) problems += "$name: cut off"
        }
        assertTrue(problems.joinToString("\n", "\n"), problems.isEmpty())
    }

    /** For what is held, not clicked. */
    private fun assertGrip(label: String) {
        val density = rule.activity.resources.displayMetrics.density
        val node = rule.onNode(hasContentDescription(label)).fetchSemanticsNode()
        assertTrue("grip too small", node.size.width / density >= 48 && node.size.height / density >= 48)
        assertTrue("grip cut off", reachable(node))
    }

    /** The entries are lazy: what is out of view is not there to be found. */
    private fun scrollTo(matcher: SemanticsMatcher) {
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(matcher)
        rule.waitForIdle()
    }

    private fun entryGrip(entry: String): SemanticsNode {
        val grip = hasContentDescription(string(R.string.item_move, entry))
        scrollTo(grip)
        return rule.onNode(grip).fetchSemanticsNode()
    }

    /** A label of someone else's, or one that is shared already: it is in the store before the client starts. */
    private fun sharedLabel() {
        val doc = labelDoc(newDocId(), emptyList()).apply {
            apply(id22("meta"), op("meta", "name" to "Family", "owner" to "Kim", ts = 5))
        }
        runBlocking { store.commit(Change(putDocs = listOf(doc.toStored()))) }
    }

    private fun shoppingList(): String = runBlocking {
        // Off until chosen; with it on, a list goes there without a question.
        tomu.setBinDays(7)
        val label = tomu.createLabel("Home")
        val id = tomu.createList("Shopping", listOf(label), tomu.createFolder("Week"))
        tomu.addItem(id, "Milk")
        tomu.addItem(id, "Bread")
        tomu.setChecked(id, tomu.addItem(id, "Butter")!!, true)
        id
    }

    @Test
    fun `empty overview`() {
        show(Screen.Overview)

        check()
    }

    @Test
    fun `overview with lists, and while their order changes`() {
        shoppingList()
        runBlocking { tomu.createList("Garden") }
        show(Screen.Overview)
        check()

        row("Garden").performTouchInput { longClick() }
        rule.waitForIdle()
        tap(R.string.change_order)

        check()
        assertGrip(string(R.string.list_move, "Garden"))
    }

    @Test
    fun `new list dialog`() {
        shoppingList()
        show(Screen.Overview)

        button(R.string.new_list).performClick()

        check()
    }

    @Test
    fun `list menu and its pages`() {
        val id = shoppingList()
        show(Screen.ListDetail(id))
        tapIcon(R.string.menu_open)
        check()

        tap(R.string.menu_rename)
        check()
        tap(R.string.menu_back)

        tap(R.string.menu_labels)
        check()
        tap(R.string.menu_back)

        tap(R.string.menu_folder)
        check()
    }

    @Test
    fun `question before a list goes for good`() {
        val id = shoppingList()
        runBlocking { tomu.setBinDays(0) }
        show(Screen.ListDetail(id))
        tapIcon(R.string.menu_open)

        tap(R.string.menu_delete)

        rule.onNodeWithText(string(R.string.confirm_cancel)).assertExists()
        check()
    }

    @Test
    fun `question before a list is shared through a label`() {
        sharedLabel()
        val id = shoppingList()
        show(Screen.ListDetail(id))
        tapIcon(R.string.menu_open)
        tap(R.string.menu_labels)

        rule.onNode(hasText("Family", substring = true) and isToggleable()).performScrollTo().performClick()

        rule.onNodeWithText(string(R.string.label_share_confirm_title)).assertExists()
        check()
    }

    @Test
    fun `list with entries`() {
        val id = shoppingList()
        show(Screen.ListDetail(id))

        check()
        assertTrue("add button", reachable(icon(R.string.add_button).fetchSemanticsNode()))
        entryGrip("Milk")
        assertGrip(string(R.string.item_move, "Milk"))
        check()
        scrollTo(hasText(string(R.string.tear_off)))
        check()
    }

    @Test
    fun `binned list`() {
        val id = shoppingList()
        runBlocking { tomu.binList(id) }
        show(Screen.ListDetail(id))

        rule.onNodeWithText(string(R.string.list_binned)).assertExists()
        check()
    }

    @Test
    fun `entry sheet`() {
        val id = shoppingList()
        show(Screen.ListDetail(id))

        scrollTo(hasText("Milk"))
        row("Milk").performTouchInput { longClick() }

        rule.waitForIdle()
        rule.onNodeWithText(string(R.string.item_edit_title)).assertExists()
        check()
    }

    @Test
    fun `list share`() {
        val id = shoppingList()
        show(Screen.ListShare(id))
        harness.await { exists(string(R.string.share_copy)) }

        check()
    }

    @Test
    fun `labels without any and with some`() {
        show(Screen.Labels)
        check()

        runBlocking { tomu.createLabel("Family") }

        check()
    }

    @Test
    fun `label share from asking to the link`() {
        val id = runBlocking { tomu.createLabel("Family") }
        show(Screen.LabelShare(id))
        check()

        tap(R.string.share_label_create)
        harness.await { exists(string(R.string.share_name_prompt)) }
        check()

        rule.onNode(hasSetTextAction()).performTextReplacement("Sam")
        tap(R.string.share_name_save)
        harness.await { exists(string(R.string.share_copy)) }
        check()
    }

    @Test
    fun settings() {
        shoppingList()
        runBlocking { tomu.binList(tomu.createList("Old")) }
        show(Screen.Settings)

        check()
    }

    @Test
    fun `settings dialogs`() {
        runBlocking { tomu.createLabel("Family") }
        show(Screen.Settings)
        icon(R.string.settings_rename_item, "Family").performScrollTo().performClick()
        check()

        tap(R.string.confirm_cancel)
        icon(R.string.settings_delete_item, "Family").performScrollTo().performClick()
        check()
    }

    @Test
    fun `backup explanation`() {
        show(Screen.Settings)
        rule.onNodeWithText(string(R.string.backup_hint), substring = true).performScrollTo().performClick()
        rule.waitForIdle()
        check()
    }

    @Test
    fun `restore dialog and its result`() {
        val docs = FakeDocs.create()
        docs.file("in.tomu").writeText("{}")
        val flow = BackupFlow(
            open = { _, _ -> BackupPayload(
                emptyList(), emptyList(), emptyMap(), emptyList(), emptyList(), BackupSettings("", false, 0),
            ) },
            restoreInto = { RestoreResult(1, listOf(Unassigned("Weekend plans", "Family"))) },
        )
        started = UiHarness(rule, store, flow)
        show(Screen.Settings)
        rule.runOnUiThread { flow.opened(docs.uri("in.tomu"), rule.activity.contentResolver) }
        rule.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            flow.file != null
        }
        check()

        rule.runOnUiThread { flow.restore(tomu, "password") }
        rule.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            flow.result != null
        }
        check()
    }

    @Test
    fun `wastebin and its question`() {
        runBlocking {
            tomu.setBinDays(7)
            tomu.binList(tomu.createList("Old"))
        }
        show(Screen.Bin)
        check()

        icon(R.string.bin_delete_named, "Old").performScrollTo().performClick()
        rule.waitForIdle()

        check()
    }

    @Test
    fun `wastebin with text on its delete buttons`() {
        runBlocking {
            tomu.setDeleteText(true)
            tomu.setBinDays(7)
            tomu.binList(tomu.createList("Old"))
        }
        show(Screen.Bin)
        button(R.string.bin_delete_now).assertExists()
        check()
    }

    @Test
    fun licences() {
        show(Screen.Licences)

        check()
    }

    @Test
    fun `link that leads nowhere`() {
        show(Screen.Link(""))

        rule.onNodeWithText(string(R.string.link_not_found)).assertExists()
        check()
    }

    @Test
    fun `onboarding steps`() {
        val ui = harness.ui
        rule.setContent {
            val state by tomu.state.collectAsState()
            TomuTheme(viewSize = 24) { Onboarding(state, ui, offline = false) }
        }
        check()

        tap(R.string.onboarding_next)
        check()

        rule.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("Sam")
        tap(R.string.onboarding_next)
        harness.await { exists(string(R.string.onboarding_step, 3, 4)) }
        check()

        tap(R.string.onboarding_next)
        harness.await { exists(string(R.string.onboarding_done)) }
        check()
    }

    @Test
    fun `undo bar after a list and after an entry`() {
        val id = shoppingList()
        show(Screen.Overview)
        row("Shopping").performTouchInput { longClick() }
        rule.waitForIdle()
        tap(R.string.menu_delete)
        harness.await { exists(string(R.string.bin_undo_text)) }
        check()

        runBlocking { tomu.restoreList(id) }
        harness.ui.binUndo.dismiss()
        harness.ui.pending.schedule(id, listOf("gone")) {}

        check()
    }

    private fun layout(node: SemanticsNode): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!(layouts))
        return layouts.single()
    }

    /** The label of each line of `text` as laid out. */
    private fun lines(text: String): List<String> {
        val layout = layout(rule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode())
        return (0 until layout.lineCount).map { text.substring(layout.getLineStart(it), layout.getLineEnd(it)) }
    }

    // German words are often wider than what large type leaves of a line. Android marks the break then, if asked to.
    @Test
    fun `a word wider than its line is hyphenated, not just cut`() {
        show(Screen.ListDetail(shoppingList()))
        tapIcon(R.string.menu_open)
        val texts = SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult)

        val plain = rule.onAllNodes(texts, useUnmergedTree = true).fetchSemanticsNodes()
            .map(::layout)
            .filter { it.layoutInput.style.hyphens != Hyphens.Auto }
            .map { it.layoutInput.text.text }
            // The counts are figures, which are not words.
            .filterNot { it.all(Char::isDigit) }

        rule.onNodeWithText(string(R.string.menu_rename)).assertExists()
        assertEquals(emptyList<String>(), plain)
    }

    @Test
    fun `a title beside a count of three digits is not cut inside a word`() {
        val title = "Birthday presents"
        runBlocking {
            val id = tomu.createList(title)
            repeat(100) { tomu.addItem(id, "Entry $it") }
        }

        show(Screen.Overview)

        val cut = lines(title).dropLast(1).filterNot { it.endsWith(" ") }
        assertEquals(emptyList<String>(), cut)
        check()
    }

    // TalkBack only reliably reads out what appears in a live region that it knew before.
    @Test
    fun `the undo message appears in a live region that was there before`() {
        val id = shoppingList()
        show(Screen.Overview)
        val live = SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)
        val region = rule.onNode(live).fetchSemanticsNode()
        assertTrue("an empty node is left out for screen readers", region.size.width > 0 && region.size.height > 0)

        harness.ui.pending.schedule(id, listOf("gone")) {}
        rule.waitForIdle()

        val message = rule.onNodeWithText(string(R.string.undo_text, 1)).fetchSemanticsNode()
        assertTrue(generateSequence(message.parent) { it.parent }.any { it.id == region.id })
    }

    /** What a screen reader gets of a node. */
    private fun info(node: SemanticsNode): AccessibilityNodeInfo {
        val view = node.root as View
        return rule.runOnUiThread { view.accessibilityNodeProvider.createAccessibilityNodeInfo(node.id)!! }
    }

    /** A content description on the field itself would be read out instead of what was typed. */
    private fun assertReadsTyped(typed: String) {
        rule.onNode(hasSetTextAction()).performTextReplacement(typed)
        rule.waitForIdle()
        val info = info(rule.onNode(hasSetTextAction()).fetchSemanticsNode())
        assertEquals(typed, info.text.toString())
        assertNull(info.contentDescription)
    }

    @Test
    fun `typed text of the share name field stays readable`() {
        val id = runBlocking { tomu.createLabel("Family") }
        show(Screen.LabelShare(id))
        tap(R.string.share_label_create)
        harness.await { exists(string(R.string.share_name_prompt)) }

        assertReadsTyped("Sam")
    }

    @Test
    fun `typed text of the add field stays readable`() {
        show(Screen.ListDetail(shoppingList()))

        assertReadsTyped("Eggs")
    }

    private fun actions(node: SemanticsNode) =
        node.config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }

    // Who lands on the grip hears "move", so moving has to work from there.
    @Test
    fun `the grip of an entry offers the moves`() {
        val id = shoppingList()
        show(Screen.ListDetail(id))
        val grip = entryGrip("Milk")

        assertEquals(listOf(string(R.string.move_down)), actions(grip))
        val down = grip.config[SemanticsActions.CustomActions].single()
        rule.runOnUiThread { down.action() }

        harness.await { tomu.state.value.views.getValue(id).items.first { !it.checked }.text == "Bread" }
    }

    @Test
    fun `the grip of a list offers the moves`() {
        runBlocking {
            tomu.createList("Shopping")
            tomu.createList("Garden")
        }
        show(Screen.Overview)
        row("Garden").performTouchInput { longClick() }
        rule.waitForIdle()
        tap(R.string.change_order)

        val grips = listOf("Shopping", "Garden")
            .map { rule.onNode(hasContentDescription(string(R.string.list_move, it))).fetchSemanticsNode() }

        assertEquals(
            setOf(listOf(string(R.string.move_down)), listOf(string(R.string.move_up))),
            grips.map(::actions).toSet(),
        )
    }
}
