package neth.iecal.curbox.blockers.uihider

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import neth.iecal.curbox.blockers.uihider.script.Budget
import neth.iecal.curbox.blockers.uihider.script.ScriptError

/** In a path, stands for every child of a class instead of one of them. */
private const val EVERY = "[*]"

/** One way for a script to find something, such as `findAll(id="com.app:id/feed")`. */
data class NodeSelector(
    val parts: Map<String, String>,
    /** When set, it only looks inside the things found this way. */
    val inside: Map<String, String>? = null,
    /** How many steps to climb from what it finds, such as from a name to the row it is on. */
    val climb: Int = 0
) {
    /** True when it counts its way to a spot, which breaks once the app moves things around. */
    val isBySpot get() = "path" in parts

    val isEveryRow get() = parts["path"]?.contains(EVERY) == true
    val isSlow get() = "hasWord" in parts

    /** Finds it the way a script would. The caller owns the result. */
    fun findAll(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val budget = Budget()
        val found = if (inside == null) {
            NodeFinder.findAll(root, parts) { budget.countNode() }
        } else {
            NodeFinder.findAll(root, inside) { budget.countNode() }.flatMap { box ->
                try {
                    NodeFinder.findAll(box, parts) { budget.countNode() }
                } finally {
                    NodeFinder.recycle(box)
                }
            }
        }
        return if (climb == 0) found else found.mapNotNull(::climbFrom)
    }

    private fun climbFrom(start: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var current = start
        repeat(climb) {
            val parent = current.parent
            NodeFinder.recycle(current)
            current = parent ?: return null
        }
        return current
    }

    /** One line to use in a script of one's own. */
    fun toCode(): String {
        val start = inside?.let { "find(${toArguments(it)})." }.orEmpty()
        return if (climb == 0) "${start}findAll(${toArguments(parts)})"
        else "${start}find(${toArguments(parts)})${".parent()".repeat(climb)}"
    }

    /** A whole script that covers everything this finds. */
    fun toScript(): String = buildString {
        if (isBySpot) appendLine("# This counts its way to a spot, so an update to the app can break it.")
        if (inside == null) {
            appendLine("for item in findAll(${toArguments(parts)}) {")
        } else {
            appendLine("for box in findAll(${toArguments(inside)}) {")
            appendLine("    for item in box.findAll(${toArguments(parts)}) {")
        }
        val indent = if (inside == null) "    " else "        "
        if (climb > 0) {
            appendLine("$indent# Climb from the words to everything around them.")
            appendLine("${indent}for step in 0..$climb {")
            appendLine("$indent    if item != null { item = item.parent() }")
            appendLine("$indent}")
        }
        // Apps keep hidden copies of a screen beside the one that shows, so those are left out.
        val isFound = if (climb > 0) "item != null and " else ""
        appendLine("${indent}if ${isFound}item.visible and item.right > 0 and item.left < screen.width {")
        appendLine("$indent    item.hide()")
        appendLine("$indent}")
        if (inside != null) appendLine("    }")
        append("}")
    }

    private fun toArguments(parts: Map<String, String>) =
        parts.entries.joinToString(", ") { (key, value) -> "$key=\"${escape(value)}\"" }

    private fun escape(value: String) = value
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\t", "\\t")
}

/** A selector that was tested on this screen, with every place it finds. */
class WayToFind(val selector: NodeSelector, val places: List<Rect>) {
    val isOnlyThis get() = places.size == 1
}

/**
 * Works out how a script can find something the user picked. Each way is tested on the real screen
 * with the same search scripts use, since some apps don't answer to an ID or words they do show.
 */
object WaysToFind {

    private const val MAX_WORDS_LENGTH = 60
    private const val MAX_NAMES_INSIDE = 2
    private val WORD_KEYS = listOf("desc", "text", "hasWord")

    /** The most reliable way comes first. Empty when no script can find [node] again. */
    fun of(node: ScreenNode, screen: ScreenSnapshot, screenWidth: Int): List<WayToFind> {
        val ways = ArrayList<WayToFind>()
        for (selector in candidates(node, screen)) {
            // Looks at everything on the screen, so only when nothing faster works.
            if (selector.isSlow && ways.any { it.isOnlyThis }) continue
            var findsNode = false
            val places = search(selector, screen.root.info, screenWidth) { if (it == node.info) findsNode = true }
            // Counting every row of a list with one row only repeats the way to that row.
            if (findsNode && !(selector.isEveryRow && places.size == 1)) ways.add(WayToFind(selector, places))
        }
        return ways
    }

    /** Every place on the screen where [selector] finds something the user can see. */
    fun placesOf(selector: NodeSelector, root: AccessibilityNodeInfo, screenWidth: Int): List<Rect> =
        search(selector, root, screenWidth) {}

    private inline fun search(
        selector: NodeSelector,
        root: AccessibilityNodeInfo,
        screenWidth: Int,
        onFound: (AccessibilityNodeInfo) -> Unit
    ): List<Rect> {
        val found = try {
            selector.findAll(root)
        } catch (_: ScriptError) {
            return emptyList() // Too much to look through, which would stop a script as well.
        }
        val places = LinkedHashSet<Rect>()
        for (info in found) {
            val bounds = Rect().also(info::getBoundsInScreen)
            if (info.isVisibleToUser && !bounds.isEmpty && bounds.right > 0 && bounds.left < screenWidth) {
                onFound(info)
                places.add(bounds)
            }
            NodeFinder.recycle(info)
        }
        return places.toList()
    }

    private fun candidates(node: ScreenNode, screen: ScreenSnapshot): Set<NodeSelector> {
        val byName = listOfNotNull(node.id?.let { NodeSelector(mapOf("id" to it)) })
        val byWords = byWords(node, screen) + byWordsInside(node, screen)
        // Words with a number in them, like "3 new messages", are often gone sooner than the spot.
        val (changing, lasting) = byWords.partition { way -> WORD_KEYS.any { way.parts[it]?.any(Char::isDigit) == true } }
        return (byName + lasting + bySpot(node, screen) + changing).toSet()
    }

    private fun byWords(node: ScreenNode, screen: ScreenSnapshot, climb: Int = 0): List<NodeSelector> {
        // The same words can show up elsewhere in the app, so stay close when there is no ID to go by.
        val around = node.withParents.drop(1).firstOrNull { it.parent != null && screen.hasUniqueId(it) }
        val inside = around?.id?.takeIf { node.id == null }?.let { mapOf("id" to it) }
        return listOf("desc" to node.desc, "text" to node.text).flatMap { (key, words) ->
            if (words == null || words.length > MAX_WORDS_LENGTH) return@flatMap emptyList()
            // Slow, but works in apps that don't answer a search for words.
            val slow = mapOf("hasWord" to words, "class" to node.className)
            listOfNotNull(
                node.id?.let { NodeSelector(mapOf("id" to it, key to words), climb = climb) },
                inside?.let { NodeSelector(mapOf(key to words), it, climb) },
                NodeSelector(mapOf(key to words), climb = climb),
                inside?.let { NodeSelector(slow, it, climb) },
                NodeSelector(slow, climb = climb)
            )
        }
    }

    /**
     * Rows of a list often say nothing about themselves, and counting to one finds another after
     * scrolling. The name on the row stays with it, so start there and climb.
     */
    private fun byWordsInside(node: ScreenNode, screen: ScreenSnapshot): List<NodeSelector> {
        if (node.words != null) return emptyList()
        // A thing this full is not known by any one of the names in it.
        if (node.isList || node.info.isScrollable) return emptyList()
        val names = node.withWordsInside().take(MAX_NAMES_INSIDE)
        return names.flatMap { (name, depth) -> byWords(name, screen, climb = depth) } +
            names.mapNotNull { (name, depth) -> name.id?.let { NodeSelector(mapOf("id" to it), climb = depth) } }
    }

    /**
     * Counts the way down to [node], from the closest things around it that have an ID. The fewer
     * steps it takes, the fewer changes to the app can break it.
     */
    private fun bySpot(node: ScreenNode, screen: ScreenSnapshot): List<NodeSelector> {
        val around = node.withParents.drop(1).filter { it.parent != null && it.id != null }.toList()
        val starts = listOfNotNull(around.firstOrNull(screen::hasUniqueId), around.firstOrNull())
            .distinct()
            .ifEmpty { listOf(screen.root) }
        return starts.flatMap { start ->
            val steps = node.withParents.takeWhile { it !== start }.toList().asReversed()
            val inside = start.id?.takeIf { start.parent != null }?.let { mapOf("id" to it) }
            listOfNotNull(steps.map { it.pathSegment }, toEveryRow(steps)).map { path ->
                NodeSelector(mapOf("path" to path.joinToString(">")), inside)
            }
        }
    }

    /** The same way down, but into every row of the list it goes through. Null when nothing repeats. */
    private fun toEveryRow(steps: List<ScreenNode>): List<String>? {
        fun twins(step: ScreenNode) = step.parent?.children.orEmpty().count { it.className == step.className }
        val repeating = steps.filter { twins(it) > 1 }
        val row = repeating.lastOrNull { it.parent?.isList == true } ?: repeating.maxByOrNull(::twins) ?: return null
        return steps.map { if (it === row) it.className + EVERY else it.pathSegment }
    }
}
