package app.qalam.ink

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * The order and rhythm in which a page was written. Strokes keep the speed of the hand; the waits
 * between them are cut short. What was undone is not part of the page, so it is not here either.
 */
class Replay(val art: Art) {
    /** One stroke, [begin] seconds after the first one began, taking [length] seconds. */
    class Step(val layer: Int, val stroke: Stroke, val begin: Float, private val passed: FloatArray) {
        val length get() = passed.last()
        val end get() = begin + length

        private var ink: Pair<HullList.View, IntArray>? = null

        /** The ink that is down [t] seconds into the replay. */
        fun inkAt(t: Float): HullList.View {
            val (all, downAt) = ink ?: StrokeBuilder.sweepInSteps(stroke.nib, stroke.nodes).also { ink = it }
            if (t >= end || downAt.isEmpty()) return all
            val i = passed.binarySearch(t - begin).let { if (it >= 0) it else -it - 2 }.coerceAtLeast(0)
            // The path has a node per reading, and sometimes one more for the flick at the end.
            val node = if (stroke.nodes.size >= passed.size) i else i * stroke.nodes.size / passed.size
            return HullList.View(all.items, downAt[node.coerceAtMost(downAt.lastIndex)])
        }

        /** All of the ink, if it is at hand. */
        val held get() = ink?.first

        fun forget() { ink = null }
    }

    val steps: List<Step>

    /** Seconds from the first touch to the last, at the speed it was written. */
    val length: Float

    init {
        val page = Box(0f, 0f, art.width.toFloat(), art.height.toFloat())
        // Within a layer strokes lie in the order they were written. Between layers the clock decides,
        // but it starts again when the tablet does, and a copy carries the time of its original.
        class Queue(val layer: Int, val strokes: List<Stroke>) {
            val at = LongArray(strokes.size).also { a ->
                strokes.forEachIndexed { i, s -> a[i] = maxOf(s.raw.firstOrNull()?.timeNanos ?: 0L, if (i > 0) a[i - 1] else Long.MIN_VALUE) }
            }
            var next = 0
        }
        val queues = art.layers.withIndex().filter { it.value.visible }.map { (i, l) -> Queue(i, l.strokes.filter { it.box.touches(page) }) }
        val made = ArrayList<Step>()
        var clock = 0f
        var lifted: Long? = null
        while (true) {
            val q = queues.filter { it.next < it.strokes.size }.minByOrNull { it.at[it.next] } ?: break
            val s = q.strokes[q.next++]
            val times = s.raw.times
            val began = times.firstOrNull() ?: 0L
            lifted?.let { clock += ((began - it) / 1e9f).coerceIn(SHORT_WAIT, LONG_WAIT) }
            val passed = FloatArray(times.size.coerceAtLeast(1))
            // A pen resting mid-stroke is waiting too.
            for (i in 1 until times.size) passed[i] = passed[i - 1] + ((times[i] - times[i - 1]) / 1e9f).coerceIn(0f, LONG_WAIT)
            made.add(Step(q.layer, s, clock, passed))
            clock += passed.last()
            lifted = times.lastOrNull() ?: lifted
        }
        steps = made
        length = clock
    }

    private companion object {
        const val SHORT_WAIT = 0.12f
        const val LONG_WAIT = 0.35f
    }
}

/** The shape of the picture a replay is shown in. */
enum class FilmShape(val title: String) { Page("Page"), Tall("Tall 9:16"), Square("Square") }

/** How long a replay runs and what part of the paper it shows. [seconds] null means as fast as it was written. */
class Film(val replay: Replay, val shape: FilmShape, seconds: Int?, val credit: String? = null) {
    /** How long the finished piece stays, a little longer when there is a line to read. */
    val hold = if (credit == null) HOLD else HOLD + 1f
    private val writing = seconds?.let { (it - LEAD - hold).coerceAtLeast(1f) } ?: replay.length.coerceAtLeast(0.1f)
    val length = LEAD + writing + hold

    /** Where the hand was, in the replay's own time, [t] seconds into the film. */
    fun writingAt(t: Float) = ((t - LEAD) / writing).coerceIn(0f, 1f) * replay.length

    /** The part of the paper in the picture, in page coordinates. It may reach beyond the page, where the paper simply goes on. */
    val frame: Box

    init {
        val art = replay.art
        val w = art.width.toFloat(); val h = art.height.toFloat()
        frame = if (shape == FilmShape.Page || replay.steps.isEmpty()) Box(0f, 0f, w, h) else {
            val b = replay.steps.map { it.stroke.box }.reduce { a, o -> Box(minOf(a.l, o.l), minOf(a.t, o.t), maxOf(a.r, o.r), maxOf(a.b, o.b)) }
            val aspect = if (shape == FilmShape.Tall) 9f / 16 else 1f
            // Room around the ink, and never so close that a single letter fills everything.
            val fw = maxOf((b.r - b.l) * 1.16f, (b.b - b.t) * 1.24f * aspect, minOf(w, h * aspect) * 0.5f)
            val cx = (b.l + b.r) / 2; val cy = (b.t + b.b) / 2
            Box(cx - fw / 2, cy - fw / aspect / 2, cx + fw / 2, cy + fw / aspect / 2)
        }
    }

    /** Even numbers, as video needs, with [long] pixels along the longer side. */
    fun size(long: Int): Pair<Int, Int> {
        val w = frame.r - frame.l; val h = frame.b - frame.t
        val s = long / maxOf(w, h)
        return ((w * s / 2).roundToInt() * 2).coerceAtLeast(2) to ((h * s / 2).roundToInt() * 2).coerceAtLeast(2)
    }

    companion object {
        /** Blank paper before the first stroke, and the finished piece after the last. */
        const val LEAD = 0.5f
        const val HOLD = 2f
    }
}

/**
 * Paints a film, picture by picture. Going forward only the ink that changed is drawn again; going
 * back starts over. Belongs to one thread at a time.
 */
class FilmPainter(private val film: Film, val width: Int, val height: Int) {
    val picture: Bitmap = blank()
    private val steps = film.replay.steps
    private val art = film.replay.art
    private val frame = film.frame
    private val scale = width / (frame.r - frame.l)
    private val ground = blank()
    private val sheets: Map<Int, Bitmap> = steps.map { it.layer }.distinct().sorted().associateWith { blank() }
    private var done = 0
    private var wet: Box? = null
    private var fresh = false

    /** The line about the app, on a plate of its own so it reads on any paper, and how clearly it shows. */
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF5EAD6.toInt(); textSize = minOf(width, height) * 0.026f; textAlign = Paint.Align.CENTER }
    private val plate = film.credit?.let {
        val w = words.measureText(it) / 2 + words.textSize; val h = words.textSize * 1.9f
        android.graphics.RectF(width / 2f - w, height - words.textSize * 1.6f - h, width / 2f + w, height - words.textSize * 1.6f)
    }
    private var shown = 0f

    private fun blank() = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)

    init {
        val fw = frame.r - frame.l; val fh = frame.b - frame.t
        val whole = fw == art.width.toFloat() && fh == art.height.toFloat() && frame.l == 0f
        // Beyond the page there is more of the same paper, and a photo is spread to cover it all.
        val paper = if (whole) art else art.copy(width = ceil(fw).toInt(), height = ceil(fh).toInt(), photo = art.photo?.filling(ceil(fw).toInt(), ceil(fh).toInt()))
        Canvas(ground).apply { scale(scale, scale); drawGround(paper) }
    }

    /** Brings [picture] to [t] seconds into the film; false if nothing changed. */
    fun show(t: Float): Boolean {
        val now = film.writingAt(t)
        val over = t >= film.length - film.hold
        var finished = done
        while (finished < steps.size && (over || steps[finished].end <= now)) finished++
        if (done > 0 && !over && steps[done - 1].end > now) {
            sheets.values.forEach { it.eraseColor(0) }
            done = 0
            fresh = false
            finished = steps.indexOfFirst { it.end > now }.let { if (it < 0) steps.size else it }
        }
        var stale = wet
        if (finished - done > 24) inkAhead(done, finished)
        for (i in done until finished) {
            val s = steps[i]
            Canvas(sheets.getValue(s.layer)).onPage { drawStroke(s.stroke, EVERYWHERE, s.held) }
            s.forget()
            stale = stale.and(s.stroke.box)
        }
        done = finished
        val live = steps.getOrNull(done)?.takeIf { !over && it.begin <= now }
        val ink = live?.inkAt(now)?.takeIf { it.count > 0 }
        wet = if (ink == null) null else {
            var b: Box? = null
            for (i in 0 until ink.count) ink.items[i]!!.let { b = b.and(Box(it.left, it.top, it.right, it.bottom)) }
            b!!.grow(live.stroke.margin)
        }
        wet?.let { stale = stale.and(it) }
        val signed = if (plate == null) 0f else ((t - (film.length - film.hold + 0.6f)) / 0.5f).coerceIn(0f, 1f)
        val resign = signed != shown
        shown = signed
        if (fresh && stale == null && !resign) return false
        val area = if (!fresh) Rect(0, 0, width, height) else if (stale == null) Rect() else stale!!.let {
            Rect(floor((it.l - frame.l) * scale).toInt() - 2, floor((it.t - frame.t) * scale).toInt() - 2, ceil((it.r - frame.l) * scale).toInt() + 2, ceil((it.b - frame.t) * scale).toInt() + 2)
        }
        if (resign) area.union(Rect().also { plate!!.roundOut(it) })
        fresh = true
        if (!area.intersect(0, 0, width, height)) return false
        Canvas(picture).apply {
            clipRect(area)
            drawBitmap(ground, 0f, 0f, SRC)
            for ((layer, sheet) in sheets) {
                val alpha = (art.layers[layer].opacity * 255).toInt()
                if (ink == null || live.layer != layer) {
                    drawBitmap(sheet, 0f, 0f, Paint().apply { this.alpha = alpha })
                } else {
                    val n = if (alpha < 255) saveLayerAlpha(area.left.toFloat(), area.top.toFloat(), area.right.toFloat(), area.bottom.toFloat(), alpha) else save()
                    drawBitmap(sheet, 0f, 0f, null)
                    onPage { drawStroke(live.stroke, EVERYWHERE, ink) }
                    restoreToCount(n)
                }
            }
            if (signed > 0) {
                val r = plate!!.height() / 2
                drawRoundRect(plate, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1E1638.toInt(); alpha = (190 * signed).toInt() })
                words.alpha = (255 * signed).toInt()
                drawText(film.credit!!, width / 2f, plate.centerY() - (words.ascent() + words.descent()) / 2, words)
            }
        }
        return true
    }

    /** A jump ahead passes many strokes at once, whose ink can be made side by side. */
    private fun inkAhead(from: Int, to: Int) = steps.subList(from, minOf(to, from + 400)).parallelStream().forEach { it.stroke.hulls }

    private inline fun Canvas.onPage(draw: Canvas.() -> Unit) {
        val n = save()
        scale(scale, scale)
        translate(-frame.l, -frame.t)
        draw()
        restoreToCount(n)
    }

    private companion object {
        val SRC = Paint().apply { blendMode = BlendMode.SRC }
        fun Box?.and(o: Box) = if (this == null) o else Box(minOf(l, o.l), minOf(t, o.t), maxOf(r, o.r), maxOf(b, o.b))
    }
}
