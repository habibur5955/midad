package app.qalam.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.qalam.ink.AngleMode
import app.qalam.ink.Box
import app.qalam.ink.Nib
import app.qalam.ink.NibMode
import app.qalam.ink.Node
import app.qalam.ink.StrokeBuilder
import app.qalam.ink.addHulls
import app.qalam.ink.drawInk
import app.qalam.ink.inkPaint
import app.qalam.pens.Pen
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

internal val Panel = Color(0xFF1E1638)
internal val PanelRaised = Color(0xFF33285A)
internal val Lavender = Color(0xFFCDBEFF)
internal val Muted = Color(0xFFA79CC9)
internal val Good = Color(0xFF8FE3B0)
internal val Warn = Color(0xFFFFC38A)

/** Traditional and modern inks. The first four stay on the toolbar. */
internal val Inks = listOf(
    "Black" to Color(0xFF16121C), "Green" to Color(0xFF0C5A24), "Crimson" to Color(0xFF8C1420), "White" to Color(0xFFFFF8F2),
    "Walnut" to Color(0xFF4A2C1A), "Sepia" to Color(0xFF7A4A28), "Rust" to Color(0xFFB04A1E), "Saffron" to Color(0xFFE0921B),
    "Gold" to Color(0xFFB8892B), "Pale gold" to Color(0xFFE8CF8A), "Vermilion" to Color(0xFFD8341F), "Rose" to Color(0xFFC94F74),
    "Aubergine" to Color(0xFF46173F), "Violet" to Color(0xFF5B3A9E), "Lapis" to Color(0xFF1F3F9C), "Midnight" to Color(0xFF14213F),
    "Turquoise" to Color(0xFF0E8C8C), "Teal" to Color(0xFF0B4F55), "Olive" to Color(0xFF5E6420), "Grey" to Color(0xFF6E6A75),
)

/** Marks a panel's own ground, so a palm resting on it does not write on the paper beneath. */
internal fun Modifier.panel(radius: Int = 20) =
    clip(RoundedCornerShape(radius.dp)).background(Panel).pointerInput(Unit) { detectDragGestures { _, _ -> } }

/** The pen's typical stroke, inked by the real engine, so its picture never lies about its ink. */
@Composable
internal fun PenPreview(pen: Pen, color: Color, modifier: Modifier) {
    val look = pen.copy(id = "", name = null)
    Spacer(
        modifier.drawWithCache {
            val picture = samplePicture(look, color.toArgb(), size.width.toInt(), size.height.toInt())?.asImageBitmap()
            onDrawBehind { picture?.let { drawImage(it) } }
        },
    )
}

private fun samplePicture(pen: Pen, color: Int, w: Int, h: Int): Bitmap? {
    if (w < 8 || h < 8) return null
    // Pens differ in size far more than fits here, so the picture only hints at it.
    val grown = (pen.widthMm / pen.script.widthMm).coerceIn(0.5f, 1.5f)
    val nib = pen.nibOfWidth(h * pen.script.sampleNib * grown)
    val pad = nib.widthPx * 0.42f
    val s = pen.script.sample
    // Square boxes for scripts, so letters keep their proportions; wide ones for plain waves.
    val bw = if (pen.script.isScript || pen.script.latin != null) minOf(w - 2 * pad, (h - 2 * pad) * if (pen.script.latin != null) 1.5f else 2.4f) else w - 2 * pad
    val bh = h - 2 * pad
    fun x(v: Float) = (w - bw) / 2 + v * bw
    fun y(v: Float) = pad + v * bh
    val curves = s.size / 6
    val nodes = ArrayList<Node>()
    for (c in 0 until curves) for (i in (if (c == 0) 0 else 1)..40) {
        val t = i / 40f
        val u = 1 - t
        fun q(k: Int): Float {
            val at = c * 6 + k
            return u * u * u * s[at] + 3 * u * u * t * s[at + 2] + 3 * u * t * t * s[at + 4] + t * t * t * s[at + 6]
        }
        val along = (c + t) / curves
        val pressure = sin(PI.toFloat() * (0.12f + 0.88f * along)).coerceIn(0f, 1f)
        val open = if (pen.mode == NibMode.Classic) 1f else nib.minWidthRatio + (1 - nib.minWidthRatio) * pressure
        val angle = if (pen.angleMode == AngleMode.Follows) pen.angle + pen.trim else pen.angle
        nodes.add(Node(x(q(0)), y(q(1)), nib.widthPx * open, angle * PI.toFloat() / 180))
    }
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val path = android.graphics.Path().apply { addHulls(StrokeBuilder.sweep(nib, nodes), Box(-1e6f, -1e6f, 1e6f, 1e6f)) }
    android.graphics.Canvas(bmp).drawInk(path, nib, color)
    return bmp
}

@Composable
internal fun NibPreview(pen: Pen, modifier: Modifier) {
    Canvas(modifier) {
        val angle = if (pen.angleMode == AngleMode.Follows) pen.angle + pen.trim else pen.angle
        val thick = pen.thickness.coerceAtLeast(0.13f)
        // Turned square nibs need room for their corners.
        val width = size.width * if (thick > 0.5f) 0.62f else 0.92f
        val nib = Nib(NibMode.Classic, width, angle, thick, pen.script.cornerCut, shape = pen.script.shape)
        val mark = StrokeBuilder.sweep(nib, listOf(Node(center.x, center.y, width, angle * PI.toFloat() / 180)))
        val path = android.graphics.Path().apply { addHulls(mark, Box(-1e6f, -1e6f, 1e6f, 1e6f)) }
        drawContext.canvas.nativeCanvas.drawPath(path, inkPaint(Lavender.toArgb()))
    }
}

/** The nib, seen from above. Dragging across it turns it. */
@Composable
internal fun NibDial(pen: Pen, onTurn: (Float) -> Unit, onTurning: (Boolean) -> Unit) {
    val turn by rememberUpdatedState(onTurn)
    val turning by rememberUpdatedState(onTurning)
    Column(
        Modifier.width(60.dp).fillMaxHeight()
            .semantics { contentDescription = "Nib angle, drag to turn" }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { turning(true) }, onDragEnd = { turning(false) }, onDragCancel = { turning(false) },
                ) { change, d ->
                    change.consume()
                    turn((d.x - d.y) / 3.dp.toPx())
                }
            },
        Arrangement.Center, Alignment.CenterHorizontally,
    ) {
        NibPreview(pen, Modifier.size(38.dp))
        Text(pen.angleLabel, fontSize = 12.sp, color = Color.White)
    }
}

internal val Pen.angleLabel get() = if (angleMode == AngleMode.Follows) "%+d°".format(trim.roundToInt()) else "${angle.roundToInt()}°"

internal val Pen.title get() = (name ?: script.title) + if (script.modes.size > 1) ", ${mode.name}" else ""

@Composable
internal fun Setting(name: String, value: String, at: Float, range: ClosedFloatingPointRange<Float>, compact: Boolean, onChange: (Float) -> Unit) {
    Column(Modifier.width(if (compact) 110.dp else 150.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), Arrangement.SpaceBetween) {
            Text(name, fontSize = 12.sp, color = Muted)
            Text(value, fontSize = 12.sp, color = Color.White)
        }
        Slider(at, onChange, Modifier.height(36.dp).semantics { contentDescription = name }, valueRange = range)
    }
}

@Composable
internal fun IconAction(name: String, enabled: Boolean = true, on: Boolean = false, onClick: () -> Unit, icon: DrawScope.(Color) -> Unit) {
    IconButton(
        onClick, enabled = enabled,
        modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(if (on) PanelRaised else Color.Transparent)
            .semantics { contentDescription = name; selected = on },
    ) {
        Canvas(Modifier.size(26.dp)) { icon(if (enabled) Color.White else Muted.copy(alpha = 0.4f)) }
    }
}

@Composable
internal fun PanelTitle(title: String, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
        TextButton(onClose) { Text("Close") }
    }
}

/** Line icons on a unit square. */
internal fun DrawScope.lines(tint: Color, build: Path.(Float) -> Unit) = drawPath(
    Path().apply { build(size.minDimension) }, tint,
    style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
)

internal fun Path.polyline(s: Float, vararg p: Float, closed: Boolean = false) {
    moveTo(p[0] * s, p[1] * s)
    for (i in 2 until p.size step 2) lineTo(p[i] * s, p[i + 1] * s)
    if (closed) close()
}

internal fun DrawScope.undoIcon(tint: Color) = lines(tint) { s ->
    polyline(s, .36f, .2f, .14f, .42f, .36f, .64f)
    moveTo(s * .14f, s * .42f); lineTo(s * .6f, s * .42f)
    cubicTo(s * .92f, s * .42f, s * .92f, s * .84f, s * .6f, s * .84f); lineTo(s * .42f, s * .84f)
}

internal fun DrawScope.redoIcon(tint: Color) = scale(-1f, 1f) { undoIcon(tint) }

internal fun DrawScope.eraserIcon(tint: Color) = lines(tint) { s ->
    polyline(s, .58f, .14f, .88f, .44f, .5f, .82f, .3f, .82f, .1f, .62f, closed = true)
    polyline(s, .34f, .38f, .64f, .68f)
    polyline(s, .5f, .82f, .9f, .82f)
}

internal fun DrawScope.layersIcon(tint: Color) = lines(tint) { s ->
    polyline(s, .5f, .1f, .92f, .34f, .5f, .58f, .08f, .34f, closed = true)
    polyline(s, .1f, .53f, .5f, .76f, .9f, .53f)
    polyline(s, .1f, .7f, .5f, .93f, .9f, .7f)
}

internal fun DrawScope.galleryIcon(tint: Color) = lines(tint) { s ->
    for (x in listOf(.1f, .56f)) for (y in listOf(.1f, .56f)) {
        polyline(s, x, y, x + .34f, y, x + .34f, y + .34f, x, y + .34f, closed = true)
    }
}

internal fun DrawScope.eyeIcon(tint: Color, open: Boolean) = lines(tint) { s ->
    moveTo(s * .06f, s * .5f); quadraticTo(s * .5f, s * .06f, s * .94f, s * .5f); quadraticTo(s * .5f, s * .94f, s * .06f, s * .5f)
    addOval(Rect(Offset(s * .5f, s * .5f), s * .14f))
    if (!open) polyline(s, .14f, .9f, .86f, .1f)
}

internal fun DrawScope.lockIcon(tint: Color, locked: Boolean) = lines(tint) { s ->
    polyline(s, .2f, .46f, .8f, .46f, .8f, .9f, .2f, .9f, closed = true)
    moveTo(s * .32f, s * .46f); lineTo(s * .32f, s * .3f)
    cubicTo(s * .32f, s * .04f, s * .68f, s * .04f, s * .68f, s * .3f)
    if (locked) lineTo(s * .68f, s * .46f)
}

internal fun DrawScope.arrowIcon(tint: Color, up: Boolean) = lines(tint) { s ->
    if (up) polyline(s, .22f, .62f, .5f, .34f, .78f, .62f) else polyline(s, .22f, .38f, .5f, .66f, .78f, .38f)
}

internal fun DrawScope.pickIcon(tint: Color) = lines(tint) { s ->
    // A loop of rope with its loose end.
    addOval(Rect(s * .08f, s * .1f, s * .92f, s * .66f))
    moveTo(s * .34f, s * .64f); quadraticTo(s * .44f, s * .8f, s * .26f, s * .94f)
}

internal fun DrawScope.pageIcon(tint: Color) = lines(tint) { s ->
    polyline(s, .16f, .1f, .84f, .1f, .84f, .9f, .16f, .9f, closed = true)
    polyline(s, .16f, .74f, .4f, .5f, .56f, .66f, .68f, .56f, .84f, .7f)
    addOval(Rect(Offset(s * .62f, s * .32f), s * .08f))
}

internal fun DrawScope.copyIcon(tint: Color) = lines(tint) { s ->
    polyline(s, .1f, .1f, .64f, .1f, .64f, .64f, .1f, .64f, closed = true)
    polyline(s, .36f, .78f, .36f, .9f, .9f, .9f, .9f, .36f, .78f, .36f)
}

internal fun DrawScope.mirrorIcon(tint: Color) = lines(tint) { s ->
    polyline(s, .5f, .08f, .5f, .92f)
    polyline(s, .36f, .24f, .36f, .76f, .08f, .76f, closed = true)
    polyline(s, .64f, .24f, .64f, .76f, .92f, .76f, closed = true)
}

internal fun DrawScope.binIcon(tint: Color) = lines(tint) { s ->
    polyline(s, .1f, .24f, .9f, .24f)
    polyline(s, .36f, .24f, .4f, .08f, .6f, .08f, .64f, .24f)
    polyline(s, .2f, .24f, .28f, .92f, .72f, .92f, .8f, .24f)
}

internal fun DrawScope.exportIcon(tint: Color) = lines(tint) { s ->
    polyline(s, .3f, .3f, .5f, .1f, .7f, .3f)
    polyline(s, .5f, .1f, .5f, .62f)
    polyline(s, .3f, .46f, .14f, .46f, .14f, .92f, .86f, .92f, .86f, .46f, .7f, .46f)
}

/** Two arrow heads, pointing together to fold and apart to unfold. */
internal fun DrawScope.foldIcon(tint: Color, folded: Boolean) = lines(tint) { s ->
    if (folded) { polyline(s, .4f, .24f, .14f, .5f, .4f, .76f); polyline(s, .6f, .24f, .86f, .5f, .6f, .76f) }
    else { polyline(s, .14f, .24f, .4f, .5f, .14f, .76f); polyline(s, .86f, .24f, .6f, .5f, .86f, .76f) }
}
