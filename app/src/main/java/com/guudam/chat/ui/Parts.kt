package com.guudam.chat.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

@Composable
fun Bar(title: String, back: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) = Row(
    Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = if (back == null) 20.dp else 6.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically,
) {
    if (back != null) IconButton(back) { Glyph(Icons.Back, "Back") }
    Text(title, Modifier.weight(1f).semantics { heading() }, style = if (back == null) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    actions()
}

/** A page with a title that scrolls, kept to a readable width on tablets. */
@Composable
fun Page(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
    Bar(title, back)
    Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp), content = content)
}

@Composable
fun Heading(text: String) = Text(text, Modifier.padding(top = 26.dp, bottom = 10.dp).semantics { heading() }, color = palette.accent, style = MaterialTheme.typography.titleSmall)

@Composable
fun Note(text: String, modifier: Modifier = Modifier, colour: Color = palette.dim) = Text(text, modifier, colour, style = MaterialTheme.typography.bodyMedium)

@Composable
fun Switcher(title: String, about: String, on: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = change).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 16.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Note(about)
    }
    Switch(on, null)
}

@Composable
fun Entry(title: String, about: String? = null, colour: Color = palette.text, act: () -> Unit) = Column(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(role = Role.Button, onClick = act).padding(vertical = 12.dp),
) {
    Text(title, color = colour, style = MaterialTheme.typography.titleMedium)
    if (about != null) Note(about)
}

/** A few choices next to each other, wrapping onto a second line when they do not fit. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> Choices(all: List<T>, chosen: T, label: (T) -> String, choose: (T) -> Unit, drawing: (@Composable (T) -> Unit)? = null) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (one in all) {
            val on = one == chosen
            val shape = RoundedCornerShape(14.dp)
            Column(
                Modifier.clip(shape).background(if (on) palette.mine else palette.panel).border(1.5.dp, if (on) palette.accent else Color.Transparent, shape)
                    .selectable(on, role = Role.RadioButton) { choose(one) }.padding(if (drawing == null) 14.dp else 10.dp, 11.dp).widthIn(min = if (drawing == null) 20.dp else 56.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (drawing != null) { drawing(one); Spacer(Modifier.height(8.dp)) }
                Text(label(one), style = MaterialTheme.typography.labelLarge)
            }
        }
    }

@Composable
fun Ask(title: String, text: String, yes: String, harm: Boolean = false, close: () -> Unit, act: () -> Unit) = AlertDialog(
    onDismissRequest = close, containerColor = palette.panel, title = { Text(title) }, text = { Note(text) },
    confirmButton = { TextButton({ close(); act() }, colors = ButtonDefaults.textButtonColors(contentColor = if (harm) palette.alarm else palette.accent)) { Text(yes) } },
    dismissButton = { TextButton(close) { Text("Cancel") } },
)

/** Always dark on white, or some scanners cannot read it. */
@Composable
fun Code(text: String, modifier: Modifier = Modifier) {
    val picture = remember(text) {
        val bits = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 3))
        Bitmap.createBitmap(IntArray(bits.width * bits.height) { if (bits[it % bits.width, it / bits.width]) 0xFF10201F.toInt() else -1 }, bits.width, bits.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Image(picture, "The invite as a code to scan", modifier.aspectRatio(1f).clip(RoundedCornerShape(18.dp)), filterQuality = FilterQuality.None)
}
