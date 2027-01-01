package com.guudam.chat.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guudam.chat.core.Engine
import com.guudam.chat.core.Kind
import com.guudam.chat.core.Message
import com.guudam.chat.core.Sent
import kotlinx.coroutines.launch

@Composable
fun Settings(engine: Engine, phone: Phone, way: Way) = Page("Settings", way::back) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val look = look
    fun change(new: Look) { scope.launch { engine.set("look", new.encode()) } }
    @Composable fun on(name: String, normally: Boolean) = engine.setting(name).collectAsState(null).value?.let { it == "on" } ?: normally
    fun turn(name: String, on: Boolean, then: () -> Unit = {}) { scope.launch { engine.set(name, if (on) "on" else "off"); then() } }

    Preview()
    Heading("Colour")
    Hue(look.hue, "Colour of the app") { change(look.copy(hue = it)) }
    Spacer(Modifier.height(14.dp))
    Choices(Tone.entries, look.tone, { it.label }, { change(look.copy(tone = it)) })
    Heading("Behind the messages")
    Choices(Wall.entries, look.wall, { it.label }, { change(look.copy(wall = it)) }) { Box(Modifier.size(64.dp, 46.dp).clip(RoundedCornerShape(8.dp)).wall(it)) }
    Heading("Bubbles")
    Choices(Bubble.entries, look.bubble, { it.label }, { change(look.copy(bubble = it)) }) { Box(Modifier.size(60.dp, 34.dp).clip(it.shape(mine = true, last = true)).background(palette.accent)) }
    Heading("Letters")
    Choices(Face.entries, look.face, { it.label }, { change(look.copy(face = it)) }) { Text("Aa", fontFamily = it.family, fontSize = 24.sp) }
    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("A", fontSize = 13.sp)
        var size by remember(look.size) { mutableFloatStateOf(look.size.toFloat()) }
        Slider(size, { size = it }, Modifier.weight(1f).padding(horizontal = 12.dp).semantics { contentDescription = "Size of messages" }, valueRange = Look.sizes.first.toFloat()..Look.sizes.last.toFloat(), steps = Look.sizes.count() - 2, onValueChangeFinished = { change(look.copy(size = size.toInt())) })
        Text("A", fontSize = 24.sp)
    }
    Switcher("Closer together", "Fits more on the screen.", look.compact) { change(look.copy(compact = it)) }

    Heading("You")
    val saved by engine.setting("name").collectAsState(null)
    var name by remember(saved) { mutableStateOf(saved ?: "") }
    OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), label = { Text("Your name") }, singleLine = true, supportingText = { Text("New chats see it. Chats you already have keep the old one.") },
        trailingIcon = { if (name.trim() != (saved ?: "")) TextButton({ scope.launch { engine.set("name", name.trim()) } }) { Text("Save") } })

    Heading("Reaching you")
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    Switcher("Stay reachable", "Messages can only arrive while this phone is connected. This keeps it connected when the app is closed, shows a quiet notification and uses some battery.", on("always", false)) {
        if (it && Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        turn("always", it, phone::settingsChanged)
    }
    Entry("Battery settings", "If messages come late, let Guudam run without limits.") { runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } }
    Entry("Server", engine.setting("server").collectAsState(null).value ?: "Not set") { way.to(Screen.Setup) }

    Heading("Privacy")
    Passphrase(phone)
    Switcher("Block screenshots", "Also hides the app in the list of recent apps.", on("shield", true)) { turn("shield", it) }
    Switcher("Say when you have read", "The other person sees when you opened their messages.", on("receipts", false)) { turn("receipts", it) }
    Switcher("Connect through Tor", "Hides from the server where you are. Needs the Orbot app to be running. Slower.", on("tor", false)) { turn("tor", it) { engine.refresh() } }
    Switcher("Hide when you write", "Sends empty packets at random moments, which makes it harder for the server to tell when you really write. Uses more battery and data.", on("cover", false)) { turn("cover", it) }

    Heading("What is protected")
    Note("Messages are encrypted on your phone and opened on theirs, with Signal's protocol and ML-KEM-1024 against future quantum computers. They are never stored on the server. Nobody has an account, number or ID.")
    Note("What no app can hide: the server sees which internet addresses connect to it, unless you use Tor, and it could notice two phones being active at the same moment. The other person can always keep, copy or photograph what you send.", Modifier.padding(top = 10.dp))

    Heading("Erase")
    var sure by remember { mutableStateOf(false) }
    Entry("Erase everything", "Deletes all chats and keys on this phone. There is no copy anywhere.", palette.alarm) { sure = true }
    if (sure) Ask("Erase everything?", "All chats on this phone are gone for good. The people you chat with keep their side.", "Erase", harm = true, close = { sure = false }) { scope.launch { phone.erase() } }
}

/** Shows at once what every change does. */
@Composable
private fun Preview() = Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).wall(look.wall).border(1.dp, palette.line, RoundedCornerShape(20.dp)).padding(14.dp, 12.dp)) {
    fun sample(mine: Boolean, text: String, reaction: String = "") = Message(text, 0, mine, Kind.TEXT, text, 0, 0, 1_767_260_000_000, Sent.READ, 0, 0, "", "", reaction)
    val one = sample(false, "Did the boat leave already?")
    BubbleRow(one, null, null, true, {})
    BubbleRow(sample(true, "Not yet."), null, null, false, {})
    BubbleRow(sample(true, "Ten more minutes, come quickly", "❤️"), null, null, true, {})
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Hue(hue: Int, says: String, change: (Int) -> Unit) {
    var now by remember(hue) { mutableFloatStateOf(hue.toFloat()) }
    val dark = palette.dark
    Box(Modifier.fillMaxWidth().height(48.dp), Alignment.Center) {
        Canvas(Modifier.fillMaxWidth().height(18.dp).padding(horizontal = 10.dp)) {
            drawRoundRect(Brush.horizontalGradient((0..360 step 15).map { if (dark) oklch(0.84, 0.14, it) else oklch(0.62, 0.14, it) }), Offset.Zero, size, CornerRadius(size.height / 2))
        }
        Slider(now, { now = it }, Modifier.semantics { contentDescription = says }, valueRange = 0f..359f, onValueChangeFinished = { change(now.toInt()) },
            colors = SliderDefaults.colors(activeTrackColor = androidx.compose.ui.graphics.Color.Transparent, inactiveTrackColor = androidx.compose.ui.graphics.Color.Transparent), thumb = {
                Box(Modifier.size(30.dp).clip(CircleShape).background(if (dark) oklch(0.84, 0.14, now.toInt()) else oklch(0.62, 0.14, now.toInt())).border(3.dp, palette.text, CircleShape))
            }, track = { Spacer(Modifier.fillMaxWidth()) })
    }
}

@Composable
private fun Passphrase(phone: Phone) {
    val scope = rememberCoroutineScope()
    var set by remember { mutableStateOf<Boolean?>(null) }
    var editing by remember { mutableStateOf(false) }
    LaunchedEffect(editing) { set = phone.hasPassphrase() }
    Entry(if (set == true) "Change the passphrase" else "Set a passphrase", if (set == true) "Needed each time Guudam starts." else "Nobody can open the chats without it, even if they have your unlocked phone. If you forget it, the chats are lost.") { editing = true }
    if (set == true) Entry("Lock now", "Nothing arrives while Guudam is locked.") { scope.launch { phone.lock() } }
    if (editing) {
        var one by remember { mutableStateOf("") }
        var two by remember { mutableStateOf("") }
        var busy by remember { mutableStateOf(false) }
        fun store(passphrase: String?) { busy = true; scope.launch { phone.setPassphrase(passphrase); editing = false } }
        val hidden = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password)
        AlertDialog({ if (!busy) editing = false }, containerColor = palette.panel, title = { Text("Passphrase") }, text = {
            Column {
                OutlinedTextField(one, { one = it }, label = { Text("At least 8 characters") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), keyboardOptions = hidden)
                OutlinedTextField(two, { two = it }, Modifier.padding(top = 8.dp), label = { Text("Once more") }, singleLine = true, isError = two.isNotEmpty() && !one.startsWith(two), visualTransformation = PasswordVisualTransformation(), keyboardOptions = hidden)
            }
        }, confirmButton = { TextButton({ store(one) }, enabled = !busy && one.length >= 8 && one == two) { Text("Set") } },
            dismissButton = { if (set == true) TextButton({ store(null) }, enabled = !busy) { Text("Remove it") } else TextButton({ editing = false }) { Text("Cancel") } })
    }
}

@Composable
fun About(engine: Engine, id: Long, way: Way) {
    val chat = remember(id) { engine.chat(id) }.collectAsState(null).value ?: return
    val scope = rememberCoroutineScope()
    GuudamTheme(look, chat.hue ?: look.hue) {
        Page(chat.title(), way::back) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Emblem(chat.safety, 168.dp, Modifier.padding(vertical = 10.dp))
                Text(chat.safety.chunked(5).chunked(4).joinToString("\n") { it.joinToString("  ") }, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace, lineHeight = 27.sp))
            }
            Note("Their phone must show the same flower and the same number. Compare the whole number in person or on a call. If it differs, someone is in between: remove the chat.", Modifier.padding(top = 14.dp))
            Switcher("I have compared them", "Marks this chat as verified.", chat.verified) { scope.launch { engine.verified(id, it) } }

            Heading("Disappearing messages")
            Choices(timers, chat.ttl, ::timerText, { if (it != chat.ttl) scope.launch { engine.setTimer(id, it) } })
            Note("Counts from when a message arrives, for whoever wrote it, and from when it is read, for the other. It applies to both of you.", Modifier.padding(top = 10.dp))

            Heading("Name on this phone")
            var name by remember(chat.name) { mutableStateOf(chat.name) }
            OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true, trailingIcon = { if (name.trim() != chat.name) TextButton({ scope.launch { engine.rename(id, name) } }) { Text("Save") } })

            Heading("Colour of this chat")
            Hue(chat.hue ?: look.hue, "Colour of this chat") { scope.launch { engine.colour(id, it) } }
            if (chat.hue != null) TextButton({ scope.launch { engine.colour(id, null) } }) { Text("Same as the app") }

            Heading("Delete")
            var clearing by remember { mutableStateOf(false) }
            var removing by remember { mutableStateOf(false) }
            Entry("Delete all messages here", "The other phone keeps them.", palette.alarm) { clearing = true }
            Entry("Remove this chat", "Deletes its messages and keys. To talk again you need a new invite.", palette.alarm) { removing = true }
            if (clearing) Ask("Delete all messages?", "They are gone from this phone for good.", "Delete", true, { clearing = false }) { scope.launch { engine.clear(id) } }
            if (removing) Ask("Remove this chat?", "Its messages and keys are gone from this phone for good.", "Remove", true, { removing = false }) { scope.launch { way.home(); engine.remove(id) } }
        }
    }
}
