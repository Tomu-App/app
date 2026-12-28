// apps/web/src/routes/list/[id]/+page.svelte.
package foo.tomu.ui.list

import android.content.Context
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import foo.tomu.R
import foo.tomu.core.LabelInfo
import foo.tomu.core.ListInfo
import foo.tomu.core.Tomu
import foo.tomu.core.TomuState
import foo.tomu.core.merge.ListItem
import foo.tomu.core.merge.ListView
import foo.tomu.core.sync.DocStatus
import foo.tomu.model.FreshItems
import foo.tomu.model.neighbours
import foo.tomu.ui.Screen
import foo.tomu.ui.Ui
import foo.tomu.ui.components.BarIcon
import foo.tomu.ui.components.Board
import foo.tomu.ui.components.Drag
import foo.tomu.ui.components.GhostButton
import foo.tomu.ui.components.LabelTag
import foo.tomu.ui.components.Lifted
import foo.tomu.ui.components.LocalOffline
import foo.tomu.ui.components.MOVE_MS
import foo.tomu.ui.components.OfflineMark
import foo.tomu.ui.components.Sheet
import foo.tomu.ui.components.inOrder
import foo.tomu.ui.theme.TomuTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** How long an entry from elsewhere is marked new. */
private const val FRESH_MS = 10_000L

private const val TEAR_MS = 450

private const val HINTS = "hints"
private const val HINT_HOLD_SEEN = "hint_hold_seen"

/** The web's `cubicIn`. */
private val CubicIn = Easing { it * it * it }

/** Three entry rows: with less room below it, the header scrolls with the entries. */
private val MIN_ENTRY_ROOM = 168.dp

private typealias MoveSpec = FiniteAnimationSpec<IntOffset>

private val HeaderPlace = Saver<Array<Boolean?>, Boolean>(save = { it[0] }, restore = { arrayOf(it) })

/** The ticked entries on their way out. `progress` runs from 0 to 1. */
private class Tear(val ids: Set<String>) {
    val progress = Animatable(0f)
}

/** The entries of one zone, open or ticked, that are not waiting to be deleted. */
private class Zone(val checked: Boolean, val ids: List<String>)

/** The hint that holding an entry edits it. It is shown until a sheet opens or the list it showed on is left. */
private class HoldHint(context: Context) {
    private val prefs = context.getSharedPreferences(HINTS, Context.MODE_PRIVATE)
    var seen by mutableStateOf(prefs.getBoolean(HINT_HOLD_SEEN, false))
        private set

    /** Set once the hint was on screen here. */
    var shown = false

    fun end() {
        prefs.edit { putBoolean(HINT_HOLD_SEEN, true) }
        seen = true
    }
}

/** One list. The caller keeps its state apart by `id`. */
@Composable
fun ListScreen(id: String, state: TomuState, ui: Ui) {
    val view = state.views[id]
    val status = state.docStatus[id] ?: DocStatus.MISSING
    val info = state.lists.find { it.id == id } ?: state.bin.find { it.id == id }
    // A binned list is only looked at: it can be restored, nothing else.
    val binned = info?.binUntil != null

    // A list deleted or removed elsewhere takes its waiting undo with it.
    LaunchedEffect(status) {
        if (status == DocStatus.GONE || status == DocStatus.REMOVED) ui.pending.drop(id)
    }

    val context = LocalContext.current
    val hint = remember(id) { HoldHint(context) }
    DisposableEffect(id) {
        // Also disposed when the screen is only recreated, which does not leave the list.
        onDispose { if (hint.shown && ui.nav.current != Screen.ListDetail(id)) hint.end() }
    }

    val title = view?.title ?: stringResource(R.string.menu_title)
    // The page the menu opened on; null while it is closed.
    var menu by retain { mutableStateOf<MenuPage?>(null) }

    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        Board(
            start = { BarIcon(R.drawable.ic_back, stringResource(R.string.back_to_lists)) { ui.nav.back() } },
            end = {
                OfflineMark()
                if (info != null && !binned) {
                    BarIcon(R.drawable.ic_share, stringResource(R.string.menu_share)) {
                        ui.nav.open(Screen.ListShare(id))
                    }
                    BarIcon(R.drawable.ic_menu, stringResource(R.string.menu_open)) { menu = MenuPage.MENU }
                }
            },
        )
        Sheet(LocalOffline.current) {
            if (view != null && info != null) {
                val labels = state.labels.filter { it.id in info.labelIds }
                Content(info, view, labels, hint, ui) { menu = MenuPage.RENAME }
            } else {
                Missing(status, ui)
            }
        }
    }

    menu?.let { page ->
        ListMenu(id, state, ui, page, onChangeOrder = null, onClose = { menu = null }, onRemoved = { ui.nav.home() })
    }
}

/** Instead of a list that is not here: it is still loading, or it is gone. */
@Composable
private fun ColumnScope.Missing(status: DocStatus, ui: Ui) {
    val loading = status == DocStatus.LOADING
    val note = when {
        loading && LocalOffline.current -> R.string.list_waiting_offline
        loading -> R.string.list_loading
        status == DocStatus.GONE -> R.string.list_gone
        status == DocStatus.REMOVED -> R.string.list_removed
        else -> R.string.list_missing
    }
    Column(
        Modifier
            .weight(1f)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .padding(horizontal = 18.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(32.dp),
    ) {
        Text(stringResource(note), style = TomuTheme.type.item)
        if (!loading) GhostButton(stringResource(R.string.back_to_lists), { ui.nav.home() })
    }
}

/** The list itself: header, entries and, unless it is binned, the add field below them. */
@Composable
private fun ColumnScope.Content(
    info: ListInfo,
    view: ListView,
    labels: List<LabelInfo>,
    hint: HoldHint,
    ui: Ui,
    onRename: () -> Unit,
) {
    val id = info.id
    val binned = info.binUntil != null

    // One marker per opened list. It tells nobody when its marks change: `marksChanged` asks again.
    val fresh = remember { FreshItems(FRESH_MS, SystemClock::uptimeMillis) }
    var marksChanged by remember { mutableIntStateOf(0) }
    val marked = remember(view, marksChanged) {
        val ids = view.items.map { it.id }
        fresh.see(ids)
        ids.filterTo(HashSet()) { fresh.isFresh(it) }
    }
    for (itemId in marked) {
        key(itemId) {
            LaunchedEffect(Unit) {
                delay(FRESH_MS)
                marksChanged++
            }
        }
    }

    // Entries waiting for their undo window are not shown, except while they tear off.
    val hidden by ui.pending.hidden.collectAsState()
    val gone = hidden[id].orEmpty()
    var tear by remember { mutableStateOf<Tear?>(null) }
    tear?.let { running ->
        LaunchedEffect(running) {
            running.progress.animateTo(1f, tween(TEAR_MS, easing = CubicIn))
            tear = null
        }
    }
    val torn = tear?.ids.orEmpty()
    // The held zone keeps its own order until the drop is saved; removals and new entries still show.
    var held by remember { mutableStateOf<Drag<Boolean>?>(null) }
    fun inHeldOrder(zone: List<ListItem>, checked: Boolean): List<ListItem> {
        val drag = held?.takeIf { it.group == checked } ?: return zone
        return zone.inOrder(drag.order) { it.id }
    }
    val open = inHeldOrder(view.items.filter { !it.checked && it.id !in gone }, checked = false)
    val done = inHeldOrder(view.items.filter { it.checked && (it.id !in gone || it.id in torn) }, checked = true)
    val doneLeft = done.count { it.id !in gone }
    // Undo puts an entry back where it was, also in the middle of the animation.
    fun leaving(tornOff: Boolean): Modifier {
        val running = tear
        return if (running == null || !tornOff) {
            Modifier
        } else {
            Modifier.graphicsLayer {
                val t = running.progress.value
                translationY = t * 45.dp.toPx()
                rotationZ = t * 3f
                alpha = 1f - t
                transformOrigin = TransformOrigin(0f, 0f)
            }
        }
    }

    fun tearOff() {
        val ids = done.map { it.id }.filter { it !in gone }
        if (ids.isEmpty()) return
        tear = Tear(ids.toSet())
        tearOffLater(ui, id, ids)
    }

    val listState = rememberLazyListState()
    // Whether the header was a row of the list when it was last composed; null before that.
    // Saved like the place in the list, which counts the header's row: the window may have another height after a rotation.
    val headerInList = rememberSaveable(saver = HeaderPlace) { arrayOf(null) }
    val reorder = rememberReorderableLazyListState(listState) { from, to -> held = held?.over(from.key, to.key) }

    // What the grip calls outlives the composition it was made in, so these read the current state.
    fun grab(itemId: String) {
        val zone = zoneOf(ui, id, itemId) ?: return
        held = Drag(zone.checked, itemId, zone.ids)
    }

    fun drop() {
        val drag = held ?: return
        if (drag.order == drag.start) {
            held = null
            return
        }
        ui.run {
            try {
                // Deleted, ticked or unticked elsewhere while it was held: there is nothing left to place.
                val zone = zoneOf(ui, id, drag.moved)
                if (zone?.checked == drag.group) place(id, drag.moved, drag.order, zone)
            } finally {
                if (held === drag) held = null
            }
        }
    }

    fun step(itemId: String, by: Int) = ui.run {
        val zone = zoneOf(ui, id, itemId) ?: return@run
        val target = zone.ids.indexOf(itemId) + by
        if (target !in zone.ids.indices) return@run
        val order = zone.ids.toMutableList().apply {
            remove(itemId)
            add(target, itemId)
        }
        place(id, itemId, order, zone)
    }

    val focus = LocalFocusManager.current
    val inputMode = LocalInputModeManager.current
    // The entry whose sheet is open.
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val edited = view.items.find { it.id == editing }
    // Deleted elsewhere: the sheet goes with it.
    if (editing != null && edited == null) SideEffect { editing = null }

    val hinting = !hint.seen && !binned && (open.isNotEmpty() || done.isNotEmpty())
    if (hinting) SideEffect { hint.shown = true }

    // A lazy list follows its first visible row by key. When that row is ticked or unticked and moves away, the
    // scroll position has to stay.
    val before = remember { arrayOf(view) }
    SideEffect {
        val first = listState.layoutInfo.visibleItemsInfo
            .firstOrNull { it.index == listState.firstVisibleItemIndex }?.key
        val was = before[0].items.find { it.id == first }?.checked
        val now = view.items.find { it.id == first }?.checked
        if (was != null && now != null && was != now) {
            listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }
        before[0] = view
    }

    // The entry just added here, until it has been brought into view: the field is below the list, so a new entry
    // can land out of sight.
    var added by remember { mutableStateOf<String?>(null) }
    // Outside the effect: a touch cancels the scroll, and the effect must be done with the entry by then.
    val scrolls = rememberCoroutineScope()
    val addedAt = open.indexOfFirst { it.id == added }
    LaunchedEffect(added, addedAt) {
        if (addedAt < 0) return@LaunchedEffect
        // The list is laid out with the new entry from the next frame on.
        withFrameNanos {}
        val layout = listState.layoutInfo
        val shows = layout.visibleItemsInfo.any {
            it.key == added && it.offset >= layout.viewportStartOffset &&
                it.offset + it.size <= layout.viewportEndOffset
        }
        // After the row at the top of the list, and the header where it is one.
        val above = if (headerInList[0] == true) 2 else 1
        if (!shows) scrolls.launch { listState.animateScrollToItem(addedAt + above) }
        added = null
    }

    val row: @Composable LazyItemScope.(ListItem, Int, Int, MoveSpec?) -> Unit = { item, index, count, move ->
        ReorderableItem(
            reorder,
            item.id,
            modifier = leaving(item.id in gone),
            // One range per zone: the held entry only changes places with its own.
            enabled = held.let { it == null || it.group == item.checked },
            animateItemModifier = Modifier.animateItem(null, move, null),
        ) { dragging ->
            Lifted(dragging) {
                ItemRow(
                    item,
                    fresh = item.id in marked,
                    onToggle = { ui.run { setChecked(id, item.id, !item.checked) } },
                    onEdit = {
                        hint.end()
                        // The add field keeps its focus when only its keyboard is closed, and would bring the keyboard
                        // back once the sheet is gone. With keys the focus is on the row, where it has to return to.
                        if (inputMode.inputMode == InputMode.Touch) focus.clearFocus()
                        editing = item.id
                    },
                    dragHandle = if (binned) {
                        Modifier
                    } else {
                        Modifier.draggableHandle(onDragStarted = { grab(item.id) }, onDragStopped = ::drop)
                    },
                    enabled = !binned,
                    onMoveUp = if (index > 0) ({ step(item.id, -1) }) else null,
                    onMoveDown = if (index < count - 1) ({ step(item.id, 1) }) else null,
                )
            }
        }
    }

    BoxWithConstraints(
        Modifier.weight(1f).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
    ) {
        // A long draft takes at most this much; further it scrolls inside the field.
        val fieldHeight = (maxHeight * 0.4f).coerceIn(88.dp, 180.dp)
        Column(Modifier.fillMaxSize()) {
            UnderHeader(
                Modifier.weight(1f),
                header = {
                    Header(view.title, open.size, labels, binned, onRename) { ui.run { restoreList(id) } }
                },
            ) { header, headerHeight ->
                val move = moveUnderHeader(listState, headerInList, header != null, headerHeight)
                LazyColumn(Modifier.fillMaxSize(), listState, PaddingValues(bottom = 12.dp)) {
                    // A row of its own: a row that is there already would show its new content one frame late.
                    if (header != null) item(key = "header") { header() }
                    // Always there, so that the first entry is not the row the list holds on to at the top.
                    item(key = "top") {
                        Column {
                            Spacer(Modifier.height(8.dp))
                            if (hinting) Hint()
                        }
                    }
                    itemsIndexed(open, key = { _, item -> item.id }) { index, item -> row(item, index, open.size, move) }
                    if (done.isNotEmpty()) {
                        item(key = "tear") {
                            Box(Modifier.animateItem(null, move, null).then(leaving(doneLeft == 0))) {
                                TearLine(done.size)
                            }
                        }
                        itemsIndexed(done, key = { _, item -> item.id }) { index, item -> row(item, index, done.size, move) }
                    }
                    if (doneLeft > 0 && !binned) {
                        item(key = "tearOff") {
                            GhostButton(
                                stringResource(R.string.tear_off),
                                ::tearOff,
                                modifier = Modifier
                                    .animateItem(null, move, null)
                                    .fillMaxWidth()
                                    .padding(start = 18.dp, end = 18.dp, top = 16.dp),
                            )
                        }
                    }
                }
            }
            if (!binned) {
                AddField(id, ui, fieldHeight) { entry ->
                    fresh.own(listOf(entry))
                    marksChanged++
                    added = entry
                }
            }
        }
    }

    if (edited != null && !binned) {
        key(edited.id) { ItemSheet(id, edited, ui) { editing = null } }
    }
}

/** The zone of `itemId` as it is now; null when the entry is gone. */
private fun zoneOf(ui: Ui, listId: String, itemId: String): Zone? {
    val items = ui.tomu.state.value.views[listId]?.items.orEmpty()
    val checked = items.find { it.id == itemId }?.checked ?: return null
    val hidden = ui.pending.hidden.value[listId].orEmpty()
    return Zone(checked, items.filter { it.checked == checked && it.id !in hidden }.map { it.id })
}

/** Saves `itemId` between its neighbours in `order`. What has left the zone meanwhile is passed over. */
private suspend fun Tomu.place(listId: String, itemId: String, order: List<String>, zone: Zone) {
    val live = zone.ids.toHashSet()
    val (prev, next) = neighbours(order.filter { it in live }, itemId)
    if (prev != null || next != null) moveItem(listId, itemId, prev, next)
}

/**
 * Deletes the ticked entries once the undo window has passed. Only what is still ticked then goes: an entry that
 * someone unticked in the meantime stays. Outlives the screen, so it takes nothing from it.
 */
private fun tearOffLater(ui: Ui, listId: String, ids: List<String>) {
    val tomu: Tomu = ui.tomu
    ui.pending.schedule(listId, ids) { waiting ->
        for (itemId in waiting) {
            val items = tomu.state.value.views[listId]?.items.orEmpty()
            if (items.any { it.id == itemId && it.checked }) tomu.deleteItem(listId, itemId)
        }
    }
}

/** Said once, above the first entries. */
@Composable
private fun Hint() {
    Text(
        stringResource(R.string.hint_hold),
        Modifier.padding(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 8.dp),
        color = TomuTheme.colors.inkSoft,
        style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold),
    )
}

/**
 * `header` above `entries`, where it stays put. In a window too short for that (large view, large font) `entries`
 * gets the header instead and scrolls it along. `height` is that of the header in pixels.
 */
@Composable
private fun UnderHeader(
    modifier: Modifier,
    header: @Composable () -> Unit,
    entries: @Composable (header: (@Composable () -> Unit)?, height: Int) -> Unit,
) {
    SubcomposeLayout(modifier) { constraints ->
        // Measured only, never placed.
        val height = subcompose("measure") { Box(Modifier.clearAndSetSemantics {}) { header() } }
            .first()
            .measure(Constraints(maxWidth = constraints.maxWidth))
            .height
        val scrolls = constraints.maxHeight - height < MIN_ENTRY_ROOM.roundToPx()
        val body = subcompose("body") {
            Column(Modifier.fillMaxSize()) {
                if (!scrolls) header()
                Box(Modifier.weight(1f)) { entries(header.takeIf { scrolls }, height) }
            }
        }.first().measure(constraints)
        layout(body.width, body.height) { body.place(0, 0) }
    }
}

/**
 * How the rows of `list` move to a new place, and what keeps them where they are on the display when the header goes
 * into the list or comes out of it, as the keyboard opens or closes.
 */
@Composable
private fun moveUnderHeader(
    list: LazyListState,
    before: Array<Boolean?>,
    headerInList: Boolean,
    headerHeight: Int,
): MoveSpec? {
    val fresh = remember { booleanArrayOf(true) }
    SideEffect {
        val was = before[0]
        before[0] = headerInList
        // On a new screen (rotated) nothing has a place on the display to keep, only one in the list.
        val moved = if (fresh[0]) 0 else headerHeight
        fresh[0] = false
        if (was == null || was == headerInList) return@SideEffect
        // The header is one row more or less, and the top edge of the list moves by its height.
        val first = list.firstVisibleItemIndex
        val offset = list.firstVisibleItemScrollOffset
        when {
            headerInList -> list.requestScrollToItem(first + 1, offset - moved)
            first > 0 -> list.requestScrollToItem(first - 1, offset + moved)
            // The header itself was the first row: what is scrolled away of it is scrolled away below it now.
            else -> list.requestScrollToItem(0, offset)
        }
    }
    // Always passing the tween to `animateItem` is the obvious way, but it (Compose 1.13) only knows places relative
    // to the list. The list grows up by the header, so rows that stood still were sent up and slid back down: a
    // little bow to the keyboard, on every opening. Hence no animation in the frame of the switch.
    var settled by remember { mutableStateOf(headerInList) }
    LaunchedEffect(headerInList) {
        withFrameNanos {}
        settled = headerInList
    }
    return if (settled == headerInList) tween(MOVE_MS) else null
}

/** Labels, title and open count, closed by the rule. */
@Composable
private fun Header(
    title: String,
    count: Int,
    labels: List<LabelInfo>,
    binned: Boolean,
    onRename: () -> Unit,
    onRestore: () -> Unit,
) {
    val colors = TomuTheme.colors
    Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 14.dp)) {
        if (binned) {
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp)
                    .border(3.dp, colors.ink, RoundedCornerShape(6.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.list_binned), style = TomuTheme.type.button)
                GhostButton(stringResource(R.string.bin_restore), onRestore)
            }
        }
        if (labels.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                labels.forEach { LabelTag(it, plain = true) }
            }
        }
        TitleAndCount(title, count, onRename.takeUnless { binned })
        HorizontalDivider(Modifier.padding(top = 12.dp), thickness = 4.dp, color = colors.ink)
    }
}

/**
 * Title at the left, the count of open entries at the right; where that would squeeze the title, the count goes above.
 * Tapping the title renames; `onRename` is null where that is not possible.
 */
@Composable
private fun TitleAndCount(title: String, count: Int, onRename: (() -> Unit)?) {
    val number = count.toString()
    val label = stringResource(R.string.open_label)
    // The box of each line is as high as its line height, so "open" follows the figures closely.
    val countStyle = TomuTheme.type.count.copy(
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    )
    val labelStyle = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    val rename = stringResource(R.string.rename_list_named, title)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // The web's 10rem for the title, in relation to the type, which grows with the system font size.
        val narrow = with(LocalDensity.current) {
            val column = maxOf(
                measurer.measure(number, countStyle).size.width,
                measurer.measure(label, labelStyle).size.width,
            )
            maxWidth - column.toDp() - 16.dp < 18.sp.toDp() * 10
        }
        val name = @Composable { modifier: Modifier ->
            Text(
                title,
                modifier
                    .then(if (onRename == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onRename))
                    .semantics {
                        heading()
                        if (onRename != null) contentDescription = rename
                    },
                style = TomuTheme.type.title.copy(lineBreak = LineBreak.Paragraph),
            )
        }
        val open = @Composable { modifier: Modifier, align: Alignment.Horizontal ->
            Column(modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = align) {
                Text(number, color = TomuTheme.colors.open, style = countStyle)
                Text(label, color = TomuTheme.colors.open, style = labelStyle)
            }
        }
        if (narrow) {
            Column {
                open(Modifier, Alignment.Start)
                name(Modifier)
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                name(Modifier.weight(1f).align(Alignment.Bottom))
                // A long title grows downwards; the count stays at the top, in view.
                open(Modifier.align(if (title.length > 24) Alignment.Top else Alignment.Bottom), Alignment.End)
            }
        }
    }
}

/** The perforation between open and ticked entries, with how many are done set into it at the right. */
@Composable
private fun TearLine(done: Int) {
    val colors = TomuTheme.colors
    Box(
        Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Canvas(Modifier.matchParentSize()) {
            val width = 3.dp.toPx()
            drawLine(
                colors.perf,
                Offset(0f, center.y),
                Offset(size.width, center.y),
                width,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(3 * width, 2 * width)),
            )
        }
        Text(
            stringResource(R.string.done_count, done),
            Modifier.padding(end = 18.dp).background(colors.sheet).padding(horizontal = 8.dp),
            color = colors.inkSoft,
            style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold),
        )
    }
}
