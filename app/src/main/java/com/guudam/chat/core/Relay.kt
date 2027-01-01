package com.guudam.chat.core

import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

enum class Link { OFF, CONNECTING, ON, REFUSED }

/**
 * The connection to the site's relay. It names no account and no device: everyone sends the same
 * key and the same headers. Through Tor, the site does not see where the phone is either.
 */
class Relay(private val events: Events) {
    interface Events {
        fun connected()
        fun disconnected()
        fun packet(address: ByteString, packet: ByteArray)
        fun answer(tag: Int, passed: Boolean)
    }

    val link = MutableStateFlow(Link.OFF)
    private var socket: WebSocket? = null
    private var client: OkHttpClient? = null

    @Synchronized
    fun connect(server: Server, tor: Boolean) {
        disconnect()
        link.value = Link.CONNECTING
        val builder = OkHttpClient.Builder()
            .pingInterval(30, TimeUnit.SECONDS)
            .connectTimeout(if (tor) 60 else 15, TimeUnit.SECONDS)
            .connectionSpecs(if (server.url.startsWith("https")) listOf(ConnectionSpec.RESTRICTED_TLS) else listOf(ConnectionSpec.CLEARTEXT))
        // The name is looked up by Tor as well. If Tor is not running this fails, and never goes around it.
        if (tor) builder.proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved("127.0.0.1", 9050)))
        val request = Request.Builder().url(server.url + "/api/chat").header("X-Chat-Key", server.key).header("User-Agent", "Guudam").build()
        client = builder.build().also { socket = it.newWebSocket(request, Listener()) }
    }

    @Synchronized
    fun disconnect() {
        socket?.cancel()
        socket = null
        client?.dispatcher?.executorService?.shutdown()
        client = null
        link.value = Link.OFF
    }

    fun listen(address: ByteArray) = send(ByteBuffer.allocate(33).put(1).put(address))
    fun ignore(address: ByteArray) = send(ByteBuffer.allocate(33).put(2).put(address))
    fun pass(tag: Int, address: ByteArray, packet: ByteArray) =
        send(ByteBuffer.allocate(37 + Packet.SIZE).put(3).putInt(tag).put(address).put(packet))

    @Synchronized
    private fun send(bytes: ByteBuffer): Boolean = link.value == Link.ON && socket?.send(bytes.array().toByteString()) == true

    private inner class Listener : WebSocketListener() {
        private fun ours(socket: WebSocket, run: () -> Unit) {
            synchronized(this@Relay) { if (socket !== this@Relay.socket) return }
            run()
        }
        override fun onOpen(webSocket: WebSocket, response: Response) = ours(webSocket) { link.value = Link.ON; events.connected() }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = ours(webSocket) {
            when {
                bytes.size == 33 + Packet.SIZE && bytes[0].toInt() == 3 -> events.packet(bytes.substring(1, 33), bytes.substring(33).toByteArray())
                bytes.size == 6 && bytes[0].toInt() == 4 -> events.answer(bytes.asByteBuffer().getInt(1), bytes[5].toInt() == 1)
            }
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = ended(webSocket, Link.OFF)
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
            ended(webSocket, if (response != null && response.code in listOf(401, 404)) Link.REFUSED else Link.OFF)
        private fun ended(webSocket: WebSocket, state: Link) = ours(webSocket) {
            disconnect()
            link.value = state
            events.disconnected()
        }
    }
}
