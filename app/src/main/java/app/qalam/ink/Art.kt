package app.qalam.ink

import java.util.IdentityHashMap

/** A plain rectangle, so the artwork model does not depend on Android and can be unit tested. */
data class Box(val l: Float, val t: Float, val r: Float, val b: Float) {
    fun touches(o: Box) = l <= o.r && r >= o.l && t <= o.b && b >= o.t
    fun grow(m: Float) = Box(l - m, t - m, r + m, b + m)
}

/** Where an eraser passed over a stroke. It belongs to the stroke, so it goes wherever the stroke goes. */
class Cut(val nib: Nib, val nodes: List<Node>, val hulls: HullList.View = StrokeBuilder.sweep(nib, nodes)) {
    val box = hulls.box()

    fun covers(x: Float, y: Float): Boolean {
        if (x < box.l || x > box.r || y < box.t || y > box.b) return false
        for (i in 0 until hulls.count) {
            val h = hulls.items[i]!!
            if (h.intersects(x, y, x, y) && h.isNear(x, y, 0f)) return true
        }
        return false
    }

    fun moved(by: Viewport) = Cut(nib.moved(by), nodes.map { it.moved(by) }, hulls.moved(by))
}

/**
 * A finished stroke in page coordinates. [raw] is the original pen data and [nodes] the settled path;
 * the ink itself ([hulls]) is always rebuilt from the nodes. [cuts] are the parts rubbed out of it.
 */
class Stroke private constructor(
    val nib: Nib, val color: Int, val raw: Samples, val nodes: Nodes, val cuts: List<Cut>, box: Box?, ready: HullList.View?,
) {
    constructor(
        nib: Nib, color: Int, raw: List<PenSample>, nodes: List<Node>, cuts: List<Cut> = emptyList(), hulls: HullList.View? = null,
    ) : this(nib, color, Samples.of(raw), Nodes.of(nodes), cuts, null, hulls)

    val margin = nib.reach + 1f
    val box: Box

    /** The ink. Large, and quick to make again, so only what was used lately is kept. */
    val hulls: HullList.View get() = HullCache[this] ?: StrokeBuilder.sweep(nib, nodes).also { HullCache.put(this, it) }

    init {
        val ink = ready ?: if (box == null) StrokeBuilder.sweep(nib, nodes) else null
        this.box = box ?: ink!!.box().grow(margin)
        if (ink != null) HullCache.put(this, ink)
    }

    private fun with(color: Int = this.color, cuts: List<Cut> = this.cuts) = Stroke(nib, color, raw, nodes, cuts, box, HullCache[this])

    fun recoloured(color: Int) = if (color == this.color) this else with(color = color)

    /** The same writing moved, turned and scaled as one, nib included. */
    fun moved(by: Viewport) = Stroke(
        nib.moved(by), color, raw.map { it.moved(by) }, nodes.map { it.moved(by) }, cuts.map { it.moved(by) }, HullCache[this]?.moved(by),
    )

    /** This stroke with [cut] rubbed out of it: itself if the two never meet, null if nothing is left. */
    fun cutBy(cut: Cut): Stroke? {
        if (!box.touches(cut.box)) return this
        val hulls = hulls
        val near = (0 until hulls.count).map { hulls.items[it]!! }.filter { it.intersects(cut.box.l, cut.box.t, cut.box.r, cut.box.b) }
        val rubs = (0 until cut.hulls.count).map { cut.hulls.items[it]!! }.filter { it.intersects(box.l, box.t, box.r, box.b) }
        if (near.none { h -> rubs.any { it.intersects(h.left - margin, h.top - margin, h.right + margin, h.bottom + margin) } }) return this
        val s = with(cuts = cuts + cut)
        return s.takeUnless { it.isGone() }
    }

    companion object {
        /** A stroke whose [box] is known from before, so its ink need not be made until it is looked at. */
        fun known(nib: Nib, color: Int, raw: Samples, nodes: Nodes, cuts: List<Cut>, box: Box) = Stroke(nib, color, raw, nodes, cuts, box, null)
    }

    private fun isGone(): Boolean {
        val hulls = hulls
        return (0 until hulls.count).all { i ->
            val p = hulls.items[i]!!.pts
            (p.indices step 2).all { k -> isCutAt(p[k], p[k + 1]) }
        }
    }

    fun isCutAt(x: Float, y: Float) = cuts.any { it.covers(x, y) }

    /** Whether the segment from (x0, y0) to (x1, y1), as thick as [radius], touches this stroke's ink. */
    fun isHit(x0: Float, y0: Float, x1: Float, y1: Float, radius: Float): Boolean {
        val reach = Box(minOf(x0, x1), minOf(y0, y1), maxOf(x0, x1), maxOf(y0, y1)).grow(radius)
        if (!box.touches(reach)) return false
        val hulls = hulls
        val steps = (maxOf(kotlin.math.abs(x1 - x0), kotlin.math.abs(y1 - y0)) / radius.coerceAtLeast(0.5f)).toInt() + 1
        for (i in 0 until hulls.count) {
            val h = hulls.items[i]!!
            if (!h.intersects(reach.l, reach.t, reach.r, reach.b)) continue
            for (k in 0..steps) {
                val f = k / steps.toFloat()
                val x = x0 + (x1 - x0) * f; val y = y0 + (y1 - y0) * f
                if (h.isNear(x, y, radius) && !isCutAt(x, y)) return true
            }
        }
        return false
    }

    /** Whether most of what is left of this stroke lies inside a closed outline of x, y pairs. */
    fun isInside(outline: FloatArray): Boolean {
        val seen = nodes.filterNot { cuts.isNotEmpty() && isCutAt(it.x, it.y) }
        return seen.isNotEmpty() && seen.count { isIn(outline, it.x, it.y) } * 2 > seen.size
    }
}

/** A path packed into plain numbers: a long piece has hundreds of thousands of nodes. */
class Nodes(val v: FloatArray) : AbstractList<Node>(), RandomAccess {
    override val size get() = v.size / 4
    override fun get(index: Int) = Node(v[4 * index], v[4 * index + 1], v[4 * index + 2], v[4 * index + 3])

    companion object {
        fun of(l: List<Node>) = l as? Nodes ?: Nodes(
            FloatArray(l.size * 4).also { v -> l.forEachIndexed { i, n -> v[4 * i] = n.x; v[4 * i + 1] = n.y; v[4 * i + 2] = n.w; v[4 * i + 3] = n.angle } },
        )
    }
}

/** Pen readings, packed the same way. */
class Samples(val v: FloatArray, val times: LongArray) : AbstractList<PenSample>(), RandomAccess {
    override val size get() = times.size
    override fun get(index: Int) = (index * 5).let { PenSample(v[it], v[it + 1], v[it + 2], v[it + 3], v[it + 4], times[index]) }

    companion object {
        fun of(l: List<PenSample>) = l as? Samples ?: Samples(
            FloatArray(l.size * 5).also { v ->
                l.forEachIndexed { i, p -> v[5 * i] = p.x; v[5 * i + 1] = p.y; v[5 * i + 2] = p.pressure; v[5 * i + 3] = p.tilt; v[5 * i + 4] = p.orientation }
            },
            LongArray(l.size) { l[it].timeNanos },
        )
    }
}

/** The ink of strokes used lately, up to a fixed amount however large the artwork. */
private object HullCache {
    private const val LIMIT = 200_000
    private val kept = LinkedHashMap<Stroke, HullList.View>(256, 0.75f, true)
    private var total = 0

    @Synchronized operator fun get(s: Stroke): HullList.View? = kept[s]

    @Synchronized fun put(s: Stroke, h: HullList.View) {
        // The builder's list has room to grow, which finished ink does not need.
        val tight = if (h.items.size == h.count) h else HullList.View(h.items.copyOf(h.count), h.count)
        kept.put(s, tight)?.let { total -= it.count }
        total += h.count
        val oldest = kept.entries.iterator()
        while (total > LIMIT && oldest.hasNext()) { total -= oldest.next().value.count; oldest.remove() }
    }
}

private fun isIn(o: FloatArray, x: Float, y: Float): Boolean {
    var inside = false
    var j = o.size - 2
    for (i in o.indices step 2) {
        if ((o[i + 1] > y) != (o[j + 1] > y) && x < (o[j] - o[i]) * (y - o[i + 1]) / (o[j + 1] - o[i + 1]) + o[i]) inside = !inside
        j = i
    }
    return inside
}

private fun HullList.View.box(): Box {
    var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
    for (i in 0 until count) items[i]!!.let {
        l = minOf(l, it.left); t = minOf(t, it.top); r = maxOf(r, it.right); b = maxOf(b, it.bottom)
    }
    return Box(l, t, r, b)
}

private fun HullList.View.moved(by: Viewport) = HullList.View(
    Array(count) { i ->
        val p = items[i]!!.pts
        Hull(FloatArray(p.size) { k -> if (k % 2 == 0) by.toScreenX(p[k], p[k + 1]) else by.toScreenY(p[k - 1], p[k]) })
    },
    count,
)

private const val DEGREES = (180 / kotlin.math.PI).toFloat()

// Nib angles run anticlockwise and turns clockwise, as y points down.
private fun Nib.moved(by: Viewport) = copy(widthPx = widthPx * by.scale, unit = unit * by.scale, angleDeg = angleDeg - by.turn * DEGREES)
private fun Node.moved(by: Viewport) = Node(by.toScreenX(x, y), by.toScreenY(x, y), w * by.scale, angle - by.turn)
private fun PenSample.moved(by: Viewport) = copy(x = by.toScreenX(x, y), y = by.toScreenY(x, y), orientation = orientation + by.turn)

/** A box that can be turned: what the handles sit on. */
data class Frame(val x: Float, val y: Float, val hw: Float, val hh: Float, val turn: Float = 0f) {
    /** The point [u] half-widths right of and [v] half-heights below the centre. */
    fun atX(u: Float, v: Float) = x + u * hw * kotlin.math.cos(turn) - v * hh * kotlin.math.sin(turn)
    fun atY(u: Float, v: Float) = y + u * hw * kotlin.math.sin(turn) + v * hh * kotlin.math.cos(turn)

    fun contains(px: Float, py: Float): Boolean {
        val dx = px - x; val dy = py - y
        val c = kotlin.math.cos(turn); val s = kotlin.math.sin(turn)
        return kotlin.math.abs(dx * c + dy * s) <= hw && kotlin.math.abs(dy * c - dx * s) <= hh
    }

    fun moved(by: Viewport) = Frame(by.toScreenX(x, y), by.toScreenY(x, y), hw * by.scale, hh * by.scale, turn + by.turn)

    companion object {
        fun around(strokes: List<Stroke>, pad: Float): Frame {
            val b = strokes.map { it.box }.reduce { a, o -> Box(minOf(a.l, o.l), minOf(a.t, o.t), maxOf(a.r, o.r), maxOf(a.b, o.b)) }.grow(pad)
            return Frame((b.l + b.r) / 2, (b.t + b.b) / 2, (b.r - b.l) / 2, (b.b - b.t) / 2)
        }
    }
}

/** Width of the drawn edge, on each side, for the looks that have one. */
val Nib.border: Float
    get() = if (finish == Finish.Outlined || finish == Finish.Hollow) (widthPx * 0.055f).coerceAtLeast(1.5f * unit) else 0f

/** How far a drop shadow falls to the right, and a little further down. */
val Nib.shade: Float get() = if (finish == Finish.Shadow) widthPx * 0.10f else 0f

/** How far the look of the ink goes beyond the ink itself. */
val Nib.reach: Float get() = maxOf(border, shade * SHADE_DOWN)

const val SHADE_DOWN = 1.3f

fun Hull.isNear(x: Float, y: Float, radius: Float): Boolean {
    var inside = true
    val n = pts.size / 2
    for (i in 0 until n) {
        val j = (i + 1) % n
        val ax = pts[2 * i]; val ay = pts[2 * i + 1]
        val dx = pts[2 * j] - ax; val dy = pts[2 * j + 1] - ay
        if (dx * (y - ay) - dy * (x - ax) < 0) inside = false
        val t = (((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy).coerceAtLeast(1e-6f)).coerceIn(0f, 1f)
        val ex = ax + t * dx - x; val ey = ay + t * dy - y
        if (ex * ex + ey * ey <= radius * radius) return true
    }
    return inside
}

/** One sheet of ink. Layers and artworks never change in place; every edit makes a new one. */
data class Layer(
    val id: Int,
    val name: String,
    val visible: Boolean = true,
    val locked: Boolean = false,
    val opacity: Float = 1f,
    val strokes: List<Stroke> = emptyList(),
)

/** A page of work. Layers run from the bottom up. */
data class Art(
    val width: Int,
    val height: Int,
    val layers: List<Layer> = listOf(Layer(1, "Layer 1")),
    val activeId: Int = 1,
    val paper: Paper = Paper(),
    val photo: PhotoLook? = null,
    val guides: Guides = Guides(),
) {
    val active: Layer get() = layers.firstOrNull { it.id == activeId } ?: layers.last()
    val isEmpty get() = layers.all { it.strokes.isEmpty() }

    fun layer(id: Int) = layers.firstOrNull { it.id == id }

    fun with(l: Layer) = copy(layers = layers.map { if (it.id == l.id) l else it })

    /** The same work on a page of another size, keeping what is in the middle in the middle. */
    fun resized(w: Int, h: Int): Art {
        if (w == width && h == height) return this
        val by = Viewport(x = ((w - width) / 2).toFloat(), y = ((h - height) / 2).toFloat())
        return copy(
            width = w, height = h, photo = photo?.moved(by),
            layers = layers.map { l -> l.copy(strokes = l.strokes.map { it.moved(by) }) },
        )
    }

    fun adding(s: Stroke) = with(active.copy(strokes = active.strokes + s))

    fun addingLayer(): Art {
        val id = layers.maxOf { it.id } + 1
        val at = layers.indexOf(active) + 1
        return copy(layers = layers.take(at) + Layer(id, "Layer $id") + layers.drop(at), activeId = id)
    }

    fun removing(l: Layer): Art {
        if (layers.size == 1) return this
        val at = layers.indexOf(l)
        val rest = layers - l
        return copy(layers = rest, activeId = if (activeId == l.id) rest[(at - 1).coerceAtLeast(0)].id else activeId)
    }

    /** Moves a layer up (positive) or down the stack. */
    fun moving(l: Layer, by: Int): Art {
        val from = layers.indexOf(l)
        val to = (from + by).coerceIn(layers.indices)
        return copy(layers = layers.toMutableList().apply { add(to, removeAt(from)) })
    }

    companion object { const val MAX_LAYERS = 8 }
}

/** What has to be redrawn to get from one list of strokes to another. */
class Change(val added: List<Stroke>, val redraw: List<Box>) {
    companion object {
        fun between(old: List<Stroke>, new: List<Stroke>): Change {
            if (old === new) return Change(emptyList(), emptyList())
            if (new.size >= old.size && old.indices.all { old[it] === new[it] }) {
                return Change(new.subList(old.size, new.size), emptyList())
            }
            val inOld = IdentityHashMap<Stroke, Unit>().apply { old.forEach { put(it, Unit) } }
            val inNew = IdentityHashMap<Stroke, Unit>().apply { new.forEach { put(it, Unit) } }
            val gone = old.filter { it !in inNew }
            val come = new.filter { it !in inOld }
            // Rubbing out part of a stroke only changes the paper under the eraser.
            val before = IdentityHashMap<List<Node>, Stroke>().apply { gone.forEach { put(it.nodes, it) } }
            val after = IdentityHashMap<List<Node>, Stroke>().apply { come.forEach { put(it.nodes, it) } }
            fun Stroke.differsOnlyInCuts(o: Stroke?) = o != null && o.nib == nib && o.color == color
            return Change(emptyList(), buildList {
                for (s in gone) if (!s.differsOnlyInCuts(after[s.nodes])) add(s.box)
                for (s in come) {
                    val o = before[s.nodes]
                    if (!s.differsOnlyInCuts(o)) add(s.box)
                    else (s.cuts.filter { c -> o!!.cuts.none { it === c } } + o!!.cuts.filter { c -> s.cuts.none { it === c } }).forEach { add(it.box) }
                }
            })
        }
    }
}

/** Undo and redo. Old versions share almost everything with new ones, so keeping them costs little. */
class History(start: Art) {
    var art = start
        private set
    private val past = ArrayDeque<Art>()
    private val future = ArrayDeque<Art>()
    private var lastKey: Any? = null

    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    /** Records an edit. Consecutive edits with the same [key], such as one slider drag, undo as one. */
    fun edit(next: Art, key: Any? = null) {
        if (next === art) return
        if (key == null || key != lastKey) {
            past.addLast(art)
            if (past.size > LIMIT) past.removeFirst()
        }
        lastKey = key
        future.clear()
        art = next
    }

    /** Ends a run of same-key edits, so the next one undoes on its own. */
    fun seal() { lastKey = null }

    /** Choosing a layer is not an edit, so it is not something to undo. */
    fun activate(id: Int) { art = art.copy(activeId = id) }

    /** Guides help with writing but are not part of the work, so undo leaves them as they are. */
    fun guide(g: Guides) { art = art.copy(guides = g) }

    fun undo() { if (canUndo) { future.addLast(art); art = past.removeLast().copy(guides = art.guides); lastKey = null } }

    fun redo() { if (canRedo) { past.addLast(art); art = future.removeLast().copy(guides = art.guides); lastKey = null } }

    private companion object { const val LIMIT = 300 }
}

/** Where the page sits on screen: turned, scaled, then moved. Also used for moving ink about on the page. */
data class Viewport(val scale: Float = 1f, val turn: Float = 0f, val x: Float = 0f, val y: Float = 0f) {
    private val c get() = kotlin.math.cos(turn) * scale
    private val s get() = kotlin.math.sin(turn) * scale

    /** True when page pixels fall exactly on screen pixels. */
    val isPlain get() = scale == 1f && turn == 0f && x == kotlin.math.round(x) && y == kotlin.math.round(y)

    fun toScreenX(px: Float, py: Float) = c * px - s * py + x
    fun toScreenY(px: Float, py: Float) = s * px + c * py + y

    fun toPageX(sx: Float, sy: Float) = (c * (sx - x) + s * (sy - y)) / (scale * scale)
    fun toPageY(sx: Float, sy: Float) = (-s * (sx - x) + c * (sy - y)) / (scale * scale)

    fun toPage(p: PenSample) = p.copy(x = toPageX(p.x, p.y), y = toPageY(p.x, p.y), orientation = p.orientation - turn)

    fun toPage(b: Box) = bound(b, ::toPageX, ::toPageY)
    fun toScreen(b: Box) = bound(b, ::toScreenX, ::toScreenY)

    private inline fun bound(b: Box, fx: (Float, Float) -> Float, fy: (Float, Float) -> Float): Box {
        val xs = floatArrayOf(fx(b.l, b.t), fx(b.r, b.t), fx(b.l, b.b), fx(b.r, b.b))
        val ys = floatArrayOf(fy(b.l, b.t), fy(b.r, b.t), fy(b.l, b.b), fy(b.r, b.b))
        return Box(xs.min(), ys.min(), xs.max(), ys.max())
    }

    /** Scales by [zoom] and turns by [by] around a screen point, then moves by (dx, dy). */
    fun moved(cx: Float, cy: Float, zoom: Float, by: Float, dx: Float, dy: Float): Viewport {
        val px = toPageX(cx, cy); val py = toPageY(cx, cy)
        val n = copy(scale = (scale * zoom).coerceIn(MIN, MAX), turn = turn + by)
        return n.copy(x = cx + dx - (n.toScreenX(px, py) - n.x), y = cy + dy - (n.toScreenY(px, py) - n.y))
    }

    companion object {
        const val MIN = 0.15f
        const val MAX = 12f

        /** Scales by [scale] and turns by [turn] around (cx, cy). */
        fun around(cx: Float, cy: Float, scale: Float, turn: Float) =
            Viewport(scale, turn).let { it.copy(x = cx - it.toScreenX(cx, cy), y = cy - it.toScreenY(cx, cy)) }

        /** The whole page in view. One shaped like the screen fills it; others stay clear of the [bar] at the bottom. */
        fun fit(w: Int, h: Int, sw: Int, screenHeight: Int, bar: Int = 0): Viewport {
            if (w == sw && h == screenHeight) return Viewport()
            val sh = screenHeight - bar
            val s = minOf(sw / w.toFloat(), sh / h.toFloat()) * 0.95f
            return Viewport(s, 0f, (sw - w * s) / 2, (sh - h * s) / 2)
        }
    }
}
