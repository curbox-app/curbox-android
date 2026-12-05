package neth.iecal.curbox.services

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.UsageRecapNotifier
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.WeekFields
import java.util.Locale

/**
 * Wakes up every evening at [RECAP_TIME] and posts the daily recap, plus the weekly one on the
 * last day of the week and the monthly one on the last day of the month. A run that the system
 * delays past midnight still recaps the day it was meant for, as long as it lands before noon.
 */
class UsageRecapJob : JobService() {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var worker: Job? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        worker = scope.launch {
            try {
                postDueRecaps(applicationContext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(applicationContext).logNonFatalError(e)
            } finally {
                schedule(applicationContext)
                if (currentCoroutineContext().isActive) jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        worker?.cancel()
        worker = null
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val JOB_ID = 7715
        private val RECAP_TIME: LocalTime = LocalTime.of(22, 0)
        private val LATE_RUN_CUTOFF: LocalTime = LocalTime.NOON
        private val RUN_WINDOW_MS = java.util.concurrent.TimeUnit.MINUTES.toMillis(30)

        private const val PREFS = "UsageRecapPrefs"
        private const val KEY_LAST_DAILY = "last_daily"
        private const val KEY_LAST_WEEKLY = "last_weekly"
        private const val KEY_LAST_MONTHLY = "last_monthly"

        /** Safe to call often. The next run time never changes for the same day. */
        fun schedule(context: Context) {
            try {
                val appContext = context.applicationContext
                val scheduler =
                    appContext.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
                val now = LocalDateTime.now()
                val nextRun = if (now.toLocalTime().isBefore(RECAP_TIME)) {
                    now.toLocalDate().atTime(RECAP_TIME)
                } else {
                    now.toLocalDate().plusDays(1).atTime(RECAP_TIME)
                }
                val delayMs = (nextRun.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() -
                    System.currentTimeMillis()).coerceAtLeast(0L)
                scheduler.schedule(
                    JobInfo.Builder(JOB_ID, ComponentName(appContext, UsageRecapJob::class.java))
                        .setMinimumLatency(delayMs)
                        .setOverrideDeadline(delayMs + RUN_WINDOW_MS)
                        .setPersisted(true)
                        .build()
                )
            } catch (e: Exception) {
                CrashLogger(context.applicationContext).logNonFatalError(e)
            }
        }

        private suspend fun postDueRecaps(context: Context) {
            val now = LocalDateTime.now()
            val day = when {
                !now.toLocalTime().isBefore(RECAP_TIME) -> now.toLocalDate()
                now.toLocalTime().isBefore(LATE_RUN_CUTOFF) -> now.toLocalDate().minusDays(1)
                else -> return
            }
            val settings = DataStoreManager(context).settings.first()
            val config = settings.usageRecapConfig
            if (!config.isAnyOn || !settings.isAppUsageTrackingEnabled) return

            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val dayKey = day.toString()
            val notifier = UsageRecapNotifier(context, settings.usageTrackerIgnoredApps.toSet())

            if (config.isDailyOn && prefs.getString(KEY_LAST_DAILY, null) != dayKey) {
                notifier.postDaily(day)
                prefs.edit().putString(KEY_LAST_DAILY, dayKey).apply()
            }
            if (config.isWeeklyOn && isLastDayOfWeek(day) &&
                prefs.getString(KEY_LAST_WEEKLY, null) != dayKey
            ) {
                notifier.postWeekly(day)
                prefs.edit().putString(KEY_LAST_WEEKLY, dayKey).apply()
            }
            if (config.isMonthlyOn && day.dayOfMonth == day.lengthOfMonth() &&
                prefs.getString(KEY_LAST_MONTHLY, null) != dayKey
            ) {
                notifier.postMonthly(day)
                prefs.edit().putString(KEY_LAST_MONTHLY, dayKey).apply()
            }
        }

        private fun isLastDayOfWeek(day: LocalDate): Boolean =
            day.dayOfWeek == WeekFields.of(Locale.getDefault()).firstDayOfWeek.minus(1)
    }
}
