package com.guudam.chat

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.guudam.chat.core.*
import com.guudam.chat.ui.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

/** Uses the app as a person would, with a second phone at the other end. Leaves pictures in build/screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h860dp-xhdpi")
class ScreensTest {
    @get:Rule val screen = createAndroidComposeRule<ComponentActivity>()
    private lateinit var relay: WatchingRelay
    private lateinit var me: Engine
    private lateinit var friend: Engine
    private lateinit var way: Way
    private var offered by mutableStateOf<String?>(null)

    @Before fun start() {
        Server.allowPlain = true
        relay = WatchingRelay()
        me = Engine(testDb()); friend = Engine(testDb())
        me.run(true); friend.run(true)
        runBlocking { friend.set("name", "Meenakshi"); friend.setServer(relay.server) }
        way = Way(Screen.Chats)
        screen.setContent {
            val saved by me.setting("look").collectAsState(null)
            GuudamTheme(Look.decode(saved)) { Surface(Modifier.fillMaxSize()) { Main(me, way, object : Phone {}, offered) { offered = null } } }
        }
    }
    @After fun stop() { runBlocking { me.close(); friend.close() }; relay.close() }

    private fun shoot(name: String) {
        screen.waitForIdle()
        val file = File("build/screens/$name.png").apply { parentFile!!.mkdirs() }
        val root = screen.onAllNodes(isRoot()).onLast().fetchSemanticsNode().root as ViewRootForTest
        val picture = screen.runOnUiThread { root.view.rootView.let { view -> Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) } } }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun wait(text: String) = screen.waitUntil(15_000) { screen.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun <T> now(work: suspend () -> T): T = runBlocking { work() }
    private fun look(look: Look) { now { me.set("look", look.encode()) }; Thread.sleep(200) }

    private fun boat(): ByteArray {
        val b = Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888); val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, 0f, 800f, intArrayOf(0xFFF6B15E.toInt(), 0xFFE9795B.toInt(), 0xFF2A4F63.toInt(), 0xFF17323F.toInt()), floatArrayOf(0f, .5f, .52f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, 1200f, 800f, p); p.shader = null
        p.color = 0xFFFFE9B8.toInt(); c.drawCircle(830f, 330f, 70f, p)
        p.color = 0xFF10202A.toInt(); c.drawPath(android.graphics.Path().apply { moveTo(250f, 470f); quadTo(520f, 600f, 800f, 455f); quadTo(700f, 560f, 520f, 565f); quadTo(330f, 560f, 250f, 470f) }, p)
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
    }

    @Test fun `an invite opened as a link does nothing until the person agrees`() {
        wait("I run the server")
        val link = now { friend.invite() }.invite
        offered = link
        wait("Start a chat?")
        screen.onNodeWithText("Cancel").performClick()
        Thread.sleep(500)
        assertNull(now { me.server() }); assertTrue(now { me.chats().first() }.isEmpty())
        offered = link
        wait("Start a chat?")
        screen.onNodeWithText("Start").performClick()
        wait("Not verified yet")
    }

    @Test fun `from nothing to a chat, and every screen`() {
        wait("I run the server")
        shoot("01-welcome")
        screen.onNodeWithText("Your name").performTextInput("Sree")
        screen.onNodeWithText("I run the server").performScrollTo().performClick()
        wait("Use this server")
        screen.onNodeWithText("Address").performTextInput("ftp://nowhere")
        screen.onNodeWithText("Key").performTextInput(KEY)
        screen.onNodeWithText("Use this server").performClick()
        wait("must start with https")
        screen.onNodeWithText("Address").performTextReplacement(relay.server.url)
        shoot("02-server")
        screen.onNodeWithText("Use this server").performClick()
        wait("No chats yet")
        shoot("03-empty")
        screen.onNodeWithText("New chat").performClick()
        wait("Make an invite")
        shoot("04-new")
        screen.onNodeWithText("Make an invite").performClick()
        wait("Scan this with Guudam")
        shoot("05-invite")

        // The other phone scans the code.
        val mine = now { me.chats().first() }.single()
        val theirs = now { friend.accept(Invite.parse(mine.invite)!!)!! }.id
        wait("Not verified yet")
        shoot("06-started")
        now { friend.chat(theirs).first { it!!.stage == Stage.OPEN } }
        assertEquals("Sree", now { friend.chat(theirs).first { it!!.name.isNotEmpty() } }!!.name)

        now { friend.sendText(theirs, "You found me 🌼") }
        wait("You found me")
        screen.onNode(hasSetTextAction()).performTextInput("Took a while! Are you still at the jetty?")
        screen.onNodeWithContentDescription("Send").performClick()
        val asked = now { friend.messages(theirs, 9).first { l -> l.any { it.text.startsWith("Took") } } }.first { it.text.startsWith("Took") }
        now {
            friend.react(asked, "😂")
            friend.sendPhoto(theirs, boat(), 1200, 800, "Last boat of the day")
            friend.sendText(theirs, "Yes. It leaves at six, so come quickly.", asked.id)
        }
        wait("come quickly")
        now { friend.setTimer(theirs, 86_400) }
        wait("disappear after 1 day")
        screen.onNode(hasSetTextAction()).performTextInput("On my way, keep me a seat")
        screen.onNodeWithContentDescription("Send").performClick()
        now { friend.messages(theirs, 20).first { l -> l.any { it.text.startsWith("On my way") } }; friend.set("receipts", "on"); friend.markRead(theirs) }
        now { me.messages(mine.id, 20).first { l -> l.filter { it.mine && it.kind != Kind.NOTE }.all { it.state == Sent.READ } } }
        Thread.sleep(600)
        shoot("07-chat")
        look(Look(Tone.DARK)); shoot("08-chat-dark")
        look(Look(Tone.BLACK, 330, Bubble.ROUND, Wall.STARS, Face.SERIF, 18)); shoot("09-chat-black-rose")
        look(Look(Tone.LIGHT, 250, Bubble.SQUARE, Wall.WAVES, Face.MONO, 14, compact = true)); shoot("10-chat-light-blue")
        look(Look(Tone.DARK))

        screen.onNodeWithText("You found me 🌼").performTouchInput { longClick() }
        wait("Delete here")
        shoot("11-actions")
        screen.onNodeWithText("Reply").performClick()
        wait("Reply to: You found me")

        screen.onNodeWithText("Meenakshi").performClick()
        wait("I have compared them")
        shoot("12-about")
        screen.onNodeWithText("I have compared them").performScrollTo().performClick()
        now { me.chat(mine.id).first { it!!.verified } }
        screen.onNodeWithText("1 hour").performScrollTo().performClick()
        assertEquals(3600, now { friend.chat(theirs).first { it!!.ttl == 3600 } }!!.ttl)
        shoot("13-about-below")

        // Two more chats, one of which waits.
        now {
            for ((name, text) in listOf("Arun" to "See you at the match", "Old school friends' Leela" to "That photo is from 2009!!")) {
                val other = Engine(testDb()).also { it.run(true); it.set("name", name) }
                val chat = me.invite(); val id = other.accept(Invite.parse(chat.invite)!!)!!.id
                other.chat(id).first { it!!.stage == Stage.OPEN }; other.sendText(id, text)
                me.chat(chat.id).first { it!!.unread == 1 }
                if (name == "Arun") me.colour(chat.id, 200)
                other.close()
            }
            me.invite()
        }
        screen.runOnUiThread { way.home() }
        wait("See you at the match")
        shoot("14-chats")
        look(Look(Tone.LIGHT)); shoot("15-chats-light")
        look(Look(Tone.DARK))
        screen.onNodeWithContentDescription("Settings").performClick()
        wait("Behind the messages")
        shoot("16-settings")
        screen.onNodeWithText("Petal").performScrollTo(); screen.onNodeWithText("Square").performClick()
        assertEquals(Bubble.SQUARE, now { me.setting("look").first { Look.decode(it).bubble == Bubble.SQUARE } }.let { Look.decode(it).bubble })
        screen.onNodeWithText("Say when you have read").performScrollTo().performClick()
        assertEquals("on", now { me.setting("receipts").first { it == "on" } })
        shoot("17-settings-privacy")
        screen.onNodeWithText("Erase everything").performScrollTo()
        shoot("18-settings-end")
    }
}
