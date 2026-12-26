package neth.iecal.curbox.ui.views.dots

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * A living picture behind other content. The picture moves by itself, and its dots make way
 * for a finger. When [DotMotion] is off it stands still.
 *
 * It rests whenever it can: it draws fewer frames while nothing disturbs the dots, and none
 * while it is scrolled out of sight.
 */
class DotArtView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** A picture with everything needed to draw it, so it can be prepared off the main thread. */
    internal class Loaded(val picture: DotPicture, val mesh: DotMesh) {
        val count = picture.count

        // How far each dot is from its place in the picture, and how fast that changes.
        val offX = FloatArray(count)
        val offY = FloatArray(count)
        val speedX = FloatArray(count)
        val speedY = FloatArray(count)
        val heat = FloatArray(count)

        /** Seconds until the dot appears. */
        val wait = FloatArray(count)
        val shown = FloatArray(count)
        val quirk = Random(7).let { random -> FloatArray(count) { random.nextFloat() } }
    }

    private class Wave(val x: Float, val y: Float, var radius: Float = 0f)

    private val density = resources.displayMetrics.density
    private var loaded: Loaded? = null
    private var time = 0f
    private var lastFrameNanos = 0L
    private var isDisturbed = false

    /** Seconds the last frame chose to wait before the next one. */
    private var plannedWait = 0f

    private var touching = false
    private var touchX = 0f
    private var touchY = 0f
    private val waves = ArrayList<Wave>()

    private val visiblePart = Rect()
    private val scrollListener = ViewTreeObserver.OnScrollChangedListener {
        // Wakes the picture up when it scrolls back into view.
        if (lastFrameNanos == 0L && isInSight()) invalidate()
    }

    private val ink = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
    private val shades = run {
        val accent = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
        IntArray(SHADES) { ColorUtils.blendARGB(ink, accent, it / (SHADES - 1f)) and 0xFFFFFF }
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private val motion = DotMotion(context)
    private val canMove get() = motion.isOn

    /** Sets if the picture moves. Null leaves it to how fast the phone is. */
    fun setMotion(choice: Boolean?) {
        motion.choice = choice
        invalidate()
    }

    /** The size of one dp of the picture in pixels. */
    private fun scale() = min(width / DotPicture.WIDTH, height / DotPicture.HEIGHT * MAX_STRETCH)
    private fun left() = (width - DotPicture.WIDTH * scale()) / 2f

    /** Reads a picture. Call this off the main thread, then pass the result to [show]. */
    internal fun load(art: DotArt): Loaded {
        val picture = art.load(context, lightDots = MaterialColors.isColorLight(ink))
        return Loaded(picture, DotMesh(picture.count, picture.dotSize * density * 1.5f))
    }

    internal fun show(next: Loaded) {
        loaded = next
        time = 0f
        lastFrameNanos = 0L
        motion.restartWatch()
        waves.clear()
        val picture = next.picture
        picture.pose(0f)
        if (canMove) {
            for (i in 0 until next.count) {
                next.offX[i] = picture.startX(i) - picture.x[i]
                next.offY[i] = picture.startY(i) - picture.y[i]
                // Leave sideways, so dots travel in arcs instead of straight lines.
                next.speedX[i] = next.offY[i] * 2f
                next.speedY[i] = -next.offX[i] * 2f
                next.heat[i] = next.quirk[i]
                next.wait[i] = picture.startDelay(i) + next.quirk[i] * 0.15f
            }
            isDisturbed = true
        }
        invalidate()
    }

    // Only touches that nothing in front wants end up here. Scrolling still takes over.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (loaded == null || !canMove) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        react(event, event.x, event.y)
        return true
    }

    /** Lets the dots react to touches on a view in front, which still handles them itself. */
    @SuppressLint("ClickableViewAccessibility")
    fun alsoFollowTouchesOn(front: View) {
        val frontAt = IntArray(2)
        val artAt = IntArray(2)
        front.setOnTouchListener { _, event ->
            front.getLocationInWindow(frontAt)
            getLocationInWindow(artAt)
            react(event, frontAt[0] - artAt[0] + event.x, frontAt[1] - artAt[1] + event.y)
            false
        }
    }

    private fun react(event: MotionEvent, atX: Float, atY: Float) {
        if (loaded == null || !canMove) return
        touchX = (atX - left()) / scale()
        touchY = atY / scale()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                if (waves.size >= MAX_WAVES) waves.removeAt(0)
                waves += Wave(touchX, touchY)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touching = false
        }
        isDisturbed = true
        postInvalidateOnAnimation()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(scrollListener)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnScrollChangedListener(scrollListener)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        lastFrameNanos = 0L
        motion.restartWatch()
        if (isVisible) invalidate()
    }

    private fun isInSight() = isShown && getLocalVisibleRect(visiblePart)

    override fun onDraw(canvas: Canvas) {
        val current = loaded ?: return
        if (canMove) {
            val now = System.nanoTime()
            val elapsed = if (lastFrameNanos == 0L) 1f / 60f else (now - lastFrameNanos) / 1e9f
            if (lastFrameNanos != 0L) motion.onFrame(elapsed, plannedWait)
            // After a hiccup the motion slows down instead of jumping.
            val dt = min(elapsed, MAX_FRAME_SECONDS)
            time += dt
            current.picture.pose(time)
            if (isDisturbed) {
                // Springs need small steps to stay calm.
                step(current, dt / 2f)
                step(current, dt / 2f)
            }
            if (isInSight()) {
                lastFrameNanos = now
                plannedWait = if (isDisturbed) 0f else IDLE_FRAME_MS / 1000f
                if (isDisturbed) postInvalidateOnAnimation() else postInvalidateDelayed(IDLE_FRAME_MS)
            } else {
                lastFrameNanos = 0L
            }
        } else {
            settle(current)
        }
        drawDots(canvas, current)
    }

    /** Puts every dot straight in its place, also when the motion stops halfway. */
    private fun settle(current: Loaded) {
        current.offX.fill(0f)
        current.offY.fill(0f)
        current.speedX.fill(0f)
        current.speedY.fill(0f)
        current.heat.fill(0f)
        current.wait.fill(0f)
        current.shown.fill(1f)
        waves.clear()
        touching = false
        isDisturbed = false
        lastFrameNanos = 0L
    }

    private fun step(current: Loaded, dt: Float) {
        for (w in waves.indices) waves[w].radius += WAVE_SPEED * dt
        waves.removeAll { it.radius > DotPicture.HEIGHT * 1.2f }

        val picture = current.picture
        val offX = current.offX
        val offY = current.offY
        val speedX = current.speedX
        val speedY = current.speedY
        val heat = current.heat
        val cooling = exp(-2.6f * dt)
        val appearing = min(1f, dt * 5f)
        var unrest = 0f

        for (i in 0 until current.count) {
            if (current.wait[i] > 0f) {
                current.wait[i] -= dt
                unrest = 1f
                continue
            }
            current.shown[i] += (1f - current.shown[i]) * appearing
            heat[i] *= cooling

            val pull = 7f + 4f * current.quirk[i]
            var forceX = -offX[i] * pull * pull - speedX[i] * 1.4f * pull
            var forceY = -offY[i] * pull * pull - speedY[i] * 1.4f * pull
            if (touching) {
                val dx = picture.x[i] + offX[i] - touchX
                val dy = picture.y[i] + offY[i] - touchY
                val squared = dx * dx + dy * dy
                if (squared < TOUCH_RADIUS * TOUCH_RADIUS && squared > 0.01f) {
                    val distance = sqrt(squared)
                    val near = 1f - distance / TOUCH_RADIUS
                    forceX += dx / distance * near * TOUCH_FORCE
                    forceY += dy / distance * near * TOUCH_FORCE
                    heat[i] = max(heat[i], near * 1.4f)
                }
            }
            for (w in waves.indices) {
                val wave = waves[w]
                val dx = picture.x[i] + offX[i] - wave.x
                val dy = picture.y[i] + offY[i] - wave.y
                val distance = sqrt(dx * dx + dy * dy)
                val off = abs(distance - wave.radius)
                if (off < WAVE_BAND && distance > 0.1f) {
                    val near = 1f - off / WAVE_BAND
                    forceX += dx / distance * near * WAVE_FORCE
                    forceY += dy / distance * near * WAVE_FORCE
                    heat[i] = max(heat[i], near * 0.7f)
                }
            }
            speedX[i] += forceX * dt
            speedY[i] += forceY * dt
            offX[i] += speedX[i] * dt
            offY[i] += speedY[i] * dt
            unrest = max(unrest, abs(offX[i]) + abs(offY[i]) + (abs(speedX[i]) + abs(speedY[i])) * 0.1f + heat[i])
        }
        isDisturbed = touching || waves.isNotEmpty() || unrest > 0.05f
    }

    private fun drawDots(canvas: Canvas, current: Loaded) {
        val picture = current.picture
        val mesh = current.mesh
        val scale = scale()
        val left = left()
        // On wide screens the view ends before the picture does.
        val bottom = min(DotPicture.HEIGHT, height / scale)
        mesh.start(picture.dotSize * scale)
        for (i in 0 until current.count) {
            val atX = picture.x[i] + current.offX[i]
            val atY = picture.y[i] + current.offY[i]
            // The picture melts into the screen at the top and bottom instead of being cut off.
            val edge = min(atY / TOP_FADE, (bottom - atY) / BOTTOM_FADE).coerceIn(0f, 1f)
            val warmth = min(1f, current.heat[i])
            val strength = INK_STRENGTH + (ACCENT_STRENGTH - INK_STRENGTH) * max(picture.tone[i], warmth)
            val opacity = (picture.alpha[i] * current.shown[i] * edge * strength * 255f).toInt()
            if (opacity <= 2) continue
            // Heat pushes a dot to the other color, so a touch shows up everywhere.
            val shade = picture.tone[i] + (1f - 2f * picture.tone[i]) * warmth
            val color = shades[(shade * (SHADES - 1)).toInt().coerceIn(0, SHADES - 1)]
            mesh.add(left + atX * scale, atY * scale, color or (min(opacity, 255) shl 24))
        }
        mesh.draw(canvas)
    }

    private companion object {
        const val SHADES = 32

        /** Quiet enough to read the numbers in front. */
        const val INK_STRENGTH = 0.58f
        const val ACCENT_STRENGTH = 0.8f

        const val TOP_FADE = 18f
        const val BOTTOM_FADE = 80f

        /** On wide screens the picture may grow past the bottom, but not by much. */
        const val MAX_STRETCH = 1.25f
        const val MAX_FRAME_SECONDS = 1f / 25f
        const val IDLE_FRAME_MS = 24L

        const val TOUCH_RADIUS = 62f
        const val TOUCH_FORCE = 6500f
        const val WAVE_SPEED = 620f
        const val WAVE_BAND = 36f
        const val WAVE_FORCE = 3200f
        const val MAX_WAVES = 3
    }
}
