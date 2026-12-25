package foo.tomu

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import foo.tomu.core.TomuState
import foo.tomu.ui.theme.TomuTheme

// Only shows that the client runs; the screens replace this in the next stage.
class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val tomu = (application as TomuApplication).tomu
        setContent {
            TomuTheme {
                var failed by remember { mutableStateOf(false) }
                val state by produceState<TomuState?>(null) {
                    val client = tomu.await()
                    if (client == null) failed = true else client.state.collect { value = it }
                }
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    Column(modifier = Modifier.padding(innerPadding)) {
                        if (failed) Text(stringResource(R.string.start_failed))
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
