package app.qalam.ink

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

class ReshapeTest {
    private val nib = Nib(NibMode.Classic, 30f, 55f)

    private fun path(vararg p: Pair<Float, Float>, nib: Nib = this.nib): Stroke {
        val b = StrokeBuilder(nib)
        var t = 0L
        for ((a, c) in p.toList().zipWithNext()) for (i in 0..40) {
            t += 4_000_000
            b.add(PenSample(a.first + (c.first - a.first) * i / 40, a.second + (c.second - a.second) * i / 40, 0.6f, 0.5f, 1f, t))
        }
        b.finish()
        return Stroke(nib, 1, b.raw, b.nodes)
    }

    /** Down, along the line, and up again, like a tooth, a kashida and another tooth. */
    private val word = path(800f to 200f, 780f to 400f, 420f to 410f, 400f to 200f)
    private val dot = path(600f to 480f, 612f to 500f)

    private fun span(s: Stroke) = s.nodes.maxOf { it.x } - s.nodes.minOf { it.x }

    @Test fun mirroringTwiceChangesNothing() {
        for (shape in listOf(NibShape.Flat, NibShape.Double)) for (turn in listOf(0f, 0.7f)) {
            val s = path(800f to 200f, 700f to 400f, nib = nib.copy(shape = shape))
            val f = Frame(600f, 300f, 300f, 200f, turn)
            val back = s.mirrored(f).mirrored(f)
            assertEquals(s.hulls.count, back.hulls.count)
            for (i in 0 until s.hulls.count) {
                val p = s.hulls.items[i]!!; val q = back.hulls.items[i]!!
                assertEquals(p.left, q.left, 0.1f); assertEquals(p.bottom, q.bottom, 0.1f)
            }
            // The orientation is an angle, so it may come back a full turn away.
            val d = (s.raw[5].orientation - back.raw[5].orientation) / (2 * PI.toFloat())
            assertEquals(kotlin.math.round(d), d, 1e-3f)
        }
    }

    @Test fun mirrorImageIsExact() {
        val s = path(800f to 200f, 700f to 400f, nib = nib.copy(shape = NibShape.Double))
        val m = s.mirrored(Frame(600f, 300f, 300f, 200f))
        assertEquals(1200 - s.box.l, m.box.r, 0.1f)
        assertEquals(s.box.t, m.box.t, 0.1f)
        for (i in 0 until s.hulls.count) assertEquals(1200 - s.hulls.items[i]!!.left, m.hulls.items[i]!!.right, 0.1f)
    }

    @Test fun kashidaTakesTheLengthAndTeethKeepTheirShape() {
        val f = Frame.around(listOf(word, dot), 10f)
        val (made, frame) = stretched(listOf(word, dot), f, 1.5f, -1)
        assertEquals(f.hw * 1.5f, frame.hw, 0.01f)
        assertEquals(f.x + f.hw, frame.x + frame.hw, 0.01f)
        assertEquals(f.hw, span(made[0]) - span(word), 6f)
        assertEquals("nib", word.nib, made[0].nib)
        fun leg(s: Stroke) = s.nodes.filter { it.y in 210f..380f && it.x > s.nodes.maxOf { n -> n.x } - 60 }.let { l -> l.maxOf { it.x } - l.minOf { it.x } }
        assertEquals("the tooth", leg(word), leg(made[0]), 3f)
        assertEquals("the dot", span(dot), span(made[1]), 0.01f)
        assertTrue(abs(made[1].nodes[0].x - dot.nodes[0].x) > 20)
    }

    @Test fun stretchingAcrossATurnedFrameFollowsIt() {
        val up = word.moved(Viewport.around(600f, 300f, 1f, 1.2f))
        val f = Frame.around(listOf(word), 10f).moved(Viewport.around(600f, 300f, 1f, 1.2f))
        val a = stretched(listOf(up), f, 1.4f, 1).first[0]
        val b = stretched(listOf(word), Frame.around(listOf(word), 10f), 1.4f, 1).first[0].moved(Viewport.around(600f, 300f, 1f, 1.2f))
        a.nodes.zip(b.nodes).forEach { (p, q) -> assertEquals(p.x, q.x, 1f); assertEquals(p.y, q.y, 1f) }
    }

    @Test fun aWordWithoutFlatPartsStillStretches() {
        val v = path(800f to 200f, 600f to 500f, 400f to 200f)
        val f = Frame.around(listOf(v), 10f)
        for (by in listOf(0.5f, 2f)) {
            val made = stretched(listOf(v), f, by, 1).first[0]
            assertEquals(span(v) + (by - 1) * 2 * f.hw, span(made), 5f)
            assertTrue(made.nodes.map { it.x }.zipWithNext().all { (p, q) -> q <= p + 0.01f })
        }
    }

    @Test fun practiceFadesTheModelAndGivesItBack() {
        val art = Art(1000, 800).adding(word)
        val p = art.practising(art.active)
        assertEquals(art.active.strokes, p.practice!!.model.strokes)
        assertEquals(p.practice!!.tries.id, p.activeId)
        val end = p.adding(word).donePractising()
        assertNull(end.practice)
        assertEquals(art.layers, end.layers)
    }

    @Test fun fitCountsWhatIsMissedAndWhatIsStray() {
        val w = 100
        fun bar(from: Int, to: Int, y: Int) = BooleanArray(w * w) { it % w in from until to && it / w in y until y + 20 }
        fun shares(a: BooleanArray, b: BooleanArray) = Fit.compare(a, b, w, w, 3f).let { it.missedShare to it.strayShare }
        assertEquals(0f to 0f, shares(bar(10, 90, 40), bar(10, 90, 42)))
        val (missed, stray) = shares(bar(10, 90, 40), bar(10, 50, 40))
        assertEquals(0.46f, missed, 0.03f); assertEquals(0f, stray, 0f)
        assertEquals(1f to 1f, shares(bar(10, 90, 10), bar(10, 90, 60)))
    }
}
