package neth.iecal.curbox.ui.activity

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.TileService
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.ManualFocusGroup
import neth.iecal.curbox.services.FocusTimelapseService
import neth.iecal.curbox.ui.PermissionDisclosure
import neth.iecal.curbox.ui.fragments.main.focus.FocusFragment
import neth.iecal.curbox.ui.fragments.main.focus.FocusViewModel
import neth.iecal.curbox.ui.fragments.main.reducers.UnlockSheet
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.FocusSessions
import neth.iecal.curbox.utils.OnboardingState
import neth.iecal.curbox.utils.TimeTools

/**
 * Runs a home screen shortcut or a quick settings tile over whatever is on screen, without opening
 * the rest of Curbox. It has no look of its own, so every path must end in a sheet, a dialog, or finish().
 */
class QuickActionActivity : AppCompatActivity() {

    companion object {
        // Also written in both copies of res/xml/shortcuts.xml. Pinned shortcuts keep them, so never rename one.
        const val ACTION_START_FOCUS = "neth.iecal.curbox.action.START_FOCUS"
        const val ACTION_UNLOCK = "neth.iecal.curbox.action.UNLOCK"
        private const val STATE_ASKING_FOR_SCREEN = "asking_for_screen"

        /** Closes the quick settings panel and runs [action]. Android asks to unlock the phone first if needed. */
        @SuppressLint("StartActivityAndCollapseDeprecated")
        fun openFromTile(tile: TileService, action: String) {
            val intent = Intent(tile, QuickActionActivity::class.java)
                .setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    tile.startActivityAndCollapse(
                        PendingIntent.getActivity(
                            tile, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                    )
                } else {
                    @Suppress("DEPRECATION")
                    tile.startActivityAndCollapse(intent)
                }
            } catch (e: Exception) {
                CrashLogger(tile).logNonFatalError(e)
            }
        }
    }

    private val focusViewModel: FocusViewModel by viewModels()
    private var isAskingForScreen = false

    private val screenConsent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        isAskingForScreen = false
        val consent = result.data
        if (result.resultCode == RESULT_OK && consent != null) {
            startFocus(consent)
        } else {
            toast(getString(R.string.focus_timelapse_screen_denied))
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isAskingForScreen = savedInstanceState?.getBoolean(STATE_ASKING_FOR_SCREEN) ?: false

        val hasAcceptedTerms = getSharedPreferences("AppPreferences", Context.MODE_PRIVATE)
            .getBoolean("hasAcceptedTerms", false)
        if (!hasAcceptedTerms || OnboardingState.shouldShow(this)) {
            openCurbox()
            return
        }
        when (intent?.action) {
            ACTION_START_FOCUS -> if (!isAskingForScreen) prepareFocus()
            ACTION_UNLOCK -> showUnlockSheet()
            else -> finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_ASKING_FOR_SCREEN, isAskingForScreen)
    }

    private fun showUnlockSheet() {
        supportFragmentManager.registerFragmentLifecycleCallbacks(
            object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentDestroyed(fm: FragmentManager, f: Fragment) {
                    // A rotation destroys the sheet too, but then it comes back.
                    if (f is UnlockSheet && f.isRemoving) finish()
                }
            },
            false
        )
        UnlockSheet.show(supportFragmentManager)
    }

    /** Repeats the last session. Opens the focus screen instead when one is running, or there is none to repeat. */
    private fun prepareFocus() {
        lifecycleScope.launch {
            val settings = try {
                // A session whose time is up must not keep a new one from starting.
                FocusSessions.check(applicationContext)
                DataStoreManager(applicationContext).settings.first()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(applicationContext).logNonFatalError(e)
                finish()
                return@launch
            }
            val group = focusViewModel.lastUsedGroup(settings.manualFocusGroups)
            if (settings.activeManualFocusGroupId.first != null || group == null) {
                openCurbox(FocusFragment.FRAGMENT_ID)
                return@launch
            }
            focusViewModel.selectedGroup = group
            // One wrong tap must not lock the user into a session they can't leave.
            if (group.exitable) askForScreenIfNeeded() else confirmFocus(group)
        }
    }

    private fun confirmFocus(group: ManualFocusGroup) {
        val duration = TimeTools.formatDuration(focusViewModel.totalSessionMinutes() * 60_000L)
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.quick_focus_confirm_title, nameOf(group), duration))
            .setMessage(R.string.quick_focus_confirm_message)
            .setPositiveButton(R.string.guide_start) { _, _ -> askForScreenIfNeeded() }
            .setNegativeButton(R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    /** Android asks before every screen recording, so a screen timelapse needs an answer before focus starts. */
    private fun askForScreenIfNeeded() {
        if (!focusViewModel.timelapseEnabled.value || !focusViewModel.isTimelapseScreen) {
            startFocus()
            return
        }
        PermissionDisclosure.SCREEN_RECORDING.showOnce(this, onCancel = ::finish) {
            isAskingForScreen = true
            screenConsent.launch(FocusTimelapseService.screenConsentIntent(this))
        }
    }

    private fun startFocus(consent: Intent? = null) {
        lifecycleScope.launch {
            // Closing this screen cancels the start, and the beats and the camera may only start while it shows.
            val start = focusViewModel.startFocusing(consent)
            start?.join()
            val group = focusViewModel.selectedGroup
            if (start != null && !start.isCancelled && group != null) {
                toast(getString(R.string.nfc_focus_started, nameOf(group), focusViewModel.selectedMins))
            }
            finish()
        }
    }

    private fun nameOf(group: ManualFocusGroup) = group.groupName.ifBlank { getString(R.string.focus_mode) }

    private fun openCurbox(fragmentId: String? = null) {
        startActivity(
            Intent(this, FragmentActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .apply { if (fragmentId != null) putExtra("fragment", fragmentId) }
        )
        finish()
    }

    private fun toast(text: String) {
        Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()
    }
}
