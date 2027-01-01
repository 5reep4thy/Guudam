package com.guudam.chat.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

/**
 * A flower that stands for one chat, in the manner of a pookalam. It follows from the safety
 * number alone, so both phones draw the same one. An empty ring stands for a chat without keys yet.
 */
@Composable
fun Emblem(safety: String, size: Dp, modifier: Modifier = Modifier) {
    val p = palette
    val digits = remember(safety) { safety.filter(Char::isDigit).map { it - '0' } }
    Canvas(modifier.size(size)) {
        val r = this.size.minDimension / 2
        drawCircle(p.raised, r)
        if (digits.size < 30) {
            drawCircle(p.dim, r * 0.55f, style = Stroke(r * 0.05f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(r * 0.16f, r * 0.14f))))
            return@Canvas
        }
        val colours = listOf(p.accent, p.text.copy(alpha = 0.85f), p.accent.copy(alpha = 0.55f))
        val shift = digits[0] % 3
        var at = 1
        // From the outside in: three rings of petals, then the centre.
        for ((ring, outer) in listOf(0.90f, 0.64f, 0.40f).withIndex()) {
            val count = 5 + (digits[at++] * 10 + digits[at++]) % 8
            val kind = digits[at++] % 4
            val wide = 0.55f + digits[at++] * 0.05f
            val turn = digits[at++] * 36f / count
            val inner = outer - 0.34f - digits[at++] * 0.008f
            val colour = colours[(ring + shift) % 3]
            repeat(count) { i -> rotate(turn + 360f * i / count) { petal(kind, r, inner.coerceAtLeast(0.06f), outer, wide * Math.PI.toFloat() * (inner + outer) / 2 / count, colour) } }
        }
        drawCircle(p.raised, r * 0.13f)
        drawCircle(colours[shift], r * (0.06f + digits[at] * 0.005f))
    }
}

private fun DrawScope.petal(kind: Int, r: Float, inner: Float, outer: Float, half: Float, colour: Color) {
    val c = center
    val middle = (inner + outer) / 2
    fun point(x: Float, y: Float) = Offset(c.x + x * r, c.y - y * r)
    when (kind) {
        0, 1 -> {
            val path = Path().apply {
                val s = point(0f, inner); val e = point(0f, outer); val a = point(half * 2, middle); val b = point(-half * 2, middle)
                moveTo(s.x, s.y); quadraticTo(a.x, a.y, e.x, e.y); quadraticTo(b.x, b.y, s.x, s.y); close()
            }
            if (kind == 0) drawPath(path, colour) else drawPath(path, colour, style = Stroke(r * 0.045f, join = StrokeJoin.Round))
        }
        2 -> drawCircle(colour, r * minOf(half, (outer - inner) / 2), point(0f, outer - minOf(half, (outer - inner) / 2)))
        else -> {
            val path = Path().apply {
                val s = point(0f, inner); val e = point(0f, outer); val a = point(half, middle); val b = point(-half, middle)
                moveTo(s.x, s.y); lineTo(a.x, a.y); lineTo(e.x, e.y); lineTo(b.x, b.y); close()
            }
            drawPath(path, colour)
        }
    }
}

/** What is behind the messages. */
@Composable
fun Modifier.wall(wall: Wall): Modifier {
    val p = palette
    val ink = p.line.copy(alpha = if (p.dark) 0.45f else 0.6f)
    return drawBehind { drawRect(p.ground) }.drawWithCache {
        val w = size.width; val h = size.height
        val step = 56.dp.toPx(); val thin = Stroke(1.2.dp.toPx(), cap = StrokeCap.Round)
        val lines = Path(); val dots = ArrayList<Offset>()
        when (wall) {
            Wall.PLAIN -> Unit
            // A kolam: dots, and lines that weave around them without ever touching one.
            Wall.KOLAM -> {
                val reach = step * 0.34f
                fun weave(along: Float, across: Int, sign: Float, upright: Boolean) {
                    val base = across * step
                    var i = 0
                    while (i * step / 12 <= along + step) {
                        val t = (i * step / 12) - step / 2
                        val off = base + sign * reach * kotlin.math.cos(t / step * Math.PI).toFloat()
                        val (x, y) = if (upright) off to t else t to off
                        if (i++ == 0) lines.moveTo(x, y) else lines.lineTo(x, y)
                    }
                }
                for (row in 0..(h / step).toInt() + 1) { weave(w, row, 1f, false); weave(w, row, -1f, false); for (column in 0..(w / step).toInt() + 1) dots += Offset(column * step, row * step) }
                for (column in 0..(w / step).toInt() + 1) { weave(h, column, 1f, true); weave(h, column, -1f, true) }
            }
            Wall.WAVES -> for (row in 0..(h / step * 2).toInt() + 1) {
                val y = row * step / 2
                lines.moveTo(-step, y)
                for (i in 0..(w / step).toInt() + 2) { val x = (i - 1) * step; lines.quadraticTo(x + step / 4, y - step / 4, x + step / 2, y); lines.quadraticTo(x + step * 3 / 4, y + step / 4, x + step, y) }
            }
            Wall.STARS -> Random(7).let { sky -> repeat((w * h / (step * step) * 1.6f).toInt()) { dots += Offset(sky.nextFloat() * w, sky.nextFloat() * h) } }
        }
        val dot = 1.6.dp.toPx()
        onDrawBehind {
            drawPath(lines, ink, style = thin)
            dots.forEachIndexed { i, at -> drawCircle(ink, if (wall == Wall.STARS) dot * (0.5f + (i % 5) * 0.28f) else dot, at) }
        }
    }
}

object Icons {
    private fun line(name: String, vararg paths: String, flip: Boolean = false): ImageVector = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f, autoMirror = flip).apply {
        for (path in paths) addPath(addPathNodes(path), stroke = SolidColor(Color.Black), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
    }.build()

    val Back = line("back", "M15,5 L8,12 L15,19", flip = true)
    val Plus = line("plus", "M12,5 V19 M5,12 H19")
    val Close = line("close", "M6,6 L18,18 M18,6 L6,18")
    val Send = line("send", "M5,12 H19 M13,6 L19,12 L13,18", flip = true)
    val Photo = line("photo", "M4,6.5 a2,2 0 0 1 2,-2 h12 a2,2 0 0 1 2,2 v11 a2,2 0 0 1 -2,2 h-12 a2,2 0 0 1 -2,-2 z", "M4.5,16.5 L9,12 L13,16 L15.5,13.5 L19.5,17", "M15,8.6 v0.1")
    val Settings = line("settings", "M4,7 H13 M17,7 H20 M4,17 H7 M11,17 H20", "M17,7 a2,2 0 1 1 -4,0 a2,2 0 1 1 4,0", "M11,17 a2,2 0 1 1 -4,0 a2,2 0 1 1 4,0")
    val Clock = line("clock", "M20,12 a8,8 0 1 1 -16,0 a8,8 0 1 1 16,0", "M12,7.5 V12 L15,14")
    val Check = line("check", "M5,12.5 L10,17.5 L19,7.5")
    val Lock = line("lock", "M6,11 h12 v8.5 h-12 z", "M8.5,11 V8 a3.5,3.5 0 0 1 7,0 V11")
    val Scan = line("scan", "M4,8.5 V5 H7.5 M16.5,5 H20 V8.5 M20,15.5 V19 H16.5 M7.5,19 H4 V15.5", "M4,12 H20")
}

@Composable
fun Glyph(icon: ImageVector, says: String?, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) = Icon(icon, says, modifier, tint)

/** One tick: on the other phone. A filled flower-dot: read. A clock: still waiting here. */
@Composable
fun Delivery(state: com.guudam.chat.core.Sent, colour: Color, modifier: Modifier = Modifier) = Box(modifier) {
    when (state) {
        com.guudam.chat.core.Sent.WAITING -> Glyph(Icons.Clock, "Waiting on this phone", Modifier.size(13.dp), colour)
        com.guudam.chat.core.Sent.ARRIVED -> Glyph(Icons.Check, "On their phone", Modifier.size(14.dp), colour)
        com.guudam.chat.core.Sent.READ -> Canvas(Modifier.size(14.dp)) {
            val r = size.minDimension / 2
            repeat(6) { i -> val a = i * Math.PI / 3; drawCircle(colour, r * 0.27f, Offset(center.x + (r * 0.6 * cos(a)).toFloat(), center.y + (r * 0.6 * sin(a)).toFloat())) }
            drawCircle(colour, r * 0.22f)
        }
    }
}
