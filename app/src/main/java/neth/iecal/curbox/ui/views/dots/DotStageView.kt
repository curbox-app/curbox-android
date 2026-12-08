package neth.iecal.curbox.ui.views.dots

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.color.MaterialColors
import neth.iecal.curbox.utils.AsciiArt
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The moving picture behind onboarding and the welcome screen that follows it.
 *
 * One set of dots acts out every scene. Each dot is pulled to its place in the current
 * scene by a spring, so scenes flow into each other, can be interrupted at any point, and
 * give way to a finger. With system animations turned off it shows still pictures instead.
 */
class DotStageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Scene {
        /** A phone with a feed that keeps scrolling. */
        PHONE,
        BRAIN,

        /** One block for each week of the year. */
        YEAR,

        /** A person sitting still. */
        CALM,

        /** One key for each permission. */
        KEYS,
        LOGO,

        /** Tulips that grow and then open one by one. */
        BOUQUET
    }

    private val density = resources.displayMetrics.density
    private val random = Random(7)

    private val shapes = Scene.values().map {
        when (it) {
            Scene.PHONE -> DotShape.phone()
            Scene.BRAIN -> DotShape.fromBraille(AsciiArt.load(context, "ascii_brain"))
            Scene.YEAR -> DotShape.year()
            Scene.CALM -> DotShape.fromBraille(AsciiArt.load(context, "ascii_meditate"))
            Scene.KEYS -> DotShape.keys()
            Scene.LOGO -> DotShape.logo()
            Scene.BOUQUET -> DotShape.bouquet(AsciiArt.load(context, "ascii_hello"))
        }
    }

    // Shapes with fewer dots than this stack several dots on one spot.
    private val count = shapes.maxOf { it.count }

    private val x = FloatArray(count)
    private val y = FloatArray(count)
    private val speedX = FloatArray(count)
    private val speedY = FloatArray(count)
    private val targetX = FloatArray(count)
    private val targetY = FloatArray(count)
    private val alpha = FloatArray(count)
    private val tone = FloatArray(count)
    private val heat = FloatArray(count)
    private val falling = BooleanArray(count)

    /** The scene each dot is in. During a change some dots are still in the old one. */
    private val dotScene = IntArray(count)

    /** Seconds until the dot leaves for the current scene. */
    private val wait = FloatArray(count)

    /** Seconds since the dot joined its scene. */
    private val age = FloatArray(count)

    /** A fixed random number from 0 to 1 that makes each dot behave a little differently. */
    private val quirk = FloatArray(count) { random.nextFloat() }

    private var scene: Scene? = null
    private val slot = RectF()
    private val left = FloatArray(shapes.size)
    private val top = FloatArray(shapes.size)
    private val cell = FloatArray(shapes.size)
    private var dotSize = 0f

    private var time = 0f
    private var lastFrameNanos = 0L

    private var scroll = 0f
    private var sinceFlick = 0f

    private var lostWeeks = 0
    private var lostWeeksShown = 0f

    private val granted = BooleanArray(DotShape.KEY_COUNT)
    private val swing = FloatArray(DotShape.KEY_COUNT)
    private val swingSpeed = FloatArray(DotShape.KEY_COUNT)
    private val swingSin = FloatArray(DotShape.KEY_COUNT)
    private val swingCos = FloatArray(DotShape.KEY_COUNT)

    private var touching = false
    private var touchX = 0f
    private var touchY = 0f

    private class Wave(val x: Float, val y: Float, val power: Float, var radius: Float = 0f)

    private val waves = ArrayList<Wave>()
    private var nextIdleWave = IDLE_WAVE_SECONDS

    // Where place() wants the dot it was last asked about.
    private var placeX = 0f
    private var placeY = 0f
    private var placeAlpha = 1f
    private var placeTone = 0f

    private val ink = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface)
    private val accent = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary)
    private val shades = IntArray(SHADES) { ColorUtils.blendARGB(ink, accent, it / (SHADES - 1f)) and 0xFFFFFF }

    // Every dot is a small square with a picture of a circle on it. Thousands of real circles
    // would be too slow, but the squares can all be drawn in one go.
    private val circle = createCircle()
    private val corners = FloatArray(count * 8)
    private val circleCorners = FloatArray(count * 8)
    private val cornerColors = IntArray(count * 4)
    private val triangles = ShortArray(count * 6)
    private val meshPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        shader = BitmapShader(circle, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val size = circle.width.toFloat()
        for (i in 0 until count) {
            circleCorners[i * 8 + 2] = size
            circleCorners[i * 8 + 5] = size
            circleCorners[i * 8 + 6] = size
            circleCorners[i * 8 + 7] = size
            for (corner in 0 until 6) triangles[i * 6 + corner] = (i * 4 + SQUARE[corner]).toShort()
        }
    }

    private val oldPaint = Paint().apply { strokeCap = Paint.Cap.SQUARE }

    private fun createCircle(): Bitmap {
        // A little larger than the largest dot, so it is never scaled up.
        val size = (MAX_CELL_DP * density * 1.2f).toInt().coerceAtLeast(6)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        Canvas(bitmap).drawCircle(size / 2f, size / 2f, size / 2f - 1f, paint)
        return bitmap
    }

    private val canMove get() = ValueAnimator.areAnimatorsEnabled()

    /** How far the feed has come to rest, from 0 to 1. At 1 the stage moves on to [Scene.CALM]. */
    var calm = 0f
        set(value) {
            field = value
            if (value >= 1f && scene == Scene.PHONE) {
                scene = Scene.CALM
                // Dots still in the feed leave now.
                for (i in 0 until count) if (dotScene[i] != Scene.CALM.ordinal) wait[i] = quirk[i] * 0.1f + 0.001f
                nextIdleWave = IDLE_WAVE_SECONDS
                waveFromCenter(1f)
            }
            refresh()
        }

    /** Sets the area the picture may fill, in this view's coordinates. */
    fun setSlot(area: RectF) {
        if (slot == area) return
        slot.set(area)
        updatePlacement()
        refresh()
    }

    /** Starts with a finished picture instead of building it. Needs a slot first. */
    fun startWith(first: Scene) {
        scene = first
        settle()
        refresh()
    }

    fun show(next: Scene) {
        if (scene == next) return
        val previous = scene
        scene = next
        touching = false
        if (next == Scene.PHONE) calm = 0f
        if (next == Scene.KEYS) for (key in swing.indices) swing[key] = 0.5f - key * 0.5f
        if (next != Scene.YEAR) {
            lostWeeks = 0
            lostWeeksShown = 0f
        }
        nextIdleWave = IDLE_WAVE_SECONDS

        val centerX = slot.centerX()
        val centerY = slot.centerY()
        for (i in 0 until count) {
            if (falling[i]) land(i)
            if (previous == null) {
                // The first picture rises from below the screen.
                x[i] = centerX + (quirk[i] - 0.5f) * slot.width()
                y[i] = floor()
                targetX[i] = x[i]
                targetY[i] = y[i]
            }
            val shape = shapes[next.ordinal]
            val home = home(i, shape)
            wait[i] = 0.001f + when (next) {
                Scene.PHONE -> shape.ys[home] / shape.height * 0.3f + quirk[i] * 0.12f
                Scene.BRAIN -> quirk[i] * 0.06f
                Scene.YEAR -> DotShape.weekOf(shape.groups[home]) * 0.009f + quirk[i] * 0.08f
                Scene.CALM -> quirk[i] * 0.2f
                Scene.KEYS -> min(shape.groups[home], 2) * 0.11f + quirk[i] * 0.14f
                Scene.LOGO -> shape.ys[home] / shape.height * 0.28f + quirk[i] * 0.05f
                // Grows from the ground up, and the flowers come last.
                Scene.BOUQUET -> if (shape.groups[home] == DotShape.STEMS) {
                    (1f - shape.ys[home] / shape.height) * 0.5f + quirk[i] * 0.08f
                } else {
                    0.35f + shape.groups[home] * 0.12f + quirk[i] * 0.06f
                }
            }
            if (next == Scene.BRAIN) {
                // Burst apart before coming together.
                val dx = x[i] - centerX
                val dy = y[i] - centerY
                val distance = max(1f, distance(dx, dy))
                val force = (500f + 1500f * quirk[i]) * density
                speedX[i] += dx / distance * force
                speedY[i] += dy / distance * force
                heat[i] = quirk[i]
            }
        }
        refresh()
    }

    /** Lets this many weeks fall out of [Scene.YEAR], or brings them back. */
    fun setLostWeeks(weeks: Int) {
        lostWeeks = weeks
        refresh()
    }

    /** Lights up the key of a permission. A key that was just granted also jingles. */
    fun setKeyGranted(key: Int, isGranted: Boolean, jingle: Boolean) {
        granted[key] = isGranted
        if (jingle) {
            for (other in swingSpeed.indices) swingSpeed[other] += if (other == key) 9f else 3f
        }
        refresh()
    }

    /** A small nudge that points out the key that is up next. */
    fun nudgeKey(key: Int) {
        swingSpeed[key] += 2.2f
        refresh()
    }

    /** Lets a finger on [area] play with the dots behind it. */
    @SuppressLint("ClickableViewAccessibility")
    fun followTouchesOn(area: View) {
        val areaAt = IntArray(2)
        val stageAt = IntArray(2)
        var tickX = 0f
        var tickY = 0f
        area.setOnTouchListener { _, event ->
            area.getLocationInWindow(areaAt)
            getLocationInWindow(stageAt)
            val x = areaAt[0] - stageAt[0] + event.x
            val y = areaAt[1] - stageAt[1] + event.y
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    area.parent.requestDisallowInterceptTouchEvent(true)
                    touch(x, y)
                    area.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    tickX = x
                    tickY = y
                }
                MotionEvent.ACTION_MOVE -> {
                    touch(x, y)
                    if (distance(x - tickX, y - tickY) > TICK_EVERY_DP * density) {
                        area.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        tickX = x
                        tickY = y
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> release()
            }
            true
        }
    }

    fun touch(atX: Float, atY: Float) {
        if (touching && scene == Scene.KEYS) swingKeys(atX - touchX, atY - touchY)
        if (!touching) wave(atX, atY, 0.45f)
        touching = true
        touchX = atX
        touchY = atY
        refresh()
    }

    fun release() {
        touching = false
    }

    /** Sends a ring through the dots. */
    fun wave(atX: Float, atY: Float, power: Float) {
        if (!canMove) return
        if (waves.size >= MAX_WAVES) waves.removeAt(0)
        waves += Wave(atX, atY, power)
        refresh()
    }

    fun waveFromCenter(power: Float) = wave(slot.centerX(), slot.centerY(), power)

    private fun swingKeys(moveX: Float, moveY: Float) {
        val ringX = ringX()
        val ringY = ringY()
        val dx = touchX - ringX
        val dy = touchY - ringY
        val distance = distance(dx, dy)
        val keyLength = DotShape.KEY_LENGTH * cell[Scene.KEYS.ordinal]
        if (distance < keyLength * 0.2f || distance > keyLength * 1.15f) return
        // Zero points straight down, the way a key hangs.
        val angle = atan2(-dx, dy)
        val key = (0 until DotShape.KEY_COUNT).minByOrNull { abs(restAngle(it) + swing[it] - angle) } ?: return
        if (abs(restAngle(key) + swing[key] - angle) > 0.4f) return
        val turn = (-moveX * dy + moveY * dx) / (distance * distance)
        swingSpeed[key] = (swingSpeed[key] + turn * 14f).coerceIn(-14f, 14f)
    }

    private fun ringX() = slot.centerX()
    private fun ringY() = top[Scene.KEYS.ordinal] + DotShape.KEY_RING_RADIUS * cell[Scene.KEYS.ordinal]
    private fun restAngle(key: Int) = (1 - key) * KEY_SPREAD

    private fun home(dot: Int, shape: DotShape) = (dot.toLong() * shape.count / count).toInt()

    // Much faster than hypot(), which adds up over thousands of dots.
    private fun distance(dx: Float, dy: Float) = sqrt(dx * dx + dy * dy)

    /** Just below the visible screen. The stage can draw past its own bottom edge. */
    private fun floor() = max(height, rootView?.height ?: 0) + 24f * density

    /**
     * The height down to the system bar, even if the stage itself reaches behind it. The logo
     * is centered in it, so it sits in the same spot when onboarding hands over to the welcome screen.
     */
    private fun fullHeight(): Float {
        val at = IntArray(2)
        getLocationInWindow(at)
        val systemBar = ViewCompat.getRootWindowInsets(this)
            ?.getInsets(WindowInsetsCompat.Type.systemBars())?.bottom ?: 0
        return rootView.height - systemBar - (at[1] - translationY)
    }

    private fun updatePlacement() {
        if (width == 0 || slot.isEmpty) return
        val fullHeight = fullHeight()
        for (candidate in Scene.values()) {
            val index = candidate.ordinal
            val shape = shapes[index]
            // The logo is the closing shot, so it gets the whole screen.
            val areaWidth = if (candidate == Scene.LOGO) width * 0.8f else slot.width()
            val areaHeight = if (candidate == Scene.LOGO) fullHeight * 0.4f else slot.height()
            val centerX = if (candidate == Scene.LOGO) width / 2f else slot.centerX()
            val centerY = if (candidate == Scene.LOGO) fullHeight / 2f else slot.centerY()
            val size = min(min(areaWidth / shape.width, areaHeight / shape.height), MAX_CELL_DP * density)
            cell[index] = size
            left[index] = centerX - (shape.width - 1) * size / 2f
            top[index] = centerY - (shape.height - 1) * size / 2f
            // The year has a caption below it, so it sits closer to that.
            if (candidate == Scene.YEAR) top[index] += (areaHeight - shape.height * size) * 0.25f
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        updatePlacement()
        refresh()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        lastFrameNanos = 0L
        if (isVisible) refresh()
    }

    private fun refresh() = postInvalidateOnAnimation()

    /** Works out where a dot belongs in its own scene. */
    private fun place(i: Int) {
        val index = dotScene[i]
        val shape = shapes[index]
        val home = home(i, shape)
        val group = shape.groups[home]
        val size = cell[index]
        placeX = left[index] + shape.xs[home] * size
        placeY = top[index] + shape.ys[home] * size
        placeAlpha = 1f
        placeTone = 0f
        when (index) {
            PHONE -> if (group == DotShape.PHONE_FEED) {
                val rows = DotShape.FEED_ROWS
                val row = ((shape.ys[home] - scroll) % rows + rows) % rows
                placeY = top[index] + (DotShape.FEED_TOP + row) * size
                placeAlpha = if (row <= DotShape.FEED_VISIBLE_ROWS - 1) 1f else 0f
            }
            BRAIN -> {
                val breath = 1f + 0.012f * sin(time * 1.9f)
                placeX = slot.centerX() + (placeX - slot.centerX()) * breath
                placeY = slot.centerY() + (placeY - slot.centerY()) * breath
            }
            YEAR -> {
                val isLost = DotShape.weekOf(group) + quirk[i] > DotShape.WEEKS - lostWeeksShown
                if (isLost) placeAlpha = 0.3f else placeTone = 1f
                // The corners never fall. They mark the hole.
                val shouldFall = isLost && !DotShape.isWeekCorner(group)
                if (shouldFall && !falling[i]) {
                    falling[i] = true
                    speedX[i] = (quirk[i] - 0.5f) * 90f * density
                    speedY[i] = -quirk[i] * 120f * density
                }
                if (!shouldFall && falling[i]) land(i)
            }
            CALM -> {
                placeY += sin(time * 1.5f) * 5f * density
                placeTone = if (scene == Scene.CALM) 1f else 0f
            }
            KEYS -> {
                placeX = ringX() + shape.xs[home] * size
                placeY = ringY() + shape.ys[home] * size
                if (group < DotShape.KEY_COUNT) {
                    placeX = ringX() + (shape.xs[home] * swingCos[group] - shape.ys[home] * swingSin[group]) * size
                    placeY = ringY() + (shape.xs[home] * swingSin[group] + shape.ys[home] * swingCos[group]) * size
                    placeTone = if (granted[group]) 1f else 0f
                } else if (granted.all { it }) {
                    placeTone = 1f
                }
            }
            LOGO -> placeTone = 1f
            BOUQUET -> {
                if (group != DotShape.STEMS) {
                    // A bud first. It opens a little too far and then relaxes.
                    val opening = max(0f, age[i] - BUD_SECONDS)
                    val open = 1f - exp(-4.5f * opening) * cos(6f * opening)
                    val baseX = left[index] + DotShape.tulipBaseX(group) * size
                    val baseY = top[index] + DotShape.tulipBaseY(group) * size
                    placeX = baseX + (placeX - baseX) * (0.25f + 0.75f * open)
                    placeY = baseY + (placeY - baseY) * (0.55f + 0.45f * open)
                    placeTone = 1f
                }
                // A light breeze. The ribbon is held still and the flowers move the most.
                val reach = 1f - shape.ys[home] / shape.height
                placeX += sin(time * 1.3f - reach * 1.2f) * reach * reach * 4f * size
            }
        }
    }

    /** Ends a fall, so the spring can pull the dot back up. */
    private fun land(i: Int) {
        falling[i] = false
        y[i] = min(y[i], floor())
        speedX[i] = 0f
        speedY[i] = 0f
    }

    private fun join(i: Int, next: Int) {
        dotScene[i] = next
        age[i] = 0f
        place(i)
        // Leave sideways, so dots travel in arcs instead of straight lines.
        val curve = if (next == BRAIN) 0f else 2.4f * (if (quirk[i] > 0.3f) 1f else -1f)
        speedX[i] += -(placeY - y[i]) * curve
        speedY[i] += (placeX - x[i]) * curve
        targetX[i] = placeX
        targetY[i] = placeY
    }

    private fun step(dt: Float) {
        val current = scene ?: return
        time += dt
        stepFeed(dt)
        stepKeys(dt)
        stepWaves(dt)

        val weekStep = (if (lostWeeks < lostWeeksShown) WEEKS_BACK_PER_SECOND else WEEKS_LOST_PER_SECOND) * dt
        lostWeeksShown += (lostWeeks - lostWeeksShown).coerceIn(-weekStep, weekStep)

        val size = cell[current.ordinal] * DOT_FILL
        dotSize = if (dotSize == 0f) size else dotSize + (size - dotSize) * min(1f, dt * 7f)

        val bottom = floor()
        val gravity = 3400f * density
        val touchRadius = TOUCH_RADIUS_DP * density
        val touchForce = 9000f * density
        val cooling = exp(-2.6f * dt)
        val alphaStep = min(1f, dt * 11f)
        val toneStep = min(1f, dt * 8f)

        for (i in 0 until count) {
            age[i] += dt
            heat[i] *= cooling

            if (wait[i] > 0f) {
                wait[i] -= dt
                if (wait[i] <= 0f) join(i, current.ordinal)
            } else {
                // While the finger holds the feed still, its dots leave one by one.
                if (current == Scene.PHONE) {
                    val wanted = if (calm > calmThreshold(i)) CALM else PHONE
                    if (dotScene[i] != wanted) join(i, wanted)
                }
                place(i)
                if (!falling[i]) {
                    // Dots keep up with a moving picture. Only a new picture makes them travel.
                    val carry = if (dotScene[i] == KEYS) 0.75f else 1f
                    x[i] += (placeX - targetX[i]) * carry
                    y[i] += (placeY - targetY[i]) * carry
                }
                targetX[i] = placeX
                targetY[i] = placeY
                tone[i] += (placeTone - tone[i]) * toneStep
                // The feed is cut off sharply at the edge of the phone, even while it assembles.
                val offScreen = dotScene[i] == PHONE && placeAlpha == 0f && age[i] > 0.1f
                val inPlace = dotScene[i] == PHONE && age[i] > 0.6f
                alpha[i] = if (offScreen || inPlace) placeAlpha else alpha[i] + (placeAlpha - alpha[i]) * alphaStep
            }

            if (falling[i]) {
                if (y[i] < bottom) {
                    speedY[i] += gravity * dt
                    x[i] += speedX[i] * dt
                    y[i] += speedY[i] * dt
                    alpha[i] = 1f
                } else {
                    alpha[i] = 0f
                }
                continue
            }

            val pull = 11f + 5f * quirk[i]
            var forceX = (targetX[i] - x[i]) * pull * pull - speedX[i] * 1.25f * pull
            var forceY = (targetY[i] - y[i]) * pull * pull - speedY[i] * 1.25f * pull

            if (touching) {
                val dx = x[i] - touchX
                val dy = y[i] - touchY
                val distance = distance(dx, dy)
                if (distance < touchRadius && distance > 0.1f) {
                    val near = 1f - distance / touchRadius
                    forceX += dx / distance * near * touchForce
                    forceY += dy / distance * near * touchForce
                    heat[i] = max(heat[i], near * 1.6f)
                }
            }
            for (w in waves.indices) {
                val wave = waves[w]
                val dx = x[i] - wave.x
                val dy = y[i] - wave.y
                val distance = distance(dx, dy)
                val band = WAVE_BAND_DP * density
                val off = abs(distance - wave.radius)
                if (off < band && distance > 0.1f) {
                    val near = (1f - off / band) * wave.power
                    forceX += dx / distance * near * 13000f * density
                    forceY += dy / distance * near * 13000f * density
                    heat[i] = max(heat[i], near * 1.4f)
                }
            }

            speedX[i] += forceX * dt
            speedY[i] += forceY * dt
            x[i] += speedX[i] * dt
            y[i] += speedY[i] * dt
        }
    }

    /** The figure builds up from the ground. */
    private fun calmThreshold(i: Int): Float {
        val shape = shapes[CALM]
        val fromGround = 1f - shape.ys[home(i, shape)] / shape.height
        return 0.04f + 0.7f * fromGround + 0.22f * quirk[i]
    }

    /** Scrolls the way a thumb does: flick, coast, flick again. */
    private fun stepFeed(dt: Float) {
        sinceFlick += dt
        if (sinceFlick > FLICK_SECONDS) sinceFlick -= FLICK_SECONDS
        val speed = 210f * exp(-3.6f * sinceFlick)
        scroll = (scroll + speed * (1f - calm) * (1f - calm) * dt) % DotShape.FEED_ROWS
    }

    private fun stepKeys(dt: Float) {
        for (key in swing.indices) {
            swingSpeed[key] += (-swing[key] * 62f - swingSpeed[key] * 2.1f) * dt
            swing[key] += swingSpeed[key] * dt
            swingSin[key] = sin(restAngle(key) + swing[key])
            swingCos[key] = cos(restAngle(key) + swing[key])
        }
    }

    private fun stepWaves(dt: Float) {
        for (w in waves.indices) waves[w].radius += 1050f * density * dt
        waves.removeAll { it.radius > height * 1.3f }

        // Now and then something sets the brain off, and the calm figure breathes out.
        nextIdleWave -= dt
        if (nextIdleWave > 0f) return
        nextIdleWave = IDLE_WAVE_SECONDS
        when (scene) {
            Scene.BRAIN -> wave(
                slot.left + slot.width() * (0.25f + 0.5f * random.nextFloat()),
                slot.centerY() + slot.width() * 0.4f * (random.nextFloat() - 0.5f),
                0.3f
            )
            Scene.CALM -> waveFromCenter(0.18f)
            else -> Unit
        }
    }

    /** Puts every dot straight in its place. Used when system animations are off. */
    private fun settle() {
        val current = scene ?: return
        lostWeeksShown = lostWeeks.toFloat()
        swing.fill(0f)
        swingSpeed.fill(0f)
        stepKeys(0f)
        dotSize = cell[current.ordinal] * DOT_FILL
        for (i in 0 until count) {
            wait[i] = 0f
            age[i] = SETTLED_SECONDS
            heat[i] = 0f
            dotScene[i] = current.ordinal
            place(i)
            x[i] = placeX
            y[i] = placeY
            targetX[i] = placeX
            targetY[i] = placeY
            alpha[i] = if (falling[i]) 0f else placeAlpha
            tone[i] = placeTone
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (scene == null || slot.isEmpty) return
        if (canMove) {
            val now = System.nanoTime()
            val elapsed = if (lastFrameNanos == 0L) 1f / 60f else (now - lastFrameNanos) / 1e9f
            lastFrameNanos = now
            // After a hiccup the motion slows down instead of jumping.
            step(min(elapsed, MAX_FRAME_SECONDS))
            postInvalidateOnAnimation()
        } else {
            settle()
        }
        drawDots(canvas)
    }

    private fun drawDots(canvas: Canvas) {
        // The circle leaves a pixel of space on each side of its picture.
        val half = dotSize / 2f * circle.width / (circle.width - 2f)
        var visible = 0
        for (i in 0 until count) {
            val opacity = (alpha[i] * 255f).toInt().coerceIn(0, 255)
            if (opacity == 0) continue
            // Heat pushes a dot to the other color, so a touch shows up in every scene.
            val warmth = min(1f, heat[i])
            val shade = tone[i] + (1f - 2f * tone[i]) * warmth * (1f - 0.35f * tone[i])
            val color = shades[(shade * (SHADES - 1)).toInt().coerceIn(0, SHADES - 1)] or (opacity shl 24)

            val at = visible * 8
            corners[at] = x[i] - half
            corners[at + 1] = y[i] - half
            corners[at + 2] = x[i] + half
            corners[at + 3] = y[i] - half
            corners[at + 4] = x[i] - half
            corners[at + 5] = y[i] + half
            corners[at + 6] = x[i] + half
            corners[at + 7] = y[i] + half
            cornerColors.fill(color, visible * 4, visible * 4 + 4)
            visible++
        }
        if (visible == 0) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            canvas.drawVertices(
                Canvas.VertexMode.TRIANGLES, visible * 8, corners, 0, circleCorners, 0,
                cornerColors, 0, triangles, 0, visible * 6, meshPaint
            )
        } else {
            drawSeparateDots(canvas, visible, half)
        }
    }

    /** Older versions of Android cannot draw the squares in one go on the graphics chip. */
    private fun drawSeparateDots(canvas: Canvas, visible: Int, half: Float) {
        oldPaint.strokeWidth = dotSize
        for (i in 0 until visible) {
            oldPaint.color = cornerColors[i * 4]
            canvas.drawPoint(corners[i * 8] + half, corners[i * 8 + 1] + half, oldPaint)
        }
    }

    private companion object {
        val PHONE = Scene.PHONE.ordinal
        val BRAIN = Scene.BRAIN.ordinal
        val YEAR = Scene.YEAR.ordinal
        val CALM = Scene.CALM.ordinal
        val KEYS = Scene.KEYS.ordinal
        val LOGO = Scene.LOGO.ordinal
        val BOUQUET = Scene.BOUQUET.ordinal

        const val SHADES = 32

        /** The two triangles that make up a square. */
        val SQUARE = intArrayOf(0, 1, 2, 1, 3, 2)

        /** How much of its cell a dot fills. */
        const val DOT_FILL = 0.74f
        const val MAX_CELL_DP = 4.6f

        const val TOUCH_RADIUS_DP = 68f
        const val TICK_EVERY_DP = 22f
        const val WAVE_BAND_DP = 44f
        const val MAX_WAVES = 4
        const val IDLE_WAVE_SECONDS = 3.2f
        const val FLICK_SECONDS = 1.05f
        const val BUD_SECONDS = 0.4f

        /** Long enough for anything that plays when a dot joins a scene to be over. */
        const val SETTLED_SECONDS = 10f
        const val WEEKS_LOST_PER_SECOND = 34f
        const val WEEKS_BACK_PER_SECOND = 60f
        const val KEY_SPREAD = (58.0 / 180.0 * PI).toFloat()
        const val MAX_FRAME_SECONDS = 1f / 30f
    }
}
