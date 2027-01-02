package com.guudam.chat

import android.content.Context
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.guudam.chat.core.Db
import com.guudam.chat.core.Packet
import com.guudam.chat.core.Server
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

const val KEY = "0123456789abcdef0123456789abcdef"

interface TestRelay : AutoCloseable { val server: Server }

/** The site's own server, if it has been built next to this project. */
class RealRelay : TestRelay {
    private val port = ServerSocket(0).use { it.localPort }
    private val data = Files.createTempDirectory("guudam-test").toFile()
    init { File(data, "chat-switch").writeText("on\n") }  // what an admin does on the site
    private val process = ProcessBuilder(program.path).directory(program.parentFile!!.parentFile).redirectErrorStream(true).apply {
        environment().putAll(mapOf("SITE_DATA" to data.path, "SITE_PORT" to "$port", "SITE_CHAT_KEY" to KEY))
    }.start()
    override val server = Server.of("http://127.0.0.1:$port", KEY)!!

    init { check(process.inputStream.bufferedReader().readLine().startsWith("Serving")) }
    override fun close() { process.destroy(); process.waitFor(); data.deleteRecursively() }

    companion object {
        val program = File(System.getProperty("user.dir")!!, "../../../5reep4thy.com/build/5reep4thy-com-backend").canonicalFile
        val available = program.canExecute()
    }
}

/** Does the same as the site's relay, and remembers everything that one could see. */
class WatchingRelay : TestRelay {
    class Seen(val address: ByteString, val packet: ByteString)
    val packets = CopyOnWriteArrayList<Seen>()
    val headers = CopyOnWriteArrayList<Headers>()
    @Volatile var loses: (Int) -> Boolean = { false }  // which packets vanish after the relay said they were passed on
    @Volatile var twice = false
    private val listeners = HashMap<ByteString, MutableSet<WebSocket>>()
    private val web = MockWebServer()
    override val server: Server

    init {
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                headers += request.headers
                if (request.headers["X-Chat-Key"] != KEY) return MockResponse(code = 401)
                return MockResponse.Builder().webSocketUpgrade(Phone()).build()
            }
        }
        web.start()
        server = Server.of("http://127.0.0.1:${web.port}", KEY)!!
    }

    private inner class Phone : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = synchronized(listeners) {
            when (bytes[0].toInt()) {
                1 -> { listeners.getOrPut(bytes.substring(1)) { mutableSetOf() } += webSocket }
                2 -> { listeners[bytes.substring(1)]?.remove(webSocket) }
                3 -> {
                    val address = bytes.substring(5, 37)
                    packets += Seen(address, bytes.substring(37))
                    val to = listeners[address].orEmpty().filter { it !== webSocket }
                    if (!loses(packets.size)) to.forEach { other -> repeat(if (twice) 2 else 1) { other.send((byteArrayOf(3) + bytes.substring(5).toByteArray()).toByteString()) } }
                    webSocket.send((byteArrayOf(4) + bytes.substring(1, 5).toByteArray() + (if (to.isEmpty()) 0 else 1).toByte()).toByteString())
                }
            }
            Unit
        }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = gone(webSocket)
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) = gone(webSocket)
        private fun gone(socket: WebSocket) = synchronized(listeners) { listeners.values.forEach { it.remove(socket) } }
    }
    override fun close() = web.close()
}

/** Like the app's, but not encrypted: SQLCipher is made for phones only. */
fun testDb(file: File? = null): Db {
    val context = ApplicationProvider.getApplicationContext<Context>()
    return Db(FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(context).name(file?.path).callback(Db.Schema).build()))
}
