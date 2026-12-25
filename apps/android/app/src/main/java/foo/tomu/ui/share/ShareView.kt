// apps/web/src/lib/app/components/ShareView.svelte, and the frame of the three share screens.
package foo.tomu.ui.share

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.PersistableBundle
import androidx.annotation.StringRes
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import foo.tomu.R
import foo.tomu.ui.Ui
import foo.tomu.ui.components.BarIcon
import foo.tomu.ui.components.Board
import foo.tomu.ui.components.GhostButton
import foo.tomu.ui.components.LocalOffline
import foo.tomu.ui.components.OfflineMark
import foo.tomu.ui.components.Sheet
import foo.tomu.ui.components.SolidButton
import foo.tomu.ui.theme.TomuTheme
import kotlinx.coroutines.delay

/** How long "Copied" stays. */
private const val COPIED_MS = 3_000L

/** A link to hand on: as a QR code, as text, to the clipboard or through Android's share sheet. */
@Composable
fun ShareView(link: String, title: String, explain: String) {
    val context = LocalContext.current
    // Counts the copies, so that a second one keeps the note up for the full time; 0 while there is none.
    var copies by remember(link) { mutableIntStateOf(0) }
    LaunchedEffect(copies) {
        if (copies == 0) return@LaunchedEffect
        delay(COPIED_MS)
        copies = 0
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Column {
            ShareTitle(title)
            Explain(explain)
        }
        QrImage(link, Modifier.align(Alignment.CenterHorizontally))
        SelectionContainer {
            Text(
                link,
                Modifier
                    .fillMaxWidth()
                    .border(3.dp, TomuTheme.colors.ink, RoundedCornerShape(6.dp))
                    .padding(12.dp),
                style = TomuTheme.type.body,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SolidButton(stringResource(R.string.share_copy), { if (copy(context, link)) copies++ })
                GhostButton(stringResource(R.string.share_native), { send(context, link, title) })
            }
            // Always there, so that a screen reader hears the text appear.
            Text(
                if (copies > 0) stringResource(R.string.share_copied) else "",
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold),
            )
        }
    }
}

/** False when the clipboard refuses; the link stays on screen to select by hand. */
private fun copy(context: Context, link: String): Boolean {
    val clip = ClipData.newPlainText(context.getString(R.string.app_name), link)
    // The link holds the key: Android 13 and newer then hide it in the clipboard preview. The name of the constant
    // is `ClipDescription.EXTRA_IS_SENSITIVE`, which older versions do not have.
    clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    return try {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
        true
    } catch (_: RuntimeException) {
        false
    }
}

private fun send(context: Context, link: String, title: String) {
    val intent = Intent(Intent.ACTION_SEND)
        .setType(ClipDescription.MIMETYPE_TEXT_PLAIN)
        .putExtra(Intent.EXTRA_TEXT, link)
        .putExtra(Intent.EXTRA_TITLE, title)
    context.startActivity(Intent.createChooser(intent, null))
}

/**
 * A screen of the sharing part: the bar with the way back, and below it what scrolls. `pane` names the screen for
 * screen readers.
 */
@Composable
internal fun SharePage(
    pane: String,
    ui: Ui,
    @StringRes back: Int = R.string.menu_back,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().semantics { paneTitle = pane }) {
        Board(
            start = { BarIcon(R.drawable.ic_back, stringResource(back)) { ui.nav.back() } },
            end = { OfflineMark() },
        )
        Sheet(LocalOffline.current) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    // Before the scrolling, so that what scrolls ends above the keyboard: the window does not shrink.
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 20.dp),
                content = content,
            )
        }
    }
}

@Composable
internal fun ShareTitle(text: String) {
    Text(text, Modifier.padding(bottom = 12.dp).semantics { heading() }, style = TomuTheme.type.title)
}

@Composable
internal fun Explain(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = TomuTheme.type.button.copy(fontWeight = FontWeight.Normal, lineHeight = 1.4.em))
}

/** Said instead of what cannot be shown. */
@Composable
internal fun ShareNote(text: String) {
    Text(text, Modifier.padding(vertical = 12.dp), style = TomuTheme.type.item)
}
