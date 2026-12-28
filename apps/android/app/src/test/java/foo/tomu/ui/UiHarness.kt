package foo.tomu.ui

import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import foo.tomu.core.FakeTransport
import foo.tomu.core.MemoryStore
import foo.tomu.core.Tomu
import foo.tomu.model.BinUndo
import foo.tomu.model.PendingDeletes
import foo.tomu.update.UpdateCheck
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.robolectric.Shadows.shadowOf

/**
 * Waits for what runs on the main thread, which Robolectric only works off when told to.
 *
 * Idling the looper should be enough, but Compose (1.13) tells its recomposer about changed state in a message to that
 * looper, and thinks one is still under way when Robolectric has thrown it out between two tests. It then waits for
 * its mail forever, mostly on slow machines. So the news is delivered by hand here.
 */
fun ComposeTestRule.awaitMain(timeoutMillis: Long = 1_000, condition: () -> Boolean) = waitUntil(timeoutMillis) {
    shadowOf(Looper.getMainLooper()).idle()
    Snapshot.sendApplyNotifications()
    condition()
}

/** The shell on a client of its own: nothing stored unless the test says so, never connected. */
class UiHarness(
    private val rule: ComposeContentTestRule,
    store: MemoryStore = MemoryStore(),
    backup: BackupFlow = BackupFlow(),
    updates: UpdateCheck? = null,
) {
    val scope = MainScope()
    val tomu: Tomu = runBlocking { Tomu.start(store, FakeTransport(), "https://api.test") }
    val ui = Ui(tomu, Navigator(), PendingDeletes(scope), BinUndo(scope) { tomu.restoreList(it) }, scope, backup, updates)

    fun show(screen: Screen, viewSize: Int = 18) {
        runBlocking { tomu.setViewSize(viewSize) }
        if (screen != Screen.Overview) ui.nav.open(screen)
        rule.setContent {
            Shell(ui)
            BackupHost(ui)
        }
    }

    fun await(condition: () -> Boolean) = rule.awaitMain(condition = condition)

    fun close() {
        scope.cancel()
        runBlocking { tomu.stop() }
    }
}
