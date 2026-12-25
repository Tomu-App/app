package foo.tomu.core.protocol

const val LINK_ORIGIN = "https://app.tomu.foo"

data class ShareLink(val docId: String, val key: String) {
    // The key must not end up in a log or a test report.
    override fun toString(): String = "ShareLink(docId=$docId)"
}

/** Share link for a list or a label: `https://app.tomu.foo/share/<docId>#<key>`. */
fun buildLink(docId: String, key: String): String = "$LINK_ORIGIN/share/$docId#$key"

// Groups: port, docId, key. Scheme and host ignore case, the path does not.
private val SHARE_LINK = Regex("""(?i:https://app\.tomu\.foo)(?::([0-9]*))?/share/([^/?#]+)/?(?:\?[^#]*)?#(.*)""")

/** Reads a share link as pasted from a messenger; tolerates whitespace, a trailing slash and a query. */
fun parseLink(input: String): ShareLink? {
    // As the web client's URL parser does: outer control characters go, and so does every tab and line break.
    val url = jsTrim(input).trim { it <= ' ' }.filterNot { it == '\t' || it == '\n' || it == '\r' }
    val (port, docId, key) = SHARE_LINK.matchEntire(url)?.destructured ?: return null
    val digits = port.trimStart('0')
    if (digits.length > 5 || (digits.toIntOrNull() ?: 0) > 65535) return null
    if (!isId22(docId) || !isDocKey(key)) return null
    return ShareLink(docId, key)
}
