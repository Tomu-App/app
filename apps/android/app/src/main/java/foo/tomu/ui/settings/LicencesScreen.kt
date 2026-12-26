// No web counterpart: what the app is built from, and on which terms.
package foo.tomu.ui.settings

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.ui.Ui
import foo.tomu.ui.components.Page
import foo.tomu.ui.components.PageTitle
import foo.tomu.ui.theme.TomuTheme

/** Files in assets/licences: the list of the libraries with their licences, then those of the two fonts. */
private val FILES = listOf("libraries.txt", "archivo-OFL.txt", "atkinson-OFL.txt")

@Composable
fun LicencesScreen(ui: Ui) {
    val context = LocalContext.current
    val paragraphs = remember(context) {
        FILES.flatMap { file ->
            context.assets.open("licences/$file").bufferedReader().use { it.readText() }
                // A checkout on Windows may have changed the line ends.
                .replace("\r\n", "\n")
                .split("\n\n")
                .filter { it.isNotBlank() }
        }
    }
    val title = stringResource(R.string.settings_licences)

    Page(title, ui) {
        PageTitle(title)
        paragraphs.forEach { Text(it.trim('\n'), Modifier.padding(bottom = 16.dp), style = TomuTheme.type.body) }
    }
}
