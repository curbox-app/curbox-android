package neth.iecal.curbox.hardcoded

import android.view.accessibility.AccessibilityEvent
import neth.iecal.curbox.data.models.ReelAppData

class ReelAppConfig {
    companion object {
        const val INSTAGRAM_PACKAGE = "com.instagram.android"
        const val INSTAGRAM_DM_REEL_MARKER = "\u001Fcurbox:instagram_dm_inbox:\u001F"
        const val INSTAGRAM_HOME_FEED_MARKER = "\u001Fcurbox:instagram_home_feed:\u001F"

        /** Marks the script report line that carries the reel position, such as a recycler row. */
        const val REEL_POSITION_MARKER = "\u001Fcurbox:reel_position:\u001F"

        private fun isOnScreenFunction() = """
            fn isOnScreen(node) {
                if node == null or not node.visible { return false }
                return node.right > 0 and node.left < screen.width and
                    node.bottom > 0 and node.top < screen.height
            }
        """.trimIndent()

        private fun instagramScript(packageName: String) = """
            ${isOnScreenFunction()}

            # Hidden copies stay in the tree, such as the Reels tab under a reel opened from Explore.
            fn findOnScreen(viewId) {
                for node in findAll(id="$packageName:id/" + viewId) {
                    if isOnScreen(node) { return node }
                }
                return null
            }

            # Searching inside a reel page misses its children, so match window wide nodes by bounds.
            fn findInPage(page, viewId) {
                for node in findAll(id="$packageName:id/" + viewId) {
                    # Ad controls can overflow the page a little, so match by centre.
                    if isOnScreen(node) and node.cy >= page.top and node.cy <= page.bottom {
                        return node
                    }
                }
                return null
            }

            # The newer Home screen plays reels in its For you tab, inside the Feed and For you pager.
            fn isInHomeFeed(viewer) {
                parent = viewer.parent()
                steps = 0
                while parent != null and steps < 8 {
                    if parent.id == "$packageName:id/merged_feed_view_pager" { return true }
                    parent = parent.parent()
                    steps = steps + 1
                }
                return false
            }

            # The pager keeps its neighbours attached, so only the page that fills it is current.
            fn findFullPage(viewer) {
                for overlay in findAll(id="$packageName:id/clips_item_overlay_component") {
                    if overlay.visible and overlay.h >= viewer.h * 0.99 { return overlay }
                }
                return null
            }

            viewer = findOnScreen("clips_viewer_view_pager")
            if viewer == null { return null }

            prefix = ""
            if findOnScreen("reply_bar_container_scroll_view") != null { prefix = "$INSTAGRAM_DM_REEL_MARKER" }
            if isInHomeFeed(viewer) { prefix = prefix + "$INSTAGRAM_HOME_FEED_MARKER" }

            # A blank result keeps the reel screen active while a swipe is in progress.
            page = findFullPage(viewer)
            if page == null { return prefix }
            if findInPage(page, "clips_ufi_component") == null { return null }

            # The first line must stay the author because the counter dedupes by it.
            author = findInPage(page, "clips_author_username")
            if author == null or author.text == null { return prefix }
            comparator = author.text
            caption = findInPage(page, "clips_caption_component")
            if caption != null { comparator = comparator + "\n" + caption.subtreeText(4, 4000) }
            for countId in ["comment_count", "repost_count", "save_count"] {
                count = findInPage(page, countId)
                if count != null and count.text != null { comparator = comparator + "\n" + count.text }
            }

            # Each lookup is a separate read, so a swipe that started meanwhile can mix two reels.
            if findFullPage(viewer) == null { return prefix }
            return prefix + comparator
        """.trimIndent()

        private fun instagramData(packageName: String) = ReelAppData(
            scriptSource = instagramScript(packageName),
            // Seekbar updates keep content events flowing, so a dropped scroll event cannot hide a reel.
            eventType = AccessibilityEvent.TYPE_VIEW_SCROLLED or
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            pagerClassName = "androidx.viewpager.widget.ViewPager"
        )

        private fun youtubeScript(packageName: String) = """
            ${isOnScreenFunction()}

            # The recycler keeps its neighbours attached while scrolling, so only the page that fills it is current.
            fn findFullPage(viewer) {
                for page in viewer.children() {
                    if page.visible and page.h >= viewer.h * 0.99 { return page }
                }
                return null
            }

            viewer = find(id="$packageName:id/reel_recycler")
            if not isOnScreen(viewer) { return null }

            page = findFullPage(viewer)
            if page == null { return "" }

            # The first line must stay the author because the counter dedupes by it.
            channel = page.find(descContains="Go to channel")
            author = "?"
            if channel != null and channel.desc != null { author = channel.desc }

            # Scroll events carry no item index, but YouTube stores the reel row on each page.
            row = page.rowIndex
            content = page.find(id="$packageName:id/reel_player_page_content")
            if content == null { content = page }
            text = content.subtreeText(32, 20000)
            if row == null { return author + "\n" + text }
            return "$REEL_POSITION_MARKER" + str(row) + "\n" + author + "\n" + text
        """.trimIndent()

        private fun facebookScript() = """
            ${isOnScreenFunction()}

            # Facebook strips view IDs and translates labels, so a reel is known by its shape:
            # following the first child of a page leads to a video frame that covers it.
            # Posts in the news feed start with a small header instead.
            # Facebook can leave a page pushed partly sideways, so the frame may be narrower.
            fn isReelPage(page) {
                if not isOnScreen(page) or page.w < screen.width * 0.9 { return false }
                node = page
                for depth in range(8) {
                    node = node.child(0)
                    if node == null or node.w < page.w * 0.5 or node.h < page.h * 0.5 { return false }
                    if node.class == "android.widget.FrameLayout" { return true }
                }
                return false
            }

            fn findViewer() {
                for list in findAll(class="androidx.recyclerview.widget.RecyclerView") {
                    if isOnScreen(list) and list.w >= screen.width * 0.9 and list.h >= screen.height * 0.7 {
                        for page in list.children() {
                            if isReelPage(page) { return list }
                        }
                    }
                }
                return null
            }

            # The Reels tab shows a strip of the next reel, so the current page does not fill the list.
            fn findCurrentPage(viewer) {
                for page in viewer.children() {
                    if isReelPage(page) and page.h >= viewer.h * 0.85 { return page }
                }
                return null
            }

            fn findAuthor(content) {
                # Links and hashtags are buttons too, but only the author repeats its text as description.
                for button in content.findAll(class="android.widget.Button") {
                    if button.text != null and button.text == button.desc { return button.text }
                }
                # Group reels and ads use plain text instead, placed right beside the profile photo.
                for node in content.findAll() {
                    if node.text != null {
                        # Right to left languages mirror the page, so measure from the nearest side.
                        inset = min(node.left - content.left, content.right - node.right)
                        if inset > content.w * 0.05 and inset < content.w * 0.2 { return node.text }
                    }
                }
                return null
            }

            viewer = findViewer()
            if viewer == null {
                # Older Facebook versions label the reel screen instead.
                if isOnScreen(find(desc="Reels tab details")) { return "" }
                return null
            }

            # A blank result keeps the reel screen active while a swipe is in progress.
            page = findCurrentPage(viewer)
            if page == null { return "" }

            # The first line must stay the author because the counter dedupes by it.
            content = page.child(0)
            if content == null { return "" }
            author = findAuthor(content)
            if author == null { return "" }
            if content.desc == null { return author }
            return author + "\n" + content.desc
        """.trimIndent()

        private fun snapchatScript() = """
            ${isOnScreenFunction()}

            # Spotlight videos also play inside Discover. Their like button sits directly on the page.
            swiping = false
            for like in findAll(id="com.snapchat.android:id/favorite") {
                page = like.parent()
                if isOnScreen(like) and page != null {
                    if page.w >= screen.width * 0.8 and page.h >= screen.height * 0.7 {
                        comparator = ""
                        sound = ""
                        for node in page.children() {
                            if node.text != null { comparator = comparator + node.text + "\n" }
                            if node.class == "android.widget.LinearLayout" { sound = node.subtreeText(2, 200) }
                        }
                        # Some videos have no author or caption, so the sound helps tell them apart.
                        return comparator + sound
                    }
                    swiping = true
                }
            }
            # A blank result keeps the reel screen active while a swipe is in progress.
            if swiping or isOnScreen(find(id="com.snapchat.android:id/spotlight_container")) { return "" }

            # Stories draw their own controls, which Android cannot look up by ID. Walking the whole
            # window is too slow, so only search the page that fills the screen.
            for page in root().children() {
                if page.class == "android.widget.FrameLayout" and isOnScreen(page) and
                    page.w >= screen.width * 0.95 and page.h >= screen.height * 0.7 {
                    title = null
                    date = null
                    hasLike = false
                    hasSubscribe = false
                    for node in page.findAll() {
                        if node.id == "chrome_title" { title = node.text }
                        if node.id == "chrome_subtitle" { date = node.text }
                        if node.id == "context_vertical_actions/context_vertical_action_favorite" { hasLike = true }
                        if node.id == "context_chrome_header/chrome_subscribe_button" { hasSubscribe = true }
                    }
                    if title != null {
                        # Shows have a like button. The date tells two episodes of one show apart.
                        if hasLike and date != null { return title + "\n" + date }
                        # Creator stories offer a subscribe button. Every snap has the same title, so a story counts once.
                        if hasLike or hasSubscribe { return title }
                    }
                }
            }
            # Ads and stories of friends have neither button, so they do not count.
            return null
        """.trimIndent()

        // Both viewers preload neighbouring pages. The first match can belong to a hidden video.
        private fun visibleTextFunction() = """
            fn visibleText(viewId) {
                for node in findAll(id=app + ":id/" + viewId) {
                    if isOnScreen(node) and node.text != null { return node.text }
                }
                return ""
            }
        """.trimIndent()

        val reelData: Map<String, ReelAppData> = mapOf(
            INSTAGRAM_PACKAGE to instagramData(INSTAGRAM_PACKAGE),
            "com.myinsta.android" to instagramData("com.myinsta.android"),

            "com.instagram.lite" to ReelAppData(
                scriptSource = """
                    ${isOnScreenFunction()}

                    reel = find(path="android.widget.FrameLayout[0]>androidx.recyclerview.widget.RecyclerView[0]>android.view.ViewGroup[0]>android.view.ViewGroup[0]")
                    if not isOnScreen(reel) or reel.h < screen.height * 0.8 { return null }

                    if event.fromIndex < 0 { return "" }
                    return "position:" + str(event.fromIndex)
                """.trimIndent(),
                eventType = AccessibilityEvent.TYPE_VIEW_SCROLLED or
                    AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                deduplicateComparators = false,
                initialComparator = "position:0"
            ),

            "com.google.android.youtube" to ReelAppData(
                scriptSource = youtubeScript("com.google.android.youtube"),
                comparisonResultCleanser = ::cleanYouTubeComparator,
                eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                    AccessibilityEvent.TYPE_VIEW_SCROLLED,
                positionMarker = REEL_POSITION_MARKER
            ),
            "app.revanced.android.youtube" to ReelAppData(
                scriptSource = youtubeScript("app.revanced.android.youtube"),
                comparisonResultCleanser = ::cleanYouTubeComparator,
                eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                    AccessibilityEvent.TYPE_VIEW_SCROLLED,
                positionMarker = REEL_POSITION_MARKER
            ),
            "app.morphe.android.youtube" to ReelAppData(
                scriptSource = youtubeScript("app.morphe.android.youtube"),
                comparisonResultCleanser = ::cleanYouTubeComparator,
                eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                    AccessibilityEvent.TYPE_VIEW_SCROLLED,
                positionMarker = REEL_POSITION_MARKER
            ),

            "com.facebook.katana" to ReelAppData(
                scriptSource = facebookScript(),
                eventType = AccessibilityEvent.TYPE_VIEW_SCROLLED or
                    AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                pagerClassName = "androidx.recyclerview.widget.RecyclerView"
            ),

            "com.snapchat.android" to ReelAppData(
                scriptSource = snapchatScript(),
                comparisonResultCleanser = ::cleanSnapchatComparator,
                eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                countsFirstReel = true
            ),

            "tv.danmaku.bili" to ReelAppData(
                scriptSource = """
                    ${isOnScreenFunction()}
                    ${visibleTextFunction()}

                    pager = find(id="tv.danmaku.bili:id/story_view_pager")
                    if not isOnScreen(pager) { return null }
                    for page in findAll(id="tv.danmaku.bili:id/video_controller") {
                        if isOnScreen(page) and page.h >= pager.h * 0.99 {
                            author = visibleText("name")
                            title = visibleText("title")
                            if author == "" or title == "" { return "" }
                            return author + "\n" + title
                        }
                    }
                    return null
                """.trimIndent(),
                eventType = AccessibilityEvent.TYPE_VIEW_SCROLLED or
                    AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
                    AccessibilityEvent.TYPE_VIEW_SELECTED,
                countsFirstReel = true
            ),

            "com.xingin.xhs" to ReelAppData(
                scriptSource = """
                    ${isOnScreenFunction()}
                    ${visibleTextFunction()}

                    # The full-screen player has an obfuscated ID. Photo notes lack this control.
                    fn hasPlayer(label) {
                        for page in findAll(desc=label) {
                            if isOnScreen(page) and page.w >= screen.width * 0.9 and
                                page.h >= screen.height * 0.95 { return true }
                        }
                        return false
                    }

                    author = visibleText("matrixNickNameView")
                    if author == "" { return null }
                    if not hasPlayer("暂停") and not hasPlayer("播放") { return null }
                    title = visibleText("noteContentText")
                    # The feed can move between the separate author and caption lookups.
                    if title == "" or visibleText("matrixNickNameView") != author { return "" }
                    return author + "\n" + title
                """.trimIndent(),
                eventType = AccessibilityEvent.TYPE_VIEW_SCROLLED or
                    AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
                countsFirstReel = true
            ),

            "com.zhiliaoapp.musically" to ReelAppData(
                scriptSource = """
                    ${isOnScreenFunction()}

                    viewer = find(id="com.zhiliaoapp.musically:id/view_pager_layout_wrapper")
                    video = find(id="com.zhiliaoapp.musically:id/long_press_layout")
                    # TikTok reports the video node as hidden even while its full screen viewer is visible.
                    if not isOnScreen(viewer) or video == null { return null }
                    if viewer.w < screen.width * 0.9 or viewer.h < screen.height * 0.75 {
                        return null
                    }

                    commentEditor = find(class="android.widget.EditText")
                    if isOnScreen(commentEditor) and commentEditor.top > screen.height * 0.6 {
                        return null
                    }

                    comparator = ""
                    author = find(id="com.zhiliaoapp.musically:id/title")
                    if isOnScreen(author) {
                        comparator = comparator + author.subtreeText(2, 1000)
                    }

                    sound = find(id="com.zhiliaoapp.musically:id/p89")
                    if isOnScreen(sound) {
                        comparator = comparator + sound.subtreeText(4, 2000)
                    }
                    return comparator
                """.trimIndent(),
                eventType = AccessibilityEvent.TYPE_VIEW_SCROLLED or
                    AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
            )
        )

        private val SNAPCHAT_VIEW_COUNT = Regex("[0-9][0-9.,]*[KMB]?")

        /**
         * The view count changes over time, and opening a long caption replaces its shortened end,
         * so neither can identify a video.
         */
        private fun cleanSnapchatComparator(value: String): String = value.lines()
            .map { it.trim() }
            .filterNot { it.isEmpty() || SNAPCHAT_VIEW_COUNT.matches(it) }
            .joinToString("\n") { it.take(30) }

        private fun cleanYouTubeComparator(value: String): String {
            val compact = value.replace("\n", "")
            if (compact.contains("PostPostPostlike") || compact.length <= 15) return ""
            return compact.replace("Video Progress", "")
                .replace("Tap to watch live", "")
                .replace("Go to channel", "")
                .replace("soundVideo ProgressSearchMoreHomeHomeShortsShortsCreateSubscriptions", "")
                .replace("soundSearchMoreHomeHomeShortsShortsCreateSubscriptions", "")
        }
    }
}
