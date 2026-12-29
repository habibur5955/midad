package app.qalam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.qalam.ink.Art
import app.qalam.ink.Layer
import app.qalam.ink.practice
import app.qalam.ink.practising
import kotlin.math.roundToInt

@Composable
internal fun Swatch(name: String, color: Color, on: Boolean, size: Int = 40, onClick: () -> Unit) {
    Box(
        Modifier.size(size.dp).clip(CircleShape).clickable(onClick = onClick)
            .semantics { contentDescription = name; selected = on }
            .border(2.dp, if (on) Lavender else Color.Transparent, CircleShape)
            .padding(5.dp).background(color, CircleShape)
            .border(1.dp, Color.White.copy(alpha = 0.35f), CircleShape),
    )
}

/** Named inks, and three sliders to mix any other. */
@Composable
internal fun InkSheet(ink: Int, onInk: (Int) -> Unit, onClose: () -> Unit) {
    Column(
        Modifier.padding(20.dp).width(330.dp).panel().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PanelTitle("Ink", onClose)
        for (row in Inks.chunked(5)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                for ((name, c) in row) Swatch("$name ink", c, c.toArgb() == ink, 52) { onInk(c.toArgb()) }
            }
        }
        ColourMixer("Mix your own", ink, onInk)
    }
}

@Composable
internal fun ColourMixer(title: String, color: Int, onColor: (Int) -> Unit) {
    // Kept here rather than read back from the colour each time, which forgets the hue of black and white.
    var hsv by remember { mutableStateOf(FloatArray(3)) }
    val shown = if (android.graphics.Color.HSVToColor(hsv) == color) hsv else FloatArray(3).also { android.graphics.Color.colorToHSV(color, it) }
    fun mix(i: Int, v: Float) {
        hsv = shown.copyOf().also { it[i] = v }
        onColor(android.graphics.Color.HSVToColor(hsv))
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, fontSize = 14.sp, color = Color.White)
        Box(Modifier.weight(1f).height(28.dp).background(Color(color), RoundedCornerShape(8.dp)).border(1.dp, Muted, RoundedCornerShape(8.dp)))
    }
    Mixer("Hue", shown[0], 0f..359f) { mix(0, it) }
    Mixer("Strength", shown[1], 0f..1f) { mix(1, it) }
    Mixer("Brightness", shown[2], 0f..1f) { mix(2, it) }
}

@Composable
internal fun Mixer(name: String, at: Float, range: ClosedFloatingPointRange<Float>, value: String? = null, steps: Int = 0, onChange: (Float) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, Modifier.width(84.dp), fontSize = 12.sp, color = Muted)
        Slider(at, onChange, Modifier.weight(1f).height(36.dp).semantics { contentDescription = name }, valueRange = range, steps = steps)
        if (value != null) Text(value, Modifier.width(48.dp).padding(start = 8.dp), fontSize = 12.sp, color = Color.White)
    }
}

/** The layers, topmost first, as they lie on the paper. */
@Composable
internal fun LayerSheet(art: Art, onEdit: (Art, Any?) -> Unit, onPick: (Layer) -> Unit, onClose: () -> Unit) {
    Column(
        Modifier.padding(20.dp).width(360.dp).panel().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PanelTitle("Layers", onClose)
        for (l in art.layers.asReversed()) {
            val on = l.id == art.active.id
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(if (on) PanelRaised else Color.Transparent)
                    .border(1.dp, if (on) Lavender else PanelRaised, RoundedCornerShape(12.dp))
                    .clickable { onPick(l) }.semantics { selected = on }.padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(l.name, fontSize = 14.sp, color = if (l.visible) Color.White else Muted)
                        val n = l.strokes.size
                        Text(if (n == 0) "Empty" else if (n == 1) "1 stroke" else "$n strokes", fontSize = 12.sp, color = Muted)
                    }
                    IconAction(if (l.locked) "Unlock ${l.name}" else "Lock ${l.name}", onClick = { onEdit(art.with(l.copy(locked = !l.locked)), null) }) { lockIcon(if (l.locked) Lavender else Muted, l.locked) }
                    IconAction(if (l.visible) "Hide ${l.name}" else "Show ${l.name}", onClick = { onEdit(art.with(l.copy(visible = !l.visible)), null) }) { eyeIcon(if (l.visible) Color.White else Muted, l.visible) }
                }
                if (on) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${(l.opacity * 100).roundToInt()}%", Modifier.width(44.dp), fontSize = 12.sp, color = Color.White)
                        Slider(
                            l.opacity, { onEdit(art.with(l.copy(opacity = it)), "opacity ${l.id}") },
                            Modifier.weight(1f).height(36.dp).semantics { contentDescription = "Opacity" }, valueRange = 0.05f..1f,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconAction("Move up", art.layers.last() !== l, onClick = { onEdit(art.moving(l, 1), null) }) { arrowIcon(it, true) }
                        IconAction("Move down", art.layers.first() !== l, onClick = { onEdit(art.moving(l, -1), null) }) { arrowIcon(it, false) }
                        Spacer(Modifier.weight(1f))
                        TextButton({ onEdit(art.with(l.copy(strokes = emptyList())), null) }, enabled = l.strokes.isNotEmpty() && !l.locked) { Text("Clear") }
                        TextButton({ onEdit(art.removing(l), null) }, enabled = art.layers.size > 1 && !l.locked) { Text("Delete") }
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val room = art.layers.size < Art.MAX_LAYERS
            Button({ onEdit(art.addingLayer(), null) }, enabled = room) { Text("Add layer") }
            OutlinedButton({ onEdit(art.practising(art.active), null); onClose() }, enabled = room && art.practice == null && art.active.strokes.isNotEmpty()) { Text("Practise this layer") }
        }
        if (art.layers.size == Art.MAX_LAYERS) Text("${Art.MAX_LAYERS} layers is the most a page can hold.", fontSize = 12.sp, color = Muted)
    }
}
