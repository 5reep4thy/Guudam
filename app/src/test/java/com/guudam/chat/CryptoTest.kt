package com.guudam.chat

import com.guudam.chat.core.*
import org.junit.Assert.*
import org.junit.Test
import org.signal.libsignal.protocol.DuplicateMessageException
import org.signal.libsignal.protocol.InvalidKeyException
import org.signal.libsignal.protocol.message.PreKeySignalMessage

class CryptoTest {
    private fun met(): kotlin.Pair<Pair, Pair> {
        val host = Pair.create(Role.HOST); val guest = Pair.create(Role.GUEST)
        guest.begin(host.publicKeys(1))
        val hello = guest.encrypt(Letter.Hello(ByteArray(32), "Binu").encode(Letter.FIRST_SIZE))
        assertTrue(hello.first && hello.bytes.size <= Packet.ROOM)
        host.decrypt(true, hello.bytes)
        return host to guest
    }

    @Test fun `a session starts with ML-KEM and goes on with the post-quantum ratchet`() {
        val host = Pair.create(Role.HOST); val guest = Pair.create(Role.GUEST)
        guest.begin(host.publicKeys(1))
        val hello = guest.encrypt(ByteArray(10))
        assertEquals("version 4 is PQXDH", 4, PreKeySignalMessage(hello.bytes).messageVersion)
        // An ML-KEM-1024 ciphertext alone is 1568 bytes.
        assertTrue(hello.bytes.size > 1568)
        host.decrypt(true, hello.bytes)
        // The ratchet's own ML-KEM keys travel in small pieces beside each message, in field 5.
        val message = host.encrypt(ByteArray(0))
        assertFalse(message.first)
        assertTrue("carries post-quantum ratchet data", SignalFields.read(message.bytes).any { it.first == 5 && it.second > 0 })
    }

    @Test fun `every part fits into a packet, for long enough to go through several ratchet turns`() {
        var (host, guest) = met()
        repeat(150) {
            for ((from, to) in listOf(host to guest, guest to host)) {
                val plain = Letter.Part("0".repeat(32), 1, 2, randomBytes(Letter.PART)).encode()
                val sealed = from.encrypt(plain)
                assertTrue("${sealed.bytes.size}", sealed.bytes.size <= Packet.ROOM)
                assertArrayEquals(plain, to.decrypt(false, sealed.bytes))
            }
            if (it % 50 == 0) { host = Pair.load(Role.HOST, host.save()); guest = Pair.load(Role.GUEST, guest.save()) }
        }
    }

    @Test fun `changed keys and messages are refused, and nothing can be read twice`() {
        val host = Pair.create(Role.HOST)
        val keys = host.publicKeys(1)
        val forged = keys.clone().also { it[it.size - 400] = (it[it.size - 400] + 1).toByte() }  // in the ML-KEM key
        assertThrows(InvalidKeyException::class.java) { Pair.create(Role.GUEST).begin(forged) }

        val (a, b) = met()
        val sealed = a.encrypt(ByteArray(50))
        val changed = sealed.bytes.clone().also { it[it.size - 20] = (it[it.size - 20] + 1).toByte() }
        assertThrows(Exception::class.java) { b.decrypt(false, changed) }
        b.decrypt(false, sealed.bytes)
        assertThrows(DuplicateMessageException::class.java) { b.decrypt(false, sealed.bytes) }
        assertEquals(a.safetyNumber(), b.safetyNumber())
        assertNotEquals(a.safetyNumber(), met().first.safetyNumber())
    }

    @Test fun `packets open only with the right key at the right address`() {
        val route = Route(randomBytes(32)); val key = route.key(Role.HOST); val address = route.address(Role.HOST, 5)
        val packet = Packet.seal(key, address, Packet.Kind.AWAKE, byteArrayOf(1, 2))
        assertEquals(Packet.SIZE, packet.size)
        assertArrayEquals(byteArrayOf(1, 2), Packet.open(key, address, packet)!!.body)
        assertNull(Packet.open(key, route.address(Role.HOST, 6), packet))
        assertNull(Packet.open(route.key(Role.GUEST), address, packet))
        assertNull(Packet.open(key, address, packet.copyOf(100)))
        assertEquals(6, listOf(4L, 5L, 6L).flatMap { h -> Role.entries.map { route.address(it, h).hex() } }.toSet().size)
    }

    @Test fun `invites and addresses are checked`() {
        val server = Server.of("Example.ts.net/", KEY)!!
        assertEquals("https://example.ts.net", server.url)
        val invite = Invite(server, randomBytes(32), 1_900_000_000_000)
        val again = Invite.parse("Join me: " + invite.text() + "\nsee you")!!
        assertEquals(server, again.server); assertEquals(invite.expires, again.expires); assertArrayEquals(invite.secret, again.secret)
        for (bad in listOf("", "guudam://join/", "guudam://join/AAAA", "guudam://join/%%%", invite.text().dropLast(50))) assertNull(bad, Invite.parse(bad))
        Server.allowPlain = false
        for (bad in listOf("http://example.com", "https://a b", "https://user@host", "https://host/path", "")) assertNull(bad, Server.of(bad, KEY))
        assertNull(Server.of("example.com", "short"))
    }

    @Test fun `broken items are ignored`() {
        val text = Item.Text(5, 60, "", "hi").encode()
        assertEquals("hi", (Item.decode(text) as Item.Text).text)
        for (size in 0 until text.size) assertNull(Item.decode(text.copyOf(size)).takeIf { size < text.size - 1 && it != null && (it as Item.Text).text == "hi" })
        assertNull(Item.decode(byteArrayOf(99)))
        repeat(2000) { Item.decode(randomBytes(40)); Letter.decode(randomBytes(40)) }
    }
}

/** Reads the top level of a Signal message: one version byte, protobuf fields, and an 8-byte MAC. */
private object SignalFields {
    fun read(bytes: ByteArray): List<kotlin.Pair<Int, Int>> {
        var at = 1
        fun number(): Int { var n = 0; var shift = 0; while (true) { val b = bytes[at++].toInt(); n = n or ((b and 127) shl shift); if (b >= 0) return n; shift += 7 } }
        return buildList {
            while (at < bytes.size - 8) {
                val tag = number()
                if (tag and 7 == 2) { val size = number(); at += size; add((tag shr 3) to size) } else add((tag shr 3) to number())
            }
        }
    }
}
