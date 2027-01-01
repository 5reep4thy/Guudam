package com.guudam.chat.core

import org.signal.libsignal.protocol.IdentityKey
import org.signal.libsignal.protocol.IdentityKeyPair
import org.signal.libsignal.protocol.InvalidKeyIdException
import org.signal.libsignal.protocol.NoSessionException
import org.signal.libsignal.protocol.SessionBuilder
import org.signal.libsignal.protocol.SessionCipher
import org.signal.libsignal.protocol.SignalProtocolAddress
import org.signal.libsignal.protocol.ecc.ECKeyPair
import org.signal.libsignal.protocol.ecc.ECPublicKey
import org.signal.libsignal.protocol.fingerprint.NumericFingerprintGenerator
import org.signal.libsignal.protocol.groups.state.SenderKeyRecord
import org.signal.libsignal.protocol.kem.KEMKeyPair
import org.signal.libsignal.protocol.kem.KEMKeyType
import org.signal.libsignal.protocol.kem.KEMPublicKey
import org.signal.libsignal.protocol.message.CiphertextMessage
import org.signal.libsignal.protocol.message.PreKeySignalMessage
import org.signal.libsignal.protocol.message.SignalMessage
import org.signal.libsignal.protocol.state.IdentityKeyStore
import org.signal.libsignal.protocol.state.KyberPreKeyRecord
import org.signal.libsignal.protocol.state.PreKeyBundle
import org.signal.libsignal.protocol.state.PreKeyRecord
import org.signal.libsignal.protocol.state.SessionRecord
import org.signal.libsignal.protocol.state.SignalProtocolStore
import org.signal.libsignal.protocol.state.SignedPreKeyRecord
import org.signal.libsignal.protocol.util.KeyHelper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.UUID

/**
 * This phone's keys for one chat, and Signal's protocol run with them: PQXDH to start (X25519 with
 * ML-KEM, called Kyber here) and the Triple Ratchet for every message. All the cryptography is
 * Signal's own library. No key is shared between chats, so two contacts cannot tell that they
 * talk to the same person.
 *
 * Changes are only in memory until [save] is stored.
 */
class Pair private constructor(
    private val role: Role,
    private val identity: IdentityKeyPair,
    private val registration: Int,
    private var remote: IdentityKey? = null,
    private var session: SessionRecord? = null,
    private var oneTime: PreKeyRecord? = null,
    private var signed: SignedPreKeyRecord? = null,
    private var kyber: KyberPreKeyRecord? = null,
) {
    private fun address(role: Role) = SignalProtocolAddress(role.name, 1)
    private val cipher get() = SessionCipher(store, address(role.other), address(role))

    class Sealed(val first: Boolean, val bytes: ByteArray)

    fun encrypt(plain: ByteArray): Sealed = cipher.encrypt(plain).let {
        Sealed(it.type == CiphertextMessage.PREKEY_TYPE, it.serialize())
    }

    fun decrypt(first: Boolean, bytes: ByteArray): ByteArray =
        if (first) cipher.decrypt(PreKeySignalMessage(bytes)) else cipher.decrypt(SignalMessage(bytes))

    /** The public keys for whoever accepts the invite. The host's side makes them once. */
    fun publicKeys(now: Long): ByteArray {
        if (signed == null) {
            val ec = ECKeyPair.generate()
            val kem = KEMKeyPair.generate(KEMKeyType.KYBER_1024)
            oneTime = PreKeyRecord(1, ECKeyPair.generate())
            signed = SignedPreKeyRecord(1, now, ec, identity.privateKey.calculateSignature(ec.publicKey.serialize()))
            kyber = KyberPreKeyRecord(1, now, kem, identity.privateKey.calculateSignature(kem.publicKey.serialize()))
        }
        return fields {
            writeInt(registration)
            bytes(identity.publicKey.serialize()); bytes(oneTime!!.keyPair.publicKey.serialize())
            bytes(signed!!.keyPair.publicKey.serialize()); bytes(signed!!.signature)
            bytes(kyber!!.keyPair.publicKey.serialize()); bytes(kyber!!.signature)
        }
    }

    /** Starts the session from the host's public keys. Throws if a signature is wrong. */
    fun begin(publicKeys: ByteArray) = DataInputStream(ByteArrayInputStream(publicKeys)).run {
        val registration = readInt()
        val identity = IdentityKey(bytes())
        val bundle = PreKeyBundle(registration, 1, 1, ECPublicKey(bytes()), 1, ECPublicKey(bytes()), bytes(), identity, 1, KEMPublicKey(bytes()), bytes())
        SessionBuilder(store, address(role.other), address(role)).process(bundle)
    }

    /** The same 60 digits on both phones, unless someone sits in between. */
    fun safetyNumber(): String? = remote?.let {
        NumericFingerprintGenerator(5200)
            .createFor(2, role.name.toByteArray(), identity.publicKey, role.other.name.toByteArray(), it)
            .displayableFingerprint.displayText
    }

    fun save(): ByteArray = fields {
        writeByte(1); writeInt(registration); bytes(identity.serialize())
        for (part in listOf(remote?.serialize(), session?.serialize(), oneTime?.serialize(), signed?.serialize(), kyber?.serialize()))
            bytes(part ?: ByteArray(0))
    }

    private val store = object : SignalProtocolStore {
        override fun getIdentityKeyPair() = identity
        override fun getLocalRegistrationId() = registration
        override fun saveIdentity(address: SignalProtocolAddress, key: IdentityKey): IdentityKeyStore.IdentityChange {
            check(remote == null || remote == key) { "the other side's key changed" }
            remote = key
            return IdentityKeyStore.IdentityChange.NEW_OR_UNCHANGED
        }
        // A chat belongs to one key for good. Someone with a new phone needs a new invite.
        override fun isTrustedIdentity(address: SignalProtocolAddress, key: IdentityKey, direction: IdentityKeyStore.Direction) =
            remote == null || remote == key
        override fun getIdentity(address: SignalProtocolAddress) = remote

        // A copy, as the library changes the record that it is given.
        override fun loadSession(address: SignalProtocolAddress): SessionRecord? = session?.let { SessionRecord(it.serialize()) }
        override fun loadExistingSessions(addresses: List<SignalProtocolAddress>) =
            listOf(loadSession(addresses.single()) ?: throw NoSessionException("none"))
        override fun getSubDeviceSessions(name: String) = emptyList<Int>()
        override fun storeSession(address: SignalProtocolAddress, record: SessionRecord) { session = record }
        override fun containsSession(address: SignalProtocolAddress) = session != null
        override fun deleteSession(address: SignalProtocolAddress) { session = null }
        override fun deleteAllSessions(name: String) { session = null }

        override fun loadPreKey(id: Int) = oneTime ?: throw InvalidKeyIdException("used")
        override fun storePreKey(id: Int, record: PreKeyRecord) { oneTime = record }
        override fun containsPreKey(id: Int) = oneTime != null
        override fun removePreKey(id: Int) { oneTime = null }

        override fun loadSignedPreKey(id: Int) = signed ?: throw InvalidKeyIdException("used")
        override fun loadSignedPreKeys() = listOfNotNull(signed)
        override fun storeSignedPreKey(id: Int, record: SignedPreKeyRecord) { signed = record }
        override fun containsSignedPreKey(id: Int) = signed != null
        override fun removeSignedPreKey(id: Int) { signed = null }

        override fun loadKyberPreKey(id: Int) = kyber ?: throw InvalidKeyIdException("used")
        override fun loadKyberPreKeys() = listOfNotNull(kyber)
        override fun storeKyberPreKey(id: Int, record: KyberPreKeyRecord) { kyber = record }
        override fun containsKyberPreKey(id: Int) = kyber != null
        // Only one person can ever use an invite, so all its keys go at once.
        override fun markKyberPreKeyUsed(id: Int, signedId: Int, base: ECPublicKey) { kyber = null; signed = null }

        override fun storeSenderKey(address: SignalProtocolAddress, id: UUID, record: SenderKeyRecord) = error("no groups")
        override fun loadSenderKey(address: SignalProtocolAddress, id: UUID): SenderKeyRecord = error("no groups")
    }

    companion object {
        fun create(role: Role) = Pair(role, IdentityKeyPair.generate(), KeyHelper.generateRegistrationId(false))

        fun load(role: Role, saved: ByteArray): Pair = DataInputStream(ByteArrayInputStream(saved)).run {
            check(readByte().toInt() == 1)
            val registration = readInt()
            val identity = IdentityKeyPair(bytes())
            fun <T> part(make: (ByteArray) -> T) = bytes().takeIf { it.isNotEmpty() }?.let(make)
            Pair(role, identity, registration, part(::IdentityKey), part(::SessionRecord), part(::PreKeyRecord), part(::SignedPreKeyRecord), part(::KyberPreKeyRecord))
        }
    }
}

internal fun fields(write: DataOutputStream.() -> Unit): ByteArray =
    ByteArrayOutputStream().also { DataOutputStream(it).write() }.toByteArray()
internal fun DataOutputStream.bytes(value: ByteArray) { writeInt(value.size); write(value) }
internal fun DataInputStream.bytes(): ByteArray {
    val size = readInt()
    require(size in 0..available()) { "broken" }
    return ByteArray(size).also(::readFully)
}
