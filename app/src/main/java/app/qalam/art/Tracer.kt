package app.qalam.art

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Turns a picture of ink into smooth outlines. Ink is made of thousands of overlapping pieces; what
 * another program needs is the single edge around them, as few clean curves with true corners.
 */
object Tracer {
    /** One closed outline: a start, then for each piece two handles and an end, as x, y pairs. */
    class Outline(val pts: FloatArray)

    /**
     * Follows the edge of [ink], one byte of cover per pixel, to within about [error] pixels.
     * Specks smaller than [least] square pixels are left out.
     */
    fun trace(ink: ByteArray, w: Int, h: Int, stride: Int = w, error: Float = 0.35f, least: Float = 6f): List<Outline> =
        edges(ink, w, h, stride).filter { abs(area(it)) >= least }.map { Outline(fit(it, error)) }

    private fun area(p: FloatArray): Float {
        var a = 0.0
        var j = p.size - 2
        for (i in p.indices step 2) { a += p[j].toDouble() * p[i + 1] - p[i].toDouble() * p[j + 1]; j = i }
        return (a / 2).toFloat()
    }

    // Finding the edge

    private const val HALF = 127.5f

    /** Closed runs of points where cover crosses one half, placed between pixels by how much each is covered. */
    private fun edges(ink: ByteArray, w: Int, h: Int, stride: Int): List<FloatArray> {
        // One more pixel of bare paper all round, so every outline closes.
        val gw = w + 2
        fun at(x: Int, y: Int) = if (x < 1 || y < 1 || x > w || y > h) 0 else ink[(y - 1) * stride + x - 1].toInt() and 255
        // An edge between two pixels is named by its first pixel, and whether it runs across or down.
        fun across(x: Int, y: Int) = 2 * (y * gw + x)
        fun down(x: Int, y: Int) = 2 * (y * gw + x) + 1
        val next = Links()
        for (y in 0..h) {
            var tl = 0
            var bl = 0
            for (x in 0..w) {
                val tr = at(x + 1, y); val br = at(x + 1, y + 1)
                val kind = (if (tl > 127) 8 else 0) or (if (tr > 127) 4 else 0) or (if (br > 127) 2 else 0) or (if (bl > 127) 1 else 0)
                if (kind != 0 && kind != 15) {
                    val t = across(x, y); val b = across(x, y + 1); val l = down(x, y); val r = down(x + 1, y)
                    // Ink stays on the left of the way each piece runs.
                    when (kind) {
                        1 -> next.put(b, l); 2 -> next.put(r, b); 3 -> next.put(r, l); 4 -> next.put(t, r)
                        6 -> next.put(t, b); 7 -> next.put(t, l); 8 -> next.put(l, t); 9 -> next.put(b, t)
                        11 -> next.put(r, t); 12 -> next.put(l, r); 13 -> next.put(b, r); 14 -> next.put(l, b)
                        5 -> if (tl + tr + br + bl > 510) { next.put(t, l); next.put(b, r) } else { next.put(t, r); next.put(b, l) }
                        10 -> if (tl + tr + br + bl > 510) { next.put(r, t); next.put(l, b) } else { next.put(l, t); next.put(r, b) }
                    }
                }
                tl = tr
                bl = br
            }
        }
        val out = ArrayList<FloatArray>()
        next.forEachLoop { loop, n ->
            val p = FloatArray(n * 2)
            for (i in 0 until n) {
                val cell = loop[i] / 2
                val x = cell % gw; val y = cell / gw
                val a = at(x, y)
                val isDown = loop[i] % 2 == 1
                val b = if (isDown) at(x, y + 1) else at(x + 1, y)
                val f = (HALF - a) / (b - a)
                // Pixel centres sit at one half, and the bare border shifts everything by one.
                p[2 * i] = x - 0.5f + if (isDown) 0f else f
                p[2 * i + 1] = y - 0.5f + if (isDown) f else 0f
            }
            out.add(p)
        }
        return out
    }

    /** Which edge follows which: a plain table of numbers, as there can be millions. */
    private class Links {
        private var keys = IntArray(1024) { -1 }
        private var values = IntArray(1024)
        private var count = 0

        private fun slot(k: Int, keys: IntArray): Int {
            var i = (k * -1640531527) ushr 8 and (keys.size - 1)
            while (keys[i] != -1 && keys[i] != k) i = (i + 1) and (keys.size - 1)
            return i
        }

        fun put(k: Int, v: Int) {
            if (count * 2 >= keys.size) {
                val old = keys; val was = values
                keys = IntArray(old.size * 2) { -1 }
                values = IntArray(old.size * 2)
                for (i in old.indices) if (old[i] != -1) slot(old[i], keys).let { keys[it] = old[i]; values[it] = was[i] }
            }
            val i = slot(k, keys)
            keys[i] = k; values[i] = v
            count++
        }

        fun forEachLoop(use: (IntArray, Int) -> Unit) {
            val seen = BooleanArray(keys.size)
            var loop = IntArray(1024)
            for (s in keys.indices) {
                if (keys[s] == -1 || seen[s]) continue
                var i = s
                var n = 0
                while (keys[i] != -1 && !seen[i]) {
                    seen[i] = true
                    if (n == loop.size) loop = loop.copyOf(n * 2)
                    loop[n++] = keys[i]
                    i = slot(values[i], keys)
                }
                if (n >= 3) use(loop, n)
            }
        }
    }

    // Fitting curves

    private fun fit(p: FloatArray, error: Float): FloatArray {
        val n = p.size / 2
        val out = Points()
        val corners = corners(p)
        for (i in corners) sharpen(p, i)
        // Without a corner, any point will do to start from, and the curve must pass smoothly through it.
        val cuts = corners.ifEmpty { listOf(0) }
        out.add(p[2 * cuts[0]], p[2 * cuts[0] + 1])
        for ((k, from) in cuts.withIndex()) {
            val to = cuts[(k + 1) % cuts.size].let { if (it <= from) it + n else it }
            val run = FloatArray((to - from + 1) * 2) { i -> p[2 * ((from + i / 2) % n) + i % 2] }
            val last = run.size / 2 - 1
            if (corners.isEmpty() && last >= 4) {
                val x = p[2 * (2 % n)] - p[2 * ((n - 2) % n)]; val y = p[2 * (2 % n) + 1] - p[2 * ((n - 2) % n) + 1]
                val d = hypot(x, y).coerceAtLeast(1e-6f)
                cubic(run, 0, last, x / d, y / d, -x / d, -y / d, error, out)
            } else {
                val a = heading(run, 0, 1); val b = heading(run, last, -1)
                cubic(run, 0, last, a[0], a[1], b[0], b[1], error, out)
            }
        }
        return out.done()
    }

    /** Points where the edge turns sharply within a few pixels. */
    private fun corners(p: FloatArray): List<Int> {
        val n = p.size / 2
        val reach = 5
        if (n < 4 * reach) return emptyList()
        val turn = FloatArray(n) { i ->
            val a = (i - reach + n) % n; val b = (i + reach) % n
            val x0 = p[2 * i] - p[2 * a]; val y0 = p[2 * i + 1] - p[2 * a + 1]
            val x1 = p[2 * b] - p[2 * i]; val y1 = p[2 * b + 1] - p[2 * i + 1]
            val d = hypot(x0, y0) * hypot(x1, y1)
            if (d < 1e-6f) 0f else acos(((x0 * x1 + y0 * y1) / d).coerceIn(-1f, 1f))
        }
        return (0 until n).filter { i ->
            turn[i] > 0.62f && (1..reach).all { k -> turn[i] >= turn[(i + k) % n] && turn[i] > turn[(i - k + n) % n] }
        }
    }

    /** Pixels round a corner off; running its two sides on until they meet puts it back. */
    private fun sharpen(p: FloatArray, i: Int) {
        val n = p.size / 2
        fun x(k: Int) = p[2 * ((i + k + n) % n)]
        fun y(k: Int) = p[2 * ((i + k + n) % n) + 1]
        val ax = x(-2) - x(-6); val ay = y(-2) - y(-6)
        val bx = x(2) - x(6); val by = y(2) - y(6)
        val cross = ax * by - ay * bx
        if (abs(cross) < 0.25f * hypot(ax, ay) * hypot(bx, by)) return
        val t = ((x(2) - x(-2)) * by - (y(2) - y(-2)) * bx) / cross
        val cx = x(-2) + ax * t; val cy = y(-2) + ay * t
        if (hypot(cx - x(0), cy - y(0)) > 2.5f) return
        for (k in intArrayOf(-1, 1)) {
            val fx = (x(2 * k) + cx) / 2; val fy = (y(2 * k) + cy) / 2
            val at = 2 * ((i + k + n) % n)
            p[at] = fx; p[at + 1] = fy
        }
        p[2 * i] = cx; p[2 * i + 1] = cy
    }

    /** Which way the points leave point [i], taking a few together to see past the pixels. */
    private fun heading(p: FloatArray, i: Int, step: Int): FloatArray {
        val last = p.size / 2 - 1
        val j = (i + step * min(4, last)).coerceIn(0, last)
        val x = p[2 * j] - p[2 * i]; val y = p[2 * j + 1] - p[2 * i + 1]
        val d = hypot(x, y).coerceAtLeast(1e-6f)
        return floatArrayOf(x / d, y / d)
    }

    /**
     * Schneider's method: fit one curve to points [from]..[to] leaving and arriving in the given
     * directions; if it strays, look again at which point belongs where, and failing that split in two.
     */
    private fun cubic(p: FloatArray, from: Int, to: Int, ax: Float, ay: Float, bx: Float, by: Float, error: Float, out: Points) {
        val x0 = p[2 * from]; val y0 = p[2 * from + 1]; val x3 = p[2 * to]; val y3 = p[2 * to + 1]
        val span = hypot(x3 - x0, y3 - y0)
        if (to - from < 2) {
            out.line(x0, y0, x3, y3)
            return
        }
        if (span > 0 && (from + 1 until to).all { abs((p[2 * it] - x0) * (y3 - y0) - (p[2 * it + 1] - y0) * (x3 - x0)) / span < error * 0.7f && (p[2 * it] - x0) * (x3 - x0) + (p[2 * it + 1] - y0) * (y3 - y0) in 0f..span * span }) {
            out.line(x0, y0, x3, y3)
            return
        }
        val u = FloatArray(to - from + 1)
        for (i in 1 until u.size) u[i] = u[i - 1] + hypot(p[2 * (from + i)] - p[2 * (from + i) - 2], p[2 * (from + i) + 1] - p[2 * (from + i) - 1])
        val length = u.last().coerceAtLeast(1e-6f)
        for (i in u.indices) u[i] /= length

        val c = FloatArray(8)
        var worst = 0f
        var where = 0
        for (round in 0..4) {
            // Least squares for how far each handle reaches.
            var c00 = 0.0; var c01 = 0.0; var c11 = 0.0; var r0 = 0.0; var r1 = 0.0
            for (i in u.indices) {
                val t = u[i]; val s = 1 - t
                val b0 = s * s * s; val b1 = 3 * t * s * s; val b2 = 3 * t * t * s; val b3 = t * t * t
                val a1x = ax * b1; val a1y = ay * b1; val a2x = bx * b2; val a2y = by * b2
                c00 += a1x * a1x + a1y * a1y; c01 += a1x * a2x + a1y * a2y; c11 += a2x * a2x + a2y * a2y
                val dx = p[2 * (from + i)] - (x0 * (b0 + b1) + x3 * (b2 + b3)); val dy = p[2 * (from + i) + 1] - (y0 * (b0 + b1) + y3 * (b2 + b3))
                r0 += a1x * dx + a1y * dy; r1 += a2x * dx + a2y * dy
            }
            val det = c00 * c11 - c01 * c01
            var a = if (abs(det) > 1e-9) ((r0 * c11 - r1 * c01) / det).toFloat() else 0f
            var b = if (abs(det) > 1e-9) ((c00 * r1 - c01 * r0) / det).toFloat() else 0f
            // Handles that point backwards or shoot past would make loops.
            if (a < 1e-3f * length || b < 1e-3f * length || a > length || b > length) { a = length / 3; b = length / 3 }
            c[0] = x0; c[1] = y0; c[2] = x0 + ax * a; c[3] = y0 + ay * a; c[4] = x3 + bx * b; c[5] = y3 + by * b; c[6] = x3; c[7] = y3

            worst = 0f
            for (i in 1 until u.size - 1) {
                val d = hypot(on(c, 0, u[i]) - p[2 * (from + i)], on(c, 1, u[i]) - p[2 * (from + i) + 1])
                if (d > worst) { worst = d; where = from + i }
            }
            if (worst <= error) {
                out.curve(c)
                return
            }
            if (worst > error * 6) break
            for (i in 1 until u.size - 1) u[i] = nearer(c, u[i], p[2 * (from + i)], p[2 * (from + i) + 1])
        }
        if (where <= from || where >= to) where = (from + to) / 2
        val i = max(from, where - 3); val j = min(to, where + 3)
        val x = p[2 * i] - p[2 * j]; val y = p[2 * i + 1] - p[2 * j + 1]
        val d = hypot(x, y).coerceAtLeast(1e-6f)
        cubic(p, from, where, ax, ay, x / d, y / d, error, out)
        cubic(p, where, to, -x / d, -y / d, bx, by, error, out)
    }

    private fun on(c: FloatArray, k: Int, t: Float): Float {
        val s = 1 - t
        return s * s * s * c[k] + 3 * s * s * t * c[2 + k] + 3 * s * t * t * c[4 + k] + t * t * t * c[6 + k]
    }

    /** One step of Newton's method towards the spot on the curve closest to (x, y). */
    private fun nearer(c: FloatArray, t: Float, x: Float, y: Float): Float {
        val s = 1 - t
        fun d1(k: Int) = 3 * (s * s * (c[2 + k] - c[k]) + 2 * s * t * (c[4 + k] - c[2 + k]) + t * t * (c[6 + k] - c[4 + k]))
        fun d2(k: Int) = 6 * (s * (c[4 + k] - 2 * c[2 + k] + c[k]) + t * (c[6 + k] - 2 * c[4 + k] + c[2 + k]))
        val ex = on(c, 0, t) - x; val ey = on(c, 1, t) - y
        val fx = d1(0); val fy = d1(1)
        val slope = fx * fx + fy * fy + ex * d2(0) + ey * d2(1)
        return if (abs(slope) < 1e-9f) t else (t - (ex * fx + ey * fy) / slope).coerceIn(0f, 1f)
    }

    private class Points {
        private var v = FloatArray(64)
        private var n = 0

        fun add(x: Float, y: Float) {
            if (n + 2 > v.size) v = v.copyOf(v.size * 2)
            v[n++] = x; v[n++] = y
        }

        fun line(x0: Float, y0: Float, x3: Float, y3: Float) {
            add(x0, y0); add(x3, y3); add(x3, y3)
        }

        fun curve(c: FloatArray) { for (k in 2 until 8 step 2) add(c[k], c[k + 1]) }

        fun done() = v.copyOf(n)
    }
}
