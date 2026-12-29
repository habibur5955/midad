package app.qalam.ink

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.WorkerThread
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer
import androidx.graphics.surface.SurfaceControlCompat
import androidx.input.motionprediction.MotionEventPredictor
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.round

/** What the pen does when it touches the paper. */
sealed interface Tool {
    data class Write(val nib: Nib, val color: Int) : Tool

    /** Rubs out ink where it passes, or with [whole], every stroke it touches. */
    data class Erase(val widthPx: Float, val whole: Boolean) : Tool

    /** Picks strokes by circling or tapping them, and moves what is picked. With [adds], keeps what was picked before. */
    data class Select(val adds: Boolean) : Tool

    /** Moves the photo. */
    data object Place : Tool
}

/**
 * The writing surface. The stroke in progress goes straight to the front buffer for the lowest
 * delay; finished work is drawn from [PageTiles], or from [SharpTiles] when zoomed or turned.
 */
@SuppressLint("ViewConstructor")
class InkView(context: Context, private val listener: Listener) : SurfaceView(context), PaperGesture.Listener {

    interface Listener {
        fun onArtChanged(art: Art, canUndo: Boolean, canRedo: Boolean)
        fun onViewChanged(scale: Float, isHome: Boolean, homeScale: Float)

        /** How many strokes are picked, and the ink of the first. */
        fun onPicked(count: Int, color: Int?)
        /** A real pen touched the screen for the first time since the page was made. */
        fun onPenFound()
        fun onPenReport(report: PenProbe.Report)

        /** The pen touched down on a layer that cannot take ink. */
        fun onRefused(layer: Layer)
    }

    var tool: Tool = Tool.Write(Nib(NibMode.Classic, 60f, 55f), 0xFF16121C.toInt())
        set(v) {
            val old = field
            field = v
            if (old is Tool.Select && v !is Tool.Select) deselect()
            if ((old == Tool.Place) != (v == Tool.Place)) redraw()
        }
    var fingerDraws = false
    var predicts = true

    private class Scene(val art: Art, val view: Viewport, val pages: PageTiles, val over: Over? = null)
    private class Live(val nib: Nib, val color: Int, val erases: Boolean, val hulls: HullList.View)
    private class Patch(val area: Box, val path: Path, val live: Live, val scene: Scene)

    /** What the hand is holding, drawn over the page. [lift] is on its way to where [by] puts it. */
    private class Over(val frame: Frame?, val loop: FloatArray?, val lift: Lift?, val by: Viewport, val midX: Boolean, val midY: Boolean)

    private class Picked(val strokes: List<Stroke>, val frame: Frame, val lift: Future<Lift>)

    private var history = History(Art(1, 1))
    val art get() = history.art

    /** All of these are read by the render thread. */
    @Volatile private var scene = Scene(history.art, Viewport(), PageTiles())
    @Volatile private var sharp: SharpTiles? = null
    @Volatile private var live: Live? = null
    @Volatile private var wanted = 0

    private var placed = false
    private var probe = PenProbe()
    private var lastReport = 0L
    private val predictor = MotionEventPredictor.newInstance(this)
    private var renderer: CanvasFrontBufferedRenderer<Patch>? = null
    private val sharpener = Executors.newSingleThreadExecutor()
    private val lifter = Executors.newSingleThreadExecutor()

    private var builder: StrokeBuilder? = null
    private var pointerId = -1
    private var writesWithFinger = false
    private var strokeStart = 0L

    /** The tool this stroke began with. The pencil's button can change [tool] halfway; that counts from the next stroke. */
    private var inHand: Tool = tool
    private var settled = 0
    private var tailArea: Box? = null

    /** The whole-stroke eraser's last position on the page, while it is down. */
    private var rubbing: PenSample? = null

    private var picked: Picked? = null
    private var pull: Pull? = null
    private var loop: ArrayList<Float>? = null

    private var penSeen = 0L
    private val gesture = PaperGesture(resources.displayMetrics.density, this)
    private val drawing = AtomicInteger()
    private var lastCommit = 0L
    private var moveQueued = false

    private val pxPerDp = resources.displayMetrics.density

    private val Art.page get() = Box(0f, 0f, width.toFloat(), height.toFloat())

    private val callback = object : CanvasFrontBufferedRenderer.Callback<Patch> {
        override fun onDrawFrontBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, param: Patch) {
            val l = param.live
            canvas.drawLive(param.path, l.nib, l.color, l.erases, param.scene.art, param.scene.pages, param.scene.view, param.area, pxPerDp, width, height, replace = true)
        }

        override fun onDrawMultiBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, params: Collection<Patch>) {
            // A new stroke can begin before the last one is committed. Committing wipes the front
            // buffer, so the new stroke is drawn here too or its first part would disappear. It is
            // read before the scene, so a stroke finishing right now lands in at least one of them.
            val current = live
            val s = scene
            val page = s.art.page
            canvas.drawColor(DESK)
            canvas.save()
            canvas.concat(s.view.matrix())
            canvas.clipRect(page.l, page.t, page.r, page.b)
            canvas.drawGround(s.art)
            canvas.drawGuides(s.art, s.view.scale, pxPerDp)
            val crisp = sharp?.takeIf { !s.view.isPlain && it.view == s.view }
            if (crisp == null) {
                s.pages.sync(s.art)
                s.pages.draw(canvas, s.art, smooth = !s.view.isPlain)
            }
            canvas.restore()
            crisp?.let {
                it.sync(s.art)
                it.draw(canvas)
            }
            current?.let { l ->
                val path = Path().apply { addHulls(l.hulls, page) }
                canvas.drawLive(path, l.nib, l.color, l.erases, s.art, s.pages, s.view, s.view.toScreen(page), pxPerDp, width, height, replace = false, quick = true)
            }
            s.over?.let { canvas.drawOver(it, s) }
        }

        @WorkerThread
        override fun onMultiBufferedLayerRenderComplete(
            frontBufferedLayerSurfaceControl: SurfaceControlCompat, multiBufferedLayerSurfaceControl: SurfaceControlCompat,
            transaction: SurfaceControlCompat.Transaction,
        ) { drawing.set(0) }
    }

    init {
        holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = Unit

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (renderer == null) renderer = CanvasFrontBufferedRenderer(this@InkView, callback)
                if (!placed) goHome() else { sharpen(); commit() }
            }

            // Rebuilt from scratch each time: a commit cut short by the surface going away would
            // otherwise leave the renderer waiting for it forever.
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                abandonStroke()
                renderer?.release(true)
                renderer = null
            }
        })
    }

    // The artwork

    /** Shows another artwork. [pages] can be prepared off the main thread, so nothing stalls here. */
    fun open(art: Art, pages: PageTiles) {
        cancelStroke()
        picked = null
        history = History(art)
        sharp = null
        scene = Scene(art, Viewport(), pages)
        placed = false
        if (width > 0) goHome()
        tell()
    }

    /** Records and shows an edit. Consecutive edits with the same [key] undo as one. */
    fun edit(next: Art, key: Any? = null) {
        history.edit(next, key)
        refresh()
    }

    fun activate(layer: Layer) { history.activate(layer.id); refresh() }

    /** Changing the guides is not an edit to undo. */
    fun guide(g: Guides) { if (g != art.guides) { history.guide(g); refresh() } }

    fun undo() { if (pointerId == -1) { history.undo(); refresh() } }

    fun redo() { if (pointerId == -1) { history.redo(); refresh() } }

    private fun refresh() {
        // Whatever is picked must still be there to be moved.
        picked?.let { p ->
            val l = art.active
            val here = Collections.newSetFromMap(IdentityHashMap<Stroke, Boolean>()).apply { addAll(l.strokes) }
            if (l.locked || !l.visible || !here.containsAll(p.strokes)) picked = null
        }
        val old = scene.art
        scene = Scene(history.art, scene.view, scene.pages, over())
        if ((old.width != art.width || old.height != art.height) && placed) {
            sharp = null
            goHome()
        } else if (builder == null) {
            commit()
        }
        tell()
    }

    private fun tell() {
        listener.onArtChanged(history.art, history.canUndo, history.canRedo)
        listener.onPicked(picked?.strokes?.size ?: 0, picked?.strokes?.first()?.color)
    }

    private fun redraw() {
        scene = Scene(scene.art, scene.view, scene.pages, over())
        commit()
    }

    /** Everything the pen reported for each stroke, for tuning the feel against a real hand. */
    fun strokeData(): String = buildString {
        appendLine("stroke,mode,width_px,angle,steadiness,firmness,angle_mode,follow,trim,unit,t_ms,x,y,pressure,tilt,orientation")
        art.layers.flatMap { it.strokes }.forEachIndexed { n, s ->
            val nib = s.nib
            val t0 = s.raw.firstOrNull()?.timeNanos ?: 0L
            for (p in s.raw) {
                appendLine(
                    "$n,${nib.mode},${nib.widthPx},${nib.angleDeg},${nib.steadiness},${nib.firmness},${nib.angleMode},${nib.follow},${nib.trimDeg},${nib.unit}," +
                        "${(p.timeNanos - t0) / 1e6},${p.x},${p.y},${p.pressure},${p.tilt},${p.orientation}",
                )
            }
        }
    }

    fun resetProbe() {
        probe = PenProbe()
        listener.onPenReport(probe.report)
    }

    // The view of the paper

    private fun home() = Viewport.fit(art.width, art.height, width, height, (100 * pxPerDp).toInt())

    fun goHome() {
        if (width == 0) return
        placed = true
        show(home())
        sharpen()
    }

    /** Zooms by [factor] about the middle of the screen. */
    fun zoom(factor: Float) {
        if (pointerId != -1) return
        show(scene.view.moved(width / 2f, height / 2f, factor, 0f, 0f, 0f).kept())
        sharpen()
    }

    /** One page pixel to one screen pixel, upright, keeping what is in the middle in the middle. */
    fun goFull() {
        if (pointerId != -1) return
        val v = scene.view
        val x = v.toPageX(width / 2f, height / 2f); val y = v.toPageY(width / 2f, height / 2f)
        show(Viewport(1f, 0f, round(width / 2f - x), round(height / 2f - y)).kept())
        sharpen()
    }

    private fun show(v: Viewport) {
        scene = Scene(scene.art, v, scene.pages, over(v))
        home().let { listener.onViewChanged(v.scale, v == it, it.scale) }
        commit()
    }

    override fun onPaperMoved(view: Viewport) {
        if (builder != null) return
        wanted++
        scene = Scene(scene.art, view, scene.pages, over(view))
        listener.onViewChanged(view.scale, false, home().scale)
        queueMove()
    }

    /** At most one redraw per frame, and none while the last is still being drawn. */
    private fun queueMove() {
        if (moveQueued) return
        moveQueued = true
        postOnAnimation {
            moveQueued = false
            if (drawing.get() == 0 || SystemClock.uptimeMillis() - lastCommit > 100) {
                val p = pull
                val k = picked
                if (p?.part == Part.Side && p.moved && k != null) {
                    // Strokes being drawn out change shape, so they are really rewritten each time.
                    drawOut(p, k)
                    val new = IdentityHashMap<Stroke, Stroke>().apply { k.strokes.zip(p.drawnOut!!.first).forEach { (a, b) -> put(a, b) } }
                    scene = Scene(art.with(art.active.copy(strokes = art.active.strokes.map { new[it] ?: it })), scene.view, scene.pages, over())
                }
                commit()
            } else queueMove()
        }
    }

    override fun onPaperReleased() {
        val v = scene.view
        var next = v
        if (v.turn == 0f && abs(v.scale - 1f) < 0.04f) {
            // Close to actual size: make it exact, so page pixels and screen pixels line up.
            next = v.moved(width / 2f, height / 2f, 1f / v.scale, 0f, 0f, 0f).let { Viewport(1f, 0f, round(it.x), round(it.y)) }
        }
        val home = home()
        val near = 36 * resources.displayMetrics.density
        if (v.turn == home.turn && abs(v.scale / home.scale - 1) < 0.04f && abs(next.x - home.x) < near && abs(next.y - home.y) < near) next = home
        show(next.kept())
        sharpen()
    }

    /** Pulls the page back if it has been pushed almost off the screen. */
    private fun Viewport.kept(): Viewport {
        val b = toScreen(art.page)
        val m = minOf(width, height) * 0.2f
        val dx = if (b.r < m) m - b.r else if (b.l > width - m) width - m - b.l else 0f
        val dy = if (b.b < m) m - b.b else if (b.t > height - m) height - m - b.t else 0f
        return if (dx == 0f && dy == 0f) this else copy(x = round(x + dx), y = round(y + dy))
    }

    override fun onTap(fingers: Int) { if (fingers == 2) undo() else redo() }

    /** Redraws the picture at full sharpness for the current view, in the background. */
    private fun sharpen() {
        val ticket = ++wanted
        val s = scene
        val w = width
        val h = height
        if (s.view.isPlain || w == 0) { sharp = null; return }
        if (sharp?.view == s.view) return
        sharpener.execute {
            val made = SharpTiles.build(s.view, s.art, w, h) { wanted != ticket } ?: return@execute
            post {
                if (wanted == ticket) {
                    sharp = made
                    if (builder == null) commit()
                }
            }
        }
    }

    private fun commit() {
        val r = renderer ?: return
        lastCommit = SystemClock.uptimeMillis()
        drawing.set(1)
        r.commit()
    }

    // Writing

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        predictor.record(event)
        val down = event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN
        // When fingers write, a second finger arriving at once means the paper was meant.
        val paperMeant = down && pointerId != -1 && writesWithFinger && event.pointerCount == 2 && event.eventTime - strokeStart < 250
        if (paperMeant) cancelStroke()
        val penHere = (0 until event.pointerCount).any { isPen(event, it) }
        if (penHere) {
            if (penSeen == 0L) listener.onPenFound()
            penSeen = event.eventTime
        }
        // While a lone finger may still turn out to be the first of two, the gesture keeps listening.
        val undecided = writesWithFinger && event.eventTime - strokeStart < 250
        if (penHere || (pointerId != -1 && !paperMeant && !undecided)) gesture.stop() else gesture.track(event, scene.view, penSeen)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = event.actionIndex
                if (pointerId == -1 && (isPen(event, i) || (event.pointerCount == 1 && isFinger(event, i) && fingersWork(event)))) {
                    requestUnbufferedDispatch(event)
                    begin(event, i)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val i = event.findPointerIndex(pointerId)
                if (pointerId != -1 && i >= 0) extend(event, i)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (pointerId != -1 && event.getPointerId(event.actionIndex) == pointerId) {
                    if (event.flags and MotionEvent.FLAG_CANCELED != 0) cancelStroke() else end()
                }
            }
            MotionEvent.ACTION_CANCEL -> if (pointerId != -1) cancelStroke()
        }
        if (event.buttonState and STYLUS_BUTTONS != 0) probe.button()
        return true
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) {
            penSeen = event.eventTime
            probe.hover()
            if (event.buttonState and STYLUS_BUTTONS != 0) probe.button()
            report(false)
        }
        return super.onHoverEvent(event)
    }

    private fun isPen(e: MotionEvent, i: Int) =
        e.getToolType(i) == MotionEvent.TOOL_TYPE_STYLUS || e.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER

    private fun isFinger(e: MotionEvent, i: Int) =
        e.getToolType(i) == MotionEvent.TOOL_TYPE_FINGER || e.getToolType(i) == MotionEvent.TOOL_TYPE_MOUSE

    /** Fingers may move things even when they may not write, unless the pen was just in use and it is likely a palm. */
    private fun fingersWork(e: MotionEvent) =
        if (tool is Tool.Select || tool == Tool.Place) e.eventTime - penSeen > 600 else fingerDraws

    private fun begin(e: MotionEvent, i: Int) {
        if (tool is Tool.Select || tool == Tool.Place) {
            pointerId = e.getPointerId(i)
            writesWithFinger = isFinger(e, i)
            strokeStart = e.eventTime
            history.seal()
            grab(e.getX(i), e.getY(i))
            return
        }
        val layer = art.active
        if (layer.locked || !layer.visible) {
            listener.onRefused(layer)
            return
        }
        pointerId = e.getPointerId(i)
        writesWithFinger = isFinger(e, i)
        strokeStart = e.eventTime
        settled = 0
        tailArea = null
        probe.strokeStarted()
        history.seal()
        // The far end of a pen that has an eraser there erases, whatever is chosen.
        val t = tool.takeUnless { it is Tool.Write && e.getToolType(i) == MotionEvent.TOOL_TYPE_ERASER } ?: Tool.Erase(24 * pxPerDp, false)
        inHand = t
        if (t is Tool.Erase && t.whole) {
            rub(sample(e, i))
            return
        }
        val v = scene.view
        // The nib keeps its angle to the hand, not to the page, so a turned page turns it back.
        val turn = (v.turn * 180 / PI).toFloat()
        builder = StrokeBuilder(
            when (t) {
                is Tool.Write -> t.nib.copy(angleDeg = t.nib.angleDeg + turn, unit = 1 / v.scale)
                else -> Nib(
                    NibMode.Classic, (t as Tool.Erase).widthPx, 0f, 1f, 0.5f, steadiness = 0.1f, follow = 0f,
                    angleMode = AngleMode.Locked, shape = NibShape.Oval, unit = 1 / v.scale,
                )
            },
        )
        push(sample(e, i))
        showInk(emptyList())
    }

    private fun extend(e: MotionEvent, i: Int) {
        if (pull != null || loop != null) {
            for (h in 0 until e.historySize) drag(e.getHistoricalX(i, h), e.getHistoricalY(i, h))
            drag(e.getX(i), e.getY(i))
            scene = Scene(scene.art, scene.view, scene.pages, over())
            queueMove()
            return
        }
        for (h in 0 until e.historySize) push(sample(e, i, h))
        push(sample(e, i))
        if (builder != null) showInk(if (predicts) predicted() else emptyList())
        report(false)
    }

    private fun push(s: PenSample) {
        probe.add(s)
        if (rubbing != null) rub(s) else builder?.add(scene.view.toPage(s))
    }

    /** Removes every stroke of the active layer touched since the last position. */
    private fun rub(s: PenSample) {
        val to = scene.view.toPage(s)
        val from = rubbing ?: to
        rubbing = to
        val radius = ((inHand as? Tool.Erase)?.widthPx ?: return) / 2
        val layer = art.active
        val left = layer.strokes.filterNot { it.isHit(from.x, from.y, to.x, to.y, radius) }
        // Keyed by the time the eraser came down, so one pass undoes in one step.
        if (left.size < layer.strokes.size) edit(art.with(layer.copy(strokes = left)), strokeStart)
    }

    private fun predicted(): List<PenSample> {
        val p = predictor.predict() ?: return emptyList()
        val i = p.findPointerIndex(pointerId)
        if (i < 0) return emptyList()
        return (List(p.historySize) { sample(p, i, it) } + sample(p, i)).map(scene.view::toPage)
    }

    /** Repaints only the area that changed: the old tail, newly settled ink, and the new tail. */
    private fun showInk(predicted: List<PenSample>) {
        val b = builder ?: return
        val t = inHand
        val view = scene.view
        val tail = b.tail(predicted)
        val now = tail.fold(null as Box?) { a, h -> a.and(h) }
        var area = tailArea
        now?.let { n -> area = area?.join(n) ?: n }
        tailArea = now
        for (k in settled until b.hulls.count) area = area.and(b.hulls[k])
        settled = b.hulls.count
        val changed = area?.grow(b.nib.reach + 3 / view.scale) ?: return

        val hulls = b.hulls.view()
        val l = Live(b.nib, (t as? Tool.Write)?.color ?: 0, t is Tool.Erase, hulls)
        live = l
        val onScreen = view.toScreen(changed)
        // A turned view needs a larger page area than the ink itself to fill the same rectangle.
        val needed = view.toPage(onScreen).grow(b.nib.reach + 2 / view.scale)
        val path = Path().apply {
            addHulls(hulls, needed)
            tail.forEach { addHull(it) }
        }
        renderer?.renderFrontBufferedLayer(Patch(onScreen, path, l, scene))
    }

    private fun end() {
        if (pull != null || loop != null) {
            drop()
            return
        }
        val b = builder
        if (b != null) {
            b.finish()
            val t = inHand
            if (t is Tool.Erase) {
                val cut = Cut(b.nib, b.nodes, b.hulls.view())
                val layer = art.active
                val left = layer.strokes.mapNotNull { it.cutBy(cut) }
                if (left.size < layer.strokes.size || left.indices.any { left[it] !== layer.strokes[it] }) history.edit(art.with(layer.copy(strokes = left)))
            } else {
                val s = Stroke(b.nib, (t as? Tool.Write)?.color ?: 0, b.raw, b.nodes, hulls = b.hulls.view())
                if (s.box.touches(art.page)) history.edit(art.adding(s))
            }
            scene = Scene(history.art, scene.view, scene.pages, scene.over)
        }
        abandonStroke()
        refresh()
        report(true)
    }

    private fun cancelStroke() {
        if (pointerId == -1) return
        abandonStroke()
        scene = Scene(history.art, scene.view, scene.pages, over())
        commit()
    }

    private fun abandonStroke() {
        live = null
        builder = null
        rubbing = null
        pull = null
        loop = null
        pointerId = -1
    }

    // Picking and moving

    private enum class Part { Middle, Corner, Turner, Side }

    /** A drag under way. [u] and [v] say which corner, as signs. */
    private class Pull(val part: Part, val u: Float, val v: Float, val frame: Frame, val x: Float, val y: Float) {
        var by = Viewport()
        var moved = false
        var midX = false
        var midY = false

        /** How far a side has been pulled out, and what that makes of the picked strokes. */
        var factor = 1f
        var drawnOut: Pair<List<Stroke>, Frame>? = null
    }

    /** What the handles are on: the photo, or the picked strokes. */
    private fun frame(): Frame? = when (tool) {
        is Tool.Select -> picked?.frame
        Tool.Place -> art.photo?.frame
        else -> null
    }

    private fun over(view: Viewport = scene.view): Over? {
        val p = pull
        val outline = loop?.toFloatArray()
        val f = p?.drawnOut?.second ?: frame()?.let { if (p?.moved == true) it.moved(p.by) else it }
        if (f == null && outline == null) return null
        val lift = if (p?.moved == true && p.part != Part.Side) picked?.lift?.get() else null
        return Over(f, outline, lift, p?.by ?: Viewport(), p?.midX == true, p?.midY == true)
    }

    private fun grab(sx: Float, sy: Float) {
        val v = scene.view
        val x = v.toPageX(sx, sy); val y = v.toPageY(sx, sy)
        val f = frame()
        if (f != null) {
            val near = 26 * pxPerDp / v.scale
            // On a small or thin frame the handles crowd together, so the nearest one is meant.
            val handles = buildList {
                val lever = f.turner(v.scale)
                add(Pull(Part.Turner, 0f, 0f, f, x, y) to hypot(lever.first - x, lever.second - y))
                for (u in listOf(-1f, 1f)) for (w in listOf(-1f, 1f)) add(Pull(Part.Corner, u, w, f, x, y) to hypot(f.atX(u, w) - x, f.atY(u, w) - y))
                if (tool is Tool.Select) for (u in listOf(-1f, 1f)) add(Pull(Part.Side, u, 0f, f, x, y) to hypot(f.atX(u, 0f) - x, f.atY(u, 0f) - y))
            }
            handles.minBy { it.second }.takeIf { it.second < near }?.let { pull = it.first; return }
            if (f.contains(x, y) || tool == Tool.Place) { pull = Pull(Part.Middle, 0f, 0f, f, x, y); return }
        }
        if (tool is Tool.Select) loop = arrayListOf(x, y)
    }

    private fun Frame.turner(scale: Float): Pair<Float, Float> {
        val v = -1 - LEVER * pxPerDp / scale / hh
        return atX(0f, v) to atY(0f, v)
    }

    private fun drag(sx: Float, sy: Float) {
        val v = scene.view
        val x = v.toPageX(sx, sy); val y = v.toPageY(sx, sy)
        loop?.let { l ->
            if (hypot(x - l[l.size - 2], y - l[l.size - 1]) * v.scale > 3) { l.add(x); l.add(y) }
            return
        }
        val p = pull ?: return
        if (!p.moved) {
            if (hypot(x - p.x, y - p.y) * v.scale < TAP_DP * pxPerDp) return
            p.moved = true
            // The picked strokes leave the page while they are held.
            picked?.let { k -> if (tool is Tool.Select && p.part != Part.Side) scene = Scene(art.with(art.active.copy(strokes = art.active.strokes - k.strokes.toSet())), v, scene.pages, scene.over) }
        }
        val f = p.frame
        p.by = when (p.part) {
            Part.Middle -> {
                var dx = x - p.x; var dy = y - p.y
                val near = 7 * pxPerDp / v.scale
                p.midX = abs(f.x + dx - art.width / 2f) < near
                p.midY = abs(f.y + dy - art.height / 2f) < near
                if (p.midX) dx = art.width / 2f - f.x
                if (p.midY) dy = art.height / 2f - f.y
                Viewport(x = dx, y = dy)
            }
            Part.Corner -> {
                // The opposite corner stays where it is.
                val ax = f.atX(-p.u, -p.v); val ay = f.atY(-p.u, -p.v)
                val cx = f.atX(p.u, p.v) - ax; val cy = f.atY(p.u, p.v) - ay
                val s = ((cx + x - p.x) * cx + (cy + y - p.y) * cy) / (cx * cx + cy * cy)
                val least = 24 * pxPerDp / v.scale / (2 * maxOf(f.hw, f.hh))
                Viewport.around(ax, ay, s.coerceIn(minOf(1f, least), 20f), 0f)
            }
            Part.Turner -> {
                val turn = f.turn + wrap(atan2(y - f.y, x - f.x) - atan2(p.y - f.y, p.x - f.x))
                val eighth = (PI / 4).toFloat()
                val even = round(turn / eighth) * eighth
                Viewport.around(f.x, f.y, 1f, wrap((if (abs(turn - even) < 0.05f) even else turn) - f.turn))
            }
            Part.Side -> {
                val out = ((x - p.x) * kotlin.math.cos(f.turn) + (y - p.y) * kotlin.math.sin(f.turn)) * p.u
                p.factor = (1 + out / (2 * f.hw)).coerceIn(0.4f, 6f)
                Viewport()
            }
        }
        if (tool == Tool.Place) scene = Scene(art.copy(photo = art.photo?.moved(p.by)), v, scene.pages, scene.over)
    }

    private fun drop() {
        val p = pull
        val l = loop
        abandonStroke()
        when {
            p != null && !p.moved -> if (tool is Tool.Select) tapAt(p.x, p.y)
            p != null && tool == Tool.Place -> art.photo?.let { history.edit(art.copy(photo = it.moved(p.by))) }
            p != null && p.part == Part.Side -> picked?.let { k ->
                drawOut(p, k)
                p.drawnOut?.let { (made, frame) -> replace(IdentityHashMap<Stroke, Stroke>().apply { k.strokes.zip(made).forEach { (a, b) -> put(a, b) } }, frame) }
            }
            p != null -> picked?.let { k -> replace(k.strokes.associateWith { it.moved(p.by) }, k.frame.moved(p.by)) }
            l != null -> {
                val o = l.toFloatArray()
                val size = Box(o.filterIndexed { i, _ -> i % 2 == 0 }.min(), o.filterIndexed { i, _ -> i % 2 == 1 }.min(), o.filterIndexed { i, _ -> i % 2 == 0 }.max(), o.filterIndexed { i, _ -> i % 2 == 1 }.max())
                if (maxOf(size.r - size.l, size.b - size.t) * scene.view.scale < TAP_DP * 2 * pxPerDp) tapAt(o[0], o[1])
                else choose { layer -> layer.strokes.filter { it.isInside(o) } }
            }
        }
        refresh()
    }

    private fun drawOut(p: Pull, k: Picked) { p.drawnOut = stretched(k.strokes, p.frame, p.factor, p.u.toInt()) }

    private fun tapAt(x: Float, y: Float) =
        choose { layer -> listOfNotNull(layer.strokes.lastOrNull { it.isHit(x, y, x, y, 10 * pxPerDp / scene.view.scale) }) }

    /** Looks in the layer in use first, then in the others from the top down, moving to the one that has something. */
    private fun choose(find: (Layer) -> List<Stroke>) {
        val open = (listOf(art.active) + (art.layers - art.active).asReversed()).filter { it.visible && !it.locked }
        val adds = (tool as? Tool.Select)?.adds == true && picked != null
        val (layer, found) = (if (adds) open.take(1) else open).map { it to find(it) }.firstOrNull { it.second.isNotEmpty() } ?: (null to emptyList())
        if (adds) {
            val had = picked!!.strokes
            // Picking a picked stroke again lets it go.
            val next = if (found.isNotEmpty() && had.containsAll(found)) had - found.toSet() else had + (found - had.toSet())
            pick(next)
        } else {
            if (layer != null && layer.id != art.activeId) history.activate(layer.id)
            pick(found)
        }
    }

    private fun pick(strokes: List<Stroke>, frame: Frame? = null) {
        val scale = scene.view.scale
        picked?.lift?.cancel(false)
        picked = if (strokes.isEmpty()) null else {
            // In the order they lie on the page.
            val set = strokes.toSet()
            val sorted = art.active.strokes.filter { it in set }
            Picked(sorted, frame ?: Frame.around(sorted, 10 * pxPerDp / scale), lifter.submit(Callable { Lift(sorted, scale) }))
        }
    }

    private fun replace(new: Map<Stroke, Stroke>, frame: Frame, key: Any? = null) {
        val layer = art.active
        history.edit(art.with(layer.copy(strokes = layer.strokes.map { new[it] ?: it })), key)
        pick(new.values.toList(), frame)
    }

    fun deselect() { if (picked != null) { picked = null; refresh() } }

    fun pickAll() {
        if (pointerId != -1) return
        art.active.let { if (it.locked || !it.visible) listener.onRefused(it) else pick(it.strokes) }
        refresh()
    }

    /** Dyes what is picked; false if nothing is. Consecutive calls with the same [key] undo as one. */
    fun recolour(color: Int, key: Any? = null): Boolean {
        val p = picked ?: return false
        if (pointerId != -1 || p.strokes.all { it.color == color }) return true
        replace(p.strokes.associateWith { it.recoloured(color) }, p.frame, key)
        refresh()
        return true
    }

    fun copyPicked() {
        val p = picked ?: return
        val by = (28 * pxPerDp / scene.view.scale).let { Viewport(x = it, y = it) }
        val copies = p.strokes.map { it.moved(by) }
        val layer = art.active
        history.edit(art.with(layer.copy(strokes = layer.strokes + copies)))
        pick(copies, p.frame.moved(by))
        refresh()
    }

    /** Turns what is picked into its mirror image, in place. */
    fun mirrorPicked() {
        val p = picked ?: return
        if (pointerId != -1) return
        replace(p.strokes.associateWith { it.mirrored(p.frame) }, p.frame)
        refresh()
    }

    fun deletePicked() {
        val p = picked ?: return
        val layer = art.active
        history.edit(art.with(layer.copy(strokes = layer.strokes - p.strokes.toSet())))
        picked = null
        refresh()
    }

    private fun Canvas.drawOver(o: Over, s: Scene) {
        val v = s.view
        fun sx(x: Float, y: Float) = v.toScreenX(x, y)
        fun sy(x: Float, y: Float) = v.toScreenY(x, y)
        o.lift?.let {
            val n = save()
            concat(v.matrix())
            clipRect(0f, 0f, s.art.width.toFloat(), s.art.height.toFloat())
            it.draw(this, o.by, s.art.active.opacity)
            restoreToCount(n)
        }
        fun line(color: Int, dp: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; style = Paint.Style.STROKE; strokeWidth = dp * pxPerDp; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
        }
        val dark = line(0xB01E1638.toInt(), 3.5f)
        val light = line(0xFFCDBEFF.toInt(), 1.6f)
        /** Pale over dark, so it shows on any paper. */
        fun trace(p: Path) { drawPath(p, dark); drawPath(p, light) }

        val w = s.art.width.toFloat(); val h = s.art.height.toFloat()
        if (o.midX) trace(Path().apply { moveTo(sx(w / 2, 0f), sy(w / 2, 0f)); lineTo(sx(w / 2, h), sy(w / 2, h)) })
        if (o.midY) trace(Path().apply { moveTo(sx(0f, h / 2), sy(0f, h / 2)); lineTo(sx(w, h / 2), sy(w, h / 2)) })
        o.loop?.let { l ->
            trace(Path().apply {
                moveTo(sx(l[0], l[1]), sy(l[0], l[1]))
                for (i in 2 until l.size step 2) lineTo(sx(l[i], l[i + 1]), sy(l[i], l[i + 1]))
                if (l.size > 60) close()
            })
        }
        val f = o.frame ?: return
        val corners = listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to 1f).map { (a, b) -> f.atX(a, b).let { x -> f.atY(a, b).let { y -> sx(x, y) to sy(x, y) } } }
        val top = f.atX(0f, -1f).let { x -> f.atY(0f, -1f).let { y -> sx(x, y) to sy(x, y) } }
        val lever = f.turner(v.scale).let { (x, y) -> sx(x, y) to sy(x, y) }
        trace(Path().apply {
            corners.forEachIndexed { i, (x, y) -> if (i == 0) moveTo(x, y) else lineTo(x, y) }
            close()
            moveTo(top.first, top.second); lineTo(lever.first, lever.second)
        })
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFCDBEFF.toInt() }
        if (tool is Tool.Select) for (u in listOf(-1f, 1f)) {
            // Bars for pulling writing out sideways, unlike the round handles that scale all of it.
            val x = f.atX(u, 0f); val y = f.atY(u, 0f)
            val reach = 11 * pxPerDp / v.scale / f.hh
            val bar = Path().apply { moveTo(sx(f.atX(u, -reach), f.atY(u, -reach)), sy(f.atX(u, -reach), f.atY(u, -reach))); lineTo(sx(2 * x - f.atX(u, -reach), 2 * y - f.atY(u, -reach)), sy(2 * x - f.atX(u, -reach), 2 * y - f.atY(u, -reach))) }
            drawPath(bar, line(0xFF1E1638.toInt(), 11f))
            drawPath(bar, line(0xFFCDBEFF.toInt(), 7f))
        }
        for ((x, y) in corners + lever) {
            drawCircle(x, y, 8 * pxPerDp, fill)
            drawCircle(x, y, 8 * pxPerDp, line(0xFF1E1638.toInt(), 2f))
        }
    }

    private fun report(now: Boolean) {
        val t = System.nanoTime()
        if (now || t - lastReport > 60_000_000) {
            lastReport = t
            listener.onPenReport(probe.report)
        }
    }

    private fun sample(e: MotionEvent, i: Int) = PenSample(
        e.getX(i), e.getY(i), e.getPressure(i),
        e.getAxisValue(MotionEvent.AXIS_TILT, i), e.getOrientation(i),
        if (Build.VERSION.SDK_INT >= 34) e.eventTimeNanos else e.eventTime * 1_000_000,
    )

    private fun sample(e: MotionEvent, i: Int, h: Int) = PenSample(
        e.getHistoricalX(i, h), e.getHistoricalY(i, h), e.getHistoricalPressure(i, h),
        e.getHistoricalAxisValue(MotionEvent.AXIS_TILT, i, h), e.getHistoricalOrientation(i, h),
        if (Build.VERSION.SDK_INT >= 34) e.getHistoricalEventTimeNanos(h) else e.getHistoricalEventTime(h) * 1_000_000,
    )

    companion object {
        private const val STYLUS_BUTTONS = MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_STYLUS_SECONDARY

        /** How far the turning handle stands off the frame, and how far a tap may slip, in dp. */
        private const val LEVER = 38f
        private const val TAP_DP = 6f

        private const val DESK = 0xFF2B2244.toInt()

        private fun Box.join(o: Box) = Box(minOf(l, o.l), minOf(t, o.t), maxOf(r, o.r), maxOf(b, o.b))
        private fun Box?.and(h: Hull) = Box(h.left, h.top, h.right, h.bottom).let { this?.join(it) ?: it }

        /** What each stylus device declares about itself, for the test report. */
        fun describeStyluses(): String = InputDevice.getDeviceIds().toList().mapNotNull(InputDevice::getDevice)
            .filter { it.supportsSource(InputDevice.SOURCE_STYLUS) }
            .joinToString("\n") { d ->
                fun axis(a: Int) = d.getMotionRange(a, InputDevice.SOURCE_STYLUS)?.let { "${it.min}..${it.max}" } ?: "not declared"
                "${d.name}: pressure ${axis(MotionEvent.AXIS_PRESSURE)}, tilt ${axis(MotionEvent.AXIS_TILT)}, " +
                    "lean direction ${axis(MotionEvent.AXIS_ORIENTATION)}"
            }.ifEmpty { "No stylus device found" }
    }
}
