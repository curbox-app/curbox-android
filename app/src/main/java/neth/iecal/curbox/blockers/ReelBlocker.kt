package neth.iecal.curbox.blockers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import android.os.Build
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import neth.iecal.curbox.Constants
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppTimeConfig
import neth.iecal.curbox.data.models.ReelBlocker
import neth.iecal.curbox.data.models.ReelTimeConfig
import neth.iecal.curbox.data.models.ReelCountConfig
import neth.iecal.curbox.data.models.upgradeLegacyConfig
import neth.iecal.curbox.data.db.AppDatabase
import neth.iecal.curbox.data.db.BlockEventEntity
import neth.iecal.curbox.hardcoded.ReelAppConfig
import neth.iecal.curbox.services.BaseBlockingService
import neth.iecal.curbox.ui.activity.WarningActivity
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.activeWindow
import neth.iecal.curbox.utils.TimerNotification
import java.util.Calendar
import java.util.concurrent.ConcurrentHashMap

/**
 * What is left before short videos get blocked. [timeMs] is watch time or an unlock's time,
 * [count] is videos. A null part has no limit.
 */
data class ReelsLeft(val timeMs: Long? = null, val count: Int? = null)

class ReelBlocker : BaseBlocker() {

    companion object {
        private const val TIMER_NOTIFICATION_ID = 1003
        const val INTENT_ACTION_REFRESH_REEL_BLOCKER = "neth.iecal.curbox.refresh.reelblocker"
        const val INTENT_ACTION_REFRESH_REEL_BLOCKER_COOLDOWN =
            "neth.iecal.curbox.refresh.reelblocker.cooldown"


        private const val TARGET_EVENTS_MASK = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
                AccessibilityEvent.TYPE_VIEW_SCROLLED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                AccessibilityEvent.TYPE_VIEW_FOCUSED

    }
    private lateinit var service : BaseBlockingService

    private var reelBlockerConfig: ReelBlocker = ReelBlocker(isActive = false)
    private var timeBAsedConfig : ReelTimeConfig? = null
    private var countBasedConfig : ReelCountConfig? = null
    private var currentDailyCount: Int = 0
    private var currentCountDate: String? = null
    private var settingsJob: Job? = null
    private var countJob: Job? = null
    
    // Also read by the mindful message overlay off the main thread.
    private val cooldownViewIdsList = ConcurrentHashMap<String, Long>()
    private var lastEventTimeStamp = 0L
    private var homeFeedEnteredAt: Long? = null
    private var homeFeedFirstReel: String? = null

    private lateinit var notificationManager: TimerNotification

    fun doViewBlockerCheck(
        event: AccessibilityEvent?,
        dynamicComparator: String?,
        isInstagramReelOpenedFromDmInbox: Boolean,
        isInstagramHomeFeed: Boolean = false,
        lastPagerScrollAt: Long? = null
    ){
        fun showWarningScreen(viewId: String){
            if(service.isDelayOver(3000)) {
                service.pressBack()
                service.blockLog.record(BlockEventEntity.SOURCE_SHORT_VIDEO, viewId)

                if (reelBlockerConfig.warningScreenConfig.isWarningDialogHidden) return
                val dialogIntent = Intent(service, WarningActivity::class.java)
                dialogIntent.flags =
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                dialogIntent.putExtra("mode", Constants.WARNING_SCREEN_MODE_VIEW_BLOCKER)
                dialogIntent.putExtra("result_id", viewId)
                dialogIntent.putExtra(
                    "warning_config",
                    Gson().toJson(reelBlockerConfig.warningScreenConfig)
                )
                service.startActivity(dialogIntent)
            }
        }
        if (event == null || (event.eventType and TARGET_EVENTS_MASK) == 0) return

        if (!reelBlockerConfig.isActive ) {
            return
        }

        if (event.packageName?.toString() != service.packageName &&
            isWaitingForHomeFeedScroll(dynamicComparator, isInstagramHomeFeed, lastPagerScrollAt)
        ) return

        val pkg = event.packageName?.toString() ?: return
        if (pkg in reelBlockerConfig.excludedPackages) return
        if (pkg == ReelAppConfig.INSTAGRAM_PACKAGE &&
            isInstagramReelOpenedFromDmInbox &&
            reelBlockerConfig.allowInstagramReelsFromDmInbox
        ) return

        val viewId = pkg

        if (dynamicComparator != null) {
            if (isCooldownActive(viewId)) {
                return
            }

            val schedule = timeBAsedConfig ?: return
            if (AppTimeConfig(schedule.isEveryday, schedule.everydayIntervals, schedule.dailyIntervals)
                    .activeWindow() == null
            ) return

            val usageLimit = getDailyReelUsageLimit()
            val countLimit = getDailyReelCountLimit()
            if (usageLimit <= 0 && countLimit <= 0) {
                showWarningScreen(viewId)
                return
            }

            if (usageLimit > 0 && getTodayReelUsageMillis() >= usageLimit * 60_000L) {
                showWarningScreen(viewId)
                return
            }

            ensureCountFlowForToday()
            if (countLimit > 0 && currentDailyCount >= countLimit) {
                showWarningScreen(viewId)
            }
        }
        
        lastEventTimeStamp = SystemClock.uptimeMillis()

    }


    /**
     * Instagram's newer Home screen opens on reels in its For you tab. Opening the app is not
     * watching reels, so the tab blocks only once the user scrolls to another reel.
     * Curbox's own warning screen is skipped, so closing it does not count as arriving again.
     */
    private fun isWaitingForHomeFeedScroll(
        comparator: String?,
        isInstagramHomeFeed: Boolean,
        lastPagerScrollAt: Long?
    ): Boolean {
        if (comparator == null || !isInstagramHomeFeed) {
            homeFeedEnteredAt = null
            homeFeedFirstReel = null
            return false
        }
        val enteredAt = homeFeedEnteredAt ?: SystemClock.uptimeMillis().also { homeFeedEnteredAt = it }
        if (lastPagerScrollAt != null && lastPagerScrollAt >= enteredAt) return false

        // Android 8 does not report which way the pager scrolled, so a different reel shows the scroll.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P && comparator.isNotBlank()) {
            val firstReel = homeFeedFirstReel ?: comparator.also { homeFeedFirstReel = it }
            if (comparator.lineSequence().first() != firstReel.lineSequence().first()) return false
        }
        return true
    }

    /** Null when short videos in [packageName] are not limited right now. */
    fun reelsLeft(packageName: String): ReelsLeft? {
        val config = reelBlockerConfig
        if (!config.isActive || packageName in config.excludedPackages) return null

        val unlockLeft = (cooldownViewIdsList[packageName] ?: 0L) - SystemClock.uptimeMillis()
        if (unlockLeft > 0) return ReelsLeft(timeMs = unlockLeft)

        val schedule = timeBAsedConfig ?: return null
        if (AppTimeConfig(schedule.isEveryday, schedule.everydayIntervals, schedule.dailyIntervals)
                .activeWindow() == null
        ) return null

        val usageLimit = getDailyReelUsageLimit()
        val countLimit = getDailyReelCountLimit()
        // With neither limit set, videos are blocked for the whole schedule.
        if (usageLimit <= 0 && countLimit <= 0) return ReelsLeft(count = 0)

        val timeLeft = if (usageLimit > 0) {
            (usageLimit * 60_000L - getTodayReelUsageMillis()).coerceAtLeast(0L)
        } else null
        // The count is still yesterday's until the next reel event switches it to today.
        val watched = if (currentCountDate == TimeTools.getCurrentDate()) currentDailyCount else 0
        val countLeft = if (countLimit > 0) (countLimit - watched).coerceAtLeast(0) else null
        return ReelsLeft(timeMs = timeLeft, count = countLeft)
    }

    fun applyCooldown(viewId: String, endTime: Long) {
        val now = SystemClock.uptimeMillis()
        if (endTime <= now) return
        notificationManager.startTimer(totalMillis = endTime - now, timerId = viewId, title = service.getString(R.string.notification_remaining_usage_reels_lockdown))
        cooldownViewIdsList[viewId] = endTime
    }


    fun setupBlocker(service: BaseBlockingService) {
        this.service = service

        if (!this::notificationManager.isInitialized) {
            notificationManager = TimerNotification(service, TIMER_NOTIFICATION_ID)
        }

        settingsJob?.cancel()
        countJob?.cancel()

        settingsJob = CoroutineScope(Dispatchers.IO).launch {
            service.dataStoreManager.settings.collectLatest { settings ->
                reelBlockerConfig = settings.reelBlockerConfig.upgradeLegacyConfig()
                val config = reelBlockerConfig.config
                timeBAsedConfig = config?.schedule
                countBasedConfig = config?.reelCount
            }
        }

        launchCountFlow(TimeTools.getCurrentDate())
    }

    /**
     * Re-subscribes currentDailyCount to today's row. Room's flow only emits when the
     * queried row changes, so a subscription bound to yesterday's date never sees today's
     * writes — without this, yesterday's cap keeps blocking after midnight.
     */
    private fun ensureCountFlowForToday() {
        val today = TimeTools.getCurrentDate()
        if (today != currentCountDate) {
            currentDailyCount = 0
            launchCountFlow(today)
        }
    }

    private fun launchCountFlow(date: String) {
        countJob?.cancel()
        currentCountDate = date
        val db = AppDatabase.getInstance(service)
        countJob = CoroutineScope(Dispatchers.IO).launch {
            db.reelStatsDao().getCountFlow(date).collectLatest { count ->
                currentDailyCount = count ?: 0
            }
        }
    }

    fun setupReceivers(){
        val filter = IntentFilter().apply {
            addAction(INTENT_ACTION_REFRESH_REEL_BLOCKER)
            addAction(INTENT_ACTION_REFRESH_REEL_BLOCKER_COOLDOWN)
        }
        ContextCompat.registerReceiver(
            service, refreshReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    fun removeReceivers(){
        if (!::service.isInitialized) return
        service.unregisterReceiver(refreshReceiver)
        notificationManager.release()
        settingsJob?.cancel()
        countJob?.cancel()
    }

    private val refreshReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            when (intent.action) {
                INTENT_ACTION_REFRESH_REEL_BLOCKER -> setupBlocker(service)

                INTENT_ACTION_REFRESH_REEL_BLOCKER_COOLDOWN -> {
                    val interval = intent.getLongExtra(
                        "selected_time",
                        reelBlockerConfig.warningScreenConfig.timeInterval
                    )
                    if (interval <= 0L) return
                    val currentUptime = SystemClock.uptimeMillis()
                    val endTime = if (interval > Long.MAX_VALUE - currentUptime) {
                        Long.MAX_VALUE
                    } else {
                        currentUptime + interval
                    }
                    applyCooldown(
                        intent.getStringExtra("result_id") ?: "xxxxxxxxxxxxxx",
                        endTime
                    )
                }
            }
        }
    }

    private fun isCooldownActive(viewId: String): Boolean {
        val cooldownEnd = cooldownViewIdsList[viewId] ?: return false
        if (SystemClock.uptimeMillis() > cooldownEnd) {
            cooldownViewIdsList.remove(viewId)
            return false
        }
        return true
    }

    private fun today(): Int = Calendar.getInstance().get(Calendar.DAY_OF_WEEK) - 1 // 0=Sunday

    private fun getDailyReelCountLimit(): Int = countBasedConfig?.limitFor(today()) ?: 0

    private fun getDailyReelUsageLimit(): Long = reelBlockerConfig.config?.usage?.limitFor(today()) ?: 0

    private fun getTodayReelUsageMillis(): Long = runBlocking {
        AppDatabase.getInstance(service).reelUsageStatsDao()
            .getForDate(TimeTools.getCurrentDate())
            .filter { it.packageName !in reelBlockerConfig.excludedPackages }
            .sumOf { it.totalTime }
    }

}
