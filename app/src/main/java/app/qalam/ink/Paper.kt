package app.qalam.ink

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.BlendModeColorFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/** What the paper is made of. An [accented] one is patterned in a second colour. */
enum class Texture(val title: String, val accented: Boolean = false) {
    Smooth("Smooth"), Rag("Rag"), Parchment("Parchment"), Laid("Laid"), Linen("Linen"),
    Wash("Wash", true), Marbled("Marbled", true), Flecks("Flecks", true), Stars("Stars", true),
}

/**
 * @param strength how clearly the texture shows
 * @param size how large its pattern is
 * @param edge how far the paper darkens towards its edges
 */
data class Paper(
    val texture: Texture = Texture.Rag,
    val color: Int = 0xFFF0A193.toInt(),
    val accent: Int = 0xFFB8892B.toInt(),
    val strength: Float = 0.5f,
    val size: Float = 1f,
    val edge: Float = 0f,
) {
    companion object {
        val SIZE = 0.4f..3f

        val ready = listOf(
            "Pink rag" to Paper(),
            "Cream" to Paper(Texture.Rag, 0xFFF6ECD8.toInt()),
            "Snow" to Paper(Texture.Smooth, 0xFFFDFCFA.toInt()),
            "Parchment" to Paper(Texture.Parchment, 0xFFE9D3A4.toInt(), strength = 0.6f, edge = 0.35f),
            "Old page" to Paper(Texture.Parchment, 0xFFC9A36B.toInt(), strength = 0.9f, edge = 0.7f),
            "Laid ivory" to Paper(Texture.Laid, 0xFFF1E7D0.toInt()),
            "Sage laid" to Paper(Texture.Laid, 0xFFB9C7AE.toInt()),
            "Linen" to Paper(Texture.Linen, 0xFFDDD3C2.toInt()),
            "Sky wash" to Paper(Texture.Wash, 0xFFF3F1EA.toInt(), 0xFF6FA3BF.toInt(), 0.6f),
            "Rose wash" to Paper(Texture.Wash, 0xFFFBEDE6.toInt(), 0xFFD77A86.toInt(), 0.6f),
            "Ebru blue" to Paper(Texture.Marbled, 0xFFE9E2D0.toInt(), 0xFF2F5D83.toInt(), 0.6f),
            "Ebru rose" to Paper(Texture.Marbled, 0xFFF4DFD2.toInt(), 0xFF9C3B4A.toInt(), 0.55f),
            "Gold fleck" to Paper(Texture.Flecks, 0xFFF3E6CC.toInt(), 0xFFB8892B.toInt(), 0.8f),
            "Night gold" to Paper(Texture.Flecks, 0xFF14213F.toInt(), 0xFFE0B75A.toInt(), 0.9f, edge = 0.3f),
            "Star tiles" to Paper(Texture.Stars, 0xFFEFE6D2.toInt(), 0xFF2E7D7A.toInt(), 0.45f),
            "Emerald stars" to Paper(Texture.Stars, 0xFF0E3B33.toInt(), 0xFFC9A24B.toInt(), 0.45f, edge = 0.4f),
            "Black" to Paper(Texture.Rag, 0xFF17151A.toInt()),
            "Kraft" to Paper(Texture.Linen, 0xFFB98B5E.toInt(), strength = 0.35f),
        )
    }
}

/** A picture brought in from outside, kept as the bytes of its file. */
class Photo(val id: String, val bytes: ByteArray, val width: Int, val height: Int) {
    val bitmap: Bitmap by lazy { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }

    val average: Int by lazy { Bitmap.createScaledBitmap(small, 1, 1, true).getPixel(0, 0) }

    private val small by lazy {
        val f = 800f / maxOf(width, height)
        // In halves, so nothing in between is skipped over.
        var b = bitmap
        while (b.width * 0.5f > width * f) b = Bitmap.createScaledBitmap(b, b.width / 2, (b.height / 2).coerceAtLeast(1), true)
        Bitmap.createScaledBitmap(b, (width * f).toInt().coerceAtLeast(1), (height * f).toInt().coerceAtLeast(1), true)
    }

    private var soft: Pair<Int, Bitmap>? = null

    /** Out of focus by [amount], from 0 to 1. The last one made is kept. */
    @Synchronized fun blurred(amount: Float): Bitmap {
        val radius = (amount * 40).toInt()
        if (radius == 0) return bitmap
        soft?.let { if (it.first == radius) return it.second }
        val w = small.width; val h = small.height
        val px = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
        repeat(3) { boxBlur(px, w, h, radius) }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).also { soft = radius to it }
    }

    companion object {
        fun of(id: String, bytes: ByteArray): Photo {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            require(o.outWidth > 0) { "Not a picture" }
            return Photo(id, bytes, o.outWidth, o.outHeight)
        }

        private fun boxBlur(px: IntArray, w: Int, h: Int, radius: Int) {
            fun run(start: Int, step: Int, n: Int, line: IntArray) {
                for (i in 0 until n) line[i] = px[start + i * step]
                var r = 0; var g = 0; var b = 0
                fun add(i: Int, sign: Int) {
                    val c = line[i.coerceIn(0, n - 1)]
                    r += sign * (c shr 16 and 255); g += sign * (c shr 8 and 255); b += sign * (c and 255)
                }
                for (i in -radius..radius) add(i, 1)
                val d = 2 * radius + 1
                for (i in 0 until n) {
                    px[start + i * step] = (255 shl 24) or (r / d shl 16) or (g / d shl 8) or (b / d)
                    add(i + radius + 1, 1); add(i - radius, -1)
                }
            }
            val line = IntArray(maxOf(w, h))
            for (y in 0 until h) run(y * w, 1, w, line)
            for (x in 0 until w) run(x, w, h, line)
        }
    }
}

/**
 * A photo lying on the paper: its centre, width and turn on the page, and how it is shown.
 *
 * @param fade 0 = as it is, 1 = only paper
 * @param light -1 = black, 0 = as it is, 1 = white
 * @param colour 0 = grey, 1 = as it is
 */
data class PhotoLook(
    val photo: Photo,
    val x: Float,
    val y: Float,
    val width: Float,
    val turn: Float = 0f,
    val fade: Float = 0f,
    val light: Float = 0f,
    val colour: Float = 1f,
    val blur: Float = 0f,
) {
    val height get() = width * photo.height / photo.width
    val frame get() = Frame(x, y, width / 2, height / 2, turn)

    fun moved(by: Viewport) = copy(x = by.toScreenX(x, y), y = by.toScreenY(x, y), width = width * by.scale, turn = turn + by.turn)

    /** Upright, centred, and just large enough to leave no paper showing. */
    fun filling(w: Int, h: Int) = copy(x = w / 2f, y = h / 2f, turn = 0f, width = maxOf(w.toFloat(), h * photo.width / photo.height.toFloat()))
}

/** Paper, then photo, then the darkened edge, in page coordinates. */
fun Canvas.drawGround(art: Art) {
    val w = art.width.toFloat(); val h = art.height.toFloat()
    drawPaper(art.paper, w, h)
    art.photo?.let { drawPhoto(it) }
    drawEdge(art.paper.edge, w, h)
}

fun Canvas.drawPaper(p: Paper, w: Float, h: Float) {
    drawRect(0f, 0f, w, h, Paint().apply { color = p.color })
    val tile = Tile.of(p.texture) ?: return
    // Each its own shader, as pages of different settings may be drawn at the same time.
    fun paint(b: Bitmap) = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        shader = BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
            setLocalMatrix(Matrix().apply { setScale(p.size, p.size) })
        }
        alpha = (p.strength.coerceIn(0f, 1f) * 255).toInt()
    }
    tile.accent?.let { b ->
        drawRect(0f, 0f, w, h, paint(b).apply { colorFilter = BlendModeColorFilter(p.accent, BlendMode.SRC_IN) })
    }
    drawRect(0f, 0f, w, h, paint(tile.shade))
}

fun Canvas.drawEdge(edge: Float, w: Float, h: Float) {
    if (edge <= 0f) return
    val far = Color.argb((edge * 190).toInt().coerceAtMost(255), 40, 20, 6)
    val clear = Color.argb(0, 40, 20, 6)
    val mid = Color.argb((edge * 45).toInt(), 40, 20, 6)
    drawRect(0f, 0f, w, h, Paint(Paint.DITHER_FLAG).apply {
        shader = RadialGradient(0f, 0f, 1f, intArrayOf(clear, mid, far), floatArrayOf(0.45f, 0.78f, 1f), Shader.TileMode.CLAMP).apply {
            // An oval that passes through the corners.
            setLocalMatrix(Matrix().apply { setScale(w * 0.7072f, h * 0.7072f); postTranslate(w / 2, h / 2) })
        }
    })
}

private fun Canvas.drawPhoto(p: PhotoLook) {
    if (p.fade >= 1f) return
    val n = save()
    translate(p.x, p.y)
    rotate((p.turn * 180 / PI).toFloat())
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
        alpha = ((1 - p.fade) * 255).toInt()
        if (p.light != 0f || p.colour != 1f) {
            val k = 1 - abs(p.light)
            val lift = if (p.light > 0) 255 * p.light else 0f
            colorFilter = ColorMatrixColorFilter(
                ColorMatrix().apply {
                    setSaturation(p.colour)
                    postConcat(ColorMatrix(floatArrayOf(k, 0f, 0f, 0f, lift, 0f, k, 0f, 0f, lift, 0f, 0f, k, 0f, lift, 0f, 0f, 0f, 1f, 0f)))
                },
            )
        }
    }
    drawBitmap(p.photo.blurred(p.blur), null, RectF(-p.width / 2, -p.height / 2, p.width / 2, p.height / 2), paint)
    restoreToCount(n)
}

/** Smooth noise that wraps at the edges, centred on zero. */
internal fun addNoise(out: FloatArray, size: Int, cells: Int, amount: Float, rnd: Random) {
    val g = FloatArray(cells * cells) { rnd.nextFloat() * 2 - 1 }
    val scale = cells / size.toFloat()
    fun ease(t: Float) = t * t * (3 - 2 * t)
    for (y in 0 until size) {
        val fy = y * scale; val y0 = fy.toInt(); val ty = ease(fy - y0); val y1 = (y0 + 1) % cells
        for (x in 0 until size) {
            val fx = x * scale; val x0 = fx.toInt(); val tx = ease(fx - x0); val x1 = (x0 + 1) % cells
            val a = g[y0 * cells + x0] + (g[y0 * cells + x1] - g[y0 * cells + x0]) * tx
            val b = g[y1 * cells + x0] + (g[y1 * cells + x1] - g[y1 * cells + x0]) * tx
            out[y * size + x] += amount * (a + (b - a) * ty)
        }
    }
}

/**
 * One repeating piece of a texture: light and shade that suit paper of any colour, and for patterned
 * papers a white stencil to be dyed. Both are made at full strength and then drawn fainter.
 */
private class Tile(val shade: Bitmap, val accent: Bitmap?) {
    companion object {
        private const val N = 1024
        private val made = HashMap<Texture, Tile>()

        /** Takes a moment the first time. */
        @Synchronized fun of(t: Texture): Tile? = if (t == Texture.Smooth) null else made.getOrPut(t) { make(t) }

        private fun make(t: Texture): Tile {
            val rnd = Random(7 + t.ordinal)
            val tooth = tooth(rnd)
            return when (t) {
                Texture.Smooth, Texture.Rag -> {
                    val cloud = noise(rnd, 4 to 1f, 16 to 0.5f)
                    Tile(shade { i -> tooth[i] * 0.10f + cloud[i] * 0.012f }.apply { fibres(rnd) }, null)
                }
                Texture.Parchment -> {
                    val cloud = noise(rnd, 3 to 0.7f, 7 to 0.5f, 19 to 0.35f, 61 to 0.2f)
                    val vein = noise(rnd, 9 to 0.8f, 23 to 0.4f)
                    val px = IntArray(N * N) { i ->
                        val stain = (cloud[i] * 0.42f + 0.10f).coerceIn(0f, 0.5f) + (0.10f - abs(vein[i])).coerceAtLeast(0f) * 0.7f
                        over(tooth[i] * 0.07f - (cloud[i] * 0.06f), stain, 0x7A4312)
                    }
                    Tile(bitmap(px), null)
                }
                Texture.Laid -> {
                    val wobble = noise(rnd, 8 to 1f)
                    Tile(shade { i ->
                        val x = i % N; val y = i / N
                        val wire = cos(2 * PI.toFloat() * (y + wobble[i] * 0.6f) / 8) * 0.055f
                        val chain = abs((x + wobble[i] * 1.5f + 64) % 128 - 64).let { d -> -0.11f * (1 - d / 2.2f).coerceAtLeast(0f) }
                        tooth[i] * 0.05f + wire + chain
                    }, null)
                }
                Texture.Linen -> {
                    val warp = FloatArray(N / 8) { rnd.nextFloat() - 0.5f }
                    val weft = FloatArray(N / 8) { rnd.nextFloat() - 0.5f }
                    val slub = noise(rnd, 64 to 1f)
                    Tile(shade { i ->
                        val x = i % N; val y = i / N
                        val tx = x / 8; val ty = y / 8
                        val across = (tx + ty) % 2 == 0
                        // Each thread is round, and dips where it passes under the other.
                        val round = if (across) sin(PI.toFloat() * (y % 8 + 0.5f) / 8) else sin(PI.toFloat() * (x % 8 + 0.5f) / 8)
                        val own = if (across) weft[ty] else warp[tx]
                        (round - 0.68f) * 0.22f + own * 0.09f + slub[i] * 0.04f + tooth[i] * 0.03f
                    }, null)
                }
                Texture.Wash -> {
                    val bend = noise(rnd, 5 to 1f, 11 to 0.5f)
                    val bend2 = noise(rnd, 5 to 1f, 11 to 0.5f)
                    val pool = noise(rnd, 3 to 1f, 6 to 0.6f, 14 to 0.25f)
                    Tile(
                        shade { i -> tooth[i] * 0.10f },
                        stencil { x, y ->
                            val v = pool[wrap(x + bend[y * N + x] * 60, y + bend2[y * N + x] * 60)]
                            // Pigment gathers in a thin line where a wash dried.
                            val rim = (1 - abs(v - 0.05f) / 0.03f).coerceAtLeast(0f) * 0.16f
                            (0.30f + v * 0.75f).coerceIn(0f, 0.95f) * (0.9f + tooth[y * N + x] * 0.25f) + rim
                        },
                    )
                }
                Texture.Marbled -> {
                    val a = noise(rnd, 3 to 1f, 6 to 0.55f, 13 to 0.22f)
                    val b = noise(rnd, 3 to 1f, 6 to 0.55f, 13 to 0.22f)
                    Tile(
                        shade { i -> tooth[i] * 0.06f },
                        stencil { x, y ->
                            val i = y * N + x
                            val k = wrap(x + b[i] * 90, y + a[i] * 90)
                            val band = sin(2 * PI.toFloat() * (3f * y / N + a[k] * 1.7f)) * 0.6f + sin(2 * PI.toFloat() * (2f * x / N + b[k] * 1.3f)) * 0.4f
                            val line = (1 - abs(((band * 4.5f) % 1f + 1f) % 1f - 0.5f) * 5f).coerceIn(0f, 1f)
                            (((band - 0.12f) * 9f).coerceIn(0f, 1f) * 0.75f).coerceAtLeast(line * 0.5f)
                        },
                    )
                }
                Texture.Flecks -> Tile(shade { i -> tooth[i] * 0.08f }, draw { flecks(rnd) })
                Texture.Stars -> Tile(shade { i -> tooth[i] * 0.07f }, draw { stars() })
            }
        }

        private fun wrap(x: Float, y: Float) = (y.toInt() + 4 * N) % N * N + (x.toInt() + 4 * N) % N

        private fun noise(rnd: Random, vararg octaves: Pair<Int, Float>) =
            FloatArray(N * N).also { for ((cells, amount) in octaves) addNoise(it, N, cells, amount, rnd) }

        /** Fine surface grain lit from the upper left. */
        private fun tooth(rnd: Random): FloatArray {
            val h = noise(rnd, 256 to 0.55f, 512 to 0.45f, 128 to 0.5f)
            return FloatArray(N * N) { i -> h[i] - h[(i / N + 1) % N * N + (i % N + 1) % N] }
        }

        private fun bitmap(px: IntArray) = Bitmap.createBitmap(N, N, Bitmap.Config.ARGB_8888).apply { setPixels(px, 0, N, 0, 0, N, N) }

        private inline fun shade(v: (Int) -> Float) = bitmap(IntArray(N * N) { i -> over(v(i), 0f, 0) })

        private inline fun stencil(v: (Int, Int) -> Float) =
            bitmap(IntArray(N * N) { i -> ((v(i % N, i / N).coerceIn(0f, 1f) * 255).toInt() shl 24) or 0xFFFFFF })

        private inline fun draw(on: Canvas.() -> Unit) = Bitmap.createBitmap(N, N, Bitmap.Config.ARGB_8888).also { Canvas(it).on() }

        /** Light (positive) or shadow (negative) over a stain, as one half-clear colour. */
        private fun over(light: Float, stain: Float, tint: Int): Int {
            // Light barely shows on pale paper, so it gets a little help.
            val a = (if (light > 0) light * 1.4f else -light).coerceIn(0f, 0.8f)
            val c = if (light > 0) 255 else 0
            val all = a + stain * (1 - a)
            if (all < 0.002f) return 0
            fun mix(shift: Int) = ((c * a + (tint shr shift and 255) * stain * (1 - a)) / all).toInt().coerceIn(0, 255)
            return Color.argb((all * 255 + 0.5f).toInt(), mix(16), mix(8), mix(0))
        }

        private fun Bitmap.fibres(rnd: Random) {
            val c = Canvas(this)
            val fibre = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.2f }
            repeat(70) {
                // Kept away from the edges so the paper repeats without a visible cut.
                val x = 40 + rnd.nextFloat() * (N - 80); val y = 40 + rnd.nextFloat() * (N - 80)
                fun d() = (rnd.nextFloat() - 0.5f) * 36
                fibre.color = if (it % 2 == 0) Color.argb(76, 90, 40, 30) else Color.argb(110, 255, 245, 238)
                c.drawPath(Path().apply { moveTo(x, y); quadTo(x + d(), y + d(), x + d(), y + d()) }, fibre)
            }
        }

        /** Torn leaf: mostly dust, with a few larger flakes. */
        private fun Canvas.flecks(rnd: Random) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            repeat(520) { i ->
                val r = if (i < 26) 7 + rnd.nextFloat() * 9 else 0.8f + rnd.nextFloat() * rnd.nextFloat() * 5
                val x = 20 + rnd.nextFloat() * (N - 40); val y = 20 + rnd.nextFloat() * (N - 40)
                val corners = 5 + rnd.nextInt(3)
                val flat = 0.5f + rnd.nextFloat() * 0.5f
                p.color = Color.argb(130 + rnd.nextInt(126), 255, 255, 255)
                drawPath(Path().apply {
                    for (k in 0 until corners) {
                        val a = 2 * PI.toFloat() * k / corners
                        val d = r * (0.55f + rnd.nextFloat() * 0.6f)
                        if (k == 0) moveTo(x + d * cos(a), y + d * sin(a) * flat) else lineTo(x + d * cos(a), y + d * sin(a) * flat)
                    }
                    close()
                }, p)
            }
        }

        /** The eight-pointed star and cross of old tilework. */
        private fun Canvas.stars() {
            val cell = N / 4f
            val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 4f; strokeJoin = Paint.Join.MITER }
            val thin = Paint(line).apply { strokeWidth = 1.8f; alpha = 190 }
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; alpha = 34 }
            fun star(x: Float, y: Float, r: Float) = Path().apply {
                // Two squares laid across each other; their sides cross this far from the middle.
                val inner = r * hypot(cos(PI / 4).toFloat(), (1 - cos(PI / 4)).toFloat())
                for (k in 0 until 16) {
                    val a = PI.toFloat() * k / 8
                    val d = if (k % 2 == 0) r else inner
                    if (k == 0) moveTo(x + d * cos(a), y + d * sin(a)) else lineTo(x + d * cos(a), y + d * sin(a))
                }
                close()
            }
            for (j in 0..3) for (i in 0..3) {
                val x = (i + 0.5f) * cell; val y = (j + 0.5f) * cell
                drawPath(star(x, y, cell / 2), fill)
                drawPath(star(x, y, cell / 2), line)
                drawPath(star(x, y, cell * 0.40f), thin)
                drawPath(star(x, y, cell * 0.15f), thin)
            }
            for (j in 0..4) for (i in 0..4) drawPath(star(i * cell, j * cell, cell * 0.10f), thin)
        }
    }
}
