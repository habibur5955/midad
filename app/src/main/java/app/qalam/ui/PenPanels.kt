package app.qalam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.sqrt
import app.qalam.ink.*
import app.qalam.pens.*

/** The pen case: scripts on one side, art pens and the user's own on the other. */
@Composable
internal fun PenCase(desk: Desk, onPick: (Pen) -> Unit, onDelete: (Pen) -> Unit, onFinger: (Boolean) -> Unit, onClose: () -> Unit) {
    var english by remember { mutableStateOf(desk.pen.script.latin != null) }
    var deleting by remember { mutableStateOf<Pen?>(null) }
    Column(
        Modifier.padding(20.dp).widthIn(max = 860.dp).panel().padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text("Pens", Modifier.weight(1f), fontSize = 18.sp, color = Color.White)
            FilterChip(desk.fingerDraws, { onFinger(!desk.fingerDraws) }, { Text("Finger writes", fontSize = 13.sp) })
            TextButton(onClose) { Text("Close") }
        }
        Row(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(28.dp)) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(!english, { english = false }, SegmentedButtonDefaults.itemShape(0, 2), icon = {}) { Text("Arabic", fontSize = 13.sp) }
                    SegmentedButton(english, { english = true }, SegmentedButtonDefaults.itemShape(1, 2), icon = {}) { Text("English", fontSize = 13.sp) }
                }
                Row(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.width(92.dp))
                    for (m in NibMode.entries) {
                        Text(m.name, Modifier.weight(1f), fontSize = 12.sp, color = Muted, textAlign = TextAlign.Center)
                    }
                }
                for (script in Family.entries.filter { if (english) it.latin != null else it.isScript }) {
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        Column(Modifier.width(84.dp)) {
                            if (script.arabic != null) Text(script.arabic, fontSize = 20.sp, color = Color.White)
                            Text(script.title, fontSize = 12.sp, color = if (script.arabic != null) Muted else Color.White)
                        }
                        // Pointed pens only make sense with pressure.
                        if (script.modes.size == 1) Spacer(Modifier.weight(1f))
                        for (pen in desk.builtIn.filter { it.script == script }) {
                            PenCell(pen, pen.id == desk.pen.id, pen.title, Modifier.weight(1f)) { onPick(pen) }
                        }
                    }
                }
            }
            Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
                Text("Art pens", fontSize = 14.sp, color = Color.White)
                for (pair in desk.builtIn.filter { !it.script.isScript && it.script.latin == null }.chunked(2)) {
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                        for (pen in pair) {
                            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                                PenCell(pen, pen.id == desk.pen.id, pen.title, Modifier.fillMaxWidth()) { onPick(pen) }
                                Text(pen.title, fontSize = 12.sp, color = Muted, maxLines = 1)
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                if (desk.mine.isNotEmpty()) {
                    HorizontalDivider(Modifier.padding(vertical = 6.dp), color = PanelRaised)
                    Text("My pens", fontSize = 14.sp, color = Color.White)
                }
                for (pen in desk.mine) {
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        Column(Modifier.width(120.dp)) {
                            Text(pen.name.orEmpty(), fontSize = 14.sp, color = Color.White, maxLines = 2)
                            Text(pen.copy(name = null).title, fontSize = 12.sp, color = Muted)
                        }
                        PenCell(pen, pen.id == desk.pen.id, pen.name.orEmpty(), Modifier.weight(1f)) { onPick(pen) }
                        TextButton({ deleting = pen }) { Text("Delete") }
                    }
                }
            }
        }
    }
    deleting?.let { pen ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete \u201C${pen.name}\u201D?") },
            text = { Text("Strokes already written with it stay as they are.") },
            confirmButton = { TextButton({ onDelete(pen); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Keep") } },
        )
    }
}

@Composable
private fun PenCell(pen: Pen, on: Boolean, label: String, modifier: Modifier, onPick: () -> Unit) {
    Box(
        modifier.height(58.dp).clip(RoundedCornerShape(12.dp))
            .background(if (on) PanelRaised else Color.Transparent)
            .border(1.dp, if (on) Lavender else PanelRaised, RoundedCornerShape(12.dp))
            .clickable(onClick = onPick).semantics { selected = on; contentDescription = label },
        Alignment.Center,
    ) {
        PenPreview(pen, if (on) Lavender else Color.White, Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 4.dp))
    }
}

/** How the current pen behaves. Every pen keeps its own settings. */
@Composable
internal fun Feel(pen: Pen, onChange: (Pen) -> Unit, onReset: () -> Unit, onSaveAs: (String) -> Unit, onTest: () -> Unit, onClose: () -> Unit) {
    var naming by remember { mutableStateOf(false) }
    Column(
        Modifier.padding(20.dp).width(360.dp).panel().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PanelTitle("Feel", onClose)
        Text(pen.title, fontSize = 13.sp, color = Muted)

        FeelSlider("Steady hand", "Off", "Strong", pen.steadiness, 0f..1f) { onChange(pen.copy(steadiness = it)) }
        if (pen.mode == NibMode.Pressure) {
            FeelSlider("Pressure", "Light touch", "Firm press", pen.firmness, Pen.FIRMNESS) { onChange(pen.copy(firmness = it)) }
        }

        Text("Ink", fontSize = 14.sp, color = Color.White)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (f in Finish.entries) FilterChip(pen.finish == f, { onChange(pen.copy(finish = f)) }, { Text(f.name, fontSize = 13.sp) })
        }
        if (pen.script.shape != NibShape.Double) {
            // Squared, because the useful difference between thin nibs is tiny.
            FeelSlider("Nib thickness", "Razor", "Block", sqrt(pen.thickness), sqrt(Pen.THICKNESS.start)..1f) { onChange(pen.copy(thickness = it * it)) }
        }

        Text("Nib angle, ${pen.angleLabel}", fontSize = 14.sp, color = Color.White)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            AngleMode.entries.forEachIndexed { i, m ->
                SegmentedButton(
                    selected = pen.angleMode == m, onClick = { onChange(pen.copy(angleMode = m)) },
                    shape = SegmentedButtonDefaults.itemShape(i, AngleMode.entries.size), icon = {},
                ) { Text(m.name, fontSize = 13.sp, maxLines = 1) }
            }
        }
        Text(
            when (pen.angleMode) {
                AngleMode.Locked -> "The nib always keeps the angle you set."
                AngleMode.Turns -> "Each stroke starts at the angle you set, then turns as your pen turns."
                AngleMode.Follows -> "The nib lies across the way your pen leans, like a real flat pen. Hold the pen tilted."
            },
            fontSize = 12.sp, lineHeight = 17.sp, color = Muted,
        )
        if (pen.angleMode == AngleMode.Follows) {
            Slider(pen.trim, { onChange(pen.copy(trim = it)) }, Modifier.height(40.dp).semantics { contentDescription = "Adjust angle" }, valueRange = Pen.TRIM)
        } else {
            Slider(pen.angle, { onChange(pen.copy(angle = it)) }, Modifier.height(40.dp).semantics { contentDescription = "Nib angle" }, valueRange = Pen.ANGLE)
        }
        if (pen.angleMode == AngleMode.Turns) {
            FeelSlider("How much it turns", "A little", "Fully", pen.follow, 0f..1f) { onChange(pen.copy(follow = it)) }
        }
        Text("You can also drag the small nib on the toolbar to turn it.", fontSize = 12.sp, lineHeight = 17.sp, color = Muted)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button({ naming = true }) { Text("Save as my pen") }
            // A saved pen has no factory settings to go back to; resetting would destroy it.
            if (pen.name == null) TextButton(onReset) { Text("Reset pen") }
        }
        TextButton(onTest) { Text("Pencil button and pen test") }
    }
    if (naming) {
        var name by remember { mutableStateOf("My ${pen.script.title}") }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text("Name this pen") },
            text = { OutlinedTextField(name, { name = it.take(30) }, singleLine = true) },
            confirmButton = {
                TextButton({ onSaveAs(name.trim()); naming = false }, enabled = name.isNotBlank()) { Text("Save") }
            },
            dismissButton = { TextButton({ naming = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun FeelSlider(
    name: String, low: String, high: String, at: Float,
    range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit,
) {
    Column {
        Text(name, fontSize = 14.sp, color = Color.White)
        Slider(at, onChange, Modifier.height(40.dp).semantics { contentDescription = name }, valueRange = range)
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text(low, fontSize = 12.sp, color = Muted)
            Text(high, fontSize = 12.sp, color = Muted)
        }
    }
}

