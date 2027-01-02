package neth.iecal.curbox.ui.tour

import android.content.Context
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import neth.iecal.curbox.R

/**
 * The tours offered to new users, and whether each was seen. A tour is marked seen as soon as
 * it shows, so closing the app halfway never brings it back on its own. "Watch the tour again"
 * in settings starts it by hand.
 */
object AppTours {
    private const val PREFS = "AppPreferences"

    /** Decided once: people who had Curbox before tours existed already know their way around. */
    private const val KEY_NEW_USER = "tourNewUser"
    private const val KEY_MAIN_SEEN = "tourMainSeen"
    private const val KEY_GROUP_EDITOR_SEEN = "tourGroupEditorSeen"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun isNewUser(context: Context): Boolean {
        val prefs = prefs(context)
        if (prefs.contains(KEY_NEW_USER)) return prefs.getBoolean(KEY_NEW_USER, false)
        val isNew = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.firstInstallTime == info.lastUpdateTime
        }.getOrDefault(false)
        prefs.edit().putBoolean(KEY_NEW_USER, isNew).apply()
        return isNew
    }

    fun shouldOfferMain(context: Context): Boolean =
        isNewUser(context) && !prefs(context).getBoolean(KEY_MAIN_SEEN, false)

    fun markMainSeen(context: Context) {
        prefs(context).edit().putBoolean(KEY_MAIN_SEEN, true).apply()
    }

    /** Lets the screen tours show again after the user asks to watch the tour again. */
    fun replayed(context: Context) {
        prefs(context).edit()
            .putBoolean(KEY_MAIN_SEEN, true)
            .putBoolean(KEY_NEW_USER, true)
            .putBoolean(KEY_GROUP_EDITOR_SEEN, false)
            .apply()
    }

    /** Shows the group editor tour the first time a new user makes a group. */
    fun maybeShowGroupEditor(activity: AppCompatActivity, find: (Int) -> View?) {
        if (!isNewUser(activity) || prefs(activity).getBoolean(KEY_GROUP_EDITOR_SEEN, false)) return
        val shown = TourOverlay.show(activity, groupEditorSteps(find), startLabel = R.string.tour_show_me)
        if (shown) prefs(activity).edit().putBoolean(KEY_GROUP_EDITOR_SEEN, true).apply()
    }

    /**
     * The tour of the four tabs. [selectTab] switches to a tab, and [findInTab] looks up a view
     * in that tab only, since hidden tabs keep their views and some share IDs.
     */
    fun mainSteps(
        navItem: (Int) -> View?,
        selectTab: (Int) -> Unit,
        findInTab: (tab: Int, id: Int) -> View?,
    ): List<TourStep> = listOf(
        TourStep(R.string.tour_intro_title, R.string.tour_intro_body),
        TourStep(
            R.string.tour_usage_title, R.string.tour_usage_body,
            prepare = { selectTab(R.id.nav_usage) },
            target = { findInTab(R.id.nav_usage, R.id.weekly_bar_graph) ?: navItem(R.id.nav_usage) }
        ),
        TourStep(
            R.string.tour_smart_groups_title, R.string.tour_smart_groups_body,
            prepare = { selectTab(R.id.nav_usage) },
            target = { findInTab(R.id.nav_usage, R.id.fab_smart_groups) }
        ),
        TourStep(
            R.string.tour_focus_title, R.string.tour_focus_body,
            prepare = { selectTab(R.id.nav_focus) },
            target = { findInTab(R.id.nav_focus, R.id.flRuler) ?: navItem(R.id.nav_focus) }
        ),
        TourStep(
            R.string.tour_focus_start_title, R.string.tour_focus_start_body,
            prepare = { selectTab(R.id.nav_focus) },
            target = { findInTab(R.id.nav_focus, R.id.btnStartConfig) }
        ),
        TourStep(
            R.string.tour_reducers_title, R.string.tour_reducers_body,
            prepare = { selectTab(R.id.nav_reducers) },
            target = { findInTab(R.id.nav_reducers, R.id.card_app_blocker) ?: navItem(R.id.nav_reducers) }
        ),
        TourStep(
            R.string.tour_gentle_title, R.string.tour_gentle_body,
            prepare = { selectTab(R.id.nav_reducers) },
            target = { findInTab(R.id.nav_reducers, R.id.card_reel_counter) }
        ),
        TourStep(
            R.string.tour_unlock_title, R.string.tour_unlock_body,
            prepare = { selectTab(R.id.nav_reducers) },
            target = { findInTab(R.id.nav_reducers, R.id.fab_unlock) }
        ),
        TourStep(
            R.string.tour_info_title, R.string.tour_info_body,
            prepare = { selectTab(R.id.nav_info) },
            target = { navItem(R.id.nav_info) }
        ),
        TourStep(
            R.string.tour_blocked_title, R.string.tour_blocked_body,
            prepare = { selectTab(R.id.nav_usage) }
        ),
    )

    private fun groupEditorSteps(find: (Int) -> View?): List<TourStep> = listOf(
        TourStep(R.string.tour_group_intro_title, R.string.tour_group_intro_body),
        TourStep(
            R.string.tour_group_apps_title, R.string.tour_group_apps_body,
            target = { find(R.id.btn_select_apps) }
        ),
        TourStep(
            R.string.tour_group_websites_title, R.string.tour_group_websites_body,
            target = { find(R.id.btn_select_websites) }
        ),
        TourStep(
            R.string.tour_group_hours_title, R.string.tour_group_hours_body,
            target = { find(R.id.btn_configure_schedule) }
        ),
        TourStep(
            R.string.tour_group_limit_title, R.string.tour_group_limit_body,
            target = { find(R.id.btn_configure_usage) }
        ),
        TourStep(
            R.string.tour_group_warning_title, R.string.tour_group_warning_body,
            target = { find(R.id.configure_warning_screen) }
        ),
        TourStep(
            R.string.tour_group_done_title, R.string.tour_group_done_body,
            target = { find(R.id.fab_save_group) }
        ),
    )
}
