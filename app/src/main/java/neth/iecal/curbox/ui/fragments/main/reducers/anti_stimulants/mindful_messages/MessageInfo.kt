package neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.mindful_messages

import android.content.Context
import androidx.annotation.StringRes
import neth.iecal.curbox.R
import neth.iecal.curbox.anti_stimulants.MindfulMessageVariables
import neth.iecal.curbox.utils.TimeTools

/**
 * The live info a mindful message can show. People pick it by its plain name, and the message
 * stores its token, which [MindfulMessageVariables] fills in on the overlay.
 */
enum class MessageInfo(
    val token: String,
    @StringRes val label: Int,
    val section: Section
) {
    APP_NAME("{app_name}", R.string.mindful_info_app_name, Section.APP),
    APP_TODAY("{app_usage_today}", R.string.mindful_info_app_today, Section.APP),
    APP_YESTERDAY("{app_usage_yesterday}", R.string.mindful_info_app_yesterday, Section.APP),
    APP_OPENS("{app_opens_today}", R.string.mindful_info_app_opens, Section.APP),
    THIS_VISIT("{live_session_duration}", R.string.mindful_info_this_visit, Section.APP),
    TIME_LEFT("{remaining_usage}", R.string.mindful_info_time_left, Section.APP),
    SCREEN_TODAY("{screentime_today}", R.string.mindful_info_screen_today, Section.PHONE),
    SCREEN_YESTERDAY("{screentime_yesterday}", R.string.mindful_info_screen_yesterday, Section.PHONE),
    PICKED_APPS_TODAY("{mindful_apps_usage_today}", R.string.mindful_info_picked_apps_today, Section.PHONE),
    VIDEOS_TODAY("{reel_count}", R.string.mindful_info_videos_today, Section.VIDEOS),
    VIDEOS_LEFT("{reels_left}", R.string.mindful_info_videos_left, Section.VIDEOS);

    enum class Section(@StringRes val title: Int) {
        APP(R.string.mindful_info_section_app),
        PHONE(R.string.mindful_info_section_phone),
        VIDEOS(R.string.mindful_info_section_videos)
    }

    companion object {
        private const val GROUP_TODAY = "group_usage_today"
        private const val GROUP_YESTERDAY = "group_usage_yesterday"

        /** Matches anything that looks like a token. [label] tells which ones are real. */
        val TOKEN_PATTERN = Regex("\\{[^{}\\n]+\\}")

        private const val MINUTE = 60_000L

        fun groupToken(groupName: String, today: Boolean): String =
            "{${if (today) GROUP_TODAY else GROUP_YESTERDAY}:$groupName}"

        /** A group name with braces would end its token early, so it cannot be used. */
        fun canUseGroup(groupName: String): Boolean =
            groupName.isNotBlank() && groupName.none { it == '{' || it == '}' || it == '\n' }

        /** The plain name shown for [token], or null when it is not live info. */
        fun label(context: Context, token: String): String? {
            values().firstOrNull { it.token == token }?.let { return context.getString(it.label) }
            val (key, group) = splitGroupToken(token) ?: return null
            return when (key) {
                GROUP_TODAY -> context.getString(R.string.mindful_info_group_today, group)
                GROUP_YESTERDAY -> context.getString(R.string.mindful_info_group_yesterday, group)
                else -> null
            }
        }

        /** An example of what [token] turns into, so people see the idea without real numbers. */
        fun sample(context: Context, token: String, appName: String): String? = when (token) {
            APP_NAME.token -> appName
            APP_TODAY.token -> duration(25 * MINUTE)
            APP_YESTERDAY.token -> duration(40 * MINUTE)
            APP_OPENS.token -> "7"
            THIS_VISIT.token -> MindfulMessageVariables.formatSession(3 * MINUTE + 12_000L)
            TIME_LEFT.token -> MindfulMessageVariables.formatRemaining(15 * MINUTE)
            SCREEN_TODAY.token -> duration(130 * MINUTE)
            SCREEN_YESTERDAY.token -> duration(185 * MINUTE)
            PICKED_APPS_TODAY.token -> duration(50 * MINUTE)
            VIDEOS_TODAY.token -> "18"
            VIDEOS_LEFT.token ->
                context.resources.getQuantityString(R.plurals.mindful_videos_left, 5, 5)
            else -> when (splitGroupToken(token)?.first) {
                GROUP_TODAY -> duration(45 * MINUTE)
                GROUP_YESTERDAY -> duration(65 * MINUTE)
                else -> null
            }
        }

        /** [template] with every piece of live info swapped for its example. */
        fun fillSamples(context: Context, template: String, appName: String): String =
            TOKEN_PATTERN.replace(template) { sample(context, it.value, appName) ?: it.value }

        private fun duration(ms: Long): String = TimeTools.formatTime(ms, false)

        private fun splitGroupToken(token: String): Pair<String, String>? {
            val inner = token.removeSurrounding("{", "}")
            val key = inner.substringBefore(':', "")
            val group = inner.substringAfter(':', "").trim()
            if (key.isEmpty() || group.isEmpty()) return null
            return key to group
        }
    }
}
