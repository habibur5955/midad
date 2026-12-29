package app.qalam.art

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.random.Random

class ExportTest {
    /** Read back by an independent decoder, which checks every checksum on the way. */
    @Test fun pngReadsBackExactly() {
        for (clear in listOf(false, true)) {
            val w = 301; val h = 500
            val rnd = Random(4)
            val px = IntArray(w * h) { i ->
                val c = if (i % w > 150) rnd.nextInt() else (i * 65793)
                if (clear) c else c or (255 shl 24)
            }
            val out = ByteArrayOutputStream()
            val png = PngWriter(out, w, h, clear)
            for (y in 0 until h step 128) {
                val n = minOf(128, h - y)
                val part = IntArray(w * n) { i -> px[y * w + i] }
                png.add(png.pack(part, n))
            }
            png.finish()
            // The desktop decoder is there when tests run, but hidden from Android code.
            val back = Class.forName("javax.imageio.ImageIO").getMethod("read", java.io.InputStream::class.java).invoke(null, ByteArrayInputStream(out.toByteArray()))
            val int = Int::class.javaPrimitiveType
            val type = Class.forName("java.awt.image.BufferedImage")
            assertEquals(w, type.getMethod("getWidth").invoke(back)); assertEquals(h, type.getMethod("getHeight").invoke(back))
            val read = type.getMethod("getRGB", int, int, int, int, IntArray::class.java, int, int).invoke(back, 0, 0, w, h, null, 0, w)
            assertArrayEquals(px, read as IntArray)
        }
    }

    /** Cover of a shape by 8 x 8 samples in each pixel. */
    private fun draw(w: Int, h: Int, inside: (Float, Float) -> Boolean) = ByteArray(w * h) { i ->
        var n = 0
        for (a in 0..7) for (b in 0..7) if (inside(i % w + (a + .5f) / 8, i / w + (b + .5f) / 8)) n++
        (n * 255 / 64).toByte()
    }

    private fun walk(o: Tracer.Outline, use: (Float, Float) -> Unit) {
        val p = o.pts
        for (i in 0 until p.size - 2 step 6) for (k in 0..20) {
            val t = k / 20f; val s = 1 - t
            fun q(j: Int) = s * s * s * p[i + j] + 3 * s * s * t * p[i + 2 + j] + 3 * s * t * t * p[i + 4 + j] + t * t * t * p[i + 6 + j]
            use(q(0), q(1))
        }
    }

    private fun area(o: Tracer.Outline): Float {
        var a = 0f; var px = Float.NaN; var py = 0f
        walk(o) { x, y -> if (!px.isNaN()) a += px * y - x * py; px = x; py = y }
        return a / 2
    }

    @Test fun aRingBecomesTwoSmoothCircles() {
        val ink = draw(400, 400) { x, y -> hypot(x - 200, y - 200) in 80f..150f }
        val found = Tracer.trace(ink, 400, 400)
        assertEquals(2, found.size)
        for (o in found) walk(o) { x, y -> hypot(x - 200, y - 200).let { r -> assertTrue("$r", minOf(abs(r - 80), abs(r - 150)) < 0.7f) } }
        assertTrue("few curves", found.sumOf { it.pts.size } < 2 * 6 * 24)
        // The hole runs the other way, so any fill rule leaves it open.
        assertTrue(area(found[0]) * area(found[1]) < 0)
        assertEquals(PI.toFloat() * (150 * 150 - 80 * 80), abs(area(found[0]) + area(found[1])), 150f)
    }

    @Test fun cornersStaySharpAndSidesStraight() {
        // The mark of a flat nib: a slanted bar.
        val ink = draw(500, 300) { x, y -> y in 100f..160f && x - (160 - y) * 0.7f in 60f..400f }
        val o = Tracer.trace(ink, 500, 300).single()
        assertTrue("${o.pts.size / 6} pieces", o.pts.size / 6 <= 8)
        for ((cx, cy) in listOf(102f to 100f, 442f to 100f, 400f to 160f, 60f to 160f)) {
            var near = 99f
            walk(o) { x, y -> near = minOf(near, hypot(x - cx, y - cy)) }
            assertTrue("corner $cx,$cy missed by $near", near < 1.2f)
        }
        assertEquals(340f * 60, abs(area(o)), 40f)
    }

    @Test fun inkAtTheVeryEdgeStillCloses() {
        val found = Tracer.trace(ByteArray(30 * 20) { -1 }, 30, 20)
        assertEquals(600f, abs(area(found.single())), 3f)
        assertTrue(Tracer.trace(ByteArray(600), 30, 20).isEmpty())
    }
}
