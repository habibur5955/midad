package app.qalam.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import androidx.core.content.FileProvider
import androidx.compose.ui.platform.LocalDensity
import android.net.Uri
import android.util.Log
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.qalam.art.ArtStore
import app.qalam.art.Export
import app.qalam.art.Piece
import app.qalam.art.Take
import app.qalam.art.VideoWriter
import app.qalam.ink.*
import app.qalam.pens.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class Side { None, Pens, Feel, Inks, Layers, Page, Export, Test, Fit }

private enum class Hand { Write, Erase, Pick }

/** Which artwork is open, and keeping it safe on disk. */
private class Session(context: Context, private val scope: CoroutineScope) {
    val store = ArtStore(context)
    private val window = context.getSystemService(WindowManager::class.java)
    private val resolver = context.contentResolver

    /** The screen, always landscape, like the app, even if asked while the screen is still turning. */
    val screen: IntSize
        get() = window.maximumWindowMetrics.bounds.let { IntSize(maxOf(it.width(), it.height()), minOf(it.width(), it.height())) }

    /** Null while the gallery is showing. */
    var piece by mutableStateOf<Piece?>(null)
        private set
    var pieces by mutableStateOf<List<Piece>?>(null)
        private set
    var art by mutableStateOf(Art(1, 1))
    var busy by mutableStateOf(true)
        private set
    var hint by mutableStateOf<String?>(null)
    lateinit var view: InkView
    private var saved: Art? = null
    private var onDisk = false

    /** A long piece takes a while to write, so it is written less often. */
    private var nextSave = 0L

    fun autosave() { if (SystemClock.elapsedRealtime() >= nextSave) save(leaving = false) }

    /** Where a finished picture waits to be saved or shared. */
    private val outbox = File(context.cacheDir, "export")

    /** Writes the picture; null if it failed or was stopped. */
    suspend fun export(take: Take, progress: (Float) -> Unit): File? {
        val a = view.art
        return make(take.extension) { file, going -> file.outputStream().buffered(1 shl 16).use { Export.write(a, take, it) { p -> progress(p); going() } } }
    }

    suspend fun film(film: Film, progress: (Float) -> Unit): File? =
        make("mp4") { file, going -> VideoWriter.write(film, file) { p -> progress(p); going() } }

    private suspend fun make(extension: String, write: (File, going: () -> Boolean) -> Unit): File? {
        val name = (piece?.name ?: "Midad").replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), " ").trim().ifEmpty { "Midad" }
        return withContext(Dispatchers.Default) {
            val job = currentCoroutineContext().job
            // Kept for a while, as another app may still be reading the last one.
            outbox.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 3_600_000 }?.forEach { it.deleteRecursively() }
            val file = File(File(outbox, ArtStore.newId()).apply { mkdirs() }, "$name.$extension")
            runCatching {
                write(file) { job.isActive }
                file
            }.onFailure {
                file.parentFile?.deleteRecursively()
                if (it !is CancellationException) Log.w("Qalam", "Could not export", it)
            }.getOrNull()
        }
    }

    /** Puts a finished file where other apps find it, and says where that is. */
    suspend fun keep(file: File, mime: String): String? = withContext(Dispatchers.IO) {
        val (home, shelf) = when (mime) {
            "video/mp4" -> Environment.DIRECTORY_MOVIES to MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            "image/png" -> Environment.DIRECTORY_PICTURES to MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            else -> Environment.DIRECTORY_DOWNLOADS to MediaStore.Downloads.EXTERNAL_CONTENT_URI
        }
        val folder = "$home/Midad"
        var uri: Uri? = null
        runCatching {
            uri = resolver.insert(shelf, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                // Hidden from other apps until it is whole.
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            })!!
            resolver.openOutputStream(uri!!)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri!!, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            folder
        }.onFailure {
            Log.w("Qalam", "Could not save the file", it)
            runCatching { uri?.let { u -> resolver.delete(u, null, null) } }
        }.getOrNull()
    }

    suspend fun start() {
        val id = store.openId
        val last = withContext(Dispatchers.IO) { store.list() }
        val open = last.firstOrNull { it.id == id }
        when {
            open != null -> open(open)
            last.isEmpty() -> new()
            else -> gallery()
        }
    }

    /** The paper for new pages. */
    var paper = Paper()

    fun new() {
        val page = Art(screen.width, screen.height, paper = paper)
        show(Piece(ArtStore.newId(), "Untitled", System.currentTimeMillis()), page, PageTiles(), false)
    }

    fun open(p: Piece) {
        busy = true
        scope.launch {
            val ready = withContext(Dispatchers.IO) { store.load(p.id).map { it.photo?.photo?.average; it to PageTiles().apply { sync(it) } } }
            ready.onSuccess { (a, tiles) -> show(p, a, tiles, true) }.onFailure {
                hint = "Could not open “${p.name}”. Its file is kept as it is."
                gallery()
            }
        }
    }

    private fun show(p: Piece, a: Art, tiles: PageTiles, exists: Boolean) {
        saved = a
        onDisk = exists
        view.open(a, tiles)
        art = a
        piece = p
        pieces = null
        busy = false
        store.openId = p.id
    }

    /** Writes the artwork if it changed. The gallery picture is slower, so only when [leaving]. */
    fun save(leaving: Boolean) {
        val p = piece ?: return
        val a = view.art
        if (a === saved && !(leaving && onDisk && store.isPictureOld(p))) return
        // A page nobody wrote on is not worth keeping.
        if (!onDisk && a.isEmpty && a.photo == null) return
        val stamped = if (a === saved) p else p.copy(modified = System.currentTimeMillis())
        piece = stamped
        saved = a
        onDisk = true
        val began = SystemClock.elapsedRealtime()
        store.save(stamped, a, leaving) { ok ->
            val now = SystemClock.elapsedRealtime()
            nextSave = now + (15 * (now - began)).coerceAtMost(30_000)
            if (!ok) scope.launch { hint = "Could not save. Is the tablet out of space?"; saved = null }
        }
    }

    /** Copies a picture into the artwork, filling the page. The original is not touched or needed again. */
    fun bring(uri: Uri) {
        scope.launch {
            val photo = withContext(Dispatchers.IO) {
                runCatching {
                    val b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { d, info, _ ->
                        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val shrink = maxOf(info.size.width, info.size.height) / 3400f
                        if (shrink > 1) d.setTargetSize((info.size.width / shrink).toInt().coerceAtLeast(1), (info.size.height / shrink).toInt().coerceAtLeast(1))
                    }
                    val bytes = ByteArrayOutputStream().also {
                        if (b.hasAlpha()) b.compress(Bitmap.CompressFormat.WEBP_LOSSY, 92, it) else b.compress(Bitmap.CompressFormat.JPEG, 92, it)
                    }.toByteArray()
                    Photo.of(ArtStore.newId(), bytes).also { it.average }
                }.onFailure { Log.w("Qalam", "Could not use the photo", it) }.getOrNull()
            }
            val a = view.art
            when {
                piece == null -> Unit
                photo == null -> hint = "Could not open that picture"
                else -> view.edit(a.copy(photo = (a.photo?.copy(photo = photo) ?: PhotoLook(photo, 0f, 0f, 1f)).filling(a.width, a.height)))
            }
        }
    }

    fun gallery() {
        save(leaving = true)
        piece = null
        busy = false
        store.openId = null
        refresh()
    }

    fun refresh() = store.afterSaves {
        val all = store.list()
        scope.launch { pieces = all }
    }
}

@Composable
fun Studio() {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Lavender, onPrimary = Panel, surface = Panel, onSurface = Color.White,
            surfaceContainer = PanelRaised, surfaceContainerHigh = Panel, surfaceContainerHighest = PanelRaised,
            secondaryContainer = PanelRaised, onSecondaryContainer = Color.White,
            surfaceVariant = PanelRaised, onSurfaceVariant = Muted,
        ),
    ) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val pxPerMm = remember { context.resources.displayMetrics.xdpi / 25.4f }
        val deskStore = remember { DeskStore(context.applicationContext) }
        var desk by remember { mutableStateOf(deskStore.load()) }
        LaunchedEffect(desk) {
            delay(250) // a slider drag changes this many times a second
            deskStore.save(desk)
        }

        var side by remember { mutableStateOf(Side.None) }
        var hand by remember { mutableStateOf(Hand.Write) }
        var tab by remember { mutableStateOf(PageTab.Paper) }
        var picked by remember { mutableIntStateOf(0) }
        var pickedInk by remember { mutableStateOf<Int?>(null) }
        var adds by remember { mutableStateOf(false) }
        var homeAt by remember { mutableFloatStateOf(1f) }
        var replaying by remember { mutableStateOf(false) }
        var about by remember { mutableStateOf(false) }
        var turning by remember { mutableStateOf(false) }
        var undoable by remember { mutableStateOf(false) }
        var redoable by remember { mutableStateOf(false) }
        var zoom by remember { mutableFloatStateOf(1f) }
        var home by remember { mutableStateOf(true) }
        var latest by remember { mutableStateOf(PenProbe.Report()) }
        val pen = desk.pen

        val session = remember { Session(context.applicationContext, scope) }
        val view = remember {
            InkView(context, object : InkView.Listener {
                override fun onArtChanged(art: Art, canUndo: Boolean, canRedo: Boolean) {
                    session.art = art
                    undoable = canUndo
                    redoable = canRedo
                }
                override fun onViewChanged(scale: Float, isHome: Boolean, homeScale: Float) {
                    zoom = scale
                    home = isHome
                    homeAt = homeScale
                }
                override fun onPicked(count: Int, color: Int?) { picked = count; pickedInk = color }
                override fun onPenFound() { if (!desk.penKnown) desk = desk.copy(penKnown = true, fingerDraws = false) }
                override fun onPenReport(report: PenProbe.Report) { latest = report }
                override fun onRefused(layer: Layer) {
                    session.hint = "${layer.name} is ${if (layer.locked) "locked" else "hidden"}"
                }
            }).also { session.view = it }
        }
        val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(session::bring) }
        session.paper = desk.paper
        LaunchedEffect(Unit) { session.start() }
        val guides = session.art.guides
        LaunchedEffect(session.piece?.id, guides.on, guides.followsNib, pen.widthMm, pen.angle) {
            if (session.piece != null && guides.on && guides.followsNib) view.guide(view.art.guides.copy(nibPx = pen.widthMm * pxPerMm, angle = pen.angle))
        }
        LaunchedEffect(Unit) { while (true) { delay(3000); session.autosave() } }
        LifecycleStopEffect { deskStore.save(desk); session.save(leaving = true) }
        LaunchedEffect(session.hint) { if (session.hint != null) { delay(3500); session.hint = null } }

        // The pen and ink before these, for switching back and forth. Colours passed over while mixing do not count.
        val pens = remember { arrayOf(desk.currentId, desk.currentId) }
        val inks = remember { intArrayOf(desk.ink, desk.ink) }
        LaunchedEffect(desk.currentId) { if (pens[0] != desk.currentId) { pens[1] = pens[0]; pens[0] = desk.currentId } }
        LaunchedEffect(desk.ink) { delay(600); if (inks[0] != desk.ink) { inks[1] = inks[0]; inks[0] = desk.ink } }

        val button = remember { PenButton(context.applicationContext) }
        DisposableEffect(Unit) {
            button.start()
            PenButton.current = button
            onDispose { PenButton.current = null; button.stop() }
        }
        var beforeHold by remember { mutableStateOf<Hand?>(null) }
        SideEffect {
            button.ownKey = desk.buttonKey
            button.holds = desk.holdErases
            val writing = session.piece != null && !replaying
            fun act(a: PenAction) {
                if (writing) when (a) {
                    PenAction.Eraser -> hand = if (hand == Hand.Erase) Hand.Write else Hand.Erase
                    PenAction.Undo -> view.undo()
                    PenAction.LastPen -> { hand = Hand.Write; desk = desk.copy(currentId = pens[1]) }
                    PenAction.LastInk -> { hand = Hand.Write; desk = desk.copy(ink = inks[1]) }
                    PenAction.Pens -> side = if (side == Side.Pens) Side.None else Side.Pens
                    PenAction.Toolbar -> desk = desk.copy(barFolded = !desk.barFolded)
                    PenAction.Nothing -> Unit
                }
            }
            button.onPress = { act(desk.button) }
            button.onDoubleTap = { act(desk.doubleTap) }
            button.onHold = { down ->
                if (!down) { beforeHold?.let { hand = it }; beforeHold = null }
                else if (writing) { beforeHold = hand; hand = Hand.Erase }
            }
        }

        fun share(file: File, mime: String) {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(file.name, uri)
            context.startActivity(Intent.createChooser(send, null))
        }

        BackHandler(about && session.piece == null) { about = false }
        BackHandler(session.piece != null) {
            if (replaying) replaying = false else if (side != Side.None) side = Side.None else if (hand == Hand.Pick) hand = Hand.Write else session.gallery()
        }

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val compact = maxWidth < 1320.dp
            // On a phone the bar cannot hold everything at once, so it slides.
            val narrow = maxWidth < 1180.dp
            val low = maxHeight < 560.dp
            AndroidView(
                factory = { view },
                modifier = Modifier.fillMaxSize(),
                update = {
                    it.tool = when {
                        side == Side.Page && tab == PageTab.Photo && session.art.photo != null -> Tool.Place
                        hand == Hand.Erase -> Tool.Erase(desk.eraserMm * pxPerMm, desk.eraseWhole)
                        hand == Hand.Pick -> Tool.Select(adds)
                        else -> Tool.Write(pen.nib(pxPerMm), desk.ink)
                    }
                    it.fingerDraws = desk.fingerDraws
                    it.predicts = desk.predicts
                },
            )

            if (session.piece == null) {
                if (session.busy) Box(Modifier.fillMaxSize().background(Panel), Alignment.Center) { CircularProgressIndicator() }
                else if (about) AboutScreen(session.store, deskStore, onDesk = { desk = it }, onHint = { session.hint = it }, onRestored = session::refresh) { about = false }
                else Gallery(session.store, session.pieces, session::new, session::open, { side = Side.Export; session.open(it) }, { replaying = true; session.open(it) }, { about = true }, session::refresh)
            } else {
                if (session.art.isEmpty && side == Side.None && home) {
                    Text(
                        "Write with your pen${if (desk.fingerDraws) " or finger" else ""}\nTwo fingers move, zoom and turn the paper. Tap with two to undo, three to redo.",
                        color = (if (session.art.tone < 0.35f) Color.White else Panel).copy(alpha = 0.6f), fontSize = 17.sp, lineHeight = 26.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 40.dp),
                    )
                }

                // Panels stop above the toolbar and scroll inside, rather than sliding under it.
                val left = Modifier.align(Alignment.TopStart).heightIn(max = maxHeight - if (low) 0.dp else 100.dp)
                val right = Modifier.align(Alignment.TopEnd).heightIn(max = maxHeight - if (low) 0.dp else 100.dp)
                val close = { side = Side.None }
                AnimatedVisibility(side == Side.Test, right) {
                    PenTest(
                        latest, desk.predicts, { desk = desk.copy(predicts = it) },
                        desk.fingerDraws, { desk = desk.copy(fingerDraws = it, penKnown = true) },
                        button, desk, { desk = it },
                        canSave = !session.art.isEmpty, onSave = { saveStrokes(context, view.strokeData()) },
                        onReset = view::resetProbe, onClose = close,
                    )
                }
                AnimatedVisibility(side == Side.Layers, right) { LayerSheet(session.art, view::edit, view::activate, close) }
                AnimatedVisibility(side == Side.Fit, right) { FitSheet(session.art, close) }
                AnimatedVisibility(side == Side.Inks, right) { InkSheet(pickedInk ?: desk.ink, { if (!view.recolour(it, "ink")) desk = desk.copy(ink = it) }, close) }
                AnimatedVisibility(side == Side.Export, right) {
                    ExportSheet(
                        session.art, session::export, session::keep,
                        onShare = ::share, onReplay = { side = Side.None; replaying = true },
                        onHint = { session.hint = it }, onClose = close,
                    )
                }
                AnimatedVisibility(side == Side.Page, right) {
                    PageSheet(
                        session.art, tab, { tab = it }, session.screen, desk.papers, pen,
                        onEdit = view::edit,
                        onPaper = { p, key -> view.edit(view.art.copy(paper = p), key); desk = desk.copy(paper = p) },
                        onPapers = { desk = desk.copy(papers = it) },
                        onGuides = view::guide,
                        onPhoto = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        onClose = close,
                    )
                }
                AnimatedVisibility(side == Side.Pens, left) {
                    PenCase(desk, { desk = desk.copy(currentId = it.id); side = Side.None }, { desk = desk.without(it) }, { desk = desk.copy(fingerDraws = it, penKnown = true) }, close)
                }
                AnimatedVisibility(side == Side.Feel, left) {
                    Feel(
                        pen, { desk = desk.with(it) }, onReset = { desk = desk.resettingPen() },
                        onSaveAs = { desk = desk.savingPenAs(it) }, onTest = { side = Side.Test }, onClose = close,
                    )
                }

                AnimatedVisibility(turning, Modifier.align(Alignment.Center), enter = fadeIn(), exit = fadeOut()) {
                    Column(Modifier.panel(28).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        NibPreview(pen, Modifier.size(120.dp))
                        Text(pen.angleLabel, fontSize = 22.sp, color = Color.White)
                    }
                }

                fun toggle(s: Side) { side = if (side == s) Side.None else s }
                fun ink(c: Int) { if (!view.recolour(c)) desk = desk.copy(ink = c) }
                // On a short screen an open panel needs the whole height.
                if (!low || side == Side.None) Toolbar(
                    Modifier.align(Alignment.BottomCenter).widthIn(max = maxWidth - 16.dp), compact, narrow, if (low) 8.dp else 24.dp, Offset(desk.barX, desk.barY), { desk = desk.copy(barX = it.x, barY = it.y) },
                    desk.barFolded, { desk = desk.copy(barFolded = it); side = Side.None },
                    few = {
                        PenButton(pen, hand == Hand.Write, false) { hand = Hand.Write }
                        IconAction("Eraser", on = hand == Hand.Erase, onClick = { hand = if (hand == Hand.Erase) Hand.Write else Hand.Erase }) { eraserIcon(it) }
                        IconAction("Undo", undoable, onClick = view::undo) { undoIcon(it) }
                        IconAction("Redo", redoable, onClick = view::redo) { redoIcon(it) }
                    },
                ) {
                    IconAction("Gallery", onClick = { side = Side.None; session.gallery() }) { galleryIcon(it) }
                    PenButton(pen, hand == Hand.Write, side == Side.Pens) { if (hand != Hand.Write) hand = Hand.Write else toggle(Side.Pens) }
                    fun take(h: Hand) { hand = if (hand == h) Hand.Write else h; side = Side.None }
                    IconAction("Eraser", on = hand == Hand.Erase, onClick = { take(Hand.Erase) }) { eraserIcon(it) }
                    IconAction("Select", on = hand == Hand.Pick, onClick = { take(Hand.Pick) }) { pickIcon(it) }
                    if (hand == Hand.Pick) {
                        Text(
                            if (picked == 0) "Circle or tap ink" else "$picked selected", Modifier.width(if (compact) 104.dp else 118.dp).padding(start = 6.dp),
                            fontSize = 13.sp, color = if (picked == 0) Muted else Color.White, maxLines = 1,
                        )
                        TextButton(view::pickAll) { Text("All", maxLines = 1) }
                        FilterChip(adds, { adds = !adds }, { Text("Add", maxLines = 1) })
                        IconAction("Copy selected", picked > 0, onClick = view::copyPicked) { copyIcon(it) }
                        IconAction("Mirror selected", picked > 0, onClick = view::mirrorPicked) { mirrorIcon(it) }
                        IconAction("Delete selected", picked > 0, onClick = view::deletePicked) { binIcon(it) }
                    } else if (hand == Hand.Erase) {
                        Setting("Eraser", "%.0f mm".format(desk.eraserMm), desk.eraserMm, 1f..30f, compact) { desk = desk.copy(eraserMm = it) }
                        FilterChip(desk.eraseWhole, { desk = desk.copy(eraseWhole = !desk.eraseWhole) }, { Text("Whole strokes", maxLines = 1) })
                    } else {
                        // Squared, so small nibs get as much of the slider as large ones.
                        Setting("Nib", "%.1f mm".format(pen.widthMm), kotlin.math.sqrt(pen.widthMm), kotlin.math.sqrt(Pen.WIDTH.start)..kotlin.math.sqrt(Pen.WIDTH.endInclusive), compact) {
                            desk = desk.with(pen.copy(widthMm = it * it))
                        }
                        NibDial(pen, { desk = desk.with(desk.pen.turned(it)) }, { turning = it })
                        TextButton({ toggle(Side.Feel) }) { Text("Feel", maxLines = 1) }
                    }
                    for ((name, c) in Inks.take(4)) Swatch("$name ink", c, (pickedInk ?: desk.ink) == c.toArgb(), 36) { ink(c.toArgb()) }
                    InkButton(pickedInk ?: desk.ink, side == Side.Inks) { toggle(Side.Inks) }
                    IconAction("Undo", undoable, onClick = view::undo) { undoIcon(it) }
                    IconAction("Redo", redoable, onClick = view::redo) { redoIcon(it) }
                    IconAction("Layers", on = side == Side.Layers, onClick = { toggle(Side.Layers) }) { layersIcon(it) }
                    IconAction("Page", on = side == Side.Page, onClick = { toggle(Side.Page) }) { pageIcon(it) }
                    IconAction("Export", on = side == Side.Export, onClick = { toggle(Side.Export) }) { exportIcon(it) }
                }
                Column(Modifier.align(Alignment.TopCenter).padding(top = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                    AnimatedVisibility(!home, enter = fadeIn(), exit = fadeOut()) {
                        ViewBar(zoom, abs(homeAt - 1) > 0.01f, view::zoom, view::goFull, view::goHome)
                    }
                    if (session.art.practice != null) PracticeBar(session.art, side == Side.Fit, { toggle(Side.Fit) }) { a, key -> if (side == Side.Fit) side = Side.None; view.edit(a, key) }
                }
                if (replaying) ReplayScreen(session.art, desk.credit, { desk = desk.copy(credit = it) }, session::film, session::keep, ::share, { session.hint = it }) { replaying = false }
            }

            AnimatedVisibility(session.hint != null, Modifier.align(Alignment.TopCenter).padding(top = 84.dp), enter = fadeIn(), exit = fadeOut()) {
                var words by remember { mutableStateOf("") }
                session.hint?.let { words = it }
                Text(words, Modifier.panel(16).padding(horizontal = 20.dp, vertical = 12.dp), fontSize = 15.sp, color = Color.White)
            }
        }
    }
}

/** Shown whenever the page is not sitting as it should: how far in, and one touch back. */
@Composable
private fun ViewBar(zoom: Float, hasFull: Boolean, onZoom: (Float) -> Unit, onFull: () -> Unit, onFit: () -> Unit) {
    Row(Modifier.panel(26).height(52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction("Zoom out", onClick = { onZoom(0.8f) }) { c -> lines(c) { s -> polyline(s, .2f, .5f, .8f, .5f) } }
        Text("${(zoom * 100).roundToInt()}%", Modifier.width(56.dp), fontSize = 15.sp, color = Color.White, textAlign = TextAlign.Center, maxLines = 1)
        IconAction("Zoom in", onClick = { onZoom(1.25f) }) { c -> lines(c) { s -> polyline(s, .2f, .5f, .8f, .5f); polyline(s, .5f, .2f, .5f, .8f) } }
        if (hasFull) TextButton(onFull) { Text("100%", maxLines = 1) }
        Button(onFit, Modifier.padding(start = 6.dp).height(40.dp)) { Text("Fit page", maxLines = 1) }
    }
}

/** Runs [onStop] when the app leaves the screen, the last safe moment to write settings. */
@Composable
private fun LifecycleStopEffect(onStop: () -> Unit) {
    val current by rememberUpdatedState(onStop)
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val watcher = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) current() }
        owner.lifecycle.addObserver(watcher)
        onDispose { owner.lifecycle.removeObserver(watcher) }
    }
}

/**
 * A floating bar that can be dragged out of the way by its grip, or folded down to a [few] things.
 * [at] is how far it stands from its own place, in dp.
 */
@Composable
private fun Toolbar(
    modifier: Modifier, compact: Boolean, slides: Boolean, margin: Dp, at: Offset, onMove: (Offset) -> Unit, folded: Boolean, onFold: (Boolean) -> Unit,
    few: @Composable RowScope.() -> Unit, content: @Composable RowScope.() -> Unit,
) {
    val density = LocalDensity.current.density
    val moved by rememberUpdatedState(onMove)
    var offset by remember { mutableStateOf(at * density) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val root = LocalView.current
    Row(
        modifier
            .padding(bottom = margin)
            .offset {
                // A bar that just unfolded is wider, and must still be all on screen.
                val side = ((root.width - size.width) / 2f).coerceAtLeast(0f)
                val up = (root.height - size.height - 2 * margin.toPx()).coerceAtLeast(0f)
                IntOffset(offset.x.coerceIn(-side, side).roundToInt(), offset.y.coerceIn(-up, 0f).roundToInt())
            }
            .onSizeChanged { size = it }
            .panel()
            .height(76.dp)
            .padding(horizontal = if (slides) 6.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 8.dp),
    ) {
        Canvas(
            Modifier.size(28.dp, 48.dp)
                .semantics { contentDescription = "Move toolbar" }
                .pointerInput(Unit) {
                    detectDragGestures(onDragEnd = { moved(offset / density) }) { change, d ->
                        change.consume()
                        val side = ((root.width - size.width) / 2f).coerceAtLeast(0f)
                        val up = (root.height - size.height - 2 * margin.toPx()).coerceAtLeast(0f)
                        offset = Offset((offset.x + d.x).coerceIn(-side, side), (offset.y + d.y).coerceIn(-up, 0f))
                    }
                },
        ) {
            for (r in -1..1) for (c in 0..1) {
                drawCircle(Muted, 2.dp.toPx(), center + Offset((c * 8 - 4).dp.toPx(), (r * 8).dp.toPx()))
            }
        }
        if (folded) few()
        else if (slides) Row(Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(2.dp), Alignment.CenterVertically, content)
        else content()
        IconAction(if (folded) "Show all tools" else "Fold toolbar", onClick = { onFold(!folded) }) { foldIcon(it, folded) }
    }
}

@Composable
private fun PenButton(pen: Pen, inHand: Boolean, choosing: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.width(146.dp).fillMaxHeight().padding(vertical = 6.dp).clip(RoundedCornerShape(12.dp))
            .background(if (inHand) PanelRaised else Color.Transparent)
            .border(1.dp, if (choosing) Lavender else Color.Transparent, RoundedCornerShape(12.dp))
            .clickable(onClickLabel = "Choose a pen", onClick = onClick).semantics { contentDescription = "Pen"; selected = inHand },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        PenPreview(pen, if (inHand) Lavender else Muted, Modifier.size(124.dp, 42.dp))
        Text(pen.title, Modifier.padding(horizontal = 6.dp), fontSize = 12.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The ink in use, whatever it is; opens the full palette. */
@Composable
private fun InkButton(ink: Int, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
            .border(1.dp, if (on) Lavender else Muted, RoundedCornerShape(12.dp))
            .semantics { contentDescription = "More inks" }.padding(6.dp).background(Color(ink), RoundedCornerShape(7.dp)),
    )
}
