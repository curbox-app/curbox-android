package neth.iecal.curbox.utils

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.db.FocusStatsDao
import neth.iecal.curbox.data.db.FocusStatsEntity
import neth.iecal.curbox.data.models.PomodoroPhase
import neth.iecal.curbox.data.models.Settings
import java.util.UUID

/**
 * Ends focus sessions and keeps their stats right. The service, its alarms and the focus screen all
 * use it, so a session still ends when one of them is not running. The session always ends first:
 * stats that can't be saved must not keep it going.
 */
object FocusSessions {
    private const val STATS_ATTEMPTS = 4
    private const val STATS_RETRY_MS = 2_000L

    // A sound long after the end, like when the phone was off, would only confuse.
    private const val MAX_SOUND_DELAY_MS = 15 * 60_000L

    // Callers follow the settings and are cancelled by the very change they make, so the work runs here.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Keeps reconcileStats from seeing a changed session before its stats have followed.
    private val mutex = Mutex()

    private var soundPlayer: FocusModeSoundPlayer? = null

    /**
     * Ends the running session, or moves its Pomodoro on, when its time is up. Also moves its end
     * along when the phone's clock was moved. Safe to call at any time and from any process.
     */
    suspend fun check(context: Context) {
        val app = context.applicationContext
        scope.async {
            mutex.withLock {
                val check = DataStoreManager(app).checkFocus() ?: return@withLock
                if (check.endedPhase) playSound(app, check)
                updateStats(app) { dao ->
                    val (groupId, endTime) = check.before.activeManualFocusGroupId
                    if (check.clockMovedMs != 0L) {
                        dao.runningIn(groupId)
                            .filter { it.estimatedEndTimeInMillis == endTime - check.clockMovedMs }
                            .forEach {
                                dao.update(it.copy(
                                    startTimeInMillis = it.startTimeInMillis + check.clockMovedMs,
                                    estimatedEndTimeInMillis = endTime
                                ))
                            }
                    }
                    if (check.endedPhase) {
                        val now = System.currentTimeMillis()
                        dao.runningIn(groupId).forEach {
                            dao.update(if (check.isGroupGone) it.stoppedAt(now) else it.completed())
                        }
                        reconcile(dao, check.after)
                    }
                }
            }
        }.await()
    }

    /** Ends the session the user no longer wants, before its time is up. */
    suspend fun stop(context: Context, requireExitableSession: Boolean = false) {
        val app = context.applicationContext
        scope.async {
            mutex.withLock {
                val now = System.currentTimeMillis()
                DataStoreManager(app).setManualFocusStateToInactive(requireExitableSession)
                updateStats(app) { dao ->
                    // One that starts right after this belongs to the next session.
                    dao.getRunningSessions()
                        .filter { it.startTimeInMillis <= now }
                        .forEach { dao.update(it.stoppedAt(now)) }
                }
            }
        }.await()
    }

    /** Brings the stats in line with the session in [settings], which another app or device may have changed. */
    suspend fun reconcileStats(context: Context, settings: Settings) = mutex.withLock {
        reconcile(AppDatabase.getInstance(context).focusStatsDao(), settings)
    }

    private suspend fun reconcile(dao: FocusStatsDao, settings: Settings) {
        val pomodoro = settings.activePomodoroState
        val groupId = settings.activeManualFocusGroupId.first ?: return
        val endTimeInMillis = settings.activeManualFocusGroupId.second
        val runningForGroup = dao.runningIn(groupId)

        if (pomodoro.isActive && pomodoro.phase == PomodoroPhase.BREAK) {
            for (session in runningForGroup) dao.update(session.completed())
            return
        }

        if (runningForGroup.any { it.estimatedEndTimeInMillis == endTimeInMillis }) return
        val now = System.currentTimeMillis()
        // A session or Pomodoro round that has not ended yet was given more time, so it keeps going.
        val extended = runningForGroup.firstOrNull {
            it.estimatedEndTimeInMillis > now && it.estimatedEndTimeInMillis < endTimeInMillis
        }
        if (extended != null) {
            dao.update(extended.copy(estimatedEndTimeInMillis = endTimeInMillis))
            return
        }
        if (!pomodoro.isActive) return
        for (session in runningForGroup) {
            dao.update(session.stoppedAt(now))
        }
        dao.insert(
            FocusStatsEntity(
                // The same in every process, so a round two of them notice is only counted once.
                id = pomodoro.cycleId?.let { "$it-${pomodoro.completedFocusIntervals}" }
                    ?: UUID.randomUUID().toString(),
                groupId = groupId,
                startTimeInMillis = endTimeInMillis - pomodoro.currentPhaseDurationMs(),
                estimatedEndTimeInMillis = endTimeInMillis,
                actualEndTimeInMillis = 0L,
                status = FocusStatsEntity.STATUS_RUNNING,
                pomodoroCycleId = pomodoro.cycleId
            )
        )
    }

    private suspend fun FocusStatsDao.runningIn(groupId: String?) =
        getRunningSessions().filter { it.groupId == groupId }

    private fun FocusStatsEntity.completed() =
        copy(status = FocusStatsEntity.STATUS_COMPLETED, actualEndTimeInMillis = estimatedEndTimeInMillis)

    /** Another process can keep the database busy for a while, so this tries more than once. [update] must be repeatable. */
    private suspend fun updateStats(context: Context, update: suspend (FocusStatsDao) -> Unit) {
        for (attempt in 1..STATS_ATTEMPTS) {
            try {
                update(AppDatabase.getInstance(context).focusStatsDao())
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt == STATS_ATTEMPTS) CrashLogger(context).logNonFatalError(e) else delay(STATS_RETRY_MS)
            }
        }
    }

    private fun playSound(context: Context, check: DataStoreManager.FocusCheck) {
        val overdueMs = System.currentTimeMillis() - check.before.activeManualFocusGroupId.second
        if (check.isGroupGone || overdueMs > MAX_SOUND_DELAY_MS) return
        val ended = check.before.activePomodoroState
        val effect = when {
            !ended.isActive -> FocusModeSoundPlayer.Effect.FOCUS_COMPLETE
            ended.phase == PomodoroPhase.BREAK && check.after.activePomodoroState.isActive ->
                FocusModeSoundPlayer.Effect.FOCUS_RESUMED
            check.after.activePomodoroState.isActive -> FocusModeSoundPlayer.Effect.BREAK_STARTED
            else -> FocusModeSoundPlayer.Effect.POMODORO_COMPLETE
        }
        val player = soundPlayer ?: FocusModeSoundPlayer(context).also { soundPlayer = it }
        player.play(effect)
    }
}
