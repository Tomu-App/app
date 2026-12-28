package foo.tomu.ui

import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import foo.tomu.ui.theme.ViewScale
import foo.tomu.ui.theme.TomuTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ThemeTest {
    @get:Rule
    val rule = createComposeRule()

    @Composable
    private fun density() = LocalDensity.current

    // DESIGN.md: a selection is `select`, not the ink that primary is.
    @Test
    fun `selected text is marked in the select colour`() {
        var handle = Color.Unspecified
        var background = Color.Unspecified
        var select = Color.Unspecified
        rule.setContent {
            TomuTheme {
                select = TomuTheme.colors.select
                handle = LocalTextSelectionColors.current.handleColor
                background = LocalTextSelectionColors.current.backgroundColor
            }
        }
        rule.waitForIdle()
        assertEquals(select, handle)
        assertEquals(select.copy(alpha = 0.4f), background)
    }

    @Test
    fun `large view scales dp and sp by one third`() {
        var dp = 0f
        var sp = 0f
        rule.setContent {
            TomuTheme(viewSize = 18) {
                val a = density()
                TomuTheme(viewSize = 24) {
                    val b = density()
                    dp = b.run { 48.dp.toPx() } / a.run { 48.dp.toPx() }
                    sp = b.run { 18.sp.toPx() } / a.run { 18.sp.toPx() }
                }
            }
        }
        rule.waitForIdle()
        assertEquals(4f / 3f, dp, 0.01f)
        assertEquals(4f / 3f, sp, 0.01f)
    }

    @Test
    fun `the smallest size scales down, and a window of its own can ask for it`() {
        var scale = 0f
        var asked = 0
        rule.setContent {
            val plain = density().density
            TomuTheme(viewSize = 14) {
                scale = density().density / plain
                asked = TomuTheme.viewSize
            }
        }
        rule.waitForIdle()
        assertEquals(14f / 18f, scale, 0.01f)
        assertEquals(14, asked)
    }

    @Test
    fun `large view does not compound when nested`() {
        var once = 0f to 0f
        var twice = 0f to 0f
        rule.setContent {
            TomuTheme(viewSize = 24) {
                once = density().run { 48.dp.toPx() to 18.sp.toPx() }
                TomuTheme(viewSize = 24) {
                    twice = density().run { 48.dp.toPx() to 18.sp.toPx() }
                }
            }
        }
        rule.waitForIdle()
        assertEquals(once.first, twice.first, 0.01f)
        assertEquals(once.second, twice.second, 0.01f)
    }

    @Test
    fun `large view keeps the system's non-linear font scaling`() {
        // Like Android at large font sizes: small text is doubled, large text grows less.
        val system = object : Density {
            override val density = 1f
            override val fontScale = 2f
            override fun TextUnit.toDp() = Dp(if (value <= 20f) value * 2f else value + 20f)
            override fun Dp.toSp() = (if (value <= 40f) value / 2f else value - 20f).sp
        }
        var small = 0f
        var large = 0f
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides system) {
                ViewScale(24) {
                    small = density().run { 18.sp.toPx() }
                    large = density().run { 96.sp.toPx() }
                }
            }
        }
        rule.waitForIdle()
        assertEquals(36f * 4f / 3f, small, 0.01f)
        assertEquals(116f * 4f / 3f, large, 0.01f)
    }
}
