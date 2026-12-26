package neth.iecal.curbox.ui.activity.unlockstep

import android.content.Intent
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.anti_stimulants.MindfulMessage
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.db.IntentLogEntity
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.ui.activity.WarningActivity

/** The user types why they are opening the app. */
internal class IntentStep(screen: WarningActivity) : UnlockStep(UnlockTask.INTENT, screen) {
    override val unlocksWhenLast = true

    private val minLength get() = config.minIntentLength.coerceAtLeast(1)
    private val reason get() = binding.intentInputEdit.text.toString().trim()

    override fun show() {
        binding.intentInputLayout.isVisible = true
        binding.btnProceed.setText(screen.continueLabel())
        binding.intentInputEdit.doAfterTextChanged { showLettersLeft() }
        showLettersLeft()
    }

    override fun hide() {
        binding.intentInputLayout.isVisible = false
    }

    override fun submit() {
        if (reason.length >= minLength) finish()
    }

    private fun showLettersLeft() {
        val length = reason.length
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
        val reason = reason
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
}
