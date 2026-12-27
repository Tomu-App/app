package foo.tomu.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import foo.tomu.R
import foo.tomu.ui.theme.LargeScale
import foo.tomu.ui.theme.TomuTheme

/**
 * A dialog with its title and a close button; what does not fit scrolls. `largeView` is passed on because a dialog
 * is a window of its own, which the large view of the screen behind it does not reach.
 */
@Composable
fun TomuDialog(
    title: String,
    largeView: Boolean,
    onClose: () -> Unit,
    closable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    // Not closable: neither the button nor back or a tap beside it does anything.
    Dialog({ if (closable) onClose() }, DialogProperties(usePlatformDefaultWidth = false)) {
        LargeScale(largeView) {
            val colors = TomuTheme.colors
            Surface(
                Modifier.padding(16.dp).widthIn(max = 612.dp).fillMaxWidth(),
                shape = RoundedCornerShape(6.dp),
                color = colors.sheet,
                contentColor = colors.ink,
                border = BorderStroke(3.dp, colors.ink),
                shadowElevation = 8.dp,
            ) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(22.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 18.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(title, Modifier.weight(1f).semantics { heading() }, style = TomuTheme.type.rowTitle)
                        IconButton(
                            onClose,
                            Modifier.size(54.dp)
                                .alpha(if (closable) 1f else 0.45f)
                                .border(3.dp, colors.ink, RoundedCornerShape(6.dp)),
                            enabled = closable,
                        ) {
                            Icon(
                                painterResource(R.drawable.ic_close),
                                stringResource(R.string.dialog_close),
                                Modifier.size(24.dp),
                            )
                        }
                    }
                    content()
                }
            }
        }
    }
}

/** The buttons at the end of a dialog; they wrap when large type needs two lines. */
@Composable
fun DialogActions(content: @Composable () -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

/** Asks before something that cannot be taken back. The button is red where `deletes`. */
@Composable
fun ConfirmDialog(
    title: String,
    body: String,
    confirm: String,
    onConfirm: () -> Unit,
    onClose: () -> Unit,
    deletes: Boolean = false,
) {
    TomuDialog(title, TomuTheme.largeView, onClose) {
        Text(body, Modifier.padding(bottom = 14.dp), style = TomuTheme.type.button.copy(fontWeight = FontWeight.Normal))
        DialogActions {
            GhostButton(stringResource(R.string.confirm_cancel), onClose)
            SolidButton(
                confirm,
                {
                    onConfirm()
                    onClose()
                },
                color = if (deletes) TomuTheme.colors.danger else TomuTheme.colors.ink,
            )
        }
    }
}
