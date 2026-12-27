package foo.tomu.core.protocol

import kotlinx.serialization.json.jsonArray
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EncodingTest {
    @Test
    fun `round-trips without padding`() {
        for (n in 0..33) {
            val b = ByteArray(n) { (it * 37).toByte() }
            assertArrayEquals(b, fromBase64Url(toBase64Url(b)))
        }
        assertEquals("-_8", toBase64Url(byteArrayOf(0xfb.toByte(), 0xff.toByte())))
        // Like the web client, non-zero unused bits in the last character are accepted.
        assertArrayEquals(byteArrayOf(0), fromBase64Url("AB"))
        assertArrayEquals(byteArrayOf(0, 0), fromBase64Url("AAB"))
    }

    @Test
    fun `rejects bad input`() {
        for (s in listOf("A", "AAAAA", "AA==", "A+A", "A/A", "A A", "Ä")) assertNull(fromBase64Url(s))
    }

    @Test
    fun `the encryption vectors are on the class path`() {
        assertEquals(3, vectorFile("aes-gcm.json").jsonArray.size)
    }
}
