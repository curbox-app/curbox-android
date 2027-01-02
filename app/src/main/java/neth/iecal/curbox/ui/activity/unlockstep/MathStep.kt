package neth.iecal.curbox.ui.activity.unlockstep

import android.os.CountDownTimer
import android.os.SystemClock
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.UnlockTaskSetup
import java.math.BigDecimal
import neth.iecal.curbox.ui.activity.AdaptiveMathChallenge
import neth.iecal.curbox.ui.activity.AdaptiveMathProblem
import neth.iecal.curbox.ui.activity.WarningActivity
import org.json.JSONObject

/** The user solves math problems that get harder. A wrong answer makes them wait. */
internal class MathStep(setup: UnlockTaskSetup, screen: WarningActivity) : UnlockStep(setup, screen) {
    override val input: EditText get() = binding.mathInputEdit

    private val challenge by lazy {
        AdaptiveMathChallenge(
            requiredAnswers = setup.adaptiveMathQuestionCount.coerceIn(1, MAX_QUESTIONS),
            startingDifficulty = setup.adaptiveMathStartingLevel.coerceIn(1, MAX_LEVEL)
        )
    }
    private var retryTimer: CountDownTimer? = null
    private var watcher: TextWatcher? = null
    private var retryEndsAtMs = 0L

    override fun show() {
        setProblemVisible(true)
        binding.btnProceed.setText(R.string.warning_math_check_answer)
        binding.mathInputEdit.removeTextChangedListener(watcher)
        watcher = binding.mathInputEdit.doAfterTextChanged { binding.mathInputLayout.error = null }
        binding.mathInputEdit.setOnEditorActionListener { _, actionId, _ ->
            if (actionId != EditorInfo.IME_ACTION_DONE) return@setOnEditorActionListener false
            binding.btnProceed.performClick()
            true
        }
        showProblem()
        setReady(true)
        if (isRetryWaiting()) startRetryWait()
    }

    override fun hide() {
        binding.mathInputEdit.removeTextChangedListener(watcher)
        binding.mathInputEdit.text?.clear()
        binding.mathInputLayout.error = null
        setProblemVisible(false)
    }

    override fun submit() {
        if (isRetryWaiting()) return
        val answer = binding.mathInputEdit.text?.toString()?.trim()?.replace(',', '.')?.toBigDecimalOrNull()
        if (answer == null) {
            binding.mathInputLayout.error = screen.getString(R.string.warning_math_answer_required)
            screen.shake(binding.mathInputLayout)
            return
        }

        val result = challenge.submit(answer)
        if (result.isComplete) {
            finish()
            return
        }
        binding.mathInputEdit.text?.clear()
        if (!result.wasCorrect) {
            binding.mathInputLayout.error = screen.getString(R.string.warning_math_incorrect)
            screen.shake(binding.mathInputLayout)
            retryEndsAtMs = SystemClock.elapsedRealtime() + RETRY_DELAY_MS
            startRetryWait()
        }
        showProblem()
        screen.slideIn(binding.mathProblem)
        screen.saveProgress()
    }

    private fun setProblemVisible(isVisible: Boolean) {
        binding.mathProgress.isVisible = isVisible
        binding.mathProblem.isVisible = isVisible
        binding.mathInputLayout.isVisible = isVisible
    }

    private fun showProblem() {
        binding.mathProgress.text = screen.getString(
            R.string.warning_math_progress, challenge.solvedCount, challenge.requiredAnswers
        )
        binding.mathProblem.text = challenge.currentProblem.expression
    }

    private fun isRetryWaiting(): Boolean = SystemClock.elapsedRealtime() < retryEndsAtMs

    private fun startRetryWait() {
        retryTimer?.cancel()
        val remainingMs = (retryEndsAtMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        setReady(false)
        showRetryRemaining(remainingMs)
        retryTimer = object : CountDownTimer(remainingMs, 1000L) {
            override fun onTick(millisUntilFinished: Long) = showRetryRemaining(millisUntilFinished)

            override fun onFinish() {
                retryEndsAtMs = 0L
                retryTimer = null
                binding.btnProceed.setText(R.string.warning_math_check_answer)
                setReady(true)
            }
        }.start()
    }

    private fun showRetryRemaining(remainingMs: Long) {
        val seconds = ((remainingMs + 999L) / 1000L).toInt()
        binding.btnProceed.text =
            screen.resources.getQuantityString(R.plurals.warning_math_retry_in, seconds, seconds)
    }

    override fun onDestroy() {
        retryTimer?.cancel()
    }

    override fun saveState(state: JSONObject) {
        val problem = challenge.currentProblem
        state.put(KEY_RETRY_ENDS_AT_MS, retryEndsAtMs)
            .put(KEY_SOLVED, challenge.solvedCount)
            .put(KEY_LEVEL, challenge.difficulty)
            .put(KEY_PROBLEM, problem.expression)
            .put(KEY_ANSWER, problem.answer.toPlainString())
    }

    override fun restoreState(state: JSONObject) {
        // That clock starts over when the phone restarts, which can only make a kept wait longer.
        retryEndsAtMs = state.optLong(KEY_RETRY_ENDS_AT_MS)
            .coerceAtMost(SystemClock.elapsedRealtime() + RETRY_DELAY_MS)
        if (!state.has(KEY_PROBLEM)) return
        challenge.restore(
            solvedCount = state.getInt(KEY_SOLVED),
            difficulty = state.getInt(KEY_LEVEL),
            problem = AdaptiveMathProblem(state.getString(KEY_PROBLEM), BigDecimal(state.getString(KEY_ANSWER)))
        )
    }

    private companion object {
        const val KEY_RETRY_ENDS_AT_MS = "math_retry_ends_at_ms"
        const val KEY_SOLVED = "math_solved"
        const val KEY_LEVEL = "math_level"
        const val KEY_PROBLEM = "math_problem"
        const val KEY_ANSWER = "math_answer"
        const val RETRY_DELAY_MS = 15_000L
        const val MAX_QUESTIONS = 10
        const val MAX_LEVEL = 10
    }
}
