// apps/web/src/routes/list/[id]/share/+page.svelte.
package foo.tomu.ui.share

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import foo.tomu.R
import foo.tomu.core.TomuState
import foo.tomu.core.sync.DocStatus
import foo.tomu.ui.Ui
import foo.tomu.ui.components.Page
import foo.tomu.ui.components.PageNote
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** The link to one list. It follows the list: deleted or removed elsewhere, the link goes and the screen says why. */
@Composable
fun ListShareScreen(id: String, state: TomuState, ui: Ui) {
    val view = state.views[id]
    val status = state.docStatus[id] ?: DocStatus.MISSING
    val there = status == DocStatus.LIST && view != null
    // The link holds the key: remembered only, never saved.
    var link by remember(id) { mutableStateOf<String?>(null) }
    LaunchedEffect(id, there) {
        link = if (there) {
            try {
                ui.tomu.shareList(id)
            } catch (_: Exception) {
                // Gone between the snapshot and the call: the next snapshot says so.
                currentCoroutineContext().ensureActive()
                null
            }
        } else {
            null
        }
    }

    Page(view?.title ?: stringResource(R.string.share_title), ui) {
        val shown = link
        when {
            there && shown != null -> ShareView(shown, view.title, stringResource(R.string.share_explain))
            status == DocStatus.LOADING || there -> PageNote(stringResource(R.string.list_loading))
            status == DocStatus.GONE -> PageNote(stringResource(R.string.list_gone))
            status == DocStatus.REMOVED -> PageNote(stringResource(R.string.list_removed))
            else -> PageNote(stringResource(R.string.list_missing))
        }
    }
}
