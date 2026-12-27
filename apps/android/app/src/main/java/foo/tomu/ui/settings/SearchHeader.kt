package foo.tomu.ui.settings

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.ui.components.PageTitle
import foo.tomu.ui.theme.TomuTheme

/**
 * The title with the search button at its end. The button is the search field while that is closed: one frame that
 * grows to the full width and shrinks back.
 */
@Composable
internal fun SearchHeader(title: String, open: Boolean, state: TextFieldState, onOpen: () -> Unit, onClose: () -> Unit) {
    val colors = TomuTheme.colors
    val shape = RoundedCornerShape(6.dp)
    val name = stringResource(R.string.settings_search)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width by animateDpAsState(if (open) maxWidth else CLOSED, tween(250), label = "search")
        // Hidden, not removed: it keeps its height, so nothing below moves. The frame covers it until it has shrunk.
        val hidden = if (open) Modifier.alpha(0f).clearAndSetSemantics {} else Modifier
        Box(hidden.padding(end = CLOSED + 12.dp)) { PageTitle(title) }
        val button = if (open) {
            Modifier
        } else {
            Modifier.clickable(role = Role.Button, onClick = onOpen).semantics { contentDescription = name }
        }
        Row(
            Modifier
                .align(Alignment.TopEnd)
                .padding(bottom = 12.dp)
                .width(width)
                .heightIn(min = CLOSED)
                .testTag("search_bar")
                .clip(shape)
                .background(colors.sheet)
                .border(3.dp, colors.ink, shape)
                .then(button)
                .padding(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_search), null, Modifier.size(26.dp), colors.ink)
            }
            if (open) SearchInput(name, state, onClose, Modifier.weight(1f))
        }
    }
}

@Composable
private fun SearchInput(name: String, state: TextFieldState, onClose: () -> Unit, modifier: Modifier) {
    val colors = TomuTheme.colors
    val focus = remember { FocusRequester() }
    val keyboard = LocalFocusManager.current
    LaunchedEffect(Unit) { focus.requestFocus() }
    val close = stringResource(R.string.settings_search_close)
    BasicTextField(
        state,
        modifier.focusRequester(focus).semantics { contentDescription = name },
        textStyle = TomuTheme.type.body.copy(color = colors.ink),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        onKeyboardAction = { keyboard.clearFocus() },
        lineLimits = TextFieldLineLimits.SingleLine,
        cursorBrush = SolidColor(colors.ink),
    )
    Box(
        Modifier.size(48.dp).clickable(role = Role.Button, onClick = onClose),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(R.drawable.ic_close), close, Modifier.size(24.dp), colors.ink)
    }
}

/** The side of the closed square. */
private val CLOSED = 54.dp
