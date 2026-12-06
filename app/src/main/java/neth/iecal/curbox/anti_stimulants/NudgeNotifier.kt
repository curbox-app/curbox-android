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
import neth.iecal.curbox.ui.fragments.main.usage.AllAppsUsageFragment
import java.util.Date

/**
 * Picks the words for a nudge and posts it. Every message lives in a string array as
 * "Title|Body", so new lines of copy only need a new item. Recently used lines are skipped
 * so the same joke never shows up twice in a row, which keeps people from tuning nudges out.
 */
class NudgeNotifier(private val context: Context) {

    enum class Kind { SESSION, REELS, PICKUPS, BOUNCE, OVER_USUAL, LATE_NIGHT, SNOOZE_OVER }

    enum class Win { LISTENED, KEPT_WORD, GOODNIGHT }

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
    }

    private val recentLines = mutableMapOf<Int, ArrayDeque<Int>>()
    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun canPost(): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    /**
     * [level] starts at 1 and makes the tone a little bolder each time the same habit continues.
     * [appName], [count] and [timeText] fill %1$s, %2$d and %3$s in the chosen line. %4$s is the clock time.
     */
    fun postNudge(
        kind: Kind,
        level: Int,
        appName: String,
        count: Int,
        timeText: String,
        withActions: Boolean
    ) {
        val (title, body) = pickLine(arrayFor(kind, level), appName, count, timeText)
        val builder = baseBuilder(title, body, NUDGE_GROUP)
            .setTimeoutAfter(NUDGE_TIMEOUT_MS)
            .setContentIntent(openUsageIntent())
        if (withActions) {
            builder.addAction(0, context.getString(R.string.nudge_action_done), actionIntent(Nudges.ACTION_DONE, 1))
            builder.addAction(0, context.getString(R.string.nudge_action_snooze), actionIntent(Nudges.ACTION_SNOOZE, 2))
        }
        // Posting fresh instead of updating the old one makes it peek again and sit at the top.
        notificationManager.cancel(WIN_NOTIFICATION_ID)
        notificationManager.cancel(NUDGE_NOTIFICATION_ID)
        notificationManager.notify(NUDGE_NOTIFICATION_ID, builder.build())
    }

    fun postWin(win: Win) {
        val array = when (win) {
            Win.LISTENED -> R.array.nudge_win_listened
            Win.KEPT_WORD -> R.array.nudge_win_kept_word
            Win.GOODNIGHT -> R.array.nudge_win_goodnight
        }
        val (title, body) = pickLine(array, "", 0, "")
        notificationManager.cancel(NUDGE_NOTIFICATION_ID)
        notificationManager.cancel(WIN_NOTIFICATION_ID)
        notificationManager.notify(
            WIN_NOTIFICATION_ID,
            baseBuilder(title, body, WIN_GROUP).setTimeoutAfter(WIN_TIMEOUT_MS).build()
        )
    }

    /**
     * The user closed the app after a nudge, then opened [appName] right away. [awayMs] is how
     * long the break lasted, which some lines tease them about.
     */
    fun postRelapse(isLateNight: Boolean, appName: String, awayMs: Long) {
        val array = if (isLateNight) R.array.nudge_relapse_late_night else R.array.nudge_relapse
        val (title, body) = pickLine(array, appName, 0, formatBreak(awayMs))
        val builder = baseBuilder(title, body, NUDGE_GROUP)
            .setTimeoutAfter(RELAPSE_TIMEOUT_MS)
            .setContentIntent(openUsageIntent())
        notificationManager.cancel(WIN_NOTIFICATION_ID)
        notificationManager.cancel(NUDGE_NOTIFICATION_ID)
        notificationManager.notify(NUDGE_NOTIFICATION_ID, builder.build())
    }

    /** Shows what a nudge looks like from the settings screen. */
    fun postPreview() {
        postNudge(
            Kind.SESSION, 1, context.getString(R.string.nudges_preview_app), 20, "",
            withActions = false
        )
    }

    fun cancelNudge() {
        notificationManager.cancel(NUDGE_NOTIFICATION_ID)
    }

    private fun arrayFor(kind: Kind, level: Int): Int = when (kind) {
        Kind.SESSION -> when {
            level <= 1 -> R.array.nudge_session_gentle
            level == 2 -> R.array.nudge_session_playful
            else -> R.array.nudge_session_cheeky
        }
        Kind.REELS -> R.array.nudge_reels
        Kind.PICKUPS -> R.array.nudge_pickups
        Kind.BOUNCE -> R.array.nudge_bounce
        Kind.OVER_USUAL -> if (level <= 1) R.array.nudge_over_usual else R.array.nudge_way_over_usual
        Kind.LATE_NIGHT -> if (level <= 1) R.array.nudge_late_night else R.array.nudge_very_late_night
        Kind.SNOOZE_OVER -> R.array.nudge_snooze_over
    }

    private fun pickLine(arrayRes: Int, appName: String, count: Int, timeText: String): Pair<String, String> {
        val lines = context.resources.getStringArray(arrayRes)
        val recent = recentLines.getOrPut(arrayRes) { ArrayDeque() }
        val fresh = lines.indices.filter { it !in recent }.ifEmpty { lines.indices.toList() }
        val index = fresh.random()
        recent.addLast(index)
        while (recent.size > lines.size / 2) recent.removeFirst()

        val clock = DateFormat.getTimeFormat(context).format(Date())
        val line = lines[index].format(appName, count, timeText, clock)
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

    private fun actionIntent(action: String, requestCode: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(action).setPackage(context.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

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
