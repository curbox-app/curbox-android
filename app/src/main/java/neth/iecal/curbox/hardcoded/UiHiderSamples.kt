package neth.iecal.curbox.hardcoded

import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.uihider.script.InputKind
import neth.iecal.curbox.blockers.uihider.script.Parser
import neth.iecal.curbox.blockers.uihider.script.ScriptInput
import neth.iecal.curbox.blockers.uihider.script.inputs
import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.data.models.UiHiderScript

/** Goes first in every starter script, so the user can pick when it works. */
private val WHEN_TO_HIDE = """
    input isOnNow = schedule("When to hide", moreIsStricter=true)
    if not isOnNow { return }
""".trimIndent() + "\n\n"

/** Covers every post that has one of `pickedWords`. */
private val COVER_POSTS_WITH_WORDS = """
    lastPost = null
    for match in findAll(hasWord=pickedWords) {
        # Climb from the words to the whole post, which sits right inside a list.
        post = match
        list = match.parent()
        while list != null and not list.isList and not list.scrollable {
            post = list
            list = list.parent()
        }
        # A page that scrolls as one piece has no posts, so only cover the words.
        if list != null and not list.isList and list.childCount == 1 { post = match }

        # The words may still be off the screen while the top of their post is already on it.
        if list != null and post.visible {
            # Two matches in one post would cover it twice.
            if lastPost == null or post.top != lastPost.top or post.left != lastPost.left {
                top = max(post.top, list.top)
                # Hidden posts can fill the screen, so let swipes through to scroll past them.
                draw(post.left, top, post.width, min(post.bottom, list.bottom) - top, touch=false)
            }
            lastPost = post
        }
    }
""".trimIndent()

/** Covers every button named after one of `pickedWords`. */
private val COVER_BUTTONS_WITH_WORDS = """
    for match in findAll(hasWord=pickedWords) {
        name = match.text
        if name == null or name == "" { name = match.desc }

        # The name often sits in a label inside the button.
        button = match
        steps = 0
        while button != null and not button.clickable and steps < 3 {
            button = button.parent()
            steps = steps + 1
        }

        # A button is small and has a short name. A post that only mentions the word does not.
        if match.visible and len(name) <= 40 and button != null and button.clickable and button.height < screen.height * 0.15 {
            button.hide(key="button " + button.left + " " + button.top)
        }
    }
""".trimIndent()

/** Finds the feed on any screen, so a rule can work in apps it knows nothing about. */
private val FIND_FEED = """
    fn findFeed() {
        # In a chat the message box is at the bottom, and the list holds the messages.
        for box in findAll(editable=true) {
            if box.visible and box.top > screen.height / 2 { return null }
        }
        feed = null
        feedHeight = 0
        for list in findAll(isList=true) {
            height = min(list.bottom, screen.height) - max(list.top, 0)
            isWide = list.width > screen.width / 2
            isOnScreen = list.visible and list.left >= 0 and list.right <= screen.width
            if isOnScreen and isWide and height > screen.height * 0.35 {
                # Tabs are often a list of pages with the feed inside, so take the inner one. A row
                # of videos inside the feed is much shorter than the feed.
                if feed == null or height > feedHeight * 0.7 {
                    feed = list
                    feedHeight = height
                }
            }
        }
        return feed
    }
""".trimIndent() + "\n\n"

/**
 * Instagram tests different layouts on different accounts, and each one renames some views. These
 * helpers find what every known layout shares, so the Instagram scripts work on all of them.
 */
private val INSTAGRAM_HELPERS = """
    fn isOnScreen(node) {
        if node == null or not node.visible { return false }
        return node.right > 0 and node.left < screen.width
    }

    # Other tabs stay in the tree off screen, so only take the copy that is showing.
    fn findOnScreen(viewId) {
        for node in findAll(id="com.instagram.android:id/" + viewId) {
            if isOnScreen(node) { return node }
        }
        return null
    }

    # The Home tab is renamed in some layouts, so measure the bar from tabs every layout has.
    # Screens opened on top of a tab hide the bar, which also ends the scripts there.
    fn findBottomBar() {
        for tabId in ["profile_tab", "search_tab", "direct_tab"] {
            barTab = findOnScreen(tabId)
            if barTab != null { return barTab }
        }
        return null
    }

    # The stories row has had an id in some layouts and only a description in others.
    fn findStoriesRow() {
        row = findOnScreen("reels_tray_container")
        if row != null { return row }
        for node in findAll(desc="reels tray container") {
            if isOnScreen(node) { return node }
        }
        return null
    }
""".trimIndent()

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
        id = "posts_with_words",
        label = "Hide posts with words you pick",
        isEnabled = false,
        source = """
            input pickedApps = apps("Apps to look in", runIn=true, moreIsStricter=true)
            input pickedWords = words("Words to hide", moreIsStricter=true)
        """.trimIndent() + "\n" + WHEN_TO_HIDE + COVER_POSTS_WITH_WORDS
    ),

    UiHiderScript(
        id = "only_posts_with_words",
        label = "Only show posts with words you pick",
        isEnabled = false,
        source = """
            input pickedApps = apps("Apps to look in", runIn=true, moreIsStricter=true)
            input pickedWords = words("Words to keep")
        """.trimIndent() + "\n" + WHEN_TO_HIDE + FIND_FEED + """
            feed = findFeed()
            if feed != null {
                for post in feed.children() {
                    if post.visible and not hasWord(post.subtreeText(20, 3000), pickedWords) {
                        top = max(post.top, feed.top)
                        draw(post.left, top, post.width, min(post.bottom, feed.bottom) - top, touch=false)
                    }
                }
            }
        """.trimIndent()
    ),

    UiHiderScript(
        id = "search_words",
        label = "Stop searches for words you pick",
        isEnabled = false,
        source = """
            input pickedApps = apps("Apps to look in", runIn=true, moreIsStricter=true)
            input pickedWords = words("Words to stop", moreIsStricter=true)
        """.trimIndent() + "\n" + WHEN_TO_HIDE + """
            fn isSearchBox(node) {
                # A message box is at the bottom, and a search box is at the top.
                if not node.visible or node.bottom > screen.height * 0.35 { return false }
                if node.editable { return true }
                if node.id == null { return false }
                for name in ["search", "query", "url"] {
                    if containsIgnoreCase(node.id, name) { return true }
                }
                return false
            }

            for box in findAll(hasWord=pickedWords) {
                if isSearchBox(box) {
                    bottom = screen.height
                    # Leave the keyboard alone, so the words can be erased.
                    if box.editable and box.focused { bottom = screen.height * 0.6 }
                    draw(0, box.bottom, screen.width, bottom - box.bottom, key="results")
                    return
                }
            }
        """.trimIndent()
    ),

    UiHiderScript(
        id = "sponsored_posts",
        label = "Hide ads and suggested posts",
        isEnabled = false,
        source = """
            input pickedApps = apps("Apps to look in", runIn=true, moreIsStricter=true)
            input pickedWords = words("Words that mark them", default=["Sponsored", "Promoted", "Suggested for you", "Suggested posts", "Recommended for you", "People you may know"], moreIsStricter=true)
        """.trimIndent() + "\n" + WHEN_TO_HIDE + COVER_POSTS_WITH_WORDS
    ),

    UiHiderScript(
        id = "buttons_with_words",
        label = "Hide buttons you pick",
        isEnabled = false,
        source = """
            input pickedApps = apps("Apps to look in", runIn=true, moreIsStricter=true)
            input pickedWords = words("Names of the buttons", moreIsStricter=true)
        """.trimIndent() + "\n" + WHEN_TO_HIDE + COVER_BUTTONS_WITH_WORDS
    ),

    UiHiderScript(
        id = "buy_buttons",
        label = "Hide buy buttons at night",
        isEnabled = false,
        source = """
            input pickedApps = apps("Shopping apps", runIn=true, moreIsStricter=true)
            input pickedWords = words("Names of the buttons", default=["Buy", "Buy now", "Add to cart", "Add to bag", "Add to basket", "Checkout", "Place order", "Place your order"], moreIsStricter=true)
            input isOnNow = schedule("When to hide", default=["21:00-07:00"], moreIsStricter=true)
            if not isOnNow { return }
        """.trimIndent() + "\n\n" + COVER_BUTTONS_WITH_WORDS
    ),

    UiHiderScript(
        id = "like_counts",
        label = "Hide like and view counts",
        isEnabled = false,
        source = """
            input pickedApps = apps("Apps to look in", runIn=true, moreIsStricter=true)
            input pickedWords = words("What to stop counting", default=["likes", "views", "followers", "following", "subscribers", "comments", "reposts"], moreIsStricter=true)
        """.trimIndent() + "\n" + WHEN_TO_HIDE + """
            for node in findAll() {
                label = node.text
                if label == null or label == "" { label = node.desc }
                if label != null and len(label) <= 40 and matchesRegex(label, "[0-9]") and node.visible {
                    # Many apps show the number alone, next to a heart or a speech bubble.
                    if matchesRegex(label, "^[0-9][0-9.,]* ?[KMBkmb]?$") or hasWord(label, pickedWords) {
                        node.hide(touch=false)
                    }
                }
            }
        """.trimIndent()
    ),

    UiHiderScript(
        id = "screen_part",
        label = "Cover a part of the screen",
        isEnabled = false,
        source = """
            input pickedApps = apps("Apps to use this in", runIn=true, moreIsStricter=true)
            input part = choice("Part to cover", ["Bottom", "Top", "Left side", "Right side", "Middle"])
            input amount = number("How much of the screen, out of 100", default=10, min=1, max=100, moreIsStricter=true)
        """.trimIndent() + "\n" + WHEN_TO_HIDE + """
            wide = screen.width * amount / 100
            tall = screen.height * amount / 100
            if part == "Bottom" { draw(0, screen.height - tall, screen.width, tall, key="part") }
            if part == "Top" { draw(0, 0, screen.width, tall, key="part") }
            if part == "Left side" { draw(0, 0, wide, screen.height, key="part") }
            if part == "Right side" { draw(screen.width - wide, 0, wide, screen.height, key="part") }
            if part == "Middle" { draw(0, (screen.height - tall) / 2, screen.width, tall, key="part") }
        """.trimIndent()
    ),

    UiHiderScript(
        id = "faded_apps",
        label = "Fade apps so they look dull",
        isEnabled = false,
        source = """
            input pickedApps = apps("Apps to fade", runIn=true, moreIsStricter=true)
            input strength = choice("How faded", ["A little", "Half", "A lot"], default="Half")
        """.trimIndent() + "\n" + WHEN_TO_HIDE + """
            # The first two digits say how much of the gray to mix in.
            color = "#80808080"
            if strength == "A little" { color = "#4D808080" }
            if strength == "A lot" { color = "#CC808080" }
            draw(0, 0, screen.width, screen.height, color=color, touch=false, key="fade")
        """.trimIndent()
    ),

    UiHiderScript(
        id = "forced_breaks",
        label = "Take a break every few minutes",
        isEnabled = false,
        source = """
            input pickedApps = apps("Apps to take breaks from", runIn=true, moreIsStricter=true)
            input useMinutes = number("Minutes you can use them", default=10, min=1, max=180)
            input breakMinutes = number("Minutes of break", default=5, min=1, max=180)
        """.trimIndent() + "\n" + WHEN_TO_HIDE + """
            # Follows the clock, so leaving the app does not start the minutes again.
            if now.minutes % (useMinutes + breakMinutes) >= useMinutes {
                draw(0, 0, screen.width, screen.height, key="break")
            }
        """.trimIndent()
    ),

    UiHiderScript(
        id = "pages_with_words",
        label = "Cover pages with words you pick",
        isEnabled = false,
        source = """
            input pickedApps = apps("Apps to look in", runIn=true, moreIsStricter=true)
            input pickedWords = words("Words to look for", moreIsStricter=true)
        """.trimIndent() + "\n" + WHEN_TO_HIDE + """
            for match in findAll(hasWord=pickedWords) {
                if match.visible {
                    # The top stays open, since most apps keep their back button there.
                    top = screen.height * 0.12
                    draw(0, top, screen.width, screen.height - top, key="page")
                    return
                }
            }
        """.trimIndent()
    ),

    UiHiderScript(
        id = "bedtime_curtain",
        label = "Slowly cover apps at bedtime",
        isEnabled = false,
        source = """
            input pickedApps = apps("Apps to cover", runIn=true, moreIsStricter=true)
            input startTime = time("Start at", default="22:00")
            input slowMinutes = number("Minutes until all of it is covered", default=30, min=1, max=180)
            input endTime = time("Stop at", default="06:00")

            # 1440 is a day in minutes. This also works when the night goes past midnight.
            nightLength = (endTime - startTime + 1440) % 1440
            minutesIn = (now.minutes - startTime + 1440) % 1440

            if minutesIn < nightLength {
                part = min((minutesIn + 1) / slowMinutes, 1)
                draw(0, 0, screen.width, screen.height * part, key="curtain")
            }
        """.trimIndent()
    ),

    UiHiderScript(
        id = "scroll_limit",
        label = "Cover the feed after some scrolling",
        isEnabled = false,
        source = """
            input pickedApps = apps("Apps to limit", runIn=true, moreIsStricter=true)
            input scrollMinutes = number("Minutes of scrolling a day in each app", default=10, min=1, max=240)
        """.trimIndent() + "\n\n" + FIND_FEED + """
            if load(app + " day") != now.day {
                save(app + " day", now.day)
                save(app + " count", 0)
            }
            count = load(app + " count")

            # Only a minute with some scrolling in it counts, and only once.
            if event.scrolled and load(app + " last") != now.minutes {
                save(app + " last", now.minutes)
                count = count + 1
                save(app + " count", count)
            }

            if count > scrollMinutes {
                feed = findFeed()
                if feed != null { draw(feed.left, feed.top, feed.width, feed.height, key="feed") }
            }
        """.trimIndent()
    ),

    UiHiderScript(
        id = "ig_feed",
        packageName = "com.instagram.android",
        label = "Instagram: hide home feed except following tab",
        isEnabled = false,
        source = WHEN_TO_HIDE + INSTAGRAM_HELPERS + "\n\n" + """
            fn isHomeShowing() {
                # One layout gives Home its own pager with a feed picker and a For you tab.
                if findOnScreen("merged_feed_view_pager") != null { return true }
                # The classic layout selects either the Home tab or only its icon.
                for homeId in ["feed_tab", "feed_switcher"] {
                    homeTab = findOnScreen(homeId)
                    if homeTab != null {
                        if homeTab.selected { return true }
                        homeIcon = homeTab.find(id="com.instagram.android:id/tab_icon", selected=true)
                        if homeIcon != null and homeIcon.visible { return true }
                    }
                }
                return false
            }

            if app != "com.instagram.android" {
                return
            }

            nav = findBottomBar()
            stories = findStoriesRow()
            if nav == null or (stories == null and not isHomeShowing()) {
                return
            }

            # The layout with a feed picker keeps Following inside Home, so only the picked
            # label tells them apart. Instagram has no named string for it, so this is English.
            for picked in findAll(id="com.instagram.android:id/tab_title", selected=true) {
                if isOnScreen(picked) and picked.text == "Following" {
                    return
                }
            }

            # Keep the top bar and stories. Once they scroll away, hide the whole tab.
            pager = findOnScreen("swipeable_tab_view_pager")
            if pager == null {
                return
            }
            y = pager.top
            topBar = findOnScreen("news_tab")
            if topBar != null {
                y = max(y, topBar.bottom)
            }
            if stories != null {
                y = max(y, stories.bottom)
            }
            height = nav.top - y
            if height > 0 {
                draw(0, y, screen.width, height, key="instagram-home-feed")
            }
        """.trimIndent()
    ),

    UiHiderScript(
        id = "ig_explore",
        packageName = "com.instagram.android",
        label = "Instagram: hide explore feed",
        isEnabled = false,
        source = WHEN_TO_HIDE + INSTAGRAM_HELPERS + "\n\n" + """
            if app != "com.instagram.android" {
                return
            }

            nav = findBottomBar()
            search = findOnScreen("action_bar_search_edit_text")
            if nav == null or search == null {
                return
            }

            # The grid mixes two kinds of tiles, so either one shows it is up.
            if findOnScreen("grid_card_layout_container") == null and findOnScreen("image_preview") == null {
                return
            }

            # Keep the search bar so searching still works.
            y = search.bottom
            height = nav.top - y
            if height > 0 {
                draw(0, y, screen.width, height, key="instagram-explore")
            }
        """.trimIndent()
    ),

    UiHiderScript(
        id = "yt_video_thingies",
        packageName = "com.google.android.youtube",
        label = "YouTube: hide everything except the video",
        isEnabled = false,
        source = WHEN_TO_HIDE + """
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
        source = WHEN_TO_HIDE + """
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
        source = WHEN_TO_HIDE + """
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
        source = WHEN_TO_HIDE + """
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
        source = WHEN_TO_HIDE + """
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

/** True when a script can't do anything until the user picks something for one of its variables. */
fun UiHiderConfig.needsPicks(script: UiHiderScript): Boolean {
    val picked = inputValues[script.id].orEmpty()
    val inputs = runCatching { Parser.parse(script.source).inputs() }.getOrDefault(emptyList())
    return inputs.any { it.isMissing(it.resolve(picked[it.name])) }
}

/** What each rule for any app is good for, since its name alone can't say. */
val UIHIDER_PRESET_HINTS: Map<String, Int> = mapOf(
    "posts_with_words" to R.string.ui_hider_hint_posts_with_words,
    "only_posts_with_words" to R.string.ui_hider_hint_only_posts_with_words,
    "search_words" to R.string.ui_hider_hint_search_words,
    "sponsored_posts" to R.string.ui_hider_hint_sponsored_posts,
    "buttons_with_words" to R.string.ui_hider_hint_buttons_with_words,
    "buy_buttons" to R.string.ui_hider_hint_buy_buttons,
    "like_counts" to R.string.ui_hider_hint_like_counts,
    "screen_part" to R.string.ui_hider_hint_screen_part,
    "faded_apps" to R.string.ui_hider_hint_faded_apps,
    "forced_breaks" to R.string.ui_hider_hint_forced_breaks,
    "pages_with_words" to R.string.ui_hider_hint_pages_with_words,
    "bedtime_curtain" to R.string.ui_hider_hint_bedtime_curtain,
    "scroll_limit" to R.string.ui_hider_hint_scroll_limit
)

/** Every app a script runs in: its own, and the ones picked for its variables that say `runIn`. */
fun UiHiderScript.packagesToRunIn(
    inputs: List<ScriptInput>,
    picked: Map<String, List<String>>
): Set<String> = (inputs.filter { it.runIn }.flatMap { it.resolve(picked[it.name]) } + packageName)
    .filterTo(LinkedHashSet()) { it.isNotBlank() }

/** What "Add a variable" puts into a script. */
val UIHIDER_INPUT_SAMPLES: Map<InputKind, String> = linkedMapOf(
    InputKind.APPS to """input pickedApps = apps("Apps to use this in", runIn=true)""",
    InputKind.WORDS to """input pickedWords = words("Words to look for")""",
    InputKind.SCHEDULE to """input isOnNow = schedule("When to hide")""",
    InputKind.TIME to """input startTime = time("Start at", default="22:00")""",
    InputKind.NUMBER to """input amount = number("How many", default=3, min=1, max=10)""",
    InputKind.TOGGLE to """input isStrict = toggle("Hide more")""",
    InputKind.CHOICE to """input action = choice("What to do", ["Cover it", "Go back"])""",
    InputKind.TEXT to """input title = text("Title to look for")"""
)
