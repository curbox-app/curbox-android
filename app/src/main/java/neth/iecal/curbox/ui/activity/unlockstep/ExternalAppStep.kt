package neth.iecal.curbox.ui.activity.unlockstep

import android.os.SystemClock
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.api.ApiAuthStore
import neth.iecal.curbox.api.ApiRestrictionPolicy
import neth.iecal.curbox.api.ExternalUnlockAttempt
import neth.iecal.curbox.api.ExternalUnlockProviders
import neth.iecal.curbox.data.models.ExternalUnlockCondition
import neth.iecal.curbox.data.models.UnlockTaskSetup
import neth.iecal.curbox.ui.activity.WarningActivity
import neth.iecal.curbox.utils.DataStoreManager
import org.json.JSONObject

/** Another app checks if the user reached their goal there. */
internal class ExternalAppStep(setup: UnlockTaskSetup, screen: WarningActivity) : UnlockStep(setup, screen) {
    override val unlocksWhenLast = true
    override val canBeLost = true

    private val attempt = ExternalUnlockAttempt()
    private var isChecking = false
    /** The other app said yes. That yes is never kept, so it is asked again once the card closes. */
    private var isApprovedByApp = false
    private val checker = screen.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(), ::onChecked
    )

    override fun show() {
        // Left over from a yes that no longer counts, so a wait can still finish this step for good.
        isApprovedByApp = false
        binding.btnProceed.setText(R.string.warning_external_check)
        setReady(true)
    }

    override fun submit() {
        if (isChecking) return
        val condition = setup.externalUnlockCondition ?: return toast(R.string.warning_external_unavailable)
        isChecking = true
        screen.lifecycleScope.launch {
            try {
                if (!isStillCurrent(condition)) {
                    isChecking = false
                    toast(R.string.warning_external_unavailable)
                    return@launch
                }
                val requestId = UUID.randomUUID().toString()
                attempt.start(requestId, SystemClock.elapsedRealtime(), ApiAuthStore.revision(screen))
                checker.launch(ExternalUnlockProviders.checkIntent(condition, requestId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                attempt.clear()
                isChecking = false
                CrashLogger(screen.applicationContext).logNonFatalError(e)
                toast(R.string.warning_external_unavailable)
            }
        }
    }

    private fun onChecked(result: ActivityResult) {
        val condition = setup.externalUnlockCondition
        val revision = ApiAuthStore.revision(screen)
        val isApproved = attempt.consume(
            runCatching { result.data?.getStringExtra(ExternalUnlockProviders.EXTRA_REQUEST_ID) }.getOrNull(),
            result.resultCode == AppCompatActivity.RESULT_OK,
            SystemClock.elapsedRealtime(),
            revision
        )
        screen.lifecycleScope.launch {
            try {
                if (isApproved && condition != null &&
                    isStillCurrent(condition) &&
                    revision == ApiAuthStore.revision(screen) &&
                    ExternalUnlockProviders.isAvailable(screen, condition)
                ) {
                    isApprovedByApp = true
                    finish()
                } else {
                    toast(R.string.warning_external_denied)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(screen.applicationContext).logNonFatalError(e)
                toast(R.string.warning_external_unavailable)
            } finally {
                isChecking = false
            }
        }
    }

    private suspend fun isStillCurrent(condition: ExternalUnlockCondition): Boolean {
        if (!ExternalUnlockProviders.isRegistered(screen, condition)) return false
        val target = screen.intent.getStringExtra("result_id") ?: return false
        val settings = DataStoreManager(screen).settings.first()
        return ApiRestrictionPolicy.warningStillCurrent(settings, screen.mode, target, screen.config)
    }

    override fun stillCounts() = !isApprovedByApp

    override fun saveState(state: JSONObject) {
        state.put(KEY_APPROVED_BY_APP, isApprovedByApp)
    }

    override fun restoreState(state: JSONObject) {
        isApprovedByApp = state.optBoolean(KEY_APPROVED_BY_APP)
    }

    override fun onDestroy() = attempt.clear()

    private fun toast(message: Int) = Toast.makeText(screen, message, Toast.LENGTH_LONG).show()

    private companion object {
        const val KEY_APPROVED_BY_APP = "approved_by_app"
    }
}
