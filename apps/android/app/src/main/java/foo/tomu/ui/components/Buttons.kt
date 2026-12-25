package foo.tomu.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.ui.theme.TomuTheme

/** A plain icon on the board. */
@Composable
fun BarIcon(@DrawableRes icon: Int, label: String, onClick: () -> Unit) {
    IconButton(onClick, colors = IconButtonDefaults.iconButtonColors(contentColor = LocalContentColor.current)) {
        Icon(painterResource(icon), label, Modifier.size(24.dp))
    }
}

/** A primary action: solid ink. `color` is that of the fill. */
@Composable
fun SolidButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = TomuTheme.colors.ink,
) = TextAction(text, onClick, enabled, color, TomuTheme.colors.sheet, color, modifier)

/** Cancel and other secondary actions: the same border without the fill. `color` is that of text and border. */
@Composable
fun GhostButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = TomuTheme.colors.ink,
) = TextAction(text, onClick, true, Color.Transparent, color, color, modifier)

/** Whether [DeleteButton] shows its text instead of the icon, as chosen in the settings. */
val LocalDeleteText = staticCompositionLocalOf { false }

/** Deletes something: red, with an icon or with its text. `spoken` is what a screen reader says. */
@Composable
fun DeleteButton(text: String, onClick: () -> Unit, spoken: String = text) {
    val red = TomuTheme.colors.danger
    if (LocalDeleteText.current) {
        val name = if (spoken == text) Modifier else Modifier.semantics { contentDescription = spoken }
        GhostButton(text, onClick, name, red)
    } else {
        SquareButton(R.drawable.ic_delete, spoken, onClick, red)
    }
}

/** An icon in a square frame. `color` is that of icon and border. */
@Composable
fun SquareButton(@DrawableRes icon: Int, label: String, onClick: () -> Unit, color: Color = TomuTheme.colors.ink) {
    IconButton(
        onClick,
        Modifier.size(54.dp).border(3.dp, color, RoundedCornerShape(6.dp)),
        colors = IconButtonDefaults.iconButtonColors(contentColor = color),
    ) {
        Icon(painterResource(icon), label, Modifier.size(26.dp))
    }
}

@Composable
private fun TextAction(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean,
    fill: Color,
    content: Color,
    line: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick,
        modifier.alpha(if (enabled) 1f else 0.45f).semantics { role = Role.Button },
        enabled = enabled,
        shape = RoundedCornerShape(6.dp),
        color = fill,
        contentColor = content,
        border = BorderStroke(3.dp, line),
    ) {
        Box(
            Modifier.heightIn(min = 54.dp).widthIn(min = 54.dp).padding(horizontal = 22.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text, style = TomuTheme.type.button, textAlign = TextAlign.Center)
        }
    }
}

/** The action that floats over a screen, bottom right. */
@Composable
fun FloatingAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int = R.drawable.ic_add,
) {
    Surface(
        onClick,
        modifier.semantics { role = Role.Button },
        shape = RoundedCornerShape(14.dp),
        color = TomuTheme.colors.ink,
        contentColor = TomuTheme.colors.sheet,
        shadowElevation = 6.dp,
    ) {
        Row(
            Modifier.heightIn(min = 58.dp).padding(start = 16.dp, end = 20.dp, top = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(icon), null, Modifier.size(26.dp))
            Text(text, style = TomuTheme.type.button)
        }
    }
}
