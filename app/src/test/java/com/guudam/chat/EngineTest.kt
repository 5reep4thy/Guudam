package com.guudam.chat

import com.guudam.chat.core.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/** Two or three phones that talk over a relay. The classes at the end run at the same time. */
@Config(sdk = [34], application = android.app.Application::class)
abstract class Phones(private val real: Boolean) {
    protected lateinit var relay: TestRelay
    protected val watching get() = relay as WatchingRelay
    private val phones = ArrayList<Engine>()
    @Volatile protected var ahead = 0L
    private val clock = { System.currentTimeMillis() + ahead }

    @Before fun start() {
        assumeTrue("the site's server is not built", !real || RealRelay.available)
        Server.allowPlain = true
        relay = if (real) RealRelay() else WatchingRelay()
    }
    @After fun stop() { runBlocking { phones.forEach { runCatching { it.close() } } }; if (::relay.isInitialized) relay.close() }

    protected fun phone(name: String, db: Db = testDb(), arrived: (Long) -> Unit = {}) = Engine(db, arrived, clock).also {
        phones += it
        runBlocking { it.set("name", name) }
        it.run(true)
    }
    protected suspend fun <T> kotlinx.coroutines.flow.Flow<T>.until(what: String, ms: Long = 15_000, check: (T) -> Boolean): T {
        var last: T? = null
        return withTimeoutOrNull(ms) { first { last = it; check(it) } } ?: throw AssertionError("timed out waiting for $what; last: $last")
    }
    protected suspend fun Engine.texts(chat: Long, count: Int) = messages(chat, 500).until("$count messages") { list -> list.count { it.kind != Kind.NOTE } == count }.filter { it.kind != Kind.NOTE }.reversed()
    protected suspend fun join(a: Engine, b: Engine): kotlin.Pair<Long, Long> {
        a.setServer(relay.server)
        val host = a.invite()
        val guest = b.accept(Invite.parse(host.invite)!!)!!
        b.chat(guest.id).until("the guest's side") { it?.stage == Stage.OPEN }
        a.chat(host.id).until("the host's side") { it!!.stage >= Stage.GREETED }
        return host.id to guest.id
    }
}

abstract class TalkTests(real: Boolean) : Phones(real) {
    @Test fun `two phones meet, agree on a safety number and talk`() = runBlocking {
        val heard = CopyOnWriteArrayList<Long>()
        val a = phone("Asha"); val b = phone("Binu", arrived = { heard += it })
        val (ab, ba) = join(a, b)
        val atA = a.chat(ab).first()!!; val atB = b.chat(ba).until("the name") { it!!.name == "Asha" }!!
        assertEquals("Binu", atA.name)
        assertEquals(60, atA.safety.length)
        assertEquals(atA.safety, atB.safety)
        a.sendText(ab, "നമസ്കാരം 👋"); b.texts(ba, 1)
        b.sendText(ba, "hello back"); b.sendText(ba, "x".repeat(15_000))
        val got = a.texts(ab, 3)
        assertEquals(listOf("നമസ്കാരം 👋", "hello back", "x".repeat(15_000)), got.map { it.text })
        b.messages(ba, 9).until("the confirmations") { list -> list.filter { it.mine }.all { it.state == Sent.ARRIVED } }
        assertEquals(listOf(ba), heard.toList())
        assertEquals(1, b.chat(ba).first()!!.unread)
        // Nothing waits on either phone any more.
        Unit
    }

    @Test fun `a new name reaches the chats that exist, unless they gave their own`() = runBlocking {
        val a = phone(""); val b = phone("Binu"); val c = phone("Chitra")
        val (ab, ba) = join(a, b); val (ac, ca) = join(a, c)
        assertEquals("", b.chat(ba).first()!!.name)
        a.setName(" Asha "); b.chat(ba).until("the host's name") { it!!.name == "Asha" }; c.chat(ca).until("the host's name") { it!!.name == "Asha" }
        b.setName("Binu M"); a.chat(ab).until("the guest's name") { it!!.name == "Binu M" }
        b.rename(ba, "My friend")
        // While they are away, only the last of several names waits for them.
        c.run(false); Thread.sleep(300)
        a.setName("First"); a.setName("Second")
        c.run(true); c.chat(ca).until("the last name", 30_000) { assertNotEquals("First", it!!.name); it.name == "Second" }
        a.sendText(ab, "hello"); b.texts(ba, 1)
        assertEquals("My friend", b.chat(ba).first()!!.name)
        assertEquals("Chitra", a.chat(ac).first()!!.name)
    }

    @Test fun `a photo arrives whole`() = runBlocking {
        val a = phone("Asha"); val b = phone("Binu")
        val (ab, ba) = join(a, b)
        val jpeg = randomBytes(700_000)
        a.sendPhoto(ab, jpeg, 1600, 1200, "the boat")
        val got = b.messages(ba, 9).until("the photo", 40_000) { list -> list.any { it.kind == Kind.PHOTO } }.first { it.kind == Kind.PHOTO }
        assertArrayEquals(jpeg, b.photo(got.id))
        assertEquals("the boat", got.text)
    }

    @Test fun `addresses change every hour and the chat goes on`() = runBlocking {
        val a = phone("Asha"); val b = phone("Binu")
        val (ab, ba) = join(a, b)
        a.sendText(ab, "now"); b.texts(ba, 1)
        ahead = 5 * Route.HOUR
        Thread.sleep(1500)  // both notice
        a.sendText(ab, "five hours later")
        assertEquals("five hours later", b.texts(ba, 2).last().text)
    }

    @Test fun `chats survive a restart`() = runBlocking {
        val folder = Files.createTempDirectory("guudam-restart").toFile()
        val a = phone("Asha"); val first = phone("Binu", testDb(folder.resolve("b.db")))
        val (ab, ba) = join(a, first)
        a.sendText(ab, "before"); first.texts(ba, 1)
        first.close()
        a.sendText(ab, "meanwhile")
        val again = phone("Binu", testDb(folder.resolve("b.db")))
        assertEquals(listOf("before", "meanwhile"), again.texts(ba, 2).map { it.text })
        again.sendText(ba, "back"); a.texts(ab, 3)
        folder.deleteRecursively()
        Unit
    }
}

abstract class RulesTests(real: Boolean) : Phones(real) {
    @Test fun `a message waits on the sender's phone until the other one is back`() = runBlocking {
        val a = phone("Asha"); val b = phone("Binu")
        val (ab, ba) = join(a, b)
        a.sendText(ab, "first"); b.texts(ba, 1)
        b.run(false)
        Thread.sleep(300)
        repeat(20) { a.sendText(ab, "while away $it") }
        a.away.until("noticing that nobody is there") { ab in it }
        assertEquals(1, b.texts(ba, 1).size)
        b.run(true)
        assertEquals(listOf("first") + List(20) { "while away $it" }, b.texts(ba, 21).map { it.text })
        a.messages(ab, 50).until("all arrived") { list -> list.all { it.kind == Kind.NOTE || it.state == Sent.ARRIVED } }
        Unit
    }

    @Test fun `reactions, replies, timers, receipts and deleting for both`() = runBlocking {
        val a = phone("Asha"); val b = phone("Binu")
        val (ab, ba) = join(a, b)
        a.sendText(ab, "one"); a.sendText(ab, "two")
        val (one, two) = b.texts(ba, 2)
        b.react(one, "❤️"); b.sendText(ba, "to two", two.id)
        a.messages(ab, 9).until("the reaction") { list -> list.any { it.theirReaction == "❤️" && it.text == "one" } }
        assertEquals(two.id, a.texts(ab, 3).last().replyTo)
        b.set("receipts", "on"); b.markRead(ba)
        a.messages(ab, 9).until("read") { list -> list.filter { it.mine }.all { it.state == Sent.READ } }
        a.delete(a.texts(ab, 3).first(), forBoth = true)
        assertEquals(listOf("two", "to two"), b.texts(ba, 2).map { it.text })
        // Nobody can delete what the other side wrote, but only hide it on their own phone.
        b.delete(b.texts(ba, 2).first(), forBoth = true)
        b.texts(ba, 1)
        assertEquals(2, a.texts(ab, 2).size)

        b.setTimer(ba, 60)
        a.chat(ab).until("the timer") { it!!.ttl == 60 }
        a.sendText(ab, "gone soon")
        b.texts(ba, 2)
        a.messages(ab, 9).until("its clock") { list -> list.any { it.expires > 0 } }
        b.markRead(ba)
        ahead = 61_000
        a.messages(ab, 9).until("it gone") { list -> list.none { it.text == "gone soon" } }
        b.messages(ba, 9).until("it gone there") { list -> list.none { it.text == "gone soon" } }
        Unit
    }

    @Test fun `an invite works for one person, and not after a day`() = runBlocking {
        val a = phone("Asha"); val b = phone("Binu"); val c = phone("Chitra")
        a.setServer(relay.server)
        val host = a.invite(); val invite = Invite.parse(host.invite)!!
        val guest = b.accept(invite)!!
        assertNull("the same phone again", b.accept(invite))
        b.chat(guest.id).until("the chat") { it?.stage == Stage.OPEN }
        val late = c.accept(invite)!!
        Thread.sleep(3500)
        assertEquals(Stage.JOINING, c.chat(late.id).first()!!.stage)
        assertEquals("Binu", a.chat(host.id).first()!!.name)
        val other = a.invite()
        ahead = Invite.LASTS + 1000
        a.chats().until("the unused invite gone") { list -> list.none { it.id == other.id } }
        Unit
    }
}

@RunWith(RobolectricTestRunner::class)
class PrivacyTest : Phones(real = false) {
    @Test fun `packets that are lost or come twice do no harm`() = runBlocking {
        val a = phone("Asha"); val b = phone("Binu")
        val (ab, ba) = join(a, b)
        watching.twice = true
        val chance = java.util.Random()
        watching.loses = { synchronized(chance) { chance.nextInt(3) == 0 } }
        repeat(6) { a.sendText(ab, "a$it"); b.sendText(ba, "b$it") }
        // Each turn is long enough for the phones to try again.
        suspend fun Engine.waiting(chat: Long) = messages(chat, 50).first().count { it.mine && it.state == Sent.WAITING }
        var turns = 0
        while (a.waiting(ab) + b.waiting(ba) > 0) {
            assertTrue("not confirmed: ${a.waiting(ab)} and ${b.waiting(ba)}; links ${a.link.value} ${b.link.value}; away ${a.away.value} ${b.away.value}; ${watching.packets.size} packets", turns++ < 25)
            delay(1100)
            ahead += 11_000
        }
        assertEquals(List(6) { "a$it" }.toSet(), b.texts(ba, 12).filter { !it.mine }.map { it.text }.toSet())
        assertEquals(List(6) { "b$it" }.toSet(), a.texts(ab, 12).filter { !it.mine }.map { it.text }.toSet())
    }

    @Test fun `the relay sees only noise of one size at addresses it cannot link`() = runBlocking {
        val a = phone("Asha"); val b = phone("Binu"); val c = phone("Chitra")
        val (ab, ba) = join(a, b)
        val (ac, _) = join(a, c)
        val secret = "the cat is under the mat"
        repeat(3) { a.sendText(ab, secret) }; a.sendText(ac, secret); a.sendText(ab, "y".repeat(9000))
        b.texts(ba, 4)
        assertTrue(watching.packets.all { it.packet.size == Packet.SIZE })
        assertEquals("no packet is ever sent twice the same", watching.packets.size, watching.packets.map { it.packet }.toSet().size)
        val all = watching.packets.flatMap { it.packet.toByteArray().toList() }
        val counts = IntArray(256).also { n -> all.forEach { n[it.toInt() and 255]++ } }
        val expected = all.size / 256.0
        assertTrue("the bytes look random", counts.all { it in (expected * 0.7).toInt()..(expected * 1.3).toInt() })
        for (word in listOf(secret, "Asha", "Binu")) assertTrue(watching.packets.none { String(it.packet.toByteArray(), Charsets.ISO_8859_1).contains(word) })
        assertEquals("everyone looks the same", 1, watching.headers.map { h -> h.filter { it.first !in setOf("Sec-WebSocket-Key") }.toSet() }.toSet().size)
        assertTrue(watching.headers.all { it["Cookie"] == null })
        val before = watching.packets.map { it.address }.toSet()
        ahead = 5 * Route.HOUR
        Thread.sleep(1500)
        val from = watching.packets.size
        a.sendText(ab, "later"); b.texts(ba, 5)
        assertTrue(watching.packets.drop(from).none { it.address in before })
    }
}

@RunWith(RobolectricTestRunner::class)
class TalkStandInTest : TalkTests(real = false)
@RunWith(RobolectricTestRunner::class)
class TalkRealTest : TalkTests(real = true)
@RunWith(RobolectricTestRunner::class)
class RulesStandInTest : RulesTests(real = false)
@RunWith(RobolectricTestRunner::class)
class RulesRealTest : RulesTests(real = true)
