package app.qalam

import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.qalam.ui.PenButton
import app.qalam.ui.Studio

class MainActivity : ComponentActivity() {
    /** Before anything else sees it, as the pencil's button works whatever is on screen. */
    override fun dispatchKeyEvent(event: KeyEvent) = PenButton.current?.key(event) == true || super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        PenButton.current?.motion(event)
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        PenButton.current?.motion(event)
        return super.dispatchTouchEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        // Ask for the fastest mode at the current resolution; the pen test shows what we really get.
        display?.let { d ->
            val now = d.mode
            d.supportedModes
                .filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }
                .maxByOrNull { it.refreshRate }
                ?.let { best -> window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId } }
        }
        setContent { Studio() }
    }
}
