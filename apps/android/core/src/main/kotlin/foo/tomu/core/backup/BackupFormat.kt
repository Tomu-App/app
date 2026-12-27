// The backup file: an encrypted JSON envelope, documented in protocol/README.md.
// Port of packages/shared/src/backup.ts.
package foo.tomu.core.backup

import foo.tomu.core.protocol.fromBase64Url
import foo.tomu.core.protocol.integer
import foo.tomu.core.protocol.parseObject
import foo.tomu.core.protocol.randomBytes
import foo.tomu.core.protocol.string
import foo.tomu.core.protocol.toBase64Url
import java.security.GeneralSecurityException
import java.text.Normalizer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** UTF-16 units after NFC. Callers check it when saving; reading accepts any password. */
const val MIN_PASSWORD = 8
const val MAX_BACKUP_BYTES = 64 * 1024 * 1024

private const val FORMAT = "tomu-backup"
private const val VERSION = 1
private const val KDF = "PBKDF2-HMAC-SHA256"
private const val ITERATIONS = 600_000
private const val MAX_ITERATIONS = 5_000_000
private const val SALT_BYTES = 16
private const val NONCE_BYTES = 12
private const val TAG_BITS = 128
private const val BOM = "\uFEFF"

enum class BackupError { NOT_BACKUP, NEWER_VERSION, WRONG_PASSWORD, DAMAGED, TOO_LARGE }

class BackupException(val reason: BackupError) : Exception("backup: ${reason.name.lowercase()}")

internal typealias Derive = (password: ByteArray, salt: ByteArray, iterations: Int) -> ByteArray

private fun fail(reason: BackupError): Nothing = throw BackupException(reason)

/**
 * Builds a backup file. Throws `DAMAGED` for a payload the reader would reject and `TOO_LARGE` for one over the
 * limit. `salt` and `nonce` exist for tests; production code omits them. Slow: call it off the main thread.
 */
fun sealBackup(
    payload: BackupPayload,
    password: String,
    salt: ByteArray = randomBytes(SALT_BYTES),
    nonce: ByteArray = randomBytes(NONCE_BYTES),
): ByteArray {
    // Through the reader and out again: what it refuses is never saved, and what it drops is not written.
    val checked = readPayload(parseObject(payload.toJson()) ?: fail(BackupError.DAMAGED))
    val plain = checked.toJson().encodeToByteArray()
    val saltText = toBase64Url(salt)
    val nonceText = toBase64Url(nonce)
    fun envelope(content: String) = buildJsonObject {
        put("format", FORMAT)
        put("version", VERSION)
        putJsonObject("kdf") {
            put("name", KDF)
            put("iterations", ITERATIONS)
            put("salt", saltText)
        }
        put("nonce", nonceText)
        put("content", content)
    }.toString()

    // The file is ASCII, so its size is known before the slow part: the empty envelope plus the content, which is
    // the plaintext and the 16 byte tag in base64url.
    val size = envelope("").length + ((plain.size + TAG_BITS / 8) * 4L + 2) / 3
    if (size > MAX_BACKUP_BYTES) fail(BackupError.TOO_LARGE)
    val key = pbkdf2(passwordBytes(password), salt, ITERATIONS)
    val cipher = cipher(Cipher.ENCRYPT_MODE, key, ITERATIONS, saltText, nonceText, nonce)
    return envelope(toBase64Url(cipher.doFinal(plain))).encodeToByteArray()
}

/**
 * Reads a backup file. Throws a [BackupException] for anything that cannot be restored.
 * Slow: call it off the main thread.
 */
fun openBackup(bytes: ByteArray, password: String): BackupPayload = openBackup(bytes, password, ::pbkdf2)

// `derive` lets the vector test derive each key once.
internal fun openBackup(bytes: ByteArray, password: String, derive: Derive): BackupPayload {
    if (bytes.size > MAX_BACKUP_BYTES) fail(BackupError.TOO_LARGE)
    val file = readFile(bytes) ?: fail(BackupError.NOT_BACKUP)
    if (file.string("format") != FORMAT) fail(BackupError.NOT_BACKUP)
    // Judged by value, as the web client does: 1.0 is version 1, and 2e0 is newer.
    val version = (file["version"] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()
    if (version != null && version % 1.0 == 0.0 && version > VERSION) fail(BackupError.NEWER_VERSION)
    if (version != VERSION.toDouble()) fail(BackupError.DAMAGED)

    val kdf = file["kdf"] as? JsonObject ?: fail(BackupError.DAMAGED)
    if (kdf.string("name") != KDF) fail(BackupError.DAMAGED)
    val iterations = kdf.integer("iterations")?.takeIf { it in ITERATIONS..MAX_ITERATIONS }?.toInt()
        ?: fail(BackupError.DAMAGED)
    val saltText = kdf.string("salt") ?: fail(BackupError.DAMAGED)
    val salt = fromBase64Url(saltText)?.takeIf { it.size == SALT_BYTES } ?: fail(BackupError.DAMAGED)
    val nonceText = file.string("nonce") ?: fail(BackupError.DAMAGED)
    val nonce = fromBase64Url(nonceText)?.takeIf { it.size == NONCE_BYTES } ?: fail(BackupError.DAMAGED)
    val content = file.string("content")?.let(::fromBase64Url) ?: fail(BackupError.DAMAGED)
    if (password.isEmpty()) fail(BackupError.WRONG_PASSWORD)

    val key = derive(passwordBytes(password), salt, iterations)
    val plain = try {
        cipher(Cipher.DECRYPT_MODE, key, iterations, saltText, nonceText, nonce).doFinal(content)
    } catch (_: GeneralSecurityException) {
        fail(BackupError.WRONG_PASSWORD)
    }
    val text = try {
        plain.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        fail(BackupError.DAMAGED)
    }
    return readPayload(parseObject(text.removePrefix(BOM)) ?: fail(BackupError.DAMAGED))
}

private fun readFile(bytes: ByteArray): JsonObject? {
    // The wrong file may be a video of 60 MB. Only an object can be a backup, so look at its first byte before
    // the whole thing becomes a string that a phone has no room for.
    var start = if (bytes.decodeToString(0, minOf(3, bytes.size)) == BOM) 3 else 0
    while (start < bytes.size && bytes[start].toInt().toChar() in " \t\r\n") start++
    if (start == bytes.size || bytes[start] != '{'.code.toByte()) return null
    return parseObject(bytes.decodeToString().removePrefix(BOM))
}

// NFC, because the same umlaut typed on two keyboards need not be the same code points. Never trimmed.
private fun passwordBytes(password: String): ByteArray =
    Normalizer.normalize(password, Normalizer.Form.NFC).encodeToByteArray()

// The AAD binds the header to the ciphertext. Built from the fields, so formatting of the file does not matter.
private fun cipher(mode: Int, key: ByteArray, iterations: Int, salt: String, nonce: String, iv: ByteArray): Cipher =
    Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        updateAAD("$FORMAT:$VERSION:$KDF:$iterations:$salt:$nonce".encodeToByteArray())
    }
