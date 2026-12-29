package app.qalam.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.qalam.ink.Art
import app.qalam.ink.Fit
import app.qalam.ink.donePractising
import app.qalam.ink.practice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Always at hand while practising: how did it go, once more, and enough. */
@Composable
internal fun PracticeBar(art: Art, comparing: Boolean, onCompare: () -> Unit, onEdit: (Art, Any?) -> Unit) {
    val p = art.practice ?: return
    Row(Modifier.panel(26).height(52.dp).padding(start = 18.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Practice", Modifier.padding(end = 10.dp), fontSize = 15.sp, color = Color.White)
        val wrote = p.tries.strokes.isNotEmpty()
        Button(onCompare, Modifier.height(40.dp), enabled = wrote) { Text(if (comparing) "Hide" else "Compare", maxLines = 1) }
        TextButton({ onEdit(art.with(p.tries.copy(strokes = emptyList())), null) }, enabled = wrote) { Text("Try again", maxLines = 1) }
        TextButton({ onEdit(art.donePractising(), null) }) { Text("End", maxLines = 1) }
    }
}

/** The attempt laid over its model, with what went wrong in colour. */
@Composable
internal fun FitSheet(art: Art, onClose: () -> Unit) {
    val p = art.practice
    val fit by produceState<Fit?>(null, p?.model?.strokes, p?.tries?.strokes) { value = p?.let { withContext(Dispatchers.Default) { Fit.of(it) } } }
    Column(
        Modifier.padding(20.dp).width(400.dp).panel().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PanelTitle("Compare", onClose)
        val f = fit
        if (f == null) {
            Text(if (p?.tries?.strokes.isNullOrEmpty()) "Write over the faded letters first." else "Comparing…", fontSize = 14.sp, color = Muted)
            return@Column
        }
        Text("${f.percent}% on the line", fontSize = 24.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
        f.picture?.let { Image(it.asImageBitmap(), "Your writing over the model", Modifier.fillMaxWidth().heightIn(max = 360.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF120D24)).padding(10.dp), contentScale = ContentScale.Fit) }
        Key(Fit.MISSED, "Missed: ${(f.missed * 100).roundToInt()}% of the model has no ink on it")
        Key(Fit.STRAY, "Outside: ${(f.stray * 100).roundToInt()}% of your ink is off the model")
        Text("An eighth of the nib either way still counts as on the line.", fontSize = 12.sp, lineHeight = 17.sp, color = Muted)
    }
}

@Composable
private fun Key(color: Int, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Spacer(Modifier.size(12.dp).background(Color(color), CircleShape))
        Text(text, fontSize = 13.sp, color = Color.White)
    }
}
