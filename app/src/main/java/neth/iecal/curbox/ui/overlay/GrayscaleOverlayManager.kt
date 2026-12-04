package neth.iecal.curbox.ui.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.view.View
import android.view.WindowManager

/**
 * Fallback for when Curbox cannot switch on the system monochrome filter.
 * An overlay cannot desaturate the windows below it, so this lays a translucent
 * neutral gray over the whole screen. Blending every pixel toward the same gray
 * fades colors, at the cost of fading contrast by the same amount.
 */
class GrayscaleOverlayManager(private val context: Context) {

    companion object {
        // Higher alpha removes more color but also flattens contrast.
        private const val OVERLAY_ALPHA = 150
        // A darker gray adds less gray to each pixel, so it dims the screen but leaves
        // more color behind. Middle gray removes the most color.
        private const val OVERLAY_GRAY = 128
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var overlayView: View? = null

    val isShowing: Boolean get() = overlayView != null

    fun show() {
        if (overlayView != null) return
        val view = View(context).apply {
            setBackgroundColor(Color.argb(OVERLAY_ALPHA, OVERLAY_GRAY, OVERLAY_GRAY, OVERLAY_GRAY))
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                setFitInsetsTypes(0)
            }
        }
        windowManager.addView(view, params)
        overlayView = view
    }

    fun hide() {
        val view = overlayView ?: return
        overlayView = null
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
            // Already detached
        }
    }
}
