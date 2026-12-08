package neth.iecal.curbox.ui.views.dots

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import androidx.core.content.edit
import neth.iecal.curbox.BuildConfig
import kotlin.math.max
import kotlin.math.min

/**
 * Decides if the dots may move. Phones that cannot keep up get a still picture.
 *
 * Phones made for low memory never start moving. Others are timed while they draw. A phone that
 * is too slow gets a still picture until the app restarts, since it may just have been busy.
 * After a few slow runs the picture stays still, until an update of the app gives it a new chance.
 */
internal class DotMotion(context: Context) {
    private val context = context.applicationContext

    /** What the user picked on the info screen, or null to let the phone decide. */
    var choice: Boolean? = null

    val isOn get() = ValueAnimator.areAnimatorsEnabled() && (choice ?: !isTooSlow(context))

    private var warmUp = 0f
    private var watched = 0f
    private var slow = 0f
    private var frames = 0

    /** Call when a pause between frames says nothing about the phone. */
    fun restartWatch() {
        warmUp = 0f
        watched = 0f
        slow = 0f
        frames = 0
    }

    /** Reports the seconds since the last frame, and how many of those were spent waiting on purpose. */
    fun onFrame(seconds: Float, planned: Float = 0f) {
        if (choice != null) return
        // One long hiccup should not outweigh everything else.
        val took = min(max(0f, seconds - planned), LONGEST_FRAME)
        // The first moments are busy with loading the rest of the screen.
        if (warmUp < WARM_UP_SECONDS) {
            warmUp += took + planned
            return
        }
        watched += took + planned
        frames++
        if (took > SLOW_FRAME) slow += took + planned
        if (watched < WATCH_SECONDS || frames < MIN_FRAMES) return
        val slowShare = slow / watched
        if (slowShare > TOO_SLOW) reportSlow(context) else if (slowShare < FINE) reportFine(context)
        watched = 0f
        slow = 0f
        frames = 0
    }

    companion object {
        private const val PREFS = "dot_motion"
        private const val KEY_SLOW_RUNS = "slowRuns"
        private const val KEY_VERSION = "version"
        private const val MAX_SLOW_RUNS = 3

        private const val WARM_UP_SECONDS = 0.8f
        private const val WATCH_SECONDS = 2f
        private const val MIN_FRAMES = 10

        /** Fewer than about 22 frames a second. */
        private const val SLOW_FRAME = 0.045f
        private const val LONGEST_FRAME = 0.2f
        private const val TOO_SLOW = 0.6f
        private const val FINE = 0.2f

        private var isSlowThisRun = false
        private var isLowMemoryPhone: Boolean? = null
        private var slowRuns: Int? = null

        fun isTooSlow(context: Context) =
            isSlowThisRun || isLowMemoryPhone(context) || slowRuns(context) >= MAX_SLOW_RUNS

        private fun isLowMemoryPhone(context: Context) = isLowMemoryPhone
            ?: (context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true)
                .also { isLowMemoryPhone = it }

        // About this phone and not a preference, so it stays out of the settings and their backups.
        private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        private fun slowRuns(context: Context) = slowRuns ?: prefs(context).let {
            if (it.getInt(KEY_VERSION, 0) == BuildConfig.VERSION_CODE) it.getInt(KEY_SLOW_RUNS, 0) else 0
        }.also { slowRuns = it }

        private fun reportSlow(context: Context) {
            if (isSlowThisRun) return
            isSlowThisRun = true
            saveSlowRuns(context, slowRuns(context) + 1)
        }

        private fun reportFine(context: Context) {
            if (!isSlowThisRun && slowRuns(context) > 0) saveSlowRuns(context, 0)
        }

        private fun saveSlowRuns(context: Context, runs: Int) {
            slowRuns = runs
            prefs(context).edit {
                putInt(KEY_SLOW_RUNS, runs)
                putInt(KEY_VERSION, BuildConfig.VERSION_CODE)
            }
        }
    }
}
