package neth.iecal.curbox.ui.fragments.main.usage.story

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import androidx.core.graphics.drawable.toBitmap
import neth.iecal.curbox.R
import java.time.LocalDate

/**
 * The numbers for a story card. With [focus] it is about focus sessions, with a [packageName] about that app,
 * otherwise about the whole phone.
 */
class StoryCard(
    val packageName: String?,
    /** The time between [start] and [end], the period picked on the usage screen. */
    val totalMs: Long,
    val start: LocalDate,
    val end: LocalDate,
    /** The time on each of the days up to [end], oldest first. [DAYS] of them, so a week can be compared to the one before. */
    val days: List<Long> = emptyList(),
    /** The most used apps of the period with their time, longest first. Empty on an app's own card. */
    val topApps: List<Pair<String, Long>> = emptyList(),
    /** The most visited websites of the period with their time, longest first. Only browsers have them. */
    val topSites: List<Pair<String, Long>> = emptyList(),
    /** Short videos watched in the period, such as reels, and the time spent on them. */
    val videos: Int = 0,
    val videoMs: Long = 0L,
    val focus: FocusStory? = null
) {
    /** What this card has the numbers for. */
    val details: List<StoryCardDetail>
        get() = focus?.details ?: StoryCardDetail.values().filterNot { it.isFocus }.filter {
            when (it) {
                StoryCardDetail.TOP_APPS -> topApps.isNotEmpty()
                StoryCardDetail.TOP_SITES -> topSites.isNotEmpty()
                StoryCardDetail.ATTENTION -> videos > 0 && videoMs > 0L
                else -> days.size >= it.days
            }
        }

    /** The time a day over the last [count] days. Days before the first use do not count, like on the usage screens. */
    fun dailyAverage(count: Int): Long = days.takeLast(count).dropWhile { it == 0L }.average().let { if (it.isNaN()) 0L else it.toLong() }

    /**
     * How much less time a day this week took than the week before, or null if it was not clearly less.
     * Today is not over yet, so it is left out together with the same weekday of the week before.
     */
    fun savedADay(today: LocalDate): Long? {
        val unfinished = if (end == today) 1 else 0
        val week = days.takeLast(WEEK).dropLast(unfinished)
        val before = days.dropLast(WEEK).takeLast(WEEK).dropLast(unfinished)
        if (before.size < week.size || before.sum() == 0L) return null
        // A phone is used every day, so an empty day means its time is missing.
        if (packageName == null && (week + before).any { it == 0L }) return null
        val saved = (before.average() - week.average()).toLong()
        return saved.takeIf { it >= MIN_SAVED_MS && it >= before.average() * MIN_SAVED_SHARE }
    }

    fun toBundle() = Bundle().apply {
        putString(KEY_PACKAGE, packageName)
        putLong(KEY_TOTAL, totalMs)
        putLong(KEY_START, start.toEpochDay())
        putLong(KEY_END, end.toEpochDay())
        putLongArray(KEY_DAYS, days.toLongArray())
        putTimes(KEY_APPS, KEY_APP_TIMES, topApps)
        putTimes(KEY_SITES, KEY_SITE_TIMES, topSites)
        putInt(KEY_VIDEOS, videos)
        putLong(KEY_VIDEO_TIME, videoMs)
        focus?.let { putBundle(KEY_FOCUS, it.toBundle()) }
    }

    companion object {
        const val WEEK = 7
        const val DAYS = 2 * WEEK
        const val TOP_COUNT = 3
        private const val MIN_SAVED_MS = 60_000L
        private const val MIN_SAVED_SHARE = 0.05
        private const val KEY_PACKAGE = "package"
        private const val KEY_TOTAL = "total"
        private const val KEY_START = "start"
        private const val KEY_END = "end"
        private const val KEY_DAYS = "days"
        private const val KEY_APPS = "apps"
        private const val KEY_APP_TIMES = "app_times"
        private const val KEY_SITES = "sites"
        private const val KEY_SITE_TIMES = "site_times"
        private const val KEY_VIDEOS = "videos"
        private const val KEY_VIDEO_TIME = "video_time"
        private const val KEY_FOCUS = "focus"

        fun fromBundle(bundle: Bundle) = StoryCard(
            packageName = bundle.getString(KEY_PACKAGE),
            totalMs = bundle.getLong(KEY_TOTAL),
            start = LocalDate.ofEpochDay(bundle.getLong(KEY_START)),
            end = LocalDate.ofEpochDay(bundle.getLong(KEY_END)),
            days = bundle.getLongArray(KEY_DAYS)?.toList().orEmpty(),
            topApps = bundle.getTimes(KEY_APPS, KEY_APP_TIMES),
            topSites = bundle.getTimes(KEY_SITES, KEY_SITE_TIMES),
            videos = bundle.getInt(KEY_VIDEOS),
            videoMs = bundle.getLong(KEY_VIDEO_TIME),
            focus = bundle.getBundle(KEY_FOCUS)?.let(FocusStory::fromBundle)
        )
    }
}

internal fun Bundle.putTimes(names: String, times: String, values: List<Pair<String, Long>>) {
    putStringArray(names, values.map { it.first }.toTypedArray())
    putLongArray(times, values.map { it.second }.toLongArray())
}

internal fun Bundle.getTimes(names: String, times: String): List<Pair<String, Long>> =
    getStringArray(names).orEmpty().zip((getLongArray(times) ?: LongArray(0)).toList())

/** A [StoryCard] with its names and icons looked up, ready to draw. */
class StoryCardContent private constructor(
    val card: StoryCard,
    /** The name of the app the card is about, if it is about one. */
    val appName: String?,
    val icon: Bitmap?,
    val topApps: List<App>
) {
    class App(val name: String, val icon: Bitmap?, val ms: Long)

    companion object {
        private const val ICON_SIZE = 192

        /** Reads names and icons. Too slow for the main thread. */
        fun load(context: Context, card: StoryCard): StoryCardContent {
            val own = card.packageName?.let { lookUp(context, it, card.totalMs) }
            return StoryCardContent(
                card = card,
                appName = own?.name,
                icon = own?.icon,
                topApps = card.topApps.map { (packageName, ms) -> lookUp(context, packageName, ms) }
            )
        }

        private fun lookUp(context: Context, packageName: String, ms: Long): App = try {
            val packageManager = context.packageManager
            val info = packageManager.getApplicationInfo(packageName, 0)
            App(info.loadLabel(packageManager).toString(), info.loadIcon(packageManager).toBitmap(ICON_SIZE, ICON_SIZE), ms)
        } catch (_: Exception) {
            // The app was removed since, so only its package name is left.
            App(packageName, null, ms)
        }
    }
}
