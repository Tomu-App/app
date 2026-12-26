package foo.tomu.ui

import android.os.Looper
import androidx.compose.ui.test.junit4.ComposeContentTestRule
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

    fun show(screen: Screen, largeView: Boolean = false) {
        runBlocking { tomu.setLargeView(largeView) }
        if (screen != Screen.Overview) ui.nav.open(screen)
        rule.setContent {
            Shell(ui)
            BackupHost(ui)
        }
    }

    /** Changes run on the main thread, which Robolectric only works off when told to. */
    fun await(condition: () -> Boolean) = rule.waitUntil {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    fun close() {
        scope.cancel()
        runBlocking { tomu.stop() }
    }
}
