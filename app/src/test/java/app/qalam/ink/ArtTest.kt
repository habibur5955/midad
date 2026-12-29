package app.qalam.ink

import app.qalam.art.ArtCodec
import app.qalam.pens.Family
import app.qalam.pens.Pen
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.sin

class ArtTest {
    private fun stroke(nib: Nib, y: Float = 300f): Stroke {
        val b = StrokeBuilder(nib)
        for (i in 0..120) {
            b.add(PenSample(1000f - 7f * i, y + 60 * sin(i / 12f), 0.2f + 0.6f * sin(i * PI.toFloat() / 120), 0.6f, 1f + i / 200f, i * 4_000_000L))
        }
        b.finish()
        return Stroke(nib, 0xFF112233.toInt(), b.raw, b.nodes, hulls = b.hulls.view())
    }

    private val plain = Nib(NibMode.Classic, 30f, 45f)

    /** An upright pass of a round eraser across the test stroke. */
    private fun rub(x: Float, width: Float = 60f): Cut {
        val nib = Nib(NibMode.Classic, width, 0f, 1f, shape = NibShape.Oval)
        return Cut(nib, (0..40).map { Node(x, 100f + it * 12, width, 0f) })
    }

    private fun assertSame(a: Stroke, b: Stroke) {
        assertEquals(a.nib, b.nib)
        assertEquals(a.color, b.color)
        assertEquals(a.cuts.size, b.cuts.size)
        a.cuts.zip(b.cuts).forEach { (c, d) -> assertEquals(c.nib, d.nib); assertEquals(c.nodes, d.nodes) }
        assertEquals(a.raw, b.raw)
        assertEquals(a.hulls.count, b.hulls.count)
        for (i in 0 until a.hulls.count) assertArrayEquals(a.hulls.items[i]!!.pts, b.hulls.items[i]!!.pts, 0f)
    }

    /** What is reopened must be exactly what was written, for every pen there is. */
    @Test fun savedWorkComesBackExactly() {
        val strokes = Family.entries.flatMap { f -> f.modes.map { stroke(Pen.builtIn(f, it).nib(12f)) } }
        val art = Art(
            3392, 2400, paper = Paper(Texture.Stars, 5, 6, 0.3f, 1.4f, 0.2f),
            guides = Guides(true, false, 5, 3, 2, false, true, 44f, 35f, -12f, 0.2f, 0.7f),
        ).adding(stroke(plain).cutBy(rub(700f))!!).addingLayer().let { a ->
            a.with(a.active.copy(name = "حروف", locked = true, visible = false, opacity = 0.4f, strokes = strokes))
        }
        val bytes = ByteArrayOutputStream().also { ArtCodec.write(art, it) }.toByteArray()
        println("saved: ${bytes.size / strokes.size} bytes per stroke")
        val back = ArtCodec.read(ByteArrayInputStream(bytes))
        assertEquals(art.copy(layers = emptyList()), back.copy(layers = emptyList()))
        for ((l, m) in art.layers.zip(back.layers)) {
            assertEquals(l.copy(strokes = emptyList()), m.copy(strokes = emptyList()))
            assertEquals(l.strokes.size, m.strokes.size)
            l.strokes.zip(m.strokes).forEach { (a, b) -> assertSame(a, b) }
        }
    }

    @Test fun damagedFilesAreRefused() {
        val bytes = ByteArrayOutputStream().also { ArtCodec.write(Art(10, 10).adding(stroke(plain)), it) }.toByteArray()
        assertTrue(runCatching { ArtCodec.read(ByteArrayInputStream(bytes.copyOf(bytes.size / 2))) }.isFailure)
        assertTrue(runCatching { ArtCodec.read(ByteArrayInputStream(ByteArray(50))) }.isFailure)
    }

    @Test fun undoAndRedoStepThroughEdits() {
        val h = History(Art(10, 10))
        val a = stroke(plain); val b = stroke(plain, 600f)
        h.edit(h.art.adding(a)); h.edit(h.art.adding(b))
        h.undo()
        assertEquals(listOf(a), h.art.active.strokes)
        h.redo()
        assertEquals(listOf(a, b), h.art.active.strokes)
        h.undo(); h.edit(h.art.addingLayer())
        assertFalse(h.canRedo)
    }

    @Test fun oneDragUndoesInOneStep() {
        val h = History(Art(10, 10))
        for (i in 1..9) h.edit(h.art.with(h.art.active.copy(opacity = i / 10f)), "opacity")
        h.undo()
        assertEquals(1f, h.art.active.opacity)
        assertFalse(h.canUndo)
    }

    @Test fun changesNameOnlyWhatChanged() {
        val a = stroke(plain); val b = stroke(plain, 600f); val c = stroke(plain, 900f)
        Change.between(listOf(a, b), listOf(a, b, c)).let { assertEquals(listOf(c), it.added); assertTrue(it.redraw.isEmpty()) }
        Change.between(listOf(a, b, c), listOf(a, c)).let { assertTrue(it.added.isEmpty()); assertEquals(listOf(b.box), it.redraw) }
    }

    @Test fun layersMoveAndGoWithoutLosingTheActiveOne() {
        val a = Art(10, 10).addingLayer().addingLayer()
        assertEquals(listOf(1, 2, 3), a.layers.map { it.id })
        assertEquals(listOf(3, 1, 2), a.moving(a.layer(3)!!, -2).layers.map { it.id })
        assertEquals(2, a.removing(a.active).active.id)
        val one = Art(10, 10)
        assertSame(one, one.removing(one.active))
    }

    @Test fun eraserHitsInkNotTheSpaceAroundIt() {
        val s = stroke(plain)
        val n = s.nodes[s.nodes.size / 2]
        assertTrue(s.isHit(n.x, n.y, n.x, n.y, 3f))
        assertTrue("fast pass", s.isHit(n.x, n.y - 400, n.x, n.y + 400, 3f))
        assertFalse(s.isHit(n.x, n.y - 150, n.x + 5, n.y - 150, 3f))
    }

    @Test fun erasingCutsTheStrokeAndMovesWithIt() {
        val s = stroke(plain)
        val hit = s.nodes[s.nodes.size / 2]
        val other = s.nodes[s.nodes.size / 5]
        val cut = s.cutBy(rub(hit.x))!!
        assertFalse(cut.isHit(hit.x, hit.y, hit.x, hit.y, 1f))
        assertTrue(cut.isHit(other.x, other.y, other.x, other.y, 1f))
        assertSame(s, s.cutBy(rub(5000f)))
        assertNull("nothing left", s.cutBy(Cut(Nib(NibMode.Classic, 3000f, 0f, 1f, shape = NibShape.Oval), listOf(Node(600f, 300f, 3000f, 0f)))))
        val by = Viewport(1.5f, 0.6f, 200f, 100f)
        val moved = cut.moved(by)
        val x = by.toScreenX(hit.x, hit.y); val y = by.toScreenY(hit.x, hit.y)
        assertFalse(moved.isHit(x, y, x, y, 1f))
        // Only the paper under the eraser has to be redrawn.
        assertEquals(cut.cuts.map { it.box }, Change.between(listOf(s), listOf(cut)).redraw)
    }

    /** Moved ink is stored as a path like any other, so it must sweep to the same shape when reopened. */
    @Test fun movedInkIsTheSameInkAfterReopening() {
        for (f in Family.entries) {
            val s = stroke(Pen.builtIn(f, f.modes[0]).nib(12f)).moved(Viewport(0.7f, -1.1f, 900f, 300f))
            val again = StrokeBuilder.sweep(s.nib, s.nodes)
            val b = Stroke(s.nib, s.color, s.raw, s.nodes, hulls = again).box
            for ((p, q) in listOf(s.box.l to b.l, s.box.t to b.t, s.box.r to b.r, s.box.b to b.b)) assertEquals(f.name, p, q, 1.5f)
        }
    }

    @Test fun circlingPicksWhatIsMostlyInside() {
        val s = stroke(plain)
        assertTrue(s.isInside(floatArrayOf(100f, 100f, 1100f, 100f, 1100f, 600f, 100f, 600f)))
        assertFalse(s.isInside(floatArrayOf(100f, 100f, 300f, 100f, 300f, 600f, 100f, 600f)))
    }

    @Test fun framesFollowWhatTheyHold() {
        val f = Frame(500f, 400f, 200f, 100f)
        val by = Viewport.around(f.atX(-1f, -1f), f.atY(-1f, -1f), 2f, 0f)
        val g = f.moved(by)
        assertEquals("the opposite corner stays", 300f, g.atX(-1f, -1f), 0.01f)
        assertEquals(1100f, g.atX(1f, 1f), 0.01f)
        val t = f.moved(Viewport.around(500f, 400f, 1f, PI.toFloat() / 2))
        assertTrue(t.contains(500f, 580f)); assertFalse(t.contains(680f, 400f))
    }

    @Test fun changingThePageShapeLosesNothing() {
        val a = Art(1000, 800).adding(stroke(plain))
        val back = a.resized(500, 1200).resized(1000, 800)
        a.active.strokes[0].box.let { b -> back.active.strokes[0].box.let { c -> assertEquals(b.l, c.l, 0.01f); assertEquals(b.b, c.b, 0.01f) } }
        assertEquals(a.active.strokes[0].box.l - 250, a.resized(500, 800).active.strokes[0].box.l, 0.01f)
    }

    @Test fun undoLeavesTheGuidesAlone() {
        val h = History(Art(10, 10))
        h.edit(h.art.adding(stroke(plain)))
        h.guide(Guides(on = true))
        h.undo()
        assertTrue(h.art.isEmpty && h.art.guides.on)
    }

    @Test fun pageAndScreenAgree() {
        val v = Viewport(2.5f, 0.7f, 120f, -40f)
        assertEquals(333f, v.toPageX(v.toScreenX(333f, 812f), v.toScreenY(333f, 812f)), 0.01f)
        assertEquals(812f, v.toPageY(v.toScreenX(333f, 812f), v.toScreenY(333f, 812f)), 0.01f)
        // The spot under the fingers stays under them.
        val m = v.moved(500f, 600f, 1.7f, 0.4f, 30f, -20f)
        assertEquals(530f, m.toScreenX(v.toPageX(500f, 600f), v.toPageY(500f, 600f)), 0.05f)
        assertEquals(580f, m.toScreenY(v.toPageX(500f, 600f), v.toPageY(500f, 600f)), 0.05f)
    }

    /** Turning the paper must not turn the nib in the hand. */
    @Test fun turnedPaperKeepsTheNibInTheHand() {
        val turn = 0.5f
        val v = Viewport(1f, turn)
        fun width(view: Viewport): Float {
            val b = StrokeBuilder(plain.copy(angleDeg = 45f + view.turn * 180 / PI.toFloat(), steadiness = 0f, angleMode = AngleMode.Locked))
            for (i in 0..60) b.add(view.toPage(PenSample(1000f - 10 * i, 500f, 1f, 0f, 0f, i * 4_000_000L)))
            b.finish()
            // Height on screen of the ink half way along.
            var lo = 1e9f; var hi = -1e9f
            for (k in 0 until b.hulls.count) b.hulls[k].pts.let { p ->
                for (j in p.indices step 2) if (view.toScreenX(p[j], p[j + 1]) in 650f..750f) view.toScreenY(p[j], p[j + 1]).let { lo = minOf(lo, it); hi = maxOf(hi, it) }
            }
            return hi - lo
        }
        assertEquals(width(Viewport()), width(v), 0.5f)
    }

    private fun assertSame(a: Any, b: Any) = org.junit.Assert.assertSame(a, b)
}
