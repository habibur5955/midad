package app.qalam.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.qalam.ink.Art
import app.qalam.ink.Film
import app.qalam.ink.FilmPainter
import app.qalam.ink.FilmShape
import app.qalam.ink.Replay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

private fun clock(s: Float) = s.roundToInt().let { "%d:%02d".format(it / 60, it % 60) }

/** Longer than this, writing at its true speed makes a video nobody can use. */
private const val LONGEST = 300f

/** Watches the page write itself, and saves that as a video. */
@Composable
internal fun ReplayScreen(
    art: Art, credit: Boolean, onCredit: (Boolean) -> Unit, make: suspend (Film, (Float) -> Unit) -> File?, keep: suspend (File, String) -> String?,
    onShare: (File, String) -> Unit, onHint: (String) -> Unit, onClose: () -> Unit,
) {
    val replay = remember(art) { Replay(art) }
    var shape by rememberSaveable { mutableStateOf(FilmShape.Page) }
    var seconds by rememberSaveable { mutableStateOf<Int?>(15) }
    val film = remember(replay, shape, seconds, credit) { Film(replay, shape, seconds, if (credit) About.LINE else null) }
    var at by remember { mutableFloatStateOf(0f) }
    var playing by remember { mutableStateOf(true) }
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }

    val scope = rememberCoroutineScope()
    var work by remember { mutableStateOf<Job?>(null) }
    var done by remember { mutableFloatStateOf(0f) }
    val idle = work == null

    fun run(then: suspend (File) -> Unit) {
        done = 0f
        playing = false
        work = scope.launch {
            val file = make(film) { done = it }
            if (file == null) onHint("Could not make the video. Is the tablet out of space?") else then(file)
        }.also { it.invokeOnCompletion { work = null } }
    }

    // The screen may not go dark while someone is watching or a video is being made.
    val window = LocalActivity.current?.window
    val awake = playing || !idle
    DisposableEffect(awake) {
        if (awake) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    LaunchedEffect(film) { at = 0f; playing = idle }
    LaunchedEffect(film, playing) {
        if (!playing) return@LaunchedEffect
        if (at >= film.length) at = 0f
        var last = withFrameNanos { it }
        while (at < film.length) withFrameNanos { now ->
            at = (at + (now - last) / 1e9f).coerceAtMost(film.length)
            last = now
        }
        playing = false
    }

    // Swallows every touch, so nothing beneath can be written on.
    Row(Modifier.fillMaxSize().background(Panel).clickable(remember { MutableInteractionSource() }, null) {}) {
        Column(Modifier.weight(1f).fillMaxHeight().padding(24.dp)) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
                val room = constraints
                val f = film.frame
                LaunchedEffect(film, room) {
                    val fit = minOf(room.maxWidth / (f.r - f.l), room.maxHeight / (f.b - f.t))
                    val (w, h) = film.size((maxOf(f.r - f.l, f.b - f.t) * fit).toInt().coerceIn(2, 2600))
                    withContext(Dispatchers.Default) {
                        val painter = FilmPainter(film, w, h)
                        // The screen may still be reading the last picture, so they take turns.
                        val shown = List(3) { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }
                        var turn = 0
                        snapshotFlow { at }.conflate().collect {
                            if (painter.show(it) || turn == 0) {
                                val b = shown[turn++ % shown.size]
                                Canvas(b).drawBitmap(painter.picture, 0f, 0f, null)
                                frame = b.asImageBitmap()
                            }
                        }
                    }
                }
                val density = androidx.compose.ui.platform.LocalDensity.current
                frame?.let {
                    val size = with(density) { it.width.toDp() to it.height.toDp() }
                    Image(it, "Replay", Modifier.size(size.first, size.second))
                } ?: CircularProgressIndicator()
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(if (playing) "Pause" else "Play", idle, onClick = { playing = !playing }) { c ->
                    lines(c) { s ->
                        if (playing) { polyline(s, .32f, .18f, .32f, .82f); polyline(s, .68f, .18f, .68f, .82f) }
                        else polyline(s, .26f, .14f, .84f, .5f, .26f, .86f, closed = true)
                    }
                }
                Text(clock(at), Modifier.padding(horizontal = 10.dp), fontSize = 14.sp, color = Color.White)
                Slider(
                    at.coerceAtMost(film.length), { playing = false; at = it }, Modifier.weight(1f).semantics { contentDescription = "Moment" },
                    enabled = idle, valueRange = 0f..film.length,
                )
                Text(clock(film.length), Modifier.padding(start = 10.dp), fontSize = 14.sp, color = Muted)
            }
        }
        Column(Modifier.width(360.dp).fillMaxHeight().background(PanelRaised.copy(alpha = 0.35f)).verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(12.dp)) {
            PanelTitle("Replay", onClose)
            Choice("Shape", FilmShape.entries.map { it.title to it }, shape, idle) { shape = it }
            val natural = Film.LEAD + replay.length + film.hold
            Choice("Length", listOf("15 s" to 15, "30 s" to 30, "60 s" to 60) + if (natural < LONGEST) listOf("Actual" to null) else emptyList(), seconds, idle) { seconds = it }
            val (w, h) = remember(film) { app.qalam.art.VideoWriter.size(film) }
            Text(
                "$w × $h pixels, ${clock(film.length)} long. " + if (natural < LONGEST) "Written in ${clock(replay.length)}, without the longer pauses." else "Written in ${clock(replay.length)}, too long to show at true speed.",
                fontSize = 13.sp, lineHeight = 18.sp, color = Muted,
            )
            if (shape != FilmShape.Page) Text("Framed around your ink. The paper goes on to fill the shape.", fontSize = 13.sp, lineHeight = 18.sp, color = Muted)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("End with “Made with Midad”", Modifier.weight(1f), fontSize = 14.sp, color = Color.White)
                Switch(credit, onCredit, Modifier.semantics { contentDescription = "Credit at the end" }, enabled = idle)
            }
            if (idle) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button({ run { file -> onHint(keep(file, "video/mp4")?.let { "Saved in $it" } ?: "Could not save the video") } }) { Text("Save video") }
                    OutlinedButton({ run { file -> onShare(file, "video/mp4") } }) { Text("Share") }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LinearProgressIndicator({ done }, Modifier.weight(1f).semantics { contentDescription = "Making the video" })
                    Text("${(done * 100).roundToInt()}%", fontSize = 13.sp, color = Color.White)
                    TextButton({ work?.cancel() }) { Text("Stop") }
                }
            }
        }
    }
}
