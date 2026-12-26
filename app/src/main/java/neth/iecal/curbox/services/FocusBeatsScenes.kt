package neth.iecal.curbox.services

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * A place to be in, made live like the music. Each [next] call makes one sample.
 *
 * What makes a place sound real is not its hiss but its small events: how sharp they are, how they bunch up,
 * and that a few are far louder than the rest. The levels, gaps and fades of the fire and the rain here were
 * matched to field recordings.
 */
internal abstract class Scene(protected val sr: Float, protected val random: Random) {
    var outL = 0f
        protected set
    var outR = 0f
        protected set

    /** How much goes into the room's echo. */
    var sendL = 0f
        protected set
    var sendR = 0f
        protected set

    protected val noiseL = Noise(random.nextInt())
    protected val noiseR = Noise(random.nextInt())
    protected val pinkL = Pink()
    protected val pinkR = Pink()

    abstract fun next()

    protected fun pole(hz: Float) = smoothing(hz, sr)

    protected fun samples(seconds: Float) = (seconds * sr).toInt().coerceAtLeast(1)

    /** A gap before something that happens [perSecond] times a second on average, at no fixed moment. */
    protected fun randomGap(perSecond: Float) = samples(-ln(1f - random.nextFloat() * 0.999f) / perSecond)

    /**
     * How loud one of many small events is, next to the faintest. Most are faint and a rare one is many times
     * louder, as in nature. A higher [spread] makes the loud ones louder, and none is louder than [most].
     */
    protected fun strength(spread: Float, most: Float) = (1f - random.nextFloat() * 0.999f).pow(-spread).coerceAtMost(most)
}

/** A wood fire indoors: a low, flapping flame, a little hiss of steam, and snaps that come in flurries. */
internal class Fire(sr: Float, random: Random) : Scene(sr, random) {
    // The draft makes the whole fire rise and settle. The flames flap much faster on top of it.
    private val draft = Drift(random, sr, 0.35f, 1.2f, 1.5f, 6f, glideSeconds = 0.7f)
    private val flapL = Drift(random, sr, 0.25f, 1.45f, 0.04f, 0.16f, glideSeconds = 0.03f)
    private val flapR = Drift(random, sr, 0.25f, 1.45f, 0.04f, 0.16f, glideSeconds = 0.03f)
    private val steam = Drift(random, sr, 0f, 1f, 0.6f, 4f, glideSeconds = 0.4f)
    private val snaps = Knocks(sr, noiseL, 40)

    private var untilTune = 0
    private var flameTone = pole(200f)
    private val lowCut = pole(45f)
    private val steamCut = pole(3500f)
    private var lowL = 0f
    private var lowR = 0f
    private var flameL = 0f
    private var flameR = 0f
    private var flame2L = 0f
    private var flame2R = 0f
    private var steamLow = 0f

    private var untilSnap = randomGap(3f)
    private val flurries = Array(3) { Flurry() }
    private var untilFlurry = randomGap(1f)
    private var untilSettle = samples(random.between(20f, 50f))

    /** A run of snaps from one spot, as a pocket of sap boils and splits the wood along a crack. */
    private class Flurry {
        var left = 0
        var until = 0
        var perSecond = 0f
        var pan = 0f
        var level = 0f
    }

    override fun next() {
        val heat = draft.next()
        if (--untilTune <= 0) {
            untilTune = 32
            // A stronger draft makes a flame roar higher as well as louder.
            flameTone = pole(130f + 330f * heat * heat)
        }
        val left = pinkL.next(noiseL.white())
        val right = pinkR.next(noiseR.white())
        lowL += (left - lowL) * lowCut
        lowR += (right - lowR) * lowCut
        flameL += (left - lowL - flameL) * flameTone
        flameR += (right - lowR - flameR) * flameTone
        flame2L += (flameL - flame2L) * flameTone
        flame2R += (flameR - flame2R) * flameTone
        val roarL = flame2L * flapL.next() * heat * FLAME
        val roarR = flame2R * flapR.next() * heat * FLAME

        val white = noiseR.white()
        steamLow += (white - steamLow) * steamCut
        val wisp = steam.next()
        val hiss = (white - steamLow) * (0.0012f + wisp * wisp * wisp * 0.007f)

        if (--untilSnap <= 0) {
            untilSnap = randomGap(3.5f * heat)
            snap(random.around(0.65f), SNAP)
        }
        if (--untilFlurry <= 0) {
            untilFlurry = randomGap(0.8f * heat)
            startFlurry()
        }
        for (flurry in flurries) {
            if (flurry.left <= 0 || --flurry.until > 0) continue
            flurry.left--
            flurry.until = randomGap(flurry.perSecond)
            snap(flurry.pan + random.around(0.12f), flurry.level)
        }
        if (--untilSettle <= 0) {
            untilSettle = samples(random.between(45f, 120f))
            settle()
        }

        snaps.process()
        outL = roarL + hiss + snaps.outL
        outR = roarR + hiss * 0.8f + snaps.outR
        sendL = roarL * 0.1f + snaps.sendL
        sendR = roarR * 0.1f + snaps.sendR
    }

    private fun startFlurry() {
        val flurry = flurries.firstOrNull { it.left <= 0 } ?: return
        flurry.left = 3 + (-ln(1f - random.nextFloat() * 0.99f) * 9f).toInt()
        flurry.perSecond = 25f * 12f.pow(random.nextFloat())
        flurry.pan = random.around(0.6f)
        flurry.level = SNAP * random.between(0.7f, 1.6f)
        flurry.until = 1
    }

    private fun snap(pan: Float, base: Float) {
        val times = strength(spread = 0.85f, most = 70f)
        val level = (base * times).coerceAtMost(LOUDEST_SNAP)
        // Small sparks are all edge. Bigger ones split the wood, so a hollow knock comes with them.
        val big = ((times - 6f) / 24f).coerceIn(0f, 1f)
        snaps.add(
            level = level,
            pan = pan,
            burstSeconds = random.between(0.00025f, 0.0006f) * (1f + big),
            brightness = random.between(0.65f, 1f),
            tailLevel = random.between(0.12f, 0.3f),
            tailSeconds = random.between(0.002f, 0.005f) + big * 0.006f,
            ringHz = random.between(260f, 950f),
            ringLevel = big * random.between(0.25f, 0.6f),
            ringSeconds = random.between(0.004f, 0.01f),
            reverb = 0.25f + big * 0.2f
        )
    }

    // A log shifts: a soft, low bump, then a shower of sparks.
    private fun settle() {
        val pan = random.around(0.4f)
        snaps.add(level = 0.05f, pan = pan, burstSeconds = 0.012f, brightness = pole(420f),
            ringHz = random.between(75f, 120f), ringLevel = 1.6f, ringSeconds = 0.045f, reverb = 0.4f)
        for (flurry in flurries) {
            flurry.left = random.nextInt(8, 22)
            flurry.perSecond = random.between(20f, 60f)
            flurry.pan = pan + random.around(0.3f)
            flurry.level = SNAP * 0.8f
            flurry.until = samples(random.between(0.05f, 0.35f))
        }
    }

    private companion object {
        const val FLAME = 0.5f
        const val SNAP = 0.024f
        // Loud enough to feel sharp, never loud enough to make someone jump.
        const val LOUDEST_SNAP = 0.62f
    }
}

/** Rain on a window, heard from inside: a soft wash outside, drops on the glass, a drip and far thunder. */
internal class Rain(sr: Float, random: Random) : Scene(sr, random) {
    // Rain gets heavier and lighter over half a minute. Wind throws it at the glass in between.
    private val weight = Drift(random, sr, 0.75f, 1.15f, 15f, 40f, glideSeconds = 8f)
    private val windL = Drift(random, sr, 0.55f, 1.3f, 1.5f, 6f, glideSeconds = 1.1f)
    private val windR = Drift(random, sr, 0.55f, 1.3f, 1.5f, 6f, glideSeconds = 1.1f)

    private val washTone = pole(1500f)
    private val washCut = pole(140f)
    private var washL = 0f
    private var washR = 0f
    private var lowL = 0f
    private var lowR = 0f

    // Drops on leaves and sills further off, too many to pick out one by one.
    private val patterL = arrayOf(Resonator(sr, 900f, 0.0012f), Resonator(sr, 1900f, 0.0009f), Resonator(sr, 3400f, 0.0006f))
    private val patterR = arrayOf(Resonator(sr, 1050f, 0.0012f), Resonator(sr, 2200f, 0.0009f), Resonator(sr, 3100f, 0.0006f))

    private val glass = Knocks(sr, noiseL, 40)
    private var untilDrop = 1
    private val water = Bubbles(sr, 24)
    private var untilTrickle = 1

    // One drip falls from the eave at its own slow pace, always from the same spot.
    private val dripPan = if (random.nextBoolean()) 0.55f else -0.55f
    private val dripHz = random.between(620f, 900f)
    private val dripSeconds = random.between(1.4f, 2.3f)
    private var untilDrip = samples(random.between(1f, 3f))

    private val thunder = Thunder()

    override fun next() {
        val heavy = weight.next()
        val gustL = windL.next()
        val gustR = windR.next()
        val pinkLeft = pinkL.next(noiseL.white())
        val pinkRight = pinkR.next(noiseR.white())
        washL += (pinkLeft - washL) * washTone
        washR += (pinkRight - washR) * washTone
        lowL += (washL - lowL) * washCut
        lowR += (washR - lowR) * washCut
        val chance = PATTER_PER_SECOND / sr * heavy
        val left = ((washL - lowL * 0.75f) * WASH + patter(patterL, chance * gustL) * PATTER) * heavy * gustL
        val right = ((washR - lowR * 0.75f) * WASH + patter(patterR, chance * gustR) * PATTER) * heavy * gustR

        if (--untilDrop <= 0) {
            val gust = (gustL + gustR) * 0.5f
            untilDrop = randomGap(60f * heavy * gust * gust * gust)
            dropOnGlass()
        }
        if (--untilTrickle <= 0) {
            untilTrickle = randomGap(16f * heavy)
            water.add(500f * 3.2f.pow(random.nextFloat()), level = 0.0035f * strength(0.4f, 4f),
                pan = -dripPan + random.around(0.15f), seconds = random.between(0.006f, 0.016f), rise = 0.6f, reverb = 0.3f)
        }
        if (--untilDrip <= 0) {
            untilDrip = samples(dripSeconds * random.between(0.88f, 1.12f))
            water.add(dripHz * random.between(0.95f, 1.06f), level = random.between(0.02f, 0.034f), pan = dripPan,
                seconds = 0.022f, rise = 1.4f, reverb = 0.6f)
            glass.add(level = 0.02f, pan = dripPan, burstSeconds = 0.0008f, brightness = 0.5f, reverb = 0.4f)
        }

        glass.process()
        water.process()
        thunder.next()
        outL = left + glass.outL + water.outL + thunder.outL
        outR = right + glass.outR + water.outR + thunder.outR
        sendL = left * 0.12f + glass.sendL + water.sendL + thunder.outL * 0.5f
        sendR = right * 0.12f + glass.sendR + water.sendR + thunder.outR * 0.5f
    }

    private fun dropOnGlass() {
        val times = strength(spread = 0.5f, most = 8f)
        glass.add(
            level = DROP * times,
            pan = random.around(0.85f),
            burstSeconds = random.between(0.0005f, 0.0011f),
            brightness = random.between(0.28f, 0.5f),
            tailLevel = 0.18f,
            tailSeconds = 0.003f,
            ringHz = random.between(1150f, 2300f),
            ringLevel = random.between(0.2f, 0.45f),
            ringSeconds = random.between(0.002f, 0.0042f),
            reverb = 0.2f
        )
        // A heavy drop also makes the whole pane thud.
        if (times > 3.5f) {
            glass.add(level = DROP * times * 0.15f, pan = 0f, burstSeconds = 0.002f, brightness = pole(700f),
                ringHz = random.between(210f, 330f), ringLevel = 1f, ringSeconds = 0.012f, reverb = 0.2f)
        }
    }

    private fun patter(resonators: Array<Resonator>, chance: Float): Float {
        if (random.nextFloat() < chance) {
            val hit = random.nextFloat()
            resonators[random.nextInt(resonators.size)].strike(if (random.nextBoolean()) hit * hit else -hit * hit)
        }
        var sum = 0f
        for (resonator in resonators) sum += resonator.process()
        return sum
    }

    /** Thunder many miles off, every few minutes. It rolls in over a second or more, so it never startles. */
    private inner class Thunder {
        private val rumble = Noise(random.nextInt())
        private val roll = Drift(random, sr, 0.25f, 1f, 0.15f, 0.7f, glideSeconds = 0.14f)
        private val tone = pole(115f)
        private val deep = pole(28f)
        private var untilNext = samples(random.between(35f, 80f))
        private var time = -1
        private var rise = 1
        private var level = 0f
        private var fade = 1f
        private var brown = 0f
        private var one = 0f
        private var two = 0f
        private var low = 0f
        private var side = 0f
        var outL = 0f
        var outR = 0f

        fun next() {
            if (time < 0) {
                if (--untilNext > 0) return
                time = 0
                rise = samples(random.between(0.9f, 1.8f))
                level = random.between(0.5f, 1f)
                fade = fading(random.between(2.2f, 3.8f), sr)
                side = random.around(0.5f)
            }
            time++
            val swell = if (time < rise) (time.toFloat() / rise).let { it * it } else 1f
            if (time >= rise) level *= fade
            brown = (brown + 0.02f * rumble.white()) / 1.02f
            one += (brown - one) * tone
            two += (one - two) * tone
            low += (two - low) * deep
            val s = (two - low) * swell * level * roll.next() * THUNDER
            outL = s * (1f - side * 0.5f)
            outR = s * (1f + side * 0.5f)
            if (level < 0.002f) {
                time = -1
                outL = 0f
                outR = 0f
                untilNext = samples(random.between(80f, 220f))
            }
        }
    }

    private companion object {
        const val WASH = 0.36f
        const val PATTER = 0.067f
        const val PATTER_PER_SECOND = 260f
        const val DROP = 0.105f
        const val THUNDER = 2.6f
    }
}

/**
 * Waves on a beach. Each one swells, breaks along the shore from one side to the other, and leaves foam that
 * goes from a hiss to single popping bubbles as it drains. Big ones come about six a minute, and take
 * longer to go than to come, like a slow breath out.
 */
internal class Ocean(sr: Float, random: Random) : Scene(sr, random) {
    private val waves = Array(5) { Breaker() }
    private var untilWave = 1
    private var untilSmallWave = samples(random.between(3f, 5f))
    private val farSurf = Drift(random, sr, 0.75f, 1.2f, 4f, 12f, glideSeconds = 3f)
    // A wave does not fall all at once. It tumbles over itself in lumps.
    private val tumbleL = Drift(random, sr, 0.35f, 1.55f, 0.06f, 0.3f, glideSeconds = 0.05f)
    private val tumbleR = Drift(random, sr, 0.35f, 1.55f, 0.06f, 0.3f, glideSeconds = 0.05f)

    private var brownL = 0f
    private var brownR = 0f
    private val crashTop = pole(5200f)
    private val crashCut = pole(420f)
    private var topL = 0f
    private var topR = 0f
    private var cutL = 0f
    private var cutR = 0f
    private val fizzCut = pole(2600f)
    private var fizzLowL = 0f
    private var fizzLowR = 0f

    private inner class Breaker {
        var time = -1
        private var rise = 1f
        private var peak = 0f
        private var from = 0f
        private var to = 0f
        private var body = 0f
        private var bodyGoal = 0f
        private var crash = 0f
        private var crashGoal = 0f
        private var foamGoal = 0f
        private var tone = 0.05f
        private var oneL = 0f
        private var oneR = 0f
        private var twoL = 0f
        private var twoR = 0f
        var foam = 0f
        var left = SQRT_2 / 2f
        var right = SQRT_2 / 2f
        var bodyL = 0f
        var bodyR = 0f
        var crashL = 0f
        var crashR = 0f

        fun start(peak: Float, rise: Float) {
            time = 0
            this.peak = peak
            this.rise = rise
            val side = if (random.nextBoolean()) 1f else -1f
            from = side * random.between(0.25f, 0.6f)
            to = -side * random.between(0.1f, 0.5f)
        }

        fun next(pinkLeft: Float, pinkRight: Float) {
            if (time % 32 == 0) shape(time / sr)
            time++
            body += (bodyGoal - body) * 0.004f
            crash += (crashGoal - crash) * 0.004f
            foam += (foamGoal - foam) * 0.004f
            oneL += (pinkLeft - oneL) * tone
            oneR += (pinkRight - oneR) * tone
            twoL += (oneL - twoL) * tone
            twoR += (oneR - twoR) * tone
            bodyL = twoL * body * left
            bodyR = twoR * body * right
            crashL = crash * left
            crashR = crash * right
        }

        private fun shape(t: Float) {
            val after = t - rise
            bodyGoal = if (after < 0f) peak * (t / rise).pow(2.4f) else peak * exp(-after / 1.9f)
            // The lip starts to spill just before the wave falls, then all of it goes at once.
            crashGoal = when {
                after < -1.1f -> 0f
                after < 0f -> peak * (1f + after / 1.1f).pow(2f)
                else -> peak * exp(-after / 1.25f)
            }
            foamGoal = if (after < 0f) crashGoal * 0.4f else peak * (0.4f + 0.6f * (1f - exp(-after / 0.6f))) * exp(-after / 2.6f)
            tone = pole(150f + 1300f * bodyGoal * bodyGoal)
            val pan = from + (to - from) * (t / (rise + 3f)).coerceAtMost(1f)
            left = panLeft(pan) * SQRT_2
            right = panRight(pan) * SQRT_2
            if (after > 16f) {
                time = -1
                bodyL = 0f
                bodyR = 0f
                crashL = 0f
                crashR = 0f
                foam = 0f
            }
        }
    }

    override fun next() {
        if (--untilWave <= 0) {
            untilWave = samples(random.between(9f, 11f))
            startWave(peak = random.between(0.75f, 1f), rise = random.between(3.6f, 4.4f))
        }
        if (--untilSmallWave <= 0) {
            untilSmallWave = samples(random.between(5f, 12f))
            startWave(peak = random.between(0.25f, 0.45f), rise = random.between(2f, 3.2f))
        }
        val whiteL = noiseL.white()
        val whiteR = noiseR.white()
        val pinkLeft = pinkL.next(whiteL)
        val pinkRight = pinkR.next(whiteR)

        var bodyL = 0f
        var bodyR = 0f
        var crashL = 0f
        var crashR = 0f
        var foamL = 0f
        var foamR = 0f
        for (wave in waves) {
            if (wave.time < 0) continue
            wave.next(pinkLeft, pinkRight)
            bodyL += wave.bodyL
            bodyR += wave.bodyR
            crashL += wave.crashL
            crashR += wave.crashR
            foamL += wave.foam * wave.left
            foamR += wave.foam * wave.right
        }
        topL += (pinkLeft - topL) * crashTop
        topR += (pinkRight - topR) * crashTop
        cutL += (topL - cutL) * crashCut
        cutR += (topR - cutR) * crashCut

        val grainL = fizz(noiseL, foamL)
        val grainR = fizz(noiseR, foamR)
        fizzLowL += (grainL - fizzLowL) * fizzCut
        fizzLowR += (grainR - fizzLowR) * fizzCut

        bodyL *= tumbleL.next()
        bodyR *= tumbleR.next()
        crashL *= 0.6f + 0.4f * tumbleL.level
        crashR *= 0.6f + 0.4f * tumbleR.level

        val far = farSurf.next()
        brownL = (brownL + 0.02f * whiteL) / 1.02f
        brownR = (brownR + 0.02f * whiteR) / 1.02f
        outL = bodyL * BODY + (topL - cutL) * (crashL * CRASH + 0.012f * far) + (grainL - fizzLowL) * FOAM + brownL * far * FAR
        outR = bodyR * BODY + (topR - cutR) * (crashR * CRASH + 0.012f * far) + (grainR - fizzLowR) * FOAM + brownR * far * FAR
        sendL = outL * 0.1f
        sendR = outR * 0.1f
    }

    // Foam is countless bubbles popping. As it thins out they come apart, until each pop is heard alone.
    private fun fizz(noise: Noise, foam: Float): Float {
        if (foam < 0.004f) return 0f
        val density = (foam * foam * 0.8f).coerceIn(0.002f, 0.6f)
        val pick = (noise.white() + 1f) * 0.5f
        if (pick >= density) return 0f
        return noise.white() * foam / sqrt(density)
    }

    private fun startWave(peak: Float, rise: Float) {
        waves.firstOrNull { it.time < 0 }?.start(peak, rise)
    }

    private companion object {
        const val BODY = 0.38f
        const val CRASH = 0.17f
        const val FOAM = 0.11f
        const val FAR = 0.95f
    }
}

/** A clearing in the woods: wind that shakes the leaves as it passes, a small stream, and birds further off. */
internal class Forest(sr: Float, random: Random) : Scene(sr, random) {
    private val gust = Drift(random, sr, 0.3f, 1f, 3f, 10f, glideSeconds = 1.8f)
    private val swayL = Drift(random, sr, 0.5f, 1.2f, 0.15f, 0.6f, glideSeconds = 0.12f)
    private val swayR = Drift(random, sr, 0.5f, 1.2f, 0.15f, 0.6f, glideSeconds = 0.12f)
    private var untilTune = 0
    private var windTone = pole(500f)
    private val windCut = pole(350f)
    private var windL = 0f
    private var windR = 0f
    private var wind2L = 0f
    private var wind2R = 0f
    private var windLowL = 0f
    private var windLowR = 0f

    private val leafTop = pole(6500f)
    private val leafCut = pole(1900f)
    private var leafL = 0f
    private var leafR = 0f
    private var leafLowL = 0f
    private var leafLowR = 0f

    private val stream = Bubbles(sr, 40)
    private var untilBubble = 1
    private val flow = Drift(random, sr, 0.4f, 1.6f, 0.06f, 0.5f, glideSeconds = 0.05f)
    private val streamTop = pole(5000f)
    private val streamCut = pole(1100f)
    private var streamHigh = 0f
    private var streamLow = 0f

    private val birds = newBirds()

    override fun next() {
        val blow = gust.next()
        if (--untilTune <= 0) {
            untilTune = 32
            // Harder wind moves more branches, and sounds higher.
            windTone = pole(260f + 700f * blow)
        }
        val shakeL = swayL.next()
        val shakeR = swayR.next()
        val pinkLeft = pinkL.next(noiseL.white())
        val pinkRight = pinkR.next(noiseR.white())
        windL += (pinkLeft - windL) * windTone
        windR += (pinkRight - windR) * windTone
        wind2L += (windL - wind2L) * windTone
        wind2R += (windR - wind2R) * windTone
        windLowL += (wind2L - windLowL) * windCut
        windLowR += (wind2R - windLowR) * windCut

        // Leaves are thousands of tiny taps. A light breeze moves a few, and a gust moves them all.
        val rustle = blow * blow
        leafL += (taps(noiseL, rustle * shakeL) - leafL) * leafTop
        leafR += (taps(noiseR, rustle * shakeR) - leafR) * leafTop
        leafLowL += (leafL - leafLowL) * leafCut
        leafLowR += (leafR - leafLowR) * leafCut

        val pour = flow.next()
        if (--untilBubble <= 0) {
            untilBubble = randomGap(110f * pour)
            val hz = 650f * 7f.pow(random.nextFloat())
            stream.add(hz, level = STREAM_BUBBLE * strength(0.45f, 7f), pan = -0.5f + random.around(0.35f),
                // Bigger bubbles are lower and ring longer.
                seconds = 9f / hz * random.between(0.6f, 1.4f), rise = random.between(0f, 1f), reverb = 0.12f)
        }
        stream.process()
        val water = noiseL.white()
        streamHigh += (water - streamHigh) * streamTop
        streamLow += (streamHigh - streamLow) * streamCut
        val babble = (streamHigh - streamLow) * STREAM * pour

        val leftTrees = (wind2L - windLowL) * blow * shakeL * WIND + (leafL - leafLowL) * LEAVES
        val rightTrees = (wind2R - windLowR) * blow * shakeR * WIND + (leafR - leafLowR) * LEAVES
        outL = leftTrees + babble + stream.outL
        outR = rightTrees + babble * 0.45f + stream.outR
        sendL = leftTrees * 0.1f + stream.sendL
        sendR = rightTrees * 0.1f + stream.sendR
        for (bird in birds) {
            val song = bird.next()
            outL += song * bird.left
            outR += song * bird.right
            sendL += song * bird.left * bird.reverb
            sendR += song * bird.right * bird.reverb
        }
    }

    private fun taps(noise: Noise, shake: Float): Float {
        val density = (shake * 0.35f).coerceIn(0.001f, 0.5f)
        val pick = (noise.white() + 1f) * 0.5f
        if (pick >= density) return 0f
        return noise.white() * sqrt(shake)
    }

    // Three kinds of birds, each in its own spot for the whole session, like birds settled in nearby trees.
    private fun newBirds(): Array<Bird> {
        val spots = listOf(-0.7f, 0.1f, 0.65f).shuffled(random)
        val kinds = (0 until BIRD_KINDS).shuffled(random).take(spots.size)
        return Array(spots.size) { n ->
            val coo = kinds[n] == BIRD_KINDS - 1
            val far = random.nextFloat()
            val pan = spots[n] + random.around(0.1f)
            // Low coos carry more, so they sit further back.
            val level = (0.17f - far * 0.1f) * if (coo) 0.5f else 1f
            Bird(
                song = newSong(kinds[n]),
                left = panLeft(pan) * level,
                right = panRight(pan) * level,
                // The further off a bird is, the more of it reaches the ear by way of the trees.
                reverb = 0.5f + far * 0.9f,
                restSeconds = BIRD_RESTS[kinds[n]]
            )
        }
    }

    // Real songs are built from quick sweeps, each repeated a few times before the bird moves on to another.
    private fun newSong(kind: Int): Array<Syllable> = when (kind) {
        // Runs of falling sweeps, each run lower than the last, like a chaffinch.
        0 -> {
            var top = random.between(5600f, 6800f)
            Array(3 + random.nextInt(2)) {
                run(3 + random.nextInt(6), top, top * random.between(0.55f, 0.7f), seconds = random.between(0.04f, 0.08f),
                    gapSeconds = random.between(0.02f, 0.05f)).also { top *= random.between(0.78f, 0.9f) }
            }.flatten()
        }
        // Quick, bright chips that fall in pitch, like a sparrow.
        1 -> {
            val base = random.between(3400f, 4600f)
            run(3 + random.nextInt(4), base, base * 0.7f, seconds = random.between(0.035f, 0.06f),
                gapSeconds = random.between(0.07f, 0.16f), bend = 0.08f).toTypedArray()
        }
        // A few rising notes, a fast rattle, then a flourish, like a wren.
        2 -> {
            val base = random.between(4200f, 5400f)
            (run(3 + random.nextInt(3), base * 0.8f, base * 1.15f, seconds = 0.06f, gapSeconds = 0.035f) +
                run(12 + random.nextInt(10), base * 1.2f, base * 0.75f, seconds = 0.034f, gapSeconds = 0.022f) +
                run(2 + random.nextInt(3), base * 1.3f, base * 0.9f, seconds = 0.09f, gapSeconds = 0.04f, bend = 0.15f)).toTypedArray()
        }
        // A clear, unhurried line of whistles, no two alike, like a robin.
        3 -> {
            val base = random.between(2300f, 3200f)
            Array(5 + random.nextInt(5)) {
                val start = base * random.between(0.8f, 1.5f)
                run(1 + random.nextInt(2), start, start * random.between(0.75f, 1.3f), seconds = random.between(0.07f, 0.2f),
                    gapSeconds = random.between(0.03f, 0.1f), bend = random.around(0.15f))
            }.flatten()
        }
        // A soft, low coo, like a dove.
        else -> {
            val base = random.between(430f, 560f)
            arrayOf(
                syllable(base * 0.95f, base * 1.02f, seconds = 0.24f, gapSeconds = 0.12f, bend = 0.05f),
                syllable(base * 1.08f, base * 0.95f, seconds = 0.5f, gapSeconds = 0.2f, bend = 0.08f),
                syllable(base, base * 0.95f, seconds = 0.32f, gapSeconds = 0.1f, bend = 0.03f)
            )
        }
    }

    private fun Array<List<Syllable>>.flatten() = flatMap { it }.toTypedArray()

    /** The same note [times] over, each a hair off the last. */
    private fun run(times: Int, startHz: Float, endHz: Float, seconds: Float, gapSeconds: Float, bend: Float = 0f) = List(times) {
        val off = 1f + random.around(0.02f)
        syllable(startHz * off, endHz * off, seconds, gapSeconds, bend)
    }

    private fun syllable(
        startHz: Float,
        endHz: Float,
        seconds: Float,
        gapSeconds: Float,
        bend: Float = 0f
    ) = Syllable(startHz, endHz, samples(seconds), (gapSeconds * sr).toInt(), bend)

    /** One note of a bird's song. Lengths are in samples. [bend] arcs the pitch up or down on the way. */
    private class Syllable(
        val startHz: Float,
        val endHz: Float,
        val length: Int,
        val gap: Int,
        val bend: Float
    )

    /** One bird: the song it knows, where it sits, and about how long it rests between songs. */
    private inner class Bird(
        private val song: Array<Syllable>,
        val left: Float,
        val right: Float,
        val reverb: Float,
        private val restSeconds: Float
    ) {
        private var untilSong = samples(random.between(2f, 10f))
        private var singing = false
        private var count = 0
        private var pitch = 1f
        private var push = 1f
        private var syllable = 0
        private var time = 0
        private var phase = 0f

        fun next(): Float {
            if (!singing) {
                if (--untilSong > 0) return 0f
                singing = true
                syllable = 0
                time = 0
                // Birds repeat their song, though not always all of it, and never at quite the same pitch.
                count = if (song.size > 5 && random.nextFloat() < 0.4f) random.nextInt(song.size / 2, song.size) else song.size
                pitch = 1f + random.around(0.03f)
                push = random.between(0.6f, 1f)
            }
            val s = song[syllable]
            var out = 0f
            if (time < s.length) {
                val x = time.toFloat() / s.length
                val arc = Wave.sin(x * 0.5f)
                phase += (s.startHz + (s.endHz - s.startHz) * x) * pitch * (1f + s.bend * arc) / sr
                if (phase >= 1f) phase -= 1f
                // Each note swells quickly and dies away slower, as breath does, and none starts with a click.
                val swell = Wave.sin(sqrt(x) * 0.5f)
                out = (Wave.sin(phase) + 0.12f * Wave.sin(phase * 2f)) * swell * swell * push
            }
            if (++time >= s.length + s.gap) {
                time = 0
                push = random.between(0.7f, 1f)
                if (++syllable >= count) {
                    singing = false
                    untilSong = samples(restSeconds * random.between(0.6f, 1.4f))
                }
            }
            return out
        }
    }

    private companion object {
        const val WIND = 0.45f
        const val LEAVES = 0.3f
        const val STREAM = 0.03f
        const val STREAM_BUBBLE = 0.032f
        const val BIRD_KINDS = 5
        val BIRD_RESTS = floatArrayOf(12f, 8f, 16f, 13f, 17f)
    }
}

/**
 * The room around the café jazz: a few people talking further off, and now and then a cup set down. The
 * voices only have the pace and color of talk. They never form a word, since real words pull at attention.
 */
internal class Cafe(sr: Float, random: Random) : Scene(sr, random) {
    private val talkers = Array(6) { Talker(it) }
    private val muffle = pole(1700f)
    private var mutedL = 0f
    private var mutedR = 0f
    private val cups = Bubbles(sr, 12)
    private var untilCup = samples(random.between(6f, 14f))

    override fun next() {
        var left = 0f
        var right = 0f
        for (talker in talkers) {
            val s = talker.next()
            left += s * talker.left
            right += s * talker.right
        }
        // Heard across the room, so the crisp edge of speech is gone.
        mutedL += (left - mutedL) * muffle
        mutedR += (right - mutedR) * muffle
        if (--untilCup <= 0) {
            untilCup = samples(random.between(9f, 26f))
            cup()
        }
        cups.process()
        outL = mutedL * TALK + cups.outL
        outR = mutedR * TALK + cups.outR
        sendL = mutedL * TALK * 1.2f + cups.sendL
        sendR = mutedR * TALK * 1.2f + cups.sendR
    }

    // China rings at several pitches that do not belong together, which is what tells it from a bell.
    private fun cup() {
        val hz = random.between(1900f, 2900f)
        val pan = random.around(0.8f)
        val level = random.between(0.0025f, 0.006f)
        for (n in CUP_PARTS.indices) {
            cups.add(hz * CUP_PARTS[n], level / (1f + n * 0.5f), pan, seconds = 0.05f / (1f + n * 0.7f), rise = 0f, reverb = 1.2f)
        }
    }

    private inner class Talker(n: Int) {
        private val pitch = if (n % 2 == 0) random.between(95f, 130f) else random.between(165f, 215f)
        private val pan = -0.85f + n * 0.34f
        val left = panLeft(pan)
        val right = panRight(pan)
        private var phase = 0f
        private var lilt = pitch
        private var liltGoal = pitch
        private var level = 0f
        private var levelGoal = 0f
        private var openHz = 500f
        private var openGoal = 500f
        private var frontHz = 1400f
        private var frontGoal = 1400f
        private var syllablesLeft = 0
        private var untilSyllable = samples(random.between(0f, 3f))
        private var untilTune = 0
        private val quick = pole(9f)

        private val open = Tract()
        private val front = Tract()

        fun next(): Float {
            if (--untilSyllable <= 0) nextSyllable()
            level += (levelGoal - level) * quick
            if (--untilTune <= 0) {
                untilTune = 48
                openHz += (openGoal - openHz) * 0.08f
                frontHz += (frontGoal - frontHz) * 0.08f
                lilt += (liltGoal - lilt) * 0.03f
                open.tune(openHz, 90f)
                front.tune(frontHz, 140f)
            }
            phase += lilt / sr
            if (phase >= 1f) phase -= 1f
            // The buzz of a voice, before the mouth shapes it into vowels.
            val buzz = (1f - 2f * phase) * level
            return open.process(buzz) + front.process(buzz) * 0.5f
        }

        private fun nextSyllable() {
            if (syllablesLeft <= 0) {
                syllablesLeft = random.nextInt(4, 16)
                untilSyllable = samples(random.between(0.5f, 4f))
                levelGoal = 0f
                return
            }
            syllablesLeft--
            untilSyllable = samples(random.between(0.11f, 0.27f))
            levelGoal = if (random.nextFloat() < 0.22f) 0.05f else random.between(0.4f, 1f)
            openGoal = random.between(300f, 760f)
            frontGoal = random.between(900f, 2100f)
            // Pitch sinks toward the end of each sentence.
            liltGoal = pitch * random.between(0.92f, 1.18f) * if (syllablesLeft < 3) 0.88f else 1f
        }
    }

    /** One resonance of a mouth, tuned as it moves. */
    private inner class Tract {
        private var a1 = 0f
        private var a2 = 0f
        private var gain = 0f
        private var y1 = 0f
        private var y2 = 0f

        fun tune(hz: Float, width: Float) {
            val r = exp(-Math.PI.toFloat() * width / sr)
            a1 = 2f * r * Wave.sin(hz / sr + 0.25f)
            a2 = -r * r
            gain = 1f - r
        }

        fun process(input: Float): Float {
            val y = input * gain + a1 * y1 + a2 * y2
            y2 = y1
            y1 = y
            return y
        }
    }

    private companion object {
        const val TALK = 0.03f
        val CUP_PARTS = floatArrayOf(1f, 1.58f, 2.24f, 2.92f)
    }
}

/** Under the sea: a slow, muffled current, streams of bubbles that rise past, and rarely a whale far away. */
internal class Underwater(sr: Float, random: Random) : Scene(sr, random) {
    private val currentL = Drift(random, sr, 0.5f, 1.2f, 3f, 9f, glideSeconds = 2.5f)
    private val currentR = Drift(random, sr, 0.5f, 1.2f, 3f, 9f, glideSeconds = 2.5f)
    private var untilTune = 0
    private var toneL = pole(200f)
    private var toneR = pole(200f)
    private var oneL = 0f
    private var oneR = 0f
    private var twoL = 0f
    private var twoR = 0f

    private val bubbles = Bubbles(sr, 32)
    private var untilStream = samples(random.between(2f, 6f))
    private var bubblesLeft = 0
    private var untilBubble = 0
    private var bubbleHz = 0f
    private var bubblePan = 0f

    private val whale = Whale()

    override fun next() {
        val left = currentL.next()
        val right = currentR.next()
        if (--untilTune <= 0) {
            untilTune = 32
            toneL = pole(90f + 260f * left * left)
            toneR = pole(90f + 260f * right * right)
        }
        oneL += (pinkL.next(noiseL.white()) - oneL) * toneL
        oneR += (pinkR.next(noiseR.white()) - oneR) * toneR
        twoL += (oneL - twoL) * toneL
        twoR += (oneR - twoR) * toneR

        if (--untilStream <= 0) {
            untilStream = samples(random.between(7f, 20f))
            bubblesLeft = random.nextInt(7, 26)
            bubbleHz = random.between(240f, 420f)
            bubblePan = random.around(0.7f)
            untilBubble = 1
        }
        if (bubblesLeft > 0 && --untilBubble <= 0) {
            bubblesLeft--
            untilBubble = samples(random.between(0.025f, 0.13f))
            // They grow smaller and higher as the stream thins out.
            bubbleHz *= random.between(0.99f, 1.07f)
            bubblePan += random.around(0.05f)
            bubbles.add(bubbleHz * random.between(0.8f, 1.35f), level = random.between(0.006f, 0.022f), pan = bubblePan,
                seconds = random.between(0.02f, 0.045f), rise = random.between(0.8f, 1.8f), reverb = 1f)
        }
        bubbles.process()
        val call = whale.next()
        outL = twoL * left * CURRENT + bubbles.outL * 0.6f + call * whale.left * 0.25f
        outR = twoR * right * CURRENT + bubbles.outR * 0.6f + call * whale.right * 0.25f
        sendL = bubbles.sendL + call * whale.left
        sendR = bubbles.sendR + call * whale.right
    }

    /** Long, sliding calls, heard mostly as their own echo. */
    private inner class Whale {
        private var untilCall = samples(random.between(9f, 20f))
        private var glidesLeft = 0
        private var time = 0
        private var length = 0
        private var phase = 0f
        private var startHz = 0f
        private var endHz = 0f
        private var arc = 0f
        private var throb = 0f
        var left = SQRT_2 / 2f
        var right = SQRT_2 / 2f

        fun next(): Float {
            if (length == 0) {
                if (--untilCall > 0) return 0f
                if (glidesLeft == 0) {
                    glidesLeft = random.nextInt(1, 4)
                    startHz = random.between(170f, 300f)
                    val pan = random.around(0.6f)
                    left = panLeft(pan)
                    right = panRight(pan)
                }
                length = samples(random.between(1.6f, 3.6f))
                time = 0
                endHz = (startHz * random.between(0.7f, 1.5f)).coerceIn(150f, 460f)
                arc = random.between(-0.12f, 0.25f)
            }
            val x = time.toFloat() / length
            val ease = x * x * (3f - 2f * x)
            throb += 4.3f / sr
            if (throb >= 1f) throb -= 1f
            val hz = (startHz + (endHz - startHz) * ease) * (1f + arc * Wave.sin(x * 0.5f) + 0.006f * Wave.sin(throb))
            phase += hz / sr
            if (phase >= 1f) phase -= 1f
            val swell = Wave.sin(x * 0.5f)
            val out = (Wave.sin(phase) + 0.3f * Wave.sin(phase * 2f) + 0.12f * Wave.sin(phase * 3f)) * swell * swell * CALL
            if (++time >= length) {
                length = 0
                startHz = endHz
                glidesLeft--
                untilCall = if (glidesLeft > 0) samples(random.between(0.2f, 1f)) else samples(random.between(28f, 65f))
            }
            return out
        }
    }

    private companion object {
        const val CURRENT = 0.38f
        const val CALL = 0.07f
    }
}
