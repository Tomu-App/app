package foo.tomu.ui.overview

import androidx.activity.compose.ReportDrawn
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.LabelInfo
import foo.tomu.core.ListInfo
import foo.tomu.core.TomuState
import foo.tomu.core.merge.ListView
import foo.tomu.currentLanguage
import foo.tomu.model.groupLists
import foo.tomu.model.openCount
import foo.tomu.ui.Screen
import foo.tomu.ui.Ui
import foo.tomu.ui.components.BarIcon
import foo.tomu.ui.components.Board
import foo.tomu.ui.components.FloatingAction
import foo.tomu.ui.components.LabelTag
import foo.tomu.ui.components.LocalOffline
import foo.tomu.ui.components.OfflineMark
import foo.tomu.ui.components.Sheet
import foo.tomu.ui.theme.TomuTheme
import java.util.Locale

/** All lists: those without a folder first, then folders by name. */
@Composable
fun OverviewScreen(ui: Ui, state: TomuState, scroll: LazyListState) {
    var creating by retain { mutableStateOf(false) }
    val context = LocalContext.current
    val groups = remember(state.lists, state.folders, context) {
        groupLists(state.lists, state.folders, Locale.forLanguageTag(currentLanguage(context)))
    }
    val title = stringResource(R.string.overview_title)

    // The lists are on screen: this is when the start counts as done.
    ReportDrawn()

    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        Board(
            start = {
                Icon(
                    painterResource(R.drawable.ic_logo),
                    stringResource(R.string.app_name),
                    Modifier.padding(start = 12.dp).size(42.dp),
                )
            },
            end = {
                OfflineMark()
                BarIcon(R.drawable.ic_share, stringResource(R.string.labels_share_button)) { ui.nav.open(Screen.Labels) }
                BarIcon(R.drawable.ic_settings, stringResource(R.string.settings_button)) {
                    ui.nav.open(Screen.Settings)
                }
            },
        )
        Sheet(LocalOffline.current) {
            Box(Modifier.fillMaxSize()) {
                val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                LazyColumn(
                    Modifier.fillMaxSize(),
                    state = scroll,
                    // Room to scroll the last row clear of the floating button.
                    contentPadding = PaddingValues(bottom = bottom + 112.dp),
                ) {
                    if (groups.isEmpty()) {
                        item {
                            Text(
                                stringResource(R.string.overview_empty),
                                Modifier.padding(horizontal = 18.dp, vertical = 32.dp),
                                style = TomuTheme.type.rowTitle.copy(fontWeight = FontWeight.Normal),
                            )
                        }
                    }
                    for (group in groups) {
                        group.folder?.let { folder ->
                            item(key = "folder ${folder.id}") { FolderCaption(folder.name) }
                        }
                        items(group.lists, key = { it.id }) { list ->
                            ListRow(list, state.views[list.id], state.labels) {
                                ui.nav.open(Screen.ListDetail(list.id))
                            }
                        }
                    }
                }
                FloatingAction(
                    stringResource(R.string.new_list),
                    { creating = true },
                    Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp),
                )
            }
        }
    }

    if (creating) NewListDialog(ui, state, onClose = { creating = false })
}

@Composable
private fun FolderCaption(name: String) {
    Text(
        name.uppercase(),
        Modifier
            .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 4.dp)
            // Read as written: some screen readers spell out capitals.
            .clearAndSetSemantics {
                text = AnnotatedString(name)
                heading()
            },
        color = TomuTheme.colors.boardText,
        style = TomuTheme.type.labelCaps.copy(fontWeight = FontWeight.Bold),
    )
}

@Composable
private fun ListRow(list: ListInfo, view: ListView?, labels: List<LabelInfo>, onOpen: () -> Unit) {
    val colors = TomuTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            // The long press gets the list menu.
            .combinedClickable(enabled = view != null, onLongClick = {}, onClick = onOpen)
            .heightIn(min = 78.dp)
            .padding(horizontal = 18.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(list.title, style = TomuTheme.type.rowTitle)
            val own = labels.filter { it.id in list.labelIds }
            if (own.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    own.forEach { LabelTag(it) }
                }
            }
        }
        if (view != null) {
            val count = openCount(view)
            val spoken = stringResource(R.string.list_open_count, count)
            Text(
                count.toString(),
                Modifier.clearAndSetSemantics { text = AnnotatedString(spoken) },
                color = if (count == 0) colors.inkSoft else colors.open,
                style = TomuTheme.type.rowCount,
            )
        } else {
            Text(stringResource(R.string.list_loading), color = colors.inkSoft, style = TomuTheme.type.body)
        }
    }
    HorizontalDivider(thickness = 1.5.dp, color = colors.perf.copy(alpha = 0.45f))
}
