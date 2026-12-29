package app.qalam

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.qalam.art.ArtStore
import app.qalam.art.Piece
import app.qalam.ink.*
import app.qalam.pens.Desk
import app.qalam.pens.DeskStore
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Drives the real app with injected fingers and a tilting, pressing pen. */
@RunWith(AndroidJUnit4::class)
class HandTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context: Context = inst.targetContext
    private lateinit var activity: Activity

    private val store = ArtStore(context)

    /** Logs where the main thread is whenever it stops answering, which would stall the pen. */
    @Before fun watch() {
        val main = Looper.getMainLooper()
        val handler = Handler(main)
        thread(isDaemon = true) {
            while (true) {
                val answered = CountDownLatch(1)
                val t = SystemClock.uptimeMillis()
                handler.post(answered::countDown)
                while (!answered.await(250, TimeUnit.MILLISECONDS)) {
                    val at = main.thread.stackTrace.filter { !it.className.startsWith("java.") }
                    Log.i("QalamStall", "${SystemClock.uptimeMillis() - t} ms: " + (at.take(5) + at.filter { "qalam" in it.className }.take(4)).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}" })
                }
                SystemClock.sleep(50)
            }
        }
    }

    private fun open(desk: Desk, art: Art? = null) {
        DeskStore(context).save(desk)
        File(context.filesDir, "art").deleteRecursively()
        File(context.filesDir, "art").mkdirs()
        store.openId = null
        art?.let {
            store.save(Piece("test", "Test", 1L), it, true)
            store.openId = "test"
        }
        launch()
    }

    private fun launch() {
        waitForSaves()
        activity = inst.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
        )
        // A cold debug build can take ten seconds on an emulator.
        checkNotNull(find("Gallery", 60)) { "The page never opened" }
        SystemClock.sleep(1500)
    }

    private fun find(description: String, tries: Int = 10): AccessibilityNodeInfo? {
        fun look(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            n ?: return null
            if (n.contentDescription?.toString() == description || n.text?.toString() == description) return n
            return (0 until n.childCount).firstNotNullOfOrNull { look(n.getChild(it)) }
        }
        return (1..tries).firstNotNullOfOrNull {
            // The tree can lag behind the screen for a moment.
            inst.uiAutomation.clearCache()
            look(inst.uiAutomation.rootInActiveWindow) ?: null.also { SystemClock.sleep(300) }
        }
    }

    private fun waitForSaves() = CountDownLatch(1).let { store.afterSaves(it::countDown); it.await() }

    private fun shot(name: String) = inst.uiAutomation.takeScreenshot().save(name)

    private fun saved(): Art = store.load(store.list().first().id).getOrThrow()

    @After fun close() { if (::activity.isInitialized) activity.finish(); SystemClock.sleep(800) }

    private fun send(down: Long, action: Int, tool: Int, points: List<MotionEvent.PointerCoords>) {
        val props = Array(points.size) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = tool } }
        val source = if (tool == MotionEvent.TOOL_TYPE_STYLUS) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, points.size, props, points.toTypedArray(), 0, 0, 1f, 1f, 0, 0, source, 0)
        inst.uiAutomation.injectInputEvent(e, true)
    }

    private fun at(x: Float, y: Float, press: Float = 1f, lean: Float = 0f, tilt: Float = 0f) = MotionEvent.PointerCoords().apply {
        this.x = x; this.y = y; pressure = press; size = 1f; orientation = lean
        setAxisValue(MotionEvent.AXIS_TILT, tilt)
    }

    /** Two fingers around (1500, 1000), spreading by [zoom] and turning by [degrees]. */
    private fun pinch(zoom: Float, degrees: Float, dx: Float = 0f, dy: Float = 0f) {
        fun pair(t: Float): List<MotionEvent.PointerCoords> {
            val a = degrees * t * PI.toFloat() / 180
            val r = 300 * (1 + (zoom - 1) * t)
            val x = 1500 + dx * t; val y = 1000 + dy * t
            return listOf(at(x - r * cos(a), y - r * sin(a)), at(x + r * cos(a), y + r * sin(a)))
        }
        val down = SystemClock.uptimeMillis()
        val finger = MotionEvent.TOOL_TYPE_FINGER
        send(down, MotionEvent.ACTION_DOWN, finger, pair(0f).take(1))
        send(down, MotionEvent.ACTION_POINTER_DOWN or (1 shl 8), finger, pair(0f))
        for (i in 1..40) { send(down, MotionEvent.ACTION_MOVE, finger, pair(i / 40f)); SystemClock.sleep(8) }
        send(down, MotionEvent.ACTION_POINTER_UP or (1 shl 8), finger, pair(1f))
        send(down, MotionEvent.ACTION_UP, finger, pair(1f).take(1))
        SystemClock.sleep(1200)
    }

    private fun tap(fingers: Int) {
        val down = SystemClock.uptimeMillis()
        val finger = MotionEvent.TOOL_TYPE_FINGER
        val all = List(fingers) { at(1200f + 300 * it, 1000f) }
        send(down, MotionEvent.ACTION_DOWN, finger, all.take(1))
        for (i in 1 until fingers) send(down, MotionEvent.ACTION_POINTER_DOWN or (i shl 8), finger, all.take(i + 1))
        for (i in fingers - 1 downTo 1) send(down, MotionEvent.ACTION_POINTER_UP or (i shl 8), finger, all.take(i + 1))
        send(down, MotionEvent.ACTION_UP, finger, all.take(1))
        SystemClock.sleep(700)
    }

    private fun press(description: String) {
        val r = Rect()
        checkNotNull(find(description)) { "No $description" }.getBoundsInScreen(r)
        val down = SystemClock.uptimeMillis()
        for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            send(down, a, MotionEvent.TOOL_TYPE_FINGER, listOf(at(r.exactCenterX(), r.exactCenterY())))
        }
        SystemClock.sleep(900)
    }

    private fun stroke(y: Float, leanDeg: Float, press: (Float) -> Float) {
        val down = SystemClock.uptimeMillis()
        val pen = MotionEvent.TOOL_TYPE_STYLUS
        fun p(t: Float) = listOf(at(2400 - 1500 * t, y, press(t), leanDeg * PI.toFloat() / 180, 0.8f))
        send(down, MotionEvent.ACTION_DOWN, pen, p(0f))
        for (i in 1..60) { send(down, MotionEvent.ACTION_MOVE, pen, p(i / 60f)); SystemClock.sleep(8) }
        send(down, MotionEvent.ACTION_UP, pen, p(1f))
        SystemClock.sleep(700)
    }

    private fun Bitmap.save(name: String) = apply {
        context.openFileOutput("$name.png", Context.MODE_PRIVATE).use { compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    /** Height of dark ink in one screen column, within a band. */
    private fun Bitmap.ink(x: Int, y: Int): Int {
        val b = copy(Bitmap.Config.ARGB_8888, false)
        return (y - 150..y + 150).count { (b.getPixel(x, it) shr 16 and 0xff) < 100 }
    }

    @Test fun twoFingersZoomTurnAndMoveThePaper() {
        open(Desk())
        stroke(1000f, 90f) { 0.6f }
        val before = shot("paper1").ink(1500, 1000)
        pinch(2f, 0f)
        val zoomed = shot("paper2").ink(1500, 1000)
        // A little short of double: the first few millimetres of a pinch only wake it up.
        assertTrue("before $before, zoomed $zoomed", zoomed in (before * 1.75f).toInt()..before * 2 + 2)
        pinch(0.5f, 40f, 100f, 60f)
        shot("paper3")
        // Writing on the turned page lands under the pen.
        stroke(500f, 90f) { 0.6f }
        assertTrue(shot("paper4").ink(1900, 500) > 15)
        press("Fit page")
        shot("paper5")
    }

    @Test fun tapsUndoAndRedo() {
        open(Desk())
        stroke(700f, 90f) { 0.6f }
        SystemClock.sleep(700)
        tap(2)
        assertEquals(0, shot("tap").ink(1600, 700))
        tap(3)
        assertTrue(shot("tap").ink(1600, 700) > 15)
        // A tap right after writing is more likely a palm.
        stroke(1300f, 90f) { 0.6f }
        SystemClock.sleep(3500)
        waitForSaves()
        assertEquals(2, saved().active.strokes.size)
    }

    @Test fun erasersRubOutAndLayersProtect() {
        open(Desk(eraserMm = 12f))
        stroke(700f, 90f) { 0.6f }
        press("Layers"); press("Add layer"); press("Close")
        stroke(1200f, 90f) { 0.6f }
        press("Eraser")
        down(1600f)
        val s = shot("erase")
        assertTrue("other layer kept", s.ink(1600, 700) > 15)
        assertEquals("rubbed out", 0, s.ink(1600, 1200))
        assertTrue("rest kept", s.ink(1200, 1200) > 15)
        press("Whole strokes")
        down(1300f)
        shot("erase2").let { assertEquals(0, it.ink(1200, 1200)); assertTrue(it.ink(1600, 700) > 15) }
        press("Undo")
        assertTrue(shot("erase3").ink(1200, 1200) > 15)
    }

    /** A straight pen pass from top to bottom. */
    private fun down(x: Float) {
        val t = SystemClock.uptimeMillis()
        for (i in 0..40) {
            send(t, if (i == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_MOVE, MotionEvent.TOOL_TYPE_STYLUS, listOf(at(x, 550f + 25 * i, 0.5f)))
            SystemClock.sleep(8)
        }
        send(t, MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_STYLUS, listOf(at(x, 1550f)))
        SystemClock.sleep(700)
    }

    @Test fun workSurvivesClosingTheApp() {
        open(Desk())
        stroke(700f, 90f) { 0.6f }
        val before = shot("keep1")
        activity.finish()
        SystemClock.sleep(1500)
        launch()
        val after = shot("keep2")
        var differ = 0
        for (y in 550 until 850) for (x in 800 until 2500) if (before.getPixel(x, y) != after.getPixel(x, y)) differ++
        assertEquals("pixels changed by saving", 0, differ)
        press("Gallery")
        shot("gallery")
    }

    /** Ink must not change its look when the pen lifts, straight on or on zoomed and turned paper. */
    @Test fun inkStaysPutWhenThePenLifts() {
        for (id in listOf("Thuluth-Classic", "DryReed-Classic", "Bordered-Classic", "Hollow-Pressure", "Chalk-Classic", "Shadowed-Classic", "TwoTone-Classic")) for (moved in listOf(false, true)) {
            open(Desk(currentId = id))
            if (moved) pinch(1.6f, 25f)
            val t = SystemClock.uptimeMillis()
            fun p(i: Int) = listOf(at(2400f - 18 * i, 800f + 120 * sin(i / 12f), 0.6f))
            send(t, MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS, p(0))
            for (i in 1..80) { send(t, MotionEvent.ACTION_MOVE, MotionEvent.TOOL_TYPE_STYLUS, p(i)); SystemClock.sleep(8) }
            SystemClock.sleep(300)
            val live = shot("live")
            send(t, MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_STYLUS, p(80))
            SystemClock.sleep(900)
            val settled = shot("settled")
            var differ = 0
            // The last part is still a prediction while the pen is down, so it is left out.
            for (y in 500 until 1100) for (x in 1500 until 2500) {
                val a = live.getPixel(x, y); val b = settled.getPixel(x, y)
                if (maxOf(abs((a shr 16 and 255) - (b shr 16 and 255)), abs((a and 255) - (b and 255))) > 24) differ++
            }
            Log.i("QalamSpeed", "$id moved=$moved: $differ pixels differ")
            assertTrue("$id moved=$moved: $differ pixels jumped", differ < 60)
            close()
        }
    }

    /** The art pens at writing size, to judge by eye. */
    @Test fun specimen() {
        var art = Art(3392, 2400)
        val pens = Desk().builtIn.filter { !it.script.isScript && it.script.name in listOf("DryReed", "DryBrush", "Chalk", "Bordered", "Brush") }
        pens.forEachIndexed { n, pen ->
            val b = StrokeBuilder(pen.nib(13f))
            for (i in 0..300) {
                val t = i / 300f
                b.add(PenSample(3200f - 3000 * t, 200f + n * 270 + 70 * sin(t * 14), 0.25f + 0.7f * sin(t * PI.toFloat()), 0f, 0f, i * 4_000_000L))
            }
            b.finish()
            art = art.adding(Stroke(b.nib, 0xFF16121C.toInt(), b.raw, b.nodes))
        }
        art.toBitmap(1696).save("specimen")
    }

    /** Every pen, on one sheet, plus a check that a big piece stays quick. */
    @Test fun bigPieceStaysQuick() {
        val pens = Desk().builtIn
        var art = Art(3392, 2400)
        val rows = 40
        for (r in 0 until rows) for (c in 0 until 15) {
            val b = StrokeBuilder(pens[(r * 15 + c) % pens.size].copy(steadiness = 0f).nib(6f))
            for (i in 0..100) b.add(PenSample(200f + c * 210 + 170 * (1 - i / 100f), 60f + r * 54 + 14 * sin(i / 9f), 0.6f, 0f, 0f, i * 4_000_000L))
            b.finish()
            art = art.adding(Stroke(b.nib, 0xFF16121C.toInt(), b.raw, b.nodes))
        }
        val t0 = SystemClock.uptimeMillis()
        val pages = PageTiles().apply { sync(art) }
        val t1 = SystemClock.uptimeMillis()
        val sharp = SharpTiles.build(Viewport(2f, 0.3f, -500f, -900f), art, 3392, 2400) { false }!!
        val t2 = SystemClock.uptimeMillis()
        val s = Stroke(art.active.strokes[0].nib, 1, art.active.strokes[0].raw, art.active.strokes[0].nodes)
        pages.sync(art.adding(s))
        val t3 = SystemClock.uptimeMillis()
        sharp.sync(art.adding(s))
        val t4 = SystemClock.uptimeMillis()
        pages.sync(art)
        val t5 = SystemClock.uptimeMillis()
        open(Desk(), art)
        Log.i("QalamSpeed", "600 strokes: page ${t1 - t0} ms, sharp ${t2 - t1} ms, new stroke ${t3 - t2} / ${t4 - t3} ms, undo ${t5 - t4} ms, file ${File(context.filesDir, "art/test/art.qalam").length() / 1024} KB")
        pinch(2f, 25f)
        shot("big")
    }

    @Test fun followingNibTakesItsAngleFromThePen() {
        val d = Desk().let { it.with(it.pen.copy(angleMode = AngleMode.Follows)) }
        open(d)
        stroke(500f, 90f) { 0.6f }   // leaning right: edge upright, so a level stroke is broad
        stroke(1000f, 175f) { 0.6f } // leaning towards the writer: edge nearly level, so it is thin
        val shot = shot("follow")
        val broad = shot.ink(1600, 500)
        val thin = shot.ink(1600, 1000)
        assertTrue("broad $broad, thin $thin", broad > 3 * thin && thin > 3)
    }

    @Test fun pressingHarderWidensTheStroke() {
        open(Desk(currentId = "Thuluth-Pressure"))
        stroke(700f, 120f) { t -> 0.15f + 0.8f * t }
        val shot = shot("press")
        val soft = shot.ink(2150, 700)
        val hard = shot.ink(1000, 700)
        assertTrue("soft $soft, hard $hard", soft in 2..30 && hard > 2 * soft)
    }

    /** Moves the pen, or a finger, from one place to another. */
    private fun drag(x0: Float, y0: Float, x1: Float, y1: Float, tool: Int = MotionEvent.TOOL_TYPE_STYLUS) {
        val t = SystemClock.uptimeMillis()
        send(t, MotionEvent.ACTION_DOWN, tool, listOf(at(x0, y0)))
        for (i in 1..30) { send(t, MotionEvent.ACTION_MOVE, tool, listOf(at(x0 + (x1 - x0) * i / 30, y0 + (y1 - y0) * i / 30))); SystemClock.sleep(8) }
        send(t, MotionEvent.ACTION_UP, tool, listOf(at(x1, y1)))
        SystemClock.sleep(900)
    }

    private fun circle(x: Float, y: Float, rx: Float, ry: Float) {
        val t = SystemClock.uptimeMillis()
        fun p(i: Int) = listOf(at(x + rx * cos(i * 2 * PI.toFloat() / 50), y + ry * sin(i * 2 * PI.toFloat() / 50)))
        send(t, MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS, p(0))
        for (i in 1..50) { send(t, MotionEvent.ACTION_MOVE, MotionEvent.TOOL_TYPE_STYLUS, p(i)); SystemClock.sleep(8) }
        send(t, MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_STYLUS, p(50))
        SystemClock.sleep(900)
    }

    @Test fun circledInkMovesScalesTurnsAndTakesItsErasuresAlong() {
        open(Desk(eraserMm = 12f))
        stroke(600f, 90f) { 0.6f }
        stroke(1500f, 90f) { 0.6f }
        press("Eraser")
        drag(1600f, 450f, 1600f, 750f)
        press("Select")
        circle(1650f, 600f, 1000f, 200f)
        shot("pick1")
        assertTrue("1 selected", find("1 selected") != null)
        drag(1200f, 600f, 1200f, 1000f)
        shot("pick2").let {
            assertEquals("left its place", 0, it.ink(1200, 600))
            assertTrue("arrived", it.ink(1200, 1000) > 15)
            assertTrue("the gap came too", it.ink(1600, 1000) < 12) // only the frame
            assertTrue("the other stayed", it.ink(1200, 1500) > 15)
        }
        // By finger, once the pen has been away for a while.
        SystemClock.sleep(800)
        drag(1200f, 1000f, 1200f, 800f, MotionEvent.TOOL_TYPE_FINGER)
        assertTrue("moved by finger", shot("pick3").ink(1200, 800) > 15)
        press("Crimson ink")
        press("Copy selected")
        shot("pick4")
        press("Undo"); press("Undo"); press("Undo"); press("Undo")
        shot("pick5").let { assertTrue("all undone", it.ink(1200, 600) > 15); assertEquals(0, it.ink(1200, 1000)) }
        waitForSaves()
    }

    @Test fun cornersScaleAndTheTopHandleTurns() {
        open(Desk())
        stroke(1000f, 90f) { 0.6f }
        press("Select"); press("All")
        SystemClock.sleep(500)
        val b = shot("turn1")
        val before = b.ink(1650, 1000)
        // The handle stands 38 dp above the frame, which is 10 dp off the ink.
        val top = (900..1000).first { y -> (y..y + 20).all { (b.getPixel(1500, it) shr 16 and 0xff) < 60 } }
        val d = context.resources.displayMetrics.density
        drag(1650f, top - 48 * d, 1650f + 700, 1000f)
        shot("turn2")
        press("Undo")
        press("All")
        drag(2400f + 10 * d + 20, top - 10 * d, 2400f + 10 * d + 20 - 700, 1000f)
        val after = shot("turn3").ink(1200, 1050)
        assertTrue("before $before, after $after", after in 5 until before)
    }

    /** Whatever was done to the view, one touch puts the page back as it was. */
    @Test fun fitPagePutsThePageBack() {
        open(Desk())
        stroke(1000f, 90f) { 0.6f }
        val before = shot("fit1")
        pinch(2.3f, 30f, 200f, 90f)
        press("Fit page")
        SystemClock.sleep(600)
        val after = shot("fit2")
        var differ = 0
        for (y in 800 until 1200) for (x in 700 until 2600) if (before.getPixel(x, y) != after.getPixel(x, y)) differ++
        assertEquals(0, differ)
        assertTrue("the bar goes away", find("Fit page", 1) == null)
        press("Page"); press("Size"); press("Square")
        press("Close")
        shot("square")
        press("Undo")
        assertTrue(shot("fit3").ink(1500, 1000) > 15)
    }

    /** Ink laid over a photo and patterned paper, with everything reopened as it was. */
    @Test fun papersPhotosAndGuidesAreKept() {
        val b = Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888)
        for (y in 0 until 800) for (x in 0 until 1200) b.setPixel(x, y, android.graphics.Color.rgb(x / 5, y / 4, if ((x / 100 + y / 100) % 2 == 0) 200 else 60))
        val bytes = java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        val look = PhotoLook(Photo.of("p", bytes), 1700f, 1200f, 1500f, 0.2f, 0.2f, 0.1f, 0.6f, 0.3f)
        val a = Art(3392, 2400, paper = Paper.ready.first { it.first == "Emerald stars" }.second, photo = look, guides = Guides(on = true))
        open(Desk(), a)
        stroke(700f, 90f) { 0.6f }
        val before = shot("ground1")
        activity.finish()
        SystemClock.sleep(1500)
        launch()
        val after = shot("ground2")
        var differ = 0
        for (y in 300 until 1900 step 3) for (x in 300 until 3000 step 3) if (before.getPixel(x, y) != after.getPixel(x, y)) differ++
        assertEquals(0, differ)
        press("Page"); press("Photo")
        drag(1700f, 1300f, 1200f, 900f)
        shot("ground3")
        press("Remove photo"); press("Close")
        SystemClock.sleep(3500)
        waitForSaves()
        assertEquals("unused photos go", 0, File(context.filesDir, "art/test").listFiles()!!.count { it.name.endsWith(".photo") })
        press("Undo")
        SystemClock.sleep(3500)
        waitForSaves()
        assertTrue("and come back", saved().photo != null)
    }

    /** All papers side by side, to judge by eye, with the time the slowest takes to make. */
    @Test fun paperSamples() {
        val sheet = Bitmap.createBitmap(2400, 1500, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(sheet)
        Paper.ready.forEachIndexed { i, (name, p) ->
            val t = SystemClock.uptimeMillis()
            c.save()
            c.translate(i % 6 * 400f, i / 6 * 500f)
            c.clipRect(0f, 0f, 396f, 496f)
            c.scale(0.5f, 0.5f)
            c.drawPaper(p, 792f, 992f)
            c.drawEdge(p.edge, 792f, 992f)
            c.restore()
            Log.i("QalamSpeed", "$name ${SystemClock.uptimeMillis() - t} ms")
        }
        sheet.save("papers")
    }

    /** Two thousand strokes at the Pad's real reading rate, with every pen: days of work on one page. */
    private fun huge(count: Int = 2000): Art {
        val pens = Desk().builtIn
        val strokes = (0 until count).toList().parallelStream().map { n ->
            val b = StrokeBuilder(pens[n % pens.size].copy(steadiness = 0f).nib(9f))
            val x = 300f + n % 20 * 145; val y = 60f + n / 20 * 23
            for (i in 0..200) b.add(PenSample(x + 260 * (1 - i / 200f), y + 40 * sin(i / 14f), 0.6f, 0.5f, 1f, i * 4_300_000L))
            b.finish()
            Stroke(b.nib, 0xFF16121C.toInt(), b.raw, b.nodes, hulls = b.hulls.view())
        }.toList()
        return Art(3392, 2400).let { it.with(it.active.copy(strokes = strokes)) }
    }

    private fun heap(): Long { System.gc(); SystemClock.sleep(300); System.gc(); return Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) shr 20 } }

    @Test fun hugePiece() {
        fun <T> time(name: String, work: () -> T): T { val t = SystemClock.uptimeMillis(); return work().also { Log.i("QalamSpeed", "huge $name ${SystemClock.uptimeMillis() - t} ms") } }
        val empty = heap()
        val art = huge()
        Log.i("QalamSpeed", "huge ink ${heap() - empty} MB of ${Runtime.getRuntime().maxMemory() shr 20}, ${art.active.strokes.sumOf { it.hulls.count }} hulls")
        val bytes = time("write") { java.io.ByteArrayOutputStream().also { app.qalam.art.ArtCodec.write(art, it) }.toByteArray() }
        Log.i("QalamSpeed", "huge file ${bytes.size shr 10} KB")
        time("read") { app.qalam.art.ArtCodec.read(bytes.inputStream()) }
        time("sweep") { art.active.strokes.forEach { StrokeBuilder.sweep(it.nib, it.nodes) } }
        val pages = time("page") { PageTiles().apply { sync(art) } }
        val s = art.active.strokes[0]
        val more = art.adding(Stroke(s.nib, 1, s.raw, s.nodes))
        time("stroke") { pages.sync(more) }
        time("undo") { pages.sync(art) }
        time("sharp") { SharpTiles.build(Viewport(2f, 0.3f, -500f, -900f), art, 3392, 2400) { false } }
        time("thumb") { art.toBitmap(640) }
    }

    private fun export(art: Art, take: app.qalam.art.Take, name: String): File {
        val f = File(context.filesDir, name)
        val t = SystemClock.uptimeMillis()
        f.outputStream().buffered().use { app.qalam.art.Export.write(art, take, it) { true } }
        Log.i("QalamSpeed", "export $name ${SystemClock.uptimeMillis() - t} ms, ${f.length() shr 10} KB")
        return f
    }

    /** One stroke of every pen, some rubbed out, on two layers. */
    private fun sampler(): Art {
        var art = Art(3392, 2400, paper = Paper.ready.first { it.first == "Parchment" }.second)
        Desk().builtIn.forEachIndexed { n, pen ->
            val b = StrokeBuilder(pen.nib(12f))
            val x = 200f + n % 6 * 530; val y = 200f + n / 6 * 390
            for (i in 0..200) b.add(PenSample(x + 400 * (1 - i / 200f), y + 110 * sin(i / 26f), 0.15f + 0.7f * sin(i * PI.toFloat() / 200), 0.4f, 1f, i * 4_300_000L))
            b.finish()
            art = art.adding(Stroke(b.nib, Desk().ink + n * 0x040811, b.raw, b.nodes))
        }
        val rub = Cut(Nib(NibMode.Classic, 40f, 0f, 1f, shape = NibShape.Oval), (0..60).map { Node(500f + 40 * it, 300f, 40f, 0f) })
        art = art.with(art.active.copy(strokes = art.active.strokes.mapNotNull { it.cutBy(rub) })).addingLayer()
        val s = art.layers[0].strokes[0].moved(Viewport(1.6f, 0.5f, 1500f, 1200f))
        return art.adding(s.recoloured(0xFF1F3F9C.toInt())).let { it.with(it.active.copy(name = "Top & <last>", opacity = 0.5f)) }
    }

    /** The strips must add up to the same picture as one drawn whole. */
    @Test fun exportedPicturesMatchTheWork() {
        val art = sampler()
        val take = app.qalam.art.Take(longSide = 3392)
        val made = android.graphics.BitmapFactory.decodeFile(export(art, take, "x_paper.png").path)
        val whole = Bitmap.createBitmap(3392, 2400, Bitmap.Config.ARGB_8888).also { android.graphics.Canvas(it).drawArt(art, true) }
        assertEquals(whole.width, made.width); assertEquals(whole.height, made.height)
        var worst = 0
        var off = 0
        val rows = java.util.TreeMap<Int, Int>()
        for (y in 0 until 2400 step 1) for (x in 0 until 3392 step 7) {
            val a = whole.getPixel(x, y); val b = made.getPixel(x, y)
            val d = intArrayOf(0, 8, 16).maxOf { k -> abs((a shr k and 255) - (b shr k and 255)) }
            worst = maxOf(worst, d)
            if (d > 2) { off++; rows.merge(y / 100 * 100, 1, Int::plus) }
        }
        Log.i("QalamSpeed", "strips: worst $worst, $off of a million off by more than 2, by row $rows")
        assertTrue("worst $worst, $off", worst <= 24 && off < 160)
        val clear = android.graphics.BitmapFactory.decodeFile(export(art, take.copy(paper = false, trimmed = true), "x_clear.png").path)
        assertEquals(0, clear.getPixel(3, clear.height / 2) ushr 24)
        export(art, take.copy(longSide = 8192), "x_print.png")
        export(art, take.copy(format = app.qalam.art.Take.Format.Svg, paper = false), "x.svg")
        export(art, take.copy(format = app.qalam.art.Take.Format.Svg), "x_paper.svg")
    }

    @Test fun exportPanelSavesToTheTablet() {
        open(Desk())
        stroke(1000f, 90f) { 0.6f }
        press("Export"); press("Transparent")
        shot("export1")
        press("Save to tablet")
        checkNotNull(find("Saved in Pictures/Midad", 40))
        press("SVG"); press("Save to tablet")
        checkNotNull(find("Saved in Download/Midad", 40))
        press("Close"); press("Fold toolbar")
        shot("folded")
        press("Show all tools")
        checkNotNull(find("Layers"))
    }

    /** Ink put on a lower layer goes under what is above it while it is being written, not only afterwards. */
    @Test fun lowerLayersStayLowerWhileWriting() {
        for (moved in listOf(false, true)) {
            open(Desk(eraserMm = 14f))
            down(1600f)
            press("Layers"); press("Add layer"); press("Crimson ink"); down(1900f)
            press("Layer 1"); press("Black ink"); press("Close")
            if (moved) pinch(1.5f, 0f)
            fun hold(name: String) {
                val t = SystemClock.uptimeMillis()
                fun p(i: Int) = listOf(at(2600f - 30 * i, 1000f, 0.6f))
                send(t, MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS, p(0))
                for (i in 1..50) { send(t, MotionEvent.ACTION_MOVE, MotionEvent.TOOL_TYPE_STYLUS, p(i)); SystemClock.sleep(8) }
                SystemClock.sleep(300)
                val live = shot("$name-live")
                send(t, MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_STYLUS, p(50))
                SystemClock.sleep(1200)
                val settled = shot("$name-settled")
                var differ = 0
                for (y in 700 until 1300) for (x in 1400 until 2500) {
                    val a = live.getPixel(x, y); val b = settled.getPixel(x, y)
                    if (maxOf(abs((a shr 16 and 255) - (b shr 16 and 255)), abs((a and 255) - (b and 255))) > 40) differ++
                }
                Log.i("QalamSpeed", "$name moved=$moved: $differ pixels differ")
                assertTrue("$name moved=$moved: $differ", differ < 150)
            }
            hold("under")
            press("Eraser")
            hold("rub")
            close()
        }
    }

    private fun differ(a: Bitmap, b: Bitmap, by: Int, step: Int = 3): Int {
        var n = 0
        for (y in 0 until a.height step step) for (x in 0 until a.width step step) {
            val p = a.getPixel(x, y); val q = b.getPixel(x, y)
            if (intArrayOf(0, 8, 16).maxOf { k -> abs((p shr k and 255) - (q shr k and 255)) } > by) n++
        }
        return n
    }

    /** A film must end on the finished page, and look the same however a moment is reached. */
    @Test fun filmEndsOnTheFinishedPage() {
        val art = sampler()
        for (shape in FilmShape.entries) {
            val film = Film(Replay(art), shape, 15)
            val (w, h) = app.qalam.art.VideoWriter.size(film)
            val steady = FilmPainter(film, w, h)
            val began = SystemClock.uptimeMillis()
            for (i in 0..420) steady.show(i / 60f)
            Log.i("QalamSpeed", "film $shape ${w}x$h: ${(SystemClock.uptimeMillis() - began) / 421f} ms a picture")
            val leap = FilmPainter(film, w, h).apply { show(film.length); show(7f) }
            assertEquals("$shape at 7 s", 0, differ(steady.picture, leap.picture, 1))
            steady.picture.save("film-$shape")
            steady.show(film.length)
            steady.picture.save("film-$shape-end")
            if (shape == FilmShape.Page) {
                val whole = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                android.graphics.Canvas(whole).apply { scale(w / 3392f, w / 3392f); drawArt(art, true) }
                val n = differ(steady.picture, whole, 6)
                Log.i("QalamSpeed", "film end: $n pixels differ")
                assertTrue("$n", n < 300)
            }
        }
    }

    @Test fun videoPlaysBackTheFilm() {
        val film = Film(Replay(sampler()), FilmShape.Tall, 15)
        val f = File(context.filesDir, "film.mp4")
        val t = SystemClock.uptimeMillis()
        app.qalam.art.VideoWriter.write(film, f) { true }
        Log.i("QalamSpeed", "video ${SystemClock.uptimeMillis() - t} ms, ${f.length() shr 10} KB")
        android.media.MediaMetadataRetriever().use { r ->
            r.setDataSource(f.path)
            assertEquals(15000f, r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toFloat(), 40f)
            val (w, h) = app.qalam.art.VideoWriter.size(film)
            val painter = FilmPainter(film, w, h)
            for (s in listOf(5f, 9f, 14.5f)) {
                painter.show(s)
                val got = r.getFrameAtTime((s * 1e6).toLong(), android.media.MediaMetadataRetriever.OPTION_CLOSEST)!!.copy(Bitmap.Config.ARGB_8888, false)
                assertEquals(w, got.width); assertEquals(h, got.height)
                got.save("video-$s")
                val n = differ(painter.picture, got, 48)
                val p = painter.picture.getPixel(20, 20); val q = got.getPixel(20, 20)
                Log.i("QalamSpeed", "video at $s: $n of ${w * h / 9} differ, corner ${Integer.toHexString(p)} vs ${Integer.toHexString(q)}")
                assertTrue("$n", n < w * h / 9 / 100)
            }
        }
    }

    @Test fun replayScreenPlaysAndSaves() {
        open(Desk())
        stroke(1000f, 90f) { 0.6f }
        stroke(1500f, 90f) { 0.6f }
        press("Export"); press("Replay the writing, or save it as video")
        SystemClock.sleep(3000); shot("replay1")
        press("Tall 9:16"); SystemClock.sleep(6000); shot("replay2")
        press("Actual"); press("Save video")
        checkNotNull(find("Saved in Movies/Midad", 200))
        press("Close")
        checkNotNull(find("Layers"))
    }

    @Test fun sidesDrawInkOutAndMirrorFlipsIt() {
        open(Desk())
        stroke(1000f, 90f) { 0.6f }
        press("Select"); press("All")
        SystemClock.sleep(500)
        val first = shot("side1")
        val left = (400..1200).first { x -> first.ink(x + 12, 1000) > 15 }
        val f = Frame.around(saved0(), 0f)
        val d = context.resources.displayMetrics.density
        drag(f.x - f.hw - 9 * d, f.y, f.x - f.hw - 9 * d - 400, f.y)
        val out = shot("side2")
        assertTrue("drawn out", out.ink(left - 300, 1000) > 15)
        assertTrue("no thicker", abs(out.ink(1500, 1000) - first.ink(1500, 1000)) < 3)
        press("Undo")
        assertTrue("undone", shot("side3").ink(left - 300, 1000) < 3)
        press("All"); press("Mirror selected"); shot("side4")
        waitForSaves()
    }

    private fun saved0(): List<Stroke> { SystemClock.sleep(3500); waitForSaves(); return saved().active.strokes }

    @Test fun practiceComparesAndEnds() {
        open(Desk())
        stroke(900f, 90f) { 0.6f }
        press("Layers"); press("Practise this layer")
        stroke(910f, 90f) { 0.6f }
        shot("fit1")
        press("Compare")
        checkNotNull(find("Compare", 20)); SystemClock.sleep(2500)
        shot("fit2")
        press("Hide"); press("End")
        shot("fit3")
        assertEquals(null, find("Try again", 2))
        val a = saved0()
        assertEquals(1, a.size)
    }

    /** Every kind of file from the same work, to be compared outside the app. */
    @Test fun allFormats() {
        val art = sampler()
        val pdf = export(art, app.qalam.art.Take(app.qalam.art.Take.Format.Pdf), "all.pdf")
        val got = Bitmap.createBitmap(1696, 1200, Bitmap.Config.ARGB_8888)
        android.graphics.pdf.PdfRenderer(android.os.ParcelFileDescriptor.open(pdf, android.os.ParcelFileDescriptor.MODE_READ_ONLY)).use { r ->
            r.openPage(0).use { it.render(got, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY) }
        }
        got.save("pdf")
        val n = differ(got, art.toBitmap(1696), 60)
        Log.i("QalamSpeed", "pdf: $n of 226000 differ")
        assertTrue("$n", n < 1500)
        export(art, app.qalam.art.Take(app.qalam.art.Take.Format.Svg), "all.svg")
        export(art, app.qalam.art.Take(longSide = 3392), "all.png")
    }

    /** Replaying a very long piece: jumping about in it, and how long each picture takes. */
    @Test fun hugeReplay() {
        val film = Film(Replay(huge()), FilmShape.Page, 60)
        val (w, h) = app.qalam.art.VideoWriter.size(film)
        val p = FilmPainter(film, w, h)
        fun time(name: String, work: () -> Unit) { val t = SystemClock.uptimeMillis(); work(); Log.i("QalamSpeed", "huge replay $name ${SystemClock.uptimeMillis() - t} ms") }
        time("first 10 s") { for (i in 0..600) p.show(i / 60f) }
        time("jump to end") { p.show(film.length) }
        time("jump back") { p.show(30f) }
    }

    /** The Latin pens, each writing the stroke it is pictured with, on its own lines. */
    @Test fun englishPens() {
        for ((n, id) in listOf("Italic-Classic", "Copperplate-Pressure", "Thuluth-Classic").withIndex()) {
            open(Desk(currentId = id))
            if (n == 0) { press("Pen"); SystemClock.sleep(800); shot("en-pens"); press("Close") }
            press("Page"); press("Guides"); press("Show guides")
            SystemClock.sleep(600)
            shot("en-guides$n")
            close()
        }
        // Lines for English survive being saved.
        val g = Guides(on = true, latin = true, waist = 4, slant = 7f)
        val art = Art(1000, 800, guides = g)
        val back = app.qalam.art.ArtCodec.read(java.io.ByteArrayOutputStream().also { app.qalam.art.ArtCodec.write(art, it) }.toByteArray().inputStream())
        assertEquals(g, back.guides)
    }

    @Test fun backupsBringEverythingBack() {
        open(Desk(), sampler())
        activity.finish(); SystemClock.sleep(1500); waitForSaves()
        fun <T> wait(work: ((T) -> Unit) -> Unit): T { val l = CountDownLatch(1); var got: T? = null; work { got = it; l.countDown() }; l.await(); @Suppress("UNCHECKED_CAST") return got as T }
        val zip = java.io.ByteArrayOutputStream()
        assertEquals(1, wait<Int?> { store.backUp(zip, "{}", it) })
        val before = store.load("test").getOrThrow().layers.map { it.strokes.size }
        // Again on top of itself: nothing doubles.
        assertEquals(0 to "{}", wait<Pair<Int, String?>?> { store.restore(zip.toByteArray().inputStream(), it) })
        assertEquals(1, store.list().size)
        // Into an empty gallery, as after a new install.
        File(context.filesDir, "art").listFiles()!!.forEach { it.deleteRecursively() }
        assertEquals(1 to "{}", wait<Pair<Int, String?>?> { store.restore(zip.toByteArray().inputStream(), it) })
        assertEquals("Test", store.list().single().name)
        assertEquals(before, store.load("test").getOrThrow().layers.map { it.strokes.size })
        // Changed since: both stay.
        store.save(Piece("test", "Test", 2L), Art(500, 500), false); waitForSaves()
        assertEquals(1, wait<Pair<Int, String?>?> { store.restore(zip.toByteArray().inputStream(), it) }!!.first)
        assertEquals(2, store.list().size)
        // Files that are not ours are refused, wherever they claim to belong.
        val bad = java.io.ByteArrayOutputStream().also { o -> java.util.zip.ZipOutputStream(o).use { it.putNextEntry(java.util.zip.ZipEntry("../../evil.txt")); it.write(1); it.closeEntry() } }
        assertEquals(null, wait<Pair<Int, String?>?> { store.restore(bad.toByteArray().inputStream(), it) })
        assertTrue(!File(context.filesDir.parentFile, "evil.txt").exists())
    }

    @Test fun creditComesAtTheEndAndCanBeLeftOut() {
        val r = Replay(sampler())
        val plain = Film(r, FilmShape.Page, 15); val signed = Film(r, FilmShape.Page, 15, "Made with Midad, an app by Habib · SlashPie")
        assertEquals(plain.length, signed.length, 0.001f)
        val a = FilmPainter(signed, 1080, 764); val b = FilmPainter(plain, 1080, 764)
        a.show(8f); b.show(plain.length); a.show(signed.length)
        a.picture.save("credit")
        assertTrue("shown", differ(a.picture, b.picture, 30, 1) > 2000)
        a.show(11.5f); b.show(plain.length)
        assertEquals("gone again", 0, differ(a.picture, FilmPainter(signed, 1080, 764).apply { show(11.5f) }.picture, 0, 1))
    }

    /** With no pen about, a finger writes from the start; once a pen comes, palms are safe. */
    @Test fun fingersWriteUntilAPenComes() {
        open(Desk())
        activity.finish(); SystemClock.sleep(800)
        context.getSharedPreferences("desk", Context.MODE_PRIVATE).edit().clear().commit()
        store.openId = null
        launch()
        drag(2400f, 900f, 1200f, 900f, MotionEvent.TOOL_TYPE_FINGER)
        assertTrue("finger", shot("finger").ink(1800, 900) > 10)
        stroke(1300f, 90f) { 0.6f }
        SystemClock.sleep(900)
        drag(2400f, 600f, 1200f, 600f, MotionEvent.TOOL_TYPE_FINGER)
        assertEquals("palm", 0, shot("palm").ink(1800, 600))
    }

    private fun key(code: Int, held: Long = 40) {
        val t = SystemClock.uptimeMillis()
        inst.uiAutomation.injectInputEvent(android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN, code, 0), true)
        SystemClock.sleep(held)
        inst.uiAutomation.injectInputEvent(android.view.KeyEvent(t, SystemClock.uptimeMillis(), android.view.KeyEvent.ACTION_UP, code, 0), true)
        SystemClock.sleep(700)
    }

    private fun erasing() = find("Eraser")!!.let { inst.uiAutomation.clearCache(); find("Eraser")!!.let { n -> n.isSelected || n.isChecked } }

    /** Every way a pencil may report its button, and that one press never counts twice. */
    @Test fun pencilButtonWorksHoweverItIsReported() {
        open(Desk())
        fun message() = context.sendBroadcast(Intent("com.oplus.ipemanager.action.PENCIL_DOUBLE_CLICK"))
        message(); SystemClock.sleep(900)
        assertTrue("message", erasing())
        key(718); assertTrue("OPPO key", !erasing())
        // Android keeps the standard stylus keys to itself, and reports the button along with the pen's position.
        fun hover(action: Int, buttons: Int) {
            val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
            val now = SystemClock.uptimeMillis()
            inst.uiAutomation.injectInputEvent(MotionEvent.obtain(now, now, action, 1, props, arrayOf(at(1700f, 900f, 0f)), 0, buttons, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0), true)
            SystemClock.sleep(60)
        }
        hover(MotionEvent.ACTION_HOVER_ENTER, 0)
        hover(MotionEvent.ACTION_HOVER_MOVE, MotionEvent.BUTTON_STYLUS_PRIMARY)
        hover(MotionEvent.ACTION_HOVER_MOVE, 0)
        hover(MotionEvent.ACTION_HOVER_EXIT, 0)
        SystemClock.sleep(600); assertTrue("standard button", erasing())
        message(); key(718); assertTrue("twice at once is one press", !erasing())
        // Held: erases only for as long as it is held.
        hover(MotionEvent.ACTION_HOVER_ENTER, 0)
        hover(MotionEvent.ACTION_HOVER_MOVE, MotionEvent.BUTTON_STYLUS_PRIMARY)
        SystemClock.sleep(900); assertTrue("held", erasing())
        hover(MotionEvent.ACTION_HOVER_MOVE, 0)
        hover(MotionEvent.ACTION_HOVER_EXIT, 0)
        SystemClock.sleep(700); assertTrue("let go", !erasing())
        // A stroke under way stays what it began as.
        val d = SystemClock.uptimeMillis()
        fun p(i: Int) = listOf(at(2400f - 20 * i, 1000f, 0.6f))
        send(d, MotionEvent.ACTION_DOWN, MotionEvent.TOOL_TYPE_STYLUS, p(0))
        for (i in 1..60) { send(d, MotionEvent.ACTION_MOVE, MotionEvent.TOOL_TYPE_STYLUS, p(i)); if (i == 30) message(); SystemClock.sleep(10) }
        send(d, MotionEvent.ACTION_UP, MotionEvent.TOOL_TYPE_STYLUS, p(60))
        SystemClock.sleep(900)
        assertTrue("then erases", erasing())
        assertTrue("whole stroke", shot("button1").let { it.ink(2000, 1000) > 15 && it.ink(1300, 1000) > 15 })
        press("Eraser")
        // A key nobody knows can be made the button.
        press("Feel"); find("Pencil button and pen test")
        repeat(3) { drag(500f, 1500f, 500f, 500f, MotionEvent.TOOL_TYPE_FINGER) }
        press("Pencil button and pen test")
        key(285)
        shot("button2")
        press("Key 285 is my pencil button")
        checkNotNull(find("Forget key 285"))
        shot("button3")
        waitForSaves()
    }
}
