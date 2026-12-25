package neth.iecal.curbox.services

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.PomodoroPhase
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.ui.activity.QuickActionActivity
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.TimeTools

/**
 * The quick settings tile that starts focus mode. While focus runs it lights up, shows the time
 * left, and opens the focus screen, so a stray tap never ends a session.
 */
class FocusTileService : TileService() {

    private companion object {
        const val MINUTE_MS = 60_000L
        const val UPDATE_MS = 10_000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var updates: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        updates?.cancel()
        updates = scope.launch {
            try {
                DataStoreManager(applicationContext).settings.collectLatest { settings ->
                    while (show(settings)) delay(UPDATE_MS)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(applicationContext).logNonFatalError(e)
            }
        }
    }

    override fun onStopListening() {
        updates?.cancel()
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        QuickActionActivity.openFromTile(this, QuickActionActivity.ACTION_START_FOCUS)
    }

    /** True while focus runs, when the time left has to be kept up to date. */
    private fun show(settings: Settings): Boolean {
        val (groupId, endTime) = settings.activeManualFocusGroupId
        val left = endTime - System.currentTimeMillis()
        val isRunning = groupId != null && left > 0
        val tile = qsTile ?: return isRunning
        tile.state = if (isRunning) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val pomodoro = settings.activePomodoroState
            val isBreak = pomodoro.isActive && pomodoro.phase == PomodoroPhase.BREAK
            tile.subtitle = if (isRunning) {
                getString(
                    if (isBreak) R.string.focus_tile_break else R.string.unlock_status_unlocked,
                    // Rounded up, so a fresh 25 minute session does not say 24.
                    TimeTools.formatDuration((left + MINUTE_MS - 1) / MINUTE_MS * MINUTE_MS)
                )
            } else {
                null
            }
        }
        tile.updateTile()
        return isRunning
    }
}
