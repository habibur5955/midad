package app.qalam.ink

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

/** The same stroke along another path. Its nib is not scaled, only [nib] itself says how it is held. */
private fun Stroke.along(nib: Nib, node: (Node) -> Node, sample: (PenSample) -> PenSample, cut: (Nib) -> Nib = { it }) =
    Stroke(nib, color, raw.map(sample), nodes.map(node), cuts.map { Cut(cut(it.nib), it.nodes.map(node)) })

/** This stroke seen in a mirror standing along the upright axis of [f]. */
fun Stroke.mirrored(f: Frame): Stroke {
    val c = cos(f.turn); val s = sin(f.turn)
    fun off(x: Float, y: Float) = 2 * ((x - f.x) * c + (y - f.y) * s)
    // Nib angles run anticlockwise on a page whose y points down.
    fun held(n: Nib) = n.copy(angleDeg = (-n.angleDeg - 180 - 2 * f.turn * 180 / PI.toFloat()).let { it - 360 * kotlin.math.round(it / 360) })
    return along(
        held(nib),
        { n -> off(n.x, n.y).let { Node(n.x - it * c, n.y - it * s, n.w, -n.angle - PI.toFloat() - 2 * f.turn) } },
        { p -> off(p.x, p.y).let { p.copy(x = p.x - it * c, y = p.y - it * s, orientation = 2 * f.turn - p.orientation) } },
        ::held,
    )
}

/**
 * Kashida: draws writing out along the line without making the pen any wider. The length goes where
 * the strokes run flat, so uprights, bowls and dots keep their shapes. Works along the frame's own
 * width, by [factor], keeping the edge opposite [side] (1 for the right, -1 for the left) in place.
 */
fun stretched(strokes: List<Stroke>, f: Frame, factor: Float, side: Int): Pair<List<Stroke>, Frame> {
    val c = cos(f.turn); val s = sin(f.turn)
    fun u(x: Float, y: Float) = (x - f.x) * c + (y - f.y) * s
    fun v(x: Float, y: Float) = (y - f.y) * c - (x - f.x) * s
    val width = 2 * f.hw
    val bin = width / BINS
    fun binOf(u: Float) = ((u + f.hw) / bin).toInt().coerceIn(0, BINS - 1)

    // Dots and marks are too small to be drawn out; they only move along.
    val small = strokes.map { k ->
        k.nodes.isEmpty() || k.nodes.maxOf { u(it.x, it.y) } - k.nodes.minOf { u(it.x, it.y) } < 1.5f * k.nib.widthPx
    }
    // Only the space the writing takes up can give; a gap inside it gives less than a flat stroke.
    val ends = strokes.flatMap { k -> listOf(k.nodes.minOfOrNull { u(it.x, it.y) }, k.nodes.maxOfOrNull { u(it.x, it.y) }).filterNotNull() }
    val inked = if (ends.isEmpty()) 0 until BINS else binOf(ends.min())..binOf(ends.max())
    val flattest = arrayOfNulls<Float>(BINS)
    strokes.forEachIndexed { i, k ->
        if (small[i]) return@forEachIndexed
        // Direction is taken over a little distance, as single readings are too close together to tell.
        var from = k.nodes[0]
        for (n in k.nodes) {
            val du = u(n.x, n.y) - u(from.x, from.y); val dv = v(n.x, n.y) - v(from.x, from.y)
            val d = hypot(du, dv)
            if (d < 0.15f * k.nib.widthPx) continue
            val flat = (abs(du) / d).pow(8)
            val a = binOf(u(from.x, from.y)); val b = binOf(u(n.x, n.y))
            for (j in minOf(a, b)..maxOf(a, b)) flattest[j] = minOf(flattest[j] ?: 1f, flat)
            from = n
        }
    }
    // Eased from column to column, so nothing bends abruptly.
    var give = FloatArray(BINS) { if (it !in inked) 0f else flattest[it] ?: 0.25f }
    repeat(2) { give = FloatArray(BINS) { j -> (-3..3).sumOf { give[(j + it).coerceIn(0, BINS - 1)].toDouble() }.toFloat() / 7 } }
    var k = (factor - 1) * BINS / give.sum()
    if (give.sum() < BINS * 0.06f || k * give.max() < -0.75f) {
        for (j in 0 until BINS) give[j] = if (j in inked) 1f else 0f
        k = ((factor - 1) * BINS / give.sum()).coerceAtLeast(-0.9f)
    }
    val edge = FloatArray(BINS + 1)
    for (j in 0 until BINS) edge[j + 1] = edge[j] + bin * (1 + k * give[j])
    val by = edge[BINS] / width
    val shift = if (side > 0) -f.hw else f.hw - edge[BINS]
    fun drawn(u: Float): Float {
        val at = (u + f.hw) / bin
        val j = at.toInt().coerceIn(0, BINS - 1)
        return shift + edge[j] + (at - j) * (edge[j + 1] - edge[j])
    }

    val made = strokes.mapIndexed { i, st ->
        if (small[i]) {
            val b = st.box
            val mid = u((b.l + b.r) / 2, (b.t + b.b) / 2)
            val d = drawn(mid) - mid
            st.moved(Viewport(x = d * c, y = d * s))
        } else {
            fun d(x: Float, y: Float) = u(x, y).let { drawn(it) - it }
            st.along(
                st.nib,
                { n -> d(n.x, n.y).let { n.copy(x = n.x + it * c, y = n.y + it * s) } },
                { p -> d(p.x, p.y).let { p.copy(x = p.x + it * c, y = p.y + it * s) } },
            )
        }
    }
    val move = side * f.hw * (by - 1)
    return made to f.copy(x = f.x + move * c, y = f.y + move * s, hw = f.hw * by)
}

private const val BINS = 160
