package foo.tomu.core.protocol

private val ID22 = Regex("[A-Za-z0-9_-]{22}")
private val DOC_KEY = Regex("[A-Za-z0-9_-]{43}")

/** The shape of document ids, op ids and client ids. */
fun isId22(s: String): Boolean = ID22.matches(s)

fun isDocKey(s: String): Boolean = DOC_KEY.matches(s)

/** 16 random bytes, 22 characters. Addresses a document (list or label) on the server. */
fun newDocId(): String = toBase64Url(randomBytes(16))

/** 32 random bytes (AES-256), 43 characters. Never sent to the server. */
fun newDocKey(): String = toBase64Url(randomBytes(32))

fun newOpId(): String = toBase64Url(randomBytes(16))

/** Random per device. */
fun newClientId(): String = toBase64Url(randomBytes(16))
