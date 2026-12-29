package app.qalam.ink

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/** One raw reading from the pen. Coordinates are canvas pixels, y pointing down. */
data class PenSample(
    val x: Float,
    val y: Float,
    val pressure: Float,
    val tilt: Float,
    val orientation: Float,
    val timeNanos: Long,
)

enum class NibMode { Classic, Pressure }

/**
 * What decides the angle of the nib's edge.
 * - Locked: always the chosen angle.
 * - Turns: starts each stroke at the chosen angle, then turns as the pen's lean turns.
 * - Follows: lies square to the way the pen leans, like a real flat pen held in the hand.
 */
enum class AngleMode { Locked, Turns, Follows }

/** The outline of the tip that touches the paper. */
enum class NibShape {
    /** A cut reed: a straight edge with four corners. */
    Flat,

    /** A soft oval, like a worn reed or a brush. */
    Oval,

    /** Two edges with a gap between them, drawing a thick and a thin line together. */
    Double,
}

/** How the ink sits on the paper. */
enum class Finish { Solid, Dry, Chalk, Outlined, Hollow, Shadow, Gradient }

/**
 * A nib and everything about how it behaves.
 *
 * @param widthPx length of the cutting edge
 * @param angleDeg angle of the edge above the horizontal. The edge runs from lower left to upper right.
 * @param thicknessRatio edge thickness as a share of the width; sets how thin hairlines get
 * @param cornerCut how much each corner is shaved, as a share of the thickness (0 = razor sharp)
 * @param minWidthRatio width left at zero pressure, Pressure mode only
 * @param firmness exponent of the pressure curve: higher needs a firmer hand to reach full width
 * @param steadiness 0 = raw pen path, 1 = strongest removal of hand tremor
 * @param follow in [AngleMode.Turns], how much of the pen's rotation reaches the nib
 * @param trimDeg in [AngleMode.Follows], a fixed correction added to the pen's own angle
 * @param unit page units per screen pixel; below 1 when writing zoomed in, so detail stays fine
 */
data class Nib(
    val mode: NibMode,
    val widthPx: Float,
    val angleDeg: Float,
    val thicknessRatio: Float = 0.10f,
    val cornerCut: Float = 0.18f,
    val minWidthRatio: Float = 0.04f,
    val firmness: Float = 1.8f,
    val steadiness: Float = 0.5f,
    val follow: Float = 0f,
    val angleMode: AngleMode = AngleMode.Turns,
    val trimDeg: Float = 0f,
    val shape: NibShape = NibShape.Flat,
    val finish: Finish = Finish.Solid,
    val unit: Float = 1f,
) {
    fun widthAt(pressure: Float): Float = when (mode) {
        NibMode.Classic -> widthPx
        NibMode.Pressure ->
            widthPx * (minWidthRatio + (1 - minWidthRatio) * pressure.coerceIn(0f, 1f).pow(firmness))
    }
}

/** A convex piece of ink: the area swept by the nib over one tiny straight move. */
class Hull(val pts: FloatArray) {
    val left: Float
    val top: Float
    val right: Float
    val bottom: Float

    init {
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE
        var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for (i in pts.indices step 2) {
            l = min(l, pts[i]); r = max(r, pts[i])
            t = min(t, pts[i + 1]); b = max(b, pts[i + 1])
        }
        left = l; top = t; right = r; bottom = b
    }

    fun intersects(l: Float, t: Float, r: Float, b: Float) = left <= r && right >= l && top <= b && bottom >= t
}

/**
 * Append-only hull storage. The UI thread appends and publishes a [View]; the render thread may
 * read any published view without locks because the entries below its count never change.
 */
class HullList {
    class View(val items: Array<Hull?>, val count: Int)

    private var items = arrayOfNulls<Hull>(256)
    var count = 0
        private set

    fun add(h: Hull) {
        if (count == items.size) items = items.copyOf(count * 2)
        items[count++] = h
    }

    operator fun get(i: Int): Hull = items[i]!!
    fun view() = View(items, count)
}

/**
 * Turns pen samples into ink.
 *
 * Each point is smoothed using the samples both before and after it, which removes tremor without
 * the lag of an ordinary filter. The newest ink has no "after" yet, so it is only provisional: it is
 * always drawn right up to the pen, and settles into place over the next fraction of a second.
 */
class StrokeBuilder(val nib: Nib) {
    val hulls = HullList()
    val raw = ArrayList<PenSample>()

    /** The settled path. Saved with the artwork, so finished work never changes if the engine does. */
    val nodes = ArrayList<Node>()

    private val motion = PenMotion(raw, nib)
    private val sweeper = Sweeper(nib)
    private var settled = 0
    private val ink = sweeper.Chain { hulls.add(it) }

    fun add(s: PenSample) {
        // Readings with a repeated timestamp carry no new motion and would upset the smoothing.
        if (raw.isNotEmpty() && s.timeNanos <= raw.last().timeNanos) return
        raw.add(s)
        while (settled < raw.size && motion.isSettled(settled)) settle(motion.node(settled++))
    }

    private fun settle(n: Node) {
        nodes.add(n)
        ink.to(n)
    }

    /** Ink from the settled part of the stroke to the pen tip and any predicted points beyond it. */
    fun tail(predicted: List<PenSample>): List<Hull> {
        if (raw.isEmpty()) return emptyList()
        val out = ArrayList<Hull>()
        val chain = sweeper.Chain(ink) { out.add(it) }
        for (i in settled until raw.size) chain.to(motion.node(i))
        val tip = motion.node(raw.lastIndex)
        for (s in predicted) {
            chain.to(tip.copy(x = tip.x + s.x - raw.last().x, y = tip.y + s.y - raw.last().y))
        }
        chain.end(lifted = false)
        return out
    }

    /** Settles the rest of the stroke once the pen has left the glass. */
    fun finish() {
        if (raw.isEmpty()) return
        while (settled < raw.size) settle(motion.node(settled++))
        if (nib.mode == NibMode.Pressure) motion.flick()?.let(::settle)
        ink.end()
    }

    companion object {
        /** Rebuilds the ink of a saved stroke from its settled path. */
        fun sweep(nib: Nib, nodes: List<Node>): HullList.View {
            val out = HullList()
            val chain = Sweeper(nib).Chain { out.add(it) }
            nodes.forEach(chain::to)
            chain.end()
            return out.view()
        }

        /** The same ink, and how much of it, in pieces, is down once each node has been passed. */
        fun sweepInSteps(nib: Nib, nodes: List<Node>): Pair<HullList.View, IntArray> {
            val out = HullList()
            val chain = Sweeper(nib).Chain { out.add(it) }
            val downAt = IntArray(nodes.size) { chain.to(nodes[it]); out.count }
            chain.end()
            if (downAt.isNotEmpty()) downAt[downAt.lastIndex] = out.count
            return out.view() to downAt
        }
    }
}

/** Turns a path of nodes into the pieces of ink the nib leaves along it. */
internal class Sweeper(private val nib: Nib) {
    /** One separate contact with the paper. A dry nib touches with many thin ones. */
    private class Tine(val outline: FloatArray, val seed: Int)

    private val tines: List<Tine> = when {
        nib.finish == Finish.Dry -> dryTines()
        nib.shape == NibShape.Double -> listOf(Tine(flat(-0.5f, 0.10f), 0), Tine(flat(0.30f, 0.5f), 1))
        nib.shape == NibShape.Oval -> listOf(Tine(oval(), 0))
        else -> listOf(Tine(flat(-0.5f, 0.5f), 0))
    }
    private val dry = nib.finish == Finish.Dry
    private val minStep = if (dry) max(0.35f * nib.unit, nib.widthPx * 0.05f) else 0.35f * nib.unit

    /** Only a straight edge has corners that leave notches behind. */
    private val blends = !dry && nib.shape == NibShape.Flat && nib.thicknessRatio < 0.5f

    /**
     * Follows one end of the nib's edge and fills the small notches it leaves, as wet ink would. They
     * appear where the pen lands or lifts: the corner of a wide open nib marks the paper, and then
     * the stroke narrows or slides away from it. Real turns and open curves are left as they are.
     */
    private inner class Heel(val side: Float, from: Heel? = null) {
        /** x, y, width and distance along the way, then the two corners of this end of the nib. */
        private var trail: ArrayList<FloatArray> = from?.let { ArrayList(it.trail) } ?: ArrayList()

        fun to(n: Node, emit: (Hull) -> Unit) {
            val s = scaleOf(n)
            val c = cos(n.angle) * s; val d = sin(n.angle) * s
            val x = n.x + side * c; val y = n.y - side * d
            val last = trail.lastOrNull()
            val step = if (last == null) 0f else hypot(x - last[0], y - last[1])
            if (last != null && step < max(nib.widthPx * 0.02f, 0.5f * nib.unit)) return
            val ht = nib.thicknessRatio / 2
            val now = floatArrayOf(x, y, s, (last?.get(3) ?: 0f) + step, x + ht * d, y + ht * c, x - ht * d, y - ht * c)
            trail.add(now)
            var from = 0
            while (now[3] - trail[from][3] > nib.widthPx * 1.6f) from++
            if (from > 0) trail = ArrayList(trail.subList(from, trail.size))
            // Only a notch left by the landing itself. Later ones may be teeth of letters.
            var i = 0
            while (i < trail.size - 2 && trail[i][3] < 0.2f * nib.widthPx) if (isNotch(i++, trail.lastIndex)) return fill(i - 1, trail.lastIndex, emit)
        }

        /** The pen has lifted: fills the step where a wide stroke suddenly thins out into its tail. */
        fun end(emit: (Hull) -> Unit) {
            for (j in 2 until trail.size) {
                val i = (0..j - 2).firstOrNull { trail[j][2] < 0.65f * trail[it][2] && isNotch(it, j) } ?: continue
                fill(i, j, emit)
            }
        }

        private fun fill(i: Int, j: Int, emit: (Hull) -> Unit) =
            emit(Hull(convexHull(FloatArray((j - i + 1) * 4) { trail[i + it / 4][4 + it % 4] })))

        /** Whether the way from point [i] to point [j] doubles back on itself, but only a little. */
        private fun isNotch(i: Int, j: Int): Boolean {
            val a = trail[i]; val b = trail[j]
            val dx = b[0] - a[0]; val dy = b[1] - a[1]
            val chord = hypot(dx, dy)
            var wide = 0f
            for (k in i..j) wide = max(wide, trail[k][2])
            if (chord < 0.5f * nib.unit || chord > 0.9f * wide || b[3] - a[3] < 1.15f * chord) return false
            for (k in i + 1 until j) {
                val p = trail[k]
                if (abs((p[0] - a[0]) * dy - (p[1] - a[1]) * dx) / chord > 0.2f * wide) return false
                val along = ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / chord
                if (along < -0.2f * wide || along > chord + 0.2f * wide) return false
            }
            return true
        }
    }

    /** Joins nodes with quadratic curves through their midpoints and sweeps the nib along them. */
    inner class Chain(from: Chain? = null, private val emit: (Hull) -> Unit) {
        private var prev: Node? = from?.prev
        private var last: Node? = from?.last

        /** Distance written so far, in nib widths. Decides where a dry nib runs out of ink. */
        private var run: Float = from?.run ?: 0f

        private val heels: List<Heel> = when {
            !blends -> emptyList()
            from == null -> listOf(Heel(-0.5f), Heel(0.5f))
            else -> from.heels.map { Heel(it.side, it) }
        }

        private fun lay(a: Node, b: Node) {
            sweep(a, b, run, emit)
            for (h in heels) h.to(b, emit)
        }

        fun to(node: Node) {
            val l = last
            if (l == null) {
                lay(node, node)
                last = node
                return
            }
            // The nib looks the same after half a turn, so take whichever reading needs less turning.
            // The double nib does not, so it keeps its angle as given.
            val n = if (nib.shape == NibShape.Double) node else node.copy(angle = l.angle + halfTurnWrap(node.angle - l.angle))
            // A still pen adds nothing unless the nib is changing, e.g. pressing harder on the spot.
            if (hypot(n.x - l.x, n.y - l.y) < minStep && abs(n.w - l.w) < 0.25f * nib.unit + minStep * 0.1f && abs(n.angle - l.angle) < 0.01f) return
            curve(prev?.let { mid(it, l) } ?: l, l, mid(l, n))
            prev = l
            last = n
        }

        /** [lifted] is false while the pen is still down and the stroke may go on. */
        fun end(lifted: Boolean = true) {
            val l = last ?: return
            lay(prev?.let { mid(it, l) } ?: l, l)
            if (lifted) for (h in heels) h.end(emit)
        }

        private fun curve(a: Node, c: Node, b: Node) {
            // Enough straight pieces to stay within 0.1 px of the true curve and turn smoothly.
            val bend = sqrt(hypot(a.x - 2 * c.x + b.x, a.y - 2 * c.y + b.y) / (0.4f * nib.unit))
            val turn = abs(b.angle - a.angle) * max(a.w, b.w) / (2f * nib.unit)
            val n = ceil(max(bend, turn)).toInt().coerceIn(1, if (dry) 6 else 64)
            var from = a
            for (i in 1..n) {
                val t = i / n.toFloat()
                val u = 1 - t
                fun q(f: (Node) -> Float) = u * u * f(a) + 2 * u * t * f(c) + t * t * f(b)
                val to = Node(q(Node::x), q(Node::y), q(Node::w), q(Node::angle))
                run += hypot(to.x - from.x, to.y - from.y) / nib.widthPx
                lay(from, to)
                from = to
            }
        }
    }

    private fun mid(a: Node, b: Node) =
        Node((a.x + b.x) / 2, (a.y + b.y) / 2, (a.w + b.w) / 2, (a.angle + b.angle) / 2)

    private inline fun sweep(a: Node, b: Node, run: Float, emit: (Hull) -> Unit) {
        for (t in tines) {
            if (dry && !inked(t.seed, run, a.w / nib.widthPx)) continue
            val pts = FloatArray(t.outline.size * 2)
            place(a, t.outline, pts, 0)
            place(b, t.outline, pts, t.outline.size)
            emit(Hull(convexHull(pts)))
        }
    }

    /** Below about 1 px a stroke would vanish between pixels. */
    private fun scaleOf(n: Node) = max(n.w, 1.2f * nib.unit / nib.thicknessRatio.coerceAtLeast(0.02f) * 0.1f)

    private fun place(n: Node, outline: FloatArray, out: FloatArray, at: Int) {
        val s = scaleOf(n)
        val c = cos(n.angle) * s
        val d = sin(n.angle) * s
        for (i in outline.indices step 2) {
            // Screen y points down, so a positive nib angle turns the edge up to the right.
            out[at + i] = n.x + outline[i] * c + outline[i + 1] * d
            out[at + i + 1] = n.y - outline[i] * d + outline[i + 1] * c
        }
    }

    /**
     * Whether one tine of a dry nib still carries ink here. The nib starts wet, thins out as it
     * travels, and pressing harder squeezes a little more out of it.
     */
    private fun inked(seed: Int, run: Float, open: Float): Boolean {
        val spent = (run / 14f).coerceIn(0f, 1f)
        // Streaks are long and thin: each tine keeps or loses its ink for a good stretch at a time.
        val patchy = 0.75f * noise(seed, run * 0.45f) + 0.25f * noise(seed + 97, run * 1.9f)
        return patchy > 0.20f + 0.38f * spent - 0.12f * open
    }

    private fun noise(seed: Int, x: Float): Float {
        val i = floor(x).toInt()
        val t = x - i
        val e = t * t * (3 - 2 * t)
        return hash(seed, i) * (1 - e) + hash(seed, i + 1) * e
    }

    private fun hash(a: Int, b: Int): Float {
        var h = a * 374761393 + b * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        return ((h xor (h ushr 16)) and 0xffff) / 65535f
    }

    /** Part of the straight edge, from [l] to [r] along a nib of width 1. */
    private fun flat(l: Float, r: Float): FloatArray {
        val ht = nib.thicknessRatio / 2
        val c = min(nib.thicknessRatio * nib.cornerCut.coerceIn(0f, 0.5f), (r - l) * 0.45f)
        return floatArrayOf(l + c, -ht, r - c, -ht, r, -ht + c, r, ht - c, r - c, ht, l + c, ht, l, ht - c, l, -ht + c)
    }

    private fun oval() = FloatArray(32) { i ->
        val a = (i / 2) * PI.toFloat() / 8
        if (i % 2 == 0) cos(a) * 0.5f else sin(a) * nib.thicknessRatio / 2
    }

    private fun dryTines(): List<Tine> {
        val n = 18
        return List(n) { i ->
            val centre = -0.5f + (i + 0.5f + (hash(i, 5) - 0.5f) * 0.5f) / n
            val half = (0.42f + 0.30f * hash(i, 9)) / n
            // An oval nib is shorter towards its ends.
            val round = if (nib.shape == NibShape.Oval) sqrt(max(0.05f, 1 - 4 * centre * centre)) else 1f
            val ht = min(nib.thicknessRatio, 0.10f) / 2 * round
            val l = max(-0.5f, centre - half)
            val r = min(0.5f, centre + half)
            Tine(floatArrayOf(l, -ht, r, -ht, r, ht, l, ht), i + 1)
        }
    }
}

/** Where the nib is, how wide it is open, and the angle of its edge in radians. */
data class Node(val x: Float, val y: Float, val w: Float, val angle: Float)

/** The same nib position expressed as the smallest turn, between minus and plus a quarter turn. */
internal fun halfTurnWrap(a: Float): Float {
    val half = PI.toFloat()
    return a - half * round(a / half)
}

/** Works out the intended movement of the hand from shaky samples. */
internal class PenMotion(private val raw: List<PenSample>, private val nib: Nib) {
    private val steady = nib.steadiness.coerceIn(0f, 1f)

    // Hand tremor sits around 8 to 12 Hz while letterforms move at a few Hz. A quadratic fit over
    // about 55 ms either side removes nearly all of the former and leaves the latter alone.
    private val pathSpan = 0.110f * steady
    private val lightSpan = 0.012f
    private val pressSpan = 0.012f + 0.066f * steady
    private val leanSpan = 0.070f
    private val usesLean = nib.angleMode == AngleMode.Follows || (nib.angleMode == AngleMode.Turns && nib.follow > 0f)

    /** Smoothing may never pull ink further than this from where the pen really went. */
    private val leash = (nib.widthPx * 0.12f).coerceIn(4f * nib.unit, 12f * nib.unit)

    private val settleNanos = (REACH * maxOf(pathSpan, pressSpan, if (usesLean) leanSpan else 0f) * 1e9f).toLong()

    private var startLean: FloatArray? = null

    fun isSettled(i: Int) = raw.last().timeNanos - raw[i].timeNanos >= settleNanos

    fun node(i: Int): Node {
        var x = raw[i].x
        var y = raw[i].y
        if (steady > 0f) {
            fit(i, lightSpan, 1, { it.x }, { it.y })
            val lx = fitA
            val ly = fitB
            fit(i, pathSpan, 2, { it.x }, { it.y })
            val dx = fitA - lx
            val dy = fitB - ly
            // Small corrections pass in full; larger ones mean the hand really turned, so they are held back.
            val r = hypot(dx, dy) / leash
            val k = 1f / sqrt(sqrt(1f + r * r * r * r))
            x = lx + dx * k
            y = ly + dy * k
        }
        var p = 0f
        if (nib.mode == NibMode.Pressure) {
            fit(i, pressSpan, 1, { it.pressure }, { 0f })
            p = fitA
        }
        return Node(x, y, nib.widthAt(p), nib.angleDeg * RAD + if (usesLean) turn(i) else 0f)
    }

    /** How far lean moves the nib from its chosen angle. An upright pen has no clear lean, so it fades out there. */
    private fun turn(i: Int): Float {
        val now = lean(i)
        if (nib.angleMode == AngleMode.Follows) {
            // Lean direction is clockwise from straight up; the edge lies across it.
            val across = PI.toFloat() - atan2(now[1], now[0]) + nib.trimDeg * RAD
            return trust(now) * halfTurnWrap(across - nib.angleDeg * RAD)
        }
        val start = startLean ?: lean(0).also { if (isSettled(0)) startLean = it }
        val trust = trust(now) * trust(start)
        if (trust == 0f) return 0f
        // Lean direction is measured clockwise and the nib angle anticlockwise.
        val turned = atan2(start[0] * now[1] - start[1] * now[0], start[0] * now[0] + start[1] * now[1])
        return -MAX_TURN * tanh(turned * nib.follow * trust / MAX_TURN)
    }

    /** Lean as a flat vector, which stays well behaved when the pen passes through upright. */
    private fun lean(i: Int): FloatArray {
        fit(i, leanSpan, 1, { sin(it.tilt) * cos(it.orientation) }, { sin(it.tilt) * sin(it.orientation) })
        return floatArrayOf(fitA, fitB)
    }

    private fun trust(v: FloatArray): Float {
        val t = ((hypot(v[0], v[1]) - 0.15f) / 0.25f).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    /**
     * Where the ink runs out when the pen lifts off while still moving. Null if it stopped first or
     * was still pressing, as at the end of a dot, where the full nib edge should show.
     */
    fun flick(): Node? {
        val n = raw.lastIndex
        var j = n
        while (j > 0 && raw[n].timeNanos - raw[j].timeNanos < 25_000_000) j--
        if (j == n) return null
        val a = node(j)
        val b = node(n)
        if (raw[n].pressure > 0.4f * raw.maxOf { it.pressure }) return null
        val dt = (raw[n].timeNanos - raw[j].timeNanos) / 1e9f
        val vx = (b.x - a.x) / dt
        val vy = (b.y - a.y) / dt
        val speed = hypot(vx, vy)
        if (speed < 300f * nib.unit) return null
        val reach = min(speed * 0.02f, b.w * 0.6f)
        return Node(b.x + vx / speed * reach, b.y + vy / speed * reach, 0f, b.angle)
    }

    private var fitA = 0f
    private var fitB = 0f

    /**
     * Fits a weighted polynomial ([order] 1 or 2) through the neighbours of sample [i] for two values
     * at once, and leaves their smoothed values at that sample in [fitA] and [fitB]. Near the ends of
     * the stroke the fit becomes one-sided by itself.
     */
    private inline fun fit(i: Int, span: Float, order: Int, a: (PenSample) -> Float, b: (PenSample) -> Float) {
        val t0 = raw[i].timeNanos
        val a0 = a(raw[i])
        val b0 = b(raw[i])
        var s0 = 0.0; var s1 = 0.0; var s2 = 0.0; var s3 = 0.0; var s4 = 0.0
        var p0 = 0.0; var p1 = 0.0; var p2 = 0.0
        var q0 = 0.0; var q1 = 0.0; var q2 = 0.0
        val limit = (span * REACH * 1e9f).toLong()
        var k = i
        while (k > 0 && t0 - raw[k - 1].timeNanos <= limit) k--
        while (k < raw.size) {
            val s = raw[k++]
            val dt = s.timeNanos - t0
            if (dt > limit) break
            val u = dt / 1e9 / span
            val w = exp(-u * u / 2)
            val wu = w * u
            val wuu = wu * u
            val va = a(s) - a0
            val vb = b(s) - b0
            s0 += w; s1 += wu; s2 += wuu; s3 += wuu * u; s4 += wuu * u * u
            p0 += w * va; p1 += wu * va; p2 += wuu * va
            q0 += w * vb; q1 += wu * vb; q2 += wuu * vb
        }
        // A trace of damping keeps very short strokes, with only a sample or two, solvable.
        s2 += 1e-4 * s0
        // First row of the inverse of the fit's normal equations.
        val c0: Double; val c1: Double; val c2: Double
        if (order == 1) {
            val det = s0 * s2 - s1 * s1
            c0 = s2 / det; c1 = -s1 / det; c2 = 0.0
        } else {
            s4 += (1e-3 + stiffness()) * s0
            val m0 = s2 * s4 - s3 * s3
            val m1 = s3 * s2 - s1 * s4
            val m2 = s1 * s3 - s2 * s2
            val det = s0 * m0 + s1 * m1 + s2 * m2
            c0 = m0 / det; c1 = m1 / det; c2 = m2 / det
        }
        fitA = (a0 + c0 * p0 + c1 * p1 + c2 * p2).toFloat()
        fitB = (b0 + c0 * q0 + c1 * q1 + c2 * q2).toFloat()
    }

    /**
     * A dot lasts about as long as a single tremble, so tremor and intent look alike. Strokes that
     * short are treated as nearly straight pulls; the restraint is gone by 0.4 seconds.
     */
    private fun stiffness(): Float {
        val seconds = (raw.last().timeNanos - raw[0].timeNanos) / 1e9f
        return 4f * (1f - ((seconds - 0.2f) / 0.2f).coerceIn(0f, 1f))
    }

    private companion object {
        const val REACH = 2.6f
        const val RAD = (PI / 180).toFloat()
        const val MAX_TURN = 0.8f
    }
}

/** Andrew's monotone chain. Every hull comes out with the same winding, so a non-zero fill merges them. */
internal fun convexHull(p: FloatArray): FloatArray {
    val n = p.size / 2
    // Insertion sort by x then y: only 16 points, and this runs thousands of times a second.
    val idx = IntArray(n) { it }
    for (i in 1 until n) {
        val v = idx[i]
        var j = i - 1
        while (j >= 0 && (p[2 * idx[j]] > p[2 * v] || (p[2 * idx[j]] == p[2 * v] && p[2 * idx[j] + 1] > p[2 * v + 1]))) {
            idx[j + 1] = idx[j]
            j--
        }
        idx[j + 1] = v
    }
    val h = IntArray(2 * n + 1)
    var k = 0
    fun cross(o: Int, a: Int, b: Int): Double {
        val ox = p[2 * o].toDouble(); val oy = p[2 * o + 1].toDouble()
        return (p[2 * a] - ox) * (p[2 * b + 1] - oy) - (p[2 * a + 1] - oy) * (p[2 * b] - ox)
    }
    for (i in idx) {
        while (k >= 2 && cross(h[k - 2], h[k - 1], i) <= 0) k--
        h[k++] = i
    }
    val lower = k + 1
    for (j in n - 2 downTo 0) {
        val i = idx[j]
        while (k >= lower && cross(h[k - 2], h[k - 1], i) <= 0) k--
        h[k++] = i
    }
    val m = max(k - 1, 1)
    return FloatArray(m * 2) { p[2 * h[it / 2] + it % 2] }
}
