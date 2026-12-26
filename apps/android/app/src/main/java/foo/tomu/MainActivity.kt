package foo.tomu

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import foo.tomu.ui.BackupFlow
import foo.tomu.ui.TomuApp

class MainActivity : AppCompatActivity() {
    private val app get() = application as TomuApplication
    private val links by viewModels<LinkInbox>()
    private val backup by viewModels<BackupFlow>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The blue board lies behind the status bar, so its icons are light in both schemes.
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
        receive(intent, restored = savedInstanceState != null)
        // The intent holds no link any more once it is stored.
        setContent { TomuApp(app.tomu, app.pending, app.binUndo, app.scope, links, backup, app.updates) { intent.data = null } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receive(intent, restored = false)
    }

    private fun receive(intent: Intent, restored: Boolean) {
        linkOf(intent, restored)?.let { links.pending.value = it }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Closing the app inside the undo window deletes nothing.
        if (isFinishing) app.pending.undo()
    }
}
