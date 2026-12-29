package app.qalam.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.qalam.ink.*
import app.qalam.pens.Family
import app.qalam.pens.Lines
import app.qalam.pens.Pen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal enum class PageTab { Paper, Photo, Guides, Size }

/** Everything about what lies under the ink. */
@Composable
internal fun PageSheet(
    art: Art, tab: PageTab, onTab: (PageTab) -> Unit, screen: IntSize, mine: List<Paper>, pen: Pen,
    onEdit: (Art, Any?) -> Unit, onPaper: (Paper, Any?) -> Unit, onPapers: (List<Paper>) -> Unit,
    onGuides: (Guides) -> Unit, onPhoto: () -> Unit, onClose: () -> Unit,
) {
    Column(
        Modifier.padding(20.dp).width(380.dp).panel().padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PanelTitle("Page", onClose)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            PageTab.entries.forEachIndexed { i, t ->
                SegmentedButton(tab == t, { onTab(t) }, SegmentedButtonDefaults.itemShape(i, PageTab.entries.size), icon = {}) {
                    Text(t.name, fontSize = 13.sp, maxLines = 1)
                }
            }
        }
        key(tab) {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(10.dp)) {
                when (tab) {
                    PageTab.Paper -> {
                        if (art.photo != null) Hint("A photo lies over this paper. Fade, shrink or remove it in Photo to see the paper.")
                        PaperTab(art.paper, mine, onPaper, onPapers)
                    }
                    PageTab.Photo -> PhotoTab(art, onEdit, onPhoto)
                    PageTab.Guides -> GuidesTab(art.guides, pen, onGuides)
                    PageTab.Size -> SizeTab(art, screen, onEdit)
                }
            }
        }
    }
}

@Composable
private fun PaperTab(paper: Paper, mine: List<Paper>, onPaper: (Paper, Any?) -> Unit, onPapers: (List<Paper>) -> Unit) {
    var customising by rememberSaveable { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!customising, { customising = false }, { Text("Choose") })
        FilterChip(customising, { customising = true }, { Text("Customise") })
    }
    if (!customising) {
        if (mine.isNotEmpty()) {
            Heading("My papers")
            PaperRow(mine.map { "My paper" to it }, paper, onPaper)
            Heading("Ready made")
        }
        PaperRow(Paper.ready, paper, onPaper)
        return
    }
    for (row in Texture.entries.chunked(3)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (t in row) FilterChip(paper.texture == t, { onPaper(paper.copy(texture = t), null) }, { Text(t.title, Modifier.fillMaxWidth(), maxLines = 1, textAlign = TextAlign.Center) }, Modifier.weight(1f))
        }
    }
    ColourMixer("Paper colour", paper.color) { onPaper(paper.copy(color = it), "paper colour") }
    if (paper.texture.accented) ColourMixer("Pattern colour", paper.accent) { onPaper(paper.copy(accent = it), "paper accent") }
    Text("Finish", fontSize = 14.sp, color = Color.White)
    if (paper.texture != Texture.Smooth) {
        Mixer("Texture", paper.strength, 0f..1f, percent(paper.strength)) { onPaper(paper.copy(strength = it), "paper texture") }
        Mixer("Scale", paper.size, Paper.SIZE, "%.1f×".format(paper.size)) { onPaper(paper.copy(size = it), "paper scale") }
    }
    Mixer("Dark edges", paper.edge, 0f..1f, percent(paper.edge)) { onPaper(paper.copy(edge = it), "paper edge") }
    if (paper in mine) TextButton({ onPapers(mine - paper) }) { Text("Remove from my papers") }
    else Button({ onPapers(listOf(paper) + mine) }) { Text("Save to my papers") }
}

@Composable
private fun PaperRow(all: List<Pair<String, Paper>>, now: Paper, onPaper: (Paper, Any?) -> Unit) {
    for (row in all.chunked(3)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((name, p) in row) {
                val on = p == now
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).clickable { onPaper(p, null) }
                        .semantics(mergeDescendants = true) { selected = on },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val picture by produceState<ImageBitmap?>(null, p) { value = withContext(Dispatchers.Default) { sampleOf(p) } }
                    Box(
                        Modifier.fillMaxWidth().aspectRatio(1.5f).clip(RoundedCornerShape(10.dp)).background(Color(p.color))
                            .border(if (on) 2.dp else 1.dp, if (on) Lavender else PanelRaised, RoundedCornerShape(10.dp)),
                    ) { picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) } }
                    Text(name, fontSize = 11.sp, color = if (on) Color.White else Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

private fun sampleOf(p: Paper): ImageBitmap {
    val b = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888)
    android.graphics.Canvas(b).apply {
        scale(0.4f, 0.4f)
        drawPaper(p, 750f, 500f)
        drawEdge(p.edge, 750f, 500f)
    }
    return b.asImageBitmap()
}

@Composable
private fun PhotoTab(art: Art, onEdit: (Art, Any?) -> Unit, onPhoto: () -> Unit) {
    val p = art.photo
    if (p == null) {
        Hint("Put your own picture behind the writing. It is copied into this page, so the original can be moved or deleted.")
        Button(onPhoto) { Text("Choose a photo") }
        return
    }
    Hint("Drag the photo to move it. Pull a corner to resize it, or the handle on top to turn it.")
    fun set(l: PhotoLook, key: String?) = onEdit(art.copy(photo = l), key)
    val fill = p.filling(art.width, art.height).width
    // Zooming keeps the photo's centre still.
    // Squared, so small sizes get their share of the slider.
    Mixer("Size", sqrt(p.width / fill), 0.3f..2f, percent(p.width / fill)) { set(p.copy(width = fill * it * it), "photo size") }
    Mixer("Fade", p.fade, 0f..1f, percent(p.fade)) { set(p.copy(fade = it), "photo fade") }
    Mixer("Light", p.light, -0.9f..0.9f, "%+d".format((p.light * 100).roundToInt())) { set(p.copy(light = if (abs(it) < 0.03f) 0f else it), "photo light") }
    Mixer("Colour", p.colour, 0f..1.6f, percent(p.colour)) { set(p.copy(colour = if (abs(it - 1) < 0.03f) 1f else it), "photo colour") }
    Mixer("Blur", p.blur, 0f..1f, percent(p.blur)) { set(p.copy(blur = it), "photo blur") }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ set(p.filling(art.width, art.height), null) }) { Text("Fill page") }
        OutlinedButton({ set(PhotoLook(p.photo, p.x, p.y, p.width, p.turn), null) }) { Text("Reset look") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onPhoto) { Text("Change photo") }
        TextButton({ onEdit(art.copy(photo = null), null) }) { Text("Remove photo") }
    }
}

@Composable
private fun GuidesTab(g: Guides, pen: Pen, onGuides: (Guides) -> Unit) {
    val latin = pen.script.latin
    fun Guides.english(l: Lines) = copy(latin = true, waist = l.waist, above = l.above, below = l.below, slant = l.slant, columns = l.slant > 0)
    fun Guides.arabic() = copy(latin = false, columns = false, above = pen.script.alif, below = 4)
    // Lines first appear the way the pen in hand needs them.
    Toggle("Show guides", g.on) { onGuides(g.copy(on = it).let { n -> if (it && latin != null && !g.latin) n.english(latin) else if (it && pen.script.isScript && g.latin) n.arabic() else n }) }
    Hint(if (g.latin) "Lines spaced in nib widths, the way scribes measure letters. They never show in the finished picture." else "Lines spaced in nuqtas, the dots your nib makes. They never show in the finished picture.")
    if (!g.on) return
    Toggle("Follow the pen's nib", g.followsNib) { onGuides(g.copy(followsNib = it)) }
    Choice("Lines for", listOf("Arabic" to false, "English" to true), g.latin, true) { onGuides(if (it) g.english(latin ?: Family.Italic.latin!!) else g.arabic()) }
    if (g.latin && latin != null) {
        OutlinedButton({ onGuides(g.english(latin)) }) { Text("${pen.script.title} proportions") }
    } else if (!g.latin && pen.script.isScript) {
        OutlinedButton({ onGuides(g.copy(above = pen.script.alif)) }) { Text("${pen.script.title} height, ${pen.script.alif} nuqtas") }
    }
    if (g.latin) Mixer("Small letters", g.waist.toFloat(), 0f..10f, "${g.waist}", steps = 9) { onGuides(g.copy(waist = it.roundToInt())) }
    Mixer(if (g.latin) "Tall letters" else "Above", g.above.toFloat(), 1f..12f, "${g.above}", steps = 10) { onGuides(g.copy(above = it.roundToInt())) }
    Mixer("Below", g.below.toFloat(), 0f..10f, "${g.below}", steps = 9) { onGuides(g.copy(below = it.roundToInt())) }
    Mixer("Between lines", g.gap.toFloat(), 0f..8f, "${g.gap}", steps = 7) { onGuides(g.copy(gap = it.roundToInt())) }
    Mixer("Position", g.shift, -0.5f..0.5f, "%+d%%".format((g.shift * 100).roundToInt())) { onGuides(g.copy(shift = it)) }
    if (g.latin) Mixer("Slant", g.slant, 0f..45f, "${g.slant.roundToInt()}°") { onGuides(g.copy(slant = it)) }
    Mixer("Slope", g.slope, -30f..30f, "${g.slope.roundToInt()}°") { onGuides(g.copy(slope = if (abs(it) < 1f) 0f else it)) }
    Mixer("Darkness", g.strength, 0.1f..1f, percent(g.strength)) { onGuides(g.copy(strength = it)) }
    Toggle(if (g.latin) "Nib-width ladder" else "Nuqta dots", g.dots) { onGuides(g.copy(dots = it)) }
    Toggle(if (g.latin) "Slant lines" else "Upright lines", g.columns) { onGuides(g.copy(columns = it)) }
}

private class Shape(val name: String, val size: IntSize)

/** Other shapes get as much paper as the screen has, so nibs keep the same size against the page. */
private fun shapes(screen: IntSize): List<Shape> {
    val area = screen.width.toFloat() * screen.height
    fun of(name: String, ratio: Float) = Shape(name, IntSize(sqrt(area * ratio).roundToInt(), sqrt(area / ratio).roundToInt()))
    return listOf(
        Shape("Screen", screen), Shape("Screen, upright", IntSize(screen.height, screen.width)), of("Square", 1f),
        of("Post 4:5", 0.8f), of("Reel 9:16", 9 / 16f), of("Wide 16:9", 16 / 9f),
        of("A4 upright", 0.7071f), of("A4 flat", 1.4142f), of("Banner 3:1", 3f),
    )
}

@Composable
private fun SizeTab(art: Art, screen: IntSize, onEdit: (Art, Any?) -> Unit) {
    Hint("Your writing keeps its size and stays centred. Anything left outside comes back if you choose a larger shape.")
    for (row in shapes(screen).chunked(3)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (s in row) {
                val on = art.width == s.size.width && art.height == s.size.height
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(if (on) PanelRaised else Color.Transparent)
                        .border(1.dp, if (on) Lavender else PanelRaised, RoundedCornerShape(12.dp))
                        .clickable { onEdit(art.resized(s.size.width, s.size.height), null) }
                        .semantics(mergeDescendants = true) { contentDescription = s.name; selected = on }.padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(64.dp), Alignment.Center) {
                        val r = s.size.width / s.size.height.toFloat()
                        Box(Modifier.size((56 * minOf(1f, r)).dp, (56 / maxOf(1f, r)).dp).background(Color(art.paper.color), RoundedCornerShape(2.dp)))
                    }
                    Text(s.name, fontSize = 11.sp, color = Color.White, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun Toggle(name: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(name, fontSize = 14.sp, color = Color.White)
        Switch(on, null, Modifier.padding(vertical = 6.dp))
    }
}

@Composable
private fun Heading(text: String) = Text(text, fontSize = 13.sp, color = Muted)

@Composable
private fun Hint(text: String) = Text(text, fontSize = 13.sp, lineHeight = 18.sp, color = Muted)

private fun percent(v: Float) = "${(v * 100).roundToInt()}%"
