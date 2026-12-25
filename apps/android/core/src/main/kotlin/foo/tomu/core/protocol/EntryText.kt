package foo.tomu.core.protocol

// What JavaScript calls whitespace (`\s` and `trim()`), so that all clients clean text the same way.
private const val JS_SPACE =
    "\\t\\n\\u000B\\u000C\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"

private val SPACE = Regex("[$JS_SPACE]")
private val SPACES = Regex("[$JS_SPACE]+")
private val TABS = Regex("[\\t\\u000B\\u000C\\r]+")
private val CONTROLS = Regex("[\\u0000-\\u001F\\u007F]")
private val LINE_BREAK = Regex("\r\n?")

/** `String.prototype.trim` of JavaScript. */
fun jsTrim(s: String): String = s.trim { SPACE.matches(it.toString()) }

// One entry as typed: whitespace (tabs included) collapses to one space, other control characters are removed.
private fun cleanEntry(part: String): String =
    jsTrim(part.replace(TABS, " ").replace(CONTROLS, "").replace(SPACES, " "))

/**
 * One entry with line breaks kept: CRLF and lone CR become LF, each line is cleaned, runs of empty lines collapse
 * to one, and leading and trailing breaks go. Only LF survives, so the shared schema accepts the result.
 */
fun cleanMultiline(input: String): String {
    val lines = mutableListOf<String>()
    for (line in input.replace(LINE_BREAK, "\n").split("\n").map(::cleanEntry)) {
        if (line.isEmpty() && lines.lastOrNull().isNullOrEmpty()) continue
        lines.add(line)
    }
    if (lines.lastOrNull() == "") lines.removeAt(lines.lastIndex)
    return lines.joinToString("\n")
}
