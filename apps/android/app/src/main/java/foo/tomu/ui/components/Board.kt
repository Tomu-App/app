package foo.tomu.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.ui.theme.TomuTheme

/** Whether to say that the app is offline: not before it has been for a moment. */
val LocalOffline = compositionLocalOf { false }

/** The blue top bar; its blue reaches behind the status bar. */
@Composable
fun Board(start: @Composable RowScope.() -> Unit = {}, end: @Composable RowScope.() -> Unit = {}) {
    val colors = TomuTheme.colors
    CompositionLocalProvider(LocalContentColor provides colors.boardInk) {
        // Wraps when large type leaves no room for both ends in one line.
        FlowRow(
            Modifier
                .fillMaxWidth()
                .background(colors.board)
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                )
                .heightIn(min = 56.dp)
                .padding(start = 4.dp, end = 6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, content = start)
            // Takes the rest of its line, so it stays on the right after a wrap too.
            Row(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
                content = end,
            )
        }
    }
}

/** A hollow dot and the word, on the board; nothing while online. Shape and text, not colour, say it. */
@Composable
fun OfflineMark() {
    if (!LocalOffline.current) return
    val spoken = stringResource(R.string.status_offline) + ", " + stringResource(R.string.status_offline_hint)
    Row(
        Modifier.padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(11.dp).testTag("hollowDot").border(2.dp, LocalContentColor.current, CircleShape))
        Text(
            stringResource(R.string.status_offline),
            Modifier.clearAndSetSemantics {
                text = AnnotatedString(spoken)
                liveRegion = LiveRegionMode.Polite
            },
            style = TomuTheme.type.body,
        )
    }
}

/** The white working surface below the board, the full width. Offline, its edge is dashed. */
@Composable
fun ColumnScope.Sheet(offline: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val colors = TomuTheme.colors
    CompositionLocalProvider(LocalContentColor provides colors.ink) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxSize()
                .background(colors.sheet)
                .drawBehind {
                    if (!offline) return@drawBehind
                    val width = 3.dp.toPx()
                    val dashes = PathEffect.dashPathEffect(floatArrayOf(3 * width, 2 * width))
                    val half = width / 2
                    listOf(
                        Offset(0f, half) to Offset(size.width, half),
                        Offset(half, 0f) to Offset(half, size.height),
                        Offset(size.width - half, 0f) to Offset(size.width - half, size.height),
                    ).forEach { (from, to) -> drawLine(colors.perf, from, to, width, pathEffect = dashes) }
                }
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            content = content,
        )
    }
}
