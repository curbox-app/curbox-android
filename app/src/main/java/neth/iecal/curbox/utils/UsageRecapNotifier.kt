package neth.iecal.curbox.utils

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.text.format.DateFormat
import android.view.ContextThemeWrapper
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.MaterialColors
import neth.iecal.curbox.R
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.ui.fragments.main.usage.AllAppsUsageFragment
import neth.iecal.curbox.ui.fragments.main.usage.AppUsageAggregator
import neth.iecal.curbox.ui.fragments.main.usage.AppUsageStat
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Builds the end of day, week, and month screen time notifications. Each one shows the total,
 * how it compares with the period before, a small bar chart, the busiest hour or day, and the
 * most used apps.
 */
class UsageRecapNotifier(private val context: Context, ignoredApps: Set<String>) {

    companion object {
        private const val CHANNEL_ID = "usage_recap_channel"
        private const val DAILY_NOTIFICATION_ID = 7720
        private const val WEEKLY_NOTIFICATION_ID = 7721
        private const val MONTHLY_NOTIFICATION_ID = 7722
        private const val MIN_USAGE_MS = 60_000L
        private const val TOP_APP_COUNT = 3

        /** Changes smaller than this are reported as about the same. */
        private const val SAME_SHARE = 0.05
        private const val SAME_MS = 5 * 60_000L
    }

    private class Recap(
        val title: String,
        val comparison: String,
        val peak: String,
        val topApps: String,
        val bars: LongArray,
        val labels: Map<Int, String>,
        val averageLine: Long?
    )

    private val usageStatsHelper = UsageStatsHelper(context)
    private val ignoredPackages: Set<String> =
        ignoredApps + listOfNotNull(getDefaultLauncherPackageName(context.packageManager))
    private val locale: Locale get() = Locale.getDefault()

    suspend fun postDaily(day: LocalDate) {
        val previousDays = (1..7L).map { day.minusDays(it) }
        val usage = loadUsage(previousDays + day)
        val today = usage[day].orEmpty()
        val total = today.sumOf { it.totalTime }
        if (total < MIN_USAGE_MS) return

        val hourly = LongArray(24)
        today.forEach { stat -> for (h in 0 until 24) hourly[h] += stat.hourlyUsage[h] }
        val peakHour = hourly.indices.maxByOrNull { hourly[it] } ?: 0

        val usualDay = previousDays.map { date -> usage[date].orEmpty().sumOf { it.totalTime } }
            .filter { it >= MIN_USAGE_MS }
            .takeIf { it.isNotEmpty() }
            ?.average()?.toLong()
        val comparison = when {
            usualDay == null -> ""
            isAboutSame(total, usualDay) -> context.getString(R.string.usage_recap_same_as_usual_day)
            total < usualDay -> context.getString(
                R.string.usage_recap_less_than_usual_day, format(usualDay - total)
            )
            else -> context.getString(
                R.string.usage_recap_more_than_usual_day, format(total - usualDay)
            )
        }

        post(
            DAILY_NOTIFICATION_ID,
            Recap(
                title = context.getString(
                    if (day == LocalDate.now()) R.string.usage_recap_daily_title
                    else R.string.usage_recap_yesterday_title,
                    format(total)
                ),
                comparison = comparison,
                peak = context.getString(R.string.usage_recap_busiest_hour, formatHour(peakHour)),
                topApps = topApps(today),
                bars = hourly,
                labels = listOf(0, 6, 12, 18).associateWith { formatHour(it) },
                averageLine = null
            )
        )
    }

    suspend fun postWeekly(lastDay: LocalDate) {
        val days = (6 downTo 0L).map { lastDay.minusDays(it) }
        val previousDays = days.map { it.minusWeeks(1) }
        postPeriod(
            notificationId = WEEKLY_NOTIFICATION_ID,
            days = days,
            previousDays = previousDays,
            title = { total -> context.getString(R.string.usage_recap_weekly_title, format(total)) },
            lessRes = R.string.usage_recap_less_than_last_week,
            moreRes = R.string.usage_recap_more_than_last_week,
            sameRes = R.string.usage_recap_same_as_last_week,
            labels = days.indices.associateWith {
                days[it].dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
            }
        )
    }

    suspend fun postMonthly(lastDay: LocalDate) {
        val days = (1..lastDay.dayOfMonth).map { lastDay.withDayOfMonth(it) }
        val previousMonth = lastDay.minusMonths(1)
        val previousDays = (1..previousMonth.lengthOfMonth()).map { previousMonth.withDayOfMonth(it) }
        val monthName = lastDay.month.getDisplayName(TextStyle.FULL_STANDALONE, locale)
        postPeriod(
            notificationId = MONTHLY_NOTIFICATION_ID,
            days = days,
            previousDays = previousDays,
            title = { total ->
                context.getString(R.string.usage_recap_monthly_title, monthName, format(total))
            },
            lessRes = R.string.usage_recap_less_than_last_month,
            moreRes = R.string.usage_recap_more_than_last_month,
            sameRes = R.string.usage_recap_same_as_last_month,
            labels = listOf(0, 7, 14, 21, 28).filter { it < days.size }
                .associateWith { (it + 1).toString() }
        )
    }

    private suspend fun postPeriod(
        notificationId: Int,
        days: List<LocalDate>,
        previousDays: List<LocalDate>,
        title: (Long) -> String,
        lessRes: Int,
        moreRes: Int,
        sameRes: Int,
        labels: Map<Int, String>
    ) {
        val usage = loadUsage(days + previousDays)
        val dayTotals = days.map { date -> usage[date].orEmpty().sumOf { it.totalTime } }.toLongArray()
        val total = dayTotals.sum()
        if (total < MIN_USAGE_MS) return

        // Averages only count days that have usage, so a new install is not compared with empty days.
        val average = dailyAverage(dayTotals.toList()) ?: (total / days.size)
        val previousAverage = dailyAverage(
            previousDays.map { date -> usage[date].orEmpty().sumOf { it.totalTime } }
        )
        val change = when {
            previousAverage == null -> null
            isAboutSame(average, previousAverage) -> context.getString(sameRes)
            else -> {
                val percent = (abs(average - previousAverage) * 100.0 / previousAverage).roundToInt()
                context.getString(if (average < previousAverage) lessRes else moreRes, percent)
            }
        }
        val comparison = if (change == null) {
            context.getString(R.string.usage_recap_daily_average, format(average))
        } else {
            context.getString(R.string.usage_recap_daily_average_with_change, format(average), change)
        }

        val busiest = dayTotals.indices.maxByOrNull { dayTotals[it] } ?: 0
        val busiestDay = days[busiest]
        val busiestName = busiestDay.format(
            DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "EEEEMMMd"), locale)
        )

        val allApps = days.map { usage[it].orEmpty() }
        post(
            notificationId,
            Recap(
                title = title(total),
                comparison = comparison,
                peak = context.getString(
                    R.string.usage_recap_busiest_day, busiestName, format(dayTotals[busiest])
                ),
                topApps = topApps(AppUsageAggregator.appStats(allApps)),
                bars = dayTotals,
                labels = labels,
                averageLine = average
            )
        )
    }

    private suspend fun loadUsage(dates: List<LocalDate>): Map<LocalDate, List<AppUsageStat>> =
        usageStatsHelper.getForegroundStatsByDays(dates).mapValues { (_, stats) ->
            stats.filter { it.packageName !in ignoredPackages && it.totalTime >= 1_000 }
        }

    private fun dailyAverage(totals: List<Long>): Long? {
        val used = totals.filter { it >= MIN_USAGE_MS }
        return if (used.isEmpty()) null else used.sum() / used.size
    }

    private fun isAboutSame(value: Long, reference: Long): Boolean {
        val diff = abs(value - reference)
        return diff < SAME_MS || diff < reference * SAME_SHARE
    }

    private fun topApps(stats: List<AppUsageStat>): String {
        val top = stats.sortedByDescending { it.totalTime }.take(TOP_APP_COUNT)
        if (top.isEmpty()) return ""
        val list = top.joinToString(", ") { stat ->
            context.getString(R.string.usage_recap_app_and_time, appLabel(stat.packageName), format(stat.totalTime))
        }
        return context.getString(R.string.usage_recap_top_apps, list)
    }

    private fun appLabel(packageName: String): String = try {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    } catch (e: Exception) {
        packageName
    }

    private fun format(ms: Long): String = TimeTools.formatTimeForWidget(ms)

    private fun formatHour(hour: Int): String {
        val pattern = if (DateFormat.is24HourFormat(context)) "HH:mm" else "h a"
        return LocalTime.of(hour, 0).format(DateTimeFormatter.ofPattern(pattern, locale))
    }

    private fun post(notificationId: Int, recap: Recap) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.usage_recap_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            )
        )

        val openIntent = Intent(context, FragmentActivity::class.java).apply {
            putExtra("fragment", AllAppsUsageFragment.FRAGMENT_ID)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context, notificationId, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val expanded = RemoteViews(context.packageName, R.layout.notification_usage_recap).apply {
            setTextViewText(R.id.recap_title, recap.title)
            setTextViewText(R.id.recap_comparison, recap.comparison)
            setViewVisibility(R.id.recap_comparison, visibleIf(recap.comparison.isNotEmpty()))
            setImageViewBitmap(R.id.recap_chart, drawChart(recap))
            setTextViewText(R.id.recap_peak, recap.peak)
            setTextViewText(R.id.recap_top_apps, recap.topApps)
            setViewVisibility(R.id.recap_top_apps, visibleIf(recap.topApps.isNotEmpty()))
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.icon)
            .setContentTitle(recap.title)
            .setContentText(recap.comparison.ifEmpty { recap.topApps })
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomBigContentView(expanded)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .build()
        nm.notify(notificationId, notification)
    }

    private fun visibleIf(visible: Boolean) =
        if (visible) android.view.View.VISIBLE else android.view.View.GONE

    /** A bar chart sized for the 96dp tall chart row. The busiest bar is drawn in full color. */
    private fun drawChart(recap: Recap): Bitmap {
        val themed = DynamicColors.wrapContextIfAvailable(ContextThemeWrapper(context, R.style.Theme_Curbox))
        val primary = MaterialColors.getColor(
            themed, com.google.android.material.R.attr.colorPrimary, 0xFF6750A4.toInt()
        )
        val muted = MaterialColors.getColor(
            themed, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF79747E.toInt()
        )

        val density = context.resources.displayMetrics.density
        val width = (320 * density).roundToInt()
        val height = (96 * density).roundToInt()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = muted
            textSize = 10 * density
            textAlign = Paint.Align.CENTER
        }
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val labelHeight = 16 * density
        val chartTop = 4 * density
        val chartBottom = height - labelHeight
        val chartHeight = chartBottom - chartTop

        val bars = recap.bars
        val max = maxOf(bars.maxOrNull() ?: 0L, recap.averageLine ?: 0L, 1L)
        val highlight = bars.indices.maxByOrNull { bars[it] } ?: -1
        val slot = width.toFloat() / bars.size
        val barWidth = slot * 0.62f
        val radius = minOf(barWidth / 2f, 4 * density)
        val minBar = 2 * density

        bars.forEachIndexed { i, value ->
            val left = i * slot + (slot - barWidth) / 2f
            val barHeight = maxOf(chartHeight * value / max, minBar)
            barPaint.color = when {
                value == 0L -> ColorUtils.setAlphaComponent(muted, 50)
                i == highlight -> primary
                else -> ColorUtils.setAlphaComponent(primary, 110)
            }
            canvas.drawRoundRect(
                RectF(left, chartBottom - barHeight, left + barWidth, chartBottom),
                radius, radius, barPaint
            )
        }

        recap.averageLine?.let { average ->
            val y = chartBottom - chartHeight * average / max
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ColorUtils.setAlphaComponent(muted, 160)
                strokeWidth = density
                style = Paint.Style.STROKE
                pathEffect = DashPathEffect(floatArrayOf(4 * density, 4 * density), 0f)
            }
            canvas.drawLine(0f, y, width.toFloat(), y, linePaint)
        }

        val labelY = height - 3 * density
        recap.labels.forEach { (index, text) ->
            val center = index * slot + slot / 2f
            val half = labelPaint.measureText(text) / 2f
            canvas.drawText(text, center.coerceIn(half, width - half), labelY, labelPaint)
        }
        return bitmap
    }
}
