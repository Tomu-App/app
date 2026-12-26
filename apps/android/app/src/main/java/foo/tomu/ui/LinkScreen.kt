// apps/web/src/routes/share/[id]/+page.svelte.
package foo.tomu.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.TomuState
import foo.tomu.core.sync.DocStatus
import foo.tomu.ui.components.BarIcon
import foo.tomu.ui.components.Board
import foo.tomu.ui.components.GhostButton
import foo.tomu.ui.components.LocalOffline
import foo.tomu.ui.components.OfflineMark
import foo.tomu.ui.components.Sheet
import foo.tomu.ui.theme.TomuTheme

/**
 * A share link on its way: the document decides where to go. A list opens, a label leads to the overview. `opening`
 * while the link is not stored yet.
 */
@Composable
fun LinkScreen(docId: String, opening: Boolean, state: TomuState, ui: Ui) {
    // Until the link is stored, what is known about the document says nothing: it may be about to come back. A screen
    // restored after the process died has no link any more and goes by the document alone.
    val status = if (opening) DocStatus.LOADING else state.docStatus[docId] ?: DocStatus.MISSING
    LaunchedEffect(status) {
        // Left already: the screen stays composed while it slides out, and must not lead anywhere then.
        if (ui.nav.current != Screen.Link(docId)) return@LaunchedEffect
        when (status) {
            DocStatus.LIST -> ui.nav.replace(Screen.ListDetail(docId))
            DocStatus.LABEL -> ui.nav.home()
            else -> {}
        }
    }

    val notFound = status == DocStatus.MISSING || status == DocStatus.GONE || status == DocStatus.REMOVED
    val title = stringResource(if (notFound) R.string.link_not_found else R.string.menu_title)

    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        Board(
            start = { BarIcon(R.drawable.ic_back, stringResource(R.string.back_to_lists)) { ui.nav.home() } },
            end = { OfflineMark() },
        )
        Sheet(LocalOffline.current) {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                    .padding(horizontal = 18.dp, vertical = 32.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                if (notFound) {
                    Text(title, Modifier.semantics { heading() }, style = TomuTheme.type.item)
                    Text(stringResource(R.string.link_not_found_hint), style = TomuTheme.type.body)
                    GhostButton(stringResource(R.string.back_to_lists), { ui.nav.home() })
                } else {
                    val note = if (LocalOffline.current) R.string.list_waiting_offline else R.string.list_loading
                    Text(stringResource(note), style = TomuTheme.type.item)
                }
            }
        }
    }
}
