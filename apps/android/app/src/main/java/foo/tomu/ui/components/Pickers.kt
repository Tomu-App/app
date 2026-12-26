package foo.tomu.ui.components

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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.core.LabelInfo
import foo.tomu.core.store.Folder
import foo.tomu.ui.theme.TomuTheme

/**
 * The labels of a list. Adding a shared label to an existing list gives everyone on that label access to it, which
 * cannot be taken back: `onChange` hears of it only after the person agreed.
 */
@Composable
fun LabelPicker(
    labels: List<LabelInfo>,
    selected: List<String>,
    existingList: Boolean,
    onChange: (List<String>) -> Unit,
) {
    var asked by remember { mutableStateOf<String?>(null) }
    fun apply(id: String, on: Boolean) = onChange(if (on) selected - id + id else selected - id)

    Group(stringResource(R.string.labels_heading)) {
        if (labels.isEmpty()) {
            Text(stringResource(R.string.labels_none), color = TomuTheme.colors.inkSoft, style = TomuTheme.type.body)
        }
        for (label in labels) {
            val on = label.id in selected
            Choice(
                Modifier.toggleable(on, role = Role.Checkbox) { checked ->
                    if (checked && existingList && label.shared) asked = label.id else apply(label.id, checked)
                },
                mark = { CheckMark(on) },
                content = { LabelTag(label) },
            )
        }
    }

    asked?.let { id ->
        ConfirmDialog(
            title = stringResource(R.string.label_share_confirm_title),
            body = stringResource(R.string.label_share_warning),
            confirm = stringResource(R.string.menu_share),
            onConfirm = { apply(id, true) },
            onClose = { asked = null },
        )
    }
}

/** The one folder of a list; `selected` is null for none. */
@Composable
fun FolderPicker(folders: List<Folder>, selected: String?, onChange: (String?) -> Unit) {
    val none = stringResource(R.string.folder_none)
    Group(stringResource(R.string.folder_heading)) {
        Column(Modifier.selectableGroup()) {
            for ((id, name) in listOf(null to none) + folders.map { it.id to it.name }) {
                Choice(
                    Modifier.selectable(selected == id, role = Role.RadioButton) { onChange(id) },
                    mark = { RadioMark(selected == id) },
                    content = { Text(name, style = TomuTheme.type.body) },
                )
            }
        }
    }
}

@Composable
private fun Group(heading: String, content: @Composable () -> Unit) {
    Column(Modifier.padding(bottom = 18.dp)) {
        Text(
            heading,
            Modifier.semantics { heading() },
            style = TomuTheme.type.body.copy(fontWeight = FontWeight.Bold),
        )
        content()
    }
}

/** A row of a choice: its mark, then what it stands for. */
@Composable
internal fun Choice(modifier: Modifier, mark: @Composable () -> Unit, content: @Composable () -> Unit) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 54.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        mark()
        content()
    }
}

@Composable
private fun CheckMark(on: Boolean) {
    val colors = TomuTheme.colors
    val shape = RoundedCornerShape(7.dp)
    Box(
        Modifier.size(31.dp).background(if (on) colors.ink else colors.sheet, shape).border(3.dp, colors.ink, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (on) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp), tint = colors.sheet)
    }
}

@Composable
internal fun RadioMark(on: Boolean) {
    val ink = TomuTheme.colors.ink
    Box(Modifier.size(31.dp).border(3.dp, ink, CircleShape), contentAlignment = Alignment.Center) {
        if (on) Box(Modifier.size(15.dp).background(ink, CircleShape))
    }
}
