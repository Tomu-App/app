package foo.tomu.ui.overview

import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawn
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.LabelInfo
import foo.tomu.core.ListInfo
import foo.tomu.core.Tomu
import foo.tomu.core.TomuState
import foo.tomu.core.merge.ListView
import foo.tomu.currentLanguage
import foo.tomu.model.ListGroup
import foo.tomu.model.groupLists
import foo.tomu.model.openCount
import foo.tomu.ui.Screen
import foo.tomu.ui.Ui
import foo.tomu.ui.components.BarIcon
import foo.tomu.ui.components.Board
import foo.tomu.ui.components.Drag
import foo.tomu.ui.components.FloatingAction
import foo.tomu.ui.components.Grip
import foo.tomu.ui.components.LabelTag
import foo.tomu.ui.components.Lifted
import foo.tomu.ui.components.LocalOffline
import foo.tomu.ui.components.MOVE_MS
import foo.tomu.ui.components.OfflineMark
import foo.tomu.ui.components.Sheet
import foo.tomu.ui.components.inOrder
import foo.tomu.ui.components.rowAction
import foo.tomu.ui.list.ListMenu
import foo.tomu.ui.list.MenuPage
import foo.tomu.ui.theme.TomuTheme
import foo.tomu.update.downloadUrl
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import java.util.Locale

/** All lists: those without a folder first, then folders by name. */
@Composable
fun OverviewScreen(ui: Ui, state: TomuState, scroll: LazyListState) {
    var creating by retain { mutableStateOf(false) }
    // The list whose menu is open.
    var menuFor by retain { mutableStateOf<String?>(null) }
    // Whether the rows show grips.
    var ordering by retain { mutableStateOf(false) }
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val locale = remember(context) { Locale.forLanguageTag(currentLanguage(context)) }
    val groups = remember(state.lists, state.folders, locale) { groupLists(state.lists, state.folders, locale) }
    val title = stringResource(R.string.overview_title)

    BackHandler(enabled = ordering) { ordering = false }

    val update = ui.updates?.let { it.hint.collectAsState().value }
    val hinted = update != null
    // A list keeps its first row in place when one is added above it, so a hint that arrives late would be out of sight.
    // Lurking up there is no way to announce anything: a list at the top is told to stay at the top.
    remember(hinted) {
        if (hinted && scroll.firstVisibleItemIndex == 0 && scroll.firstVisibleItemScrollOffset == 0) {
            scroll.requestScrollToItem(0)
        }
        hinted
    }

    // The held group keeps its own order until the drop is saved. A list never leaves its folder by dragging.
    var held by remember { mutableStateOf<Drag<String?>?>(null) }
    val reorder = rememberReorderableLazyListState(scroll) { from, to -> held = held?.over(from.key, to.key) }

    // What the grip calls outlives the composition it was made in, so these read the current state.
    fun grab(listId: String) {
        val group = ui.tomu.groupOf(listId, locale) ?: return
        held = Drag(group.folder?.id, listId, group.lists.map { it.id })
    }

    fun drop() {
        val drag = held ?: return
        if (drag.order == drag.start) {
            held = null
            return
        }
        ui.run {
            try {
                // Lists that went away while this one was held are passed over.
                val live = ui.tomu.state.value.lists.mapTo(HashSet()) { it.id }
                reorderLists(drag.order.filter { it in live })
            } finally {
                if (held === drag) held = null
            }
        }
    }

    fun step(listId: String, by: Int) = ui.run {
        val ids = ui.tomu.groupOf(listId, locale)?.lists?.map { it.id } ?: return@run
        val target = ids.indexOf(listId) + by
        if (target !in ids.indices) return@run
        reorderLists(
            ids.toMutableList().apply {
                remove(listId)
                add(target, listId)
            },
        )
    }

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
                    if (hinted) {
                        item(key = "update") {
                            UpdateHint(
                                onOpen = { ui.run { links.openUri(downloadUrl(currentLanguage(context))) } },
                                onDismiss = { ui.updates?.dismiss() },
                            )
                        }
                    }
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
                        val folderId = group.folder?.id
                        val drag = held?.takeIf { it.group == folderId }
                        val rows = drag?.let { d -> group.lists.inOrder(d.order) { it.id } } ?: group.lists
                        group.folder?.let { folder ->
                            item(key = "folder ${folder.id}") { FolderCaption(folder.name) }
                        }
                        itemsIndexed(rows, key = { _, list -> list.id }) { index, list ->
                            ReorderableItem(
                                reorder,
                                list.id,
                                // One range per folder: the held list only changes places with its own.
                                enabled = held.let { it == null || it.group == folderId },
                                animateItemModifier = Modifier.animateItem(null, tween(MOVE_MS), null),
                            ) { dragging ->
                                Lifted(dragging) {
                                    ListRow(
                                        list,
                                        state.views[list.id],
                                        state.labels,
                                        onOpen = { ui.nav.open(Screen.ListDetail(list.id)) },
                                        onMenu = { menuFor = list.id },
                                        grip = if (ordering) {
                                            Modifier.draggableHandle(
                                                onDragStarted = { grab(list.id) },
                                                onDragStopped = ::drop,
                                            )
                                        } else {
                                            null
                                        },
                                        onMoveUp = if (ordering && index > 0) ({ step(list.id, -1) }) else null,
                                        onMoveDown = if (ordering && index < rows.lastIndex) {
                                            ({ step(list.id, 1) })
                                        } else {
                                            null
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                val corner = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp)
                if (ordering) {
                    FloatingAction(
                        stringResource(R.string.onboarding_done),
                        { ordering = false },
                        corner,
                        R.drawable.ic_check,
                    )
                } else {
                    FloatingAction(stringResource(R.string.new_list), { creating = true }, corner)
                }
            }
        }
    }

    if (creating) NewListDialog(ui, state, onClose = { creating = false })
    menuFor?.let { listId ->
        ListMenu(
            listId,
            state,
            ui,
            MenuPage.MENU,
            onChangeOrder = { ordering = true },
            onClose = { menuFor = null },
            // The overview is where one is already.
            onRemoved = {},
        )
    }
}

/** The group of the overview that `listId` is in now; null when the list is gone. */
private fun Tomu.groupOf(listId: String, locale: Locale): ListGroup? =
    groupLists(state.value.lists, state.value.folders, locale).find { group -> group.lists.any { it.id == listId } }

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

/**
 * One list. Tapping opens it once it has loaded, holding it opens its menu, also while it loads. `grip` is set while
 * the order is being changed; `onMoveUp` and `onMoveDown` are null where there is nowhere to move to.
 */
// `grip` is for the grip alone, not for the row.
@Suppress("ModifierParameter")
@Composable
private fun ListRow(
    list: ListInfo,
    view: ListView?,
    labels: List<LabelInfo>,
    onOpen: () -> Unit,
    onMenu: () -> Unit,
    grip: Modifier?,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
) {
    val colors = TomuTheme.colors
    val actions = listOfNotNull(
        onMoveUp?.let { rowAction(stringResource(R.string.move_up), it) },
        onMoveDown?.let { rowAction(stringResource(R.string.move_down), it) },
    )
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TitleBesideCount(
                Modifier
                    .weight(1f)
                    .combinedClickable(
                        onLongClickLabel = stringResource(R.string.menu_open),
                        onLongClick = onMenu,
                        onClick = { if (view != null) onOpen() },
                    )
                    .semantics { if (actions.isNotEmpty()) customActions = actions }
                    .heightIn(min = 78.dp)
                    .padding(start = 18.dp, end = if (grip == null) 18.dp else 0.dp, top = 8.dp, bottom = 8.dp),
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                },
                count = {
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
                },
            )
            if (grip != null) Grip(stringResource(R.string.list_move, list.title), grip, actions)
        }
        HorizontalDivider(thickness = 1.5.dp, color = colors.perf.copy(alpha = 0.45f))
    }
}

/**
 * The title of a list with its count at the right, centred in the row. Where that would cut a word of the title in
 * two, as large type does, the count goes below the title instead.
 */
@Composable
private fun TitleBesideCount(modifier: Modifier, title: @Composable () -> Unit, count: @Composable () -> Unit) {
    Layout(listOf(title, count), modifier) { (titles, counts), constraints ->
        val side = counts.first().measure(Constraints())
        val beside = constraints.maxWidth - side.width - 18.dp.roundToPx()
        // The smallest width of a text is that of its longest word.
        val fits = titles.first().minIntrinsicWidth(Constraints.Infinity) <= beside
        val width = if (fits) beside else constraints.maxWidth
        val name = titles.first().measure(Constraints(minWidth = width, maxWidth = width))
        val gap = 4.dp.roundToPx()
        val content = if (fits) maxOf(name.height, side.height) else name.height + gap + side.height
        val height = maxOf(content, constraints.minHeight)
        layout(constraints.maxWidth, height) {
            val top = (height - content) / 2
            name.placeRelative(0, if (fits) (height - name.height) / 2 else top)
            side.placeRelative(
                constraints.maxWidth - side.width,
                if (fits) (height - side.height) / 2 else top + name.height + gap,
            )
        }
    }
}
