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
import neth.iecal.curbox.utils.TimeTools
import java.util.Calendar
import java.util.Date
import kotlin.random.Random

/**
 * Picks the words for a nudge and posts it. Every message lives in a string array as
 * "Title|Body", so new lines of copy only need a new item. Recently used lines are skipped
 * so the same one never shows up twice in a row, which keeps people from tuning nudges out.
 *
 * A line must make sense at a glance to someone who forgot that nudges exist. It says what
 * happened first, then asks one simple thing. The comment above each array lists what its lines
 * can use. The numbers always mean the same: %1$s app names, %2$d a count, %3$s a length of time,
 * %4$s the clock, and %5$s one more detail such as the user's reason.
 */
class NudgeNotifier(private val context: Context) {

    enum class Kind {
        SESSION, SESSION_VIDEO, SESSION_GAME, REELS, REOPEN, OVER_USUAL, LATE_NIGHT, BEDTIME_SOON,
        SNOOZE_OVER, SNOOZE_OVER_REELS,
        /** A repeated nudge that quotes the user's own reason back to them. */
        REASON
    }

    /** What a line can mention. See the class comment for how each one is used. */
    class Facts(val apps: String, val count: Int = 0, val time: String = "", val extra: String = "")

    enum class Win { LISTENED, KEPT_WORD, GOODNIGHT, COMEBACK }

    /** The buttons under a nudge. Each set offers a way out, and at most one way to keep going. */
    enum class Actions { NONE, STOP_OR_MORE_TIME, STOP_OR_MORE_REELS, STOP_OR_HELP }

    companion object {
        private const val CHANNEL_ID = "nudge_channel"
        private const val NUDGE_NOTIFICATION_ID = 7730
        private const val WIN_NOTIFICATION_ID = 7731
        /** An old nudge in the shade would state things that are no longer true. */
        private const val NUDGE_TIMEOUT_MS = Nudges.LISTEN_WINDOW_MS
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

    /** Android hides pop ups in Do Not Disturb, so a nudge would only be found later, out of place. */
    fun isDoNotDisturbOn(): Boolean =
        notificationManager.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL

    /** [level] starts at 1 and goes up each time the same habit continues. */
    fun postNudge(kind: Kind, level: Int, facts: Facts, actions: Actions, appPkg: String?) {
        val (title, body) = pickLine(arrayFor(kind, level), facts)
        val builder = baseBuilder(title, body, NUDGE_GROUP)
            .setTimeoutAfter(NUDGE_TIMEOUT_MS)
            .setContentIntent(openUsageIntent())
        addActions(builder, actions, appPkg)
        postFresh(builder)
    }

    /** [stopsToday] and [totalStops] already include this stop. */
    fun postWin(win: Win, closedAppName: String, stopsToday: Int, totalStops: Int) {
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
        val (title, body) = pickLine(array, Facts(closedAppName, count))
        notificationManager.cancel(NUDGE_NOTIFICATION_ID)
        notificationManager.cancel(WIN_NOTIFICATION_ID)
        notificationManager.notify(
            WIN_NOTIFICATION_ID,
            baseBuilder(title, body, WIN_GROUP).setTimeoutAfter(WIN_TIMEOUT_MS).build()
        )
    }

    /**
     * The user closed an app after a nudge, then opened [appName] right away. [closedAppName] is
     * set only when that was a different app. [breakMs] is how long the break lasted.
     */
    fun postRelapse(isLateNight: Boolean, appPkg: String, appName: String, closedAppName: String?, breakMs: Long) {
        val array = when {
            isLateNight -> R.array.nudge_relapse_late_night
            closedAppName != null -> R.array.nudge_relapse_other_app
            else -> R.array.nudge_relapse
        }
        val facts = Facts(appName, time = formatLength(breakMs), extra = closedAppName.orEmpty())
        val (title, body) = pickLine(array, facts)
        val builder = baseBuilder(title, body, NUDGE_GROUP)
            .setTimeoutAfter(RELAPSE_TIMEOUT_MS)
            .setContentIntent(openUsageIntent())
        addActions(builder, Actions.STOP_OR_HELP, appPkg)
        postFresh(builder)
    }

    /** Shows what a nudge looks like from the settings screen. */
    fun postPreview() {
        val facts = Facts(context.getString(R.string.nudges_preview_app), time = formatLength(20 * MINUTE_MS))
        postNudge(Kind.SESSION, 1, facts, Actions.NONE, null)
    }

    fun cancelNudge() {
        notificationManager.cancel(NUDGE_NOTIFICATION_ID)
    }

    fun cancelAll() {
        notificationManager.cancel(NUDGE_NOTIFICATION_ID)
        notificationManager.cancel(WIN_NOTIFICATION_ID)
    }

    /** "Instagram", "Instagram and YouTube", or "Instagram, YouTube and more". */
    fun joinNames(names: List<String>): String = when (names.size) {
        0 -> ""
        1 -> names[0]
        2 -> context.getString(R.string.nudge_two_apps, names[0], names[1])
        else -> context.getString(R.string.nudge_many_apps, names[0], names[1])
    }

    fun formatLength(ms: Long): String {
        val seconds = (ms / 1000).toInt().coerceAtLeast(1)
        val minutes = seconds / 60
        return when {
            minutes < 1 -> context.resources.getQuantityString(R.plurals.nudge_seconds, seconds, seconds)
            minutes < 60 -> context.resources.getQuantityString(R.plurals.nudge_minutes, minutes, minutes)
            else -> TimeTools.formatTimeForWidget(ms)
        }
    }

    /** Turns minutes after midnight into a clock time in the user's format. */
    fun formatClock(minutes: Int): String {
        val time = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, minutes / 60)
            set(Calendar.MINUTE, minutes % 60)
        }.time
        return DateFormat.getTimeFormat(context).format(time)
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
        Kind.SESSION -> if (level <= 1) R.array.nudge_session else R.array.nudge_session_again
        Kind.SESSION_VIDEO -> R.array.nudge_session_video
        Kind.SESSION_GAME -> R.array.nudge_session_game
        Kind.REELS -> if (level <= 1) R.array.nudge_reels else R.array.nudge_reels_again
        Kind.REOPEN -> R.array.nudge_reopen
        Kind.OVER_USUAL -> R.array.nudge_over_usual
        Kind.LATE_NIGHT -> if (level <= 1) R.array.nudge_late_night else R.array.nudge_late_night_again
        Kind.BEDTIME_SOON -> R.array.nudge_bedtime_soon
        Kind.SNOOZE_OVER -> R.array.nudge_snooze_over
        Kind.SNOOZE_OVER_REELS -> R.array.nudge_snooze_over_reels
        Kind.REASON -> R.array.nudge_reason
    }

    private fun pickLine(arrayRes: Int, facts: Facts): Pair<String, String> {
        val lines = context.resources.getStringArray(arrayRes)
        val recent = recentLines.getOrPut(arrayRes) { ArrayDeque() }
        val fresh = lines.indices.filter { it !in recent }.ifEmpty { lines.indices.toList() }
        val index = fresh.random()
        recent.addLast(index)
        while (recent.size > lines.size / 2) recent.removeFirst()

        val clock = DateFormat.getTimeFormat(context).format(Date())
        val line = lines[index].format(facts.apps, facts.count, facts.time, clock, facts.extra)
        val split = line.indexOf('|')
        return if (split < 0) Pair(line, "") else Pair(line.substring(0, split), line.substring(split + 1))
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
