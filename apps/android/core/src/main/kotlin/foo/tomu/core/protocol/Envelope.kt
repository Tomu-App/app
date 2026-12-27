package foo.tomu.core.protocol

import kotlinx.serialization.Serializable

private val BASE64_URL = Regex("[A-Za-z0-9_-]+")

/** What the server sees of an op: its id, the nonce and ciphertext+tag. */
@Serializable
data class Envelope(val id: String, val n: String, val c: String)

/** Limit for the UTF-8 byte size of the serialized envelope. */
const val MAX_ENVELOPE_BYTES = 4096

class EnvelopeTooLargeException(val size: Int) :
    Exception("envelope is $size bytes, limit is $MAX_ENVELOPE_BYTES")

/** An envelope with its place in the document's op log. */
data class Sequenced(val seq: Long, val env: Envelope)

// The shared envelope schema; 16 characters are the 12-byte nonce.
internal fun Envelope.hasValidShape(): Boolean =
    isId22(id) && n.length == 16 && BASE64_URL.matches(n) && BASE64_URL.matches(c)
