package neth.iecal.curbox.ui.activity.unlockstep

import android.widget.EditText
import neth.iecal.curbox.data.models.UNLOCK_TIME_ASKED
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.data.models.UnlockTaskSetup
import neth.iecal.curbox.ui.activity.WarningActivity
import org.json.JSONObject

/**
 * One task on the warning screen. Steps come one after another, so each one shows its own views,
 * decides when the main button can be tapped, and calls [finish] once the user has done it.
 *
 * The same task can be in a stack twice. Those steps share their views, so a step leaves them empty
 * in [hide] for the next one.
 */
internal abstract class UnlockStep(protected val setup: UnlockTaskSetup, protected val screen: WarningActivity) {
    val task: UnlockTask get() = setup.task
    protected val binding get() = screen.binding

    /** The tap that ends this step also unlocks when it is the last one. */
    open val unlocksWhenLast = false

    /** Needs a thing or a person the user may lose, see [WarningActivity.EXTRA_CONFIRM_ONLY]. */
    open val canBeLost = false

    /** The box the user types into. What they typed is kept with the rest of the progress. */
    open val input: EditText? get() = null

    abstract fun show()

    open fun hide() {}

    /** The main button was tapped. */
    abstract fun submit()

    /** Every step is done and the app is about to unlock. */
    open fun onUnlock() {}

    open fun onPause() {}

    open fun onDestroy() {}

    /** Whether this step, done before the card last closed, still counts now that it is back. */
    open fun stillCounts(): Boolean = true

    /** Kept on disk, so the user can pick this step up on a later visit too. */
    open fun saveState(state: JSONObject) {}

    open fun restoreState(state: JSONObject) {}

    protected fun setReady(isReady: Boolean) = screen.setStepReady(this, isReady)

    /** [unlockMs] is how long this task lets the user in, when it decides that. */
    protected fun finish(unlockMs: Long = UNLOCK_TIME_ASKED) = screen.finishStep(this, unlockMs)

    companion object {
        fun create(setup: UnlockTaskSetup, screen: WarningActivity): UnlockStep = when (setup.task) {
            UnlockTask.QR -> QrStep(setup, screen)
            UnlockTask.TYPING -> TypingStep(setup, screen)
            UnlockTask.INTENT -> IntentStep(setup, screen)
            UnlockTask.NFC -> NfcStep(setup, screen)
            UnlockTask.MATH -> MathStep(setup, screen)
            UnlockTask.FRIEND -> FriendStep(setup, screen)
            UnlockTask.EXTERNAL -> ExternalAppStep(setup, screen)
        }
    }
}
