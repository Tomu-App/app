// Fractional indexing for entry order. A key is a base-62 fraction `0.k`
// over the digits `0-9A-Za-z`, which sort in code-unit order, so keys compare
// with plain `<`. Keys never end in "0": that is what guarantees a key exists
// between any two distinct keys.
package foo.tomu.core.protocol

import kotlin.math.roundToLong

private const val DIGITS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
private const val BASE = DIGITS.length

private val POS = Regex("[0-9A-Za-z]{0,63}[1-9A-Za-z]")
const val MAX_POS = 64

fun isPos(s: String): Boolean = POS.matches(s)

// a: valid key or "" (open start); b: valid key or null (open end); a < b.
private fun midpoint(a: String, b: String?): String {
    if (b != null) {
        var n = 0
        while ((a.getOrNull(n) ?: '0') == b.getOrNull(n)) n++
        if (n > 0) return b.take(n) + midpoint(a.drop(n), b.drop(n))
    }
    val da = if (a.isEmpty()) 0 else DIGITS.indexOf(a[0])
    val db = if (b != null) DIGITS.indexOf(b[0]) else BASE
    // Halves round up, like JavaScript's Math.round.
    if (db - da > 1) return DIGITS[(da + db + 1) / 2].toString()
    if (b != null && b.length > 1) return b.take(1)
    return DIGITS[da] + midpoint(a.drop(1), null)
}

// Appends increment the last non-"z" digit instead of halving, so a run of
// appends grows by one character per 61 keys rather than one per few keys.
private fun after(a: String): String {
    var i = 0
    while (i < a.length && a[i] == 'z') i++
    if (i == a.length) return a + "1"
    return a.take(i) + DIGITS[DIGITS.indexOf(a[i]) + 1]
}

/**
 * Returns a key `k` with `a < k < b`; `null` is an open end. The result is
 * valid per [isPos] apart from a possible length above [MAX_POS], which the
 * caller checks. Both bounds must be valid keys.
 */
fun keyBetween(a: String?, b: String?): String {
    require(a == null || b == null || a < b) { "keyBetween: a >= b" }
    if (a != null && b == null) return after(a)
    return midpoint(a ?: "", b)
}

/** `n` strictly ascending, evenly spaced keys of at most `ceil(log62(n + 1))` characters. */
fun spreadKeys(n: Int): List<String> {
    if (n <= 0) return emptyList()
    var length = 1
    var total = BASE.toLong()
    while (total < n + 1L) {
        length++
        total *= BASE
    }
    val step = total.toDouble() / (n + 1L)
    return List(n) { i ->
        var value = (step * (i + 1)).roundToLong()
        val key = CharArray(length)
        for (d in length - 1 downTo 0) {
            key[d] = DIGITS[(value % BASE).toInt()]
            value /= BASE
        }
        key.concatToString().trimEnd('0')
    }
}
