package app.qalam.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Practising: a faded, locked layer to follow and an empty one above it to write on. Told apart by
 * the name of the upper one, so it lasts as long as the page does without anything else to store.
 */
class Practice(val model: Layer, val tries: Layer)

private const val PRACTICE = "Practice"

val Art.practice: Practice?
    get() {
        val at = layers.indexOfFirst { it.name == PRACTICE }
        val under = layers.getOrNull(at - 1) ?: return null
        return Practice(under, layers[at]).takeIf { under.locked && under.strokes.isNotEmpty() }
    }

/** Fades [l] and puts a clean layer over it to write on. */
fun Art.practising(l: Layer): Art {
    if (practice != null || l.strokes.isEmpty() || layers.size >= Art.MAX_LAYERS) return this
    val id = layers.maxOf { it.id } + 1
    val at = layers.indexOf(l)
    return copy(
        layers = layers.take(at) + l.copy(opacity = 0.2f, locked = true, visible = true) + Layer(id, PRACTICE) + layers.drop(at + 1),
        activeId = id,
    )
}

/** Takes the attempts away and gives the model its full ink back. */
fun Art.donePractising(): Art {
    val p = practice ?: return this
    return copy(layers = (layers - p.tries).map { if (it.id == p.model.id) it.copy(opacity = 1f, locked = false) else it }, activeId = p.model.id)
}

/**
 * How well an attempt fits its model. [missed] is the share of the model left uncovered and [stray]
 * the share of the attempt that lies outside it, both beyond a small allowance.
 */
class Fit(val missed: Float, val stray: Float, val picture: Bitmap?) {
    val percent get() = (100 * (1 - (missed + stray) / 2)).roundToInt().coerceIn(0, 100)

    companion object {
        /** Slow; run it off the main thread. Null until something has been written. */
        fun of(p: Practice): Fit? {
            if (p.tries.strokes.isEmpty()) return null
            val all = p.model.strokes + p.tries.strokes
            val b = all.map { it.box }.reduce { a, o -> Box(minOf(a.l, o.l), minOf(a.t, o.t), maxOf(a.r, o.r), maxOf(a.b, o.b)) }.grow(20f)
            val scale = minOf(1000 / maxOf(b.r - b.l, b.b - b.t), 2f)
            val w = ceil((b.r - b.l) * scale).toInt(); val h = ceil((b.b - b.t) * scale).toInt()
            fun ink(l: Layer): BooleanArray {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                Canvas(bmp).apply {
                    scale(scale, scale)
                    translate(-b.l, -b.t)
                    l.strokes.forEach { drawStroke(it, EVERYWHERE) }
                }
                val px = IntArray(w * h).also { bmp.getPixels(it, 0, w, 0, 0, w, h) }
                bmp.recycle()
                return BooleanArray(px.size) { px[it] ushr 24 > 127 }
            }
            val model = ink(p.model); val tries = ink(p.tries)
            // An eighth of the nib either way still counts as on the line.
            val nib = p.model.strokes.map { it.nib.widthPx }.sorted().let { it[it.size / 2] }
            val slack = (nib * scale / 8).coerceAtLeast(2f)
            val near = compare(model, tries, w, h, slack)
            val px = IntArray(w * h) { i ->
                when {
                    near.missed[i] -> MISSED
                    near.stray[i] -> STRAY
                    tries[i] -> GOOD
                    model[i] -> FAINT
                    else -> 0
                }
            }
            return Fit(near.missedShare, near.strayShare, Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888))
        }

        class Compared(val missed: BooleanArray, val stray: BooleanArray, val missedShare: Float, val strayShare: Float)

        fun compare(model: BooleanArray, tries: BooleanArray, w: Int, h: Int, slack: Float): Compared {
            val toModel = distance(model, w, h); val toTries = distance(tries, w, h)
            val missed = BooleanArray(w * h) { model[it] && toTries[it] > slack }
            val stray = BooleanArray(w * h) { tries[it] && toModel[it] > slack }
            fun share(part: BooleanArray, of: BooleanArray) = part.count { it } / of.count { it }.coerceAtLeast(1).toFloat()
            return Compared(missed, stray, share(missed, model), share(stray, tries))
        }

        /** Roughly how far each pixel is from the nearest one that is set: one pass down, one back up. */
        private fun distance(on: BooleanArray, w: Int, h: Int): FloatArray {
            val d = FloatArray(w * h) { if (on[it]) 0f else 1e6f }
            fun look(i: Int, x: Int, y: Int, dx: Int, dy: Int, far: Float) {
                if (x + dx in 0 until w && y + dy in 0 until h) d[i] = minOf(d[i], d[i + dx + dy * w] + far)
            }
            for (y in 0 until h) for (x in 0 until w) (x + y * w).let { look(it, x, y, -1, 0, 1f); look(it, x, y, 0, -1, 1f); look(it, x, y, -1, -1, 1.41f); look(it, x, y, 1, -1, 1.41f) }
            for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) (x + y * w).let { look(it, x, y, 1, 0, 1f); look(it, x, y, 0, 1, 1f); look(it, x, y, 1, 1, 1.41f); look(it, x, y, -1, 1, 1.41f) }
            return d
        }

        const val MISSED = 0xFF6FA8FF.toInt()
        const val STRAY = 0xFFFF7A59.toInt()
        const val GOOD = 0xFFF1ECFF.toInt()
        const val FAINT = 0xFF8F86AD.toInt()
    }
}
