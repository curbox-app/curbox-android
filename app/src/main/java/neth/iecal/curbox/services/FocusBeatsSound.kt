package neth.iecal.curbox.services

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

// The building blocks of focus beats: noise, levels that wander, tiny knocks and bubbles, and the room
// around it all. Everything here runs once per sample, so nothing in a process or next call makes objects.

internal const val SQRT_2 = 1.4142135f

/** How far a simple smoothing filter moves each sample to let through what is below [hz]. */
internal fun smoothing(hz: Float, sr: Float) = 1f - exp(-2f * PI.toFloat() * hz / sr)

/** What to multiply a level by each sample so it fades to about a third in [seconds]. */
internal fun fading(seconds: Float, sr: Float) = exp(-1f / (seconds * sr))

internal fun Random.between(low: Float, high: Float) = low + nextFloat() * (high - low)

internal fun Random.around(amount: Float) = (nextFloat() * 2f - 1f) * amount

/** Loudness of the left side for a sound at [pan], from -1 on the left to 1 on the right. */
internal fun panLeft(pan: Float) = cos((pan.coerceIn(-1f, 1f) + 1f) * (PI.toFloat() / 4f))

internal fun panRight(pan: Float) = sin((pan.coerceIn(-1f, 1f) + 1f) * (PI.toFloat() / 4f))

internal object Wave {
    private const val SIZE = 4096
    private val table = FloatArray(SIZE + 1) { sin(2.0 * PI * it / SIZE).toFloat() }

    /** Sine of a phase measured in whole turns. Any phase works, even past one turn or below zero. */
    fun sin(phase: Float): Float {
        var p = phase - phase.toInt()
        if (p < 0f) p += 1f
        val position = p * SIZE
        val i = position.toInt()
        val fraction = position - i
        return table[i] + (table[i + 1] - table[i]) * fraction
    }
}

internal class Noise(seed: Int) {
    private var state = if (seed == 0) 0x2545F491 else seed

    /** White noise between -1 and 1. */
    fun white(): Float {
        state = state xor (state shl 13)
        state = state xor (state ushr 17)
        state = state xor (state shl 5)
        return state * (1f / Int.MAX_VALUE)
    }
}

// Paul Kellet's pink noise filter: equal energy in every octave, softer than white noise.
internal class Pink {
    private var b0 = 0f
    private var b1 = 0f
    private var b2 = 0f

    fun next(white: Float): Float {
        b0 = 0.99765f * b0 + white * 0.099046f
        b1 = 0.963f * b1 + white * 0.2965164f
        b2 = 0.57f * b2 + white * 1.0526913f
        return (b0 + b1 + b2 + white * 0.1848f) * 0.25f
    }
}

/** A level that wanders like wind does: every so often it picks a new goal, then glides there. */
internal class Drift(
    private val random: Random,
    private val sr: Float,
    private val low: Float,
    private val high: Float,
    private val minSeconds: Float,
    private val maxSeconds: Float,
    glideSeconds: Float
) {
    private val glide = 1f / (glideSeconds * sr)
    private var goal = random.between(low, high)
    private var untilChange = 0
    var level = goal
        private set

    fun next(): Float {
        if (--untilChange <= 0) {
            untilChange = (sr * random.between(minSeconds, maxSeconds)).toInt()
            goal = random.between(low, high)
        }
        level += (goal - level) * glide
        return level
    }
}

/** A tiny ringing filter. Each strike makes a short tick at its pitch, like a drop hitting a leaf. */
internal class Resonator(sr: Float, freq: Float, decaySeconds: Float) {
    private val r = exp(-1f / (decaySeconds * sr))
    private val a1 = 2f * r * cos(2f * PI.toFloat() * freq / sr)
    private val a2 = -r * r
    private var y1 = 0f
    private var y2 = 0f
    private var input = 0f

    fun strike(strength: Float) {
        input += strength
    }

    fun process(): Float {
        val y = input + a1 * y1 + a2 * y2
        input = 0f
        y2 = y1
        y1 = y
        return y
    }
}

/**
 * Up to [size] tiny knocks at once, such as wood snapping or rain on glass. A knock is a burst of noise that
 * holds every pitch at once, a fainter tail, and a short hollow ring from whatever was hit. The burst is what
 * makes it sound like a real knock: a ring alone sounds like a drip or a beep.
 */
internal class Knocks(private val sr: Float, private val noise: Noise, private val size: Int) {
    private val burst = FloatArray(size)
    private val burstFade = FloatArray(size)
    private val tail = FloatArray(size)
    private val tailFade = FloatArray(size)
    private val tone = FloatArray(size)
    private val smooth = FloatArray(size)
    private val ring = FloatArray(size)
    private val ringFade = FloatArray(size)
    private val ringPhase = FloatArray(size)
    private val ringStep = FloatArray(size)
    private val left = FloatArray(size)
    private val right = FloatArray(size)
    private val send = FloatArray(size)
    private var count = 0

    var outL = 0f
        private set
    var outR = 0f
        private set
    var sendL = 0f
        private set
    var sendR = 0f
        private set

    /** [brightness] runs from 0 to 1. Lower sounds further away. [tailLevel] and [ringLevel] are shares of [level]. */
    fun add(
        level: Float,
        pan: Float,
        burstSeconds: Float,
        brightness: Float,
        tailLevel: Float = 0f,
        tailSeconds: Float = 0.004f,
        ringHz: Float = 0f,
        ringLevel: Float = 0f,
        ringSeconds: Float = 0.004f,
        reverb: Float = 0f
    ) {
        if (count >= size) return
        val n = count++
        burst[n] = level
        burstFade[n] = fading(burstSeconds, sr)
        tail[n] = level * tailLevel
        tailFade[n] = fading(tailSeconds, sr)
        tone[n] = brightness
        // Starts at once with a sharp edge, rather than wherever the noise happens to be.
        smooth[n] = if (noise.white() > 0f) level * brightness else -level * brightness
        ring[n] = level * ringLevel
        ringFade[n] = fading(ringSeconds, sr)
        ringPhase[n] = 0f
        ringStep[n] = ringHz / sr
        left[n] = panLeft(pan)
        right[n] = panRight(pan)
        send[n] = reverb
    }

    fun process() {
        outL = 0f
        outR = 0f
        sendL = 0f
        sendR = 0f
        var n = 0
        while (n < count) {
            smooth[n] += (noise.white() * (burst[n] + tail[n]) - smooth[n]) * tone[n]
            var s = smooth[n]
            if (ring[n] > 0f) {
                s += Wave.sin(ringPhase[n]) * ring[n]
                ringPhase[n] += ringStep[n]
                if (ringPhase[n] >= 1f) ringPhase[n] -= 1f
                ring[n] *= ringFade[n]
            }
            burst[n] *= burstFade[n]
            tail[n] *= tailFade[n]
            val l = s * left[n]
            val r = s * right[n]
            outL += l
            outR += r
            sendL += l * send[n]
            sendR += r * send[n]
            if (burst[n] + tail[n] + ring[n] < SILENT) {
                count--
                move(from = count, to = n)
            } else {
                n++
            }
        }
    }

    private fun move(from: Int, to: Int) {
        burst[to] = burst[from]
        burstFade[to] = burstFade[from]
        tail[to] = tail[from]
        tailFade[to] = tailFade[from]
        tone[to] = tone[from]
        smooth[to] = smooth[from]
        ring[to] = ring[from]
        ringFade[to] = ringFade[from]
        ringPhase[to] = ringPhase[from]
        ringStep[to] = ringStep[from]
        left[to] = left[from]
        right[to] = right[from]
        send[to] = send[from]
    }

    private companion object {
        const val SILENT = 0.00005f
    }
}

/**
 * Up to [size] bubbles at once. Nearly all the sound of water is air: each bubble trapped under the surface
 * rings for a moment, small ones high and big ones low, and slides up as it closes.
 */
internal class Bubbles(private val sr: Float, private val size: Int) {
    private val phase = FloatArray(size)
    private val step = FloatArray(size)
    private val slide = FloatArray(size)
    private val level = FloatArray(size)
    private val fade = FloatArray(size)
    private val swell = FloatArray(size)
    private val left = FloatArray(size)
    private val right = FloatArray(size)
    private val send = FloatArray(size)
    private val swellStep = 1f / (0.0012f * sr)
    private var count = 0

    var outL = 0f
        private set
    var outR = 0f
        private set
    var sendL = 0f
        private set
    var sendR = 0f
        private set

    /** [rise] is how many octaves the bubble would slide up in a tenth of a second. */
    fun add(hz: Float, level: Float, pan: Float, seconds: Float, rise: Float, reverb: Float = 0f) {
        if (count >= size) return
        val n = count++
        phase[n] = 0f
        step[n] = hz / sr
        slide[n] = 2f.pow(rise / (0.1f * sr))
        this.level[n] = level
        fade[n] = fading(seconds, sr)
        swell[n] = 0f
        left[n] = panLeft(pan)
        right[n] = panRight(pan)
        send[n] = reverb
    }

    fun process() {
        outL = 0f
        outR = 0f
        sendL = 0f
        sendR = 0f
        var n = 0
        while (n < count) {
            if (swell[n] < 1f) swell[n] += swellStep else level[n] *= fade[n]
            step[n] = (step[n] * slide[n]).coerceAtMost(0.4f)
            phase[n] += step[n]
            if (phase[n] >= 1f) phase[n] -= 1f
            val s = Wave.sin(phase[n]) * level[n] * swell[n].coerceAtMost(1f)
            val l = s * left[n]
            val r = s * right[n]
            outL += l
            outR += r
            sendL += l * send[n]
            sendR += r * send[n]
            if (level[n] < SILENT) {
                count--
                phase[n] = phase[count]
                step[n] = step[count]
                slide[n] = slide[count]
                level[n] = level[count]
                fade[n] = fade[count]
                swell[n] = swell[count]
                left[n] = left[count]
                right[n] = right[count]
                send[n] = send[count]
            } else {
                n++
            }
        }
    }

    private companion object {
        const val SILENT = 0.00008f
    }
}

/**
 * The room the sound is in. Eight long echoes feed into each other until they blur into one smooth tail, and
 * each one's length sways a little, so the tail never rings like a metal pipe.
 *
 * [seconds] is how long the tail takes to die away, [brightness] from 0 to 1 how much of its top it keeps, and
 * [size] how big the room feels. [shimmer] feeds some of the tail back in an octave higher, so chords seem to
 * rise and dissolve into light.
 */
internal class Hall(
    sr: Float,
    seconds: Float,
    private val brightness: Float,
    size: Float = 1f,
    private val shimmer: Float = 0f
) {
    private val lines = Array(LINES.size) { FloatArray(LINE_SIZE) }
    private val lengths = FloatArray(LINES.size) { (LINES[it] * size * sr / 24_000f).coerceIn(16f, LINE_SIZE - 16f) }
    private val keep = FloatArray(LINES.size) { 10f.pow(-3f * lengths[it] / (seconds * sr)) }
    private val tones = FloatArray(LINES.size)
    private val taps = FloatArray(LINES.size)
    private val sways = FloatArray(LINES.size)
    private val swaySteps = FloatArray(LINES.size)
    private val swayPhases = FloatArray(LINES.size) { it * 0.37f % 1f }
    private val swayRates = FloatArray(LINES.size) { (0.23f + 0.07f * it) * SWAY_EVERY / sr }
    private var untilSway = 0
    private var write = 0

    // Smears each sound into many before it enters the long echoes, so a click never comes back as clicks.
    private val smearL = Array(SMEARS_LEFT.size) { Smear((SMEARS_LEFT[it] * sr / 24_000f).toInt()) }
    private val smearR = Array(SMEARS_RIGHT.size) { Smear((SMEARS_RIGHT[it] * sr / 24_000f).toInt()) }

    // Deep notes would pile up in the tail and turn to mud.
    private val lowCut = smoothing(130f, sr)
    private var lowL = 0f
    private var lowR = 0f


    private val octave = FloatArray(OCTAVE_SIZE)
    private var octaveWrite = 0
    private var octaveAge = 0
    private var octaveTone = 0f
    private val octaveSmooth = smoothing(4200f, sr)
    private var lifted = 0f

    var outL = 0f
        private set
    var outR = 0f
        private set

    fun process(inL: Float, inR: Float) {
        // The tiny offset stops the tail from decaying into slow subnormal numbers.
        var l = inL + 1e-18f
        var r = inR + 1e-18f
        lowL += (l - lowL) * lowCut
        lowR += (r - lowR) * lowCut
        l -= lowL
        r -= lowR
        if (shimmer > 0f) {
            l += lifted
            r -= lifted
        }
        for (smear in smearL) l = smear.process(l)
        for (smear in smearR) r = smear.process(r)

        if (--untilSway <= 0) {
            untilSway = SWAY_EVERY
            for (n in LINES.indices) {
                swayPhases[n] += swayRates[n]
                if (swayPhases[n] >= 1f) swayPhases[n] -= 1f
                swaySteps[n] = (Wave.sin(swayPhases[n]) * SWAY - sways[n]) / SWAY_EVERY
            }
        }
        var sum = 0f
        for (n in LINES.indices) {
            sways[n] += swaySteps[n]
            val position = write - lengths[n] - sways[n] + LINE_SIZE
            val whole = position.toInt()
            val line = lines[n]
            val a = line[whole and LINE_MASK]
            val b = line[(whole + 1) and LINE_MASK]
            tones[n] += (a + (b - a) * (position - whole) - tones[n]) * brightness
            val tap = tones[n] * keep[n]
            taps[n] = tap
            sum += tap
        }
        // Every echo feeds all the others, without gaining or losing any energy.
        sum *= 2f / LINES.size
        for (n in LINES.indices) lines[n][write] = taps[n] - sum + if (n % 2 == 0) l else r
        write = (write + 1) and LINE_MASK
        val tailL = taps[0] - taps[2] + taps[4] - taps[6]
        val tailR = taps[1] - taps[3] + taps[5] - taps[7]
        outL = tailL * WET
        outR = tailR * WET
        if (shimmer > 0f) lifted = octaveUp((tailL + tailR) * 0.5f) * shimmer
    }

    // Two readers run through the last tenth of a second at double speed, each fading out as it catches up
    // with the present while the other fades in.
    private fun octaveUp(input: Float): Float {
        octaveTone += (input - octaveTone) * octaveSmooth
        octave[octaveWrite] = octaveTone
        if (++octaveAge >= OCTAVE_SPAN) octaveAge = 0
        val other = if (octaveAge >= OCTAVE_SPAN / 2) octaveAge - OCTAVE_SPAN / 2 else octaveAge + OCTAVE_SPAN / 2
        val fade = Wave.sin(octaveAge * 0.5f / OCTAVE_SPAN)
        val weight = fade * fade
        val out = octave[(octaveWrite - OCTAVE_SPAN + octaveAge) and OCTAVE_MASK] * weight +
            octave[(octaveWrite - OCTAVE_SPAN + other) and OCTAVE_MASK] * (1f - weight)
        octaveWrite = (octaveWrite + 1) and OCTAVE_MASK
        return out
    }

    private class Smear(size: Int) {
        private val buffer = FloatArray(size.coerceAtLeast(1))
        private var index = 0

        fun process(input: Float): Float {
            val stored = buffer[index]
            val x = input + stored * 0.6f
            buffer[index] = x
            if (++index >= buffer.size) index = 0
            return stored - x * 0.6f
        }
    }

    private companion object {
        const val LINE_SIZE = 2048
        const val LINE_MASK = LINE_SIZE - 1
        const val SWAY_EVERY = 32
        const val SWAY = 7f
        const val WET = 0.7f
        const val OCTAVE_SIZE = 4096
        const val OCTAVE_MASK = OCTAVE_SIZE - 1
        const val OCTAVE_SPAN = 2400

        // Lengths in samples at 24 kHz. None divides another, so the echoes never line up into a pitch.
        val LINES = floatArrayOf(719f, 863f, 1013f, 1187f, 1361f, 1543f, 1721f, 1933f)
        val SMEARS_LEFT = intArrayOf(107, 142, 379)
        val SMEARS_RIGHT = intArrayOf(113, 151, 397)
    }
}
