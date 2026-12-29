package app.qalam.pens

import android.content.Context
import app.qalam.ink.AngleMode
import app.qalam.ink.Finish
import app.qalam.ink.Nib
import app.qalam.ink.NibMode
import app.qalam.ink.NibShape
import app.qalam.ink.Paper
import app.qalam.ink.Texture
import org.json.JSONArray
import org.json.JSONObject

/**
 * How the nib is cut and held for each script, and the art pens. These are starting points taken
 * from common practice, meant to be tuned by eye.
 *
 * [sample] is a short stroke typical of the pen, as cubic curves in a unit box, used for its picture.
 */
enum class Family(
    val title: String,
    val arabic: String?,
    val widthMm: Float,
    val angle: Float,
    val thickness: Float,
    val cornerCut: Float,
    val minWidth: Float,
    val firmness: Float,
    val follow: Float,
    val shape: NibShape = NibShape.Flat,
    val finish: Finish = Finish.Solid,
    val modes: List<NibMode> = NibMode.entries,
    val sample: FloatArray = WAVE,
    val sampleNib: Float = 0.26f,
    val latin: Lines? = null,
) {
    /** Tall and formal: sharp corners, long needle tails. */
    Thuluth("Thuluth", "ثلث", 5f, 55f, 0.10f, 0.18f, 0.04f, 1.8f, 0.6f, sample = floatArrayOf(
        .74f, .14f, .84f, .50f, .74f, .84f, .48f, .84f, .24f, .84f, .16f, .52f, .24f, .20f)),

    /** Display Thuluth: a very broad, razor-thin nib for a single great word. */
    Jali("Jali", "جلي", 12f, 58f, 0.045f, 0.10f, 0.02f, 1.9f, 0.5f, sampleNib = 0.52f, sample = floatArrayOf(
        .90f, .30f, .92f, .62f, .74f, .70f, .52f, .66f, .34f, .62f, .16f, .52f, .10f, .26f)),

    /** Small, even book hand: little contrast, steady nib. */
    Naskh("Naskh", "نسخ", 3f, 50f, 0.16f, 0.30f, 0.16f, 1.5f, 0.3f, sampleNib = 0.17f, sample = floatArrayOf(
        .84f, .34f, .88f, .66f, .74f, .68f, .50f, .68f, .26f, .68f, .12f, .66f, .16f, .36f)),

    /** Flowing court hand: soft corners, big swells, a nib that rolls freely. */
    Diwani("Diwani", "ديواني", 3.5f, 38f, 0.12f, 0.45f, 0.03f, 2.1f, 0.8f, sampleNib = 0.22f, sample = floatArrayOf(
        .88f, .30f, .66f, .06f, .44f, .22f, .58f, .46f, .78f, .80f, .40f, 1.0f, .10f, .62f)),

    /** Quick everyday hand: short, blunt, heavy strokes. */
    Ruqah("Ruqah", "رقعة", 4f, 45f, 0.24f, 0.34f, 0.22f, 1.4f, 0.4f, sampleNib = 0.26f, sample = floatArrayOf(
        .82f, .30f, .82f, .48f, .76f, .54f, .62f, .56f, .46f, .58f, .30f, .64f, .16f, .72f)),

    /** Hanging Persian hand: steep nib, so sweeps are broad and uprights are fine. */
    Farsi("Farsi", "فارسي", 5f, 70f, 0.06f, 0.25f, 0.03f, 2.0f, 0.6f, sampleNib = 0.30f, sample = floatArrayOf(
        .95f, .30f, .90f, .52f, .72f, .72f, .48f, .70f, .28f, .68f, .10f, .54f, .05f, .26f)),

    /** Square and architectural: the same weight in every direction, with square ends. */
    Kufi("Kufi", "كوفي", 4f, 0f, 1f, 0f, 0.35f, 1.2f, 0f, sampleNib = 0.18f, sample = floatArrayOf(
        .82f, .18f, .82f, .40f, .82f, .60f, .82f, .76f, .60f, .76f, .40f, .76f, .20f, .76f, .20f, .62f, .20f, .52f, .20f, .40f)),

    /** North African: a round, worn nib and deep open bowls. */
    Maghribi("Maghribi", "مغربي", 3f, 40f, 0.62f, 0.5f, 0.25f, 1.4f, 0.3f, NibShape.Oval, sampleNib = 0.13f, sample = floatArrayOf(
        .78f, .16f, .98f, 1.06f, .10f, 1.10f, .20f, .22f)),

    /** Lively modern hand: leaning nib, strokes that flare and vanish. */
    Sunbuli("Sunbuli", "سنبلي", 4.5f, 28f, 0.05f, 0.30f, 0.02f, 2.4f, 0.9f, sampleNib = 0.32f, sample = floatArrayOf(
        .84f, .12f, .86f, .56f, .70f, .66f, .50f, .56f, .32f, .48f, .16f, .60f, .12f, .90f)),

    /** Quick, slightly slanted Renaissance hand; the usual place to begin. */
    Italic("Italic", null, 3.5f, 45f, 0.06f, 0.12f, 0.35f, 1.5f, 0.2f, sampleNib = 0.17f, latin = Lines(5, 9, 4, 7f), sample = floatArrayOf(
        .36f, .16f, .34f, .40f, .31f, .62f, .28f, .84f, .31f, .60f, .44f, .22f, .62f, .16f, .76f, .13f, .72f, .34f, .69f, .54f, .66f, .74f, .66f, .90f, .80f, .74f)),

    /** Round, upright bookhand built from circles. */
    Foundational("Foundational", null, 3.5f, 30f, 0.07f, 0.15f, 0.35f, 1.5f, 0.2f, sampleNib = 0.18f, latin = Lines(4, 7, 3, 0f), sample = floatArrayOf(
        .70f, .26f, .60f, .10f, .28f, .12f, .24f, .48f, .22f, .86f, .54f, .98f, .74f, .72f)),

    /** Early medieval capitals with a nearly flat nib. */
    Uncial("Uncial", null, 3.5f, 15f, 0.06f, 0.15f, 0.35f, 1.5f, 0.2f, sampleNib = 0.19f, latin = Lines(4, 5, 1, 0f), sample = floatArrayOf(
        .30f, .14f, .48f, .10f, .80f, .28f, .76f, .58f, .72f, .92f, .30f, .92f, .26f, .60f, .24f, .36f, .44f, .28f, .62f, .38f)),

    /** Gothic: dense upright strokes with diamond feet. */
    Blackletter("Blackletter", null, 4f, 42f, 0.05f, 0.05f, 0.40f, 1.4f, 0.1f, sampleNib = 0.20f, latin = Lines(5, 7, 2, 0f), sample = floatArrayOf(
        .30f, .18f, .34f, .22f, .38f, .26f, .42f, .30f, .42f, .44f, .42f, .58f, .42f, .72f, .46f, .76f, .52f, .82f, .56f, .86f)),

    /** Roman capitals, as cut in stone but written. */
    Capitals("Capitals", null, 4f, 28f, 0.07f, 0.12f, 0.35f, 1.5f, 0.2f, sampleNib = 0.17f, latin = Lines(0, 7, 0, 0f), sample = floatArrayOf(
        .70f, .22f, .58f, .06f, .32f, .10f, .34f, .30f, .36f, .50f, .72f, .48f, .72f, .70f, .72f, .94f, .42f, .96f, .30f, .78f)),

    /** Rough reed low on ink: starts full, then streaks. */
    DryReed("Dry reed", null, 9f, 50f, 0.10f, 0.2f, 0.10f, 1.6f, 0.4f, finish = Finish.Dry, sampleNib = 0.46f),

    /** Soft pointed brush: whispers when light, floods when pressed. */
    Brush("Brush", null, 8f, 50f, 0.58f, 0.5f, 0.03f, 2.2f, 0.8f, NibShape.Oval, modes = listOf(NibMode.Pressure), sampleNib = 0.42f),

    DryBrush("Dry brush", null, 12f, 35f, 0.40f, 0.5f, 0.12f, 1.8f, 0.7f, NibShape.Oval, Finish.Dry, listOf(NibMode.Pressure), sampleNib = 0.55f),

    Chalk("Chalk", null, 6f, 45f, 0.45f, 0.4f, 0.30f, 1.3f, 0.3f, finish = Finish.Chalk, sampleNib = 0.34f),

    /** Ink with a contrasting edge around it, for lettering over busy backgrounds. */
    Bordered("Bordered", null, 7f, 55f, 0.12f, 0.2f, 0.10f, 1.6f, 0.5f, finish = Finish.Outlined, sampleNib = 0.36f),

    /** Lifted off the paper, with its shadow beneath. */
    Shadowed("Shadowed", null, 7f, 55f, 0.10f, 0.2f, 0.06f, 1.7f, 0.5f, finish = Finish.Shadow, sampleNib = 0.36f),

    /** Ink that shifts from one shade to another down the page. */
    TwoTone("Two-tone", null, 7f, 55f, 0.10f, 0.2f, 0.06f, 1.7f, 0.5f, finish = Finish.Gradient, sampleNib = 0.36f),

    /** Only the edge of the letter; the paper shows inside. */
    Hollow("Hollow", null, 8f, 55f, 0.14f, 0.2f, 0.12f, 1.6f, 0.5f, finish = Finish.Hollow, sampleNib = 0.40f),

    /** A thick and a thin line drawn together. */
    TwinLine("Twin line", null, 8f, 50f, 0.09f, 0.2f, 0.15f, 1.5f, 0.3f, NibShape.Double, sampleNib = 0.42f),

    /** Pointed steel nib: hairlines that swell under pressure. */
    Copperplate("Copperplate", null, 2.6f, 0f, 1f, 0.5f, 0.07f, 2.4f, 0f, NibShape.Oval, modes = listOf(NibMode.Pressure), sampleNib = 0.11f, latin = Lines(2, 5, 3, 35f), sample = LOOP),

    /** Light, fast American business hand: long slant, few swells. */
    Spencerian("Spencerian", null, 1.6f, 0f, 1f, 0.5f, 0.07f, 3.0f, 0f, NibShape.Oval, modes = listOf(NibMode.Pressure), sampleNib = 0.07f, latin = Lines(2, 6, 4, 38f), sample = LOOP),

    /** One even line, for sketching and Kufi drafts. */
    FineLine("Fine line", null, 0.8f, 0f, 1f, 0.5f, 0.35f, 1.2f, 0f, NibShape.Oval, sampleNib = 0.07f);

    /** Written from right to left, with its own Arabic name. */
    val isScript get() = arabic != null

    /** Usual height of the alif in nuqtas, a starting point for the guides. */
    val alif get() = when (this) { Thuluth, Jali -> 7; Ruqah, Farsi -> 3; else -> 5 }
}

/** Heights in nib widths above and below the line, and how far letters lean from upright, in degrees. */
data class Lines(val waist: Int, val above: Int, val below: Int, val slant: Float)

/** A joined l: up in a hairline, over, and down with a swell. */
private val LOOP = floatArrayOf(.14f, .84f, .44f, .72f, .78f, .34f, .72f, .14f, .66f, .02f, .52f, .26f, .46f, .50f, .40f, .78f, .42f, .92f, .56f, .84f, .70f, .76f, .78f, .66f, .86f, .56f)

private val WAVE = floatArrayOf(.92f, .52f, .78f, .06f, .62f, .10f, .50f, .48f, .38f, .86f, .24f, .92f, .08f, .44f)

/** One pen and how it is currently set. [name] is null for the built-in pens. */
data class Pen(
    val id: String,
    val name: String?,
    val script: Family,
    val mode: NibMode,
    val widthMm: Float = script.widthMm,
    val angle: Float = script.angle,
    val angleMode: AngleMode = AngleMode.Turns,
    val follow: Float = script.follow,
    val trim: Float = 0f,
    val steadiness: Float = 0.5f,
    val firmness: Float = script.firmness,
    val thickness: Float = script.thickness,
    val finish: Finish = script.finish,
) {
    fun nib(pxPerMm: Float) = nibOfWidth(widthMm * pxPerMm)

    fun nibOfWidth(px: Float) = Nib(
        mode, px, angle, thickness, script.cornerCut, script.minWidth,
        firmness, steadiness, follow, angleMode, trim, script.shape, finish,
    )

    /** Turns the nib by hand. A nib that follows the pen has no set angle, so its correction moves instead. */
    fun turned(degrees: Float) =
        if (angleMode == AngleMode.Follows) copy(trim = (trim + degrees).coerceIn(TRIM))
        else copy(angle = (angle + degrees).coerceIn(ANGLE))

    companion object {
        val WIDTH = 0.4f..20f
        val THICKNESS = 0.03f..1f
        val ANGLE = 0f..90f
        val TRIM = -45f..45f
        val FIRMNESS = 0.7f..3.5f

        fun builtIn(script: Family, mode: NibMode) = Pen("${script.name}-${mode.name}", null, script, mode)
    }
}

/** What the pencil's button, or a double tap on the pencil, does. */
enum class PenAction(val title: String) {
    Eraser("Pen or eraser"), Undo("Undo"), LastPen("Last two pens"), LastInk("Last two inks"), Pens("Open pens"), Toolbar("Fold toolbar"), Nothing("Nothing")
}

/** Everything remembered between launches. */
data class Desk(
    val builtIn: List<Pen> = Family.entries.flatMap { s -> s.modes.map { Pen.builtIn(s, it) } },
    val mine: List<Pen> = emptyList(),
    val currentId: String = "Thuluth-Classic",
    val ink: Int = 0xFF16121C.toInt(),
    val eraserMm: Float = 6f,
    val eraseWhole: Boolean = false,
    val predicts: Boolean = true,
    val fingerDraws: Boolean = false,
    /** Until a real pen is seen, fingers write, or people without one could do nothing. */
    val penKnown: Boolean = true,
    /** A line about the app at the end of replay videos. */
    val credit: Boolean = true,
    val button: PenAction = PenAction.Eraser,
    val doubleTap: PenAction = PenAction.Eraser,
    val holdErases: Boolean = true,
    /** A key the user has assigned to the pencil's button, or 0. */
    val buttonKey: Int = 0,
    /** The paper new pages start with: the last one chosen. */
    val paper: Paper = Paper(),
    val papers: List<Paper> = emptyList(),
    /** How far the toolbar has been dragged from its place, in dp, and whether it is folded away. */
    val barX: Float = 0f,
    val barY: Float = 0f,
    val barFolded: Boolean = false,
) {
    val pen: Pen get() = (mine + builtIn).firstOrNull { it.id == currentId } ?: builtIn[0]

    fun with(p: Pen) = copy(
        builtIn = builtIn.map { if (it.id == p.id) p else it },
        mine = mine.map { if (it.id == p.id) p else it },
    )

    /** Keeps the current settings as a new pen and puts the original back the way it came. */
    fun savingPenAs(name: String): Desk {
        val number = (mine.mapNotNull { it.id.removePrefix("mine-").toIntOrNull() }.maxOrNull() ?: 0) + 1
        val saved = pen.copy(id = "mine-$number", name = name)
        val rest = if (pen.name == null) resettingPen() else this
        return rest.copy(mine = mine + saved, currentId = saved.id)
    }

    /** Settings from a backup. A desk with pens of its own keeps them and gains the others. */
    fun plus(o: Desk): Desk {
        val new = o.mine.filter { p -> mine.none { it.copy(id = "") == p.copy(id = "") } }
        if (mine.isEmpty()) return o
        val first = (mine.mapNotNull { it.id.removePrefix("mine-").toIntOrNull() }.maxOrNull() ?: 0) + 1
        return copy(mine = mine + new.mapIndexed { i, p -> p.copy(id = "mine-${first + i}") })
    }

    fun resettingPen(): Desk {
        val p = pen
        return with(Pen(p.id, p.name, p.script, p.mode))
    }

    fun without(p: Pen): Desk {
        val fallback = "${p.script.name}-${p.mode.name}"
        return copy(mine = mine.filterNot { it.id == p.id }, currentId = if (currentId == p.id) fallback else currentId)
    }
}

class DeskStore(context: Context) {
    private val prefs = context.getSharedPreferences("desk", Context.MODE_PRIVATE)

    /** Settings as text, for backups; reading them back forgives anything missing. */
    var text: String?
        get() = prefs.getString("desk", null)
        set(v) = prefs.edit().putString("desk", v).apply()

    fun save(d: Desk) {
        val o = JSONObject()
            .put("builtIn", JSONArray(d.builtIn.map(::write)))
            .put("mine", JSONArray(d.mine.map(::write)))
            .put("current", d.currentId).put("inkColor", d.ink)
            .put("eraserMm", d.eraserMm.toDouble()).put("eraseWhole", d.eraseWhole)
            .put("predicts", d.predicts).put("fingerDraws", d.fingerDraws)
            .put("penKnown", d.penKnown).put("credit", d.credit)
            .put("button", d.button.name).put("doubleTap", d.doubleTap.name).put("holdErases", d.holdErases).put("buttonKey", d.buttonKey)
            .put("barX", d.barX.toDouble()).put("barY", d.barY.toDouble()).put("barFolded", d.barFolded)
            .put("paper", write(d.paper)).put("papers", JSONArray(d.papers.map(::write)))
        prefs.edit().putString("desk", o.toString()).apply()
    }

    fun load(from: String? = text): Desk {
        val fresh = Desk(fingerDraws = true, penKnown = false)
        val o = runCatching { JSONObject(from ?: return fresh) }.getOrElse { return fresh }
        // Matched by id, so pens added in a later version still appear, at their own defaults.
        val saved = pens(o.optJSONArray("builtIn")).associateBy { it.id }
        return Desk(
            builtIn = fresh.builtIn.map { saved[it.id] ?: it },
            mine = pens(o.optJSONArray("mine")).filter { it.name != null },
            currentId = o.optString("current", fresh.currentId),
            ink = o.optInt("inkColor", fresh.ink) or (0xFF shl 24),
            eraserMm = o.optDouble("eraserMm", 6.0).toFloat().coerceIn(1f, 30f),
            eraseWhole = o.optBoolean("eraseWhole", false),
            predicts = o.optBoolean("predicts", true),
            fingerDraws = o.optBoolean("fingerDraws", false),
            penKnown = o.optBoolean("penKnown", true),
            credit = o.optBoolean("credit", true),
            button = PenAction.entries.firstOrNull { it.name == o.optString("button") } ?: fresh.button,
            doubleTap = PenAction.entries.firstOrNull { it.name == o.optString("doubleTap") } ?: fresh.doubleTap,
            holdErases = o.optBoolean("holdErases", true),
            buttonKey = o.optInt("buttonKey", 0),
            barX = o.optDouble("barX", 0.0).toFloat(),
            barY = o.optDouble("barY", 0.0).toFloat(),
            barFolded = o.optBoolean("barFolded", false),
            paper = paper(o.optJSONObject("paper")) ?: fresh.paper,
            papers = o.optJSONArray("papers").let { a -> (0 until (a?.length() ?: 0)).mapNotNull { paper(a!!.optJSONObject(it)) } },
        )
    }

    private fun write(p: Paper) = JSONObject()
        .put("texture", p.texture.name).put("color", p.color).put("accent", p.accent)
        .put("strength", p.strength.toDouble()).put("size", p.size.toDouble()).put("edge", p.edge.toDouble())

    private fun paper(o: JSONObject?): Paper? = runCatching {
        fun f(key: String, range: ClosedFloatingPointRange<Float>) = o!!.getDouble(key).toFloat().coerceIn(range)
        Paper(Texture.valueOf(o!!.getString("texture")), o.getInt("color"), o.getInt("accent"), f("strength", 0f..1f), f("size", Paper.SIZE), f("edge", 0f..1f))
    }.getOrNull()

    private fun write(p: Pen) = JSONObject()
        .put("id", p.id).put("name", p.name).put("script", p.script.name).put("mode", p.mode.name)
        .put("widthMm", p.widthMm.toDouble()).put("angle", p.angle.toDouble())
        .put("angleMode", p.angleMode.name).put("follow", p.follow.toDouble()).put("trim", p.trim.toDouble())
        .put("steadiness", p.steadiness.toDouble()).put("firmness", p.firmness.toDouble())
        .put("thickness", p.thickness.toDouble()).put("finish", p.finish.name)

    /** Skips any entry that cannot be read, so one bad pen never costs the user the others. */
    private fun pens(a: JSONArray?): List<Pen> = (0 until (a?.length() ?: 0)).mapNotNull { i ->
        runCatching {
            val o = a!!.getJSONObject(i)
            fun f(key: String, range: ClosedFloatingPointRange<Float>) = o.getDouble(key).toFloat().coerceIn(range)
            val family = Family.valueOf(o.getString("script"))
            Pen(
                o.getString("id"), if (o.isNull("name")) null else o.getString("name"),
                family, NibMode.valueOf(o.getString("mode")),
                f("widthMm", Pen.WIDTH), f("angle", Pen.ANGLE), AngleMode.valueOf(o.getString("angleMode")),
                f("follow", 0f..1f), f("trim", Pen.TRIM), f("steadiness", 0f..1f), f("firmness", Pen.FIRMNESS),
                // Pens saved by version 0.3 have neither of these.
                if (o.has("thickness")) f("thickness", Pen.THICKNESS) else family.thickness,
                if (o.has("finish")) Finish.valueOf(o.getString("finish")) else family.finish,
            )
        }.getOrNull()
    }
}
