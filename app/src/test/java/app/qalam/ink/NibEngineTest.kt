package app.qalam.ink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class NibEngineTest {
    private val classic = Nib(NibMode.Classic, 60f, 55f, steadiness = 0f)

    private fun line(nib: Nib, dx: Float, dy: Float, p: (Float) -> Float = { 0.5f }): StrokeBuilder {
        val b = StrokeBuilder(nib)
        for (i in 0..100) {
            val t = i / 100f
            b.add(PenSample(500 + dx * t, 500 + dy * t, p(t), 0f, 0f, i * 4_000_000L))
        }
        b.finish()
        return b
    }

    private fun inside(h: Hull, x: Float, y: Float): Boolean {
        val n = h.pts.size / 2
        for (i in 0 until n) {
            val j = (i + 1) % n
            val c = (h.pts[2 * j] - h.pts[2 * i]) * (y - h.pts[2 * i + 1]) -
                (h.pts[2 * j + 1] - h.pts[2 * i + 1]) * (x - h.pts[2 * i])
            if (c < -1e-2) return false
        }
        return true
    }

    /** Ink width measured across a stroke at (x, y), along the unit direction (nx, ny). */
    private fun widthAt(b: StrokeBuilder, x: Float, y: Float, nx: Float, ny: Float): Float {
        var hits = 0
        for (i in -400..400) {
            val d = i * 0.1f
            if ((0 until b.hulls.count).any { inside(b.hulls[it], x + nx * d, y + ny * d) }) hits++
        }
        return hits * 0.1f
    }

    @Test fun strokeWidthFollowsDirection() {
        val a = 55 * PI.toFloat() / 180
        val t = 6f // nib thickness
        val vertical = widthAt(line(classic, 0f, 300f), 500f, 650f, 1f, 0f)
        val horizontal = widthAt(line(classic, -300f, 0f), 350f, 500f, 0f, 1f)
        assertEquals(60 * cos(a) + t * sin(a), vertical, 1.5f)
        assertEquals(60 * sin(a) + t * cos(a), horizontal, 1.5f)
        val along = widthAt(line(classic, 300 * cos(a), -300 * sin(a)), 500 + 150 * cos(a), 500 - 150 * sin(a), sin(a), cos(a))
        assertEquals("hairline along the edge", t, along, 1f)
    }

    @Test fun classicIgnoresPressure() {
        val soft = widthAt(line(classic, -300f, 0f) { 0.05f }, 350f, 500f, 0f, 1f)
        val hard = widthAt(line(classic, -300f, 0f) { 1f }, 350f, 500f, 0f, 1f)
        assertEquals(soft, hard, 0.01f)
    }

    @Test fun pressureSwellsAndTapers() {
        val b = line(classic.copy(mode = NibMode.Pressure), -300f, 0f) { sin(it * PI.toFloat()) }
        val middle = widthAt(b, 350f, 500f, 0f, 1f)
        val end = widthAt(b, 203f, 500f, 0f, 1f)
        assertTrue("middle $middle", middle > 45)
        assertTrue("end $end", end < 10)
    }

    @Test fun inkHasNoGapsAndReachesThePen() {
        val b = StrokeBuilder(classic.copy(steadiness = 1f))
        for (i in 0..200) {
            val a = i / 200f * 2 * PI.toFloat()
            b.add(PenSample(500 + 200 * cos(a), 500 + 200 * sin(a), 0.5f, 0f, 0f, i * 4_000_000L))
        }
        b.finish()
        for (i in 1 until b.hulls.count) {
            val p = b.hulls[i - 1]
            assertTrue("gap before piece $i", b.hulls[i].intersects(p.left, p.top, p.right, p.bottom))
        }
        val end = b.hulls[b.hulls.count - 1]
        assertEquals(700f, (end.left + end.right) / 2, 8f)
        assertEquals(500f, (end.top + end.bottom) / 2, 8f)
    }

    /** Largest sideways wander of the ink's centre from the intended straight line. */
    private fun wander(steadiness: Float): Float {
        val b = StrokeBuilder(classic.copy(steadiness = steadiness))
        for (i in 0..233) {
            val t = i / 233f
            val shake = 4 * sin(2 * PI.toFloat() * 9.5f * t)
            b.add(PenSample(1500 - 900 * t, 500 + shake, 0.5f, 0f, 0f, i * 4_290_000L))
        }
        b.finish()
        return (0 until b.hulls.count).map { b.hulls[it] }.filter { it.left > 750 && it.right < 1350 }
            .maxOf { abs((it.top + it.bottom) / 2 - 500) }
    }

    @Test fun tremorIsRemoved() {
        assertTrue("raw ${wander(0f)}", wander(0f) > 3f)
        assertTrue("steady ${wander(0.5f)}", wander(0.5f) < 0.6f)
    }

    /** Quick teeth, 4 a second: smoothing must not flatten what the hand meant. */
    @Test fun quickTurnsSurvive() {
        val b = StrokeBuilder(classic.copy(widthPx = 50f, steadiness = 0.5f))
        for (i in 0..233) {
            val t = i / 233f
            b.add(PenSample(900 - 400 * t, 500 + 40 * sin(2 * PI.toFloat() * 4 * t), 0.5f, 0f, 0f, i * 4_290_000L))
        }
        b.finish()
        val ys = (0 until b.hulls.count).map { (b.hulls[it].top + b.hulls[it].bottom) / 2 }
        assertTrue("height ${ys.max() - ys.min()}", ys.max() - ys.min() > 66f)
    }

    @Test fun provisionalInkReachesThePen() {
        val b = StrokeBuilder(classic.copy(steadiness = 1f))
        for (i in 0..80) {
            val x = 900 - 4f * i; val y = 500 + 0.02f * i * i
            b.add(PenSample(x, y, 0.5f, 0f, 0f, i * 4_290_000L))
            assertTrue("sample $i", b.tail(emptyList()).any { inside(it, x, y) })
        }
    }

    @Test fun leaningThePenTurnsTheNib() {
        fun endAngle(follow: Float, tilt: Float): Float {
            val raw = ArrayList<PenSample>()
            for (i in 0..200) raw.add(PenSample(900f - i, 500f, 0.5f, tilt, 1.8f + 0.4f * i / 200, i * 4_290_000L))
            return PenMotion(raw, classic.copy(follow = follow)).node(200).angle * 180 / PI.toFloat()
        }
        assertEquals(55f, endAngle(0f, 0.7f), 0.01f)
        assertEquals("clockwise lean lowers the edge", 55f - 22f, endAngle(1f, 0.7f), 3f)
        assertEquals("upright pen", 55f, endAngle(1f, 0.05f), 0.01f)
    }

    private fun followed(tilt: Float, leanDeg: Float, trim: Float = 0f): Float {
        val raw = ArrayList<PenSample>()
        for (i in 0..100) raw.add(PenSample(900f - i, 500f, 0.5f, tilt, leanDeg * PI.toFloat() / 180, i * 4_290_000L))
        val nib = classic.copy(angleMode = AngleMode.Follows, trimDeg = trim)
        return PenMotion(raw, nib).node(50).angle * 180 / PI.toFloat()
    }

    @Test fun followingPutsTheEdgeAcrossTheLean() {
        assertEquals("leaning down right", 45f, followed(0.8f, 135f), 0.5f)
        assertEquals("leaning up left is the same edge", 45f, followed(0.8f, -45f), 0.5f)
        assertEquals("leaning right", 90f, followed(0.8f, 90f), 0.5f)
        assertEquals("trim", 60f, followed(0.8f, 135f, trim = 15f), 0.5f)
        assertEquals("upright falls back to the chosen angle", 55f, followed(0.05f, 135f), 0.1f)
    }

    /** Leaning right round past the wrap point must not make the nib spin inside one stroke. */
    @Test fun nibNeverSpinsBetweenSamples() {
        val b = StrokeBuilder(classic.copy(angleMode = AngleMode.Follows))
        for (i in 0..400) b.add(PenSample(900f - i, 500f, 0.5f, 0.8f, -3f + i * 0.015f, i * 4_290_000L))
        b.finish()
        // A nib spinning within one step would need dozens of extra pieces.
        assertTrue("${b.hulls.count} pieces", b.hulls.count < 900)
    }

    @Test fun lockedIgnoresLean() {
        val raw = ArrayList<PenSample>()
        for (i in 0..200) raw.add(PenSample(900f - i, 500f, 0.5f, 0.8f, 1f + i * 0.005f, i * 4_290_000L))
        val nib = classic.copy(angleMode = AngleMode.Locked, follow = 1f)
        assertEquals(55f, PenMotion(raw, nib).node(200).angle * 180 / PI.toFloat(), 0.01f)
    }

    @Test fun hullsShareOneWinding() {
        val b = line(classic, 200f, -140f)
        for (i in 0 until b.hulls.count) {
            val p = b.hulls[i].pts
            var area = 0f
            for (k in 0 until p.size / 2) {
                val j = (k + 1) % (p.size / 2)
                area += p[2 * k] * p[2 * j + 1] - p[2 * j] * p[2 * k + 1]
            }
            assertTrue(area > 0)
        }
    }

    @Test fun tapLeavesANibMark() {
        val b = StrokeBuilder(classic)
        b.add(PenSample(10f, 10f, 0.4f, 0f, 0f, 0))
        b.finish()
        assertTrue(inside(b.hulls[0], 10f, 10f))
    }

    @Test fun probeCountsLevelsAndRate() {
        val probe = PenProbe()
        for (i in 1..400) probe.add(PenSample(0f, 0f, ((i * 7) % 401) / 4096f, 0.5f, 0f, i * 4_166_667L))
        assertEquals(4096f, probe.report.impliedLevels.toFloat(), 40f)
        assertTrue(abs(probe.report.sampleRateHz - 240) <= 1)
    }

    /** The pen reports every 4.3 ms; the engine must use only a small part of that. */
    @Test fun keepsUpWithThePen() {
        val nib = Nib(NibMode.Pressure, 60f, 55f, steadiness = 1f, follow = 1f)
        var perSampleMs = 0.0
        repeat(4) {
            val b = StrokeBuilder(nib)
            val t0 = System.nanoTime()
            for (i in 0 until 1500) {
                val a = i / 60f
                b.add(PenSample(900 + 300 * cos(a), 600 + 300 * sin(a), 0.6f, 0.7f, 1.9f + 0.1f * sin(a), i * 4_290_000L))
                b.tail(emptyList())
            }
            perSampleMs = (System.nanoTime() - t0) / 1500 / 1e6
        }
        println("per sample: %.3f ms".format(perSampleMs))
        assertTrue("$perSampleMs ms", perSampleMs < 1.0)
    }

    /** Not an assertion: the same shaky hand, raw on top and steadied below, to look at. */
    @Test fun specimen() {
        val svg = StringBuilder("<svg xmlns='http://www.w3.org/2000/svg' width='1500' height='1300'><rect width='1500' height='1300' fill='#f0a090'/>")
        for (row in 0..1) {
            val rnd = java.util.Random(3)
            val nib = Nib(NibMode.Pressure, 80f, 55f, steadiness = row * 0.5f, follow = row * 0.6f)
            fun stroke(seconds: Float, vararg c: Float, p: (Float) -> Float) {
                val b = StrokeBuilder(nib)
                val segs = (c.size - 2) / 6
                val n = (seconds * 233).toInt()
                val ph = rnd.nextFloat() * 6
                for (i in 0..n) {
                    val g = i / n.toFloat() * segs; val sg = g.toInt().coerceAtMost(segs - 1); val t = g - sg; val u = 1 - t; val o = sg * 6
                    fun q(k: Int) = u * u * u * c[o + k] + 3 * u * u * t * c[o + k + 2] + 3 * u * t * t * c[o + k + 4] + t * t * t * c[o + k + 6]
                    val sec = i / 233f
                    val jx = 2.5f * sin(sec * 58 + ph) + rnd.nextGaussian().toFloat() * 0.5f
                    val jy = 2.5f * sin(sec * 66 + 2 * ph) + rnd.nextGaussian().toFloat() * 0.5f
                    val pr = (p(i / n.toFloat()) + 0.05f * sin(sec * 61)).coerceIn(0f, 1f)
                    b.add(PenSample(q(0) + jx, q(1) + jy + row * 620, pr, 0.7f, 1.9f + 0.25f * i / n, i * 4_290_000L))
                }
                b.finish()
                svg.append("<path fill='#16121c' d='")
                for (i in 0 until b.hulls.count) {
                    val h = b.hulls[i].pts
                    for (k in h.indices step 2) svg.append(if (k == 0) "M" else "L").append(h[k]).append(' ').append(h[k + 1])
                    svg.append('Z')
                }
                svg.append("'/>")
            }
            val swell = { t: Float -> 0.9f * Math.pow(sin(PI.toFloat() * (0.1f + 0.9f * t)).coerceAtLeast(0f).toDouble(), 0.6).toFloat() }
            stroke(0.7f, 1330f, 100f, 1345f, 220f, 1350f, 350f, 1335f, 500f, p = swell)
            stroke(1.2f, 1130f, 350f, 1160f, 440f, 1080f, 470f, 950f, 470f, 800f, 470f, 710f, 450f, 720f, 340f, p = swell)
            stroke(0.15f, 915f, 560f, 922f, 568f, 930f, 576f, 938f, 584f, p = { 0.9f })
            stroke(1.3f, 520f, 300f, 580f, 440f, 500f, 560f, 350f, 550f, 210f, 540f, 170f, 420f, 230f, 310f, p = swell)
            stroke(0.15f, 365f, 330f, 372f, 338f, 380f, 346f, 388f, 354f, p = { 0.9f })
        }
        File("build/specimen.svg").writeText(svg.append("</svg>").toString())
    }
}
