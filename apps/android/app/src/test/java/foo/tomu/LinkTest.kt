// apps/web/src/routes/share/[id]/+page.svelte.
package foo.tomu

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.net.toUri
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import foo.tomu.core.FakeTransport
import foo.tomu.core.MemoryStore
import foo.tomu.core.TEST_KEY
import foo.tomu.core.Tomu
import foo.tomu.core.id22
import foo.tomu.core.labelDoc
import foo.tomu.core.listDoc
import foo.tomu.core.op
import foo.tomu.core.protocol.buildLink
import foo.tomu.core.protocol.newDocId
import foo.tomu.core.store.Change
import foo.tomu.core.store.Origin
import foo.tomu.core.store.SettingsPatch
import foo.tomu.core.store.TombstoneKind
import foo.tomu.core.sync.DocStatus
import foo.tomu.core.sync.apply
import foo.tomu.core.sync.toStored
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

/** The app with a client of its own, which is never connected and starts once the test says so. */
class LinkApp : TomuApplication() {
    val store = MemoryStore()
    val ready = CompletableDeferred<Unit>()

    override suspend fun startClient(): Tomu {
        ready.await()
        return Tomu.start(store, FakeTransport(), "https://api.test")
    }
}

/** Links hold the key of a list, so no assertion here may print one: compare with `assertTrue`, never by value. */
@RunWith(RobolectricTestRunner::class)
@Config(application = LinkApp::class)
class LinkTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private val app: LinkApp = ApplicationProvider.getApplicationContext()
    private val activities = mutableListOf<ActivityController<MainActivity>>()

    @After
    fun close() {
        activities.filterNot { it.get().isDestroyed }.forEach { it.close() }
        app.scope.cancel()
        if (app.ready.isCompleted) runBlocking { app.tomu.await()?.stop() }
    }

    private fun string(id: Int) = app.getString(id)

    private fun view(link: String) = Intent(Intent.ACTION_VIEW, link.toUri()).setClass(app, MainActivity::class.java)

    private fun launch(intent: Intent, saved: Bundle? = null) =
        Robolectric.buildActivity(MainActivity::class.java, intent).also {
            activities += it
            if (saved == null) it.setup() else it.setup(saved)
        }

    /** Changes run on the main thread, which Robolectric only works off when told to. */
    private fun await(condition: () -> Boolean) = rule.waitUntil {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    private fun client(): Tomu {
        app.ready.complete(Unit)
        await { app.tomu.isCompleted }
        return runBlocking { app.tomu.await()!! }
    }

    private fun exists(text: String) = rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun awaitText(text: String) = await { exists(text) }

    private fun onboarding() = rule.onAllNodes(hasTestTag("onboarding")).fetchSemanticsNodes().isNotEmpty()

    private fun back(activity: ActivityController<MainActivity>) {
        rule.runOnUiThread { activity.get().onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun inbox(activity: ActivityController<MainActivity>) =
        ViewModelProvider(activity.get())[LinkInbox::class.java]

    private fun onboarded() =
        runBlocking { app.store.commit(Change(settings = SettingsPatch(onboarded = true))) }

    /** A list of someone else that is already stored here; its link opens it without a server. */
    private fun storedList(title: String = "Theirs"): String {
        val id = newDocId()
        val list = listDoc(id, Origin.LINK).apply {
            apply(id22("init"), op("init", "kind" to "list"))
            apply(id22("title"), op("title", "text" to title, ts = 2))
        }
        runBlocking { app.store.commit(Change(putDocs = listOf(list.toStored()))) }
        return id
    }

    private fun linkTo(id: String) = buildLink(id, TEST_KEY)

    @Test
    fun `an https share link resolves to MainActivity`() {
        fun resolve(url: String) = app.packageManager.resolveActivity(
            Intent(Intent.ACTION_VIEW, url.toUri())
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage(app.packageName),
            PackageManager.MATCH_DEFAULT_ONLY,
        )?.activityInfo

        val activity = resolve(linkTo(newDocId()))

        assertEquals(MainActivity::class.java.name, activity?.name)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TASK, activity?.launchMode)
        assertEquals(null, resolve("https://app.tomu.foo/settings"))
        assertEquals(null, resolve("http://app.tomu.foo/share/x"))
        assertEquals(null, resolve("https://tomu.foo/share/x"))
    }

    @Test
    fun `a link intent gives its link`() {
        val link = linkTo(newDocId())

        assertTrue(linkOf(view(link), restored = false) == link)
    }

    @Test
    fun `a recreated activity reads no link`() {
        assertTrue(linkOf(view(linkTo(newDocId())), restored = true) == null)
    }

    @Test
    fun `a start from recents reads no link`() {
        val intent = view(linkTo(newDocId())).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)

        assertTrue(linkOf(intent, restored = false) == null)
    }

    @Test
    fun `an intent without data holds no link`() {
        assertTrue(linkOf(Intent(Intent.ACTION_MAIN), restored = false) == null)
    }

    @Test
    fun `the intent holds no link after it is stored`() {
        val id = storedList()
        val activity = launch(view(linkTo(id)))

        // Not before: until then the intent is the only place that has it.
        rule.waitForIdle()
        assertTrue(activity.get().intent.data != null)
        assertTrue(inbox(activity).pending.value != null)

        client()
        await { inbox(activity).pending.value == null }

        assertTrue(activity.get().intent.data == null)
    }

    @Test
    fun `a list link opens the list before onboarding`() {
        val id = storedList()

        launch(view(linkTo(id)))
        client()

        awaitText("Theirs")
        assertTrue(!onboarding())
    }

    @Test
    fun `onboarding follows when the list is left`() {
        val id = storedList()
        val activity = launch(view(linkTo(id)))
        client()
        awaitText("Theirs")

        back(activity)

        await { onboarding() }
        assertTrue(!exists("Theirs"))
    }

    @Test
    fun `back from the opened list leads to the overview`() {
        onboarded()
        val id = storedList()
        val activity = launch(view(linkTo(id)))
        client()
        awaitText("Theirs")
        // The overview shows the title too: the way back tells the list apart.
        await { rule.onAllNodes(hasContentDescription(string(R.string.back_to_lists))).fetchSemanticsNodes().size == 1 }

        back(activity)

        awaitText(string(R.string.new_list))
        assertTrue(!activity.get().isFinishing)
    }

    @Test
    fun `a label link leads to the overview`() {
        onboarded()
        val id = newDocId()
        runBlocking { app.store.commit(Change(putDocs = listOf(labelDoc(id, emptyList()).toStored()))) }

        val activity = launch(view(linkTo(id)))
        client()

        await { inbox(activity).pending.value == null }
        awaitText(string(R.string.new_list))
        assertTrue(!exists(string(R.string.list_loading)))
    }

    @Test
    fun `a new link waits for its list`() {
        val id = newDocId()

        launch(view(linkTo(id)))
        val tomu = client()

        await { tomu.state.value.docStatus[id] == DocStatus.LOADING }
        awaitText(string(R.string.list_loading))
        assertTrue(!onboarding())
    }

    @Test
    fun `a dropped list shows link_not_found`() {
        val id = newDocId()
        runBlocking { app.store.commit(Change(addTombstones = mapOf(id to TombstoneKind.DROPPED))) }

        launch(view(linkTo(id)))
        client()

        awaitText(string(R.string.link_not_found))
        assertTrue(exists(string(R.string.link_not_found_hint)))
    }

    @Test
    fun `a broken link shows link_not_found`() {
        val activity = launch(view("https://app.tomu.foo/share/nonsense"))
        client()

        awaitText(string(R.string.link_not_found))
        assertTrue(activity.get().intent.data == null)

        // The way out, the same as back.
        rule.onNode(hasText(string(R.string.back_to_lists)) and hasClickAction()).performClick()
        await { onboarding() }
    }

    @Test
    fun `a link that arrives while the app runs opens its list`() {
        onboarded()
        val id = storedList()
        val activity = launch(Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN))
        client()
        awaitText(string(R.string.new_list))

        activity.newIntent(view(linkTo(id)))

        await { rule.onAllNodes(hasContentDescription(string(R.string.back_to_lists))).fetchSemanticsNodes().size == 1 }
        rule.onNodeWithText("Theirs").assertExists()
        await { activity.get().intent.data == null }
    }

    @Test
    fun `a rotation before the client is there keeps the link`() {
        val id = storedList()
        val activity = launch(view(linkTo(id)))
        rule.waitForIdle()

        activity.recreate()
        client()

        awaitText("Theirs")
    }

    @Test
    fun `a link screen restored without its link does not wait forever`() {
        val id = newDocId()
        val intent = view(linkTo(id))
        val first = launch(intent)
        rule.waitForIdle()
        // The process dies before the link is stored: the system keeps the saved state and the old intent.
        val saved = Bundle()
        first.saveInstanceState(saved).pause().stop().destroy()

        val second = launch(view(linkTo(id)), saved)
        val tomu = client()

        awaitText(string(R.string.link_not_found))
        assertTrue(inbox(second).pending.value == null)
        assertTrue(tomu.state.value.docStatus[id] == null)
    }

    @Test
    fun `reopening from recents does not bring a removed list back`() {
        val id = storedList()
        val first = launch(view(linkTo(id)))
        val tomu = client()
        awaitText("Theirs")
        runBlocking { tomu.forgetList(id) }
        first.pause().stop().destroy()

        val again = launch(view(linkTo(id)).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))
        rule.waitForIdle()

        assertTrue(inbox(again).pending.value == null)
        assertEquals(DocStatus.REMOVED, tomu.state.value.docStatus[id])
    }

    @Test
    fun `the saved state holds no key`() {
        val id = storedList()
        val activity = launch(view(linkTo(id)))
        rule.waitForIdle()

        fun check(screen: String) {
            val saved = Bundle()
            // As the system does it: the app goes behind another one, and comes back.
            activity.pause().stop().saveInstanceState(saved).restart().resume()
            val text = parcelled(saved)
            // The navigator is in there, so the search below looks at the right thing.
            assertTrue(text.contains("$screen/$id"))
            assertTrue(!text.contains(TEST_KEY))
            assertTrue(!text.contains("app.tomu.foo"))
        }

        check("link")
        client()
        awaitText("Theirs")
        check("list")
    }

    /** Every string in the bundle as it leaves the process, also those inside Compose's own holder. */
    private fun parcelled(saved: Bundle): String {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(saved)
            val bytes = parcel.marshall()
            String(bytes, Charsets.UTF_16LE) + String(bytes, Charsets.ISO_8859_1)
        } finally {
            parcel.recycle()
        }
    }
}
