package neth.iecal.curbox.utils

import android.view.accessibility.AccessibilityNodeInfo

class AccessibilityHelper {
    companion object {
        private const val WEB_VIEW_CLASS = "android.webkit.WebView"

        // Firefox's address bar is about 20 nodes in, and its whole tabs screen is about 60.
        private const val MAX_WALKED_NODES = 150

        fun findElementById(node: AccessibilityNodeInfo?, id: String?): AccessibilityNodeInfo? {
            if (node == null) return null
            var targetNode: AccessibilityNodeInfo? = null
            if(node.viewIdResourceName == id) return node
            // Android's finder only knows app resource ids like "app:id/url_bar". Jetpack Compose
            // test tags, like Firefox's "ADDRESSBAR_URL_BOX", never match it and must be walked to.
            if (id != null && !id.contains(":id/")) return findByWalking(node, id)
            try {
                targetNode = node.findAccessibilityNodeInfosByViewId(id!!)[0]
            } catch (e: Exception) {
            }
            return targetNode
        }

        fun findWebView(root: AccessibilityNodeInfo): AccessibilityNodeInfo? =
            walk(root) { it.className == WEB_VIEW_CLASS && it.isVisibleToUser }

        private fun findByWalking(root: AccessibilityNodeInfo, id: String): AccessibilityNodeInfo? =
            walk(root) { it.viewIdResourceName == id }

        // Breadth first, since toolbars sit near the top. Web pages are skipped: they hold most of
        // the nodes, and a page could give one of its elements the same id.
        private fun walk(
            root: AccessibilityNodeInfo,
            matches: (AccessibilityNodeInfo) -> Boolean
        ): AccessibilityNodeInfo? {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < MAX_WALKED_NODES) {
                val node = queue.removeFirst()
                visited++
                if (matches(node)) return node
                if (node.className == WEB_VIEW_CLASS) continue
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.add(it) }
                }
            }
            return null
        }
    }
}
