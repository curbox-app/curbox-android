package neth.iecal.curbox.ui.fragments.main.usage.story

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import androidx.core.graphics.drawable.toBitmap
import neth.iecal.curbox.R
import java.time.LocalDate

/** The numbers for a story card. With a [packageName] it is about that app, otherwise about the whole phone. */
class StoryCard(
    val packageName: String?,
    /** The time between [start] and [end], the period picked on the usage screen. */
    val totalMs: Long,
    val start: LocalDate,
    val end: LocalDate,
    /** The time on each of the [DAYS] days up to [end], oldest first. */
    val days: List<Long>,
    /** The most used apps of the period with their time, longest first. Empty on an app's own card. */
    val topApps: List<Pair<String, Long>> = emptyList(),
    /** The most visited websites of the period with their time, longest first. Only browsers have them. */
    val topSites: List<Pair<String, Long>> = emptyList(),
    /** Short videos watched in the period, such as reels, and the time spent on them. */
    val videos: Int = 0,
    val videoMs: Long = 0L
) {
    /** What this card has the numbers for. */
    val details: List<StoryCardDetail>
        get() = StoryCardDetail.values().filter {
            when (it) {
                StoryCardDetail.TOP_APPS -> topApps.isNotEmpty()
                StoryCardDetail.TOP_SITES -> topSites.isNotEmpty()
                StoryCardDetail.ATTENTION -> videos > 0 && videoMs > 0L
                else -> days.size >= it.days
            }
        }

    fun toBundle() = Bundle().apply {
        putString(KEY_PACKAGE, packageName)
        putLong(KEY_TOTAL, totalMs)
        putLong(KEY_START, start.toEpochDay())
        putLong(KEY_END, end.toEpochDay())
        putLongArray(KEY_DAYS, days.toLongArray())
        putStringArray(KEY_APPS, topApps.map { it.first }.toTypedArray())
        putLongArray(KEY_APP_TIMES, topApps.map { it.second }.toLongArray())
        putStringArray(KEY_SITES, topSites.map { it.first }.toTypedArray())
        putLongArray(KEY_SITE_TIMES, topSites.map { it.second }.toLongArray())
        putInt(KEY_VIDEOS, videos)
        putLong(KEY_VIDEO_TIME, videoMs)
    }

    companion object {
        const val DAYS = 7
        const val TOP_COUNT = 3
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

        fun fromBundle(bundle: Bundle) = StoryCard(
            packageName = bundle.getString(KEY_PACKAGE),
            totalMs = bundle.getLong(KEY_TOTAL),
            start = LocalDate.ofEpochDay(bundle.getLong(KEY_START)),
            end = LocalDate.ofEpochDay(bundle.getLong(KEY_END)),
            days = bundle.getLongArray(KEY_DAYS)?.toList().orEmpty(),
            topApps = bundle.getTimes(KEY_APPS, KEY_APP_TIMES),
            topSites = bundle.getTimes(KEY_SITES, KEY_SITE_TIMES),
            videos = bundle.getInt(KEY_VIDEOS),
            videoMs = bundle.getLong(KEY_VIDEO_TIME)
        )

        private fun Bundle.getTimes(names: String, times: String): List<Pair<String, Long>> =
            getStringArray(names).orEmpty().zip((getLongArray(times) ?: LongArray(0)).toList())
    }
}

/** A [StoryCard] with its names and icons looked up, ready to draw. */
class StoryCardContent private constructor(
    val card: StoryCard,
    val title: String,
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
                title = own?.name ?: context.getString(R.string.story_card_screen_time),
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
