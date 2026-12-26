package neth.iecal.curbox.services

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Stored by name in preferences, so do not rename entries. Their order is the order the picker shows within each mood. */
enum class FocusBeatsStyle {
    SOFT_BEATS, UPBEAT, NIGHT_DRIVE, JAZZ, GUITAR, SOFT_PIANO, CALM_DRIFT, DEEP_SPACE,
    CHOIR, NORTHERN_LIGHTS, SINGING_BOWLS, UNDERWATER, RAIN, OCEAN, FOREST, FIREPLACE, BROWN_NOISE
}

/**
 * Makes endless focus music, one block of samples at a time. Nothing is recorded: chords, tunes and drums
 * are picked while it plays, so it never loops back to the start. Each session gets its own key and tempo.
 *
 * The choices follow what research says helps attention:
 * - No words. Speech uses the same memory as reading and writing, and distracts the most.
 * - Few surprises. Sounds that keep changing pull attention more than steady ones, so the key stays put,
 *   chords change slowly in loops that repeat, the tune only uses a five note scale that never clashes,
 *   and every note starts softly.
 * - A tempo near a resting heart rate, calming without being sleepy. Upbeat is quicker and brighter on
 *   purpose: livelier music wakes people up, which helps most on dull, easy tasks.
 * - A fast, gentle pulse of about 16 Hz in the volume of the chords, locked to the beat. Music with this pulse
 *   helped people stay on task for longer, most of all people who find it hard to focus.
 * - Tunes that ask and answer. The second half of a tune repeats the rhythm of the first and comes to rest on a
 *   note of the home chord. Guessing where a tune goes and being right is much of what makes music feel good.
 * - Quiet noise underneath, which covers sudden sounds such as people talking nearby.
 * - Quiet café jazz for creative work. A little background chatter and clatter, as in a café, helps people
 *   think of new ideas.
 * - Other moods for other work: a darker, driving synth beat for long tasks such as coding, a warm guitar
 *   for writing, and for hard thinking a slow wash of chords with no tune at all, since a tune is what the
 *   mind most likes to follow.
 * - Vast, slow sounds for awe, which makes people feel they have more time: a far choir that swells about six
 *   times a minute like slow breathing, chords that rise into light, bowls that ring for half a minute, and
 *   the muffled quiet of the sea.
 * - Nature sounds for those who find music too much. Rain, waves and birdsong help people relax and recover
 *   attention, and the waves roll in about six times a minute, the pace of slow, calm breathing. Birds stay
 *   far off and sing now and then, so they never call for attention. A crackling fire helps people unwind.
 * - Fades in slowly and never gets loud, so it does not startle.
 *
 * Call [render] from one thread only.
 */
class FocusBeatsEngine(val style: FocusBeatsStyle, sampleRate: Int, seed: Long = System.nanoTime()) {

    /** Plays when true. Switching fades the music in or out instead of cutting it. */
    @Volatile
    var active = true

    /** Fades in and out quickly, for trying styles before focus starts. */
    @Volatile
    var quickFades = false

    /** True once it has faded all the way out, so the player can rest. */
    val isSilent: Boolean get() = !active && gain <= 0f

    private val sr = sampleRate.toFloat()
    private val random = Random(seed)
    private var gain = 0f
    private val fadeInStep = 1f / (FADE_IN_SECONDS * sr)
    private val fadeOutStep = 1f / (FADE_OUT_SECONDS * sr)
    private val quickFadeInStep = 1f / (QUICK_FADE_IN_SECONDS * sr)
    private val quickFadeOutStep = 1f / (QUICK_FADE_OUT_SECONDS * sr)

    // Fixed for the whole session, so nothing about the music's frame ever moves.
    private val keyRoot = KEY_ROOTS[random.nextInt(KEY_ROOTS.size)]
    private val bpm = when (style) {
        FocusBeatsStyle.SOFT_BEATS -> 66 + random.nextInt(9)
        FocusBeatsStyle.UPBEAT -> 100 + random.nextInt(9)
        FocusBeatsStyle.JAZZ -> 84 + random.nextInt(11)
        FocusBeatsStyle.CALM_DRIFT -> 58 + random.nextInt(6)
        FocusBeatsStyle.SOFT_PIANO -> 60 + random.nextInt(9)
        FocusBeatsStyle.NIGHT_DRIVE -> 86 + random.nextInt(9)
        FocusBeatsStyle.GUITAR -> 72 + random.nextInt(9)
        // Two bars a chord, so the choir swells and settles about six times a minute.
        FocusBeatsStyle.CHOIR -> 47 + random.nextInt(4)
        FocusBeatsStyle.NORTHERN_LIGHTS -> 50 + random.nextInt(5)
        FocusBeatsStyle.SINGING_BOWLS -> 48 + random.nextInt(5)
        else -> 60
    }
    // Rain, waves, birds, fire and noise have no notes, only the sound bed under them.
    private val hasMusic = style in MUSIC_STYLES
    private val samplesPerStep = sr * 60.0 / bpm / 4
    private val kickSteps = KICK_PATTERNS[random.nextInt(KICK_PATTERNS.size)]
    private val barsPerChord = when (style) {
        FocusBeatsStyle.CALM_DRIFT, FocusBeatsStyle.CHOIR, FocusBeatsStyle.NORTHERN_LIGHTS -> 2
        FocusBeatsStyle.DEEP_SPACE, FocusBeatsStyle.SINGING_BOWLS, FocusBeatsStyle.UNDERWATER -> 4
        else -> 1
    }
    private val arpPattern = ARP_PATTERNS[random.nextInt(ARP_PATTERNS.size)]
    private val leftHandPattern = LEFT_HAND_PATTERNS[random.nextInt(LEFT_HAND_PATTERNS.size)]
    private val fingerPattern = FINGER_PATTERNS[random.nextInt(FINGER_PATTERNS.size)]
    private val bassOctaves = BASS_OCTAVE_PATTERNS[random.nextInt(BASS_OCTAVE_PATTERNS.size)]
    private var chordTones = IntArray(0)

    // Jazz
    private var compSteps = COMP_PATTERNS[0]
    private var bassNote = placeInWindow(keyRoot, WALK_LOW)
    private var walkTarget = bassNote
    private var swirlPhase = 0f
    private val swirlInc = bpm / 120f / sr
    private var swirlGain = 0f
    private var swirlLowL = 0f
    private var swirlLowR = 0f

    private var untilNextStep = 0.0
    private var step = 0
    private var bar = 0
    private var pulsePhase = 0f
    // As close to 16 Hz as fits a whole number of pulses in each step, so the pulse and the beat agree.
    private val pulseInc = ((PULSE_HZ * samplesPerStep / sr).roundToInt().coerceAtLeast(1) / samplesPerStep).toFloat()
    private var swellPhase = random.nextFloat()
    private val swellInc = 0.045f / sr

    // Chords repeat in short loops. A loop plays twice or more before a new one grows out of its last chord.
    private var loop = IntArray(LOOP_LENGTH)
    private var loopPlays = 0
    private var chordIndex = 0
    private var currentChord = 0

    // A short tune that repeats each section, with small changes now and then.
    private val melodyNotes = buildMelodyNotes()
    private var motif = IntArray(MOTIF_STEPS) { -1 }
    private var motifVelocity = FloatArray(MOTIF_STEPS)
    private var melodyCenter = melodyNotes.size / 2
    private var drumsOn = true
    private var hatsOn = true

    private val voices = ArrayList<Voice>(48)
    private var bass: Voice? = null
    private val padVoices = ArrayList<Voice>(8)
    private val keyVoices = ArrayList<Voice>(16)

    private val noise = Noise(random.nextInt())
    private val noiseRight = Noise(random.nextInt())
    private var pinkL = Pink()
    private var pinkR = Pink()
    private var brownL = 0f
    private var brownR = 0f
    private var noiseToneL = 0f
    private var noiseToneR = 0f

    private val hall = when (style) {
        FocusBeatsStyle.SOFT_BEATS, FocusBeatsStyle.UPBEAT -> Hall(sr, seconds = 1.4f, brightness = 0.6f, size = 0.8f)
        FocusBeatsStyle.JAZZ -> Hall(sr, seconds = 1f, brightness = 0.5f, size = 0.55f)
        FocusBeatsStyle.GUITAR -> Hall(sr, seconds = 1.5f, brightness = 0.55f, size = 0.8f)
        FocusBeatsStyle.SOFT_PIANO -> Hall(sr, seconds = 2.4f, brightness = 0.5f)
        FocusBeatsStyle.NIGHT_DRIVE -> Hall(sr, seconds = 2.4f, brightness = 0.6f)
        FocusBeatsStyle.CALM_DRIFT -> Hall(sr, seconds = 4.5f, brightness = 0.6f)
        FocusBeatsStyle.DEEP_SPACE -> Hall(sr, seconds = 7f, brightness = 0.5f)
        FocusBeatsStyle.CHOIR -> Hall(sr, seconds = 5.5f, brightness = 0.6f)
        FocusBeatsStyle.NORTHERN_LIGHTS -> Hall(sr, seconds = 6.5f, brightness = 0.75f, shimmer = 0.3f)
        FocusBeatsStyle.SINGING_BOWLS -> Hall(sr, seconds = 5f, brightness = 0.55f)
        FocusBeatsStyle.UNDERWATER -> Hall(sr, seconds = 5.5f, brightness = 0.25f)
        FocusBeatsStyle.FIREPLACE -> Hall(sr, seconds = 0.5f, brightness = 0.6f, size = 0.4f)
        FocusBeatsStyle.RAIN -> Hall(sr, seconds = 0.7f, brightness = 0.45f, size = 0.5f)
        FocusBeatsStyle.FOREST -> Hall(sr, seconds = 1.8f, brightness = 0.4f)
        else -> Hall(sr, seconds = 1.2f, brightness = 0.4f)
    }
    private val echo = when (style) {
        FocusBeatsStyle.CALM_DRIFT, FocusBeatsStyle.DEEP_SPACE, FocusBeatsStyle.NORTHERN_LIGHTS ->
            PingPong((samplesPerStep * 6).toInt(), (samplesPerStep * 8).toInt(), 0.5f)
        // A dotted eighth echo fills the gaps between the plucks, so it sounds busier than it is.
        FocusBeatsStyle.UPBEAT, FocusBeatsStyle.NIGHT_DRIVE ->
            PingPong((samplesPerStep * 3).toInt(), (samplesPerStep * 6).toInt(), 0.3f)
        else -> PingPong((samplesPerStep * 3).toInt(), (samplesPerStep * 4).toInt(), 0.35f)
    }

    /** The place the user is in, for styles that have one. */
    private val scene = when (style) {
        FocusBeatsStyle.RAIN -> Rain(sr, random)
        FocusBeatsStyle.OCEAN -> Ocean(sr, random)
        FocusBeatsStyle.FOREST -> Forest(sr, random)
        FocusBeatsStyle.FIREPLACE -> Fire(sr, random)
        FocusBeatsStyle.JAZZ -> Cafe(sr, random)
        FocusBeatsStyle.UNDERWATER -> Underwater(sr, random)
        else -> null
    }

    // Soft beats sound like an old record: dust ticks in the groove, and the pitch wavers a hair as it turns.
    private val dust = Knocks(sr, noise, 6)
    private var untilDust = 0
    private var wobblePhase = 0f
    private var wobble = 1f

    // Choir
    private val vowels = HashMap<Int, FloatArray>()
    private var mouthPhase = random.nextFloat()
    private var mouth = 0.3f
    private var topNote = 72
    private var altoVoices = ArrayList<Voice>(4)

    // Bowls: a set tuned to one another, as they are sold.
    private val bowlNotes = BOWL_STEPS.map { placeInWindow(keyRoot, 45) + it }.toIntArray()

    init {
        loop = newLoop(from = 0, startOnHome = true)
        when (style) {
            FocusBeatsStyle.CALM_DRIFT, FocusBeatsStyle.DEEP_SPACE -> startDrone(level = 0.09f)
            FocusBeatsStyle.NORTHERN_LIGHTS, FocusBeatsStyle.UNDERWATER -> startDrone(level = 0.05f)
            FocusBeatsStyle.SINGING_BOWLS -> startDrone(level = 0.045f)
            else -> Unit
        }
    }

    /** Fills [out] with [frames] stereo frames, left and right taking turns. */
    fun render(out: FloatArray, frames: Int) {
        val quick = quickFades
        val inStep = if (quick) quickFadeInStep else fadeInStep
        val outStep = if (quick) quickFadeOutStep else fadeOutStep
        var i = 0
        for (frame in 0 until frames) {
            gain = if (active) (gain + inStep).coerceAtMost(1f) else (gain - outStep).coerceAtLeast(0f)
            if (gain <= 0f && !active) {
                out[i++] = 0f
                out[i++] = 0f
                continue
            }
            if (hasMusic) {
                untilNextStep -= 1.0
                if (untilNextStep <= 0.0) {
                    untilNextStep += samplesPerStep
                    pulsePhase = 0f
                    onStep()
                }
            }

            // Loudest on the beat.
            val pulse = 1f - PULSE_DEPTH * (0.5f - 0.5f * Wave.sin(pulsePhase + 0.25f))
            pulsePhase += pulseInc
            if (pulsePhase >= 1f) pulsePhase -= 1f
            if (style == FocusBeatsStyle.CHOIR) moveMouths()

            var left = 0f
            var right = 0f
            var sendL = 0f
            var sendR = 0f
            var echoSend = 0f
            var v = 0
            while (v < voices.size) {
                val voice = voices[v]
                val s = voice.next()
                if (voice.done) {
                    voices[v] = voices[voices.size - 1]
                    voices.removeAt(voices.size - 1)
                    continue
                }
                val shaped = if (voice.pulsed) s * pulse else s
                left += shaped * voice.left
                right += shaped * voice.right
                sendL += s * voice.sendL
                sendR += s * voice.sendR
                echoSend += s * voice.echo
                v++
            }

            echo.process(echoSend)
            left += echo.outL
            right += echo.outR
            sendL += echo.outL * 0.4f
            sendR += echo.outR * 0.4f

            if (scene != null) {
                scene.next()
                left += scene.outL
                right += scene.outR
                sendL += scene.sendL
                sendR += scene.sendR
            }
            hall.process(sendL, sendR)
            left += hall.outL
            right += hall.outR

            addNoiseBed()
            left += noiseOutL
            right += noiseOutR

            out[i++] = softClip(left * MASTER * gain)
            out[i++] = softClip(right * MASTER * gain)
        }
        purgeFinished()
    }

    private var noiseOutL = 0f
    private var noiseOutR = 0f

    private fun addNoiseBed() {
        swellPhase += swellInc
        if (swellPhase >= 1f) swellPhase -= 1f
        val swell = 1f + 0.15f * Wave.sin(swellPhase)
        when (style) {
            FocusBeatsStyle.SOFT_BEATS, FocusBeatsStyle.UPBEAT, FocusBeatsStyle.JAZZ, FocusBeatsStyle.NIGHT_DRIVE -> {
                // A soft tape hiss, rounded off so it does not sound sharp.
                noiseToneL += (pinkL.next(noise.white()) - noiseToneL) * 0.5f
                noiseToneR += (pinkR.next(noiseRight.white()) - noiseToneR) * 0.5f
                noiseOutL = noiseToneL * 0.012f
                noiseOutR = noiseToneR * 0.012f
                if (style == FocusBeatsStyle.JAZZ) brushSwirl()
                if (style == FocusBeatsStyle.SOFT_BEATS) oldRecord()
            }
            FocusBeatsStyle.CALM_DRIFT, FocusBeatsStyle.SOFT_PIANO, FocusBeatsStyle.GUITAR, FocusBeatsStyle.DEEP_SPACE,
            FocusBeatsStyle.CHOIR, FocusBeatsStyle.NORTHERN_LIGHTS, FocusBeatsStyle.SINGING_BOWLS -> {
                brownL = brown(brownL, noise.white())
                brownR = brown(brownR, noiseRight.white())
                val level = when (style) {
                    FocusBeatsStyle.CALM_DRIFT, FocusBeatsStyle.DEEP_SPACE -> 0.4f
                    FocusBeatsStyle.CHOIR, FocusBeatsStyle.NORTHERN_LIGHTS -> 0.22f
                    else -> 0.3f
                }
                noiseOutL = (brownL * 0.8f + brownR * 0.2f) * level * swell
                noiseOutR = (brownR * 0.8f + brownL * 0.2f) * level * swell
            }
            FocusBeatsStyle.BROWN_NOISE -> {
                val whiteL = noise.white()
                val whiteR = noiseRight.white()
                brownL = brown(brownL, whiteL)
                brownR = brown(brownR, whiteR)
                // Brown noise is almost all rumble, which phone speakers cannot play. A little softened
                // pink noise on top keeps it audible there.
                noiseToneL += (pinkL.next(whiteL) - noiseToneL) * 0.3f
                noiseToneR += (pinkR.next(whiteR) - noiseToneR) * 0.3f
                noiseOutL = ((brownL * 0.75f + brownR * 0.25f) * 1.5f + noiseToneL * 0.05f) * swell
                noiseOutR = ((brownR * 0.75f + brownL * 0.25f) * 1.5f + noiseToneR * 0.05f) * swell
            }
            // These come with a place of their own.
            else -> Unit
        }
    }

    // A brush circling on the snare, one slow sweep every two beats.
    private fun brushSwirl() {
        swirlPhase += swirlInc
        if (swirlPhase >= 1f) swirlPhase -= 1f
        swirlGain += ((if (drumsOn) 1f else 0f) - swirlGain) * 0.0002f
        val sweep = (0.5f - 0.5f * Wave.sin(swirlPhase + 0.25f)) * swirlGain
        swirlLowL += (noiseToneL - swirlLowL) * 0.08f
        swirlLowR += (noiseToneR - swirlLowR) * 0.08f
        noiseOutL += (noiseToneL - swirlLowL) * sweep * 0.05f
        noiseOutR += (noiseToneR - swirlLowR) * sweep * 0.05f
    }

    private fun oldRecord() {
        if (--untilDust <= 0) {
            untilDust = (sr * (0.02f + random.nextFloat().pow(2) * 0.55f)).toInt()
            dust.add(level = 0.006f + random.nextFloat().pow(4) * 0.03f, pan = jitter(0.5f), burstSeconds = 0.0003f,
                brightness = random.between(0.3f, 0.7f), tailLevel = 0.15f, tailSeconds = 0.002f)
        }
        dust.process()
        noiseOutL += dust.outL
        noiseOutR += dust.outR
        wobblePhase += 0.55f / sr
        if (wobblePhase >= 1f) wobblePhase -= 1f
        wobble = 1f + 0.0014f * Wave.sin(wobblePhase)
    }

    // The choir opens from ooh to aah and closes again over about twenty seconds, together.
    private fun moveMouths() {
        mouthPhase += 0.047f / sr
        if (mouthPhase >= 1f) mouthPhase -= 1f
        mouth = 0.42f + 0.38f * Wave.sin(mouthPhase)
    }

    // Runs on every sixteenth note.
    private fun onStep() {
        val stepInBar = step % STEPS_PER_BAR
        if (stepInBar == 0) onBar()
        when (style) {
            FocusBeatsStyle.SOFT_BEATS -> softBeatsStep(stepInBar)
            FocusBeatsStyle.UPBEAT -> upbeatStep(stepInBar)
            FocusBeatsStyle.JAZZ -> jazzStep(stepInBar)
            FocusBeatsStyle.CALM_DRIFT -> calmDriftStep(stepInBar)
            FocusBeatsStyle.SOFT_PIANO -> pianoStep(stepInBar)
            FocusBeatsStyle.NIGHT_DRIVE -> nightDriveStep(stepInBar)
            FocusBeatsStyle.GUITAR -> guitarStep(stepInBar)
            FocusBeatsStyle.DEEP_SPACE -> deepSpaceStep(stepInBar)
            FocusBeatsStyle.CHOIR -> choirStep(stepInBar)
            FocusBeatsStyle.NORTHERN_LIGHTS -> lightsStep(stepInBar)
            FocusBeatsStyle.SINGING_BOWLS -> bowlsStep(stepInBar)
            else -> Unit
        }
        playMotif()
        step++
    }

    private fun onBar() {
        if (bar % SECTION_BARS == 0) newSection()
        if (bar % barsPerChord == 0) {
            currentChord = loop[chordIndex]
            chordIndex++
            if (chordIndex >= LOOP_LENGTH) {
                chordIndex = 0
                loopPlays++
                // Picked a chord ahead, as a new section starts, so the jazz bass already knows where it goes.
                val sectionNext = (bar + barsPerChord) % SECTION_BARS == 0
                if (sectionNext && loopPlays >= 2 && random.nextFloat() < 0.6f) {
                    loop = newLoop(from = currentChord, startOnHome = false)
                    loopPlays = 0
                }
            }
            when (style) {
                FocusBeatsStyle.SOFT_BEATS -> {
                    playKeys(velocity = 0.85f + random.nextFloat() * 0.15f)
                    playBass(rootOf(currentChord), 0.95f)
                }
                FocusBeatsStyle.UPBEAT -> {
                    chordTones = (chordNotes(currentChord) + rootOf(currentChord)).map { placeInWindow(it, 60) }
                        .distinct().sorted().toIntArray()
                    playPad(level = 0.03f, attackSeconds = 0.5f, releaseSeconds = 1.2f, shimmer = false)
                    playBass(rootOf(currentChord), 0.75f)
                }
                FocusBeatsStyle.NIGHT_DRIVE -> {
                    chordTones = (chordNotes(currentChord) + rootOf(currentChord)).map { placeInWindow(it, 62) }
                        .distinct().sorted().toIntArray()
                    playPad(level = 0.05f, attackSeconds = 1f, releaseSeconds = 1.5f, shimmer = false)
                }
                FocusBeatsStyle.GUITAR -> {
                    // The hand moves to the new chord, which stops the strings still ringing.
                    for (voice in keyVoices) voice.release()
                    keyVoices.clear()
                    chordTones = chordNotes(currentChord).map { placeInWindow(it, 55) }.sorted().toIntArray()
                }
                FocusBeatsStyle.DEEP_SPACE -> {
                    // Open chords of a root, its fifth and the note above the octave: wide and still, neither
                    // happy nor sad.
                    val root = placeInWindow(rootOf(currentChord), 48)
                    val second = placeInWindow(rootOf(currentChord + 1), root + 12)
                    playPad(level = 0.075f, attackSeconds = 6f, releaseSeconds = 7f, notes = listOf(root, root + 7, second))
                }
                FocusBeatsStyle.CALM_DRIFT -> playPad()
                FocusBeatsStyle.CHOIR -> singChord()
                FocusBeatsStyle.NORTHERN_LIGHTS -> {
                    val root = placeInWindow(rootOf(currentChord), 50)
                    playPad(level = 0.021f, attackSeconds = 3.5f, releaseSeconds = 5f, shimmer = false, reverb = 1f,
                        notes = listOf(root, root + 7) + upperNotes().map { placeInWindow(it, 64) }.sorted())
                }
                FocusBeatsStyle.UNDERWATER -> {
                    val root = placeInWindow(rootOf(currentChord), 43)
                    playPad(level = 0.048f, attackSeconds = 5f, releaseSeconds = 7f, shimmer = false, openness = 0.12f,
                        notes = listOf(root, root + 7, placeInWindow(rootOf(currentChord + 1), root + 12), placeInWindow(rootOf(currentChord + 4), 64)))
                }
                FocusBeatsStyle.SOFT_PIANO -> {
                    // Like lifting the pedal for the new chord.
                    for (voice in keyVoices) voice.release()
                    keyVoices.clear()
                    chordTones = (listOf(placeInWindow(rootOf(currentChord), 41)) +
                        chordNotes(currentChord).map { placeInWindow(it, 53) }.sorted()).toIntArray()
                }
                else -> Unit
            }
        }
        bar++
    }

    private fun newSection() {
        // Mostly the same groove, with a rare quieter section so it does not wear thin.
        drumsOn = bar < SECTION_BARS || random.nextFloat() > 0.12f
        hatsOn = random.nextFloat() > 0.2f
        val density = when (style) {
            FocusBeatsStyle.SOFT_BEATS -> floatArrayOf(0f, 0.14f, 0.22f)[weightedIndex(floatArrayOf(0.25f, 0.45f, 0.3f))]
            FocusBeatsStyle.UPBEAT -> floatArrayOf(0f, 0.08f, 0.12f)[weightedIndex(floatArrayOf(0.35f, 0.4f, 0.25f))]
            FocusBeatsStyle.JAZZ -> floatArrayOf(0f, 0.1f, 0.16f)[weightedIndex(floatArrayOf(0.3f, 0.4f, 0.3f))]
            FocusBeatsStyle.SOFT_PIANO -> floatArrayOf(0f, 0.14f, 0.2f)[weightedIndex(floatArrayOf(0.15f, 0.5f, 0.35f))]
            FocusBeatsStyle.NIGHT_DRIVE -> floatArrayOf(0f, 0.08f, 0.12f)[weightedIndex(floatArrayOf(0.35f, 0.4f, 0.25f))]
            FocusBeatsStyle.GUITAR -> floatArrayOf(0f, 0.1f, 0.16f)[weightedIndex(floatArrayOf(0.3f, 0.45f, 0.25f))]
            // A tune is what the mind most likes to follow, so the slow, wide styles never play one.
            FocusBeatsStyle.DEEP_SPACE, FocusBeatsStyle.CHOIR, FocusBeatsStyle.NORTHERN_LIGHTS,
            FocusBeatsStyle.SINGING_BOWLS, FocusBeatsStyle.UNDERWATER -> 0f
            else -> floatArrayOf(0.04f, 0.08f)[random.nextInt(2)]
        }
        if (bar == 0 || random.nextFloat() < 0.7f) newMotif(density) else varyMotif()
        if (style == FocusBeatsStyle.JAZZ) compSteps = COMP_PATTERNS[random.nextInt(COMP_PATTERNS.size)]
    }

    private fun softBeatsStep(stepInBar: Int) {
        // Off beats land a little late, the lazy swing of lo-fi.
        val swing = swingDelay(stepInBar)
        if (drumsOn) {
            if (kickSteps[stepInBar]) add(Kick(0.42f + jitter(0.04f)), pan = 0f, level = 1f, start = humanize())
            if (stepInBar == 4 || stepInBar == 12) {
                add(Brush(0.85f + jitter(0.1f)), pan = 0.1f, level = 0.16f, start = humanize(), send = 0.25f)
            }
            if (hatsOn && stepInBar % 2 == 0) {
                val accent = if (stepInBar % 4 == 0) 1f else 0.6f
                add(Shaker(accent + jitter(0.15f)), pan = -0.25f, level = 0.045f, start = swing + humanize(), send = 0.1f)
            }
        }
        if (stepInBar == 10 && random.nextFloat() < 0.5f) {
            val note = if (random.nextBoolean()) rootOf(currentChord) else rootOf(currentChord) + 7
            playBass(note, 0.6f, start = swing)
        }
        if ((stepInBar == 8 || stepInBar == 14) && random.nextFloat() < 0.18f) {
            playKeys(velocity = 0.45f + random.nextFloat() * 0.15f, start = swing)
        }
    }

    private fun upbeatStep(stepInBar: Int) {
        if (drumsOn) {
            if (stepInBar % 4 == 0) add(Kick(0.24f + jitter(0.03f)), pan = 0f, level = 1f, start = humanize())
            if (stepInBar == 4 || stepInBar == 12) {
                add(Brush(0.8f + jitter(0.1f)), pan = 0.1f, level = 0.13f, start = humanize(), send = 0.25f)
            }
            if (hatsOn && stepInBar % 4 == 2) {
                add(Shaker(0.9f + jitter(0.1f)), pan = -0.25f, level = 0.05f, start = humanize(), send = 0.1f)
            }
        }
        if (stepInBar == 8) playBass(rootOf(currentChord), 0.5f)
        // A steady run up and down the chord on the eighth notes. The pattern stays the same all session.
        if (stepInBar % 2 == 0 && chordTones.isNotEmpty()) {
            val eighth = stepInBar / 2
            val note = chordTones[arpPattern[eighth] % chordTones.size]
            val accent = if (stepInBar % 4 == 0) 0.15f else 0f
            add(Pluck(midiToHz(note), 0.7f + accent + jitter(0.05f)), pan = if (eighth % 2 == 0) -0.2f else 0.2f,
                level = 0.15f, start = humanize(), send = 0.2f, echo = 0.25f, pulsed = true)
        }
    }

    private fun pianoStep(stepInBar: Int) {
        if (stepInBar % 2 != 0 || chordTones.isEmpty()) return
        val tone = leftHandPattern[stepInBar / 2]
        if (tone < 0) return
        val velocity = when {
            tone == 0 -> 0.62f
            stepInBar % 4 == 0 -> 0.48f
            else -> 0.4f
        } + jitter(0.04f)
        val piano = Piano(midiToHz(chordTones[tone % chordTones.size]), velocity)
        add(piano, pan = -0.25f + tone * 0.1f, level = 0.2f, start = humanize(), send = 0.35f, pulsed = true)
        keyVoices.add(piano)
    }

    private fun nightDriveStep(stepInBar: Int) {
        if (drumsOn) {
            if (stepInBar % 8 == 0) add(Kick(0.32f + jitter(0.03f)), pan = 0f, level = 1f, start = humanize())
            // A snare that blooms into a big, dark room, as in eighties synth music.
            if (stepInBar == 4 || stepInBar == 12) {
                add(Brush(0.9f + jitter(0.08f)), pan = 0f, level = 0.12f, start = humanize(), send = 0.7f)
            }
            if (hatsOn && stepInBar % 2 == 0) {
                val accent = if (stepInBar % 4 == 2) 0.9f else 0.45f
                add(Shaker(accent + jitter(0.1f)), pan = 0.25f, level = 0.04f, start = humanize(), send = 0.1f)
            }
        }
        if (stepInBar % 2 != 0) return
        val eighth = stepInBar / 2
        // The bass pulses on every eighth note and never stops, which keeps a steady sense of going forward.
        val low = placeInWindow(rootOf(currentChord), 36) + if (bassOctaves[eighth]) 12 else 0
        bass?.release()
        val voice = PulseBass(midiToHz(low), (if (stepInBar % 4 == 0) 0.85f else 0.7f) + jitter(0.04f))
        add(voice, pan = 0f, level = 0.2f, start = humanize())
        bass = voice
        if (chordTones.isNotEmpty()) {
            val note = chordTones[arpPattern[eighth] % chordTones.size]
            add(Pluck(midiToHz(note), 0.6f + jitter(0.05f)), pan = if (eighth % 2 == 0) -0.3f else 0.3f,
                level = 0.1f, start = humanize(), send = 0.3f, echo = 0.35f, pulsed = true)
        }
    }

    // Fingerpicking: the thumb keeps the beat on the low strings while the fingers pick the chord in between.
    private fun guitarStep(stepInBar: Int) {
        if (stepInBar % 2 != 0 || chordTones.isEmpty()) return
        val eighth = stepInBar / 2
        if (eighth % 2 == 0) {
            // The root on one and three, and its fifth on two and four.
            val root = placeInWindow(rootOf(currentChord), 40)
            val note = when {
                eighth % 4 == 0 -> root
                root + 7 <= 52 -> root + 7
                else -> root - 5
            }
            pluckString(note, (if (eighth == 0) 0.75f else 0.62f) + jitter(0.04f), pan = -0.15f)
        }
        val tone = fingerPattern[eighth]
        if (tone >= 0) {
            pluckString(chordTones[tone % chordTones.size], 0.5f + jitter(0.05f), pan = -0.1f + tone * 0.1f)
        }
    }

    private fun pluckString(note: Int, velocity: Float, pan: Float) {
        val string = GuitarString(midiToHz(note), velocity)
        add(string, pan = pan, level = GUITAR_LEVEL, start = humanize(), send = 0.3f, pulsed = true)
        keyVoices.add(string)
    }

    private fun deepSpaceStep(stepInBar: Int) {
        // Very rarely a faraway star: one high, soft note that mostly lives in the echoes.
        if (stepInBar == 0 && random.nextFloat() < 0.12f) {
            add(Bell(midiToHz(melodyNotes[random.nextInt(melodyNotes.size)]), 0.4f, decaySeconds = 3f),
                pan = jitter(0.6f), level = 0.04f, send = 0.8f, echo = 0.5f)
        }
    }

    // Five parts from low to high. The top one moves to the nearest note it can, as singers do, which makes a
    // line that seems to be going somewhere without being a tune.
    private fun singChord() {
        for (voice in padVoices) voice.release()
        for (voice in altoVoices) voice.release()
        padVoices.clear()
        altoVoices.clear()
        val notes = chordNotes(currentChord)
        val root = rootOf(currentChord)
        sing(placeInWindow(root, 43), pan = 0.15f, level = 0.028f)
        sing(placeInWindow(notes[1], 52), pan = -0.45f, level = 0.024f)
        sing(placeInWindow(notes[0], 57), pan = 0.45f, level = 0.022f, into = altoVoices)
        sing(placeInWindow(upperNotes().last(), 62), pan = -0.2f, level = 0.018f)
        topNote = (67..79).filter { note -> note != topNote && ((note % 12) == root || (note % 12) == notes[1] || (note % 12) == notes[0]) }
            .minByOrNull { abs(it - topNote) * 4 + random.nextInt(8) } ?: topNote
        sing(topNote, pan = 0.1f, level = 0.016f)
    }

    // Each part is two small groups a little apart, one on each side.
    private fun sing(note: Int, pan: Float, level: Float, attackSeconds: Float = 3f, into: ArrayList<Voice> = padVoices) {
        for (side in -1..1 step 2) {
            val singers = Singers(note, attackSeconds * random.between(0.85f, 1.15f))
            add(singers, pan = pan + side * 0.35f, level = level, start = random.nextInt((sr * 0.12f).toInt()), send = 0.85f)
            into.add(singers)
        }
    }

    // On the fifth chord one part hangs on to a note that does not quite belong, then gives way by a step. Few
    // things in music move people more than that small release.
    private fun choirStep(stepInBar: Int) {
        if (stepInBar != 0 || bar % 2 != 0 || currentChord != 4) return
        for (voice in altoVoices) voice.release()
        altoVoices.clear()
        sing(placeInWindow((keyRoot + 11) % 12, 57), pan = 0.45f, level = 0.024f, attackSeconds = 1.1f, into = altoVoices)
    }

    // The two notes that color a chord. A minor chord skips its ninth, which would grate against its third.
    private fun upperNotes(): List<Int> {
        val notes = chordNotes(currentChord)
        return listOf(notes[0], if (currentChord == 0 || currentChord == 3 || currentChord == 4) notes[3] else notes[2])
    }

    // Now and then a few high notes fall like sparks, and the hall turns them into light.
    private fun lightsStep(stepInBar: Int) {
        if (stepInBar % 8 != 4 || random.nextFloat() > 0.45f) return
        var index = random.nextInt(melodyNotes.size / 2, melodyNotes.size)
        var start = 0
        repeat(2 + random.nextInt(3)) { n ->
            add(Bell(midiToHz(melodyNotes[index.coerceAtLeast(0)]), 0.6f - n * 0.1f, decaySeconds = 2.2f), pan = jitter(0.8f),
                level = 0.03f, start = start, send = 1f, echo = 0.6f)
            index -= 1 + random.nextInt(2)
            start += (sr * random.between(0.16f, 0.42f)).toInt()
        }
    }

    // A low bowl every other bar, and lighter ones in between, never on a beat the ear could count.
    private fun bowlsStep(stepInBar: Int) {
        if (stepInBar != 0) return
        val low = bar % 2 == 1
        if (!low && random.nextFloat() < 0.4f) return
        val note = if (low) bowlNotes[random.nextInt(2)] else bowlNotes[2 + random.nextInt(bowlNotes.size - 2)]
        val start = (sr * random.between(0f, if (bar == 1) 0.1f else 1.6f)).toInt()
        add(Bowl(midiToHz(note), random.between(0.7f, 1f)), pan = if (low) jitter(0.2f) else jitter(0.7f),
            level = if (low) 0.15f else 0.09f, start = start, send = 0.45f)
        // Sometimes a bowl is not struck but rubbed round its rim, until it slowly starts to sing.
        if (low && bar > 1 && random.nextFloat() < 0.35f) {
            add(Bowl(midiToHz(bowlNotes[random.nextInt(1, 3)]), 0.7f, rubbed = true), pan = jitter(0.5f), level = 0.07f, send = 0.7f)
        }
    }

    private fun jazzStep(stepInBar: Int) {
        val swing = swingDelay(stepInBar)
        if (drumsOn) {
            // The ride cymbal's ding, ding a ding.
            if (stepInBar % 4 == 0 || (hatsOn && (stepInBar == 6 || stepInBar == 14))) {
                val strong = stepInBar == 4 || stepInBar == 12
                add(Ride(if (strong) 0.9f else 0.6f + jitter(0.05f)), pan = 0.35f, level = 0.035f,
                    start = swing + humanize(), send = 0.2f)
            }
            // Brushes tap the snare on two and four, as a foot closes the hi hat.
            if (stepInBar == 4 || stepInBar == 12) {
                add(Brush(0.6f + jitter(0.1f)), pan = -0.15f, level = 0.12f, start = humanize(), send = 0.25f)
                add(Shaker(0.6f), pan = -0.3f, level = 0.03f, start = humanize())
            }
            if (stepInBar == 0 || stepInBar == 8) add(Kick(0.16f), pan = 0f, level = 1f, start = humanize())
        }
        if (stepInBar % 4 == 0) walkBass(stepInBar / 4)
        if (stepInBar in compSteps) {
            playKeys(velocity = if (stepInBar == compSteps[0]) 0.7f else 0.55f + jitter(0.05f), start = swing)
        }
    }

    // One note a beat: the chord's root, a note from the chord, a step of the scale, then a note a half step
    // from the next chord's root that leads straight into it.
    private fun walkBass(beat: Int) {
        val nextRoot = rootOf(loop[chordIndex])
        val note = when (beat) {
            0 -> {
                val root = closest(rootOf(currentChord), bassNote)
                walkTarget = towardMiddle(closest(nextRoot, root))
                root
            }
            1 -> {
                val third = (keyRoot + MAJOR[(currentChord + 2) % 7]) % 12
                val fifth = (keyRoot + MAJOR[(currentChord + 4) % 7]) % 12
                val middle = (bassNote + walkTarget) / 2
                val picked = if (random.nextBoolean()) third else fifth
                val other = if (picked == third) fifth else third
                // Never the next root yet, so arriving on it still feels new, and no leap wider than a fifth.
                val pickedNote = closest(picked, middle)
                if (picked == nextRoot || abs(pickedNote - bassNote) > 7) closest(other, middle) else pickedNote
            }
            2 -> {
                val up = walkTarget > bassNote
                val step = scaleStep(bassNote, up)
                if (step == walkTarget) scaleStep(bassNote, !up) else step
            }
            else -> {
                val approach = if (bassNote < walkTarget) walkTarget - 1 else walkTarget + 1
                if (approach == bassNote) 2 * walkTarget - approach else approach
            }
        }
        bassNote = note
        bass?.release()
        val voice = Bass(midiToHz(note), (if (beat == 0) 0.85f else 0.72f) + jitter(0.05f))
        add(voice, pan = 0f, level = 0.24f, start = humanize())
        bass = voice
    }

    // Keeps the line from wandering off the top or bottom of the bass.
    private fun towardMiddle(note: Int) = when {
        note > WALK_HIGH - 4 -> note - 12
        note < WALK_LOW + 4 -> note + 12
        else -> note
    }

    /** The note of [pitchClass] nearest [near], kept where a bass walks. */
    private fun closest(pitchClass: Int, near: Int): Int {
        var note = near + (((pitchClass - near) % 12 + 18) % 12 - 6)
        while (note < WALK_LOW) note += 12
        while (note > WALK_HIGH) note -= 12
        return note
    }

    private fun scaleStep(from: Int, up: Boolean): Int {
        var note = from
        do {
            note += if (up) 1 else -1
        } while (((note - keyRoot) % 12 + 12) % 12 !in MAJOR)
        return note.coerceIn(WALK_LOW, WALK_HIGH)
    }

    // Off beats land late: a lazy lilt for lo-fi, and the long, short feel of swing for jazz.
    private fun swingDelay(stepInBar: Int): Int {
        if (stepInBar % 4 != 2) return 0
        return when (style) {
            FocusBeatsStyle.SOFT_BEATS -> (samplesPerStep * 2 * SWING).toInt()
            FocusBeatsStyle.JAZZ -> (samplesPerStep * JAZZ_SWING).toInt()
            else -> 0
        }
    }

    private fun calmDriftStep(stepInBar: Int) {
        // A soft low note every other bar keeps a slow sense of time without any drums.
        if (stepInBar == 0 && bar % 2 == 1 && random.nextFloat() < 0.4f) {
            add(Bell(midiToHz(placeInWindow(rootOf(currentChord), 48)), 0.5f, decaySeconds = 3.5f),
                pan = jitter(0.3f), level = 0.08f, send = 0.6f)
        }
    }

    private fun playMotif() {
        if (!hasMusic) return
        val index = step % MOTIF_STEPS
        val note = motif[index]
        if (note < 0) return
        val freq = midiToHz(melodyNotes[note])
        if (style == FocusBeatsStyle.SOFT_PIANO) {
            val piano = Piano(freq, motifVelocity[index])
            add(piano, pan = jitter(0.2f), level = 0.23f, start = humanize(), send = 0.35f)
            keyVoices.add(piano)
            return
        }
        if (style == FocusBeatsStyle.GUITAR) {
            val string = GuitarString(freq, motifVelocity[index])
            add(string, pan = jitter(0.2f), level = GUITAR_LEVEL, start = humanize(), send = 0.3f)
            keyVoices.add(string)
            return
        }
        val calm = style == FocusBeatsStyle.CALM_DRIFT
        val jazz = style == FocusBeatsStyle.JAZZ
        val night = style == FocusBeatsStyle.NIGHT_DRIVE
        add(
            // Jazz gets a longer ring, like a vibraphone.
            Bell(freq, motifVelocity[index], decaySeconds = if (calm) 2.6f else if (jazz || night) 1.8f else 1.3f),
            pan = jitter(0.45f),
            level = if (calm) 0.07f else if (jazz) 0.065f else 0.075f,
            start = swingDelay(step % STEPS_PER_BAR) + humanize(),
            send = if (calm) 0.55f else 0.3f,
            echo = if (calm) 0.35f else if (jazz) 0.1f else if (night) 0.3f else 0.18f
        )
    }

    private fun newMotif(density: Float) {
        motif = IntArray(MOTIF_STEPS) { -1 }
        motifVelocity = FloatArray(MOTIF_STEPS)
        if (density <= 0f) return
        var index = (melodyCenter + random.nextInt(-2, 3)).coerceIn(2, melodyNotes.size - 3)
        melodyCenter = index
        // Notes fall on eighth notes, and lean toward the strong beats.
        val answers = random.nextFloat() < 0.7f
        for (s in 0 until (if (answers) STEPS_PER_BAR else MOTIF_STEPS) step 2) {
            val strong = s % 8 == 0
            if (random.nextFloat() >= density * if (strong) 1.6f else 0.8f) continue
            index = (index + MELODY_MOVES[random.nextInt(MELODY_MOVES.size)]).coerceIn(0, melodyNotes.size - 1)
            motif[s] = index
            motifVelocity[s] = (if (strong) 0.8f else 0.6f) + jitter(0.1f)
        }
        if (answers) answerMotif()
    }

    // The second bar answers the first: the same rhythm a step higher or lower, coming to rest on the home chord.
    private fun answerMotif() {
        val shift = if (random.nextBoolean()) 1 else -1
        var last = -1
        for (s in 0 until STEPS_PER_BAR) {
            if (motif[s] < 0) continue
            last = s + STEPS_PER_BAR
            motif[last] = (motif[s] + shift).coerceIn(0, melodyNotes.size - 1)
            motifVelocity[last] = motifVelocity[s] * 0.9f
        }
        if (last < 0) return
        motif[last] = melodyNotes.indices.filter { (melodyNotes[it] - keyRoot + 120) % 12 in HOME_CHORD }
            .minByOrNull { abs(it - motif[last]) } ?: motif[last]
    }

    private fun varyMotif() {
        for (s in motif.indices) {
            if (motif[s] >= 0 && random.nextFloat() < 0.2f) {
                motif[s] = (motif[s] + if (random.nextBoolean()) 1 else -1).coerceIn(0, melodyNotes.size - 1)
            }
        }
    }

    private fun playKeys(velocity: Float, start: Int = 0) {
        for (voice in keyVoices) voice.release()
        keyVoices.clear()
        // No root: the bass plays it. Close voicings in one octave move only a step or two between chords.
        val notes = chordNotes(currentChord).map { placeInWindow(it, 55) }.sorted()
        for ((n, midi) in notes.withIndex()) {
            val keys = Keys(midiToHz(midi), velocity * (0.9f + random.nextFloat() * 0.1f))
            // Rolled from the bottom like a relaxed hand.
            add(keys, pan = -0.3f + n * 0.2f, level = 0.13f, start = start + (n * sr * 0.018f).toInt() + humanize(),
                send = 0.3f, pulsed = true)
            keyVoices.add(keys)
        }
    }

    private fun playPad(
        level: Float = 0.068f,
        attackSeconds: Float = 3f,
        releaseSeconds: Float = 3.5f,
        shimmer: Boolean = true,
        reverb: Float = 0.5f,
        openness: Float = 0.35f,
        notes: List<Int> = chordNotes(currentChord).map { placeInWindow(it, 57) }.sorted()
    ) {
        for (voice in padVoices) voice.release()
        padVoices.clear()
        for ((n, midi) in notes.withIndex()) {
            val pad = Pad(midiToHz(midi), attackSeconds, releaseSeconds, openness)
            add(pad, pan = -0.4f + n * 0.27f, level = level, send = reverb, pulsed = true)
            padVoices.add(pad)
        }
        if (!shimmer) return
        // The fifth an octave up, very quiet, adds air.
        val shimmer = Pad(midiToHz(placeInWindow((rootOf(currentChord) + 7) % 12, 72)), attackSeconds = 5f, releaseSeconds = 4f)
        add(shimmer, pan = 0.2f, level = 0.02f, send = 0.7f, pulsed = true)
        padVoices.add(shimmer)
    }

    private fun startDrone(level: Float) {
        val root = placeInWindow(keyRoot, 36)
        add(Pad(midiToHz(root), attackSeconds = 6f, releaseSeconds = 4f), pan = 0f, level = level, send = 0.2f)
        add(Pad(midiToHz(root + 7), attackSeconds = 8f, releaseSeconds = 4f), pan = 0f, level = level * 0.45f, send = 0.3f)
    }

    private fun playBass(pitchClass: Int, velocity: Float, start: Int = 0) {
        bass?.release()
        val voice = Bass(midiToHz(placeInWindow(pitchClass % 12, 36)), velocity)
        add(voice, pan = 0f, level = 0.24f, start = start)
        bass = voice
    }

    private fun add(
        voice: Voice,
        pan: Float,
        level: Float,
        start: Int = 0,
        send: Float = 0f,
        echo: Float = 0f,
        pulsed: Boolean = false
    ) {
        if (voices.size >= MAX_VOICES) return
        val angle = (pan.coerceIn(-1f, 1f) + 1f) * (PI.toFloat() / 4f)
        voice.left = cos(angle) * level
        voice.right = sin(angle) * level
        voice.sendL = voice.left * send
        voice.sendR = voice.right * send
        voice.echo = echo * level
        voice.pulsed = pulsed
        voice.startIn = start.coerceAtLeast(0)
        voices.add(voice)
    }

    private fun purgeFinished() {
        keyVoices.removeAll { it.done }
        padVoices.removeAll { it.done }
        if (bass?.done == true) bass = null
    }

    // The chord's notes above its root, by scale degree, 0 for the home chord. The bass plays the root.
    // The fifth chord is played suspended, which keeps its pull home without the tension of a dominant
    // seventh. The third chord skips its ninth, which would clash with its root.
    private fun chordNotes(degree: Int): List<Int> {
        val steps = when {
            // Jazz plays the fifth chord as a full dominant: its third, seventh, ninth and thirteenth.
            degree == 4 && style == FocusBeatsStyle.JAZZ -> intArrayOf(2, 6, 8, 12)
            degree == 4 -> intArrayOf(3, 4, 6, 8)
            degree == 2 -> intArrayOf(2, 4, 6, 7)
            else -> intArrayOf(2, 4, 6, 8)
        }
        return steps.map { (keyRoot + MAJOR[(degree + it) % 7]) % 12 }
    }

    private fun rootOf(degree: Int) = (keyRoot + MAJOR[degree % 7]) % 12

    private fun newLoop(from: Int, startOnHome: Boolean): IntArray {
        // Night drive plays the well known loops of its kind, which all start on its sad home chord.
        if (style == FocusBeatsStyle.NIGHT_DRIVE) return NIGHT_LOOPS[random.nextInt(NIGHT_LOOPS.size)]
        if (style == FocusBeatsStyle.CHOIR) return CHOIR_LOOPS[random.nextInt(CHOIR_LOOPS.size)]
        val chords = IntArray(LOOP_LENGTH)
        var chord = if (startOnHome) 0 else nextChord(from)
        for (n in 0 until LOOP_LENGTH) {
            chords[n] = chord
            chord = nextChord(chord)
        }
        return chords
    }

    private fun nextChord(from: Int) = weightedIndex(
        when (style) {
            FocusBeatsStyle.JAZZ -> JAZZ_CHORD_MOVES
            FocusBeatsStyle.DEEP_SPACE, FocusBeatsStyle.UNDERWATER, FocusBeatsStyle.NORTHERN_LIGHTS -> DRIFT_CHORD_MOVES
            else -> CHORD_MOVES
        }[from]
    )

    private fun weightedIndex(weights: FloatArray): Int {
        var pick = random.nextFloat() * weights.sum()
        for (i in weights.indices) {
            pick -= weights[i]
            if (pick <= 0f) return i
        }
        return weights.size - 1
    }

    private fun buildMelodyNotes(): IntArray =
        (67..86).filter { ((it - keyRoot) % 12 + 12) % 12 in PENTATONIC }.toIntArray()

    private fun humanize() = random.nextInt((sr * 0.008f).toInt() + 1)

    private fun jitter(amount: Float) = (random.nextFloat() * 2f - 1f) * amount

    private fun decayPerSample(seconds: Float) = exp(-1f / (seconds * sr))

    private fun brown(previous: Float, white: Float) = ((previous + 0.02f * white) / 1.02f)

    private abstract class Voice {
        var left = 0f
        var right = 0f
        var sendL = 0f
        var sendR = 0f
        var echo = 0f
        var pulsed = false
        var startIn = 0
        var done = false

        fun next(): Float {
            if (startIn > 0) {
                startIn--
                return 0f
            }
            return sample()
        }

        protected abstract fun sample(): Float

        /** Lets the note fade out soon, to make room for the next chord. */
        open fun release() {}
    }

    /** An electric piano: a sine bent by a second sine, bright as it is struck and mellow as it rings. */
    private inner class Keys(freq: Float, private val velocity: Float) : Voice() {
        private val inc = freq / sr
        private var carrier = 0f
        private var modulator = 0f
        private var bend = 0.22f * velocity
        private val bendDecay = decayPerSample(0.3f)
        private var env = 0f
        private val attack = 1f / (0.008f * sr)
        private var attacking = true
        private var decay = decayPerSample(2.4f)

        override fun release() {
            decay = decayPerSample(0.5f)
        }

        override fun sample(): Float {
            if (attacking) {
                env += attack
                if (env >= 1f) {
                    env = 1f
                    attacking = false
                }
            } else {
                env *= decay
                if (env < DONE_LEVEL) done = true
            }
            bend *= bendDecay
            carrier += inc * wobble
            if (carrier >= 1f) carrier -= 1f
            modulator += inc * wobble
            if (modulator >= 1f) modulator -= 1f
            val wobble = Wave.sin(modulator) * (bend + 0.025f)
            return Wave.sin(carrier + wobble) * env * velocity
        }
    }

    /**
     * A slow, soft chord tone, like a few strings playing one note: three slightly detuned copies that drift
     * against each other, and a tone that slowly opens and closes. [openness] is how bright it gets, up to 1.
     */
    private inner class Pad(freq: Float, attackSeconds: Float, releaseSeconds: Float, private val openness: Float = 0.35f) : Voice() {
        private val incA = freq * 1.0016f / sr
        private val incB = freq / sr
        private val incC = freq * 0.9983f / sr
        private var phaseA = random.nextFloat()
        private var phaseB = random.nextFloat()
        private var phaseC = random.nextFloat()
        private var openPhase = random.nextFloat()
        private val openInc = random.between(0.05f, 0.11f) / sr
        private var env = 0f
        private val attack = 1f / (attackSeconds * sr)
        private val releaseDecay = decayPerSample(releaseSeconds / 3f)
        private var releasing = false

        override fun release() {
            releasing = true
        }

        override fun sample(): Float {
            if (releasing) {
                env *= releaseDecay
                if (env < DONE_LEVEL) done = true
            } else if (env < 1f) {
                env = (env + attack).coerceAtMost(1f)
            }
            phaseA += incA
            if (phaseA >= 1f) phaseA -= 1f
            phaseB += incB
            if (phaseB >= 1f) phaseB -= 1f
            phaseC += incC
            if (phaseC >= 1f) phaseC -= 1f
            openPhase += openInc
            if (openPhase >= 1f) openPhase -= 1f
            val open = openness * env * (0.6f + 0.4f * Wave.sin(openPhase))
            return (Tone.pad(phaseA, open) + Tone.pad(phaseB, open) + Tone.pad(phaseC, open)) * 0.42f * env
        }
    }

    /**
     * A few people singing one note without words. A voice is a buzz shaped by the mouth, so each note is made
     * twice, once shaped as ooh and once as aah, and blends between them. No two sing at quite the same pitch or
     * waver at the same time, which is what turns voices into a choir.
     */
    private inner class Singers(note: Int, attackSeconds: Float) : Voice() {
        private val ooh = vowel(note, aah = false)
        private val aah = vowel(note, aah = true)
        private val inc = midiToHz(note) / sr
        private var phaseA = random.nextFloat()
        private var phaseB = random.nextFloat()
        private val tuneA = 1f + random.around(0.0022f)
        private val tuneB = 1f + random.around(0.0022f)
        private var waverA = random.nextFloat()
        private var waverB = random.nextFloat()
        private val waverStepA = random.between(4.4f, 5.6f) * WAVER_EVERY / sr
        private val waverStepB = random.between(4.4f, 5.6f) * WAVER_EVERY / sr
        private var incA = inc * tuneA
        private var incB = inc * tuneB
        private var untilWaver = 0
        // Each note starts straight and only begins to waver once it has settled.
        private var waver = 0f
        private var rise = 0f
        private val riseStep = 1f / (attackSeconds * sr)
        private var level = 1f
        private val settle = decayPerSample(16f)
        private val letGo = decayPerSample(0.9f)
        private var releasing = false

        override fun release() {
            releasing = true
        }

        override fun sample(): Float {
            if (rise < 1f && !releasing) rise = (rise + riseStep).coerceAtMost(1f)
            level *= if (releasing) letGo else if (rise >= 1f) settle else 1f
            if (level < DONE_LEVEL) done = true
            if (--untilWaver <= 0) {
                untilWaver = WAVER_EVERY
                waver += (0.0032f - waver) * 0.0007f
                waverA += waverStepA
                if (waverA >= 1f) waverA -= 1f
                waverB += waverStepB
                if (waverB >= 1f) waverB -= 1f
                incA = inc * tuneA * (1f + waver * Wave.sin(waverA))
                incB = inc * tuneB * (1f + waver * Wave.sin(waverB))
            }
            phaseA += incA
            if (phaseA >= 1f) phaseA -= 1f
            phaseB += incB
            if (phaseB >= 1f) phaseB -= 1f
            val open = mouth
            val a = Tone.read(ooh, phaseA) * (1f - open) + Tone.read(aah, phaseA) * open
            val b = Tone.read(ooh, phaseB) * (1f - open) + Tone.read(aah, phaseB) * open
            return (a + b) * rise * rise * (3f - 2f * rise) * level
        }
    }

    /** One wave of a sung vowel at the pitch of [note]. Made once for each note and then kept. */
    private fun vowel(note: Int, aah: Boolean): FloatArray = vowels.getOrPut(note * 2 + if (aah) 1 else 0) {
        val freq = midiToHz(note)
        val peaks = if (aah) AAH else OOH
        // Women and children have shorter throats, so their vowels sit higher.
        val throat = if (note < 60) 1f else 1.14f
        Tone.wave((9000f / freq).toInt().coerceIn(1, 40)) { n ->
            val hz = freq * n
            var shape = 0.004f
            for (p in peaks.indices step 3) {
                val off = (hz - peaks[p] * throat) / peaks[p + 1]
                shape += peaks[p + 2] / (1f + off * off)
            }
            shape / n.toFloat().pow(0.7f)
        }
    }

    /**
     * A singing bowl. Its tones are far apart and do not line up like a string's, and each is really two that
     * are a hair apart, so the sound slowly throbs as it rings. [rubbed] bowls swell up instead of being struck.
     */
    private inner class Bowl(freq: Float, private val velocity: Float, rubbed: Boolean = false) : Voice() {
        private val parts = if (rubbed) 2 else BOWL_PARTS.size
        private val incs = FloatArray(parts * 2)
        private val phases = FloatArray(parts * 2) { random.nextFloat() }
        private val levels = FloatArray(parts)
        private val decays = FloatArray(parts)
        private var alive = parts
        private var rise = 0f
        private val riseStep = 1f / ((if (rubbed) 6f else 0.007f) * sr)
        private var tap = if (rubbed) 0f else 0.5f * velocity
        private val tapDecay = decayPerSample(0.012f)
        private var tapTone = 0f

        init {
            // Bigger bowls ring longer.
            val ring = (150f / freq).pow(0.5f).coerceIn(0.5f, 1.2f)
            for (n in 0 until parts) {
                val throb = random.between(0.35f, 0.8f) * (1f + n * 0.6f)
                incs[n * 2] = (freq * BOWL_PARTS[n] - throb / 2f) / sr
                incs[n * 2 + 1] = (freq * BOWL_PARTS[n] + throb / 2f) / sr
                levels[n] = BOWL_LEVELS[n] * velocity.pow(1f + n * 0.5f)
                decays[n] = decayPerSample(BOWL_RINGS[n] * ring)
            }
        }

        override fun sample(): Float {
            if (rise < 1f) rise = (rise + riseStep).coerceAtMost(1f)
            var out = 0f
            for (n in 0 until alive) {
                val a = n * 2
                phases[a] += incs[a]
                if (phases[a] >= 1f) phases[a] -= 1f
                phases[a + 1] += incs[a + 1]
                if (phases[a + 1] >= 1f) phases[a + 1] -= 1f
                if (rise >= 1f) levels[n] *= decays[n]
                out += (Wave.sin(phases[a]) + 0.7f * Wave.sin(phases[a + 1])) * levels[n]
            }
            // The highest tones die first. Once one is gone it no longer needs any work.
            if (levels[alive - 1] < DONE_LEVEL) {
                if (alive == 1) done = true else alive--
            }
            out *= rise * rise
            if (tap > DONE_LEVEL) {
                tap *= tapDecay
                tapTone += (noise.white() - tapTone) * 0.08f
                out += tapTone * tap
            }
            return out
        }
    }

    /** A soft mallet note, like a kalimba or a felted piano. */
    private inner class Bell(freq: Float, private val velocity: Float, decaySeconds: Float) : Voice() {
        private val inc = freq / sr
        private var phase = 0f
        private var env = 0f
        private var upper = 0.22f
        private val attack = 1f / (0.005f * sr)
        private var attacking = true
        private val decay = decayPerSample(decaySeconds)
        private val upperDecay = decayPerSample(0.18f)

        override fun sample(): Float {
            if (attacking) {
                env += attack
                if (env >= 1f) {
                    env = 1f
                    attacking = false
                }
            } else {
                env *= decay
                if (env < DONE_LEVEL) done = true
            }
            upper *= upperDecay
            phase += inc
            if (phase >= 1f) phase -= 1f
            return (Wave.sin(phase) + upper * Wave.sin(phase * 4f)) * env * velocity
        }
    }

    /** A round low note. A little of the octave above lets small phone speakers hint at it. */
    private inner class Bass(freq: Float, private val velocity: Float) : Voice() {
        private val inc = freq / sr
        private var phase = 0f
        private var env = 0f
        private val attack = 1f / (0.02f * sr)
        private var attacking = true
        private var decay = decayPerSample(1.6f)

        override fun release() {
            decay = decayPerSample(0.06f)
            attacking = false
        }

        override fun sample(): Float {
            if (attacking) {
                env += attack
                if (env >= 1f) {
                    env = 1f
                    attacking = false
                }
            } else {
                env *= decay
                if (env < DONE_LEVEL) done = true
            }
            phase += inc
            if (phase >= 1f) phase -= 1f
            return (Wave.sin(phase) + 0.3f * Wave.sin(phase * 2f)) * env * velocity
        }
    }

    /** A soft, round kick: a low sine that drops in pitch, with no click on top. */
    private inner class Kick(private val velocity: Float) : Voice() {
        private var phase = 0f
        private var sweep = 1f
        private val sweepDecay = decayPerSample(0.03f)
        private var env = 0f
        private val attack = 1f / (0.003f * sr)
        private var attacking = true
        private val decay = decayPerSample(0.16f)

        override fun sample(): Float {
            if (attacking) {
                env += attack
                if (env >= 1f) {
                    env = 1f
                    attacking = false
                }
            } else {
                env *= decay
                if (env < DONE_LEVEL) done = true
            }
            sweep *= sweepDecay
            phase += (48f + 70f * sweep) / sr
            if (phase >= 1f) phase -= 1f
            return Wave.sin(phase) * env * velocity
        }
    }

    /** A brushed snare: a short, dull burst of noise. */
    private inner class Brush(private val velocity: Float) : Voice() {
        private val source = Noise(random.nextInt())
        private var low = 0f
        private var lower = 0f
        private var env = 1f
        private val decay = decayPerSample(0.08f)

        override fun sample(): Float {
            env *= decay
            if (env < DONE_LEVEL) done = true
            val white = source.white()
            low += (white - low) * 0.35f
            lower += (white - lower) * 0.04f
            return (low - lower) * env * velocity
        }
    }

    /** A quiet shaker on the eighth notes. Rounded off on top so it never hisses. */
    private inner class Shaker(private val velocity: Float) : Voice() {
        private val source = Noise(random.nextInt())
        private var low = 0f
        private var smooth = 0f
        private var env = 0f
        private val attack = 1f / (0.004f * sr)
        private var attacking = true
        private val decay = decayPerSample(0.03f)

        override fun sample(): Float {
            if (attacking) {
                env += attack
                if (env >= 1f) {
                    env = 1f
                    attacking = false
                }
            } else {
                env *= decay
                if (env < DONE_LEVEL) done = true
            }
            val white = source.white()
            low += (white - low) * 0.2f
            smooth += ((white - low) - smooth) * 0.5f
            return smooth * env * velocity
        }
    }

    /**
     * A soft piano note: a few overtones that fade faster the higher they are, so it starts clear and rings
     * out warm, like a felt piano. A second string tuned a hair apart makes the lowest tone shimmer a little.
     */
    private inner class Piano(freq: Float, velocity: Float) : Voice() {
        private val incs = FloatArray(PIANO_PARTS.size) { n ->
            val k = n + 1
            freq * k * (1f + PIANO_STRETCH * k * k) / sr
        }
        private val phases = FloatArray(PIANO_PARTS.size)
        // Soft notes are darker, as on a real piano.
        private val levels = FloatArray(PIANO_PARTS.size) { n -> PIANO_PARTS[n] * velocity * velocity.pow(n * 0.7f) }
        private val decays: FloatArray
        private val secondInc = freq * 1.0008f / sr
        private var secondPhase = 0.3f
        private var env = 0f
        private val attack = 1f / (0.004f * sr)
        private var attacking = true
        private var damper = 1f
        private var damperDecay = 1f
        // The soft thud of felt on the string. It is quiet, but it is what puts the piano in the room.
        private var thud = 0.3f * velocity
        private val thudDecay = decayPerSample(0.018f)
        private var thudTone = 0f

        init {
            // Low notes ring longer.
            val ring = (3.2f * (220f / freq).pow(0.4f)).coerceIn(1.2f, 5f)
            decays = FloatArray(PIANO_PARTS.size) { n -> decayPerSample(ring / (1f + n * 1.2f)) }
        }

        override fun release() {
            damperDecay = decayPerSample(0.25f)
        }

        override fun sample(): Float {
            if (attacking) {
                env += attack
                if (env >= 1f) {
                    env = 1f
                    attacking = false
                }
            }
            damper *= damperDecay
            var out = 0f
            for (n in phases.indices) {
                phases[n] += incs[n]
                if (phases[n] >= 1f) phases[n] -= 1f
                levels[n] *= decays[n]
                out += Wave.sin(phases[n]) * levels[n]
            }
            secondPhase += secondInc
            if (secondPhase >= 1f) secondPhase -= 1f
            out += Wave.sin(secondPhase) * levels[0] * 0.6f
            if (thud > DONE_LEVEL) {
                thud *= thudDecay
                thudTone += (noise.white() - thudTone) * 0.07f
                out += thudTone * thud
            }
            val level = env * damper
            if (!attacking && levels[0] * level < DONE_LEVEL) done = true
            return out * level
        }
    }

    /** A short, round pluck with a hollow, woody tone, like a soft marimba. */
    private inner class Pluck(freq: Float, private val velocity: Float) : Voice() {
        private val inc = freq / sr
        private var carrier = 0f
        private var modulator = 0f
        private var bend = 0.3f * velocity
        private val bendDecay = decayPerSample(0.08f)
        private var env = 0f
        private val attack = 1f / (0.004f * sr)
        private var attacking = true
        private val decay = decayPerSample(0.35f)

        override fun sample(): Float {
            if (attacking) {
                env += attack
                if (env >= 1f) {
                    env = 1f
                    attacking = false
                }
            } else {
                env *= decay
                if (env < DONE_LEVEL) done = true
            }
            bend *= bendDecay
            carrier += inc
            if (carrier >= 1f) carrier -= 1f
            // A modulator at twice the pitch gives only odd overtones, the hollow sound of wood.
            modulator += inc * 2f
            if (modulator >= 1f) modulator -= 1f
            return Wave.sin(carrier + Wave.sin(modulator) * (bend + 0.04f)) * env * velocity
        }
    }

    /** A ride cymbal struck lightly: a few clashing high tones over a short hiss. */
    private inner class Ride(private val velocity: Float) : Voice() {
        private val source = Noise(random.nextInt())
        private val incs = FloatArray(RIDE_PARTS.size) { RIDE_HZ * RIDE_PARTS[it] / sr }
        private val phases = FloatArray(RIDE_PARTS.size)
        private var low = 0f
        private var env = 1f
        private val decay = decayPerSample(0.45f)
        private var tick = 1f
        private val tickDecay = decayPerSample(0.03f)

        override fun sample(): Float {
            env *= decay
            // The tail is far below everything else long before it ends, so it stops early.
            if (env < RIDE_DONE_LEVEL) done = true
            tick *= tickDecay
            var tones = 0f
            for (n in phases.indices) {
                phases[n] += incs[n]
                if (phases[n] >= 1f) phases[n] -= 1f
                tones += Wave.sin(phases[n])
            }
            val white = source.white()
            low += (white - low) * 0.45f
            return (tones * 0.15f + (white - low) * (0.3f + tick)) * env * velocity
        }
    }

    /** A short synth bass, buzzy as it starts and round as it fades, like the pulsing bass of eighties synth music. */
    private inner class PulseBass(freq: Float, private val velocity: Float) : Voice() {
        private val inc = freq / sr
        private var phase = 0f
        private var buzz = 0.22f * velocity
        private val buzzDecay = decayPerSample(0.08f)
        private var env = 0f
        private val attack = 1f / (0.004f * sr)
        private var attacking = true
        private var decay = decayPerSample(0.3f)

        override fun release() {
            decay = decayPerSample(0.03f)
            attacking = false
        }

        override fun sample(): Float {
            if (attacking) {
                env += attack
                if (env >= 1f) {
                    env = 1f
                    attacking = false
                }
            } else {
                env *= decay
                if (env < DONE_LEVEL) done = true
            }
            buzz *= buzzDecay
            phase += inc
            if (phase >= 1f) phase -= 1f
            // A sine bent by itself gains every overtone, like a saw wave, and loses them as the bend fades.
            return Wave.sin(phase + Wave.sin(phase) * (buzz + 0.04f)) * env * velocity
        }
    }

    /**
     * A plucked string. A short burst of noise runs round a loop as long as one wave of the note, losing a
     * little of its top each time, so it rings out bright and then mellow like a real string. The burst is
     * soft and dark, like a fingertip rather than a pick.
     */
    private inner class GuitarString(private val freq: Float, velocity: Float) : Voice() {
        private val buffer: FloatArray
        private var index = 0
        // A filter that adds a fraction of a sample to the loop, so high notes stay in tune.
        private val tuning: Float
        private var tuneIn = 0f
        private var tuneOut = 0f
        private var previous = 0f
        private var feedback: Float
        private var peak = velocity
        private val peakDecay = decayPerSample(0.05f)

        init {
            // The averaging in the loop adds half a sample, and the tuning filter the rest.
            val period = sr / freq - 0.5f
            var length = period.toInt()
            var fraction = period - length
            if (fraction < 0.1f) {
                length -= 1
                fraction += 1f
            }
            tuning = (1f - fraction) / (1f + fraction)
            buffer = FloatArray(length.coerceAtLeast(2))
            // Low strings ring longer than high ones.
            val ring = (1.6f * (110f / freq).pow(0.3f)).coerceIn(0.5f, 2.5f)
            feedback = exp(-1f / (ring * freq))
            val source = Noise(random.nextInt())
            val brightness = 0.25f + 0.35f * velocity
            var smooth = 0f
            for (n in buffer.indices) {
                smooth += (source.white() - smooth) * brightness
                buffer[n] = smooth
            }
            val mean = buffer.average().toFloat()
            var max = 0f
            for (n in buffer.indices) {
                buffer[n] -= mean
                max = maxOf(max, abs(buffer[n]))
            }
            val scale = if (max > 0f) velocity / max else 0f
            for (n in buffer.indices) buffer[n] *= scale
        }

        override fun release() {
            // A finger rests on the string and stops it within a moment.
            feedback = exp(-1f / (0.08f * freq))
        }

        override fun sample(): Float {
            val out = buffer[index]
            val smoothed = 0.5f * (out + previous)
            previous = out
            val tuned = tuning * smoothed + tuneIn - tuning * tuneOut
            tuneIn = smoothed
            tuneOut = tuned
            buffer[index] = tuned * feedback
            if (++index >= buffer.size) index = 0
            peak = maxOf(abs(out), peak * peakDecay)
            if (peak < DONE_LEVEL) done = true
            return out
        }
    }

    private class PingPong(delayL: Int, delayR: Int, private val feedback: Float) {
        private val bufferL = FloatArray(delayL.coerceAtLeast(1))
        private val bufferR = FloatArray(delayR.coerceAtLeast(1))
        private var indexL = 0
        private var indexR = 0
        private var tone = 0f
        var outL = 0f
        var outR = 0f

        fun process(input: Float) {
            outL = bufferL[indexL]
            outR = bufferR[indexR]
            // Each repeat gets darker, like an old tape echo.
            tone += (outR - tone) * 0.35f
            bufferL[indexL] = input + tone * feedback
            bufferR[indexR] = outL * feedback
            if (++indexL >= bufferL.size) indexL = 0
            if (++indexR >= bufferR.size) indexR = 0
        }
    }

    /** Whole waves made ahead of time from their overtones, so a rich tone costs no more to play than a sine. */
    private object Tone {
        private const val SIZE = 1024
        private val dark = wave(3) { n -> floatArrayOf(1f, 0.25f, 0.08f)[n - 1] }
        private val bright = wave(8) { n -> n.toFloat().pow(-1.15f) }

        /** One wave whose overtones, counted from 1, have the loudness [level] gives. All waves come out as loud. */
        fun wave(overtones: Int, level: (Int) -> Float): FloatArray {
            val table = FloatArray(SIZE + 1)
            for (n in 1..overtones) {
                val amount = level(n)
                // Overtones that all start together make a sharp peak, so each starts somewhere else.
                val start = n * n * 0.137f
                for (i in 0 until SIZE) table[i] += amount * Wave.sin(n * i.toFloat() / SIZE + start)
            }
            var power = 0f
            for (i in 0 until SIZE) power += table[i] * table[i]
            val scale = 0.7f / sqrt(power / SIZE)
            for (i in 0 until SIZE) table[i] *= scale
            table[SIZE] = table[0]
            return table
        }

        fun read(table: FloatArray, phase: Float): Float {
            val position = phase * SIZE
            val i = position.toInt().coerceAtMost(SIZE - 1)
            return table[i] + (table[i + 1] - table[i]) * (position - i)
        }

        fun pad(phase: Float, open: Float): Float {
            val position = phase * SIZE
            val i = position.toInt().coerceAtMost(SIZE - 1)
            val fraction = position - i
            val low = dark[i] + (dark[i + 1] - dark[i]) * fraction
            val high = bright[i] + (bright[i + 1] - bright[i]) * fraction
            return low + (high - low) * open
        }
    }

    private companion object {
        const val FADE_IN_SECONDS = 5f
        const val FADE_OUT_SECONDS = 1.5f
        const val QUICK_FADE_IN_SECONDS = 0.8f
        const val QUICK_FADE_OUT_SECONDS = 0.3f
        const val MASTER = 0.9f
        const val MAX_VOICES = 40
        // A note this far below its peak is lost under everything else, so it stops using the processor.
        const val DONE_LEVEL = 0.003f
        const val STEPS_PER_BAR = 16
        const val SECTION_BARS = 8
        const val LOOP_LENGTH = 4
        const val MOTIF_STEPS = 32
        const val SWING = 0.12

        const val PULSE_HZ = 16f
        const val PULSE_DEPTH = 0.3f
        const val PIANO_STRETCH = 0.0002f
        // How late a swung off beat lands, in sixteenths. A full triplet feel would be about 0.67.
        const val JAZZ_SWING = 0.6
        const val WALK_LOW = 38
        const val WALK_HIGH = 55
        const val RIDE_HZ = 3100f
        const val RIDE_DONE_LEVEL = 0.02f
        const val GUITAR_LEVEL = 0.55f
        const val WAVER_EVERY = 24

        // A cymbal's tones do not line up like a note's, which is what makes it sound like metal.
        val RIDE_PARTS = floatArrayOf(1f, 1.34f, 1.79f, 2.21f, 2.67f)

        // Where the jazz piano plays its chords in a bar, in sixteenths. Each section keeps one, so the
        // rhythm settles in.
        val COMP_PATTERNS = arrayOf(
            intArrayOf(0, 6),
            intArrayOf(0, 10),
            intArrayOf(2, 10),
            intArrayOf(4, 12)
        )

        val MUSIC_STYLES = setOf(
            FocusBeatsStyle.SOFT_BEATS,
            FocusBeatsStyle.UPBEAT,
            FocusBeatsStyle.JAZZ,
            FocusBeatsStyle.CALM_DRIFT,
            FocusBeatsStyle.SOFT_PIANO,
            FocusBeatsStyle.NIGHT_DRIVE,
            FocusBeatsStyle.GUITAR,
            FocusBeatsStyle.DEEP_SPACE,
            FocusBeatsStyle.CHOIR,
            FocusBeatsStyle.NORTHERN_LIGHTS,
            FocusBeatsStyle.SINGING_BOWLS,
            FocusBeatsStyle.UNDERWATER
        )

        // How loud each overtone of a piano note starts, from the lowest up.
        val PIANO_PARTS = floatArrayOf(1f, 0.5f, 0.28f, 0.14f, 0.07f)

        // Upbeat's run through the chord, one note per eighth. 0 is the lowest chord tone.
        val ARP_PATTERNS = arrayOf(
            intArrayOf(0, 1, 2, 3, 4, 3, 2, 1),
            intArrayOf(0, 2, 1, 3, 2, 4, 3, 1),
            intArrayOf(0, 2, 4, 2, 1, 3, 4, 3)
        )

        // The piano's left hand on each eighth: 0 is the low root, then the chord from the bottom up.
        // A rest is -1.
        val LEFT_HAND_PATTERNS = arrayOf(
            intArrayOf(0, 1, 2, 3, 4, 3, 2, 1),
            intArrayOf(0, -1, 1, 2, 3, -1, 2, -1)
        )

        // The guitar fingers' note on each eighth, 0 being the lowest chord tone. On the beats the thumb also
        // plays, so a note there is a pinch of two strings at once. A rest is -1.
        val FINGER_PATTERNS = arrayOf(
            intArrayOf(-1, 1, -1, 2, -1, 1, -1, 2),
            intArrayOf(3, 1, -1, 2, -1, 1, 3, 2),
            intArrayOf(-1, 2, -1, 1, -1, 3, -1, 1)
        )

        // Which eighths of night drive's bass jump up an octave.
        val BASS_OCTAVE_PATTERNS = arrayOf(
            BooleanArray(8) { false },
            BooleanArray(8) { it % 2 == 1 },
            BooleanArray(8) { it == 3 || it == 7 }
        )

        val MAJOR = intArrayOf(0, 2, 4, 5, 7, 9, 11)
        val PENTATONIC = setOf(0, 2, 4, 7, 9)
        val HOME_CHORD = setOf(0, 4, 7)
        val KEY_ROOTS = intArrayOf(0, 2, 3, 5, 7, 8, 9)
        val MELODY_MOVES = intArrayOf(-2, -1, -1, 0, 1, 1, 2)

        // Kick steps per bar. Each session keeps one pattern so the groove stays predictable.
        val KICK_PATTERNS = arrayOf(
            BooleanArray(16) { it == 0 || it == 8 },
            BooleanArray(16) { it == 0 || it == 10 },
            BooleanArray(16) { it == 0 || it == 7 || it == 10 }
        )

        // Chords by scale degree: home, second, third, fourth, fifth and sixth. Each row says how likely
        // each chord is to come next, favoring the smooth moves heard in calm pop and lo-fi. A chord never
        // follows itself, which would make a loop feel stuck.
        val CHORD_MOVES = arrayOf(
            floatArrayOf(0f, 0.2f, 0.1f, 0.3f, 0.1f, 0.3f),
            floatArrayOf(0.15f, 0f, 0.15f, 0.2f, 0.5f, 0f),
            floatArrayOf(0f, 0.2f, 0f, 0.3f, 0f, 0.5f),
            floatArrayOf(0.25f, 0.15f, 0.2f, 0f, 0.25f, 0.15f),
            floatArrayOf(0.55f, 0f, 0f, 0.15f, 0f, 0.3f),
            floatArrayOf(0f, 0.35f, 0.15f, 0.35f, 0.15f, 0f)
        )

        // Jazz moves chords mostly by fourths: two goes to five, five goes home, six goes to two. These make
        // the familiar turnarounds, such as one, six, two, five.
        val JAZZ_CHORD_MOVES = arrayOf(
            floatArrayOf(0f, 0.35f, 0.1f, 0.25f, 0f, 0.3f),
            floatArrayOf(0.1f, 0f, 0.05f, 0f, 0.85f, 0f),
            floatArrayOf(0f, 0f, 0f, 0.2f, 0f, 0.8f),
            floatArrayOf(0.25f, 0.15f, 0.3f, 0f, 0.3f, 0f),
            floatArrayOf(0.75f, 0f, 0f, 0f, 0f, 0.25f),
            floatArrayOf(0f, 0.8f, 0f, 0.2f, 0f, 0f)
        )

        // Night drive's chord loops. Its home is the sad sixth chord, so a loop such as six, four, one, five
        // plays as minor one, six, three, seven. A loop never ends on the chord the next one starts on.
        val NIGHT_LOOPS = arrayOf(
            intArrayOf(5, 3, 0, 4),
            intArrayOf(5, 4, 3, 4),
            intArrayOf(5, 1, 3, 4),
            intArrayOf(5, 0, 4, 3),
            intArrayOf(5, 3, 1, 4)
        )

        // The choir's chords. Each loop ends on the fifth chord, whose held note gives way just before the next begins.
        val CHOIR_LOOPS = arrayOf(
            intArrayOf(3, 0, 5, 4),
            intArrayOf(0, 5, 3, 4),
            intArrayOf(5, 3, 0, 4),
            intArrayOf(0, 3, 1, 4)
        )

        // Where a mouth lets the voice through for each vowel: pitch, width and loudness, three times over.
        val OOH = floatArrayOf(320f, 90f, 1f, 800f, 110f, 0.3f, 2500f, 220f, 0.02f)
        val AAH = floatArrayOf(700f, 130f, 1f, 1150f, 150f, 0.6f, 2800f, 260f, 0.24f)

        // How far above the lowest bowl each one is tuned, in half steps: its fifth, its octave and two above.
        val BOWL_STEPS = intArrayOf(0, 7, 12, 14, 19)

        // The tones of a hammered bronze bowl next to its lowest, how loud each starts, and how long it rings.
        val BOWL_PARTS = floatArrayOf(1f, 2.76f, 5.12f, 7.95f, 11.2f)
        val BOWL_LEVELS = floatArrayOf(1f, 0.55f, 0.24f, 0.1f, 0.05f)
        val BOWL_RINGS = floatArrayOf(9f, 5f, 2.6f, 1.2f, 0.6f)

        // Deep space drifts between the softest chords. It never reaches the third chord, whose note above
        // the octave would clash, and rarely the fifth, whose pull home would give it a sense of going somewhere.
        val DRIFT_CHORD_MOVES = arrayOf(
            floatArrayOf(0f, 0.2f, 0f, 0.4f, 0.05f, 0.35f),
            floatArrayOf(0.3f, 0f, 0f, 0.4f, 0f, 0.3f),
            floatArrayOf(0f, 0f, 0f, 0.5f, 0f, 0.5f),
            floatArrayOf(0.45f, 0.2f, 0f, 0f, 0f, 0.35f),
            floatArrayOf(0.5f, 0f, 0f, 0.2f, 0f, 0.3f),
            floatArrayOf(0.3f, 0.2f, 0f, 0.45f, 0.05f, 0f)
        )

        fun midiToHz(midi: Int) = 440f * 2f.pow((midi - 69) / 12f)

        /** Puts a pitch class in the octave that starts at [low]. */
        fun placeInWindow(pitchClass: Int, low: Int) = low + ((pitchClass - low) % 12 + 12) % 12

        // Rounds off peaks instead of clipping them hard.
        fun softClip(x: Float): Float {
            val c = x.coerceIn(-3f, 3f)
            return c * (27f + c * c) / (27f + 9f * c * c)
        }
    }
}
