package foo.tomu.core.protocol

import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json

private const val KEY_BYTES = 32
private const val NONCE_BYTES = 12
private const val TAG_BITS = 128

/** A document key, ready for AES-256-GCM. */
class DocKey private constructor(internal val secret: SecretKeySpec) {
    override fun toString() = "DocKey"

    companion object {
        /** Reads a document key (43 characters base64url, 32 bytes); null for a malformed one. */
        fun import(key: String): DocKey? {
            val raw = fromBase64Url(key)?.takeIf { it.size == KEY_BYTES } ?: return null
            return DocKey(SecretKeySpec(raw, "AES"))
        }
    }
}

data class OpenedOp(val opId: String, val op: Op)

/** Encrypts one op for a document. `opId` and `nonce` exist for tests; production code omits them. */
fun encryptOp(
    docId: String,
    key: DocKey,
    op: Op,
    opId: String = newOpId(),
    nonce: ByteArray = randomBytes(NONCE_BYTES),
): Envelope {
    require(op.isValid()) { "invalid op" }
    return encryptOp(docId, key, op.toJson().encodeToByteArray(), opId, nonce)
}

// Takes the plaintext as it is, for the test vectors.
internal fun encryptOp(docId: String, key: DocKey, plaintext: ByteArray, opId: String, nonce: ByteArray): Envelope {
    val ct = cipher(Cipher.ENCRYPT_MODE, docId, key, opId, nonce).doFinal(plaintext)
    val envelope = Envelope(opId, toBase64Url(nonce), toBase64Url(ct))
    val size = Json.encodeToString(Envelope.serializer(), envelope).encodeToByteArray().size
    if (size > MAX_ENVELOPE_BYTES) throw EnvelopeTooLargeException(size)
    return envelope
}

/** Decrypts and validates one envelope. Returns null for anything that is not a valid op of this document; never throws. */
fun decryptOp(docId: String, key: DocKey, env: Envelope): OpenedOp? = try {
    open(docId, key, env)
} catch (_: Exception) {
    null
}

private fun open(docId: String, key: DocKey, env: Envelope): OpenedOp? {
    if (!env.hasValidShape()) return null
    val nonce = fromBase64Url(env.n)?.takeIf { it.size == NONCE_BYTES } ?: return null
    val ct = fromBase64Url(env.c) ?: return null
    val plain = cipher(Cipher.DECRYPT_MODE, docId, key, env.id, nonce).doFinal(ct)
    // Strict UTF-8 without a leading byte order mark, like the web client's TextDecoder.
    val op = parseOp(plain.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")) ?: return null
    return OpenedOp(env.id, op)
}

// AAD binds the ciphertext to its document and op id, so the server cannot move or relabel ops.
private fun cipher(mode: Int, docId: String, key: DocKey, opId: String, nonce: ByteArray): Cipher =
    Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, key.secret, GCMParameterSpec(TAG_BITS, nonce))
        updateAAD("$docId:$opId".encodeToByteArray())
    }
