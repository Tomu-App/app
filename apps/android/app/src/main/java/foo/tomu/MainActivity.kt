package foo.tomu

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import foo.tomu.core.TomuState
import foo.tomu.ui.theme.TomuTheme

// Only shows that the client runs; the screens replace this in the next stage.
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val tomu = (application as TomuApplication).tomu
        setContent {
            TomuTheme {
                val state by produceState<TomuState?>(null) { tomu.await().state.collect { value = it } }
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    Column(modifier = Modifier.padding(innerPadding)) {
                        state?.let {
                            Text("Sync: ${it.status.name.lowercase()}")
                            Text("Lists: ${it.lists.size}")
                        }
                    }
                }
            }
        }
    }
}
