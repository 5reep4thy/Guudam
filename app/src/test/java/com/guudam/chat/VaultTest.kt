package com.guudam.chat

import com.guudam.chat.core.Aead
import com.guudam.chat.core.randomBytes
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class VaultTest {
    /** Stands in for the phone's security chip. */
    private class Chip : PhoneKey {
        private var key = randomBytes(32)
        override fun seal(plain: ByteArray) = Aead.seal(key, plain, ByteArray(0))
        override fun open(sealed: ByteArray) = Aead.open(key, sealed, ByteArray(0)) ?: error("sealed by another phone")
        override fun destroy() { key = randomBytes(32) }
    }

    @Test fun `the key opens with the right passphrase, and only on this phone`() {
        val file = Files.createTempDirectory("vault").resolve("vault").toFile(); val chip = Chip()
        val vault = Vault(file, chip)
        val key = vault.create()
        assertFalse(vault.locked); assertArrayEquals(key, vault.open())
        vault.store(key, "correct horse".toCharArray())
        assertTrue(vault.locked); assertNull(vault.open()); assertNull(vault.open("wrong horse".toCharArray()))
        assertArrayEquals(key, vault.open("correct horse".toCharArray()))
        assertThrows(IllegalStateException::class.java) { Vault(file, Chip()).open("correct horse".toCharArray()) }
        vault.store(key, null)
        assertArrayEquals(key, vault.open())
        vault.destroy(); assertFalse(vault.exists)
    }
}
