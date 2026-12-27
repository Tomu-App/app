package foo.tomu.core.backup

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.experimental.xor

private const val HMAC = "HmacSHA256"

/**
 * PBKDF2-HMAC-SHA256, the first block only: 32 bytes. The password must not be empty.
 * By hand, because `SecretKeyFactory` takes characters and leaves their encoding to the provider, while the format
 * fixes the password bytes as UTF-8.
 */
internal fun pbkdf2(password: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
    val mac = Mac.getInstance(HMAC).apply { init(SecretKeySpec(password, HMAC)) }
    mac.update(salt)
    val u = mac.doFinal(byteArrayOf(0, 0, 0, 1))
    val block = u.copyOf()
    repeat(iterations - 1) {
        mac.update(u)
        mac.doFinal(u, 0)
        for (i in block.indices) block[i] = block[i] xor u[i]
    }
    return block
}
