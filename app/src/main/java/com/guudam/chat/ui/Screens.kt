package com.guudam.chat.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PersistableBundle
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.guudam.chat.core.Chat
import com.guudam.chat.core.Engine
import com.guudam.chat.core.Invite
import com.guudam.chat.core.Kind
import com.guudam.chat.core.Link
import com.guudam.chat.core.Server
import com.guudam.chat.core.Stage
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.launch

sealed class Screen {
    data object Chats : Screen()
    data object New : Screen()
    data object Settings : Screen()
    data object Setup : Screen()
    data class Talk(val chat: Long) : Screen()
    data class About(val chat: Long) : Screen()
}

/** Where the person is, and how to go elsewhere. */
class Way(first: Screen) {
    private val stack = mutableStateListOf(first)
    val now get() = stack.last()
    val canLeave get() = stack.size > 1
    fun to(screen: Screen) { if (now != screen) stack += screen }
    fun back() { if (canLeave) stack.removeAt(stack.lastIndex) }
    fun home(then: Screen? = null) { stack.clear(); stack += Screen.Chats; then?.let(stack::add) }
}

/** What the phone does for the screens, so that they can also be shown without one. */
interface Phone {
    suspend fun setPassphrase(passphrase: String?) {}
    suspend fun hasPassphrase(): Boolean = false
    suspend fun lock() {}
    suspend fun erase() {}
    fun settingsChanged() {}
}

/** `offered` is an invite that was opened as a link. */
@Composable
fun Main(engine: Engine, way: Way, phone: Phone, offered: String?, taken: () -> Unit) {
    val scope = rememberCoroutineScope()
    val server by engine.setting("server").collectAsState("")
    val chats by engine.chats().collectAsState(null)
    var problem by remember { mutableStateOf<String?>(null) }
    fun join(text: String) {
        val invite = Invite.parse(text)
        problem = when {
            invite == null -> "That is not a Guudam invite, or part of it is missing."
            invite.expires < System.currentTimeMillis() -> "This invite has expired. Ask for a new one."
            else -> null
        }
        if (problem == null) scope.launch {
            val mine = engine.server()
            if (mine != null && mine != invite!!.server) problem = "This invite is for another server (${invite.server.url}). This app uses ${mine.url}."
            else engine.accept(invite!!)?.let { phone.settingsChanged(); way.home(Screen.Talk(it.id)) } ?: run { problem = "You have used or made this invite already." }
        }
    }
    BackHandler(way.canLeave) { way.back() }
    if (chats == null || server == "") return Box(Modifier.fillMaxSize())
    when (val now = way.now) {
        Screen.Chats -> if (server == null && chats!!.isEmpty()) Welcome(engine, { way.to(Screen.Setup) }, ::join) else Chats(engine, chats!!, way)
        Screen.Setup -> Setup(engine, phone, way::back) { way.home() }
        Screen.New -> New(engine, way, ::join)
        Screen.Settings -> Settings(engine, phone, way)
        is Screen.Talk -> Talk(engine, now.chat, way)
        is Screen.About -> About(engine, now.chat, way)
    }
    // Any web page can open such a link, so nothing happens before the person agrees.
    if (offered != null) Ask("Start a chat?", "You opened an invite" + (Invite.parse(offered)?.let { " that uses the server ${it.server.url}" } ?: "") + ". Only go on if you know who it is from.", "Start", close = taken) { join(offered) }
    problem?.let { AlertDialog({ problem = null }, { TextButton({ problem = null }) { Text("OK") } }, containerColor = palette.panel, text = { Text(it) }) }
}

@Composable
fun Locked(open: suspend (String) -> Boolean) {
    var text by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun go() { if (!busy && text.isNotEmpty()) scope.launch { busy = true; wrong = !open(text); busy = false; text = "" } }
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(28.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Glyph(Icons.Lock, null, Modifier.size(44.dp), palette.accent)
        Text("Guudam is locked", Modifier.padding(top = 18.dp, bottom = 22.dp), style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(text, { text = it; wrong = false }, Modifier.widthIn(max = 400.dp).fillMaxWidth(), label = { Text("Passphrase") }, singleLine = true, isError = wrong, readOnly = busy,
            supportingText = { if (wrong) Text("That is not the passphrase.") }, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { go() }))
        Button({ go() }, Modifier.padding(top = 8.dp), enabled = !busy && text.isNotEmpty()) { Text(if (busy) "Opening" else "Open") }
    }
}

@Composable
private fun Welcome(engine: Engine, setup: () -> Unit, join: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var name by rememberSaveable { mutableStateOf("") }
    fun keep(then: () -> Unit) { scope.launch { engine.set("name", name.trim()); then() } }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(28.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 440.dp)) {
            Emblem("314159265358979323846264338327950288419716939937510582097494", 112.dp)
            Text("Guudam", Modifier.padding(top = 24.dp), style = MaterialTheme.typography.headlineMedium)
            Text("Chats that exist on your phone and theirs, and nowhere else.", Modifier.padding(top = 8.dp, bottom = 26.dp), palette.dim, style = MaterialTheme.typography.bodyLarge)
            OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), label = { Text("Your name") }, supportingText = { Text("Only people you chat with see it. You can leave it empty.") }, singleLine = true)
            Spacer(Modifier.height(20.dp))
            Joining { text -> keep { join(text) } }
            TextButton({ keep(setup) }, Modifier.padding(top = 6.dp)) { Text("I run the server") }
        }
    }
}

/** Two ways to take an invite: scan it or paste it. */
@Composable
private fun Joining(join: (String) -> Unit) {
    val context = LocalContext.current
    val scan = rememberLauncherForActivityResult(ScanContract()) { it.contents?.let(join) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Button({ scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setBeepEnabled(false).setOrientationLocked(false).setPrompt("Point at the invite on the other phone")) }, Modifier.fillMaxWidth().heightIn(min = 50.dp)) {
            Glyph(Icons.Scan, null, Modifier.size(20.dp)); Spacer(Modifier.width(10.dp)); Text("Scan an invite")
        }
        OutlinedButton({ join(context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(context)?.toString() ?: "") }, Modifier.fillMaxWidth().heightIn(min = 50.dp)) { Text("Paste an invite") }
    }
}

@Composable
private fun Setup(engine: Engine, phone: Phone, back: () -> Unit, done: () -> Unit) = Page("Your server", back) {
    val scope = rememberCoroutineScope()
    var url by rememberSaveable { mutableStateOf("") }
    var key by rememberSaveable { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { engine.server()?.let { url = it.url; key = it.key } }
    Note("The address of your site, and the key you set there as SITE_CHAT_KEY. People you invite get both from the invite.")
    Spacer(Modifier.height(18.dp))
    OutlinedTextField(url, { url = it; wrong = false }, Modifier.fillMaxWidth(), label = { Text("Address") }, placeholder = { Text("https://laptop.example.ts.net") }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri))
    Spacer(Modifier.height(10.dp))
    OutlinedTextField(key, { key = it; wrong = false }, Modifier.fillMaxWidth(), label = { Text("Key") }, singleLine = true, isError = wrong, visualTransformation = PasswordVisualTransformation(),
        supportingText = { if (wrong) Text("The address must start with https://, and the key has at least 24 characters.") }, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password))
    Button({
        val server = Server.of(url, key)
        if (server == null) wrong = true else scope.launch { engine.setServer(server); phone.settingsChanged(); done() }
    }, Modifier.padding(top = 14.dp).fillMaxWidth().heightIn(min = 50.dp)) { Text("Use this server") }
}

@Composable
private fun Chats(engine: Engine, chats: List<Chat>, way: Way) = Column(Modifier.fillMaxSize().safeDrawingPadding()) {
    Bar("Guudam") { IconButton({ way.to(Screen.Settings) }) { Glyph(Icons.Settings, "Settings") } }
    Connection(engine)
    Box(Modifier.weight(1f)) {
        if (chats.isEmpty()) Column(Modifier.fillMaxSize().padding(36.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Emblem("", 88.dp)
            Text("No chats yet", Modifier.padding(top = 18.dp, bottom = 6.dp), style = MaterialTheme.typography.titleLarge)
            Text("Invite someone, or scan the invite on their phone.", color = palette.dim, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
        } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            items(chats, { it.id }) { chat -> GuudamTheme(look, chat.hue ?: look.hue) { Row(chat) { way.to(Screen.Talk(chat.id)) } } }
        }
        ExtendedFloatingActionButton({ way.to(Screen.New) }, Modifier.align(Alignment.BottomEnd).padding(20.dp), containerColor = palette.accent, contentColor = palette.onAccent) {
            Glyph(Icons.Plus, null); Spacer(Modifier.width(8.dp)); Text("New chat", style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun Row(chat: Chat, open: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClick = open).padding(20.dp, if (look.compact) 8.dp else 12.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Emblem(chat.safety, if (look.compact) 42.dp else 54.dp)
    Column(Modifier.weight(1f).padding(start = 15.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(chat.title(), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(shortTime(chat.lastTime), color = if (chat.unread > 0) palette.accent else palette.dim, style = MaterialTheme.typography.labelSmall)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(chat.summary(), Modifier.weight(1f).padding(top = 2.dp), palette.dim, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (chat.unread > 0) Box(Modifier.padding(start = 8.dp).heightIn(min = 22.dp).widthIn(min = 22.dp).clip(CircleShape).background(palette.accent).padding(horizontal = 7.dp), Alignment.Center) {
                Text("${chat.unread}", color = palette.onAccent, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

fun Chat.title() = name.ifEmpty { if (stage == Stage.INVITED) "Open invite" else if (stage == Stage.JOINING) "Joining" else "Someone new" }
private fun Chat.summary() = when {
    stage == Stage.INVITED -> "Nobody has used it yet"
    stage == Stage.JOINING -> "Waiting for the other phone"
    lastKind == null -> "Say hello"
    lastKind == Kind.NOTE -> noteText(last)
    else -> (if (lastMine) "You: " else "") + if (lastKind == Kind.PHOTO) last.ifEmpty { "Photo" } else last
}
fun noteText(note: String): String = note.split(" ").let { (_, who, ttl) ->
    val time = ttl.toIntOrNull() ?: 0
    (if (who == "mine") "You" else "They") + if (time == 0) " turned off disappearing messages" else " set messages to disappear after ${timerText(time)}"
}
val timers = listOf(0, 30, 300, 3600, 86_400, 7 * 86_400, 30 * 86_400)
fun timerText(seconds: Int) = when {
    seconds == 0 -> "Off"
    seconds < 60 -> "$seconds seconds"
    seconds < 3600 -> "${seconds / 60} minutes"
    seconds == 3600 -> "1 hour"
    seconds < 86_400 -> "${seconds / 3600} hours"
    seconds == 86_400 -> "1 day"
    else -> "${seconds / 86_400} days"
}
@Composable
private fun shortTime(time: Long) = DateUtils.formatDateTime(LocalContext.current, time, if (DateUtils.isToday(time)) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_NO_YEAR)

/** Says something only when there is a problem. */
@Composable
fun Connection(engine: Engine) {
    val link by engine.link.collectAsState()
    val tor by engine.setting("tor").collectAsState(null)
    val server by engine.setting("server").collectAsState("")
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(link == Link.ON) { late = false; if (link != Link.ON) { kotlinx.coroutines.delay(2500); late = true } }
    val text = when {
        server == null -> "No server is set. Add one in Settings."
        link == Link.REFUSED -> "The server refused the key, or its relay is off."
        link != Link.ON && late -> if (tor == "on") "Connecting through Tor. Is Orbot running?" else "Connecting. Messages wait on this phone."
        else -> return
    }
    Row(Modifier.fillMaxWidth().background(palette.panel).padding(20.dp, 9.dp)) { Note(text, colour = if (link == Link.REFUSED) palette.alarm else palette.dim) }
}

@Composable
private fun New(engine: Engine, way: Way, join: (String) -> Unit) = Page("New chat", way::back) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    Heading("Invite someone")
    Note("Makes a code for one person. Show it to them on this phone if you can: whoever has the code can use it, so sending it is only as private as the way you send it.")
    Button({ busy = true; scope.launch { val chat = engine.invite(); way.home(Screen.Talk(chat.id)) } }, Modifier.padding(top = 14.dp).fillMaxWidth().heightIn(min = 50.dp), enabled = !busy) { Text("Make an invite") }
    Heading("Or use theirs")
    Joining(join)
}

/** The middle of a chat that has not started. */
@Composable
fun Meeting(chat: Chat, remove: () -> Unit) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(28.dp), Arrangement.Center, Alignment.CenterHorizontally) {
    val context = LocalContext.current
    if (chat.stage == Stage.INVITED) {
        Code(chat.invite, Modifier.widthIn(max = 300.dp).fillMaxWidth())
        Text("Scan this with Guudam on the other phone", Modifier.padding(top = 20.dp, bottom = 6.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleMedium)
        Text("It works for one person, until ${DateUtils.formatDateTime(context, chat.expires, DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_WEEKDAY)}. Both phones need to be online.", color = palette.dim, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.padding(top = 18.dp), Arrangement.spacedBy(10.dp)) {
            OutlinedButton({ copySecret(context, chat.invite) }) { Text("Copy") }
            OutlinedButton({ context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, chat.invite), null)) }) { Text("Send") }
        }
    } else {
        CircularProgressIndicator(color = palette.accent)
        Text("Waiting for the other phone", Modifier.padding(top = 22.dp, bottom = 6.dp), style = MaterialTheme.typography.titleMedium)
        Text("The chat starts as soon as both phones are online. If someone else used the invite first, or it expired, ask for a new one.", color = palette.dim, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
    }
    TextButton(remove, Modifier.padding(top = 10.dp), colors = ButtonDefaults.textButtonColors(contentColor = palette.alarm)) { Text(if (chat.stage == Stage.INVITED) "Cancel the invite" else "Stop waiting") }
}

/** Keeps the text out of clipboard previews and keyboards' suggestions. */
fun copySecret(context: Context, text: String) {
    val clip = ClipData.newPlainText("", text)
    clip.description.extras = PersistableBundle().apply { putBoolean(if (Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
