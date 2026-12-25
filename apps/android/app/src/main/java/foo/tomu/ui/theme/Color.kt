package foo.tomu.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/** The colours of `apps/web/DESIGN.md`. Red ([open]) marks only what is open now, never an error. */
@Immutable
data class TomuColors(
    val board: Color,
    val boardInk: Color,
    val boardText: Color,
    val select: Color,
    val sheet: Color,
    val ink: Color,
    val inkSoft: Color,
    val open: Color,
    /** Buttons that delete: the one other use of red, asked for by the owner. */
    val danger: Color,
    val perf: Color,
    val focus: Color,
)

internal val LightColors = TomuColors(
    board = Color(0xFF233A8C),
    boardInk = Color(0xFFFFFFFF),
    boardText = Color(0xFF233A8C),
    select = Color(0xFF233A8C),
    sheet = Color(0xFFFFFFFF),
    ink = Color(0xFF141414),
    inkSoft = Color(0xFF5C5C5C),
    open = Color(0xFFC41C17),
    danger = Color(0xFFC41C17),
    perf = Color(0xFF8A8A8A),
    focus = Color(0xFF1D4ED8),
)

internal val DarkColors = TomuColors(
    board = Color(0xFF14235F),
    boardInk = Color(0xFFFFFFFF),
    boardText = Color(0xFF9DB4FF),
    select = Color(0xFF3A58C4),
    sheet = Color(0xFF17191F),
    ink = Color(0xFFF0F0F0),
    inkSoft = Color(0xFFA9ADB8),
    open = Color(0xFFFF7A70),
    danger = Color(0xFFFF7A70),
    perf = Color(0xFF7B7F8C),
    focus = Color(0xFF8FB4FF),
)
