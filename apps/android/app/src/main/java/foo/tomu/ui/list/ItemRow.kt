// apps/web/src/lib/app/components/ItemRow.svelte.
package foo.tomu.ui.list

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.merge.ListItem
import foo.tomu.ui.theme.TomuTheme

/**
 * One entry. The whole line ticks; only the grip drags, so a tap or a swipe on the line never does.
 * `fresh` marks an entry that just arrived from elsewhere. Not `enabled` on a list that is only looked at.
 */
// `dragHandle` is for the grip alone, not for the row.
@Suppress("ModifierParameter")
@Composable
fun ItemRow(
    item: ListItem,
    fresh: Boolean,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    dragHandle: Modifier,
    enabled: Boolean = true,
) {
    val colors = TomuTheme.colors
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier
                    .weight(1f)
                    .toggleable(item.checked, enabled, Role.Checkbox) { onToggle() }
                    .heightIn(min = 56.dp)
                    .padding(start = 18.dp, top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CheckBox(item.checked)
                Text(
                    item.text,
                    Modifier.weight(1f, fill = false),
                    color = if (item.checked) colors.inkSoft else colors.ink,
                    textDecoration = if (item.checked) TextDecoration.LineThrough else null,
                    style = TomuTheme.type.item,
                )
                if (fresh) FreshMark()
            }
            // The grip is held, not tapped: it stays bare.
            Box(dragHandle.size(48.dp), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_grip), null, Modifier.size(24.dp), tint = colors.inkSoft)
            }
        }
        HorizontalDivider(thickness = 1.5.dp, color = colors.perf.copy(alpha = 0.45f))
    }
}

/** Filled with a tick once ticked: shape says it, not colour. */
@Composable
private fun CheckBox(checked: Boolean) {
    val colors = TomuTheme.colors
    val shape = RoundedCornerShape(7.dp)
    Box(
        Modifier.size(30.dp).background(if (checked) colors.ink else colors.sheet, shape).border(3.dp, colors.ink, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) {
            Icon(painterResource(R.drawable.ic_check), null, Modifier.size(22.dp), tint = colors.sheet)
        }
    }
}

@Composable
private fun FreshMark() {
    val colors = TomuTheme.colors
    Text(
        stringResource(R.string.fresh_mark),
        Modifier.border(2.dp, colors.open, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp),
        color = colors.open,
        style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold),
    )
}
