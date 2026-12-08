package neth.iecal.curbox.ui.views.dots

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * A small picture of what a smart group does. The same dots make up every picture, so one
 * idea turns into the next. When [DotMotion] is off it shows still pictures instead.
 */
class DotIdeaView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Picture {
        /** A ring with a light that runs around it. */
        LOOKING,

        /** A ring that stands for the time spent now. The part above the limit drifts off. */
        LIMIT,
        MOON,
        SUNRISE,
        PAUSE,
        LOCK,

        /** A disc that loses its color from one side. */
        GRAY,
        BELL,
        CHECK
    }

    private val pictures = Picture.values()
    private val shapes = pictures.map {
        when (it) {
            Picture.LOOKING, Picture.LIMIT -> DotShape.dial()
            Picture.MOON -> DotShape.moon()
            Picture.SUNRISE -> DotShape.sunrise()
            Picture.PAUSE -> DotShape.pause()
            Picture.LOCK -> DotShape.lock()
            Picture.GRAY -> DotShape.disc()
            Picture.BELL -> DotShape.bell()
            Picture.CHECK -> DotShape.check()
        }
    }

    // Shapes with fewer dots than this stack several dots on one spot.
    private val count = shapes.maxOf { it.count }
    private val random = Random(7)
    private val quirk = FloatArray(count) { random.nextFloat() }

    // Positions are in cells from the center, so a new size needs no work.
    private val x = FloatArray(count)
    private val y = FloatArray(count)
    private val speedX = FloatArray(count)
    private val speedY = FloatArray(count)
    private val alpha = FloatArray(count)
    private val tone = FloatArray(count)

    /** The picture each dot is in. During a change some dots are still in the old one. */
    private val dotPicture = IntArray(count)

    /** Seconds until the dot leaves for the current picture. */
    private val wait = FloatArray(count)

    private var picture = Picture.LOOKING
    private var keptShare = 1f
    private var keptShareShown = 1f
    private var time = 0f
    private var lastFrameNanos = 0L

    // Where place() wants the dot it was last asked about.
    private var placeX = 0f
    private var placeY = 0f
    private var placeAlpha = 1f
    private var placeTone = 1f

    private val ink = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
    private val accent = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
    private val mesh = DotMesh(count, LARGEST_DOT_DP * resources.displayMetrics.density)
    private val motion = DotMotion(context)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        settle()
    }

    /** Sets if the picture moves. Null leaves it to how fast the phone is. */
    fun setMotion(choice: Boolean?) {
        motion.choice = choice
        postInvalidateOnAnimation()
    }

    /** [kept] is the part of the ring that stays in [Picture.LIMIT], from 0 to 1. */
    fun show(next: Picture, kept: Float = 1f) {
        keptShare = kept
        if (next != picture) {
            picture = next
            for (i in 0 until count) wait[i] = 0.001f + quirk[i] * 0.16f
        }
        postInvalidateOnAnimation()
    }

    /** A small burst that answers a tap. */
    fun pulse() {
        if (!motion.isOn) return
        for (i in 0 until count) {
            val distance = max(1f, hypot(x[i], y[i]))
            val force = 60f + 120f * quirk[i]
            speedX[i] += x[i] / distance * force
            speedY[i] += y[i] / distance * force
        }
        postInvalidateOnAnimation()
    }

    private fun place(i: Int) {
        val shape = shapes[dotPicture[i]]
        val home = (i.toLong() * shape.count / count).toInt()
        val group = shape.groups[home]
        placeX = shape.xs[home]
        placeY = shape.ys[home]
        placeAlpha = 1f
        placeTone = 1f
        when (pictures[dotPicture[i]]) {
            Picture.LOOKING -> {
                val behind = (time * 0.6f - turnOf(placeX, placeY)).mod(1f)
                placeAlpha = 0.2f + 0.8f * (1f - behind) * (1f - behind)
            }
            Picture.LIMIT -> if (turnOf(placeX, placeY) > keptShareShown) {
                val drift = 1.1f + 0.05f * sin(time * 1.6f + quirk[i] * TURN)
                placeX *= drift
                placeY *= drift
                placeAlpha = 0.28f
                placeTone = 0f
            }
            Picture.MOON -> if (group == DotShape.DETAIL) {
                placeTone = 0f
                placeAlpha = 0.65f + 0.35f * sin(time * 2f + placeX)
            } else {
                placeY += sin(time * 1.2f) * 0.5f
            }
            Picture.SUNRISE -> when (group) {
                DotShape.DETAIL -> {
                    val reach = 1f + 0.05f * sin(time * 2f)
                    placeX *= reach
                    placeY = DotShape.HORIZON + (placeY - DotShape.HORIZON) * reach
                }
                DotShape.GROUND -> {
                    placeTone = 0f
                    placeAlpha = 0.45f
                }
            }
            Picture.PAUSE -> placeY *= 1f + 0.03f * sin(time * 1.6f)
            Picture.LOCK -> if (group == DotShape.DETAIL) placeTone = 0f
            Picture.GRAY -> if (placeX > sin(time * 0.7f) * 7f) {
                placeTone = 0f
                placeAlpha = 0.35f
            }
            Picture.BELL -> {
                // The clapper trails behind the bell.
                val late = if (group == DotShape.DETAIL) 0.5f else 0f
                val angle = sin(time * 2.2f - late) * 0.12f
                val fromTop = placeY + BELL_HANGS_FROM
                placeY = placeX * sin(angle) + fromTop * cos(angle) - BELL_HANGS_FROM
                placeX = placeX * cos(angle) - fromTop * sin(angle)
                if (group == DotShape.DETAIL) placeTone = 0f
            }
            Picture.CHECK -> Unit
        }
    }

    /** How far around a clock a spot is, from 0 to 1. */
    private fun turnOf(atX: Float, atY: Float) = (atan2(atX, -atY) / TURN).mod(1f)

    private fun step(dt: Float) {
        time += dt
        keptShareShown += (keptShare - keptShareShown) * min(1f, dt * 4f)
        val fade = min(1f, dt * 9f)
        for (i in 0 until count) {
            if (wait[i] > 0f) {
                wait[i] -= dt
                if (wait[i] <= 0f) {
                    dotPicture[i] = picture.ordinal
                    place(i)
                    // Leave sideways, so dots travel in arcs instead of straight lines.
                    speedX[i] -= (placeY - y[i]) * 2.4f
                    speedY[i] += (placeX - x[i]) * 2.4f
                }
            }
            place(i)
            val pull = 11f + 5f * quirk[i]
            speedX[i] += ((placeX - x[i]) * pull * pull - speedX[i] * 1.4f * pull) * dt
            speedY[i] += ((placeY - y[i]) * pull * pull - speedY[i] * 1.4f * pull) * dt
            x[i] += speedX[i] * dt
            y[i] += speedY[i] * dt
            alpha[i] += (placeAlpha - alpha[i]) * fade
            tone[i] += (placeTone - tone[i]) * fade
        }
    }

    /** Puts every dot straight in its place. Used when the dots may not move. */
    private fun settle() {
        keptShareShown = keptShare
        for (i in 0 until count) {
            wait[i] = 0f
            dotPicture[i] = picture.ordinal
            place(i)
            x[i] = placeX
            y[i] = placeY
            speedX[i] = 0f
            speedY[i] = 0f
            alpha[i] = placeAlpha
            tone[i] = placeTone
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        lastFrameNanos = 0L
        motion.restartWatch()
        if (isVisible) postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        if (motion.isOn) {
            val now = System.nanoTime()
            val elapsed = if (lastFrameNanos == 0L) 1f / 60f else (now - lastFrameNanos) / 1e9f
            if (lastFrameNanos != 0L) motion.onFrame(elapsed)
            lastFrameNanos = now
            // After a hiccup the motion slows down instead of jumping.
            step(min(elapsed, MAX_FRAME_SECONDS))
            postInvalidateOnAnimation()
        } else {
            settle()
        }
        val cell = min(width, height) / CELLS_ACROSS
        mesh.start(cell * DOT_FILL)
        for (i in 0 until count) {
            val opacity = (alpha[i] * 255f).toInt().coerceIn(0, 255)
            val color = ColorUtils.blendARGB(ink, accent, tone[i].coerceIn(0f, 1f))
            mesh.add(
                width / 2f + x[i] * cell,
                height / 2f + y[i] * cell,
                ColorUtils.setAlphaComponent(color, opacity)
            )
        }
        mesh.draw(canvas)
    }

    private companion object {
        const val TURN = (2 * PI).toFloat()
        const val CELLS_ACROSS = 54f
        const val DOT_FILL = 0.74f
        const val LARGEST_DOT_DP = 4f
        const val BELL_HANGS_FROM = 19f
        const val MAX_FRAME_SECONDS = 1f / 30f
    }
}
