// What the two lists that can be reordered share: the entries of a list, and the lists in the overview.
package foo.tomu.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.ui.theme.TomuTheme

/** How long rows take to change places. */
const val MOVE_MS = 150

/**
 * A row held by its grip. `order` is what shows while it is held, `start` what showed when it was taken. Both hold
 * the rows of its `group` only, so it cannot leave that.
 */
data class Drag<G>(
    val group: G,
    val moved: String,
    val start: List<String>,
    val order: List<String> = start,
) {
    /** The held row takes the place of `to`; anything outside its group is passed over. */
    fun over(from: Any, to: Any): Drag<G> {
        val at = order.indexOf(from)
        val target = order.indexOf(to)
        if (at < 0 || target < 0) return this
        return copy(order = order.toMutableList().apply { add(target, removeAt(at)) })
    }
}

/** These rows in `order`; those that are not in it follow. */
fun <T> List<T>.inOrder(order: List<String>, id: (T) -> String): List<T> {
    val places = order.withIndex().associate { (place, rowId) -> rowId to place }
    return sortedBy { places[id(it)] ?: Int.MAX_VALUE }
}

/** What a screen reader offers on a row, instead of dragging it or holding it. */
fun rowAction(label: String, run: () -> Unit) = CustomAccessibilityAction(label) {
    run()
    true
}

/** A row that lifts off the sheet while it is held. */
@Composable
fun Lifted(dragging: Boolean, content: @Composable () -> Unit) {
    val lift by animateFloatAsState(if (dragging) 1f else 0f, tween(MOVE_MS))
    val sheet = TomuTheme.colors.sheet
    Box(
        Modifier
            .graphicsLayer {
                scaleX = 1f + 0.02f * lift
                scaleY = scaleX
                shadowElevation = 8.dp.toPx() * lift
            }
            // Only while lifted: at rest it would cover the dashed edge of the offline sheet.
            .then(if (dragging) Modifier.background(sheet) else Modifier),
    ) { content() }
}

/**
 * The grip of a row. It is held, not tapped: it stays bare. `modifier` makes it the drag handle; `label` is null
 * where nothing can be moved. `moves` are those of its row, for a screen reader that lands on the grip.
 */
@Composable
fun Grip(label: String?, modifier: Modifier = Modifier, moves: List<CustomAccessibilityAction> = emptyList()) {
    Box(
        modifier.size(48.dp).semantics {
            if (label != null) contentDescription = label
            if (moves.isNotEmpty()) customActions = moves
        },
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(R.drawable.ic_grip), null, Modifier.size(24.dp), tint = TomuTheme.colors.inkSoft)
    }
}
