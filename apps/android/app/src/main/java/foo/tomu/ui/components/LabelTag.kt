package foo.tomu.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import foo.tomu.R
import foo.tomu.core.LabelInfo
import foo.tomu.model.labelText
import foo.tomu.ui.theme.TomuTheme

/** Shared labels are filled in board blue, private ones outlined in grey. `plain`: capitals only, on a list. */
@Composable
fun LabelTag(label: LabelInfo, plain: Boolean = false) {
    val colors = TomuTheme.colors
    val name = labelText(label)
    val spoken = name + ", " + stringResource(if (label.shared) R.string.label_shared else R.string.label_private)
    val shape = RoundedCornerShape(6.dp)
    val box = when {
        plain -> Modifier
        label.shared -> Modifier.background(colors.board, shape).border(2.dp, colors.boardText, shape)
        else -> Modifier.border(2.dp, colors.inkSoft, shape)
    }
    Text(
        if (plain) name.uppercase() else name,
        box.padding(horizontal = if (plain) 0.dp else 11.dp, vertical = if (plain) 0.dp else 2.dp)
            .clearAndSetSemantics { text = AnnotatedString(spoken) },
        color = when {
            plain -> colors.boardText
            label.shared -> colors.boardInk
            else -> colors.inkSoft
        },
        style = if (plain) {
            TomuTheme.type.labelCaps
        } else {
            TomuTheme.type.body.copy(fontWeight = FontWeight.Bold, lineHeight = 1.3.em)
        },
    )
}
