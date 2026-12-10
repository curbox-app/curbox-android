package neth.iecal.curbox.hardcoded

import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.data.models.UiHiderScript

/**
 * Starter scripts shipped (disabled) with UIHider, including a worked Instagram example. View-id
 * selectors may need adjusting as target apps update their layouts.
 *
 * Notes on the selectors used here:
 *  - `appString("res_name")` resolves a string resource by name from the target app, so scripts that
 *    match localized content descriptions stay locale-independent.
 *  - A class-index hierarchy walk can be expressed with the `find(path="ClassName[0]>...")` selector,
 *    which descends to the n-th child of a given class.
 */
val DEFAULT_UIHIDER_SCRIPTS: List<UiHiderScript> = listOf(

    UiHiderScript(
        id = "ig_feed",
        packageName = "com.instagram.android",
        label = "Instagram: hide home feed except following tab",
        isEnabled = false,
        source = """
            if app != "com.instagram.android" {
                return
            }

            top = find(id="com.instagram.android:id/reels_tray_container")
            nav = find(id="com.instagram.android:id/feed_tab")
            if nav == null or not nav.visible {
                return
            }

            # Instagram may select either the Home container or only its icon.
            homeIcon = nav.find(id="com.instagram.android:id/tab_icon", selected=true)
            homeSelected = nav.selected or (homeIcon != null and homeIcon.visible)
            if not homeSelected {
                return
            }

            y = load("feed_top")
            if top != null and top.visible {
                y = top.bottom
                save("feed_top", y)
            }
            if y != null {
                height = nav.top - y
                if height > 0 {
                    draw(0, y, screen.width, height, key="instagram-home-feed")
                }
            }
        """.trimIndent()
    ),

    UiHiderScript(
        id = "ig_explore",
        packageName = "com.instagram.android",
        label = "Instagram: hide explore feed",
        isEnabled = false,
        source = """
            # The the first grid item
            view = find(id="com.instagram.android:id/grid_card_layout_container")
            nav = find(id="com.instagram.android:id/feed_tab")

            if view != null and view.visible and nav != null and nav.visible {
                # Ensure anchors are within the visible screen bounds
                    y = view.top
                    height = nav.top - y
                    if height > 0 {
                        draw(0, y, screen.width, height)
                    }
                
            }
        """.trimIndent()
    ),

    UiHiderScript(
        id = "yt_video_thingies",
        packageName = "com.google.android.youtube",
        label = "YouTube: hide everything except the video",
        isEnabled = false,
        source = """
            # Only hide the copy on screen, never one left behind in the tree.
            for watch in findAll(id="com.google.android.youtube:id/watch_list") {
                if watch.visible {
                    hide(watch)
                }
            }
        """.trimIndent()
    ),

    UiHiderScript(
        id = "yt_video_everything_except_results",
        packageName = "com.google.android.youtube",
        label = "YouTube: hide feed, allow search results",
        isEnabled = false,
        source = """
            # The logo stays in the tree on the home tabs even after the top bar scrolls away.
            # Search results, the You tab, and the watch page do not have it.
            if find(id="com.google.android.youtube:id/youtube_logo") == null {
                return
            }

            # YouTube keeps empty copies of the feed off screen, so pick the one on screen.
            feed = null
            for list in findAll(id="com.google.android.youtube:id/results") {
                if list.visible {
                    feed = list
                }
            }
            if feed == null {
                return
            }

            # Cut a hole for the mini player so the video the user picked stays reachable.
            mini = find(id="com.google.android.youtube:id/floaty_bar_controls_view")
            if mini == null or not mini.visible {
                hide(feed)
                return
            }
            holeTop = clamp(mini.top, feed.top, feed.bottom)
            holeBottom = clamp(mini.bottom, feed.top, feed.bottom)
            draw(feed.left, feed.top, feed.width, holeTop - feed.top)
            draw(feed.left, holeTop, mini.left - feed.left, holeBottom - holeTop)
            draw(mini.right, holeTop, feed.right - mini.right, holeBottom - holeTop)
            draw(feed.left, holeBottom, feed.width, feed.bottom - holeBottom)
        """.trimIndent()
    ),

    UiHiderScript(
        id = "x_feed_but_allow_following",
        packageName = "com.twitter.android",
        label = "X: hide 'For You', allow Following",
        isEnabled = false,
        source = """
            if app != "com.twitter.android" {
                return
            }
            forYou = appString("guide_tab_title_for_you")
            if forYou != null and find(desc=forYou, selected=true) != null {
                list = find(id="android:id/list")
                if list != null {
                    hide(list)
                }
            }
        """.trimIndent()
    ),

    UiHiderScript(
        id = "snapchat_stories",
        packageName = "com.snapchat.android",
        label = "Snapchat: Hide stories",
        isEnabled = false,
        source = """
            tab_title = find(path="android.widget.TextView[0]")
            if tab_title != null and tab_title.text == appString("plus_default_tab_stories_title"){
                back()
            }
        """.trimIndent()
    ),

    UiHiderScript(
        id = "pinterest_home_feed",
        packageName = "com.pinterest",
        label = "Pinterest: hide home feed",
        isEnabled = false,
        source = """
            if app != "com.pinterest" {
                return
            }

            home = find(id="com.pinterest:id/bottom_nav_home_icon", selected=true)
            feed = find(id="com.pinterest:id/home_feed_container")
            if home != null and home.visible and feed != null and feed.visible {
                height = home.top - feed.top
                if height > 0 {
                    draw(0, feed.top, screen.width, height)
                }
            }
        """.trimIndent()
    )
)

val DEFAULT_UIHIDER_SCRIPT_IDS: Set<String> = DEFAULT_UIHIDER_SCRIPTS.mapTo(HashSet()) { it.id }

fun isPresetUiHiderScript(id: String): Boolean = id in DEFAULT_UIHIDER_SCRIPT_IDS

/**
 * Older versions persisted the preset scripts inside [UiHiderConfig.scripts]. Strip them out,
 * keeping only their enabled state, so presets always take their source from code.
 */
fun UiHiderConfig.normalized(): UiHiderConfig {
    val legacyPresets = scripts.filter { it.id in DEFAULT_UIHIDER_SCRIPT_IDS }
    if (legacyPresets.isEmpty()) return this
    return copy(
        scripts = scripts.filterNot { it.id in DEFAULT_UIHIDER_SCRIPT_IDS },
        enabledPresetIds = (enabledPresetIds + legacyPresets.filter { it.isEnabled }.map { it.id }).distinct()
    )
}

/** Preset scripts (with the user's enabled state) followed by the user's own scripts. */
fun UiHiderConfig.allScripts(): List<UiHiderScript> {
    val config = normalized()
    return DEFAULT_UIHIDER_SCRIPTS.map { it.copy(isEnabled = it.id in config.enabledPresetIds) } + config.scripts
}
