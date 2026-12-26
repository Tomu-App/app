package foo.tomu.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import foo.tomu.ui.theme.TomuColors
import foo.tomu.ui.theme.TomuTheme

private const val LOOP_MS = 2_000

/** The moment shown when the system has animations off: two rows ticked, one still open. */
private const val STILL_MS = 750f

/**
 * Three list rows on the board tick themselves off, the last one tears off and drops, and it starts over. Only
 * decoration: a screen reader gets nothing. The splash icon of Android 12 (`splash_rows.xml`) is the same drawing.
 */
@Composable
fun Loading() {
    val colors = TomuTheme.colors
    val time = if (ValueAnimator.areAnimatorsEnabled()) loop() else remember { mutableFloatStateOf(STILL_MS) }
    Box(
        Modifier.fillMaxSize().background(colors.board).clearAndSetSemantics { testTag = "loading" },
        contentAlignment = Alignment.Center,
    ) {
        // The time is read while drawing, so a frame does not recompose.
        Canvas(Modifier.size(144.dp, 112.dp)) { rows(time.value, colors) }
    }
}

/** Milliseconds into the loop. */
@Composable
private fun loop(): State<Float> = rememberInfiniteTransition(label = "loading").animateFloat(
    initialValue = 0f,
    targetValue = LOOP_MS.toFloat(),
    animationSpec = infiniteRepeatable(tween(LOOP_MS, easing = LinearEasing)),
    label = "time",
)

/** How far `time` is from `from` to `to`, between 0 and 1. */
private fun part(time: Float, from: Float, to: Float): Float = ((time - from) / (to - from)).coerceIn(0f, 1f)

private fun DrawScope.rows(time: Float, colors: TomuColors) {
    // At the end of the loop the ticks fade out and a new last row fades in.
    val reset = part(time, 1_700f, 1_950f)
    val drop = part(time, 1_100f, 1_550f).let { it * it }
    row(0f, part(time, 150f, 350f) * (1 - reset), 1f, colors)
    row(40.dp.toPx(), part(time, 400f, 600f) * (1 - reset), 1f, colors)
    val top = 80.dp.toPx()
    val torn = reset == 0f
    translate(top = if (torn) drop * 72.dp.toPx() else 0f) {
        rotate(if (torn) drop * 14f else 0f, Offset(0f, top)) {
            row(top, if (torn) part(time, 650f, 850f) else 0f, if (torn) 1 - drop else reset, colors)
        }
    }
}

/** One row of 144 by 32 dp: the check box of the list screen and a bar for the text. */
private fun DrawScope.row(top: Float, ticked: Float, alpha: Float, colors: TomuColors) {
    val unit = 1.dp.toPx()
    fun at(x: Float, y: Float) = Offset(x * unit, top + y * unit)
    drawRoundRect(colors.sheet, at(0f, 0f), Size(144 * unit, 32 * unit), CornerRadius(10 * unit), alpha = alpha)
    drawRoundRect(
        colors.ink, at(8f, 7f), Size(18 * unit, 18 * unit), CornerRadius(5 * unit),
        alpha = alpha, style = Stroke(2 * unit),
    )
    drawRoundRect(colors.perf, at(36f, 13f), Size(92 * unit, 6 * unit), CornerRadius(3 * unit), alpha = alpha)
    if (ticked == 0f) return
    drawRoundRect(colors.ink, at(7f, 6f), Size(20 * unit, 20 * unit), CornerRadius(6 * unit), alpha = ticked * alpha)
    val check = Path().apply {
        moveTo(at(11.5f, 16.5f).x, at(11.5f, 16.5f).y)
        lineTo(at(15.5f, 20.5f).x, at(15.5f, 20.5f).y)
        lineTo(at(22.5f, 12f).x, at(22.5f, 12f).y)
    }
    drawPath(
        check, colors.sheet, alpha = ticked * alpha,
        style = Stroke(3 * unit, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
}
