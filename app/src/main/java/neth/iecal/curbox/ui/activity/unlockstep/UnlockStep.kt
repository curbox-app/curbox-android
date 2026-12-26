package neth.iecal.curbox.ui.activity.unlockstep

import android.os.Bundle
import neth.iecal.curbox.data.models.UNLOCK_TIME_ASKED
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.ui.activity.WarningActivity

/**
 * One task on the warning screen. Steps come one after another, so each one shows its own views,
 * decides when the main button can be tapped, and calls [finish] once the user has done it.
 */
internal abstract class UnlockStep(val task: UnlockTask, protected val screen: WarningActivity) {
    protected val binding get() = screen.binding
    protected val config get() = screen.config

    /** The tap that ends this step also unlocks when it is the last one. */
    open val unlocksWhenLast = false

    /** Needs a thing or a person the user may lose, see [WarningActivity.EXTRA_CONFIRM_ONLY]. */
    open val canBeLost = false

    abstract fun show()

    open fun hide() {}

    /** The main button was tapped. */
    abstract fun submit()

    /** Every step is done and the app is about to unlock. */
    open fun onUnlock() {}

    open fun onPause() {}

    open fun onDestroy() {}

    open fun saveState(outState: Bundle) {}

    open fun restoreState(savedState: Bundle) {}

    protected fun setReady(isReady: Boolean) = screen.setStepReady(this, isReady)

    /** [unlockMs] is how long this task lets the user in, when it decides that. */
    protected fun finish(unlockMs: Long = UNLOCK_TIME_ASKED) = screen.finishStep(this, unlockMs)

    companion object {
        fun create(task: UnlockTask, screen: WarningActivity): UnlockStep = when (task) {
            UnlockTask.QR -> QrStep(screen)
            UnlockTask.TYPING -> TypingStep(screen)
            UnlockTask.INTENT -> IntentStep(screen)
            UnlockTask.NFC -> NfcStep(screen)
            UnlockTask.MATH -> MathStep(screen)
            UnlockTask.FRIEND -> FriendStep(screen)
            UnlockTask.EXTERNAL -> ExternalAppStep(screen)
        }
    }
}
