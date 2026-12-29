package app.qalam.ink

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Small notches where the pen lands and lifts are filled; letters keep their shape. */
class BlendTest {
    private val nib = Nib(NibMode.Pressure, 60f, 62f, 0.10f, 0.18f)
    private val a = (62 * PI / 180).toFloat()

    /** Lands wide open, narrows at once, then goes down like an alif. */
    private val landing = List(60) { i -> Node(200f + 6 * (i / 8f).coerceAtMost(1f), 200f + 5 * (i - 6).coerceAtLeast(0), if (i < 8) 60f - 4 * i else 28f, a) }

    /** Slides along the nib's own edge at the end of a dot, leaving a step. */
    private val lifting = List(12) { Node(400f + 3 * it, 200f + 2 * it, 60f, a) } +
        List(14) { Node(433f - 3.2f * it, 222f + 6 * it, (60f - 5 * it).coerceAtLeast(3f), a) }

    /** A deep bowl, as in nun, and a sharp tooth, as in sin. */
    private val bowl = List(80) { i -> (i / 79f * PI.toFloat()).let { Node(750f + 130 * cos(it), 200f + 130 * sin(it), 60f, a) } }
    private val tooth = List(30) { Node(1100f - 3 * it, 200f + 5 * it, 60f, a) } + List(30) { Node(1013f - 3 * it, 345f - 5 * it, 60f, a) }

    private fun covers(v: HullList.View, x: Float, y: Float) = (0 until v.count).any { v.items[it]!!.isNear(x, y, 0f) }

    /** Ink the blending added, in square pixels, against the same sweep without it. */
    private fun added(nodes: List<Node>): Int {
        val v = StrokeBuilder.sweep(nib, nodes)
        val o = plain(nodes)
        var n = 0
        for (y in 100..500 step 2) for (x in 50..1250 step 2) if (covers(v, x.toFloat(), y.toFloat()) && !covers(o, x.toFloat(), y.toFloat())) n += 4
        return n
    }

    /** The prints and moves alone: a double nib without its gap does not blend, so build it from pairs. */
    private fun plain(nodes: List<Node>): HullList.View {
        val out = HullList()
        for (i in 1 until nodes.size) StrokeBuilder.sweep(nib, listOf(nodes[i - 1], nodes[i])).let { v -> for (k in 0 until v.count) out.add(v.items[k]!!) }
        return out.view()
    }

    @Test fun notchesAreFilled() {
        for ((name, nodes) in listOf("landing" to landing, "lifting" to lifting, "bowl" to bowl, "tooth" to tooth)) println("$name +${added(nodes)}")
        File("build/blend.svg").writeText(buildString {
            append("""<svg xmlns="http://www.w3.org/2000/svg" width="1600" height="800" viewBox="50 50 1200 600">""")
            for (n in listOf(landing, lifting, bowl, tooth)) for ((v, dy) in listOf(plain(n) to 0, StrokeBuilder.sweep(nib, n) to 300)) {
                append("""<path transform="translate(0,$dy)" d="""")
                for (i in 0 until v.count) v.items[i]!!.pts.let { p -> append("M"); for (k in p.indices step 2) append("${p[k]} ${p[k + 1]} "); append("z") }
                append("\"/>")
            }
            append("</svg>")
        })
        assertTrue(added(landing) > 60)
        assertTrue(added(lifting) > 60)
        assertTrue(added(bowl) < 60)
        assertTrue(added(tooth) < 60)
    }

    @Test fun stepsAddUpToTheWholeStroke() {
        val (v, down) = StrokeBuilder.sweepInSteps(nib, landing)
        val whole = StrokeBuilder.sweep(nib, landing)
        assertEquals(whole.count, v.count)
        assertEquals(landing.size, down.size)
        assertEquals(v.count, down.last())
        assertTrue(down.toList().zipWithNext().all { (p, q) -> p <= q })
    }
}
