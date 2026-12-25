package foo.tomu

import android.graphics.Color
import android.os.Bundle
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import foo.tomu.ui.TomuApp

class MainActivity : AppCompatActivity() {
    private val app get() = application as TomuApplication

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The blue board lies behind the status bar, so its icons are light in both schemes.
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
        setContent { TomuApp(app.tomu, app.pending, app.binUndo, app.scope) }
    }

    override fun onDestroy() {
        super.onDestroy()
        // Closing the app inside the undo window deletes nothing.
        if (isFinishing) app.pending.undo()
    }
}
