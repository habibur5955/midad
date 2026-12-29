package app.qalam.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

/**
 * The button on the pencil. Makers report it in different ways: as Android's own stylus button, as a
 * key, or, on OPPO and OnePlus tablets, as a message from the pencil service. All are listened to,
 * and [heard] shows what came, so a pencil nobody has tried can still be set up by its owner.
 */
internal class PenButton(private val context: Context) {
    /** Newest first. */
    var heard by mutableStateOf<List<String>>(emptyList())
        private set

    /** The last key that is not yet known to be the pencil's. */
    var strangeKey by mutableStateOf<Int?>(null)
        private set

    /** A key the user has said is the pencil's button. */
    var ownKey = 0
    var holds = true
    var onPress: () -> Unit = {}
    var onDoubleTap: () -> Unit = {}
    var onHold: (Boolean) -> Unit = {}

    private val clock = Handler(Looper.getMainLooper())
    private var isDown = false
    private var holding = false
    private var lastPress = 0L
    private val hold = Runnable { if (isDown) { holding = true; onHold(true) } }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            @Suppress("DEPRECATION")
            val extras = runCatching { i.extras?.keySet()?.joinToString { "$it=${i.extras?.get(it)}" } }.getOrNull().orEmpty()
            note("message ${i.action?.substringAfterLast('.')} $extras".trim())
            act(onDoubleTap)
        }
    }

    // Exported, as the message comes from the tablet's pencil service. All it can do is press the button.
    fun start() {
        ContextCompat.registerReceiver(context, receiver, IntentFilter().apply { MESSAGES.forEach(::addAction) }, ContextCompat.RECEIVER_EXPORTED)
    }

    fun stop() {
        runCatching { context.unregisterReceiver(receiver) }
        release()
    }

    /** True if the key was the pencil's, so nobody else should act on it. */
    fun key(e: KeyEvent): Boolean {
        // The OnePlus Pencil 2 Pro is a keyboard with one key, F21, as far as Android knows. A pencil has
        // no other business sending keys, so whichever one it is, that is its button.
        val pencil = e.keyCode !in EVERYDAY && e.device?.name?.contains("pencil", ignoreCase = true) == true
        val known = pencil || e.keyCode in KEYS || e.keyCode == DOUBLE_TAP || (ownKey != 0 && e.keyCode == ownKey)
        if (e.repeatCount == 0 && e.action == KeyEvent.ACTION_DOWN && e.keyCode !in EVERYDAY) {
            note("key ${e.keyCode} ${KeyEvent.keyCodeToString(e.keyCode).removePrefix("KEYCODE_")}, scan ${e.scanCode}, from ${e.device?.name ?: "unknown"}")
            if (!known) strangeKey = e.keyCode
        }
        if (!known) return false
        if (e.keyCode == DOUBLE_TAP) { if (e.repeatCount == 0 && e.action == KeyEvent.ACTION_DOWN) act(onDoubleTap); return true }
        if (e.action == KeyEvent.ACTION_UP) note("let go after ${e.eventTime - e.downTime} ms")
        if (e.repeatCount == 0) button(e.action == KeyEvent.ACTION_DOWN)
        return true
    }

    private var pressed = 0

    /** Android's own stylus button, as reported along with the pen's position, on the page or over any panel. */
    fun motion(e: MotionEvent) {
        val tool = e.getToolType(0)
        if (tool != MotionEvent.TOOL_TYPE_STYLUS && tool != MotionEvent.TOOL_TYPE_ERASER) return
        val now = e.buttonState
        if (now == pressed) return
        val was = pressed
        pressed = now
        if (now != 0) note("standard button $now")
        if ((now != 0) != (was != 0)) button(now != 0)
    }

    private fun button(down: Boolean) {
        if (down == isDown) return
        if (!down) return release()
        isDown = true
        if (holds) clock.postDelayed(hold, HOLD_MS)
        else press()
    }

    private fun release() {
        clock.removeCallbacks(hold)
        val quick = isDown && !holding && holds
        isDown = false
        if (holding) { holding = false; onHold(false) } else if (quick) press()
    }

    /** One press can arrive by two routes at once. */
    private fun press() = act(onPress)

    private fun act(what: () -> Unit) {
        val now = SystemClock.uptimeMillis()
        if (now - lastPress < 350) return
        lastPress = now
        what()
    }

    private fun note(text: String) { heard = (listOf(text) + heard).take(10) }

    /** What the tablet's pencil service offers, for working out a pencil that stays silent. */
    fun service(): String = runCatching {
        val pm = context.packageManager
        val p = pm.getPackageInfo(SERVICE, PackageManager.GET_PERMISSIONS or PackageManager.GET_RECEIVERS or PackageManager.GET_SERVICES)
        buildString {
            append("Pencil service ${p.versionName}, double tap ${if (context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED) "allowed" else "not allowed"}")
            p.permissions?.forEach { append("\n  permission ${it.name} level ${it.protection}") }
            (p.services.orEmpty().toList() + p.receivers.orEmpty()).filter { it.exported }.forEach { append("\n  open ${it.name}") }
        }
    }.getOrDefault("No OPPO pencil service found")

    companion object {
        private const val SERVICE = "com.oplus.ipemanager"
        private const val PERMISSION = "com.oplus.ipemanager.permission.receiver.DOUBLE_CLICK"
        private const val HOLD_MS = 300L

        /** The first is what a OnePlus Pad 3 really sends; the other was seen in another app. Neither is publicly described. */
        private val MESSAGES = listOf("com.oplus.ipemanager.action.PENCIL_DOUBLE_CLICK", "com.oplus.pen.action.PENCIL_DOUBLE_CLICK")

        /** Android's four stylus keys. */
        private val KEYS = setOf(308, 309, 310, 311)

        /** What newer OPPO tablets send for a double tap. */
        private const val DOUBLE_TAP = 718

        /** Never the pencil's button, and not worth showing. */
        private val EVERYDAY = setOf(
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_APP_SWITCH,
        )

        /** The one in use, for the activity to pass its keys to. */
        var current: PenButton? = null
    }
}
