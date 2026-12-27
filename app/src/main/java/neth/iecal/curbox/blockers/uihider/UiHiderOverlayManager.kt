package neth.iecal.curbox.blockers.uihider

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import neth.iecal.curbox.services.BaseBlockingService

/** One overlay rectangle requested by a script run. [color] of null adopts the dark-mode default. */
data class DrawCommand(
    val key: String,
    val bounds: Rect,
    val color: Int?,
    val blockTouches: Boolean
)

/**
 * Shows the covers UIHider scripts ask for. A single see through window paints all of them, so any
 * number of covers appears, moves, and goes away in one frame. Android needs several frames to add
 * or resize a window, and glides a moved one to its new place.
 *
 * Covers that block touches also get an empty window of their own, which only catches the touches.
 *
 * Works on its own thread, since the main thread often waits for the app in front to answer.
 */
class UiHiderOverlayManager(private val service: BaseBlockingService) {

    private val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val thread = HandlerThread("UiHiderCovers", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)

    private class TouchCatcher(val view: View, val bounds: Rect)

    private var painter: Painter? = null
    private val touchCatchers = HashMap<String, TouchCatcher>()
    private val removeIdlePainter = Runnable { removePainter() }

    companion object {
        private const val MAX_OVERLAY_COUNT = 100
        /** Keeps the empty window for a moment, so the next cover does not wait for a new one. */
        private const val IDLE_PAINTER_MS = 3_000L
    }

    /** Gets the window ready, so the first cover does not have to wait for it. */
    fun prepare() = onThread {
        if (painter == null) addPainter()
        removePainterWhenIdle()
    }

    /** Replace the on-screen overlay set with [commands]. Safe to call from any thread. */
    fun apply(commands: List<DrawCommand>) = onThread {
        // A key used twice stands for one cover, and the last one counts.
        val covers = commands.filterNot { it.bounds.isEmpty }.associateBy { it.key }.values.take(MAX_OVERLAY_COUNT)

        if (covers.isNotEmpty() && painter == null) addPainter()
        painter?.show(covers)
        removePainterWhenIdle()

        val touchCovers = covers.filter { it.blockTouches }
        val wanted = touchCovers.mapTo(HashSet()) { it.key }
        val iterator = touchCatchers.iterator()
        while (iterator.hasNext()) {
            val (key, catcher) = iterator.next()
            if (key !in wanted) {
                removeView(catcher.view)
                iterator.remove()
            }
        }
        touchCovers.forEach(::catchTouches)
    }

    fun clearAll() = apply(emptyList())

    /** Removes everything for good. The manager can't be used after this. */
    fun close() = onThread {
        touchCatchers.values.forEach { removeView(it.view) }
        touchCatchers.clear()
        removePainter()
        // Also drops covers a last run may have sent in the meantime.
        thread.quit()
    }

    private fun onThread(work: () -> Unit) {
        handler.post {
            try {
                work()
            } catch (e: Exception) {
                Log.e("UiHider", "Error applying overlays", e)
            }
        }
    }

    private fun addPainter() {
        val view = Painter(service)
        val params = coverLayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        )
        windowManager.addView(view, params)
        painter = view
    }

    private fun removePainterWhenIdle() {
        handler.removeCallbacks(removeIdlePainter)
        if (painter?.isEmpty == true) handler.postDelayed(removeIdlePainter, IDLE_PAINTER_MS)
    }

    private fun removePainter() {
        painter?.let(::removeView)
        painter = null
    }

    private fun catchTouches(cover: DrawCommand) {
        val bounds = cover.bounds
        val existing = touchCatchers[cover.key]
        if (existing?.bounds == bounds) return

        val params = coverLayoutParams(bounds.width(), bounds.height()).apply {
            x = bounds.left
            y = bounds.top
        }
        try {
            if (existing == null) {
                val view = View(service).apply { hideFromAccessibility() }
                windowManager.addView(view, params)
                touchCatchers[cover.key] = TouchCatcher(view, Rect(bounds))
            } else {
                windowManager.updateViewLayout(existing.view, params)
                existing.bounds.set(bounds)
            }
        } catch (e: Exception) {
            Log.e("UiHider", "Failed to block touches", e)
        }
    }

    private fun removeView(view: View) {
        try {
            windowManager.removeViewImmediate(view)
        } catch (_: Exception) {}
    }

    /** Paints every cover at its place on the screen. */
    @SuppressLint("ViewConstructor")
    private class Painter(context: Context) : View(context) {

        private var covers: List<DrawCommand> = emptyList()
        private val paint = Paint()
        private val location = IntArray(2)

        val isEmpty get() = covers.isEmpty()

        init {
            hideFromAccessibility()
        }

        fun show(covers: List<DrawCommand>) {
            this.covers = covers
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            // The window may start below the status bar or next to the navigation bar.
            getLocationOnScreen(location)
            canvas.translate(-location[0].toFloat(), -location[1].toFloat())
            for (cover in covers) {
                paint.color = cover.color ?: context.defaultCoverColor()
                canvas.drawRect(cover.bounds, paint)
            }
        }
    }
}

/** For a window that sits at exact places on the screen, even behind the status bar and the camera. */
internal fun coverLayoutParams(width: Int, height: Int, extraFlags: Int = 0) = WindowManager.LayoutParams(
    width, height,
    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or extraFlags,
    PixelFormat.TRANSLUCENT
).apply {
    gravity = Gravity.TOP or Gravity.START
    // Without this Android moves covers at the top of the screen down, below the camera.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) setCanPlayMoveAnimation(false)
}

/** The color of a cover whose script does not name one, which blends in with most apps. */
internal fun Context.defaultCoverColor(): Int {
    val dark = (resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    return if (dark) Color.BLACK else Color.WHITE
}

/** Covers have nothing to read out, and their events would only make Curbox look at the screen again. */
internal fun View.hideFromAccessibility() {
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}
