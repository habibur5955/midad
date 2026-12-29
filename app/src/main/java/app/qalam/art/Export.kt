package app.qalam.art

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.pdf.PdfDocument
import android.util.Base64
import app.qalam.ink.*
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * What to take out of the app. Without [paper] only the ink comes, on nothing.
 * @param trimmed cut down to the ink itself, only without paper
 * @param longSide of a PNG, in pixels
 */
data class Take(val format: Format = Format.Png, val paper: Boolean = true, val trimmed: Boolean = false, val longSide: Int = 4096) {
    enum class Format(val title: String, val extension: String, val mime: String) {
        Png("Picture, PNG", "png", "image/png"), Svg("SVG", "svg", "image/svg+xml"), Pdf("PDF", "pdf", "application/pdf")
    }

    val extension get() = format.extension
    val mime get() = format.mime

    /** The part of the page that comes along, or null if there is nothing on it. */
    fun area(art: Art): Box? {
        val page = Box(0f, 0f, art.width.toFloat(), art.height.toFloat())
        if (paper) return page
        val ink = art.layers.filter { it.visible && it.opacity > 0 }.flatMap { it.strokes }.filter { it.box.touches(page) }
        if (ink.isEmpty()) return null
        if (!trimmed) return page
        return Box(
            floor(ink.minOf { it.box.l }).coerceAtLeast(0f), floor(ink.minOf { it.box.t }).coerceAtLeast(0f),
            ceil(ink.maxOf { it.box.r }).coerceAtMost(page.r), ceil(ink.maxOf { it.box.b }).coerceAtMost(page.b),
        )
    }

    fun size(area: Box): Pair<Int, Int> {
        val w = area.r - area.l; val h = area.b - area.t
        if (format != Format.Png) return w.roundToInt() to h.roundToInt()
        val s = longSide / maxOf(w, h)
        return (w * s).roundToInt().coerceAtLeast(1) to (h * s).roundToInt().coerceAtLeast(1)
    }
}

object Export {
    /** Slow; run it off the main thread. [progress] gets 0 to 1 and answers false to stop. */
    fun write(art: Art, take: Take, to: OutputStream, progress: (Float) -> Boolean) {
        val area = requireNotNull(take.area(art)) { "Nothing to export" }
        when (take.format) {
            Take.Format.Png -> png(art, take, area, to, progress)
            Take.Format.Svg -> svg(art, take, area, to, progress)
            Take.Format.Pdf -> pdf(art, take, area, to, progress)
        }
    }

    private fun go(on: Boolean) { if (!on) throw CancellationException("Export stopped") }

    private fun png(art: Art, take: Take, area: Box, to: OutputStream, progress: (Float) -> Boolean) {
        val (w, h) = take.size(area)
        val scale = w / (area.r - area.l)
        val png = PngWriter(to, w, h, clear = !take.paper)
        // A multiple of eight, so dithered shades keep their pattern from strip to strip.
        val rows = 192
        val at = (0 until h step rows).toList()
        var done = 0
        for (batch in at.chunked(Runtime.getRuntime().availableProcessors().coerceIn(2, 6))) {
            val strips = batch.parallelStream().map { y0 ->
                val n = minOf(rows, h - y0)
                val b = Bitmap.createBitmap(w, n, Bitmap.Config.ARGB_8888)
                Canvas(b).apply {
                    translate(0f, -y0.toFloat())
                    scale(scale, h / (area.b - area.t))
                    translate(-area.l, -area.t)
                    drawArt(art, take.paper, Box(area.l, area.t + y0 / scale, area.r, area.t + (y0 + n) / scale).grow(2f))
                }
                val px = IntArray(w * n)
                b.getPixels(px, 0, w, 0, 0, w, n)
                b.recycle()
                png.pack(px, n)
            }.gathered()
            strips.forEach(png::add)
            done += batch.size
            go(progress(done / at.size.toFloat()))
        }
        png.finish()
    }

    private fun svg(art: Art, take: Take, area: Box, to: OutputStream, progress: (Float) -> Boolean) {
        val out = to.bufferedWriter()
        val w = (area.r - area.l).roundToInt(); val h = (area.b - area.t).roundToInt()
        out.write("""<?xml version="1.0" encoding="UTF-8"?>""" + "\n")
        out.write("""<svg xmlns="http://www.w3.org/2000/svg" width="$w" height="$h" viewBox="${area.l.roundToInt()} ${area.t.roundToInt()} $w $h">""" + "\n")
        if (take.paper) {
            // Paper grain and photos are pictures by nature, so they come as one beneath the outlines.
            val b = Bitmap.createBitmap(art.width, art.height, Bitmap.Config.ARGB_8888)
            Canvas(b).drawGround(art)
            val jpeg = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
            b.recycle()
            out.write("""<image width="$w" height="$h" href="data:image/jpeg;base64,""")
            out.write(Base64.encodeToString(jpeg, Base64.NO_WRAP))
            out.write("\"/>\n")
        }
        val page = Box(0f, 0f, art.width.toFloat(), art.height.toFloat())
        val layers = art.layers.filter { it.visible }.map { l -> l to l.strokes.filter { it.box.touches(page) } }
        val all = layers.sumOf { it.second.size }.coerceAtLeast(1)
        val done = AtomicInteger()
        for ((l, strokes) in layers) {
            if (strokes.isEmpty()) continue
            out.write("""<g id="layer-${l.id}"${if (l.opacity < 1) " opacity=\"%.3f\"".format(java.util.Locale.ROOT, l.opacity) else ""}><title>${l.name.escaped()}</title>""" + "\n")
            for (batch in strokes.chunked(24)) {
                batch.parallelStream().map { outlines(it) }.gathered().forEach(out::write)
                go(progress(done.addAndGet(batch.size) / all.toFloat()))
            }
            out.write("</g>\n")
        }
        out.write("</svg>\n")
        out.flush()
    }

    /** The same outlines as in SVG, on a page as long as A4. Opens and prints anywhere, sharp at any size. */
    private fun pdf(art: Art, take: Take, area: Box, to: OutputStream, progress: (Float) -> Boolean) {
        val s = 842 / maxOf(area.r - area.l, area.b - area.t)
        val doc = PdfDocument()
        try {
            val sheet = doc.startPage(PdfDocument.PageInfo.Builder(((area.r - area.l) * s).roundToInt().coerceAtLeast(1), ((area.b - area.t) * s).roundToInt().coerceAtLeast(1), 1).create())
            sheet.canvas.apply {
                scale(s, s)
                translate(-area.l, -area.t)
                if (take.paper) {
                    val b = Bitmap.createBitmap(art.width, art.height, Bitmap.Config.ARGB_8888)
                    Canvas(b).drawGround(art)
                    drawBitmap(b, 0f, 0f, null)
                }
                val page = Box(0f, 0f, art.width.toFloat(), art.height.toFloat())
                clipRect(page.l, page.t, page.r, page.b)
                val layers = art.layers.filter { it.visible }.map { l -> l to l.strokes.filter { it.box.touches(page) } }
                val all = layers.sumOf { it.second.size }.coerceAtLeast(1)
                var done = 0
                for ((l, strokes) in layers) {
                    val n = if (l.opacity < 1) saveLayerAlpha(null, (l.opacity * 255).roundToInt()) else save()
                    for (batch in strokes.chunked(24)) {
                        val traced = batch.parallelStream().map { st -> parts(st).map { it to trace(st, it) } }.gathered()
                        batch.zip(traced).forEach { (st, found) ->
                            for ((part, t) in found) drawPath(t.path(), inkPaint(part.colour(st)).apply { if (part == Part.Blend) shader = Blend(st.nib, st.color).shader() })
                        }
                        done += batch.size
                        go(progress(done / all.toFloat()))
                    }
                    restoreToCount(n)
                }
            }
            doc.finishPage(sheet)
            doc.writeTo(to)
        } finally { doc.close() }
    }

    private fun String.escaped() = filter { it >= ' ' }.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private enum class Part { Body, Edge, Ring, Shade, Blend }

    /** What a stroke is made of, from the bottom up. */
    private fun parts(s: Stroke) = when (s.nib.finish) {
        Finish.Outlined -> listOf(Part.Edge, Part.Body)
        Finish.Hollow -> listOf(Part.Ring)
        Finish.Shadow -> listOf(Part.Shade, Part.Body)
        Finish.Gradient -> listOf(Part.Blend)
        else -> listOf(Part.Body)
    }

    private fun Part.colour(s: Stroke) = when (this) { Part.Edge -> contrasting(s.color); Part.Shade -> SHADE; else -> s.color }

    /** One stroke as closed curves, each filled with one plain colour. */
    private fun outlines(s: Stroke): String = buildString {
        fun hex(c: Int) = "#%06x".format(c and 0xffffff)
        for (part in parts(s)) {
            val d = trace(s, part).text()
            if (d.isEmpty()) continue
            val fill = when (part) {
                Part.Shade -> "#000\" fill-opacity=\"%.2f".format(java.util.Locale.ROOT, (SHADE ushr 24) / 255f)
                Part.Blend -> Blend(s.nib, s.color).let { b ->
                    // The same ink from the same nib always makes the same bands, so sharing a name is safe.
                    val id = "ink-%06x-%d".format(s.color and 0xffffff, (b.dy * 100).roundToInt())
                    append("""<linearGradient id="$id" gradientUnits="userSpaceOnUse" spreadMethod="reflect" x1="0" y1="0" x2="${b.dx}" y2="${b.dy}"><stop stop-color="${hex(b.color)}"/><stop offset="1" stop-color="${hex(b.other)}"/></linearGradient>""").append('\n')
                    "url(#$id)"
                }
                else -> hex(part.colour(s))
            }
            append("""<path fill="$fill" d="$d"/>""").append('\n')
        }
    }

    /** Closed curves on a fine grid, [scale] steps to a page pixel, starting from ([l], [t]). */
    private class Traced(val curves: List<Tracer.Outline>, val scale: Float, val l: Float, val t: Float) {
        fun path() = Path().apply {
            for (o in curves) {
                fun x(i: Int) = o.pts[i] / scale + l
                fun y(i: Int) = o.pts[i + 1] / scale + t
                moveTo(x(0), y(0))
                var i = 2
                while (i + 5 < o.pts.size) { cubicTo(x(i), y(i), x(i + 2), y(i + 2), x(i + 4), y(i + 4)); i += 6 }
                close()
            }
        }
    }

    private fun trace(s: Stroke, part: Part): Traced {
        val b = s.box.grow(1f)
        val w = b.r - b.l; val h = b.b - b.t
        // Fine enough for the detail it was written with; very large strokes have less need of it.
        val scale = minOf(4 / s.nib.unit.coerceAtLeast(0.05f), sqrt(24e6f / (w * h)))
        val pw = ceil(w * scale).toInt(); val ph = ceil(h * scale).toInt()
        val bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ALPHA_8)
        Canvas(bmp).apply {
            scale(scale, scale)
            translate(-b.l, -b.t)
            val path = Path().apply { addHulls(s.hulls, EVERYWHERE) }
            if (part == Part.Edge || part == Part.Ring) drawPath(path, edgePaint(s.nib, Color.BLACK))
            if (part == Part.Ring) drawPath(path, inkPaint(Color.BLACK).apply { blendMode = BlendMode.CLEAR })
            if (part == Part.Body || part == Part.Shade || part == Part.Blend) drawPath(path, inkPaint(Color.BLACK).apply {
                if (s.nib.finish == Finish.Dry) shader = Grain.fine
                if (s.nib.finish == Finish.Chalk) shader = Grain.coarse
            })
            for (c in s.cuts) drawPath(Path().apply { addHulls(c.hulls, EVERYWHERE) }, inkPaint(Color.BLACK).apply { blendMode = BlendMode.DST_OUT })
        }
        val bytes = ByteArray(bmp.rowBytes * ph)
        bmp.copyPixelsToBuffer(ByteBuffer.wrap(bytes))
        val stride = bmp.rowBytes
        bmp.recycle()
        val grainy = s.nib.finish == Finish.Dry || s.nib.finish == Finish.Chalk
        val found = Tracer.trace(bytes, pw, ph, stride, if (grainy) 0.6f else 0.3f, if (grainy) 14f else 3f)
        val fall = if (part == Part.Shade) s.nib.shade else 0f
        return Traced(found, scale, b.l + fall, b.t + fall * SHADE_DOWN)
    }

    private fun Traced.text(): String {
        return buildString {
            for (o in curves) {
                // Steps between rounded places, not rounded steps, so errors never add up.
                fun x(i: Int) = ((o.pts[i] / scale + l) * 100).roundToInt()
                fun y(i: Int) = ((o.pts[i + 1] / scale + t) * 100).roundToInt()
                var px = x(0); var py = y(0)
                append('M').num(px).gap(py).num(py)
                var i = 2
                while (i + 5 < o.pts.size) {
                    val p = IntArray(6) { k -> if (k % 2 == 0) x(i + k) - px else y(i + k - 1) - py }
                    if (p[0] == 0 && p[1] == 0 && p[2] == p[4] && p[3] == p[5]) {
                        append('l').num(p[4]).gap(p[5]).num(p[5])
                    } else {
                        append('c').num(p[0])
                        for (k in 1..5) gap(p[k]).num(p[k])
                    }
                    px += p[4]; py += p[5]
                    i += 6
                }
                append('z')
            }
        }
    }

    /** Hundredths, written as short as SVG allows. */
    private fun StringBuilder.num(v: Int): StringBuilder {
        if (v < 0) append('-')
        val a = kotlin.math.abs(v)
        if (a >= 100 || a == 0) append(a / 100)
        if (a % 100 != 0) {
            append('.').append(a % 100 / 10)
            if (a % 10 != 0) append(a % 10)
        }
        return this
    }

    private fun StringBuilder.gap(next: Int) = if (next < 0) this else append(' ')
}
