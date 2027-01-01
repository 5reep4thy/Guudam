package com.guudam.chat.core

import org.signal.libsignal.protocol.kdf.HKDF
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

val random = SecureRandom()
fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)
fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

/** AES-256-GCM with a random nonce in front. 256-bit keys stay safe against quantum computers. */
object Aead {
    const val OVERHEAD = 12 + 16

    fun seal(key: ByteArray, plain: ByteArray, context: ByteArray): ByteArray {
        val nonce = randomBytes(12)
        return nonce + cipher(Cipher.ENCRYPT_MODE, key, nonce, context).doFinal(plain)
    }

    fun open(key: ByteArray, sealed: ByteArray, context: ByteArray): ByteArray? = try {
        if (sealed.size < OVERHEAD) null
        else cipher(Cipher.DECRYPT_MODE, key, sealed.copyOf(12), context).doFinal(sealed, 12, sealed.size - 12)
    } catch (_: GeneralSecurityException) {
        null
    }

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray, context: ByteArray) =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(context)
        }
}

/** Who made the invite. The two sides listen at different addresses. */
enum class Role { HOST, GUEST;
    val other get() = if (this == HOST) GUEST else HOST
}

/**
 * Every packet that the relay sees is exactly [SIZE] bytes of what looks like noise. The type and
 * length of what is inside, and the counters of the Signal session, are sealed as well.
 */
object Packet {
    const val SIZE = 4096
    const val ROOM = SIZE - Aead.OVERHEAD - 3

    enum class Kind { NOTHING, AWAKE, SIGNAL, SIGNAL_FIRST, ASK, KEYS }
    class Opened(val kind: Kind, val body: ByteArray)

    fun seal(key: ByteArray, address: ByteArray, kind: Kind, body: ByteArray = ByteArray(0)): ByteArray {
        require(body.size <= ROOM) { "does not fit: ${body.size}" }
        val plain = ByteBuffer.allocate(3 + ROOM).put(kind.ordinal.toByte()).putShort(body.size.toShort()).put(body).array()
        return Aead.seal(key, plain, address)
    }

    fun open(key: ByteArray, address: ByteArray, packet: ByteArray): Opened? {
        if (packet.size != SIZE) return null
        val plain = ByteBuffer.wrap(Aead.open(key, packet, address) ?: return null)
        val kind = Kind.entries.getOrNull(plain.get().toInt()) ?: return null
        val size = plain.short.toInt()
        if (size !in 0..ROOM) return null
        return Opened(kind, ByteArray(size).also { plain.get(it) })
    }
}

/**
 * Where the packets of one chat go, and the key around them, from a secret that only the two
 * phones have. Addresses change every hour and cannot be linked without the secret.
 */
class Route(private val secret: ByteArray, private val fixed: Boolean = false) {
    fun key(to: Role) = derive("packets for $to")
    fun address(to: Role, hour: Long) = derive(if (fixed) "meeting $to" else "address $to $hour")
    fun listening(me: Role, now: Long): List<ByteArray> {
        if (fixed) return listOf(address(me, 0))
        val hour = now / HOUR  // the hours around it too, as clocks differ
        return listOf(hour, hour - 1, hour + 1).map { address(me, it) }
    }

    private fun derive(what: String): ByteArray = HKDF.deriveSecrets(secret, "Guudam 1 $what".toByteArray(), 32)

    companion object { const val HOUR = 3_600_000L }
}
