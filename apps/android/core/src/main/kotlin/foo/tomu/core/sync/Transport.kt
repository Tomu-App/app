// The network as the sync engine sees it, so that tests can replace it.
package foo.tomu.core.sync

interface Transport {
    /** Starts opening a WebSocket. May throw. */
    fun connect(url: String, listener: SocketListener): Socket

    /** A POST without a body. Returns the HTTP status; throws IOException if there is no response. */
    suspend fun post(url: String): Int
}

interface Socket {
    /** False if the socket does not take the message. */
    fun send(text: String): Boolean

    fun close()
}

/** Called from any thread. */
interface SocketListener {
    fun onOpen()

    fun onMessage(text: String)

    /**
     * The socket is gone: closed by either side, failed, or never opened. A failed attempt must be reported too, this
     * is what starts the reconnect. The report may come late, or from inside [Socket.close]: [Connection] ignores the
     * reports of a socket it has given up. It does not wait for one either, a half-open socket may never send it.
     */
    fun onClose()
}
