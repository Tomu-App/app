package foo.tomu.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp

private val LocalTomuColors = staticCompositionLocalOf { LightColors }

object TomuTheme {
    val colors: TomuColors
        @Composable @ReadOnlyComposable get() = LocalTomuColors.current

    val type: TomuType get() = Type

    /** Whether [LargeScale] is on here. A dialog, sheet or menu asks this to pass it into its own window. */
    val largeView: Boolean
        @Composable @ReadOnlyComposable get() = LocalDensity.current is Scaled
}

/** [largeView] makes everything a third larger, like the web's switch in settings. */
@Composable
fun TomuTheme(
    largeView: Boolean = false,
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val colors = if (darkTheme) DarkColors else LightColors
    LargeScale(largeView) {
        MaterialTheme(colorScheme = colors.toColorScheme(), typography = MaterialType) {
            // 3rem, the web's smallest tap target.
            CompositionLocalProvider(
                LocalTomuColors provides colors,
                // Material would mark text with `primary`, which is ink.
                LocalTextSelectionColors provides
                    TextSelectionColors(colors.select, colors.select.copy(alpha = 0.4f)),
                LocalMinimumInteractiveComponentSize provides 54.dp,
                content = content,
            )
        }
    }
}

/**
 * The large view on its own. A dialog or bottom sheet has its own window and so its own density:
 * wrap its content in this. Nesting does not scale twice.
 */
@Composable
fun LargeScale(on: Boolean, content: @Composable () -> Unit) {
    val current = LocalDensity.current
    val density = remember(current, on) { if (on && current !is Scaled) Scaled(current) else current }
    CompositionLocalProvider(LocalDensity provides density, content = content)
}

// Wraps the base density instead of building a new one, which would lose the system's non-linear font scaling.
private class Scaled(private val base: Density) : Density {
    override val density = base.density * 4f / 3f
    override val fontScale = base.fontScale
    override fun TextUnit.toDp() = with(base) { this@toDp.toDp() }
    override fun Dp.toSp() = with(base) { this@toSp.toSp() }
}

// Primary actions are solid ink, not blue and not red, and errors are not red either. The light scheme is only
// the starting point: every colour a component is likely to use is set here, for light and dark alike.
private fun TomuColors.toColorScheme(): ColorScheme = lightColorScheme(
    primary = ink,
    onPrimary = sheet,
    primaryContainer = ink,
    onPrimaryContainer = sheet,
    inversePrimary = sheet,
    secondary = ink,
    onSecondary = sheet,
    secondaryContainer = sheet,
    onSecondaryContainer = ink,
    tertiary = boardText,
    onTertiary = sheet,
    tertiaryContainer = board,
    onTertiaryContainer = boardInk,
    background = sheet,
    onBackground = ink,
    surface = sheet,
    onSurface = ink,
    surfaceVariant = sheet,
    onSurfaceVariant = inkSoft,
    surfaceTint = Color.Transparent,
    inverseSurface = ink,
    inverseOnSurface = sheet,
    error = ink,
    onError = sheet,
    errorContainer = sheet,
    onErrorContainer = ink,
    outline = ink,
    outlineVariant = perf,
    surfaceBright = sheet,
    surfaceDim = sheet,
    surfaceContainerLowest = sheet,
    surfaceContainerLow = sheet,
    surfaceContainer = sheet,
    surfaceContainerHigh = sheet,
    surfaceContainerHighest = sheet,
)
