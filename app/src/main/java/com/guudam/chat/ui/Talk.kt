package com.guudam.chat.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guudam.chat.GuudamApp
import com.guudam.chat.core.Chat
import com.guudam.chat.core.Engine
import com.guudam.chat.core.Kind
import com.guudam.chat.core.Message
import com.guudam.chat.core.Sent
import com.guudam.chat.core.Stage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

@Composable
fun Talk(engine: Engine, id: Long, way: Way) {
    val chat by remember(id) { engine.chat(id) }.collectAsState(null)
    var limit by rememberSaveable(id) { mutableIntStateOf(80) }
    val messages by remember(id, limit) { engine.messages(id, limit) }.collectAsState(emptyList())
    val away by engine.away.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    DisposableEffect(id) {
        val app = context.applicationContext as? GuudamApp
        app?.onScreen = id
        onDispose { app?.onScreen = null }
    }
    val now = chat ?: return Box(Modifier.fillMaxSize())
    LaunchedEffect(now.unread) { if (now.unread > 0) engine.markRead(id) }

    GuudamTheme(look, now.hue ?: look.hue) {
        var reply by remember { mutableStateOf<Message?>(null) }
        var held by remember { mutableStateOf<Message?>(null) }
        var big by remember { mutableStateOf<Message?>(null) }
        var failed by remember { mutableStateOf<String?>(null) }
        val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) scope.launch {
                runCatching { withContext(Dispatchers.IO) { shrink(context, uri) } }
                    .onSuccess { (jpeg, w, h) -> engine.sendPhoto(id, jpeg, w, h) }
                    .onFailure { failed = "This picture cannot be opened." }
            }
        }
        Box(Modifier.fillMaxSize().background(palette.ground)) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                TalkBar(now, way)
                Connection(engine)
                if (now.stage < Stage.GREETED) Meeting(now) { scope.launch { way.home(); engine.remove(id) } }
                else {
                    Messages(engine, now, messages, Modifier.weight(1f), more = { if (messages.size >= limit) limit += 80 }, hold = { held = it }, enlarge = { big = it })
                    if (id in away && messages.any { it.mine && it.state == Sent.WAITING })
                        Text("Their phone is offline. Your messages wait here until both of you are online.", Modifier.fillMaxWidth().background(palette.panel).padding(20.dp, 8.dp), palette.dim, style = MaterialTheme.typography.bodySmall)
                    Composer(reply, { reply = null }, { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { text ->
                        val to = reply?.id ?: ""
                        reply = null
                        scope.launch { engine.sendText(id, text, to) }
                    }
                }
            }
            big?.let { Viewer(engine, it) { big = null } }
        }
        held?.let { message -> Actions(engine, message, { held = null }) { reply = message } }
        failed?.let { AlertDialog({ failed = null }, { TextButton({ failed = null }) { Text("OK") } }, containerColor = palette.panel, text = { Text(it) }) }
    }
}

@Composable
private fun TalkBar(chat: Chat, way: Way) = Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    IconButton(way::back) { Glyph(Icons.Back, "Back") }
    Row(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(enabled = chat.stage >= Stage.GREETED, onClickLabel = "About this chat") { way.to(Screen.About(chat.id)) }.padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Emblem(chat.safety, 42.dp)
        Column(Modifier.padding(start = 12.dp)) {
            Text(chat.title(), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (chat.stage >= Stage.GREETED) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (chat.verified) "Verified" else "Not verified yet", color = if (chat.verified) palette.accent else palette.dim, style = MaterialTheme.typography.labelSmall)
                if (chat.ttl > 0) { Glyph(Icons.Clock, null, Modifier.padding(start = 9.dp, end = 4.dp).size(12.dp), palette.dim); Text(timerText(chat.ttl), color = palette.dim, style = MaterialTheme.typography.labelSmall) }
            }
        }
    }
}

@Composable
private fun Messages(engine: Engine, chat: Chat, messages: List<Message>, modifier: Modifier, more: () -> Unit, hold: (Message) -> Unit, enlarge: (Message) -> Unit) {
    val list = rememberLazyListState()
    val newest = messages.firstOrNull()
    LaunchedEffect(newest?.id) { if (newest != null && (newest.mine || list.firstVisibleItemIndex < 3)) list.animateScrollToItem(0) }
    val atEnd by remember { derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - 5 } }
    LaunchedEffect(atEnd, messages.size) { if (atEnd) more() }
    LazyColumn(modifier.fillMaxWidth().wall(look.wall), list, PaddingValues(12.dp, 14.dp), reverseLayout = true) {
        itemsIndexed(messages, { _, m -> m.id }) { i, message ->
            val next = messages.getOrNull(i - 1); val before = messages.getOrNull(i + 1)
            Column(Modifier.animateItem()) {
                if (before == null || !sameDay(before.time, message.time)) Pill(DateUtils.formatDateTime(LocalContext.current, message.time, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE))
                if (message.kind == Kind.NOTE) Pill(noteText(message.text))
                else BubbleRow(message, messages.find { it.id == message.replyTo && message.replyTo.isNotEmpty() }, chat, last = next == null || next.mine != message.mine || next.kind == Kind.NOTE, hold = { hold(message) }, enlarge = { enlarge(message) }, photo = engine::photo)
            }
        }
        if (messages.isEmpty()) item { Pill("Only the two of you can read what is written here. Nothing is kept on the server.") }
    }
}

private fun sameDay(a: Long, b: Long) = java.util.TimeZone.getDefault().let { z -> (a + z.getOffset(a)) / 86_400_000 == (b + z.getOffset(b)) / 86_400_000 }

@Composable
private fun Pill(text: String) = Box(Modifier.fillMaxWidth().padding(vertical = 10.dp), Alignment.Center) {
    Text(text, Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(14.dp)).background(palette.panel).padding(12.dp, 6.dp), palette.dim, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun BubbleRow(message: Message, answers: Message?, chat: Chat?, last: Boolean, hold: () -> Unit, enlarge: () -> Unit = {}, photo: suspend (String) -> ByteArray? = { null }) {
    val look = look
    val mine = message.mine
    Column(Modifier.fillMaxWidth().padding(top = if (look.compact) 2.dp else 4.dp, bottom = if (last && !look.compact) 7.dp else 0.dp), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        val shape = look.bubble.shape(mine, last)
        Column(
            Modifier.padding(start = if (mine) 48.dp else 0.dp, end = if (mine) 0.dp else 48.dp).widthIn(max = 460.dp).width(IntrinsicSize.Max).clip(shape).background(if (mine) palette.mine else palette.raised)
                .combinedClickable(onLongClickLabel = "More", onLongClick = hold, onClick = { if (message.kind == Kind.PHOTO) enlarge() else hold() }),
        ) {
            if (answers != null) Column(Modifier.padding(6.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(palette.ground.copy(alpha = 0.45f)).padding(10.dp, 6.dp)) {
                Text(if (answers.mine) "You" else chat?.title() ?: "", color = palette.accent, style = MaterialTheme.typography.labelSmall)
                Text(answers.text.ifEmpty { "Photo" }, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (message.kind == Kind.PHOTO) {
                val picture by produceState<ImageBitmap?>(null, message.id) { value = withContext(Dispatchers.Default) { photo(message.id)?.let { picture(it, 900) } } }
                Box(Modifier.width(260.dp).aspectRatio((message.width.toFloat() / message.height).coerceIn(0.5f, 2f)).background(palette.panel)) {
                    picture?.let { Image(it, "Photo", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                }
            }
            Column(Modifier.fillMaxWidth().padding(if (look.compact) 11.dp else 14.dp, if (look.compact) 5.dp else 8.dp)) {
                if (message.text.isNotEmpty()) Text(message.text, color = palette.text, fontSize = look.size.sp, lineHeight = (look.size * 1.4f).sp)
                Row(Modifier.align(Alignment.End).padding(top = 1.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                    if (message.ttl > 0) Glyph(Icons.Clock, "Disappears", Modifier.size(11.dp), palette.accent)
                    Text(DateUtils.formatDateTime(LocalContext.current, message.time, DateUtils.FORMAT_SHOW_TIME), color = palette.dim, style = MaterialTheme.typography.labelSmall)
                    if (mine) Delivery(message.state, palette.dim)
                }
            }
        }
        val reactions = listOf(message.theirReaction, message.myReaction).filter { it.isNotEmpty() }
        if (reactions.isNotEmpty()) Text(reactions.joinToString(" "), Modifier.padding(horizontal = 8.dp).offset(y = (-6).dp).clip(CircleShape).background(palette.panel).padding(9.dp, 3.dp), fontSize = 14.sp)
    }
}

@Composable
private fun Composer(reply: Message?, drop: () -> Unit, photo: () -> Unit, send: (String) -> Unit) = Column(Modifier.fillMaxWidth().background(palette.ground)) {
    var text by rememberSaveable { mutableStateOf("") }
    if (reply != null) Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Reply to: " + reply.text.ifEmpty { "Photo" }, Modifier.weight(1f), palette.dim, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        IconButton(drop) { Glyph(Icons.Close, "Do not reply", Modifier.size(18.dp)) }
    }
    Row(Modifier.fillMaxWidth().padding(6.dp, 8.dp), verticalAlignment = Alignment.Bottom) {
        IconButton(photo) { Glyph(Icons.Photo, "Send a photo", tint = palette.dim) }
        Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(24.dp)).background(palette.panel).padding(18.dp, 12.dp), Alignment.CenterStart) {
            if (text.isEmpty()) Text("Message", color = palette.dim, fontSize = look.size.sp)
            BasicTextField(text, { text = it }, Modifier.fillMaxWidth(), maxLines = 6, cursorBrush = SolidColor(palette.accent),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = palette.text, fontSize = look.size.sp, lineHeight = (look.size * 1.4f).sp), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
        }
        Spacer(Modifier.width(6.dp))
        FilledIconButton({ send(text); text = "" }, Modifier.size(48.dp), enabled = text.isNotBlank()) { Glyph(Icons.Send, "Send") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Actions(engine: Engine, message: Message, close: () -> Unit, reply: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    fun act(work: suspend () -> Unit) { close(); scope.launch { work() } }
    ModalBottomSheet(close, containerColor = palette.panel) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), Arrangement.SpaceEvenly) {
            for (emoji in listOf("❤️", "👍", "😂", "😮", "😢", "🙏")) {
                val on = message.myReaction == emoji
                Box(Modifier.size(50.dp).clip(CircleShape).background(if (on) palette.mine else Color.Transparent).clickable { act { engine.react(message, if (on) "" else emoji) } }, Alignment.Center) { Text(emoji, fontSize = 25.sp) }
            }
        }
        Column(Modifier.padding(24.dp, 10.dp).navigationBarsPadding()) {
            Entry("Reply") { reply(); close() }
            if (message.text.isNotEmpty()) Entry("Copy") { copySecret(context, message.text); close() }
            Entry("Delete here", "The other phone keeps it.") { act { engine.delete(message, false) } }
            if (message.mine) Entry("Delete on both phones", "Theirs deletes it when it is next online.", palette.alarm) { act { engine.delete(message, true) } }
        }
    }
}

@Composable
private fun Viewer(engine: Engine, message: Message, close: () -> Unit) {
    BackHandler(onBack = close)
    val picture by produceState<ImageBitmap?>(null, message.id) { value = withContext(Dispatchers.Default) { engine.photo(message.id)?.let { picture(it, 4096) } } }
    var zoom by remember { mutableFloatStateOf(1f) }
    var x by remember { mutableFloatStateOf(0f) }
    var y by remember { mutableFloatStateOf(0f) }
    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { detectTransformGestures { _, pan, by, _ -> zoom = (zoom * by).coerceIn(1f, 6f); if (zoom == 1f) { x = 0f; y = 0f } else { x += pan.x; y += pan.y } } }) {
        picture?.let { Image(it, "Photo", Modifier.fillMaxSize().graphicsLayer(zoom, zoom, translationX = x, translationY = y)) }
        IconButton(close, Modifier.safeDrawingPadding().padding(6.dp)) { Glyph(Icons.Close, "Close", tint = Color.White) }
    }
}

private fun picture(jpeg: ByteArray, most: Int): ImageBitmap? {
    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, size)
    if (size.outWidth <= 0) return null
    var by = 1
    while (maxOf(size.outWidth, size.outHeight) / (by * 2) >= most) by *= 2
    return BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = by })?.asImageBitmap()
}

/** Draws the picture anew. That leaves behind where and when it was taken, and with what. */
private fun shrink(context: Context, uri: Uri): Triple<ByteArray, Int, Int> {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        val by = minOf(1f, 1600f / maxOf(info.size.width, info.size.height))
        decoder.setTargetSize((info.size.width * by).toInt().coerceAtLeast(1), (info.size.height * by).toInt().coerceAtLeast(1))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    val out = ByteArrayOutputStream()
    bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
    return Triple(out.toByteArray(), bitmap.width, bitmap.height).also { bitmap.recycle() }
}
