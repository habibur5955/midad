package app.qalam.ink

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.random.Random

fun Path.addHull(h: Hull) {
    val p = h.pts
    moveTo(p[0], p[1])
    for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1])
    close()
}

fun Path.addHulls(v: HullList.View, b: Box) {
    for (i in 0 until v.count) v.items[i]!!.let { if (it.intersects(b.l, b.t, b.r, b.b)) addHull(it) }
}

fun inkPaint(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

fun Viewport.matrix() = Matrix().apply {
    setScale(scale, scale)
    postRotate(Math.toDegrees(turn.toDouble()).toFloat())
    postTranslate(x, y)
}

/** Stream.toList is only there from Android 14 on. */
internal fun <T> java.util.stream.Stream<T>.gathered(): List<T> = collect(java.util.stream.Collectors.toList())

internal val EVERYWHERE = Box(-1e9f, -1e9f, 1e9f, 1e9f)

/** Draws ink pieces already gathered in [path] in the look the nib asks for. Software canvases only. */
fun Canvas.drawInk(path: Path, nib: Nib, color: Int) {
    when (nib.finish) {
        Finish.Solid -> drawPath(path, inkPaint(color))
        Finish.Dry -> drawPath(path, inkPaint(color).apply { shader = Grain.fine; setShaderColor(color) })
        Finish.Chalk -> drawPath(path, inkPaint(color).apply { shader = Grain.coarse; setShaderColor(color) })
        Finish.Outlined -> {
            drawPath(path, edgePaint(nib, contrasting(color)))
            drawPath(path, inkPaint(color))
        }
        Finish.Shadow -> {
            val n = save()
            translate(nib.shade, nib.shade * SHADE_DOWN)
            drawPath(path, inkPaint(SHADE))
            restoreToCount(n)
            drawPath(path, inkPaint(color))
        }
        Finish.Gradient -> drawPath(path, inkPaint(color).apply { shader = Blend(nib, color).shader() })
        Finish.Hollow -> {
            val b = RectF().also { path.computeBounds(it, false); it.inset(-nib.border - 2, -nib.border - 2) }
            val n = saveLayer(b, null)
            drawPath(path, edgePaint(nib, color))
            drawPath(path, inkPaint(Color.BLACK).apply { blendMode = BlendMode.CLEAR })
            restoreToCount(n)
        }
    }
}

/** Black, faint enough to darken any paper without hiding it. */
internal const val SHADE = 0x4D000000

/** Ink that runs from its own colour to a lighter or deeper one and back, in bands that lie across the page. */
internal class Blend(nib: Nib, val color: Int) {
    val dx = nib.widthPx * 1.4f
    val dy = nib.widthPx * 4.2f
    val other: Int

    init {
        val hsv = FloatArray(3).also { Color.colorToHSV(color, it) }
        val light = Color.luminance(color) > 0.35f
        hsv[0] = (hsv[0] + 24) % 360
        hsv[1] = if (light) (hsv[1] + 0.25f).coerceAtMost(1f) else hsv[1] * 0.8f
        hsv[2] = if (light) hsv[2] * 0.62f else hsv[2] + (1 - hsv[2]) * 0.6f
        other = Color.HSVToColor(hsv)
    }

    fun shader(): Shader = android.graphics.LinearGradient(0f, 0f, dx, dy, color, other, Shader.TileMode.MIRROR)
}

private fun Paint.setShaderColor(color: Int) {
    // The grain is a white bitmap with holes; the filter dyes it with the ink.
    colorFilter = android.graphics.BlendModeColorFilter(color, BlendMode.SRC_IN)
}

internal fun edgePaint(nib: Nib, color: Int) = inkPaint(color).apply {
    style = Paint.Style.FILL_AND_STROKE
    strokeWidth = nib.border * 2
    strokeJoin = Paint.Join.ROUND
}

/** A dark edge for light and coloured inks, a light one for dark inks. */
internal fun contrasting(color: Int) =
    if (Color.luminance(color) > 0.03f) 0xFF16121C.toInt() else 0xFFFFF8F2.toInt()

/** [ink] can be less than all of the stroke, while it is being replayed. */
internal fun Canvas.drawStroke(s: Stroke, region: Box, ink: HullList.View? = null) {
    if (!s.box.touches(region)) return
    val path = Path().apply { addHulls(ink ?: s.hulls, region.grow(s.margin)) }
    if (path.isEmpty) return
    val cuts = s.cuts.filter { it.box.touches(region.grow(s.margin)) && it.box.touches(s.box) }
    if (cuts.isEmpty()) {
        drawInk(path, s.nib, s.color)
        return
    }
    // The eraser may only reach the stroke it was used on, so that stroke is made up on its own.
    val b = s.box
    fun cut(draw: () -> Unit) {
        val m = s.margin
        val n = saveLayer(maxOf(b.l, region.l) - m, maxOf(b.t, region.t) - m, minOf(b.r, region.r) + m, minOf(b.b, region.b) + m, null)
        draw()
        for (c in cuts) drawPath(Path().apply { addHulls(c.hulls, region.grow(m)) }, inkPaint(Color.BLACK).apply { blendMode = BlendMode.DST_OUT })
        restoreToCount(n)
    }
    if (s.nib.finish == Finish.Shadow) {
        // What was rubbed out casts no shadow either.
        val n = save()
        translate(s.nib.shade, s.nib.shade * SHADE_DOWN)
        cut { drawPath(path, inkPaint(SHADE)) }
        restoreToCount(n)
        cut { drawPath(path, inkPaint(s.color)) }
    } else {
        cut { drawInk(path, s.nib, s.color) }
    }
}

/** Paper tooth, as holes in otherwise white bitmaps, fixed to the page. */
internal object Grain {
    val fine: Shader by lazy { make(3, 128, 256, -0.80f, 5f) }
    val coarse: Shader by lazy { make(11, 128, 256, -0.22f, 2.6f) }

    private fun make(seed: Int, cells1: Int, cells2: Int, level: Float, gain: Float): Shader {
        val size = 512
        val n = FloatArray(size * size)
        val rnd = Random(seed)
        addNoise(n, size, cells1.coerceAtMost(size / 4), 0.6f, rnd)
        addNoise(n, size, cells2, 0.6f, rnd)
        val px = IntArray(n.size) { i ->
            val a = ((n[i] - level) * gain + 0.5f).coerceIn(0f, 1f)
            Color.argb((a * 255).toInt(), 255, 255, 255)
        }
        val bmp = Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
        return BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply { if (Build.VERSION.SDK_INT >= 33) filterMode = BitmapShader.FILTER_MODE_LINEAR }
    }
}

/**
 * Draws part of the stroke in progress. Software, then a bitmap: drawing these paths straight on
 * the GPU lost edge smoothing in testing, so live ink looked jagged. With [replace], whatever was in
 * the area before is overwritten.
 *
 * An eraser, or ink going under another layer, changes how the layers add up. There the whole stack
 * is put together again within the outline of the stroke, from [pages] when [quick] or the page is
 * at actual size, and otherwise from the strokes themselves, which stay sharp when zoomed in.
 */
internal fun Canvas.drawLive(
    path: Path, nib: Nib, color: Int, erases: Boolean, art: Art, pages: PageTiles, view: Viewport, area: Box, density: Float,
    width: Int, height: Int, replace: Boolean, quick: Boolean = false,
) {
    val l = floor(area.l).toInt().coerceAtLeast(0)
    val t = floor(area.t).toInt().coerceAtLeast(0)
    val r = ceil(area.r).toInt().coerceAtMost(width)
    val b = ceil(area.b).toInt().coerceAtMost(height)
    if (r <= l || b <= t) return
    val active = art.active
    val above = art.layers.dropWhile { it !== active }.drop(1).any { it.visible && it.strokes.isNotEmpty() }
    val bmp = Bitmap.createBitmap(r - l, b - t, Bitmap.Config.ARGB_8888)
    Canvas(bmp).apply {
        translate(-l.toFloat(), -t.toFloat())
        concat(view.matrix())
        clipRect(0f, 0f, art.width.toFloat(), art.height.toFloat())
        if (!erases && !above && active.opacity == 1f) {
            drawInk(path, nib, color)
        } else {
            // A little wider than the ink, so its soft edge is smoothed once, not twice.
            drawPath(path, inkPaint(Color.BLACK).apply { style = Paint.Style.FILL_AND_STROKE; strokeWidth = 2 * nib.reach + 4 / view.scale })
            val whole = saveLayer(null, Paint().apply { blendMode = BlendMode.SRC_IN })
            drawGround(art)
            drawGuides(art, view.scale, density)
            val region = view.toPage(Box(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat())).grow(1f)
            if (quick || view.isPlain) pages.sync(art)
            for (layer in art.layers) {
                if (!layer.visible) continue
                val n = saveLayerAlpha(null, (layer.opacity * 255).toInt())
                if (quick || view.isPlain) pages.drawInk(this, layer.id, region, smooth = !view.isPlain)
                else layer.strokes.forEach { drawStroke(it, region) }
                if (layer === active) {
                    if (erases) drawPath(path, inkPaint(Color.BLACK).apply { blendMode = BlendMode.DST_OUT }) else drawInk(path, nib, color)
                }
                restoreToCount(n)
            }
            restoreToCount(whole)
        }
    }
    drawBitmap(bmp, l.toFloat(), t.toFloat(), Paint().apply { if (replace) blendMode = BlendMode.SRC })
}

private const val TILE = 512

private fun key(x: Int, y: Int) = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)

private fun tilesUnder(b: Box, w: Int, h: Int, out: MutableSet<Long>) {
    val x0 = floor(b.l / TILE).toInt().coerceAtLeast(0); val x1 = floor(b.r / TILE).toInt().coerceAtMost((w - 1) / TILE)
    val y0 = floor(b.t / TILE).toInt().coerceAtLeast(0); val y1 = floor(b.b / TILE).toInt().coerceAtMost((h - 1) / TILE)
    for (y in y0..y1) for (x in x0..x1) out.add(key(x, y))
}

/**
 * Every layer at page resolution, in tiles so an edit only touches the ink under it. Used directly
 * at 100%, and while the page is being moved. Belongs to one thread at a time.
 */
class PageTiles {
    private var shown: Art? = null
    private val layers = HashMap<Int, HashMap<Long, Bitmap>>()

    fun sync(art: Art) {
        val old = shown
        if (old === art) return
        if (old != null && (old.width != art.width || old.height != art.height)) {
            layers.clear()
            shown = null
            return sync(art)
        }
        val page = Box(0f, 0f, art.width.toFloat(), art.height.toFloat())
        layers.keys.retainAll(art.layers.map { it.id }.toSet())
        for (l in art.layers) {
            val tiles = layers.getOrPut(l.id) { HashMap() }
            val change = Change.between(old?.layer(l.id)?.strokes.orEmpty(), l.strokes)
            // In blocks, so that a stroke's ink is still at hand for every tile it crosses.
            for (block in change.added.chunked(BLOCK)) {
                val work = HashMap<Long, MutableList<Stroke>>()
                for (s in block) for (k in LinkedHashSet<Long>().also { tilesUnder(s.box, art.width, art.height, it) }) work.getOrPut(k) { ArrayList() }.add(s)
                if (block.size > 2) block.parallelStream().forEach { it.hulls }
                paint(tiles, work, page)
            }
            val work = HashMap<Long, MutableList<Stroke>>()
            val stale = LinkedHashSet<Long>()
            change.redraw.forEach { tilesUnder(it, art.width, art.height, stale) }
            for (k in stale) {
                tiles.remove(k)
                val region = region(k)
                val here = l.strokes.filter { it.box.touches(region) }
                if (here.size > 8) here.parallelStream().forEach { it.hulls }
                if (here.isNotEmpty()) work[k] = here.toMutableList()
            }
            paint(tiles, work, page)
        }
        shown = art
    }

    private fun paint(tiles: HashMap<Long, Bitmap>, work: Map<Long, List<Stroke>>, page: Box) {
        for (k in work.keys) tiles.getOrPut(k, ::blank)
        fun ink(e: Map.Entry<Long, List<Stroke>>) = paint(tiles.getValue(e.key), e.key, page, e.value)
        // Each tile is its own bitmap, so they can all be inked at once.
        if (work.size > 2) work.entries.parallelStream().forEach(::ink) else work.entries.forEach(::ink)
    }

    fun draw(canvas: Canvas, art: Art, smooth: Boolean) {
        for (l in art.layers) if (l.visible) drawInk(canvas, l.id, EVERYWHERE, smooth, (l.opacity * 255).toInt())
    }

    /** One layer's ink, as far as it touches [region]. */
    fun drawInk(canvas: Canvas, layer: Int, region: Box, smooth: Boolean, alpha: Int = 255) {
        val paint = Paint().apply { isFilterBitmap = smooth; this.alpha = alpha }
        val src = Rect(GUTTER, GUTTER, GUTTER + TILE, GUTTER + TILE)
        for ((k, bmp) in layers[layer].orEmpty()) {
            val x = (k shr 32).toInt() * TILE.toFloat(); val y = k.toInt() * TILE.toFloat()
            if (region.touches(Box(x, y, x + TILE, y + TILE))) canvas.drawBitmap(bmp, src, RectF(x, y, x + TILE, y + TILE), paint)
        }
    }

    private fun blank() = Bitmap.createBitmap(TILE + 2 * GUTTER, TILE + 2 * GUTTER, Bitmap.Config.ARGB_8888)

    private fun region(k: Long): Box {
        val l = (k shr 32).toInt() * TILE.toFloat(); val t = k.toInt() * TILE.toFloat()
        return Box(l - GUTTER, t - GUTTER, l + TILE + GUTTER, t + TILE + GUTTER)
    }

    private fun paint(bmp: Bitmap, k: Long, page: Box, strokes: List<Stroke>) {
        val b = region(k)
        Canvas(bmp).apply {
            translate(-b.l, -b.t)
            clipRect(page.l, page.t, page.r, page.b)
            strokes.forEach { drawStroke(it, b) }
        }
    }

    private companion object {
        /** A pixel of neighbouring ink around each tile, so no seams show when the page is scaled. */
        const val GUTTER = 1
        const val BLOCK = 240
    }
}

/** The whole picture redrawn from its strokes for one exact view, so zoomed-in edges stay sharp. */
class SharpTiles private constructor(val view: Viewport, private var art: Art, private val sw: Int, private val sh: Int) {
    private val tiles = HashMap<Long, Bitmap>()
    private val toScreen = view.matrix()

    fun sync(next: Art) {
        val old = art
        if (old === next) return
        art = next
        val stale = LinkedHashSet<Long>()
        fun look(a: Art) = a.layers.map { Triple(it.id, it.visible, it.opacity) }
        if (look(old) != look(next)) {
            tilesUnder(Box(0f, 0f, sw.toFloat(), sh.toFloat()), sw, sh, stale)
        } else {
            val top = next.layers.lastOrNull { it.visible }
            for (l in next.layers) {
                if (!l.visible) continue
                val change = Change.between(old.layer(l.id)!!.strokes, l.strokes)
                for (s in change.added) {
                    val under = LinkedHashSet<Long>().also { tilesUnder(view.toScreen(s.box), sw, sh, it) }
                    // On top of everything, new ink can simply be added; otherwise its tiles are redrawn.
                    if (l === top && l.opacity == 1f && under.none { it in stale }) {
                        for (k in under) {
                            val b = tiles.getOrPut(k) { Bitmap.createBitmap(TILE, TILE, Bitmap.Config.ARGB_8888) }
                            onTile(b, k) { region -> drawStroke(s, region) }
                        }
                    } else {
                        stale += under
                    }
                }
                change.redraw.forEach { tilesUnder(view.toScreen(it), sw, sh, stale) }
            }
        }
        render(stale.toList()) { false }
    }

    fun draw(canvas: Canvas) {
        for ((k, b) in tiles) canvas.drawBitmap(b, (k shr 32).toInt() * TILE.toFloat(), k.toInt() * TILE.toFloat(), null)
    }

    private fun render(keys: List<Long>, abandoned: () -> Boolean) {
        val done = keys.parallelStream().map { k -> k to if (abandoned()) null else renderTile(k) }.gathered()
        for ((k, b) in done) if (b == null) tiles.remove(k) else tiles[k] = b
    }

    private fun renderTile(k: Long): Bitmap? {
        val l = (k shr 32).toInt() * TILE.toFloat(); val t = k.toInt() * TILE.toFloat()
        val region = view.toPage(Box(l, t, l + TILE, t + TILE)).grow(1f)
        val work = art.layers.filter { it.visible }
            .map { layer -> layer to layer.strokes.filter { it.box.touches(region) } }
            .filter { (_, strokes) -> strokes.isNotEmpty() }
        if (work.isEmpty()) return null
        val bmp = Bitmap.createBitmap(TILE, TILE, Bitmap.Config.ARGB_8888)
        onTile(bmp, k) { for ((layer, strokes) in work) drawLayer(layer, strokes, region) }
        return bmp
    }

    private inline fun onTile(bmp: Bitmap, k: Long, draw: Canvas.(Box) -> Unit) {
        val l = (k shr 32).toInt() * TILE.toFloat(); val t = k.toInt() * TILE.toFloat()
        Canvas(bmp).apply {
            translate(-l, -t)
            concat(toScreen)
            clipRect(0f, 0f, art.width.toFloat(), art.height.toFloat())
            draw(view.toPage(Box(l, t, l + TILE, t + TILE)).grow(1f))
        }
    }

    companion object {
        /** Slow; run it off the main threads. Gives up early once [abandoned] says so. */
        fun build(view: Viewport, art: Art, sw: Int, sh: Int, abandoned: () -> Boolean): SharpTiles? {
            val s = SharpTiles(view, art, sw, sh)
            val all = LinkedHashSet<Long>()
            tilesUnder(view.toScreen(Box(0f, 0f, art.width.toFloat(), art.height.toFloat())), sw, sh, all)
            s.render(all.toList(), abandoned)
            return s.takeUnless { abandoned() }
        }
    }
}

internal fun Canvas.drawLayer(layer: Layer, strokes: List<Stroke>, region: Box) {
    // Opacity must apply to the layer as a whole.
    val n = if (layer.opacity < 1f) saveLayerAlpha(null, (layer.opacity * 255).toInt()) else save()
    strokes.forEach { drawStroke(it, region) }
    restoreToCount(n)
}

/** Draws the finished picture, without guides, in page coordinates, as far as it touches [region]. */
fun Canvas.drawArt(art: Art, paper: Boolean, region: Box = EVERYWHERE) {
    val n = save()
    clipRect(0f, 0f, art.width.toFloat(), art.height.toFloat())
    if (paper) drawGround(art)
    for (l in art.layers) if (l.visible) drawLayer(l, l.strokes.filter { it.box.touches(region) }, region)
    restoreToCount(n)
}

/** A small picture of the work, or of [area] of it, for the gallery and previews. */
fun Art.toBitmap(longSide: Int, paper: Boolean = true, area: Box = Box(0f, 0f, width.toFloat(), height.toFloat())): Bitmap {
    val w = area.r - area.l; val h = area.b - area.t
    val scale = longSide / maxOf(w, h)
    val bw = (w * scale).toInt().coerceAtLeast(1); val bh = (h * scale).toInt().coerceAtLeast(1)
    val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
    // Bands side by side, each on its own bitmap, as two threads may not share one.
    val band = (bh / 6 + 7) / 8 * 8
    val out = Canvas(bmp)
    (0 until bh step band.coerceAtLeast(8)).toList().parallelStream().map { y ->
        val n = minOf(band.coerceAtLeast(8), bh - y)
        val b = Bitmap.createBitmap(bw, n, Bitmap.Config.ARGB_8888)
        Canvas(b).apply {
            translate(0f, -y.toFloat())
            scale(scale, scale)
            translate(-area.l, -area.t)
            drawArt(this@toBitmap, paper, Box(area.l, area.t + y / scale, area.r, area.t + (y + n) / scale).grow(1 / scale + 1))
        }
        y to b
    }.gathered().forEach { (y, b) -> out.drawBitmap(b, 0f, y.toFloat(), null) }
    return bmp
}

/** Strokes picked up off the page as one picture, so they can be moved about without being redrawn. */
class Lift(strokes: List<Stroke>, scale: Float) {
    private val box = Frame.around(strokes, 2f).let { Box(it.x - it.hw, it.y - it.hh, it.x + it.hw, it.y + it.hh) }
    private val picture: Bitmap

    init {
        val w = box.r - box.l; val h = box.b - box.t
        val fit = minOf(scale, 4000 / maxOf(w, h), kotlin.math.sqrt(12e6f / (w * h)))
        picture = Bitmap.createBitmap(ceil(w * fit).toInt().coerceAtLeast(1), ceil(h * fit).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        Canvas(picture).apply {
            scale(picture.width / w, picture.height / h)
            translate(-box.l, -box.t)
            strokes.forEach { drawStroke(it, EVERYWHERE) }
        }
    }

    fun draw(canvas: Canvas, by: Viewport, opacity: Float) {
        val n = canvas.save()
        canvas.concat(by.matrix())
        canvas.drawBitmap(picture, null, RectF(box.l, box.t, box.r, box.b), Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = (opacity * 255).toInt() })
        canvas.restoreToCount(n)
    }
}
