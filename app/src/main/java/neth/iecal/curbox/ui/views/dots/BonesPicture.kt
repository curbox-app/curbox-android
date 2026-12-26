package neth.iecal.curbox.ui.views.dots

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Under the face, everyone is built like a church: ribs that hold up a vault, and a rose window for a heart.
 * The window and the halo are built from bones too, like the chapels in the Capuchin Crypt in Rome.
 *
 * With every heartbeat, light runs from the window through the bones up to the halo. The halo has an
 * arch for each hour of the day, from midnight at the top, and light stays in the hours that are gone.
 */
internal class BonesPicture(private val dots: DotDrawing, private val hour: Int) :
    DotPicture(min(dots.count, DotMesh.MAX_DOTS), 1.3f) {

    override val hasSpecks get() = false

    private val fromHeart = FloatArray(count) { hypot(dots.xs[it] - HEART_X, dots.ys[it] - HEART_Y) }
    private val lift = FloatArray(count) { ((HEIGHT - 80f - dots.ys[it]) / 100f).coerceIn(0f, 1f) * 1.4f }

    /** The hour of the arch that a dot is in, clockwise around the halo from the top. */
    private val arch = IntArray(count) {
        val angle = atan2(dots.xs[it] - HALO_X, HALO_Y - dots.ys[it])
        ((angle / TURN + 1f) % 1f * 24f).toInt()
    }

    private val inEye = BooleanArray(count) {
        dots.group[it] == BONES &&
            (hypot(dots.xs[it] - 156f, dots.ys[it] - 93f) < 9f || hypot(dots.xs[it] - 196f, dots.ys[it] - 79f) < 9f)
    }

    override fun pose(time: Float) {
        val sinceBeat = time % BEAT_SECONDS
        val beat = bump(sinceBeat - 0.3f, 0.12f) + 0.7f * bump(sinceBeat - 0.72f, 0.16f)
        // The light has left the bones before the next beat, and by the moment a still is taken.
        val light = (sinceBeat - 0.3f) * LIGHT_SPEED
        val breath = 0.5f - 0.5f * cos(time * TURN / (BEAT_SECONDS * 2f))

        for (i in 0 until count) {
            var atX = dots.xs[i]
            var atY = dots.ys[i]
            val strength = dots.strength[i]
            val lit = bump(fromHeart[i] - light, 26f)
            tone[i] = 0f
            when (dots.group[i]) {
                BONES, HALO -> {
                    if (dots.group[i] == BONES) atX = HEART_X + (atX - HEART_X) * (1f + 0.012f * breath)
                    alpha[i] = if (inEye[i]) max(strength, lit) else strength * (0.92f + 0.3f * lit)
                    tone[i] = 0.9f * lit
                }
                WINDOW, WINDOW_SHADE, GLASS -> {
                    val swell = 1f + 0.03f * beat
                    atX = HEART_X + (atX - HEART_X) * swell
                    atY = HEART_Y + (atY - HEART_Y) * swell
                    if (dots.group[i] == GLASS) {
                        alpha[i] = min(1f, strength * (0.8f + 0.7f * beat))
                        tone[i] = 1f
                    } else {
                        alpha[i] = strength
                        // Shadows take in more of the light than bone does.
                        tone[i] = if (dots.group[i] == WINDOW) 0.5f * beat else min(1f, 0.3f + beat)
                    }
                }
                // The shadow in an arch turns into colored glass when its hour comes.
                ARCH_SHADE -> {
                    alpha[i] = strength
                    tone[i] = max(filled(arch[i], time), 0.9f * lit)
                }
                ARCH_LIGHT -> {
                    alpha[i] = strength * max(filled(arch[i], time), 0.4f * lit)
                    tone[i] = 1f
                }
                else -> {
                    alpha[i] = strength * (0.5f + 0.7f * lit)
                    tone[i] = 1f
                }
            }
            x[i] = atX
            y[i] = atY - breath * lift[i]
        }
    }

    /** How much light an arch holds. The hour that is running now fills and empties. */
    private fun filled(arch: Int, time: Float) = when {
        arch < hour -> 1f
        arch == hour -> 0.5f + 0.4f * sin(time * 1.6f)
        else -> 0f
    }

    // The heart lights up first and the ribs unfold from the spine around it. Then the hours come one by one.
    override fun startX(i: Int) = when (dots.group[i]) {
        BONES -> HEART_X + (x[i] - HEART_X) * 0.15f
        HALO, ARCH_SHADE, ARCH_LIGHT -> HALO_X + (x[i] - HALO_X) * 0.8f
        else -> HEART_X + (x[i] - HEART_X) * 0.3f
    }

    override fun startY(i: Int) = when (dots.group[i]) {
        BONES -> y[i] + 14f
        HALO, ARCH_SHADE, ARCH_LIGHT -> HALO_Y + (y[i] - HALO_Y) * 0.8f
        else -> HEART_Y + (y[i] - HEART_Y) * 0.3f
    }

    override fun startDelay(i: Int) = when (dots.group[i]) {
        BONES -> 0.2f + abs(dots.ys[i] - HEART_Y) * 0.003f + abs(dots.xs[i] - HEART_X) * 0.003f
        HALO -> 0.7f + arch[i] * 0.03f
        ARCH_SHADE, ARCH_LIGHT -> 1f + arch[i] * 0.05f
        WINDOW, WINDOW_SHADE, GLASS -> 0f
        else -> 0.4f + fromHeart[i] * 0.004f
    }

    private companion object {
        // The groups in the drawings, in the order that tools/dot-art/bones.py writes them.
        const val BONES = 0
        const val HALO = 1
        const val WINDOW = 2
        const val ARCH_SHADE = 3
        const val WINDOW_SHADE = 4
        const val GLASS = 5
        const val ARCH_LIGHT = 6

        const val HEART_X = 187f
        const val HEART_Y = 246f
        const val HALO_X = 185f
        const val HALO_Y = 99f

        const val BEAT_SECONDS = 3f
        const val LIGHT_SPEED = 130f
    }
}
