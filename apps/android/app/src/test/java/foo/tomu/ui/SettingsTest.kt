package foo.tomu.ui

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import foo.tomu.BuildConfig
import foo.tomu.R
import foo.tomu.core.MemoryStore
import foo.tomu.core.id22
import foo.tomu.core.labelDoc
import foo.tomu.core.op
import foo.tomu.core.protocol.newDocId
import foo.tomu.core.store.Change
import foo.tomu.core.sync.apply
import foo.tomu.core.sync.toStored
import kotlinx.coroutines.CompletableDeferred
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

@RunWith(RobolectricTestRunner::class)
class SettingsTest {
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

    private fun button(text: String) = rule.onNode(hasText(text) and hasClickAction())

    private fun button(id: Int) = button(string(id))

    /** A button of the open dialog; the screen behind it may have one with the same text. */
    private fun dialogButton(id: Int) = rule.onNode(hasText(string(id)) and hasClickAction() and hasAnyAncestor(isDialog()))

    private fun switch(label: Int) = rule.onNode(isToggleable() and hasText(string(label)))

    private fun tap(id: Int) {
        button(id).performScrollTo().performClick()
        rule.waitForIdle()
    }

    // The first one: the backup section below has a save button with the same word.
    private fun saveName() {
        rule.onAllNodes(hasText(string(R.string.item_save)) and hasClickAction()).onFirst()
            .performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun tapDescribed(description: String) {
        rule.onNodeWithContentDescription(description).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun field(label: Int) = rule.onNode(hasSetTextAction() and hasText(string(label)))

    private fun type(label: Int, text: String) {
        field(label).performScrollTo().performTextReplacement(text)
        rule.waitForIdle()
    }

    private fun described(description: String) =
        rule.onAllNodes(hasContentDescription(description)).fetchSemanticsNodes().size

    /** Changes run in the order they were asked for: once this one is done, what was asked before is too. */
    private fun settle() {
        runBlocking { tomu.createFolder("done") }
        rule.waitForIdle()
    }

    private fun show(screen: Screen = Screen.Settings) {
        harness.show(screen)
        rule.waitForIdle()
    }

    private fun label(name: String) = tomu.state.value.labels.single { it.name == name }

    private fun binnedList(title: String = "Shopping") = runBlocking {
        tomu.setBinDays(7)
        tomu.createList(title).also { tomu.binList(it) }
    }

    private fun search(text: String) {
        rule.onNodeWithContentDescription(string(R.string.settings_search)).performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription(string(R.string.settings_search)).performTextReplacement(text)
        rule.waitForIdle()
    }

    private fun heading(id: Int) = rule.onNode(hasText(string(id)) and isHeading())

    @Test
    fun `search replaces the title and filters the sections`() {
        show()

        search("LANGU")

        heading(R.string.settings_title).assertDoesNotExist()
        rule.onNodeWithContentDescription(string(R.string.settings_search)).assertIsFocused()
        heading(R.string.settings_language_heading).assertExists()
        heading(R.string.settings_name_heading).assertDoesNotExist()
        heading(R.string.settings_about_heading).assertDoesNotExist()
    }

    @Test
    fun `the search button grows into the field from the end`() {
        show()
        fun bar() = rule.onNodeWithTag("search_bar", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val closed = bar()
        rule.mainClock.autoAdvance = false

        rule.onNodeWithContentDescription(string(R.string.settings_search)).performClick()
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(100)
        val growing = bar()
        rule.mainClock.advanceTimeBy(1_000)
        val open = bar()

        assertEquals("the end stays", closed.right, growing.right, 1f)
        assertEquals("the end stays", closed.right, open.right, 1f)
        assertTrue("grows", closed.width < growing.width && growing.width < open.width)
    }

    @Test
    fun `search finds texts and names inside a section`() {
        runBlocking { tomu.createFolder("Trips") }
        show()

        search("very small")
        heading(R.string.settings_size_heading).assertExists()
        heading(R.string.folder_heading).assertDoesNotExist()

        rule.onNodeWithContentDescription(string(R.string.settings_search)).performTextReplacement("trip")
        rule.waitForIdle()
        heading(R.string.folder_heading).assertExists()
        heading(R.string.settings_size_heading).assertDoesNotExist()
    }

    @Test
    fun `search says when nothing matches`() {
        show()

        search("zzz")

        rule.onNodeWithText(string(R.string.settings_search_none)).assertExists()
    }

    @Test
    fun `closing the search or going back shows everything again`() {
        show()
        for (close in listOf<() -> Unit>(
            { rule.onNodeWithContentDescription(string(R.string.settings_search_close)).performClick() },
            { rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() } },
        )) {
            search("zzz")
            close()
            rule.waitForIdle()

            assertEquals(Screen.Settings, harness.ui.nav.current)
            heading(R.string.settings_title).assertExists()
            heading(R.string.settings_name_heading).assertExists()
        }
    }

    @Test
    fun `empty name shows settings_name_empty`() {
        show()

        type(R.string.settings_name_field, "  ")
        saveName()

        rule.onNodeWithText(string(R.string.settings_name_empty)).assertExists()
        settle()
        assertEquals("", tomu.state.value.displayName)
    }

    @Test
    fun `a name is saved and said so`() {
        show()

        type(R.string.settings_name_field, " Sam ")
        saveName()
        harness.await { tomu.state.value.displayName == "Sam" }
        rule.waitForIdle()

        rule.onNodeWithText(string(R.string.settings_name_saved)).assertExists()
        rule.onNodeWithText(string(R.string.settings_name_empty)).assertDoesNotExist()
        rule.onNode(hasSetTextAction() and hasText("Sam")).assertExists()
    }

    @Test
    fun `a size applies on release`() {
        show()
        val slider = rule.onNodeWithContentDescription(string(R.string.settings_size_label))
        // A row's least height is given in dp, which the size scales.
        fun height() = switch(R.string.settings_delete_buttons_label).fetchSemanticsNode().size.height
        fun state() = slider.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        val before = height()
        assertEquals(string(R.string.settings_size_normal), state())

        slider.performScrollTo().performTouchInput {
            down(center)
            moveTo(centerRight)
        }
        rule.waitForIdle()
        assertEquals(string(R.string.settings_size_largest), state())
        assertEquals(18, tomu.state.value.viewSize)

        slider.performTouchInput { up() }
        harness.await { tomu.state.value.viewSize == 24 }
        rule.waitForIdle()
        assertEquals("a third bigger", before * 4f / 3f, height().toFloat(), 1f)

        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
        harness.await { tomu.state.value.viewSize == 14 }
        rule.waitForIdle()
        assertEquals(string(R.string.settings_size_smallest), state())
        assertEquals("smaller", before * 14f / 18f, height().toFloat(), 1f)
    }

    @Test
    fun `a drag goes on when the save before it fails`() {
        show()
        val slider = rule.onNodeWithContentDescription(string(R.string.settings_size_label))
        fun state() = slider.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
        val gate = CompletableDeferred<Unit>()
        store.gate = gate
        store.failNextCommit = true
        slider.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(4f) }
        harness.await { tomu.state.value.viewSize == 24 }
        rule.waitForIdle()

        slider.performScrollTo().performTouchInput {
            down(center)
            moveTo(centerLeft)
        }
        rule.waitForIdle()
        assertEquals(string(R.string.settings_size_smallest), state())
        store.gate = null
        gate.complete(Unit)
        harness.await { tomu.state.value.viewSize == 18 }
        rule.waitForIdle()
        assertEquals(string(R.string.settings_size_smallest), state())

        slider.performTouchInput { up() }
        harness.await { tomu.state.value.viewSize == 14 }
    }

    @Test
    fun `delete buttons switch between icon and text at once`() {
        runBlocking { tomu.createFolder("Trips") }
        show()
        button(R.string.item_delete).assertDoesNotExist()
        val spoken = string(R.string.settings_delete_item, "Trips")
        rule.onNodeWithContentDescription(spoken).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)

        switch(R.string.settings_delete_buttons_label).assertIsOff().performScrollTo().performClick()
        harness.await { tomu.state.value.deleteText }
        settle()

        switch(R.string.settings_delete_buttons_label).assertIsOn()
        rule.onNodeWithContentDescription(spoken).assertTextEquals(string(R.string.item_delete))
        assertTrue(runBlocking { store.load().settings.deleteText })
    }

    /** Composed, whether or not screen readers get it. */
    private fun composed(id: Int) =
        rule.onAllNodes(hasText(string(id)), useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun `a screen change animates forward and back`() {
        show()
        rule.mainClock.autoAdvance = false
        for (change in listOf<() -> Unit>({ harness.ui.nav.open(Screen.Licences) }, { harness.ui.nav.back() })) {
            rule.runOnUiThread { change() }
            rule.waitForIdle()
            rule.mainClock.advanceTimeByFrame()
            rule.waitForIdle()
            rule.mainClock.advanceTimeBy(100)
            rule.onNodeWithText(string(R.string.settings_name_heading), useUnmergedTree = true).assertExists()
            assertEquals(2, composed(R.string.settings_licences))
            rule.mainClock.advanceTimeBy(2_000)
            assertEquals(1, composed(R.string.settings_licences))
        }
    }

    @Test
    fun `wastebin choice is saved`() {
        show()
        button(R.string.settings_bin_off).assertExists()

        tap(R.string.settings_bin_30)
        harness.await { tomu.state.value.binDays == 30 }
        settle()

        button(R.string.settings_bin_30).assertIsSelected()
        assertEquals(30, runBlocking { store.load().settings.binDays })
    }

    @Test
    fun `open wastebin appears only with binned lists`() {
        show()
        val text = string(R.string.settings_bin_open, 1)
        rule.onNodeWithText(text).assertDoesNotExist()

        binnedList()
        rule.waitForIdle()

        button(text).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(Screen.Bin, harness.ui.nav.current)
        rule.onNodeWithText("Shopping").assertExists()
    }

    @Test
    fun `shared labels from others cannot be renamed or deleted`() {
        val id = newDocId()
        val doc = labelDoc(id, emptyList()).apply {
            apply(id22("meta"), op("meta", "name" to "Family", "owner" to "Kim", ts = 5))
        }
        runBlocking {
            store.commit(Change(putDocs = listOf(doc.toStored())))
            tomu.setDisplayName("Sam")
            tomu.createLabel("Private")
            tomu.shareLabel(tomu.createLabel("Mine"))
        }
        show()
        assertTrue(label("Family").owner == "Kim" && label("Mine").shared)

        fun rename(name: String) = described(string(R.string.settings_rename_item, name))
        fun delete(name: String) = described(string(R.string.settings_delete_item, name))
        assertEquals(1 to 1, rename("Private") to delete("Private"))
        // Others still use a shared label of one's own.
        assertEquals(1 to 0, rename("Mine") to delete("Mine"))
        assertEquals(0 to 0, rename("Kim / Family") to delete("Kim / Family"))
    }

    @Test
    fun `labels and folders are added and the field is emptied`() {
        show()

        field(R.string.settings_label_new_field).performScrollTo()
        val add = rule.onAllNodes(hasText(string(R.string.settings_add)) and hasClickAction())
        add[0].assertIsNotEnabled()
        add[1].assertIsNotEnabled()
        type(R.string.settings_label_new_field, "Family")
        add[0].performScrollTo().performClick()
        harness.await { tomu.state.value.labels.isNotEmpty() }
        type(R.string.settings_folder_new_field, "Trips")
        add[1].performScrollTo().performClick()
        harness.await { tomu.state.value.folders.isNotEmpty() }
        rule.waitForIdle()

        assertEquals("Family", tomu.state.value.labels.single().name)
        assertEquals("Trips", tomu.state.value.folders.single().name)
        add[0].assertIsNotEnabled()
        add[1].assertIsNotEnabled()
    }

    @Test
    fun `labels and folders are renamed in a dialog`() {
        runBlocking {
            tomu.createLabel("Family")
            tomu.createFolder("Trips")
        }
        show()

        tapDescribed(string(R.string.settings_rename_item, "Family"))
        rule.onNodeWithText(string(R.string.settings_rename_label_title)).assertExists()
        type(R.string.settings_rename_name_field, "Home")
        dialogButton(R.string.item_save).performClick()
        harness.await { tomu.state.value.labels.single().name == "Home" }
        rule.waitForIdle()
        rule.onNodeWithText(string(R.string.settings_rename_label_title)).assertDoesNotExist()

        tapDescribed(string(R.string.settings_rename_item, "Trips"))
        rule.onNodeWithText(string(R.string.settings_rename_folder_title)).assertExists()
        type(R.string.settings_rename_name_field, "Travel")
        dialogButton(R.string.item_save).performClick()
        harness.await { tomu.state.value.folders.single().name == "Travel" }
    }

    @Test
    fun `delete folder keeps its lists`() {
        val list = runBlocking {
            val folder = tomu.createFolder("Trips")
            tomu.createList("Shopping").also { tomu.setListFolder(it, folder) }
        }
        show()

        tapDescribed(string(R.string.settings_delete_item, "Trips"))
        rule.onNodeWithText(string(R.string.settings_delete_folder_title)).assertExists()
        rule.onNodeWithText(string(R.string.settings_delete_folder_body)).assertExists()
        settle()
        assertEquals("asked first", 2, tomu.state.value.folders.size)

        dialogButton(R.string.item_delete).performClick()
        harness.await { tomu.state.value.folders.none { it.name == "Trips" } }

        assertEquals(listOf(list), tomu.state.value.lists.map { it.id })
    }

    @Test
    fun `delete label asks first`() {
        runBlocking { tomu.createLabel("Family") }
        show()

        tapDescribed(string(R.string.settings_delete_item, "Family"))
        rule.onNodeWithText(string(R.string.settings_delete_label_title)).assertExists()
        rule.onNodeWithText(string(R.string.settings_delete_label_body)).assertExists()
        tap(R.string.confirm_cancel)
        settle()
        assertEquals(1, tomu.state.value.labels.size)
    }

    @Test
    fun `delete now asks first`() {
        val id = binnedList()
        show(Screen.Bin)
        rule.onNodeWithText(string(R.string.bin_own)).assertExists()
        rule.onNodeWithText(string(R.string.bin_days_left_other, 7)).assertExists()

        tapDescribed(string(R.string.bin_delete_named, "Shopping"))
        rule.onNodeWithText(string(R.string.delete_list_title)).assertExists()
        tap(R.string.confirm_cancel)
        settle()
        assertEquals(listOf(id), tomu.state.value.bin.map { it.id })

        tapDescribed(string(R.string.bin_delete_named, "Shopping"))
        dialogButton(R.string.delete_list_confirm).performClick()
        harness.await { tomu.state.value.bin.isEmpty() }
        rule.waitForIdle()

        assertTrue(tomu.state.value.lists.isEmpty())
        rule.onNodeWithText(string(R.string.bin_empty)).assertExists()
    }

    @Test
    fun `restore takes a list out of the wastebin`() {
        val id = binnedList()
        show(Screen.Bin)

        tapDescribed(string(R.string.bin_restore_named, "Shopping"))
        harness.await { tomu.state.value.bin.isEmpty() }
        rule.waitForIdle()

        assertEquals(listOf(id), tomu.state.value.lists.map { it.id })
        rule.onNodeWithText(string(R.string.bin_empty)).assertExists()
    }

    private fun legalLinkOpens(text: Int, url: String) {
        tap(text)
        val intent = shadowOf(rule.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(url, intent.dataString)
        assertNull("one activity only", shadowOf(rule.activity).nextStartedActivity)
    }

    @Test
    @Config(qualifiers = "en")
    fun `legal links open in the browser in the current language`() {
        show()

        legalLinkOpens(R.string.settings_imprint, "https://tomu.foo/en/legal-notice")
        legalLinkOpens(R.string.settings_privacy, "https://tomu.foo/en/privacy")
    }

    @Test
    @Config(qualifiers = "de")
    fun `legal links in German lead to the German pages`() {
        show()

        legalLinkOpens(R.string.settings_imprint, "https://tomu.foo/impressum")
        legalLinkOpens(R.string.settings_privacy, "https://tomu.foo/datenschutz")
    }

    @Test
    @Config(qualifiers = "de")
    fun `the language of the texts is the chosen one`() {
        show()

        button("Deutsch").assertIsSelected()
        button("English").assertExists()
    }

    @Test
    fun `about shows the version and leads to the licences`() {
        show()

        rule.onNodeWithText(string(R.string.settings_about_text)).assertExists()
        rule.onNodeWithText(string(R.string.settings_version, BuildConfig.VERSION_NAME)).assertExists()
        tap(R.string.settings_licences)

        assertEquals(Screen.Licences, harness.ui.nav.current)
        rule.onNodeWithContentDescription(string(R.string.menu_back)).performClick()
        rule.waitForIdle()
        assertEquals(Screen.Settings, harness.ui.nav.current)
        // Back where the person was, not at the top.
        button(R.string.settings_licences).assertIsDisplayed()
    }
}
