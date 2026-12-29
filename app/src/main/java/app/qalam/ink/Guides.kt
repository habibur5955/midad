package app.qalam.ink

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Writing lines measured in nuqtas, the dots a nib makes, which is how the scripts give their
 * proportions. Shown while writing and never part of the finished picture.
 *
 * @param above nuqtas from the baseline up to the top of the alif
 * @param below nuqtas from the baseline down to the lowest tail
 * @param gap nuqtas between one line of writing and the next
 * @param shift moves all lines down, as a share of one line of writing
 * @param slope degrees by which the lines climb towards the right
 * @param latin measures in nib widths instead, as Latin scripts do: [above] is then the tallest letters
 * @param waist nib widths from the baseline to the top of a small x, Latin only; 0 for none
 * @param slant how far Latin letters lean from upright, in degrees
 */
data class Guides(
    val on: Boolean = false,
    val followsNib: Boolean = true,
    val above: Int = 7,
    val below: Int = 4,
    val gap: Int = 1,
    val dots: Boolean = true,
    val columns: Boolean = false,
    val nibPx: Float = 60f,
    val angle: Float = 55f,
    val slope: Float = 0f,
    val shift: Float = 0f,
    val strength: Float = 0.65f,
    val latin: Boolean = false,
    val waist: Int = 5,
    val slant: Float = 0f,
) {
    /** Height of one nuqta: a square as wide as the nib, standing at the nib's angle. */
    val unit: Float get() = if (latin) nibPx.coerceAtLeast(3f) else (angle * PI.toFloat() / 180).let { nibPx * (sin(it) + cos(it)) }.coerceAtLeast(3f)

    /** From one baseline to the next. */
    val pitch: Float get() = (above + below + gap) * unit
}

/** Draws in page coordinates; [scale] is the zoom, so lines stay thin at any size. */
fun Canvas.drawGuides(art: Art, scale: Float, density: Float) {
    val g = art.guides
    if (!g.on) return
    val u = g.unit
    val reach = hypot(art.width.toFloat(), art.height.toFloat()) / 2
    val tint = if (art.tone < 0.35f) 0xFFB9D4FF.toInt() else 0xFF1F4FA8.toInt()
    fun pen(alpha: Float, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        this.alpha = (255 * alpha * g.strength).toInt()
        style = Paint.Style.STROKE
        strokeWidth = width * density / scale
    }
    val base = pen(1f, 1.4f); val limit = pen(0.7f, 0.9f); val fine = pen(0.32f, 0.7f); val dot = pen(0.75f, 0.9f)
    // Too small to tell apart at this zoom, they would only make a grey haze.
    val fineShows = u * scale > 5 * density
    val n = save()
    clipRect(0f, 0f, art.width.toFloat(), art.height.toFloat())
    translate(art.width / 2f, art.height / 2f)
    rotate(-g.slope)
    fun level(y: Float, p: Paint) = drawLine(-reach, y, reach, y, p)

    if (g.columns && fineShows) {
        val k = ceil(reach / u).toInt()
        // Slanted lines stand further apart, and lean the way the letters do.
        val lean = if (g.latin) reach * kotlin.math.tan(g.slant * PI.toFloat() / 180) else 0f
        val step = if (g.latin) 3 else 1
        for (i in -2 * k..2 * k step step) drawLine(i * u - lean, reach, i * u + lean, -reach, fine)
    }
    val a = g.angle * PI.toFloat() / 180
    val nuqta = Path().apply {
        // A square turned by the nib's angle, around the origin.
        val c = cos(a) * g.nibPx / 2; val s = sin(a) * g.nibPx / 2
        moveTo(c + s, -s + c); lineTo(c - s, -s - c); lineTo(-c - s, s - c); lineTo(-c + s, s + c); close()
    }
    val rows = ceil(reach / g.pitch).toInt() + 1
    val apart = (if (g.latin) 24 else 12) * u
    for (r in -rows..rows) {
        val y = (r + g.shift) * g.pitch
        if (y - g.above * u > reach || y + g.below * u < -reach) continue
        if (fineShows) for (i in 1 - g.below until g.above) if (i != 0) level(y - i * u, fine)
        level(y, base)
        level(y - g.above * u, limit)
        if (g.below > 0) level(y + g.below * u, limit)
        if (g.latin && g.waist in 1 until g.above) level(y - g.waist * u, base)
        if (g.dots && u * scale > 3 * density) {
            // The alif's height counted out in dots, once per stretch of the line.
            val k = ceil(reach / apart).toInt()
            for (c in -k..k) for (i in 0 until g.above) {
                val m = save()
                if (g.latin) {
                    // Nib widths stacked in steps, left and right, the way scribes measure a letter.
                    val l = (c + 0.5f) * apart + if (i % 2 == 0) 0f else u
                    drawRect(l, y - (i + 1) * u, l + u, y - i * u, dot)
                } else {
                    translate((c + 0.5f) * apart, y - (i + 0.5f) * u)
                    drawPath(nuqta, dot)
                }
                restoreToCount(m)
            }
        }
    }
    restoreToCount(n)
}

/** How light the ground is, from 0 to 1, so guides can stand out from it. */
val Art.tone: Float
    get() {
        val p = Color.luminance(paper.color)
        val look = photo ?: return p
        val lit = Color.luminance(look.photo.average).let { if (look.light > 0) it + (1 - it) * look.light else it * (1 + look.light) }
        return p + (lit - p) * (1 - look.fade)
    }
