package app.qalam.ink

import org.junit.Assert.*
import org.junit.Test

class ReplayTest {
    private val nib = Nib(NibMode.Classic, 30f, 45f)

    /** Starts at [second], lasts half a second. */
    private fun stroke(second: Float, y: Float = 300f): Stroke {
        val b = StrokeBuilder(nib)
        for (i in 0..100) b.add(PenSample(200f + 5 * i, y, 0.5f, 0.5f, 1f, (second * 1e9f).toLong() + i * 5_000_000L))
        b.finish()
        return Stroke(nib, i(y), b.raw, b.nodes)
    }

    private fun i(y: Float) = y.toInt()

    private fun art(vararg layers: List<Stroke>) = Art(1000, 1000, layers.mapIndexed { n, l -> Layer(n + 1, "$n", strokes = l) })

    @Test fun layersTakeTurnsAsTheyWereWritten() {
        val r = Replay(art(listOf(stroke(1f, 100f), stroke(9f, 300f)), listOf(stroke(5f, 200f))))
        assertEquals(listOf(100, 200, 300), r.steps.map { it.stroke.color })
    }

    @Test fun copiesAndRestartsKeepTheirPlace() {
        val first = stroke(50f, 100f)
        // A copy has its original's time, and the clock starts again when the tablet does.
        val r = Replay(art(listOf(first, stroke(60f, 200f), first.moved(Viewport(x = 30f)), stroke(2f, 400f))))
        assertEquals(listOf(100, 200, 100, 400), r.steps.map { it.stroke.color })
        assertTrue(r.steps.zipWithNext().all { (a, b) -> b.begin > a.end })
    }

    @Test fun longWaitsAreCutAndStrokesKeepTheirSpeed() {
        val r = Replay(art(listOf(stroke(1f), stroke(600f))))
        assertEquals(0.5f, r.steps[0].length, 0.01f)
        assertEquals(1.35f, r.length, 0.02f)
    }

    @Test fun inkGrowsWithTime() {
        val s = Replay(art(listOf(stroke(1f)))).steps[0]
        val seen = (0..10).map { s.inkAt(it * 0.05f).count }
        assertTrue(seen.zipWithNext().all { (a, b) -> a < b })
        val half = s.inkAt(0.25f)
        val reach = (0 until half.count).maxOf { half.items[it]!!.right }
        assertEquals(450f, reach, 30f)
    }

    @Test fun filmsHaveTheLengthAndShapeAskedFor() {
        val r = Replay(art(listOf(stroke(1f), stroke(3f, 600f))))
        val f = Film(r, FilmShape.Tall, 15)
        assertEquals(15f, f.length, 0.001f)
        assertEquals(1080 to 1920, f.size(1920))
        for (s in r.steps) assertTrue(s.stroke.box.l >= f.frame.l && s.stroke.box.r <= f.frame.r && s.stroke.box.t >= f.frame.t && s.stroke.box.b <= f.frame.b)
        assertEquals(1000 to 1000, Film(r, FilmShape.Page, null).size(1000))
        assertEquals(0f, f.writingAt(0.2f), 0f)
        assertEquals(r.length, f.writingAt(13.5f), 0f)
    }

    @Test fun anEmptyPageHasNothingToReplay() {
        assertEquals(0, Replay(art(emptyList())).steps.size)
        assertTrue(Film(Replay(art(emptyList())), FilmShape.Tall, null).length > 0)
    }
}
