package neth.iecal.curbox.ui.fragments.main.focus

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.application
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.blockers.FocusModeBlocker
import neth.iecal.curbox.data.models.GrayscaleGroup
import neth.iecal.curbox.data.models.ManualFocusGroup
import neth.iecal.curbox.data.models.PomodoroPhase
import neth.iecal.curbox.data.models.PomodoroState
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.data.models.isFocusGroupInUse
import neth.iecal.curbox.hardcoded.allScripts
import neth.iecal.curbox.hardcoded.needsPicks
import neth.iecal.curbox.services.FocusBeatsService
import neth.iecal.curbox.services.FocusBeatsStyle
import neth.iecal.curbox.services.FocusTimelapseService
import neth.iecal.curbox.ui.fragments.main.focus.achievement.FocusTimelapse
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.FocusSessions

class FocusViewModel(application: Application) : AndroidViewModel(application) {
    var newGroupSelectedApps = hashSetOf<String>()
    var newGroupSelectedKeywords = hashSetOf<String>()
    var newGroupGrayscaleIds = hashSetOf<String>()
    var newGroupUiHiderIds = hashSetOf<String>()

    private val dataStoreManager = DataStoreManager(application)
    private val db = neth.iecal.curbox.data.db.AppDatabase.getInstance(application)
    private val statsDao = db.focusStatsDao()

    private val _groups = MutableStateFlow<List<neth.iecal.curbox.data.models.ManualFocusGroup>>(emptyList())
    val groups: StateFlow<List<neth.iecal.curbox.data.models.ManualFocusGroup>> = _groups

    val allSessions = statsDao.getAllSessionsFlow()

    private val _autoDndGroups = MutableStateFlow<List<neth.iecal.curbox.data.models.AutoDndGroup>>(emptyList())
    val autoDndGroups: StateFlow<List<neth.iecal.curbox.data.models.AutoDndGroup>> = _autoDndGroups

    private val _grayscaleGroups = MutableStateFlow<List<GrayscaleGroup>>(emptyList())
    val grayscaleGroups: StateFlow<List<GrayscaleGroup>> = _grayscaleGroups

    private val _uiHiderScripts = MutableStateFlow<List<UiHiderScript>>(emptyList())
    val uiHiderScripts: StateFlow<List<UiHiderScript>> = _uiHiderScripts
    
    private val prefs = application.getSharedPreferences("AppPreferences", android.content.Context.MODE_PRIVATE)
    var selectedMins = prefs.getInt("lastFocusDuration", 25)
    var isPomodoroEnabled = prefs.getBoolean("lastPomodoroEnabled", false)
    var isTimelapseScreen = prefs.getBoolean("lastTimelapseScreen", false)
        private set
    private val _timelapseEnabled = MutableStateFlow(
        prefs.getBoolean("lastTimelapseEnabled", false) &&
            (isTimelapseScreen || FocusTimelapseService.canRecord(application))
    )
    val timelapseEnabled: StateFlow<Boolean> = _timelapseEnabled
    var isTimelapseFrontCamera = prefs.getBoolean("lastTimelapseFrontCamera", false)
        private set
    var isTimelapseRecordingBreaks = prefs.getBoolean("lastTimelapseBreaks", false)
        private set

    /** The timelapse video length, in seconds. The focus card can change it too, so it is read each time. */
    val timelapseSeconds: Int get() = FocusTimelapse.chosenSeconds(application)
    private val _focusBeatsEnabled = MutableStateFlow(FocusBeatsService.isEnabled(application))
    val focusBeatsEnabled: StateFlow<Boolean> = _focusBeatsEnabled
    var focusBeatsStyle = FocusBeatsService.chosenStyle(application)
        private set
    // A screen where the user picks beats is open, so a sample plays before focus starts.
    private var previewingBeats = false
    var pomodoroBreakMins = prefs.getInt(
        "lastPomodoroBreakDuration",
        PomodoroState.DEFAULT_BREAK_MINUTES
    )
    var pomodoroFocusIntervals = prefs.getInt(
        "lastPomodoroFocusIntervals",
        PomodoroState.DEFAULT_FOCUS_INTERVALS
    )

    var selectedGroup : ManualFocusGroup? = null


    private val _currentRunningFocus = MutableStateFlow<Pair<String?, Long>>(Pair(null,0L))
    val currentRunningFocus: StateFlow<Pair<String?, Long>> = _currentRunningFocus

    private val _currentPomodoroState = MutableStateFlow(PomodoroState())
    val currentPomodoroState: StateFlow<PomodoroState> = _currentPomodoroState

    private var timerJob: Job? = null
    private var _currentRunningTimer = MutableStateFlow<Long>(0L)
    var currentRunningTimer: StateFlow<Long> = _currentRunningTimer


    init {
        viewModelScope.launch {
            dataStoreManager.settings.collectLatest { settings ->
                // Set before the groups, which the setup sheet reads them for.
                _grayscaleGroups.value = settings.grayscaleGroups
                _uiHiderScripts.value = withContext(Dispatchers.Default) {
                    settings.uiHiderConfig.run { allScripts().filterNot(::needsPicks) }
                }
                _groups.value = settings.manualFocusGroups
                _autoDndGroups.value = settings.autoDndGroups
                _currentPomodoroState.value = settings.activePomodoroState
                _currentRunningFocus.value = settings.activeManualFocusGroupId

                if (selectedGroup == null) selectedGroup = lastUsedGroup(settings.manualFocusGroups)

                if (settings.activeManualFocusGroupId.first != null) {
                    requestFocusBlockerRefresh()
                    endFocusWhenDue(settings)
                }
            }
        }
    }

    /**
     * The service ends focus on time. This does it when the service is off or stuck, so the timer
     * never hangs on its last number. The change it makes cancels it.
     */
    private suspend fun endFocusWhenDue(settings: Settings) {
        val (groupId, endTime) = settings.activeManualFocusGroupId
        val isGroupGone = settings.manualFocusGroups.none { it.groupId == groupId }
        var waitMs = SERVICE_HEAD_START_MS
        while (true) {
            val left = endTime - System.currentTimeMillis()
            if (left > 0 && !isGroupGone && !dataStoreManager.isFocusClockOff(settings)) {
                delay(left.coerceAtMost(1_000L))
                continue
            }
            delay(waitMs)
            runLogged { FocusSessions.check(application) }
            waitMs = (waitMs * 2).coerceAtMost(MAX_WAIT_MS)
        }
    }

    /** Returns false and logs the error when [block] failed, for example because the database was busy. */
    private suspend fun runLogged(block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        CrashLogger(application).logNonFatalError(e)
        false
    }


    /** The group of the last session, or the only one there is. */
    fun lastUsedGroup(groups: List<ManualFocusGroup>): ManualFocusGroup? {
        val lastGroupId = prefs.getString("lastFocusGroupId", null)
        return groups.find { it.groupId == lastGroupId } ?: groups.singleOrNull()
    }

    /** How long a session with the current choices lasts, with every Pomodoro round and break. */
    fun totalSessionMinutes(): Int {
        if (!isPomodoroEnabled) return selectedMins.coerceAtLeast(1)
        return selectedMins * pomodoroFocusIntervals + pomodoroBreakMins * (pomodoroFocusIntervals - 1)
    }

    private fun editGroups(transform: (Settings) -> List<ManualFocusGroup>) {
        viewModelScope.launch {
            dataStoreManager.editManualFocusGroups(transform)
        }
    }

    private fun requestFocusBlockerRefresh() {
        val intent = Intent(FocusModeBlocker.INTENT_ACTION_REFRESH_FOCUS_MODE)
        application.sendBroadcast(intent)
    }

    fun forceStopFocus() {
        viewModelScope.launch {
            runLogged { FocusSessions.stop(application) }
            requestFocusBlockerRefresh()
        }
    }
    fun extendFocus(extraMinutes: Int) {
        val (groupId, oldEndTime) = _currentRunningFocus.value
        if (groupId == null) return
        viewModelScope.launch {
            runLogged {
                val newEndTime = dataStoreManager.extendManualFocus(oldEndTime, extraMinutes * 60_000L)
                    ?: return@runLogged
                requestFocusBlockerRefresh()
                for (session in statsDao.getRunningSessions()) {
                    if (session.groupId == groupId && session.estimatedEndTimeInMillis == oldEndTime) {
                        statsDao.update(session.copy(estimatedEndTimeInMillis = newEndTime))
                    }
                }
            }
        }
    }

    /**
     * [screenConsent] is the answer to Android's screen recording prompt, needed when the timelapse records the screen.
     * The returned job ends once focus has started, and is cancelled when it could not start. It is null when no group is picked.
     */
    fun startFocusing(screenConsent: Intent? = null): Job? {
        if(selectedGroup == null) return null
        val pomodoroState = if (isPomodoroEnabled) {
            PomodoroState(
                isActive = true,
                phase = PomodoroPhase.FOCUS,
                focusMinutes = selectedMins,
                breakMinutes = pomodoroBreakMins,
                totalFocusIntervals = pomodoroFocusIntervals,
                cycleId = java.util.UUID.randomUUID().toString()
            ).normalized()
        } else {
            PomodoroState()
        }
        prefs.edit()
            .putInt("lastFocusDuration", selectedMins)
            .putString("lastFocusGroupId", selectedGroup?.groupId)
            .putBoolean("lastPomodoroEnabled", isPomodoroEnabled)
            .putInt("lastPomodoroBreakDuration", pomodoroState.breakMinutes)
            .putInt("lastPomodoroFocusIntervals", pomodoroState.totalFocusIntervals)
            .apply()
        
        val durationMs = if (pomodoroState.isActive) {
            pomodoroState.currentPhaseDurationMs()
        } else {
            selectedMins.coerceAtLeast(1) * 60_000L
        }
        val startTime = System.currentTimeMillis()
        val endTime = startTime + durationMs
        return viewModelScope.launch {
            val session = neth.iecal.curbox.data.db.FocusStatsEntity(
                groupId = selectedGroup!!.groupId,
                startTimeInMillis = startTime,
                estimatedEndTimeInMillis = endTime,
                actualEndTimeInMillis = 0L,
                status = 0,
                pomodoroCycleId = pomodoroState.cycleId
            )
            // Focus still starts when only its stats can't be saved.
            runLogged { statsDao.insert(session) }

            val started = runLogged {
                dataStoreManager.setManualFocusStateToActive(
                    session.groupId,
                    durationMs,
                    pomodoroState,
                    endTime
                )
            }
            if (!started) {
                cancel()
                return@launch
            }
            requestFocusBlockerRefresh()
            FocusBeatsService.startIfEnabled(application)
            if (_timelapseEnabled.value) {
                if (isTimelapseScreen) {
                    screenConsent?.let {
                        FocusTimelapseService.startScreen(application, it, isTimelapseRecordingBreaks, timelapseSeconds)
                    }
                } else {
                    startTimelapseCamera()
                }
            }
        }
    }

    /**
     * Turns the timelapse camera on or off. On, it shows the camera right away so the user can aim
     * the phone, and records once focus starts. The caller must hold the camera permission unless it records the screen.
     */
    fun setTimelapseEnabled(enabled: Boolean) {
        _timelapseEnabled.value = enabled
        prefs.edit().putBoolean("lastTimelapseEnabled", enabled).apply()
        if (enabled) {
            startTimelapseCamera()
        } else {
            FocusTimelapseService.stop(application)
        }
    }

    /** Records with a camera instead of the screen. The caller must hold the camera permission when the timelapse is on. */
    fun setTimelapseFrontCamera(front: Boolean) {
        if (front == isTimelapseFrontCamera && !isTimelapseScreen) return
        isTimelapseFrontCamera = front
        isTimelapseScreen = false
        prefs.edit()
            .putBoolean("lastTimelapseFrontCamera", front)
            .putBoolean("lastTimelapseScreen", false)
            .apply()
        if (_timelapseEnabled.value) startTimelapseCamera()
    }

    /**
     * Records the screen instead of a camera, and turns the timelapse on. Android asks the user before each
     * screen recording, so it starts with focus, or right away with [consent] when focus already runs.
     */
    fun setTimelapseScreen(consent: Intent? = null) {
        isTimelapseScreen = true
        _timelapseEnabled.value = true
        prefs.edit()
            .putBoolean("lastTimelapseScreen", true)
            .putBoolean("lastTimelapseEnabled", true)
            .apply()
        if (consent != null) {
            FocusTimelapseService.startScreen(application, consent, isTimelapseRecordingBreaks, timelapseSeconds)
        } else {
            // The camera was only on so the user could aim it.
            FocusTimelapseService.stop(application)
        }
    }

    fun setTimelapseRecordingBreaks(enabled: Boolean) {
        if (enabled == isTimelapseRecordingBreaks) return
        isTimelapseRecordingBreaks = enabled
        prefs.edit().putBoolean("lastTimelapseBreaks", enabled).apply()
        if (_timelapseEnabled.value) startTimelapseCamera()
    }

    /** Takes enough photos for a [seconds] long video, so it is just as smooth as a short one. */
    fun setTimelapseSeconds(seconds: Int) {
        if (seconds == timelapseSeconds) return
        FocusTimelapse.saveSeconds(application, seconds)
        if (_timelapseEnabled.value) startTimelapseCamera()
    }

    /** Starts the camera, or passes it the current choices when it is already on. Does nothing for the screen. */
    fun startTimelapseCamera() {
        if (isTimelapseScreen) return
        FocusTimelapseService.start(application, isTimelapseFrontCamera, isTimelapseRecordingBreaks, timelapseSeconds)
    }

    /**
     * Turns focus beats on or off, or picks another style. They start or stop right away when focus runs,
     * or while a sample plays.
     */
    fun setFocusBeats(enabled: Boolean, style: FocusBeatsStyle = focusBeatsStyle) {
        _focusBeatsEnabled.value = enabled
        focusBeatsStyle = style
        FocusBeatsService.save(application, enabled, style)
        when {
            !enabled -> FocusBeatsService.stop(application)
            _currentRunningFocus.value.first != null -> FocusBeatsService.start(application)
            previewingBeats -> FocusBeatsService.preview(application)
        }
    }

    /** Plays a sample of the chosen beats before focus starts, so the user can hear what each style is like. */
    fun startBeatsPreview() {
        previewingBeats = true
        if (_focusBeatsEnabled.value && _currentRunningFocus.value.first == null) {
            FocusBeatsService.preview(application)
        }
    }

    /** Stops the sample. When [focusStarting], the music carries on into the session instead. */
    fun endBeatsPreview(focusStarting: Boolean) {
        if (!previewingBeats) return
        previewingBeats = false
        FocusBeatsService.endPreview(application, focusStarting)
    }

    fun configurePomodoro(enabled: Boolean, breakMinutes: Int, focusIntervals: Int) {
        isPomodoroEnabled = enabled
        pomodoroBreakMins = breakMinutes.coerceIn(
            PomodoroState.MIN_MINUTES,
            PomodoroState.MAX_BREAK_MINUTES
        )
        pomodoroFocusIntervals = focusIntervals.coerceIn(
            PomodoroState.MIN_FOCUS_INTERVALS,
            PomodoroState.MAX_FOCUS_INTERVALS
        )
    }
    fun addGroup(group: ManualFocusGroup) {
        editGroups { it.manualFocusGroups + group }
    }

    /** Keeps the group when a tag or another app started a session with it in the meantime. */
    fun removeGroup(group: ManualFocusGroup) {
        editGroups { settings ->
            if (settings.isFocusGroupInUse(group.groupId)) settings.manualFocusGroups
            else settings.manualFocusGroups.filterNot { it.groupId == group.groupId }
        }
    }

    fun updateGroup(group: ManualFocusGroup) {
        editGroups { settings ->
            settings.manualFocusGroups.map { if (it.groupId == group.groupId) group else it }
        }
    }


    fun startTimer( endTime: Long) {
        // Stop any existing timer before starting a new one
        timerJob?.cancel()

        timerJob = viewModelScope.launch {

            while (System.currentTimeMillis() < endTime) {
                val remaining = endTime - System.currentTimeMillis()

                _currentRunningTimer.value = remaining

                delay(100L)
            }

            onTimerFinished()
        }
    }

    fun stopTimer() {
        timerJob?.cancel()
        _currentRunningTimer.value = 0L
    }

    private fun onTimerFinished() {
        _currentRunningTimer.value = 0L
    }

    private companion object {
        const val SERVICE_HEAD_START_MS = 3_000L
        const val MAX_WAIT_MS = 60_000L
    }
}
