package neth.iecal.curbox.ui.activity.unlockstep

import android.content.Intent
import android.text.TextWatcher
import android.widget.EditText
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.anti_stimulants.MindfulMessage
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.db.IntentLogEntity
import neth.iecal.curbox.data.models.UnlockTaskSetup
import neth.iecal.curbox.ui.activity.WarningActivity
import org.json.JSONObject

/** The user types why they are opening the app. */
internal class IntentStep(setup: UnlockTaskSetup, screen: WarningActivity) : UnlockStep(setup, screen) {
    override val unlocksWhenLast = true
    override val input: EditText get() = binding.intentInputEdit

    private val minLength get() = setup.minIntentLength.coerceAtLeast(1)
    private val typed get() = binding.intentInputEdit.text.toString().trim()
    private var watcher: TextWatcher? = null

    /** What the user typed, kept once they are done, since another reason step uses the same field. */
    var reason = ""
        private set

    override fun show() {
        binding.intentInputLayout.isVisible = true
        binding.btnProceed.setText(screen.continueLabel())
        binding.intentInputEdit.removeTextChangedListener(watcher)
        watcher = binding.intentInputEdit.doAfterTextChanged { showLettersLeft() }
        showLettersLeft()
    }

    override fun hide() {
        binding.intentInputEdit.removeTextChangedListener(watcher)
        binding.intentInputEdit.text?.clear()
        binding.intentInputLayout.isVisible = false
    }

    override fun submit() {
        if (typed.length < minLength) return
        reason = typed
        finish()
    }

    private fun showLettersLeft() {
        val length = typed.length
        setReady(length >= minLength)
        binding.intentInputLayout.helperText = if (length < minLength) {
            screen.resources.getQuantityString(
                R.plurals.warning_intent_chars_needed, minLength, minLength, minLength - length
            )
        } else {
            null
        }
    }

    override fun onUnlock() {
        // Turning a blocker off opens no app, so there is nothing to remind the user of.
        if (screen.isConfirmOnly) return
        // One unlock is one entry, even when the stack asked for more than one reason.
        val reasonSteps = screen.steps.filterIsInstance<IntentStep>()
        if (reasonSteps.first() !== this) return
        val reason = reasonSteps.joinToString("\n") { it.reason }
        val target = screen.blockedTarget
        val unlockMs = screen.unlockMinutes() * 60_000L
        val context = screen.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            AppDatabase.getInstance(context).intentLogDao().insert(
                IntentLogEntity(
                    timestamp = System.currentTimeMillis(),
                    packageName = target,
                    intentText = reason,
                    unlockedDurationMs = unlockMs
                )
            )
        }
        screen.sendBroadcast(
            Intent(MindfulMessage.ADD_NEW_INTENT)
                .putExtra("package_name", target)
                .putExtra("intent_text", reason)
                .putExtra("duration_ms", unlockMs)
        )
    }

    override fun saveState(state: JSONObject) {
        state.put(KEY_REASON, reason)
    }

    override fun restoreState(state: JSONObject) {
        reason = state.optString(KEY_REASON)
    }

    private companion object {
        const val KEY_REASON = "intent_reason"
    }
}
