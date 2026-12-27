package neth.iecal.curbox.blockers.uihider

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo

/** One thing on the screen, as it was when the screen was read. */
class ScreenNode(
    /** Still asks the app when used, so keep it off the main thread. */
    val info: AccessibilityNodeInfo,
    val parent: ScreenNode?
) {
    val children = ArrayList<ScreenNode>()

    val bounds = Rect().also(info::getBoundsInScreen)
    val className: String = info.className?.toString().orEmpty()
    val id: String? = info.viewIdResourceName?.takeIf { it.isNotEmpty() }
    val text: String? = info.text?.toString()?.takeIf { it.isNotBlank() }
    val desc: String? = info.contentDescription?.toString()?.takeIf { it.isNotBlank() }
    val isVisible = info.isVisibleToUser && !bounds.isEmpty
    val isList = info.collectionInfo != null
    val drawingOrder = info.drawingOrder

    val words get() = desc ?: text
    val area get() = bounds.width().toLong() * bounds.height()

    /** This, then everything it sits in, from the inside out. */
    val withParents get() = generateSequence(this) { it.parent }

    /** The first words shown in this or anything inside it. */
    fun findWords(): String? = words ?: withWordsInside().firstOrNull()?.first?.words

    /** What shows words inside this, in reading order, each with how many steps down it is. */
    fun withWordsInside(depth: Int = 1): List<Pair<ScreenNode, Int>> = children.filter { it.isVisible }.flatMap {
        if (it.words != null) listOf(it to depth) else it.withWordsInside(depth + 1)
    }

    /** Where a script finds this among its parent's children, as in `Button[1]`. */
    val pathSegment: String
        get() {
            val twins = parent?.children?.filter { it.className == className } ?: listOf(this)
            return "$className[${twins.indexOf(this)}]"
        }
}

/**
 * A frozen copy of the app in front. Asking the app about each thing is slow and the answers change
 * while it moves, so the picker reads the screen once and then only works with the copy.
 */
class ScreenSnapshot private constructor(val packageName: String, private val nodes: List<ScreenNode>) {

    val root = nodes.first()

    private val takenAt = SystemClock.uptimeMillis()
    val ageMs get() = SystemClock.uptimeMillis() - takenAt

    private val idCounts: Map<String, Int> =
        nodes.filter { it.isVisible }.mapNotNull { it.id }.groupingBy { it }.eachCount()

    fun hasUniqueId(node: ScreenNode) = node.id != null && idCounts[node.id] == 1

    /**
     * What the user most likely means at this point: the front most thing that shows something.
     * Apps often lay large empty views over the whole screen, so those only count as a last resort.
     */
    fun nodeAt(x: Int, y: Int): ScreenNode? {
        val found = ArrayList<ScreenNode>()
        collectInnermost(root, x, y, found)
        return found.firstOrNull { it.words != null || it.area < root.area * LARGE_PART }
            ?: found.minByOrNull { it.area }
    }

    /** Collects what holds the point without anything inside it that does too, front most first. */
    private fun collectInnermost(node: ScreenNode, x: Int, y: Int, found: MutableList<ScreenNode>): Boolean {
        var isInChild = false
        for (child in node.children.asReversed().sortedByDescending { it.drawingOrder }) {
            if (collectInnermost(child, x, y, found)) isInChild = true
        }
        if (isInChild) return true
        if (!node.isVisible || !node.bounds.contains(x, y)) return false
        found.add(node)
        return true
    }

    /**
     * [node] and what it sits in, one for each size, smallest first. Covering either of two things
     * with the same size looks the same, so the one that is easier to find again stands for both,
     * unless it is [keep]. The whole window is left out, since no script can look for it.
     */
    fun sizesAround(node: ScreenNode, keep: ScreenNode? = null): List<ScreenNode> =
        node.withParents.filter { it.parent != null && it.isVisible }
            .groupBy { it.bounds }.values
            .map { sameSize -> sameSize.find { it === keep } ?: sameSize.maxByOrNull(::easeOfFinding)!! }

    private fun easeOfFinding(node: ScreenNode) = when {
        hasUniqueId(node) -> 3
        node.id != null -> 2
        node.words != null -> 1
        else -> 0
    }

    /** Nothing from this copy may ask the app anything after this. */
    fun close() = nodes.forEach { NodeFinder.recycle(it.info) }

    companion object {
        private const val MAX_NODES = 6_000
        private const val MAX_DEPTH = 150
        /** A slow app still gives a useful copy of what it answered by then. */
        private const val MAX_READ_MS = 3_000L
        private const val LARGE_PART = 0.4

        /** Reads everything under [root], which the copy then owns. */
        fun of(root: AccessibilityNodeInfo): ScreenSnapshot {
            val stopAt = SystemClock.uptimeMillis() + MAX_READ_MS
            val nodes = ArrayList<ScreenNode>()

            fun read(info: AccessibilityNodeInfo, parent: ScreenNode?, depth: Int) {
                val node = ScreenNode(info, parent)
                nodes.add(node)
                parent?.children?.add(node)
                if (depth >= MAX_DEPTH) return
                for (i in 0 until info.childCount) {
                    if (nodes.size >= MAX_NODES || SystemClock.uptimeMillis() > stopAt) return
                    info.getChild(i)?.let { read(it, node, depth + 1) }
                }
            }

            read(root, null, 0)
            return ScreenSnapshot(root.packageName?.toString().orEmpty(), nodes)
        }
    }
}
