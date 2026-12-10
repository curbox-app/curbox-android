package neth.iecal.curbox.services

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** Stored by name in preferences, so do not rename entries. */
enum class FocusBeatsStyle { SOFT_BEATS, CALM_DRIFT, BROWN_NOISE }

/**
 * Makes endless focus music, one block of samples at a time. Nothing is recorded: chords, tunes and drums
 * are picked while it plays, so it never loops back to the start. Each session gets its own key and tempo.
 *
 * The choices follow what research says helps attention:
 * - No words. Speech uses the same memory as reading and writing, and distracts the most.
 * - Few surprises. Sounds that keep changing pull attention more than steady ones, so the key stays put,
 *   chords change slowly in loops that repeat, the tune only uses a five note scale that never clashes,
 *   and every note starts softly.
 * - A tempo near a resting heart rate, calming without being sleepy.
 * - A fast, gentle 16 Hz pulse in the volume of the chords. Music with this pulse helped people stay
 *   on task for longer, most of all people who find it hard to focus.
 * - Quiet noise underneath, which covers sudden sounds such as people talking nearby.
 * - Fades in slowly and never gets loud, so it does not startle.
 *
 * Call [render] from one thread only.
 */
class FocusBeatsEngine(val style: FocusBeatsStyle, sampleRate: Int, seed: Long = System.nanoTime()) {

    /** Plays when true. Switching fades the music in or out instead of cutting it. */
    @Volatile
    var active = true

    /** True once it has faded all the way out, so the player can rest. */
    val isSilent: Boolean get() = !active && gain <= 0f

    private val sr = sampleRate.toFloat()
    private val random = Random(seed)
    private var gain = 0f
    private val fadeInStep = 1f / (FADE_IN_SECONDS * sr)
    private val fadeOutStep = 1f / (FADE_OUT_SECONDS * sr)

    // Fixed for the whole session, so nothing about the music's frame ever moves.
    private val keyRoot = KEY_ROOTS[random.nextInt(KEY_ROOTS.size)]
    private val bpm = when (style) {
        FocusBeatsStyle.SOFT_BEATS -> 66 + random.nextInt(9)
        FocusBeatsStyle.CALM_DRIFT -> 58 + random.nextInt(6)
        FocusBeatsStyle.BROWN_NOISE -> 60
    }
    private val samplesPerStep = sr * 60.0 / bpm / 4
    private val kickSteps = KICK_PATTERNS[random.nextInt(KICK_PATTERNS.size)]
    private val barsPerChord = if (style == FocusBeatsStyle.CALM_DRIFT) 2 else 1

    private var untilNextStep = 0.0
    private var step = 0
    private var bar = 0
    private var pulsePhase = 0f
    private val pulseInc = PULSE_HZ / sr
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

    private val reverb = Reverb(
        sr,
        room = if (style == FocusBeatsStyle.CALM_DRIFT) 0.9f else 0.8f,
        damp = if (style == FocusBeatsStyle.CALM_DRIFT) 0.25f else 0.4f
    )
    private val echo = PingPong(
        delayL = (samplesPerStep * if (style == FocusBeatsStyle.CALM_DRIFT) 6 else 3).toInt(),
        delayR = (samplesPerStep * if (style == FocusBeatsStyle.CALM_DRIFT) 8 else 4).toInt(),
        feedback = if (style == FocusBeatsStyle.CALM_DRIFT) 0.5f else 0.35f
    )

    init {
        loop = newLoop(from = 0, startOnHome = true)
        if (style == FocusBeatsStyle.CALM_DRIFT) startDrone()
    }

    /** Fills [out] with [frames] stereo frames, left and right taking turns. */
    fun render(out: FloatArray, frames: Int) {
        var i = 0
        for (frame in 0 until frames) {
            gain = if (active) (gain + fadeInStep).coerceAtMost(1f) else (gain - fadeOutStep).coerceAtLeast(0f)
            if (gain <= 0f && !active) {
                out[i++] = 0f
                out[i++] = 0f
                continue
            }
            if (style != FocusBeatsStyle.BROWN_NOISE) {
                untilNextStep -= 1.0
                if (untilNextStep <= 0.0) {
                    untilNextStep += samplesPerStep
                    onStep()
                }
            }

            pulsePhase += pulseInc
            if (pulsePhase >= 1f) pulsePhase -= 1f
            val pulse = 1f - PULSE_DEPTH * (0.5f + 0.5f * Wave.sin(pulsePhase))

            var left = 0f
            var right = 0f
            var send = 0f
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
                send += s * voice.send
                echoSend += s * voice.echo
                v++
            }

            echo.process(echoSend)
            left += echo.outL
            right += echo.outR
            reverb.process(send + (echo.outL + echo.outR) * 0.3f)
            left += reverb.outL
            right += reverb.outR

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
            FocusBeatsStyle.SOFT_BEATS -> {
                // A soft tape hiss, rounded off so it does not sound sharp.
                noiseToneL += (pinkL.next(noise.white()) - noiseToneL) * 0.5f
                noiseToneR += (pinkR.next(noiseRight.white()) - noiseToneR) * 0.5f
                noiseOutL = noiseToneL * 0.012f
                noiseOutR = noiseToneR * 0.012f
            }
            FocusBeatsStyle.CALM_DRIFT -> {
                brownL = brown(brownL, noise.white())
                brownR = brown(brownR, noiseRight.white())
                noiseOutL = (brownL * 0.8f + brownR * 0.2f) * 0.4f * swell
                noiseOutR = (brownR * 0.8f + brownL * 0.2f) * 0.4f * swell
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
        }
    }

    // Runs on every sixteenth note.
    private fun onStep() {
        val stepInBar = step % STEPS_PER_BAR
        if (stepInBar == 0) onBar()
        when (style) {
            FocusBeatsStyle.SOFT_BEATS -> softBeatsStep(stepInBar)
            FocusBeatsStyle.CALM_DRIFT -> calmDriftStep(stepInBar)
            FocusBeatsStyle.BROWN_NOISE -> Unit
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
            }
            when (style) {
                FocusBeatsStyle.SOFT_BEATS -> {
                    playKeys(velocity = 0.85f + random.nextFloat() * 0.15f)
                    playBass(rootOf(currentChord), 0.95f)
                }
                FocusBeatsStyle.CALM_DRIFT -> playPad()
                FocusBeatsStyle.BROWN_NOISE -> Unit
            }
        }
        bar++
    }

    private fun newSection() {
        if (bar > 0 && loopPlays >= 2 && random.nextFloat() < 0.6f) {
            loop = newLoop(from = loop[LOOP_LENGTH - 1], startOnHome = false)
            loopPlays = 0
            chordIndex = 0
        }
        // Mostly the same groove, with a rare quieter section so it does not wear thin.
        drumsOn = bar < SECTION_BARS || random.nextFloat() > 0.12f
        hatsOn = random.nextFloat() > 0.2f
        val density = when (style) {
            FocusBeatsStyle.SOFT_BEATS -> floatArrayOf(0f, 0.14f, 0.22f)[weightedIndex(floatArrayOf(0.25f, 0.45f, 0.3f))]
            else -> floatArrayOf(0.04f, 0.08f)[random.nextInt(2)]
        }
        if (bar == 0 || random.nextFloat() < 0.7f) newMotif(density) else varyMotif()
    }

    private fun softBeatsStep(stepInBar: Int) {
        // Off beats land a little late, the lazy swing of lo-fi.
        val swing = if (stepInBar % 4 == 2) (samplesPerStep * 2 * SWING).toInt() else 0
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

    private fun calmDriftStep(stepInBar: Int) {
        // A soft low note every other bar keeps a slow sense of time without any drums.
        if (stepInBar == 0 && bar % 2 == 1 && random.nextFloat() < 0.4f) {
            add(Bell(midiToHz(placeInWindow(rootOf(currentChord), 48)), 0.5f, decaySeconds = 3.5f),
                pan = jitter(0.3f), level = 0.08f, send = 0.6f)
        }
    }

    private fun playMotif() {
        if (style == FocusBeatsStyle.BROWN_NOISE) return
        val index = step % MOTIF_STEPS
        val note = motif[index]
        if (note < 0) return
        val swing = if (style == FocusBeatsStyle.SOFT_BEATS && step % 4 == 2) (samplesPerStep * 2 * SWING).toInt() else 0
        val calm = style == FocusBeatsStyle.CALM_DRIFT
        add(
            Bell(midiToHz(melodyNotes[note]), motifVelocity[index], decaySeconds = if (calm) 2.6f else 1.3f),
            pan = jitter(0.45f),
            level = if (calm) 0.07f else 0.075f,
            start = swing + humanize(),
            send = if (calm) 0.55f else 0.3f,
            echo = if (calm) 0.35f else 0.18f
        )
    }

    private fun newMotif(density: Float) {
        motif = IntArray(MOTIF_STEPS) { -1 }
        motifVelocity = FloatArray(MOTIF_STEPS)
        if (density <= 0f) return
        var index = (melodyCenter + random.nextInt(-2, 3)).coerceIn(2, melodyNotes.size - 3)
        melodyCenter = index
        // Notes fall on eighth notes, and lean toward the strong beats.
        for (s in 0 until MOTIF_STEPS step 2) {
            val strong = s % 8 == 0
            if (random.nextFloat() >= density * if (strong) 1.6f else 0.8f) continue
            index = (index + MELODY_MOVES[random.nextInt(MELODY_MOVES.size)]).coerceIn(0, melodyNotes.size - 1)
            motif[s] = index
            motifVelocity[s] = (if (strong) 0.8f else 0.6f) + jitter(0.1f)
        }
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

    private fun playPad() {
        for (voice in padVoices) voice.release()
        padVoices.clear()
        val notes = chordNotes(currentChord).map { placeInWindow(it, 57) }.sorted()
        for ((n, midi) in notes.withIndex()) {
            val pad = Pad(midiToHz(midi), attackSeconds = 3f, releaseSeconds = 3.5f)
            add(pad, pan = -0.4f + n * 0.27f, level = 0.068f, send = 0.5f, pulsed = true)
            padVoices.add(pad)
        }
        // The fifth an octave up, very quiet, adds air.
        val shimmer = Pad(midiToHz(placeInWindow((rootOf(currentChord) + 7) % 12, 72)), attackSeconds = 5f, releaseSeconds = 4f)
        add(shimmer, pan = 0.2f, level = 0.02f, send = 0.7f, pulsed = true)
        padVoices.add(shimmer)
    }

    private fun startDrone() {
        val root = placeInWindow(keyRoot, 36)
        add(Pad(midiToHz(root), attackSeconds = 6f, releaseSeconds = 4f), pan = 0f, level = 0.09f, send = 0.2f)
        add(Pad(midiToHz(root + 7), attackSeconds = 8f, releaseSeconds = 4f), pan = 0f, level = 0.04f, send = 0.3f)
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
        voice.send = send * level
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
        val steps = when (degree) {
            4 -> intArrayOf(3, 4, 6, 8)
            2 -> intArrayOf(2, 4, 6, 7)
            else -> intArrayOf(2, 4, 6, 8)
        }
        return steps.map { (keyRoot + MAJOR[(degree + it) % 7]) % 12 }
    }

    private fun rootOf(degree: Int) = (keyRoot + MAJOR[degree % 7]) % 12

    private fun newLoop(from: Int, startOnHome: Boolean): IntArray {
        val chords = IntArray(LOOP_LENGTH)
        var chord = if (startOnHome) 0 else nextChord(from)
        for (n in 0 until LOOP_LENGTH) {
            chords[n] = chord
            chord = nextChord(chord)
        }
        return chords
    }

    private fun nextChord(from: Int) = weightedIndex(CHORD_MOVES[from])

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
        var send = 0f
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
            carrier += inc
            if (carrier >= 1f) carrier -= 1f
            modulator += inc
            if (modulator >= 1f) modulator -= 1f
            val wobble = Wave.sin(modulator) * (bend + 0.025f)
            return Wave.sin(carrier + wobble) * env * velocity
        }
    }

    /** A slow, soft chord tone made of two slightly detuned copies that drift against each other. */
    private inner class Pad(freq: Float, attackSeconds: Float, releaseSeconds: Float) : Voice() {
        private val incA = freq * 1.0012f / sr
        private val incB = freq * 0.9988f / sr
        private var phaseA = 0f
        private var phaseB = 0.37f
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
            return (tone(phaseA) + tone(phaseB)) * 0.5f * env
        }

        private fun tone(phase: Float) =
            Wave.sin(phase) + 0.25f * Wave.sin(phase * 2f) + 0.08f * Wave.sin(phase * 3f)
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

    private class Noise(seed: Int) {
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
    private class Pink {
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

    // A small Freeverb style room: parallel comb filters, then allpass filters to smear the echoes.
    private class Reverb(sr: Float, room: Float, damp: Float) {
        private val combsL: Array<Comb>
        private val combsR: Array<Comb>
        private val allpassL: Array<Allpass>
        private val allpassR: Array<Allpass>
        var outL = 0f
        var outR = 0f

        init {
            val scale = sr / 44100f
            combsL = Array(COMBS.size) { Comb((COMBS[it] * scale).toInt(), room, damp) }
            combsR = Array(COMBS.size) { Comb(((COMBS[it] + SPREAD) * scale).toInt(), room, damp) }
            allpassL = Array(ALLPASSES.size) { Allpass((ALLPASSES[it] * scale).toInt()) }
            allpassR = Array(ALLPASSES.size) { Allpass(((ALLPASSES[it] + SPREAD) * scale).toInt()) }
        }

        fun process(input: Float) {
            // The tiny offset stops the tail from decaying into slow subnormal numbers.
            val x = input + 1e-18f
            var l = 0f
            var r = 0f
            for (comb in combsL) l += comb.process(x)
            for (comb in combsR) r += comb.process(x)
            for (allpass in allpassL) l = allpass.process(l)
            for (allpass in allpassR) r = allpass.process(r)
            outL = l * WET
            outR = r * WET
        }

        private class Comb(size: Int, private val feedback: Float, private val damp: Float) {
            private val buffer = FloatArray(size.coerceAtLeast(1))
            private var index = 0
            private var store = 0f

            fun process(input: Float): Float {
                val out = buffer[index]
                store = out * (1f - damp) + store * damp
                buffer[index] = input + store * feedback
                if (++index >= buffer.size) index = 0
                return out
            }
        }

        private class Allpass(size: Int) {
            private val buffer = FloatArray(size.coerceAtLeast(1))
            private var index = 0

            fun process(input: Float): Float {
                val stored = buffer[index]
                buffer[index] = input + stored * 0.5f
                if (++index >= buffer.size) index = 0
                return stored - input
            }
        }

        private companion object {
            val COMBS = intArrayOf(1116, 1277, 1422, 1557)
            val ALLPASSES = intArrayOf(556, 341)
            const val SPREAD = 23
            const val WET = 0.15f
        }
    }

    private object Wave {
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

    private companion object {
        const val FADE_IN_SECONDS = 5f
        const val FADE_OUT_SECONDS = 1.5f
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

        val MAJOR = intArrayOf(0, 2, 4, 5, 7, 9, 11)
        val PENTATONIC = setOf(0, 2, 4, 7, 9)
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
