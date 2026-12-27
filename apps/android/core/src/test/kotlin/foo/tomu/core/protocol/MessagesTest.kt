package foo.tomu.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

private const val ID = "f3K9xQ2mLp7RvT1bN8cZaw"
private const val OP_ID = "Zx9Yw8Vu7Ts6Rq5Po4Nm3L"
private const val NONCE = "AAAAAAAAAAAAAAAA"
private const val ENVELOPE = """{"id":"$OP_ID","n":"$NONCE","c":"AAAA"}"""
private const val SEQUENCED = """{"id":"$OP_ID","n":"$NONCE","c":"AAAA","seq":1}"""

class MessagesTest {
    private val envelope = Envelope(OP_ID, NONCE, "AAAA")

    @Test
    fun `server messages`() {
        val parsed = mapOf(
            """{"type":"ops","doc":"$ID","ops":[$SEQUENCED],"head":2}""" to
                ServerMessage.Ops(ID, listOf(Sequenced(1, envelope)), 2),
            """{"type":"ops","doc":"$ID","ops":[],"head":0}""" to ServerMessage.Ops(ID, emptyList(), 0),
            """{"type":"op","doc":"$ID","seq":3,"op":$ENVELOPE,"extra":1}""" to ServerMessage.LiveOp(ID, 3, envelope),
            """{"type":"ack","doc":"$ID","id":"$OP_ID","seq":4}""" to ServerMessage.Ack(ID, OP_ID, 4),
            """{"type":"pong"}""" to ServerMessage.Pong,
            """{"type":"error","code":"too_large","message":"m"}""" to ServerMessage.Error(null, ErrorCode.TOO_LARGE),
            """{"type":"error","doc":"$ID","code":"rate_limited","message":""}""" to
                ServerMessage.Error(ID, ErrorCode.RATE_LIMITED),
            """{"type":"error","code":"not_found","message":"m"}""" to ServerMessage.Error(null, ErrorCode.NOT_FOUND),
            """{"type":"error","code":"invalid","message":"m"}""" to ServerMessage.Error(null, ErrorCode.INVALID),
            """{"type":"presence","doc":"$ID","count":2}""" to ServerMessage.Presence,
        )
        for ((json, message) in parsed) assertEquals(json, message, parseServerMessage(json))

        val short = ID.dropLast(1)
        val rejected = listOf(
            """{"type":"nope"}""",
            """{"type":"error","code":"nope","message":""}""",
            """{"type":"error","code":"invalid"}""",
            """{"type":"error","doc":null,"code":"invalid","message":""}""",
            """{"type":"pong" """,
            """{"type":pong}""",
            """[{"type":"pong"}]""",
            """{"type":"ops","doc":"$short","ops":[],"head":0}""",
            """{"type":"ops","doc":"$ID","ops":[$ENVELOPE],"head":0}""",
            """{"type":"ops","doc":"$ID","ops":{},"head":0}""",
            """{"type":"ops","doc":"$ID","ops":[],"head":-1}""",
            """{"type":"op","doc":"$ID","seq":"3","op":$ENVELOPE}""",
            """{"type":"op","doc":"$ID","seq":3,"op":{"id":"$OP_ID","n":"AAAA","c":"AAAA"}}""",
            """{"type":"op","doc":"$ID","seq":3,"op":{"id":"$OP_ID","n":"$NONCE","c":""}}""",
            """{"type":"ack","doc":"$ID","id":"x","seq":4}""",
            """{"type":"presence","doc":"$ID","count":1.5}""",
        )
        for (json in rejected) assertNull(json, parseServerMessage(json))
    }

    @Test
    fun `subscribe JSON`() = assertEquals(
        """{"type":"subscribe","docs":[{"doc":"$ID","since":3}]}""",
        ClientMessage.Subscribe(listOf(ID to 3L)).toJson(),
    )

    @Test
    fun `other client messages as JSON`() {
        assertEquals("""{"type":"unsubscribe","docs":["$ID"]}""", ClientMessage.Unsubscribe(listOf(ID)).toJson())
        assertEquals("""{"type":"op","doc":"$ID","op":$ENVELOPE}""", ClientMessage.SendOp(ID, envelope).toJson())
        assertEquals("""{"type":"ping"}""", ClientMessage.Ping.toJson())
        assertEquals(500, MAX_SUBSCRIBE)
    }
}
