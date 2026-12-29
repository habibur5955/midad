package app.qalam.art

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES20
import android.opengl.GLUtils
import android.view.Surface
import app.qalam.ink.Film
import app.qalam.ink.FilmPainter
import app.qalam.ink.FilmShape
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.math.roundToInt

/**
 * Turns pictures into an H.264 MP4 file, the kind every phone and site plays. The tablet's own
 * encoder does the work; pictures reach it through a small OpenGL surface, the one way in that lets
 * each picture carry its exact time. Use it from a single thread.
 */
class VideoWriter(file: File, private val width: Int, private val height: Int, private val fps: Int) : AutoCloseable {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    private val muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val info = MediaCodec.BufferInfo()
    private var track = -1
    private var screen: Screen? = null
    private var frames = 0

    init {
        try {
            codec.configure(
                MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    // Generous, so thin tails and paper grain stay clean. Still pictures use far less.
                    setInteger(MediaFormat.KEY_BIT_RATE, (width * height * fps * 0.11f).toInt().coerceIn(2_000_000, 24_000_000))
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
                    setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                    setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                },
                null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
            )
            val surface = codec.createInputSurface()
            codec.start()
            screen = Screen(surface, width, height)
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    /** Adds one picture. [changed] false means it is the same as the last one. */
    fun add(picture: Bitmap, changed: Boolean) {
        drain(false)
        screen!!.show(picture, changed, frames++ * 1_000_000_000L / fps)
    }

    fun finish() {
        codec.signalEndOfInputStream()
        drain(true)
        muxer.stop()
    }

    private fun drain(last: Boolean) {
        var idle = 0
        while (true) {
            val i = codec.dequeueOutputBuffer(info, if (last) 10_000 else 0)
            when {
                i == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!last) return else if (++idle > 1000) throw IOException("The encoder stopped answering")
                i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                }
                i >= 0 -> {
                    idle = 0
                    // Setup data is already in the track's format.
                    if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) muxer.writeSampleData(track, codec.getOutputBuffer(i)!!, info)
                    codec.releaseOutputBuffer(i, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
            }
        }
    }

    override fun close() {
        runCatching { codec.stop() }
        screen?.close()
        codec.release()
        runCatching { muxer.release() }
    }

    /** The encoder's input as something to draw a bitmap on. */
    private class Screen(private val surface: Surface, private val width: Int, private val height: Int) : AutoCloseable {
        private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private val context: android.opengl.EGLContext
        private val window: android.opengl.EGLSurface
        private var blank = true

        /** OpenGL reads this whenever it draws, so it must live as long as the surface. */
        private val corners = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))

        init {
            val version = IntArray(2)
            check(EGL14.eglInitialize(display, version, 0, version, 1)) { "No EGL" }
            val configs = arrayOfNulls<EGLConfig>(1)
            val want = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
            )
            check(EGL14.eglChooseConfig(display, want, 0, configs, 0, 1, IntArray(1), 0) && configs[0] != null) { "No EGL config" }
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            window = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
            check(EGL14.eglMakeCurrent(display, window, window, context)) { "No EGL surface" }

            fun shader(type: Int, code: String) = GLES20.glCreateShader(type).also {
                GLES20.glShaderSource(it, code)
                GLES20.glCompileShader(it)
            }
            val program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER, "attribute vec2 p; varying vec2 t; void main() { t = vec2(p.x, 1.0 - p.y); gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0); }"))
            GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER, "precision mediump float; varying highp vec2 t; uniform sampler2D s; void main() { gl_FragColor = vec4(texture2D(s, t).rgb, 1.0); }"))
            GLES20.glLinkProgram(program)
            val linked = IntArray(1).also { GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, it, 0) }
            check(linked[0] != 0) { "Shader: ${GLES20.glGetProgramInfoLog(program)}" }
            GLES20.glUseProgram(program)
            corners.position(0)
            val p = GLES20.glGetAttribLocation(program, "p")
            GLES20.glEnableVertexAttribArray(p)
            GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 0, corners)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0])
            // One texel to one pixel, and sizes that need not be powers of two.
            for ((k, v) in listOf(
                GLES20.GL_TEXTURE_MIN_FILTER to GLES20.GL_NEAREST, GLES20.GL_TEXTURE_MAG_FILTER to GLES20.GL_NEAREST,
                GLES20.GL_TEXTURE_WRAP_S to GLES20.GL_CLAMP_TO_EDGE, GLES20.GL_TEXTURE_WRAP_T to GLES20.GL_CLAMP_TO_EDGE,
            )) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, k, v)
            GLES20.glViewport(0, 0, width, height)
        }

        fun show(b: Bitmap, changed: Boolean, nanos: Long) {
            if (blank) GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0) else if (changed) GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, b)
            blank = false
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGLExt.eglPresentationTimeANDROID(display, window, nanos)
            if (!EGL14.eglSwapBuffers(display, window)) throw IOException("The encoder took no more pictures")
        }

        override fun close() {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, window)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            surface.release()
        }
    }

    companion object {
        const val FPS = 60
        private const val LONG_SIDE = 1920
        private const val SQUARE = 1080

        fun size(film: Film) = film.size(if (film.shape == FilmShape.Square) SQUARE else LONG_SIDE)

        /** Slow; run it off the main thread. [progress] gets 0 to 1 and answers false to stop. */
        fun write(film: Film, file: File, progress: (Float) -> Boolean) {
            val (w, h) = size(film)
            val painter = FilmPainter(film, w, h)
            VideoWriter(file, w, h, FPS).use { video ->
                val n = (film.length * FPS).roundToInt()
                for (i in 0 until n) {
                    video.add(painter.picture, painter.show(i / FPS.toFloat()))
                    if (i % 10 == 0 && !progress(i / n.toFloat())) throw CancellationException("Video stopped")
                }
                video.finish()
            }
        }
    }
}
