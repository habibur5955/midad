package app.qalam.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.qalam.art.Take
import app.qalam.ink.Art
import app.qalam.ink.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/** Getting the finished work out: as a picture of any size, or as outlines other programs can edit. */
@Composable
internal fun ExportSheet(
    art: Art, make: suspend (Take, (Float) -> Unit) -> File?, keep: suspend (File, String) -> String?,
    onShare: (File, String) -> Unit, onReplay: () -> Unit, onHint: (String) -> Unit, onClose: () -> Unit,
) {
    var format by rememberSaveable { mutableStateOf(Take.Format.Png) }
    var paper by rememberSaveable { mutableStateOf(true) }
    var trimmed by rememberSaveable { mutableStateOf(true) }
    var longSide by rememberSaveable { mutableIntStateOf(4096) }
    val take = Take(format, paper, trimmed && !paper, longSide)
    val area = remember(art, paper, trimmed) { take.area(art) }

    // Belongs to this panel: closing it stops the work.
    val scope = rememberCoroutineScope()
    var work by remember { mutableStateOf<Job?>(null) }
    var done by remember { mutableFloatStateOf(0f) }

    fun run(then: suspend (File) -> Unit) {
        done = 0f
        work = scope.launch {
            val file = make(take) { done = it }
            if (file == null) onHint("Could not export. Is the tablet out of space?") else then(file)
        }.also { it.invokeOnCompletion { work = null } }
    }

    Column(
        Modifier.padding(20.dp).width(380.dp).panel().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PanelTitle("Export", onClose)
        val picture by produceState<ImageBitmap?>(null, art, paper, trimmed) {
            value = area?.let { withContext(Dispatchers.Default) { art.toBitmap(700, paper, it).asImageBitmap() } }
        }
        Box(Modifier.fillMaxWidth().height(200.dp).clip(RoundedCornerShape(10.dp)), Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                // The usual chequers for nothing, in greys that both light and dark ink stand out from.
                val s = 12.dp.toPx()
                drawRect(if (paper) PanelRaised else Color(0xFFB4B0BE))
                if (!paper) for (y in 0..(size.height / s).toInt()) for (x in 0..(size.width / s).toInt()) {
                    if ((x + y) % 2 == 0) drawRect(Color(0xFF9C98A8), Offset(x * s, y * s), Size(s, s))
                }
            }
            picture?.takeIf { area != null }?.let { Image(it, "Preview", Modifier.fillMaxSize().padding(8.dp), contentScale = ContentScale.Fit) }
        }

        val idle = work == null
        OutlinedButton(onReplay, Modifier.fillMaxWidth(), enabled = idle && !art.isEmpty) { Text("Replay the writing, or save it as video") }
        Choice("Format", Take.Format.entries.map { it.title to it }, format, idle) { format = it }
        Choice("Background", listOf("With paper" to true, "Transparent" to false), paper, idle) { paper = it }
        if (!paper) Choice("Edges", listOf("Trim to ink" to true, "Whole page" to false), trimmed, idle) { trimmed = it }
        if (format == Take.Format.Png) Choice("Size", listOf("Small" to 2048, "Large" to 4096, "Print" to 8192), longSide, idle) { longSide = it }
        Text(
            when {
                area == null -> "There is no ink on the page yet."
                format == Take.Format.Pdf -> "One page to print or send, sharp at any size." + if (paper) " The paper goes in as a picture." else ""
                format == Take.Format.Svg -> "Smooth outlines for Illustrator, Inkscape, Figma or a cutting machine. Sharp at any size." + if (paper) " The paper goes in as a picture." else ""
                else -> take.size(area).let { (w, h) -> "$w × $h pixels" }
            },
            fontSize = 13.sp, lineHeight = 18.sp, color = Muted,
        )
        if (idle) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ run { file -> onHint(keep(file, take.mime)?.let { "Saved in $it" } ?: "Could not save the picture") } }, enabled = area != null) { Text("Save to tablet") }
                OutlinedButton({ run { file -> onShare(file, take.mime) } }, enabled = area != null) { Text("Share") }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LinearProgressIndicator({ done }, Modifier.weight(1f).semantics { contentDescription = "Exporting" })
                Text("${(done * 100).roundToInt()}%", fontSize = 13.sp, color = Color.White)
                TextButton({ work?.cancel() }) { Text("Stop") }
            }
        }
    }
}

@Composable
internal fun <T> Choice(name: String, all: List<Pair<String, T>>, now: T, enabled: Boolean, onPick: (T) -> Unit) {
    Text(name, fontSize = 13.sp, color = Muted)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        all.forEachIndexed { i, (title, value) ->
            SegmentedButton(now == value, { onPick(value) }, SegmentedButtonDefaults.itemShape(i, all.size), enabled = enabled, icon = {}) {
                Text(title, fontSize = 13.sp, maxLines = 1)
            }
        }
    }
}
