package neth.iecal.curbox.ui.views.dots

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * A picture that moves by itself. It is measured in dp on a canvas of [WIDTH] by [HEIGHT],
 * and the view scales that to the screen.
 */
internal abstract class DotPicture(val count: Int, val dotSize: Float) {
    val x = FloatArray(count)
    val y = FloatArray(count)
    val alpha = FloatArray(count) { 1f }

    /** 0 is the text color and 1 is the accent color. */
    val tone = FloatArray(count)

    /** If a few dots lie loose around the picture, like stars. A share card may cut those off to save room. */
    open val hasSpecks get() = true

    /** Fills in the arrays for a moment in time, in seconds. */
    abstract fun pose(time: Float)

    // Where a dot comes from when the picture appears, and how long it waits before it leaves.
    // By default everything swirls in from further out.
    open fun startX(i: Int) = CENTER_X + (x[i] - CENTER_X) * 1.3f - (y[i] - CENTER_Y) * 0.8f
    open fun startY(i: Int) = CENTER_Y + (y[i] - CENTER_Y) * 1.3f + (x[i] - CENTER_X) * 0.8f
    open fun startDelay(i: Int) = hypot(x[i] - CENTER_X, y[i] - CENTER_Y) / WIDTH * 0.9f

    companion object {
        const val WIDTH = 360f
        const val HEIGHT = 430f
        const val CENTER_X = 188f
        const val CENTER_Y = 205f
        const val TURN = (2 * PI).toFloat()

        /** How much of its cell a dot fills. */
        const val DOT_FILL = 0.74f

        fun radians(degrees: Float) = degrees / 360f * TURN

        /** 1 at the center of a soft bump, and 0 far away from it. */
        fun bump(distance: Float, width: Float): Float {
            val d = distance / width
            return if (abs(d) > 3f) 0f else exp(-d * d)
        }
    }
}

/** A winged figure. The wings beat slowly, and light runs from the halo out through the feathers. */
internal class AngelPicture(private val shape: DotShape) :
    DotPicture(min(shape.count, DotMesh.MAX_DOTS), CELL * DOT_FILL) {

    private val left = (WIDTH - shape.width * CELL) / 2f
    private val wing = FloatArray(count)
    private val ray = BooleanArray(count)
    private val fromHalo = FloatArray(count)

    init {
        for (i in 0 until count) {
            val dx = shape.xs[i] - HALO_X
            val dy = shape.ys[i] - HALO_Y
            wing[i] = ((abs(dx) - 34f) / 80f).coerceIn(0f, 1f).pow(1.4f)
            fromHalo[i] = hypot(dx, dy)
            // Further left is the tip of a wing.
            ray[i] = dy < 0f && dx > -30f && dx < 38f && fromHalo[i] > 22f
        }
    }

    override fun pose(time: Float) {
        val float = sin(time * 0.9f) * 2.2f
        val light = time * LIGHT_SPEED % LIGHT_REACH
        for (i in 0 until count) {
            val dx = shape.xs[i] - HALO_X
            var cellX = shape.xs[i]
            var cellY = shape.ys[i]
            val lit = bump(fromHalo[i] - light, 15f)
            if (ray[i]) {
                val stretch = 1f + 0.1f * sin(time * 1.7f + dx * 0.35f)
                cellX = HALO_X + dx * stretch
                cellY = HALO_Y + (cellY - HALO_Y) * stretch
                alpha[i] = 0.8f + 0.2f * sin(time * 2.6f - fromHalo[i] * 0.3f)
                tone[i] = 1f
            } else {
                if (wing[i] > 0f) {
                    // The tips follow a moment after the shoulders.
                    val beat = sin(time * 0.9f - wing[i] * 1.3f)
                    cellY -= beat * wing[i] * 8f
                    cellX += (if (dx < 0f) -1f else 1f) * beat * wing[i] * 3f
                }
                // The drawing ends at the knees, so it fades out instead of being cut off.
                val fade = min(1f, (shape.height - shape.ys[i]) / 60f)
                alpha[i] = (0.68f + 0.32f * lit) * fade
                tone[i] = lit
            }
            x[i] = left + cellX * CELL
            y[i] = TOP + cellY * CELL + float
        }
    }

    // The wings unfold from the spine.
    override fun startX(i: Int) = left + (HALO_X + (shape.xs[i] - HALO_X) * 0.15f) * CELL
    override fun startY(i: Int) = y[i] + wing[i] * 70f
    override fun startDelay(i: Int) = fromHalo[i] * 0.003f

    private companion object {
        const val CELL = 1.56f
        const val TOP = 8f
        const val HALO_X = 135f
        const val HALO_Y = 58f
        const val LIGHT_SPEED = 46f
        const val LIGHT_REACH = 330f
    }
}

/** Rings of evenly spaced dots, seen from any angle. */
private class RingDots(radii: List<Float>, spacing: Float, keep: (Float) -> Float, random: Random) {
    val radius: FloatArray
    val angle: FloatArray

    init {
        val radiusList = ArrayList<Float>()
        val angleList = ArrayList<Float>()
        for (ring in radii) {
            val dots = (TWO_PI * ring / spacing).toInt()
            val shift = random.nextFloat() * TWO_PI
            for (dot in 0 until dots) {
                if (random.nextFloat() > keep(ring)) continue
                radiusList += ring
                angleList += shift + dot * TWO_PI / dots
            }
        }
        radius = radiusList.toFloatArray()
        angle = angleList.toFloatArray()
    }

    val count get() = radius.size

    private companion object {
        const val TWO_PI = (2 * PI).toFloat()
    }
}

/** A few stars around the pictures from space. */
private class Stars(private val from: Int, private val count: Int, random: Random, isFree: (Float, Float) -> Boolean) {
    private val places = generateSequence {
        floatArrayOf(random.nextFloat() * DotPicture.WIDTH, random.nextFloat() * DotPicture.HEIGHT)
    }.filter { isFree(it[0], it[1]) }.take(count).toList()

    fun pose(picture: DotPicture, time: Float) {
        for (star in 0 until count) {
            val i = from + star
            picture.x[i] = places[star][0]
            picture.y[i] = places[star][1]
            picture.alpha[i] = 0.5f + 0.4f * sin(time * (0.6f + star % 5 * 0.3f) + star * 2.4f)
        }
    }
}

/**
 * A black hole with a glowing disk. Gravity bends the light from the far side of the disk up
 * and over the hole, so it shows up as an arch. Distances are in units of its mass, where the
 * edge of the hole is at 2.
 */
internal class BlackHolePicture private constructor(
    private val disk: RingDots,
    private val random: Random
) : DotPicture(disk.count + PHOTON_DOTS + STARS, 1.3f) {

    constructor() : this(Random(7))

    private constructor(random: Random) : this(
        RingDots(
            radii = (0 until RINGS).map { INNER + (OUTER - INNER) * (it / (RINGS - 1f)).pow(1.25f) },
            spacing = 0.2f,
            keep = { 0.97f - 0.5f * ((it - INNER) / (OUTER - INNER)) },
            random = random
        ),
        random
    )

    private val speed = FloatArray(disk.count) { 7f * disk.radius[it].pow(-1.5f) }
    private val bend = FloatArray(disk.count) { 1f - 2f / disk.radius[it] }
    private val bendRoot = FloatArray(disk.count) { sqrt(bend[it]) }
    private val photonAngle = FloatArray(PHOTON_DOTS) { it * TURN / (PHOTON_DOTS / 3) }
    private val stars = Stars(disk.count + PHOTON_DOTS, STARS, random) { x, y ->
        hypot(x - CENTER_X, y - CENTER_Y) > 130f
    }

    override fun pose(time: Float) {
        val tilt = radians(81f + 2.5f * sin(time * 0.23f))
        val tiltCos = cos(tilt)
        val tiltSin = sin(tilt)
        val rollCos = cos(ROLL)
        val rollSin = sin(ROLL)
        for (i in 0 until disk.count) {
            val radius = disk.radius[i]
            val angle = disk.angle[i] + time * speed[i]
            val across = cos(angle)
            val toward = sin(angle)
            val down = toward * tiltCos
            // Beloborodov's shortcut for how far light is bent on its way to us.
            val leaving = 1f - (1f - toward * tiltSin) * bend[i]
            val reach = radius * sqrt(max(0f, 1f - leaving * leaving)) / bendRoot[i]
            val flat = max(0.0001f, sqrt(across * across + down * down))
            val screenX = across / flat * reach
            val screenY = down / flat * reach
            x[i] = CENTER_X + (screenX * rollCos - screenY * rollSin) * SCALE
            y[i] = CENTER_Y + (screenX * rollSin + screenY * rollCos) * SCALE
            // The side that spins toward us looks brighter.
            val beam = 1f / (1f + 0.4f * across * INNER / radius)
            val far = (radius - INNER) / (OUTER - INNER)
            alpha[i] = (beam * beam * (0.85f - 0.5f * far)).coerceIn(0.15f, 1f)
            tone[i] = (1.15f - far * 2f).coerceIn(0f, 1f)
        }
        // The thin ring of light that circled the hole before it got away.
        for (dot in 0 until PHOTON_DOTS) {
            val i = disk.count + dot
            val angle = photonAngle[dot] + time * 0.25f
            val radius = 5.2f + dot / (PHOTON_DOTS / 3) * 0.19f
            val screenX = cos(angle) * radius
            val screenY = sin(angle) * radius
            x[i] = CENTER_X + (screenX * rollCos - screenY * rollSin) * SCALE
            y[i] = CENTER_Y + (screenX * rollSin + screenY * rollCos) * SCALE
            // The near side of the disk passes in front of it.
            val isCovered = screenY > INNER * tiltCos * 0.9f && screenY < OUTER * tiltCos
            alpha[i] = if (isCovered) 0f else 0.85f
            tone[i] = 1f
        }
        stars.pose(this, time)
    }

    private companion object {
        const val RINGS = 30
        const val INNER = 5.6f
        const val OUTER = 16.5f
        const val PHOTON_DOTS = 480
        const val STARS = 70
        const val SCALE = 10.2f
        val ROLL = radians(-20f)
    }
}

/** A drawing of a spiral galaxy. It is laid flat, turned, and tilted again for every frame. */
internal class GalaxyPicture(shape: DotShape) : DotPicture(shape.count, 1.2f) {
    private val flatX = FloatArray(count)
    private val flatY = FloatArray(count)
    private val fromCore = FloatArray(count)
    private val tiltCos = cos(TILT)
    private val tiltSin = sin(TILT)

    init {
        for (i in 0 until count) {
            val dx = shape.xs[i] - shape.width * CORE_X
            val dy = shape.ys[i] - shape.height * CORE_Y
            flatX[i] = dx * tiltCos + dy * tiltSin
            flatY[i] = (dy * tiltCos - dx * tiltSin) / SQUASH
            fromCore[i] = hypot(flatX[i], flatY[i])
        }
    }

    override fun pose(time: Float) {
        val turnCos = cos(time * 0.075f)
        val turnSin = sin(time * 0.075f)
        val squash = SQUASH + 0.05f * sin(time * 0.2f)
        val light = time * 26f % 190f
        for (i in 0 until count) {
            val along = flatX[i] * turnCos - flatY[i] * turnSin
            val across = (flatX[i] * turnSin + flatY[i] * turnCos) * squash
            x[i] = CENTER_X + (along * tiltCos - across * tiltSin) * CELL
            y[i] = CENTER_Y + (along * tiltSin + across * tiltCos) * CELL
            val lit = bump(fromCore[i] - light, 12f) * 0.6f
            val core = (1.25f - fromCore[i] / 42f).coerceIn(0f, 1f)
            val twinkle = if (i % 7 == 0) 0.25f * sin(time * 2f + i) else 0f
            alpha[i] = (0.65f + 0.2f * core + lit * 0.3f + twinkle).coerceIn(0f, 1f)
            tone[i] = max(core, lit)
        }
    }

    private companion object {
        const val CELL = 1.65f
        const val SQUASH = 0.5f
        const val CORE_X = 0.505f
        const val CORE_Y = 0.5f
        val TILT = radians(30f)
    }
}

/** Saturn, with rings that orbit it and a small moon. */
internal class SaturnPicture private constructor(
    private val rings: RingDots,
    private val planet: List<FloatArray>,
    random: Random
) : DotPicture(rings.count + planet.size + MOON_DOTS + STARS, 1.35f) {

    constructor() : this(Random(11))

    private constructor(random: Random) : this(
        RingDots(
            radii = (0..26).map { 1.3f + it * 0.038f }.filter { it !in 1.9f..2.0f },
            spacing = 0.034f,
            keep = { if (it < 1.5f) 0.5f else if (it < 1.9f) 0.9f else 0.65f },
            random = random
        ),
        createPlanet(),
        random
    )

    private val speed = FloatArray(rings.count) { 0.42f * rings.radius[it].pow(-1.5f) }
    private val stars = Stars(count - STARS, STARS, random) { x, y -> hypot(x - CENTER_X, y - CENTER_Y) > 120f }

    override fun pose(time: Float) {
        val tilt = cos(radians(74f + 4f * sin(time * 0.3f)))
        for (i in 0 until rings.count) {
            val angle = rings.angle[i] + time * speed[i]
            val toward = sin(angle)
            val ringX = cos(angle) * rings.radius[i]
            val ringY = toward * rings.radius[i] * tilt
            put(i, ringX, ringY)
            val isBehind = toward < 0f
            val isHidden = isBehind && ringX * ringX + ringY * ringY < 1.02f
            val isInShadow = isBehind && ringX > 0f && ringX < 1.45f
            alpha[i] = if (isHidden) 0f else if (isInShadow) 0.2f else 0.85f
            tone[i] = 1f
        }
        for (dot in planet.indices) {
            val i = rings.count + dot
            val planetX = planet[dot][0]
            val planetY = planet[dot][1]
            put(i, planetX, planetY)
            val onRing = hypot(planetX, planetY / tilt)
            alpha[i] = if (planetY > 0f && onRing > 1.27f && onRing < 2.32f) 0f else 0.8f
        }
        val moonAngle = time * 0.22f + 0.6f
        val moonX = cos(moonAngle) * 2.55f
        val moonY = sin(moonAngle) * 2.55f * tilt
        for (dot in 0 until MOON_DOTS) {
            val i = rings.count + planet.size + dot
            val ring = sqrt(dot / MOON_DOTS.toFloat()) * 0.06f
            put(i, moonX + cos(dot * 2.4f) * ring, moonY + sin(dot * 2.4f) * ring)
            alpha[i] = if (sin(moonAngle) < 0f && hypot(moonX, moonY) < 1.05f) 0f else 0.9f
        }
        stars.pose(this, time)
    }

    private fun put(i: Int, atX: Float, atY: Float) {
        x[i] = CENTER_X + (atX * ROLL_COS - atY * ROLL_SIN) * SIZE
        y[i] = CENTER_Y + (atX * ROLL_SIN + atY * ROLL_COS) * SIZE
    }

    private companion object {
        const val SIZE = 71f
        const val MOON_DOTS = 18
        const val STARS = 80
        const val PLANET_CELLS = 37
        val ROLL_COS = cos(radians(-22f))
        val ROLL_SIN = sin(radians(-22f))

        /** Shading with nothing but dots: the darker a spot, the more of these steps it fails. */
        val DITHER = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

        fun createPlanet(): List<FloatArray> {
            val dots = ArrayList<FloatArray>()
            for (row in -PLANET_CELLS..PLANET_CELLS) {
                for (column in -PLANET_CELLS..PLANET_CELLS) {
                    val x = column / PLANET_CELLS.toFloat()
                    val y = row / PLANET_CELLS.toFloat()
                    val depth = 1f - x * x - y * y
                    if (depth <= 0f) continue
                    val light = -0.62f * x - 0.42f * y + 0.66f * sqrt(depth)
                    val bands = 0.16f * sin(y * 13f + x * x * 2f) + 0.08f * sin(y * 29f + x * x * 4f)
                    val step = DITHER[(row and 3) * 4 + (column and 3)] / 16f
                    if (light + bands > step + 0.03f) dots += floatArrayOf(x, y)
                }
            }
            return dots
        }
    }
}

/**
 * Flowers in a light breeze. Each blossom has a center, as a fraction of the drawing, and a
 * radius in cells.
 */
internal class FlowerPicture(
    private val shape: DotShape,
    private val cell: Float,
    rootX: Float,
    rootY: Float,
    private val blossoms: Array<FloatArray>
) : DotPicture(shape.count + POLLEN, cell * DOT_FILL) {

    private val left = CENTER_X + 12f - shape.width * cell / 2f
    private val top = max(4f, CENTER_Y - shape.height * cell / 2f)
    private val rootX = left + rootX * shape.width * cell
    private val rootY = top + rootY * shape.height * cell
    private val blossom = IntArray(shape.count)
    private val petal = FloatArray(shape.count)

    init {
        for (i in 0 until shape.count) {
            for (b in blossoms.indices) {
                val distance = hypot(shape.xs[i] - centerX(b), shape.ys[i] - centerY(b))
                val weight = 1f - ((distance / blossoms[b][2] - 0.75f) / 0.6f).coerceIn(0f, 1f)
                if (weight > petal[i]) {
                    petal[i] = weight
                    blossom[i] = b
                }
            }
        }
    }

    private fun centerX(b: Int) = blossoms[b][0] * shape.width
    private fun centerY(b: Int) = blossoms[b][1] * shape.height

    override fun pose(time: Float) {
        for (i in 0 until shape.count) {
            var cellX = shape.xs[i]
            var cellY = shape.ys[i]
            val reach = 1f - cellY / shape.height
            if (petal[i] > 0f) {
                val b = blossom[i]
                // Petals open and close a little, and the tips lag behind.
                val dx = cellX - centerX(b)
                val dy = cellY - centerY(b)
                val distance = sqrt(dx * dx + dy * dy)
                val open = 0.075f * petal[i] * sin(time * 1.1f + b * 1.9f - distance * 0.05f)
                cellX += dx * open
                cellY += dy * open
            }
            val breeze = sin(time * 0.95f - reach * 1.6f) + 0.35f * sin(time * 2.1f - reach * 3f)
            x[i] = left + cellX * cell + breeze * reach * sqrt(reach) * 9f
            y[i] = top + cellY * cell
            alpha[i] = (0.7f + 0.2f * petal[i]) * min(1f, 0.1f + reach * 7f)
            tone[i] = petal[i]
        }
        for (grain in 0 until POLLEN) {
            // Pollen rises out of a blossom, drifts with the breeze, and fades.
            val i = shape.count + grain
            val life = (time * 0.09f + grain * 0.618f) % 1f
            val b = grain % blossoms.size
            x[i] = left + centerX(b) * cell + sin(grain * 2.4f) * (12f + 95f * life) +
                sin(time * 0.8f + grain) * 7f
            y[i] = top + centerY(b) * cell + cos(grain * 1.7f) * 20f - life * 110f
            alpha[i] = sin(life * TURN / 2f) * 0.9f
            tone[i] = 1f
        }
    }

    // Grows out of the ground.
    override fun startX(i: Int) = rootX + (x[i] - rootX) * 0.1f
    override fun startY(i: Int) = rootY + (y[i] - rootY) * 0.15f
    override fun startDelay(i: Int) = max(0f, rootY - y[i]) / HEIGHT * 0.7f

    private companion object {
        const val POLLEN = 36
    }
}

/** A lotus on still water, with its reflection. */
internal class LotusPicture(private val shape: DotShape) : DotPicture(shape.count * 2, CELL * DOT_FILL) {
    private val left = CENTER_X - shape.width * CELL / 2f
    private val heartX = shape.width / 2f
    private val heartY = shape.height * 0.75f

    override fun pose(time: Float) {
        val bob = sin(time * 0.9f) * 2.5f
        for (i in 0 until shape.count) {
            val dx = shape.xs[i] - heartX
            val dy = shape.ys[i] - heartY
            val distance = sqrt(dx * dx + dy * dy)
            // Every petal moves away from the heart of the flower, the outer ones last.
            val open = 1f + 0.065f * sin(time * 0.9f - distance * 0.07f)
            val petalX = left + (heartX + dx * open) * CELL
            val petalY = WATER - (shape.height - heartY - dy * open) * CELL
            x[i] = petalX
            y[i] = petalY + bob
            tone[i] = (1.2f - distance / 34f).coerceIn(0f, 1f)
            alpha[i] = 0.85f

            val mirrored = i + shape.count
            val depth = max(0f, WATER - petalY) * 0.62f
            x[mirrored] = petalX + sin(depth * 0.16f - time * 1.8f) * (1.5f + depth * 0.06f)
            y[mirrored] = WATER + 7f + depth - bob
            tone[mirrored] = tone[i]
            alpha[mirrored] = max(0f, 0.42f - depth * 0.0026f)
        }
    }

    override fun startX(i: Int) = CENTER_X + (x[i] - CENTER_X) * 0.12f
    override fun startY(i: Int) = WATER + (y[i] - WATER) * 0.12f
    override fun startDelay(i: Int) = abs(y[i] - WATER) / HEIGHT * 0.5f

    private companion object {
        const val CELL = 3.3f
        const val WATER = 272f
    }
}

/** A jellyfish that pushes itself up and sinks back. */
internal class JellyfishPicture(private val shape: DotShape) :
    DotPicture(shape.count + PLANKTON, CELL * DOT_FILL) {

    private val middle = shape.width / 2f

    override fun pose(time: Float) {
        val beat = time * 1.7f
        val lift = sin(beat - 1.1f) * 11f
        val driftX = CENTER_X + 20f + sin(time * 0.31f) * 16f
        val lean = sin(time * 0.31f + 1.2f) * 0.12f
        for (i in 0 until shape.count) {
            val cellX = shape.xs[i] - middle
            val cellY = shape.ys[i]
            val tail = max(0f, cellY / shape.height - 0.3f) / 0.7f
            // The squeeze starts at the top and travels down the arms.
            val squeeze = 1f - (0.11f + 0.06f * tail) * sin(beat - cellY * 0.045f)
            val sway = sin(time * 1.9f - cellY * 0.09f + cellX * 0.04f) * tail * 5f
            val bodyX = cellX * squeeze + sway
            val bodyY = cellY * (1f + 0.04f * sin(beat)) - shape.height / 2f
            x[i] = driftX + (bodyX - bodyY * lean) * CELL
            y[i] = CENTER_Y + (bodyY + bodyX * lean) * CELL - lift
            val glow = bump(cellY - time * 34f % 150f, 11f)
            tone[i] = max(1f - tail * 2.5f, glow).coerceIn(0f, 1f)
            alpha[i] = 0.85f - 0.35f * tail * (1f - glow)
        }
        for (speck in 0 until PLANKTON) {
            val i = shape.count + speck
            val rise = (time * (5f + speck % 4 * 2f) + speck * 61f) % HEIGHT
            x[i] = speck * 83f % WIDTH + sin(time * 0.6f + speck) * 8f
            y[i] = HEIGHT - rise
            alpha[i] = 0.45f
        }
    }

    // Comes up from the deep.
    override fun startX(i: Int) = CENTER_X + (x[i] - CENTER_X) * 0.5f
    override fun startY(i: Int) = y[i] + 170f
    override fun startDelay(i: Int) = y[i] / HEIGHT * 0.6f

    private companion object {
        const val CELL = 2.9f
        const val PLANKTON = 45
    }
}
