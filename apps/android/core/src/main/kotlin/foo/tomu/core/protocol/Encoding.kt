package foo.tomu.core.protocol

import java.security.SecureRandom
import kotlin.io.encoding.Base64

private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

private val base64Url = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
private val random = SecureRandom()

/** Base64url without padding, as used for ids, keys, nonces and ciphertext in the protocol. */
fun toBase64Url(bytes: ByteArray): String = base64Url.encode(bytes)

/** Decodes base64url without padding; returns null for invalid characters or an impossible length. */
fun fromBase64Url(s: String): ByteArray? {
    if (s.length % 4 == 1 || s.any { it !in ALPHABET }) return null
    return base64Url.decode(clearUnusedBits(s))
}

// The last character can carry bits that belong to no byte ("AB"). The web client's atob ignores
// them, Kotlin's decoder refuses them, so zero them before decoding.
private fun clearUnusedBits(s: String): String {
    val mask = when (s.length % 4) {
        2 -> 0x30
        3 -> 0x3c
        else -> return s
    }
    return s.dropLast(1) + ALPHABET[ALPHABET.indexOf(s.last()) and mask]
}

fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }
