package foo.tomu.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import foo.tomu.R

/** The text styles of `apps/web/DESIGN.md`, one web rem being 18 sp. The condensed face is for numbers only. */
@Immutable
data class TomuType(
    val count: TextStyle,
    val rowCount: TextStyle,
    val title: TextStyle,
    val rowTitle: TextStyle,
    val item: TextStyle,
    val body: TextStyle,
    val button: TextStyle,
    /** The caller uppercases the text. */
    val labelCaps: TextStyle,
)

// Archivo at 70% width, weight 900.
private val Archivo = FontFamily(
    Font(
        R.font.archivo,
        FontWeight.Black,
        variationSettings = FontVariation.Settings(FontVariation.weight(900), FontVariation.width(70f)),
    ),
)

private val Atkinson = FontFamily(
    listOf(FontWeight.Normal, FontWeight.Bold).map { weight ->
        Font(R.font.atkinson, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))
    },
)

private val Count = TextStyle(fontFamily = Archivo, fontWeight = FontWeight.Black)
// A word wider than its line, as German has them at large sizes, gets a hyphen where it breaks.
private val Plain = TextStyle(fontFamily = Atkinson, fontWeight = FontWeight.Normal, hyphens = Hyphens.Auto)
private val Strong = Plain.copy(fontWeight = FontWeight.Bold)

internal val Type = TomuType(
    count = Count.copy(fontSize = 96.sp, lineHeight = 0.8.em, letterSpacing = (-0.02).em),
    rowCount = Count.copy(fontSize = 54.sp, lineHeight = 1.em),
    title = Strong.copy(fontSize = 36.sp, lineHeight = 1.1.em),
    rowTitle = Strong.copy(fontSize = 27.sp, lineHeight = 1.15.em),
    item = Plain.copy(fontSize = 24.sp, lineHeight = 1.25.em),
    body = Plain.copy(fontSize = 18.sp, lineHeight = 1.4.em),
    button = Strong.copy(fontSize = 21.sp),
    labelCaps = Plain.copy(fontSize = 20.sp, letterSpacing = 0.04.em),
)

// Material components (buttons, dialogs, menus, fields) pick their styles from here.
internal val MaterialType = Typography(
    displayLarge = Type.title,
    displayMedium = Type.title,
    displaySmall = Type.title,
    headlineLarge = Type.title,
    headlineMedium = Type.title,
    headlineSmall = Type.rowTitle,
    titleLarge = Type.rowTitle,
    titleMedium = Type.body.copy(fontWeight = FontWeight.Bold),
    titleSmall = Type.body.copy(fontWeight = FontWeight.Bold),
    bodyLarge = Type.body,
    bodyMedium = Type.body,
    bodySmall = Type.body,
    labelLarge = Type.button,
    labelMedium = Type.body,
    labelSmall = Type.body,
)
