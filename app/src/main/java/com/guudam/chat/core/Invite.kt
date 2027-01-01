package com.guudam.chat.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.Base64

/**
 * What one person shows another to start a chat: where the relay is, its key, and a secret that
 * works once. The secret also proves to each side that the other saw the invite.
 */
class Invite(val server: Server, val secret: ByteArray, val expires: Long) {
    fun text(): String {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).run {
            writeByte(1); write(secret); writeInt((expires / 1000).toInt()); writeUTF(server.url); writeUTF(server.key)
        }
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
    }

    companion object {
        const val PREFIX = "guudam://join/"
        const val LASTS = 24 * 3_600_000L

        fun parse(text: String): Invite? = try {
            val code = text.substringAfter(PREFIX, "").takeWhile { !it.isWhitespace() }
            val input = DataInputStream(ByteArrayInputStream(Base64.getUrlDecoder().decode(code)))
            if (code.isEmpty() || input.readByte().toInt() != 1) null
            else {
                val secret = ByteArray(32).also(input::readFully)
                val expires = (input.readInt().toLong() and 0xffffffffL) * 1000
                Server.of(input.readUTF(), input.readUTF())?.let { Invite(it, secret, expires) }
            }
        } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
    }
}

/** The relay: the site's address and the key that everyone who uses it shares. */
data class Server(val url: String, val key: String) {
    companion object {
        var allowPlain = false  // only for trying things out on one computer

        fun of(address: String, key: String): Server? {
            var url = address.trim().trimEnd('/')
            if (!url.contains("://")) url = "https://$url"
            val host = url.substringAfter("://")
            val safe = url.startsWith("https://") || (allowPlain && url.startsWith("http://"))
            if (!safe || !host.matches(Regex("[A-Za-z0-9.-]+(:[0-9]{1,5})?"))) return null
            if (!key.trim().matches(Regex("[\\x21-\\x7e]{24,200}"))) return null
            return Server(url.lowercase(), key.trim())
        }
    }
}
