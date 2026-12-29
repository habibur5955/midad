package app.qalam.ink

import android.view.MotionEvent
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.round

/**
 * Two fingers move, zoom and turn the paper. A quick two-finger tap undoes and a three-finger tap
 * redoes. A resting palm also looks like several touches, so nothing starts unless the fingers land
 * together, well apart, with the pen away.
 */
class PaperGesture(private val density: Float, private val listener: Listener) {
    interface Listener {
        fun onPaperMoved(view: Viewport)
        fun onPaperReleased()
        fun onTap(fingers: Int)
    }

    private enum class State { Idle, Pending, Moving, Dead }

    private var state = State.Idle
    private var firstDown = 0L
    private var most = 0
    private var ids = -1 to -1
    private var turns = false

    /** Where the paper would be without snapping, so it can be pulled free again. */
    private var free = Viewport()
    private var start = Hold(0f, 0f, 1f, 0f)
    private var last = start

    private data class Hold(val x: Float, val y: Float, val apart: Float, val angle: Float)

    val isMoving get() = state == State.Moving

    fun stop() {
        if (state == State.Moving) listener.onPaperReleased()
        state = State.Dead
    }

    fun track(e: MotionEvent, view: Viewport, penSeen: Long) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                firstDown = e.eventTime
                most = 1
                state = if (e.eventTime - penSeen > PEN_AWAY_MS) State.Idle else State.Dead
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                most = maxOf(most, e.pointerCount)
                if (state == State.Idle && e.pointerCount == 2) {
                    ids = e.getPointerId(0) to e.getPointerId(1)
                    start = hold(e) ?: return
                    val together = e.eventTime - firstDown < TOGETHER_MS && start.apart > MIN_APART_DP * density
                    state = if (together) State.Pending else State.Dead
                    last = start
                    free = view
                    turns = false
                }
            }
            MotionEvent.ACTION_MOVE -> move(e)
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val last = e.actionMasked == MotionEvent.ACTION_UP
                when {
                    e.flags and MotionEvent.FLAG_CANCELED != 0 -> stop()
                    state == State.Moving -> stop()
                    last && state == State.Pending && most in 2..3 && e.eventTime - firstDown < TAP_MS -> listener.onTap(most)
                }
                if (last) state = State.Idle
            }
            MotionEvent.ACTION_CANCEL -> { stop(); state = State.Idle }
        }
    }

    private fun move(e: MotionEvent) {
        if (state != State.Pending && state != State.Moving) return
        val now = hold(e) ?: return
        if (state == State.Pending) {
            // Three fingers can only be a tap.
            if (most > 2) return
            val moved = hypot(now.x - start.x, now.y - start.y) > START_DP * density
            val zoomed = abs(now.apart - start.apart) > START_DP * 1.5f * density
            if (!moved && !zoomed && abs(wrap(now.angle - start.angle)) < TURN_START) return
            state = State.Moving
            last = now
            return
        }
        // Turning stays off until it is clearly meant, so plain zooming keeps the page straight.
        var by = wrap(now.angle - last.angle)
        if (!turns) {
            if (abs(wrap(now.angle - start.angle)) > TURN_START) turns = true
            by = 0f
        }
        free = free.moved(last.x, last.y, now.apart / last.apart, by, now.x - last.x, now.y - last.y)
        last = now
        val quarter = PI.toFloat() / 2
        val square = round(free.turn / quarter) * quarter
        listener.onPaperMoved(
            if (abs(free.turn - square) < SNAP) free.moved(now.x, now.y, 1f, square - free.turn, 0f, 0f).copy(turn = wrap(square)) else free,
        )
    }

    private fun hold(e: MotionEvent): Hold? {
        val a = e.findPointerIndex(ids.first)
        val b = e.findPointerIndex(ids.second)
        if (a < 0 || b < 0) return null
        val dx = e.getX(b) - e.getX(a)
        val dy = e.getY(b) - e.getY(a)
        return Hold((e.getX(a) + e.getX(b)) / 2, (e.getY(a) + e.getY(b)) / 2, hypot(dx, dy).coerceAtLeast(1f), atan2(dy, dx))
    }

    private companion object {
        const val PEN_AWAY_MS = 600L
        const val TOGETHER_MS = 300L
        const val TAP_MS = 260L
        const val MIN_APART_DP = 60f
        const val START_DP = 10f
        const val TURN_START = 0.14f
        const val SNAP = 0.07f
    }
}

/** The same angle within half a turn of zero. */
internal fun wrap(a: Float): Float {
    val full = 2 * PI.toFloat()
    return a - full * round(a / full)
}
