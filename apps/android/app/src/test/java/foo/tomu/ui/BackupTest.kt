package foo.tomu.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import foo.tomu.R
import foo.tomu.core.MemoryStore
import foo.tomu.core.RestoreResult
import foo.tomu.core.Unassigned
import foo.tomu.core.backup.BackupError
import foo.tomu.core.backup.BackupException
import foo.tomu.core.backup.BackupPayload
import foo.tomu.core.backup.BackupSettings
import foo.tomu.core.backup.MAX_BACKUP_BYTES
import foo.tomu.core.backup.openBackup
import foo.tomu.core.id22
import foo.tomu.core.labelDoc
import foo.tomu.core.op
import foo.tomu.core.protocol.DocKind
import foo.tomu.core.protocol.newDocId
import foo.tomu.core.protocol.newDocKey
import foo.tomu.core.store.Change
import foo.tomu.core.store.LocalLabel
import foo.tomu.core.store.Origin
import foo.tomu.core.sync.apply
import foo.tomu.core.sync.newDocRecord
import foo.tomu.core.sync.toStored
import java.io.RandomAccessFile
import java.time.LocalDate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

private const val PASSWORD = "correct horse"
private val EMPTY = BackupPayload(
    emptyList(), emptyList(), emptyMap(), emptyList(), emptyList(), BackupSettings("", false, 0),
)

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class BackupTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val tester = StateRestorationTester(rule)
    private val store = MemoryStore()
    private val pickers = Pickers()
    private lateinit var docs: FakeDocs
    private var started: UiHarness? = null
    private val harness get() = started!!
    private val tomu get() = harness.tomu
    private var ui by mutableStateOf<Ui?>(null)

    @Before
    fun prepare() {
        docs = FakeDocs.create()
    }

    @After
    fun close() {
        started?.close()
    }

    private fun show(screen: Screen = Screen.Settings, flow: BackupFlow = BackupFlow()) {
        started = UiHarness(rule, store, flow)
        ui = harness.ui
        if (screen != Screen.Overview) harness.ui.nav.open(screen)
        tester.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides pickers) {
                Shell(ui!!)
                BackupHost(ui!!)
            }
        }
        rule.waitForIdle()
    }

    private fun string(id: Int, vararg args: Any) = rule.activity.getString(id, *args)

    private fun exists(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun await(condition: () -> Boolean) = rule.waitUntil(20_000) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    private fun awaitText(id: Int, vararg args: Any) = await { exists(string(id, *args)) }

    // The last one: the display name above has a save button with the same word.
    private fun button(id: Int) =
        rule.onAllNodes(hasText(string(id)) and hasClickAction() and !hasAnyAncestor(isDialog())).onLast()

    private fun dialogButton(id: Int) =
        rule.onNode(hasText(string(id)) and hasClickAction() and hasAnyAncestor(isDialog()))

    private fun tap(id: Int) {
        button(id).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun tapDialog(id: Int) {
        dialogButton(id).performScrollTo().performClick()
        rule.waitForIdle()
    }

    /** The settings behind a dialog have a password field too: the one of the dialog counts while it is open. */
    private fun field(label: Int) = (hasSetTextAction() and hasText(string(label))).let {
        rule.onNode(if (noDialog()) it else it and hasAnyAncestor(isDialog()))
    }

    private fun type(label: Int, text: String) {
        field(label).performScrollTo().performTextReplacement(text)
        rule.waitForIdle()
    }

    /** What the field holds; it shows dots only. */
    private fun typed(label: Int) = field(label).fetchSemanticsNode().config[SemanticsProperties.InputText].text

    private fun passwords(first: String = PASSWORD, second: String = first) {
        type(R.string.backup_password, first)
        type(R.string.backup_password_repeat, second)
    }

    private fun noDialog() = rule.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()

    private fun answer(name: String?) {
        rule.runOnUiThread { pickers.answer(name?.let(docs::uri)) }
        rule.waitForIdle()
    }

    /** Picks a file of these bytes to restore. */
    private fun pick(bytes: ByteArray = "{}".toByteArray()) {
        docs.file("in.tomu").writeBytes(bytes)
        tap(R.string.backup_restore_button)
        await { pickers.asked.isNotEmpty() }
        answer("in.tomu")
    }

    /** Saves up to the point where the picker is open. */
    private fun toPicker() {
        passwords()
        tap(R.string.backup_save)
        // Seen once on CI: no picker after 20 s and no clue why. This makes the next time talk.
        try {
            await { pickers.asked.isNotEmpty() }
        } catch (e: ComposeTimeoutException) {
            val flow = harness.ui.backup
            throw AssertionError("no save picker: saving=${flow.saving} error=${flow.saveError} picker=${flow.picker}", e)
        }
    }

    /** Opens without the slow key derivation and restores what `result` says. */
    private fun fakeRestore(result: RestoreResult) = BackupFlow(
        open = { _, _ -> EMPTY },
        restoreInto = { result },
    )

    @Test
    @Config(qualifiers = "de-w360dp")
    fun `save and restore share a row`() {
        show()

        val save = button(R.string.backup_save).performScrollTo().fetchSemanticsNode().boundsInRoot
        val restore = button(R.string.backup_restore_button).fetchSemanticsNode().boundsInRoot

        assertEquals(save.top, restore.top)
        assertTrue(restore.left > save.right)
    }

    @Test
    fun `the activity can make the flow`() {
        rule.runOnUiThread { ViewModelProvider(rule.activity)[BackupFlow::class.java] }
    }

    /** Screen readers and other accessibility services read this: never the password itself. */
    @Test
    fun `the password fields tell accessibility dots only`() {
        show()
        passwords()

        for (label in listOf(R.string.backup_password, R.string.backup_password_repeat)) {
            val node = field(label).fetchSemanticsNode()
            assertEquals("\u2022".repeat(PASSWORD.length), node.config[SemanticsProperties.EditableText].text)
        }
    }

    @Test
    fun `a short password blocks saving`() {
        show()
        passwords("1234567")

        tap(R.string.backup_save)

        rule.onNodeWithText(string(R.string.backup_password_short)).assertExists()
        assertTrue(pickers.asked.isEmpty())
    }

    @Test
    fun `differing passwords block saving, composed and decomposed count as equal`() {
        show()
        passwords("password one", "password two")
        tap(R.string.backup_save)
        rule.onNodeWithText(string(R.string.backup_password_differs)).assertExists()
        assertTrue(pickers.asked.isEmpty())

        passwords("Passwörter", "Passwo\u0308rter")
        tap(R.string.backup_save)

        await { pickers.asked.isNotEmpty() }
    }

    @Test
    fun `the more button explains backups in a dialog`() {
        show()
        assertFalse(exists(string(R.string.backup_about_forgot)))

        rule.onNodeWithText(string(R.string.backup_hint), substring = true).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText(string(R.string.backup_about_title)).assertExists()
        rule.onNodeWithText(string(R.string.backup_about_forgot_text)).assertExists()

        tapDialog(R.string.backup_close)
        assertTrue(noDialog())
    }

    @Test
    fun `saving writes the dated file, shows the date and empties the fields`() {
        show()
        rule.onNodeWithText(string(R.string.backup_hint), substring = true).assertExists()
        toPicker()
        assertEquals("tomu-backup-${LocalDate.now()}.tomu", pickers.asked.single())
        assertEquals(0L, tomu.state.value.lastBackup)

        answer("out.tomu")

        await { tomu.state.value.lastBackup > 0 }
        rule.waitForIdle()
        // The "r" before it looks whether there is something to lose.
        assertEquals("wt", docs.modes.single { it != "r" })
        openBackup(docs.file("out.tomu").readBytes(), PASSWORD)
        assertTrue(rule.onAllNodes(hasText("Last saved:", substring = true)).fetchSemanticsNodes().size == 1)
        assertFalse(exists("•".repeat(PASSWORD.length)))
        button(R.string.backup_save).assertIsEnabled()
    }

    @Test
    fun `a cancelled picker keeps the date`() {
        show()
        toPicker()

        answer(null)

        button(R.string.backup_save).assertIsEnabled()
        assertEquals(0L, tomu.state.value.lastBackup)
        rule.onNodeWithText(string(R.string.save_failed)).assertDoesNotExist()
        assertTrue(docs.deleted.isEmpty())
    }

    /** A save that ends on an older backup the user chose to overwrite, or on the new empty file. */
    private fun saveInto(content: String, prepare: () -> Unit = {}) {
        show()
        toPicker()
        docs.file("out.tomu").writeText(content)
        prepare()
        answer("out.tomu")
        awaitText(R.string.save_failed)
        assertEquals(0L, tomu.state.value.lastBackup)
    }

    private fun assertKept() {
        assertTrue(docs.deleted.isEmpty())
        assertEquals("older backup", docs.file("out.tomu").readText())
    }

    @Test
    fun `an empty file that cannot be written is deleted`() {
        saveInto("") { docs.fail = true }

        assertEquals(listOf(docs.uri("out.tomu")), docs.deleted)
    }

    // A cloud provider whose copy did not load: nothing to read, but the backup is there.
    @Test
    fun `a file that looks empty but has a size is kept`() {
        saveInto("") {
            docs.fail = true
            docs.size = 500
        }

        assertTrue(docs.deleted.isEmpty())
    }

    @Test
    fun `an empty file with a reported size of zero is deleted`() {
        saveInto("") {
            docs.fail = true
            docs.size = 0
        }

        assertEquals(listOf(docs.uri("out.tomu")), docs.deleted)
    }

    @Test
    fun `an older backup survives a file that cannot be opened for writing`() {
        saveInto("older backup") { docs.fail = true }

        assertKept()
    }

    @Test
    fun `a write that fails half way deletes the new document`() {
        saveInto("") { docs.failMidWrite = true }

        assertEquals(listOf(docs.uri("out.tomu")), docs.deleted)
    }

    @Test
    fun `an older backup survives a failed write of a provider that stages it`() {
        saveInto("older backup") { docs.failStaged = true }

        assertKept()
    }

    // Emptied already, but whether the provider kept a copy cannot be told: the file stays.
    @Test
    fun `an overwritten file is kept when the write fails half way`() {
        saveInto("older backup") { docs.failMidWrite = true }

        assertTrue(docs.deleted.isEmpty())
    }

    @Test
    fun `a file that cannot be read is kept`() {
        show()
        toPicker()
        docs.fail = true

        // Not there, so neither writing nor reading works.
        answer("out.tomu")

        awaitText(R.string.save_failed)
        assertTrue(docs.deleted.isEmpty())
    }

    @Test
    fun `a second tap before the picker answers opens one picker`() {
        show()
        toPicker()

        rule.runOnUiThread { harness.ui.backup.save(tomu, PASSWORD, PASSWORD) }
        rule.waitForIdle()

        assertEquals(1, pickers.asked.size)
    }

    @Test
    fun `saving starts nothing while the open picker is up`() {
        var calls = 0
        show(flow = BackupFlow(export = { calls++; ByteArray(1) }))
        tap(R.string.backup_restore_button)
        await { pickers.asked.isNotEmpty() }

        rule.runOnUiThread { harness.ui.backup.save(tomu, PASSWORD, PASSWORD) }
        rule.waitForIdle()

        assertEquals(0, calls)
    }

    private fun dieBehindThePicker(content: String) {
        show()
        toPicker()
        // A new process: the saved state is back, the bytes are not.
        val old = harness.ui
        rule.runOnUiThread { ui = Ui(old.tomu, old.nav, old.pending, old.binUndo, harness.scope, BackupFlow()) }
        tester.emulateSavedInstanceStateRestore()
        docs.file("out.tomu").writeText(content)

        answer("out.tomu")

        awaitText(R.string.save_failed)
        assertEquals(0L, tomu.state.value.lastBackup)
    }

    @Test
    fun `a picker result after the process died deletes the empty file and says so`() {
        dieBehindThePicker("")

        assertEquals(listOf(docs.uri("out.tomu")), docs.deleted)
    }

    @Test
    fun `an older backup survives a picker result after the process died`() {
        dieBehindThePicker("older backup")

        assertKept()
    }

    @Test
    fun `too large shows its message and keeps the date`() {
        show(flow = BackupFlow(export = { throw BackupException(BackupError.TOO_LARGE) }))
        passwords()

        tap(R.string.backup_save)

        awaitText(R.string.backup_too_large)
        assertTrue(pickers.asked.isEmpty())
        assertEquals(0L, tomu.state.value.lastBackup)
    }

    @Test
    fun `no memory for sealing says too large`() {
        show(flow = BackupFlow(export = { throw OutOfMemoryError() }))
        passwords()

        tap(R.string.backup_save)

        awaitText(R.string.backup_too_large)
    }

    @Test
    fun `while sealing the button is disabled and a second save starts nothing`() {
        val sealed = CompletableDeferred<ByteArray>()
        var calls = 0
        show(flow = BackupFlow(export = { calls++; sealed.await() }))
        passwords()

        tap(R.string.backup_save)

        button(R.string.backup_save).assertIsNotEnabled()
        // Two pickers would be on their way otherwise.
        button(R.string.backup_restore_button).assertIsNotEnabled()
        rule.runOnUiThread { harness.ui.backup.chooseFile() }
        rule.waitForIdle()
        assertTrue(pickers.asked.isEmpty())
        rule.onNodeWithText(string(R.string.backup_working)).assertExists()
        rule.runOnUiThread { harness.ui.backup.save(tomu, PASSWORD, PASSWORD) }
        rule.waitForIdle()
        assertEquals(1, calls)
    }

    @Test
    fun `a wrong password keeps the dialog open with the message`() {
        show(flow = BackupFlow(open = { _, _ -> throw BackupException(BackupError.WRONG_PASSWORD) }))
        pick()
        assertArrayEquals(arrayOf("*/*"), pickers.asked.single() as Array<*>)
        type(R.string.backup_password, "nope")

        tapDialog(R.string.backup_restore_button)

        awaitText(R.string.backup_wrong_password)
        dialogButton(R.string.backup_restore_button).assertIsEnabled()
    }

    @Test
    fun `each reason has its message`() {
        var reason = BackupError.NEWER_VERSION
        show(flow = BackupFlow(open = { _, _ -> throw BackupException(reason) }))
        pick()
        for ((next, message) in listOf(
            BackupError.NEWER_VERSION to R.string.backup_newer,
            BackupError.DAMAGED to R.string.backup_damaged,
            BackupError.NOT_BACKUP to R.string.backup_not_backup,
            BackupError.TOO_LARGE to R.string.backup_not_backup,
        )) {
            reason = next
            tapDialog(R.string.backup_restore_button)
            awaitText(message)
        }
    }

    @Test
    fun `no memory for opening says not a backup`() {
        show(flow = BackupFlow(open = { _, _ -> throw OutOfMemoryError() }))
        pick()

        tapDialog(R.string.backup_restore_button)

        awaitText(R.string.backup_not_backup)
    }

    @Test
    fun `an unexpected error of a restore is not silent`() {
        show(flow = BackupFlow(open = { _, _ -> EMPTY }, restoreInto = { error("disk") }))
        pick()

        tapDialog(R.string.backup_restore_button)

        awaitText(R.string.save_failed)
    }

    @Test
    fun `another file is not a backup`() {
        show()
        pick("a video".toByteArray())
        type(R.string.backup_password, PASSWORD)

        tapDialog(R.string.backup_restore_button)

        awaitText(R.string.backup_not_backup)
    }

    @Test
    fun `a file over 64 MiB is not a backup, without asking for the password`() {
        show()
        RandomAccessFile(docs.file("big.tomu"), "rw").use { it.setLength(MAX_BACKUP_BYTES + 1L) }
        tap(R.string.backup_restore_button)
        await { pickers.asked.isNotEmpty() }

        answer("big.tomu")

        awaitText(R.string.backup_not_backup)
        field(R.string.backup_password).assertDoesNotExist()
        dialogButton(R.string.backup_restore_button).assertIsNotEnabled()
    }

    @Test
    fun `without an app that picks files, saving and restoring say so`() {
        pickers.missing = true
        show()
        passwords()
        tap(R.string.backup_save)
        awaitText(R.string.save_failed)
        button(R.string.backup_save).assertIsEnabled()

        tap(R.string.backup_restore_button)

        await { !noDialog() }
        rule.onNode(hasText(string(R.string.save_failed)) and hasAnyAncestor(isDialog())).assertExists()
    }

    @Test
    fun `a cancelled open picker shows nothing`() {
        show()
        tap(R.string.backup_restore_button)
        await { pickers.asked.isNotEmpty() }

        answer(null)

        assertTrue(noDialog())
    }

    @Test
    fun `while restoring every button is disabled and a second tap starts nothing`() {
        val restored = CompletableDeferred<RestoreResult>()
        var calls = 0
        show(flow = BackupFlow(open = { _, _ -> EMPTY }, restoreInto = { calls++; restored.await() }))
        pick()

        tapDialog(R.string.backup_restore_button)
        await { calls == 1 }
        rule.waitForIdle()

        rule.onNodeWithText(string(R.string.backup_working)).assertExists()
        dialogButton(R.string.backup_restore_button).assertIsNotEnabled()
        dialogButton(R.string.confirm_cancel).assertIsNotEnabled()
        rule.onNodeWithContentDescription(string(R.string.dialog_close)).assertIsNotEnabled()
        rule.runOnUiThread { harness.ui.backup.restore(tomu, PASSWORD) }
        rule.waitForIdle()
        assertEquals(1, calls)
    }

    @Test
    fun `the result lists the lost labels until it is closed`() {
        show(flow = fakeRestore(RestoreResult(2, listOf(Unassigned("Weekend", "Family")))))
        pick()

        tapDialog(R.string.backup_restore_button)

        awaitText(R.string.backup_restored, 2)
        rule.onNodeWithText(string(R.string.backup_unassigned)).assertExists()
        rule.onNodeWithText(string(R.string.backup_unassigned_item, "Weekend", "Family")).assertExists()
        // Kept over leaving the screen and over a rotation.
        rule.runOnUiThread { harness.ui.nav.back() }
        rule.waitForIdle()
        tester.emulateSavedInstanceStateRestore()
        rule.onNodeWithText(string(R.string.backup_unassigned_item, "Weekend", "Family")).assertExists()

        tapDialog(R.string.backup_close)

        assertTrue(noDialog())
    }

    @Test
    fun `a rotation keeps dialog and file, the password is not saved`() {
        var seen: ByteArray? = null
        show(flow = BackupFlow(open = { bytes, _ -> seen = bytes; throw BackupException(BackupError.DAMAGED) }))
        pick("{\"a\":1}".toByteArray())
        type(R.string.backup_password, PASSWORD)

        tester.emulateSavedInstanceStateRestore()

        assertFalse(exists("•".repeat(PASSWORD.length)))
        tapDialog(R.string.backup_restore_button)
        awaitText(R.string.backup_damaged)
        assertEquals("{\"a\":1}", seen!!.decodeToString())
    }

    @Test
    fun `lost labels outside a restore show a notice until dismissed`() {
        val labelId = newDocId()
        val listId = id22("outside")
        val list = newDocRecord(listId, newDocKey(), Origin.OWN, DocKind.LIST)
        list.apply(id22("init"), op("init", "kind" to "list"))
        list.apply(id22("title"), op("title", "text" to "Weekend", ts = 2))
        runBlocking {
            store.commit(
                Change(
                    putDocs = listOf(
                        labelDoc(labelId, emptyList(), Origin.OWN).toStored(),
                        list.toStored().copy(labels = listOf(labelId)),
                    ),
                    putLabels = listOf(LocalLabel(labelId, "Family")),
                ),
            )
        }

        show(Screen.Overview)

        rule.onNodeWithText(string(R.string.backup_unassigned_item, "Weekend", "Family")).assertExists()
        tapDialog(R.string.backup_close)
        await { tomu.state.value.unassigned.isEmpty() }
        rule.waitForIdle()
        assertTrue(noDialog())
    }

    @Test
    fun `the settings search finds the section`() {
        show()

        rule.onNodeWithContentDescription(string(R.string.settings_search)).performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription(string(R.string.settings_search)).performTextReplacement("sav")
        rule.waitForIdle()

        rule.onNodeWithText(string(R.string.backup_heading)).assertExists()
        rule.onNode(hasContentDescription(string(R.string.settings_search))).assertExists()
        rule.onNodeWithText(string(R.string.settings_language_heading)).assertDoesNotExist()
    }
}
