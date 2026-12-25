package foo.tomu.core.protocol

import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private const val ITEM = "0b6f3c2e-8a4d-4c1e-9f7a-2d5b6e8c9a10"

private fun JsonObject.text(name: String): String = getValue(name).jsonPrimitive.content

class CryptoTest {
    private val docId = newDocId()
    private val rawKey = newDocKey()
    private val key = DocKey.import(rawKey)!!
    private val op = Add(newClientId(), 1793900000000, ITEM, "Br\u00F6tchen \uD83E\uDD50", null)

    // Encrypts bytes that encryptOp would never produce.
    private fun forge(plaintext: ByteArray): Envelope = encryptOp(docId, key, plaintext, newOpId(), randomBytes(12))

    @Test
    fun `matches the encryption vectors`() {
        val vectors = vectorFile("aes-gcm.json").jsonArray.map { it.jsonObject }
        assertEquals(3, vectors.size)
        vectors.forEachIndexed { i, v ->
            val case = "aes-gcm.json[$i]"
            val envelope = v.getValue("envelope").jsonObject
            val expected = Envelope(envelope.text("id"), envelope.text("n"), envelope.text("c"))
            assertTrue("$case id", expected.id == v.text("opId"))
            assertTrue("$case nonce", expected.n == v.text("nonce"))
            assertTrue("$case plaintext", Json.parseToJsonElement(v.text("plaintext")) == v.getValue("op"))

            val vectorKey = DocKey.import(v.text("key"))!!
            val actual = encryptOp(
                v.text("docId"),
                vectorKey,
                v.text("plaintext").encodeToByteArray(),
                v.text("opId"),
                fromBase64Url(v.text("nonce"))!!,
            )
            assertTrue("$case envelope", actual == expected)

            val opened = decryptOp(v.text("docId"), vectorKey, expected)
            assertNotNull("$case does not decrypt", opened)
            assertTrue("$case opId", opened!!.opId == v.text("opId"))
            assertTrue("$case op", opened.op == parseOp(v.getValue("op").toString()))
        }
    }

    @Test
    fun `round-trips umlauts and emoji`() {
        val env = encryptOp(docId, key, op)
        assertTrue(decryptOp(docId, key, env) == OpenedOp(env.id, op))
    }

    @Test
    fun `decryption returns null instead of throwing`() {
        val env = encryptOp(docId, key, op)
        assertNotNull(decryptOp(docId, key, env))
        assertNull("wrong doc", decryptOp(newDocId(), key, env))
        assertNull("wrong key", decryptOp(docId, DocKey.import(newDocKey())!!, env))
        assertNull("changed id", decryptOp(docId, key, env.copy(id = newOpId())))
        assertNull("c is not base64url", decryptOp(docId, key, env.copy(c = "%%%")))
        assertNull("c of an impossible length", decryptOp(docId, key, env.copy(c = "AAAAA")))
        assertNull("c shorter than the tag", decryptOp(docId, key, env.copy(c = "AAAA")))
        assertNull("nonce of 11 bytes", decryptOp(docId, key, env.copy(n = toBase64Url(randomBytes(11)))))

        // Valid ciphertexts: only the plaintext is wrong.
        assertNull("invalid op", decryptOp(docId, key, forge("""{"v":1,"t":"move"}""".encodeToByteArray())))
        assertNull("not JSON", decryptOp(docId, key, forge("nope".encodeToByteArray())))
        val broken = op.toJson().encodeToByteArray()
        broken[broken.indexOf('B'.code.toByte())] = 0xFF.toByte()
        assertNull("not UTF-8", decryptOp(docId, key, forge(broken)))
    }

    // The web client's TextDecoder drops one leading byte order mark.
    @Test
    fun `decryption drops a leading byte order mark`() {
        assertNotNull(decryptOp(docId, key, forge(("\uFEFF" + op.toJson()).encodeToByteArray())))
        assertNull(decryptOp(docId, key, forge(("\uFEFF\uFEFF" + op.toJson()).encodeToByteArray())))
    }

    // Decrypting with the plain JDK proves cipher, tag length and additional data.
    @Test
    fun `binds the ciphertext to the document and op id`() {
        val env = encryptOp(docId, key, op)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(fromBase64Url(rawKey)!!, "AES"),
            GCMParameterSpec(128, fromBase64Url(env.n)!!),
        )
        cipher.updateAAD("$docId:${env.id}".encodeToByteArray())
        assertTrue(cipher.doFinal(fromBase64Url(env.c)!!).decodeToString() == op.toJson())
    }

    @Test
    fun `900 three-byte characters fit into an envelope`() {
        val env = encryptOp(docId, key, op.copy(text = "\u3042".repeat(900), pos = "a".repeat(64)))
        assertTrue(Json.encodeToString(Envelope.serializer(), env).encodeToByteArray().size <= MAX_ENVELOPE_BYTES)
    }

    @Test
    fun `refuses to encrypt an invalid op or a too large envelope`() {
        assertThrows(IllegalArgumentException::class.java) { encryptOp(docId, key, op.copy(text = "")) }
        val error = assertThrows(EnvelopeTooLargeException::class.java) {
            encryptOp(docId, key, ByteArray(4000), newOpId(), randomBytes(12))
        }
        assertTrue(error.size > MAX_ENVELOPE_BYTES)
    }

    @Test
    fun `rejects a malformed key`() {
        assertNull(DocKey.import("tooshort"))
        assertNull(DocKey.import("$rawKey!"))
        assertNull(DocKey.import(toBase64Url(randomBytes(31))))
    }

    @Test
    fun `a key does not print itself`() = assertEquals("DocKey", key.toString())
}
