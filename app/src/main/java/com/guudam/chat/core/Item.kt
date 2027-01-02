package com.guudam.chat.core

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException

/** One thing that a phone tells the other, once whole. Long ones travel in several parts. */
sealed class Item {
    data class Text(val sent: Long, val ttl: Int, val replyTo: String, val text: String) : Item()
    class Photo(val sent: Long, val ttl: Int, val width: Int, val height: Int, val caption: String, val jpeg: ByteArray) : Item()
    data class React(val to: String, val emoji: String) : Item()
    data class Delete(val message: String) : Item()
    data class Timer(val ttl: Int) : Item()
    data class Read(val messages: List<String>) : Item()
    data class Name(val name: String) : Item()

    fun encode(): ByteArray = fields {
        when (val item = this@Item) {
            is Text -> { writeByte(1); writeLong(item.sent); writeInt(item.ttl); writeUTF(item.replyTo); bytes(item.text.toByteArray()) }
            is Photo -> {
                writeByte(2); writeLong(item.sent); writeInt(item.ttl); writeInt(item.width); writeInt(item.height)
                bytes(item.caption.toByteArray()); bytes(item.jpeg)
            }
            is React -> { writeByte(3); writeUTF(item.to); writeUTF(item.emoji) }
            is Delete -> { writeByte(4); writeUTF(item.message) }
            is Timer -> { writeByte(5); writeInt(item.ttl) }
            is Read -> { writeByte(6); writeShort(item.messages.size); item.messages.forEach(::writeUTF) }
            is Name -> { writeByte(NAME); writeUTF(item.name) }
        }
    }

    companion object {
        const val MAX_TEXT = 20_000
        const val MAX_NAME = 40
        const val NAME = 7
        const val MAX_TTL = 30 * 86_400

        /** Null if it is broken, or of a kind that a newer version added. */
        fun decode(data: ByteArray): Item? = try {
            DataInputStream(ByteArrayInputStream(data)).run {
                fun ttl() = readInt().coerceIn(0, MAX_TTL)
                when (readByte().toInt()) {
                    1 -> Text(readLong(), ttl(), readUTF(), String(bytes()).take(MAX_TEXT))
                    2 -> Photo(readLong(), ttl(), readInt().coerceIn(1, 8192), readInt().coerceIn(1, 8192), String(bytes()).take(MAX_TEXT), bytes())
                    3 -> React(readUTF(), readUTF().take(16))
                    4 -> Delete(readUTF())
                    5 -> Timer(ttl())
                    6 -> Read(List(readUnsignedShort()) { readUTF() })
                    NAME -> Name(readUTF().filterNot(Char::isISOControl).trim().take(MAX_NAME))
                    else -> null
                }
            }
        } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }
    }
}

/** What one Signal message holds. Always padded to the same length before it is encrypted. */
sealed class Letter {
    /** The guest's first message, with the secret that all later addresses come from. */
    class Hello(val root: ByteArray, val name: String) : Letter()
    /** Which parts arrived. */
    class Got(val parts: List<kotlin.Pair<String, Int>>) : Letter()
    class Part(val item: String, val index: Int, val count: Int, val data: ByteArray) : Letter()

    fun encode(size: Int = SIZE): ByteArray = fields {
        when (val letter = this@Letter) {
            is Hello -> { writeByte(1); write(letter.root); writeUTF(letter.name) }
            is Got -> { writeByte(2); writeByte(letter.parts.size); letter.parts.forEach { (item, index) -> writeUTF(item); writeShort(index) } }
            is Part -> { writeByte(3); writeUTF(letter.item); writeShort(letter.index); writeShort(letter.count); bytes(letter.data) }
        }
    }.also { check(it.size <= size) { "does not fit: ${it.size}" } }.copyOf(size)

    companion object {
        const val SIZE = 3700
        const val FIRST_SIZE = 400  // the first message also carries a large ML-KEM ciphertext
        const val PART = SIZE - 64
        const val MAX_GOT = 90
        const val MAX_PARTS = 1200  // about 4 MB

        fun decode(data: ByteArray): Letter? = try {
            DataInputStream(ByteArrayInputStream(data)).run {
                when (readByte().toInt()) {
                    1 -> Hello(ByteArray(32).also(::readFully), readUTF().filterNot(Char::isISOControl).trim().take(Item.MAX_NAME))
                    2 -> Got(List(readUnsignedByte()) { readUTF() to readUnsignedShort() })
                    3 -> Part(readUTF(), readUnsignedShort(), readUnsignedShort(), bytes())
                        .takeIf { it.item.matches(ID) && it.count in 1..MAX_PARTS && it.index < it.count }
                    else -> null
                }
            }
        } catch (_: IOException) { null } catch (_: IllegalArgumentException) { null }

        private val ID = Regex("[0-9a-f]{32}")
    }
}
