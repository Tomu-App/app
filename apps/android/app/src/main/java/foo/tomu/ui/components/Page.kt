package foo.tomu.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import foo.tomu.R
import foo.tomu.ui.Ui
import foo.tomu.ui.theme.TomuTheme

/**
 * A screen below another one: the bar with the way back, and below it what scrolls. `pane` names the screen for
 * screen readers.
 */
@Composable
fun Page(
    pane: String,
    ui: Ui,
    @StringRes back: Int = R.string.menu_back,
    scroll: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().semantics { paneTitle = pane }) {
        Board(
            start = { BarIcon(R.drawable.ic_back, stringResource(back)) { ui.nav.back() } },
            end = { OfflineMark() },
        )
        Sheet(LocalOffline.current) { SheetBody(scroll, content) }
    }
}

/** What scrolls on a sheet, with its padding. */
@Composable
fun ColumnScope.SheetBody(scroll: ScrollState, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .weight(1f)
            .fillMaxWidth()
            // Before the scrolling, so that what scrolls ends above the keyboard: the window does not shrink.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
            .verticalScroll(scroll)
            .padding(horizontal = 18.dp, vertical = 20.dp),
        content = content,
    )
}

@Composable
fun PageTitle(text: String) {
    // A long word, as German has them, is hyphenated instead of being cut anywhere.
    val style = TomuTheme.type.title.copy(hyphens = Hyphens.Auto, lineBreak = LineBreak.Paragraph)
    Text(text, Modifier.padding(bottom = 12.dp).semantics { heading() }, style = style)
}

/** Said instead of what cannot be shown. */
@Composable
fun PageNote(text: String) {
    Text(text, Modifier.padding(vertical = 12.dp), style = TomuTheme.type.item)
}

/** A quiet sentence that explains what is below it, or that there is nothing. */
@Composable
fun Hint(text: String) {
    Text(
        text,
        Modifier.padding(bottom = 12.dp),
        color = TomuTheme.colors.inkSoft,
        style = TomuTheme.type.body,
    )
}

/** The thin dashed line below a row. */
@Composable
fun DashedRule() {
    val perf = TomuTheme.colors.perf
    Canvas(Modifier.fillMaxWidth().height(1.dp)) {
        val width = size.height
        drawLine(
            perf,
            Offset(0f, center.y),
            Offset(size.width, center.y),
            width,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4 * width, 3 * width)),
        )
    }
}
