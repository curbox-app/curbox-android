package neth.iecal.curbox.anti_stimulants

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.text.format.DateFormat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import neth.iecal.curbox.R
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.ui.activity.UrgeSurfActivity
import neth.iecal.curbox.ui.fragments.main.usage.AllAppsUsageFragment
import java.util.Date
import kotlin.random.Random

/**
 * Picks the words for a nudge and posts it. Every message lives in a string array as
 * "Title|Body", so new lines of copy only need a new item. Recently used lines are skipped
 * so the same joke never shows up twice in a row, which keeps people from tuning nudges out.
 *
 * Lines can use %1$s for the app, %2$d for a count, %3$s for a length of time, %4$s for the
 * clock, and %5$s for the user's own reason or a real world comparison, depending on the array.
 */
class NudgeNotifier(private val context: Context) {

    enum class Kind {
        SESSION, REELS, PICKUPS, BOUNCE, OVER_USUAL, LATE_NIGHT, BEDTIME_SOON,
        SNOOZE_OVER, SNOOZE_OVER_REELS,
        /** A bolder nudge that quotes the user's own reason back to them. */
        REASON
    }

    enum class Win { LISTENED, KEPT_WORD, GOODNIGHT, COMEBACK }

    /** The buttons under a nudge. Each set offers a way out, and at most one way to keep going. */
    enum class Actions { NONE, STOP_OR_MORE_TIME, STOP_OR_MORE_REELS, STOP_OR_HELP }

    companion object {
        private const val CHANNEL_ID = "nudge_channel"
        private const val NUDGE_NOTIFICATION_ID = 7730
        private const val WIN_NOTIFICATION_ID = 7731
        private const val NUDGE_TIMEOUT_MS = 10 * 60_000L
        private const val WIN_TIMEOUT_MS = 8_000L
        private const val RELAPSE_TIMEOUT_MS = 30_000L
        private const val MINUTE_MS = 60_000L
        /**
         * Each kind gets its own group so Android does not bundle it with Curbox's other
         * notifications, where it would hide in the shade without peeking.
         */
        private const val NUDGE_GROUP = "neth.iecal.curbox.NUDGE"
        private const val WIN_GROUP = "neth.iecal.curbox.NUDGE_WIN"
        private val MILESTONES = setOf(5, 10, 25, 50, 100, 250, 500, 1000)
        /** Mentioning today's count every time would wear thin, so it shows up most of the time, not always. */
        private const val PROGRESS_CHANCE = 0.6
    }

    private val recentLines = mutableMapOf<Int, ArrayDeque<Int>>()
    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun canPost(): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    /**
     * [level] starts at 1 and makes the tone a little bolder each time the same habit continues.
     * [reason] is only used by [Kind.REASON].
     */
    fun postNudge(
        kind: Kind,
        level: Int,
        appName: String,
        appPkg: String?,
        count: Int,
        timeText: String,
        actions: Actions,
        reason: String
    ) {
        val extra = when (kind) {
            Kind.REASON -> reason
            Kind.SESSION -> comparisonFor(count)
            else -> ""
        }
        val (title, body) = pickLine(arrayFor(kind, level), appName, count, timeText, extra)
        val builder = baseBuilder(title, body, NUDGE_GROUP)
            .setTimeoutAfter(NUDGE_TIMEOUT_MS)
            .setContentIntent(openUsageIntent())
        addActions(builder, actions, appPkg)
        postFresh(builder)
    }

    /** [stopsToday] and [totalStops] already include this stop. */
    fun postWin(win: Win, stopsToday: Int, totalStops: Int) {
        val (array, count) = when (win) {
            Win.KEPT_WORD -> Pair(R.array.nudge_win_kept_word, 0)
            Win.GOODNIGHT -> Pair(R.array.nudge_win_goodnight, 0)
            Win.COMEBACK -> Pair(R.array.nudge_win_comeback, 0)
            Win.LISTENED -> when {
                totalStops in MILESTONES -> Pair(R.array.nudge_win_milestone, totalStops)
                stopsToday >= 2 && Random.nextDouble() < PROGRESS_CHANCE -> Pair(R.array.nudge_win_progress, stopsToday)
                else -> Pair(R.array.nudge_win_listened, 0)
            }
        }
        val (title, body) = pickLine(array, "", count, "", "")
        notificationManager.cancel(NUDGE_NOTIFICATION_ID)
        notificationManager.cancel(WIN_NOTIFICATION_ID)
        notificationManager.notify(
            WIN_NOTIFICATION_ID,
            baseBuilder(title, body, WIN_GROUP).setTimeoutAfter(WIN_TIMEOUT_MS).build()
        )
    }

    /**
     * The user left after a nudge, then opened [appName] right away. [isHop] is true when they
     * switched straight from one feed to another. [awayMs] is how long the break lasted.
     */
    fun postRelapse(
        isLateNight: Boolean,
        isHop: Boolean,
        appName: String,
        appPkg: String,
        awayMs: Long,
        reason: String
    ) {
        val array = when {
            isLateNight -> R.array.nudge_relapse_late_night
            reason.isNotEmpty() -> R.array.nudge_relapse_reason
            isHop -> R.array.nudge_relapse_hop
            else -> R.array.nudge_relapse
        }
        val (title, body) = pickLine(array, appName, 0, formatBreak(awayMs), reason)
        val builder = baseBuilder(title, body, NUDGE_GROUP)
            .setTimeoutAfter(RELAPSE_TIMEOUT_MS)
            .setContentIntent(openUsageIntent())
        addActions(builder, Actions.STOP_OR_HELP, appPkg)
        postFresh(builder)
    }

    /** Shows what a nudge looks like from the settings screen. */
    fun postPreview() {
        postNudge(
            Kind.SESSION, 1, context.getString(R.string.nudges_preview_app), null, 20, "",
            Actions.NONE, ""
        )
    }

    fun cancelNudge() {
        notificationManager.cancel(NUDGE_NOTIFICATION_ID)
    }

    /** Posting fresh instead of updating the old one makes it peek again and sit at the top. */
    private fun postFresh(builder: NotificationCompat.Builder) {
        notificationManager.cancel(WIN_NOTIFICATION_ID)
        notificationManager.cancel(NUDGE_NOTIFICATION_ID)
        notificationManager.notify(NUDGE_NOTIFICATION_ID, builder.build())
    }

    private fun addActions(builder: NotificationCompat.Builder, actions: Actions, appPkg: String?) {
        if (actions == Actions.NONE) return
        builder.addAction(0, context.getString(R.string.nudge_action_done), broadcastIntent(Nudges.ACTION_DONE, 1))
        when (actions) {
            Actions.STOP_OR_MORE_TIME -> builder.addAction(
                0, context.getString(R.string.nudge_action_snooze), broadcastIntent(Nudges.ACTION_SNOOZE, 2)
            )
            Actions.STOP_OR_MORE_REELS -> builder.addAction(
                0, context.getString(R.string.nudge_action_snooze_reels), broadcastIntent(Nudges.ACTION_SNOOZE_REELS, 3)
            )
            Actions.STOP_OR_HELP -> builder.addAction(
                0, context.getString(R.string.nudge_action_help), urgeSurfIntent(appPkg)
            )
            Actions.NONE -> Unit
        }
    }

    private fun arrayFor(kind: Kind, level: Int): Int = when (kind) {
        Kind.SESSION -> when {
            level <= 1 -> R.array.nudge_session_gentle
            level == 2 -> R.array.nudge_session_playful
            else -> R.array.nudge_session_cheeky
        }
        Kind.REELS -> if (level <= 1) R.array.nudge_reels else R.array.nudge_reels_again
        Kind.PICKUPS -> R.array.nudge_pickups
        Kind.BOUNCE -> R.array.nudge_bounce
        Kind.OVER_USUAL -> if (level <= 1) R.array.nudge_over_usual else R.array.nudge_way_over_usual
        Kind.LATE_NIGHT -> if (level <= 1) R.array.nudge_late_night else R.array.nudge_very_late_night
        Kind.BEDTIME_SOON -> R.array.nudge_bedtime_soon
        Kind.SNOOZE_OVER -> R.array.nudge_snooze_over
        Kind.SNOOZE_OVER_REELS -> R.array.nudge_snooze_over_reels
        Kind.REASON -> R.array.nudge_reason
    }

    /** Turns minutes into something real the time could have been, like "a TV episode". */
    private fun comparisonFor(minutes: Int): String {
        val options = context.resources.getStringArray(R.array.nudge_comparisons).map {
            val split = it.indexOf('|')
            Pair(it.substring(0, split).toInt(), it.substring(split + 1))
        }
        return (options.lastOrNull { it.first <= minutes } ?: options.first()).second
    }

    private fun pickLine(
        arrayRes: Int,
        appName: String,
        count: Int,
        timeText: String,
        extra: String
    ): Pair<String, String> {
        val lines = context.resources.getStringArray(arrayRes)
        val recent = recentLines.getOrPut(arrayRes) { ArrayDeque() }
        val fresh = lines.indices.filter { it !in recent }.ifEmpty { lines.indices.toList() }
        val index = fresh.random()
        recent.addLast(index)
        while (recent.size > lines.size / 2) recent.removeFirst()

        val clock = DateFormat.getTimeFormat(context).format(Date())
        val line = lines[index].format(appName, count, timeText, clock, extra)
        val split = line.indexOf('|')
        return if (split < 0) Pair(line, "") else Pair(line.substring(0, split), line.substring(split + 1))
    }

    private fun formatBreak(ms: Long): String {
        val minutes = (ms / MINUTE_MS).toInt()
        return if (minutes < 1) {
            val seconds = (ms / 1000).toInt().coerceAtLeast(1)
            context.resources.getQuantityString(R.plurals.nudge_break_seconds, seconds, seconds)
        } else if (minutes < 60) {
            context.resources.getQuantityString(R.plurals.nudge_break_minutes, minutes, minutes)
        } else {
            val hours = (minutes + 30) / 60
            context.resources.getQuantityString(R.plurals.nudge_break_hours, hours, hours)
        }
    }

    private fun baseBuilder(title: String, body: String, group: String): NotificationCompat.Builder {
        ensureChannel()
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.icon)
            .setGroup(group)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
    }

    /** High importance so the nudge peeks over the app in use, but silent to stay chill. */
    private fun ensureChannel() {
        if (notificationManager.getNotificationChannel(CHANNEL_ID) != null) return
        notificationManager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.nudge_channel_name),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.nudge_channel_desc)
                setSound(null, null)
                enableVibration(false)
            }
        )
    }

    private fun broadcastIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(action).setPackage(context.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun urgeSurfIntent(appPkg: String?): PendingIntent {
        val intent = Intent(context, UrgeSurfActivity::class.java).apply {
            appPkg?.let { putExtra(UrgeSurfActivity.EXTRA_PACKAGE_NAME, it) }
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context, 4, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openUsageIntent(): PendingIntent {
        val intent = Intent(context, FragmentActivity::class.java).apply {
            putExtra("fragment", AllAppsUsageFragment.FRAGMENT_ID)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            context, NUDGE_NOTIFICATION_ID, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
