package com.guudam.chat

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import com.guudam.chat.core.Aead
import com.guudam.chat.core.bytes
import com.guudam.chat.core.fields
import com.guudam.chat.core.randomBytes
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

/** A key that cannot leave the phone. */
interface PhoneKey {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
    fun destroy()
}

/**
 * The random key of the database, kept in a small file. The phone's security chip seals it, so a
 * copy of the phone's storage is of no use elsewhere. With a passphrase it is sealed by that first,
 * and then the chats cannot be read without it, not even on this phone.
 */
class Vault(private val file: File, private val phone: PhoneKey) {
    val exists get() = file.exists()
    val locked get() = read().first

    private fun read(): Triple<Boolean, ByteArray, ByteArray> = DataInputStream(ByteArrayInputStream(file.readBytes())).run {
        Triple(readBoolean(), bytes(), bytes())
    }

    fun create(): ByteArray = randomBytes(32).also { store(it, null) }

    /** Null if the passphrase is wrong. */
    fun open(passphrase: CharArray? = null): ByteArray? {
        val (locked, salt, sealed) = read()
        val inner = phone.open(sealed)
        return if (locked) Aead.open(stretch(passphrase ?: return null, salt), inner, CONTEXT) else inner
    }

    fun store(key: ByteArray, passphrase: CharArray?) {
        val salt = randomBytes(16)
        val inner = if (passphrase == null) key else Aead.seal(stretch(passphrase, salt), key, CONTEXT)
        val data = fields { writeBoolean(passphrase != null); bytes(salt); bytes(phone.seal(inner)) }
        // Written beside it first, so that a crash cannot leave half a file.
        val next = File(file.path + ".new")
        next.outputStream().use { it.write(data); it.fd.sync() }
        check(next.renameTo(file))
    }

    fun destroy() { phone.destroy(); file.delete() }

    private fun stretch(passphrase: CharArray, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(passphrase, salt, ROUNDS, 256)).encoded

    private companion object {
        const val ROUNDS = 600_000
        val CONTEXT = "Guudam vault".toByteArray()
    }
}

/** Kept by the security chip, or by the phone's trusted hardware where there is no such chip. */
class KeystoreKey(private val context: Context) : PhoneKey {
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun key(): SecretKey = store.getKey(NAME, null) as SecretKey? ?: try {
        check(context.packageManager.hasSystemFeature("android.hardware.strongbox_keystore"))
        make(strongBox = true)
    } catch (_: IllegalStateException) { make(false) } catch (_: StrongBoxUnavailableException) { make(false) }

    private fun make(strongBox: Boolean): SecretKey = KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
        init(KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).setIsStrongBoxBacked(strongBox).build())
        generateKey()
    }

    override fun seal(plain: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.ENCRYPT_MODE, key()); iv + doFinal(plain) }
    override fun open(sealed: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, 12)); doFinal(sealed, 12, sealed.size - 12)
    }
    override fun destroy() = store.deleteEntry(NAME)
    private companion object { const val NAME = "guudam" }
}
