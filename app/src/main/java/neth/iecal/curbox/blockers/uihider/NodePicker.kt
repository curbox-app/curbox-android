package neth.iecal.curbox.blockers.uihider

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import androidx.annotation.StringRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.BaseBlocker
import neth.iecal.curbox.blockers.uihider.script.Budget
import neth.iecal.curbox.blockers.uihider.script.Interpreter
import neth.iecal.curbox.blockers.uihider.script.Parser
import neth.iecal.curbox.blockers.uihider.script.ScriptError
import neth.iecal.curbox.blockers.uihider.script.Stmt
import neth.iecal.curbox.services.BaseBlockingService
import neth.iecal.curbox.services.NodePickerService
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider.UiHiderEditorFragment
import neth.iecal.curbox.utils.AntiUninstallBridge
import neth.iecal.curbox.utils.AppThemes
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * Lets the user point at a part of any app and turns it into a UI hider rule. It lives in the
 * accessibility service, since only that can read other apps and draw over them.
 *
 * The user drags a button around until the app shows the right screen, then taps the part to hide.
 * [WaysToFind] works out how a script can find that part again, and only offers what it has tested
 * on the real screen. The rule can be tried in the app before the script editor opens with it.
 *
 * Everything here runs on [worker], one thing at a time, because each question to the app in front
 * can take long. The overlay shows the results on the main thread.
 */
class NodePicker : BaseBlocker(), NodePickerOverlay.Listener {

    companion object {
        /** Shows the button that starts the picker. */
        const val ACTION_START = "neth.iecal.curbox.nodepicker.START"
        /** Starts picking right away. */
        const val ACTION_OPEN = "neth.iecal.curbox.nodepicker.OPEN"
        const val ACTION_STOP = "neth.iecal.curbox.nodepicker.STOP"

        private const val TAG = "NodePicker"
        /** A copy of the screen this old may no longer match what the user sees. */
        private const val FRESH_MS = 1_000L
        private const val MORE_TRIES = 3
        private const val TRY_AGAIN_MS = 300L
        private const val CHECK_PICK_MS = 600L
        private const val TRY_GAP_MS = 80L
        private const val TRY_BUDGET_MS = 150L
        private const val MAX_AROUND = 30
        private const val MAX_PARENTS = 6
        private const val MAX_WORDS_SHOWN = 40
    }

    private class Pick(
        /** What was picked and what it sits in, smallest first. */
        val sizes: List<ScreenNode>,
        val index: Int,
        val ways: List<WayToFind>,
        val wayIndex: Int
    ) {
        val node get() = sizes[index]
        val way get() = ways.getOrNull(wayIndex)
        val onlyThis = ways.indexOfFirst { it.isOnlyThis }
        val allLikeIt = ways.indexOfFirst { !it.isOnlyThis }

        /** Follows the picked thing while the app moves it. */
        var bounds: Rect = node.bounds
        var places: List<Rect> = way?.places.orEmpty()

        fun withWay(index: Int) = Pick(sizes, this.index, ways, index)
    }

    private class Aim(val x: Int, val y: Int, val isFirst: Boolean)

    private lateinit var service: BaseBlockingService
    private val main = Handler(Looper.getMainLooper())

    @OptIn(ExperimentalCoroutinesApi::class)
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private var scope: CoroutineScope? = null

    /** Set on the worker, but also taken down from the main thread when the service ends. */
    @Volatile private var overlay: NodePickerOverlay? = null

    // Only touched on the worker.
    private var screen: ScreenSnapshot? = null
    private var pick: Pick? = null
    private var checkJob: Job? = null
    private var tryJob: Job? = null

    /** Where the last tap was and the size of what it picked, to notice a second tap there. */
    private var lastTap: Aim? = null
    private var lastBounds: Rect? = null

    /** The newest point the finger slid to. Older ones are skipped while the worker is busy. */
    private val waitingAim = AtomicReference<Aim?>()

    fun setupBlocker(service: BaseBlockingService) {
        this.service = service
        scope?.cancel()
        scope = CoroutineScope(SupervisorJob() + worker)
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    fun setupReceivers() {
        val filter = IntentFilter().apply {
            addAction(ACTION_START)
            addAction(ACTION_OPEN)
            addAction(ACTION_STOP)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // The picker takes every touch, so no other app may open it.
            service.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            service.registerReceiver(receiver, filter)
        }
    }

    fun removeReceivers() {
        try { service.unregisterReceiver(receiver) } catch (_: Exception) {}
        // The worker may be busy and is about to end, so take the windows down from here.
        overlay?.hide()
        overlay = null
        scope?.cancel()
        scope = null
        stopNotification()
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_START -> onWorker { waitForUser() }
                ACTION_OPEN -> onStartPicking()
                ACTION_STOP -> onWorker { close() }
                // The picker sits above the lock screen, where it would catch the swipe to unlock.
                Intent.ACTION_SCREEN_OFF -> onWorker { if (overlay != null) waitForUser() }
            }
        }
    }

    // region What the user does

    override fun onStartPicking() = onWorker {
        overlay?.showReading()
        var screen = readScreen()
        // An app that is still opening often has no answer yet.
        repeat(MORE_TRIES) {
            if (screen != null) return@repeat
            delay(TRY_AGAIN_MS)
            screen = readScreen()
        }
        val app = screen?.packageName
        when {
            app == null -> {
                waitForUser()
                toast(R.string.node_picker_cannot_read)
            }
            isOwnApp(app) -> {
                waitForUser()
                toast(R.string.node_picker_open_other_app)
            }
            else -> {
                overlay().showPicker()
                checkPick()
            }
        }
    }

    override fun onUseApp() = onWorker { waitForUser() }

    override fun onClose() = onWorker { close() }

    override fun onAim(x: Int, y: Int, isFirst: Boolean) {
        val waiting = waitingAim.getAndUpdate { Aim(x, y, isFirst || it?.isFirst == true) }
        if (waiting == null) onWorker {
            val aim = waitingAim.getAndSet(null) ?: return@onWorker
            val old = screen
            // Reading again while the finger slides would make the marks lag behind it.
            val current = if (old == null || (aim.isFirst && old.ageMs > FRESH_MS)) readScreen() else old
            val node = current?.nodeAt(aim.x, aim.y)
            overlay?.mark(node?.takeIf { it.parent != null }?.bounds)
        }
    }

    override fun onPick(x: Int, y: Int, isTap: Boolean) = onWorker {
        val screen = screen ?: readScreen()
        val node = screen?.nodeAt(x, y)
        when {
            screen == null -> showNothing(R.string.node_picker_cannot_read)
            isOwnApp(screen.packageName) -> {
                waitForUser()
                toast(R.string.node_picker_open_other_app)
            }
            node == null -> showNothing(R.string.node_picker_nothing_here)
            node.parent == null -> showNothing(R.string.node_picker_one_piece)
            else -> {
                val sizes = screen.sizesAround(node)
                val tap = Aim(x, y, isFirst = true)
                val index = if (isTap && isSameSpot(tap)) {
                    (sizes.indexOfFirst { it.bounds == lastBounds } + 1) % sizes.size
                } else 0
                lastTap = tap.takeIf { isTap }
                select(screen, sizes, index)
                pick?.let { overlay?.keepClearOf(it.bounds) }
            }
        }
    }

    override fun onAimCancelled() = onWorker {
        waitingAim.set(null)
        markPick()
    }

    override fun onScreenTurned() = onWorker {
        if (tryJob == null && overlay != null) showNothing(R.string.node_picker_hint)
    }

    override fun onSmaller() = onWorker {
        val screen = screen ?: return@onWorker
        val pick = pick ?: return@onWorker
        if (pick.index > 0) {
            select(screen, pick.sizes, pick.index - 1)
        } else {
            val inside = biggestInside(pick.node) ?: return@onWorker
            select(screen, screen.sizesAround(inside), 0)
        }
    }

    override fun onBigger() = onWorker {
        val screen = screen ?: return@onWorker
        val pick = pick ?: return@onWorker
        if (pick.index < pick.sizes.lastIndex) select(screen, pick.sizes, pick.index + 1)
    }

    override fun onPickAround(index: Int) = onWorker {
        val screen = screen ?: return@onWorker
        val pick = pick ?: return@onWorker
        val node = around(pick.node).getOrNull(index)?.first ?: return@onWorker
        // Keeps the way back to the smaller things, so the Smaller button still leads there.
        val start = pick.sizes.first().takeIf { smallest -> smallest.withParents.any { it === node } } ?: node
        val sizes = screen.sizesAround(start, keep = node)
        select(screen, sizes, sizes.indexOf(node).coerceAtLeast(0))
    }

    override fun onAllLikeIt(all: Boolean) = onWorker {
        val pick = pick ?: return@onWorker
        useWay(if (all) pick.allLikeIt else pick.onlyThis)
    }

    override fun onUseWay(index: Int) = onWorker { useWay(index) }

    override fun onCopyWay(index: Int) = onWorker {
        pick?.ways?.getOrNull(index)?.let { copy(it.selector.toCode()) }
    }

    override fun onCopyFacts() = onWorker {
        pick?.let { copy(factsOf(it.node)) }
    }

    override fun onTry() = onWorker {
        val app = screen?.packageName ?: return@onWorker
        val program = Parser.parse(pick?.way?.selector?.toScript() ?: return@onWorker)
        checkJob?.cancel()
        tryJob?.cancel()
        overlay?.showTrying()
        tryJob = launchSafely {
            while (true) {
                overlay?.cover(runRule(program, app))
                delay(TRY_GAP_MS)
            }
        }
    }

    override fun onStopTrying() = onWorker {
        stopTrying()
        // The user may have gone anywhere in the app meanwhile, so look for the pick again.
        if (isPickStillThere()) showPick() else showNothing(R.string.node_picker_hint)
        checkPick()
    }

    override fun onMakeRule() = onWorker {
        val pick = pick ?: return@onWorker
        val app = screen?.packageName ?: return@onWorker
        val way = pick.way ?: return@onWorker
        val label = nameOf(pick.node)?.let { service.getString(R.string.node_picker_rule_name, it) }
            ?: service.getString(R.string.node_picker_rule_name_app, appName(app))
        service.startActivity(
            UiHiderEditorFragment.newRuleIntent(service, app, label, way.selector.toScript())
        )
        close()
    }

    // endregion

    /** Leaves the app to the user, with only the button on top. */
    private fun waitForUser() {
        stopTrying()
        checkJob?.cancel()
        forgetScreen()
        overlay().showButton()
    }

    private fun close() {
        stopTrying()
        checkJob?.cancel()
        forgetScreen()
        overlay?.hide()
        overlay = null
        stopNotification()
    }

    private fun overlay(): NodePickerOverlay =
        overlay ?: NodePickerOverlay(service, AppThemes.wrap(service), this).also { overlay = it }

    private fun stopNotification() {
        try {
            service.stopService(Intent(service, NodePickerService::class.java))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to stop the notification", e)
        }
    }

    // region Reading the screen

    private fun readScreen(): ScreenSnapshot? {
        // Android only forgets what it knew about the screen when an event tells it to.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) service.clearCache()
        val root = service.rootInActiveWindow
        forgetScreen()
        screen = root?.let(ScreenSnapshot::of)
        return screen
    }

    private fun forgetScreen() {
        // The pick is part of the copy, so it goes with it.
        pick = null
        screen?.close()
        screen = null
    }

    private fun isOwnApp(packageName: String) =
        packageName == service.packageName || AntiUninstallBridge.isCommitmentLock(service, packageName)

    private fun isSameSpot(tap: Aim): Boolean {
        val last = lastTap ?: return false
        val reach = ViewConfiguration.get(service).scaledTouchSlop * 3
        return abs(tap.x - last.x) <= reach && abs(tap.y - last.y) <= reach
    }

    private fun biggestInside(node: ScreenNode): ScreenNode? =
        node.children.flatMap { child ->
            // Something of the same size would look like nothing happened.
            if (child.bounds == node.bounds) listOfNotNull(biggestInside(child)) else listOf(child)
        }.filter { it.isVisible }.maxByOrNull { it.area }

    // endregion

    // region The pick

    private fun select(screen: ScreenSnapshot, sizes: List<ScreenNode>, index: Int) {
        val node = sizes[index]
        // Testing each way takes a moment, so show what was picked first.
        overlay?.mark(node.bounds)
        lastBounds = node.bounds
        val ways = WaysToFind.of(node, screen, screenWidth())
        pick = Pick(sizes, index, ways, ways.indexOfFirst { it.isOnlyThis }.coerceAtLeast(0))
        showPick()
    }

    private fun useWay(index: Int) {
        val pick = pick ?: return
        if (index !in pick.ways.indices) return
        this.pick = pick.withWay(index)
        showPick()
    }

    private fun showNothing(@StringRes text: Int) {
        pick = null
        lastTap = null
        overlay?.showNothingPicked(R.string.node_picker_hint_title, text)
    }

    private fun markPick() {
        overlay?.mark(pick?.bounds, pick?.places.orEmpty())
    }

    private fun showPick() {
        val pick = pick ?: return
        markPick()
        overlay?.show(
            PickedPanel(
                title = titleOf(pick.node),
                status = statusOf(pick),
                canGoSmaller = pick.index > 0 || biggestInside(pick.node) != null,
                canGoBigger = pick.index < pick.sizes.lastIndex,
                likeItCount = if (pick.onlyThis >= 0 && pick.allLikeIt >= 0) pick.ways[pick.allLikeIt].places.size else 0,
                isAllLikeIt = pick.way?.isOnlyThis == false,
                ways = pick.ways.map {
                    PickedPanel.Row(it.selector.toCode(), placesText(it.places.size), isChosen = it === pick.way)
                },
                facts = factsOf(pick.node),
                around = around(pick.node).map { (node, indent) ->
                    PickedPanel.Row(titleOf(node), node.id?.substringAfterLast('/'), node === pick.node, indent)
                }
            )
        )
    }

    /** Keeps the marks on the pick while the app moves, and drops it once it is gone. */
    private fun checkPick() {
        checkJob?.cancel()
        checkJob = launchSafely {
            while (true) {
                delay(CHECK_PICK_MS)
                val before = pick ?: continue
                val oldBounds = before.bounds
                val oldPlaces = before.places
                if (!isPickStillThere()) showNothing(R.string.node_picker_gone)
                else if (before.bounds != oldBounds || before.places != oldPlaces) markPick()
            }
        }
    }

    private fun isPickStillThere(): Boolean {
        val pick = pick ?: return false
        val info = pick.node.info
        if (!info.refresh() || !info.isVisibleToUser) return false
        pick.bounds = Rect().also(info::getBoundsInScreen)
        pick.way?.let { way ->
            val root = service.rootInActiveWindow ?: return false
            pick.places = try {
                WaysToFind.placesOf(way.selector, root, screenWidth())
            } finally {
                NodeFinder.recycle(root)
            }
        }
        return true
    }

    // endregion

    // region Trying a rule

    private fun stopTrying() {
        if (tryJob == null) return
        tryJob?.cancel()
        tryJob = null
        overlay?.stopTrying()
    }

    /** Runs the rule with the same engine that will run it later, and returns its covers. */
    private fun runRule(program: List<Stmt>, app: String): List<DrawCommand> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) service.clearCache()
        val root: AccessibilityNodeInfo = service.rootInActiveWindow ?: return emptyList()
        val metrics = service.resources.displayMetrics
        val globals = mapOf(
            "app" to app,
            "screen" to mapOf(
                "width" to metrics.widthPixels.toDouble(),
                "height" to metrics.heightPixels.toDouble()
            )
        )
        val budget = Budget(timeBudgetMs = TRY_BUDGET_MS)
        val runtime = UiHiderRuntime(service, root, budget, globals, scriptId = "picker", store = null)
        return try {
            if (root.packageName?.toString() != app) return emptyList()
            Interpreter(runtime, budget).run(program)
            runtime.drawCommands
        } catch (e: ScriptError) {
            Log.w(TAG, "The rule failed: ${e.message}")
            emptyList()
        } finally {
            runtime.finish()
            NodeFinder.recycle(root)
        }
    }

    // endregion

    // region Words for the panel

    private fun titleOf(node: ScreenNode): String {
        val kind = service.getString(kindOf(node))
        return nameOf(node)?.let { service.getString(R.string.node_picker_title, kind, it) } ?: kind
    }

    /** The words on it, or in it when it is one button. A whole list is not known by its first words. */
    private fun nameOf(node: ScreenNode): String? {
        val words = node.words ?: node.findWords().takeIf { node.info.isClickable && !node.isList }
        return words?.let(::shorten)
    }

    @StringRes
    private fun kindOf(node: ScreenNode): Int = when {
        node.info.isEditable -> R.string.node_picker_kind_text_box
        node.className.endsWith("WebView") -> R.string.node_picker_kind_web_page
        node.isList || node.info.isScrollable -> R.string.node_picker_kind_list
        node.info.isClickable || node.className.endsWith("Button") -> R.string.node_picker_kind_button
        node.className.endsWith("ImageView") || node.className.endsWith("Image") -> R.string.node_picker_kind_picture
        node.text != null -> R.string.node_picker_kind_text
        node.children.isNotEmpty() -> R.string.node_picker_kind_group
        else -> R.string.node_picker_kind_part
    }

    private fun statusOf(pick: Pick): String {
        val way = pick.way ?: return service.getString(R.string.node_picker_no_way)
        val covers = placesText(way.places.size)
        return if (way.selector.isBySpot) service.getString(R.string.node_picker_by_spot, covers) else covers
    }

    private fun placesText(count: Int) =
        service.resources.getQuantityString(R.plurals.node_picker_places, count, count)

    /** Named the way scripts name them, so they can be copied into one. */
    private fun factsOf(node: ScreenNode): String = buildString {
        appendLine("class: ${node.className}")
        node.id?.let { appendLine("id: $it") }
        node.text?.let { appendLine("text: $it") }
        node.desc?.let { appendLine("desc: $it") }
        appendLine("left: ${node.bounds.left}, top: ${node.bounds.top}")
        appendLine("width: ${node.bounds.width()}, height: ${node.bounds.height()}")
        appendLine("childCount: ${node.children.size}")
        val info = node.info
        val isTrue = listOf(
            "clickable" to info.isClickable,
            "scrollable" to info.isScrollable,
            "isList" to node.isList,
            "editable" to info.isEditable,
            "selected" to info.isSelected,
            "checked" to info.isChecked,
            "focused" to info.isFocused,
            "enabled" to info.isEnabled
        ).filter { it.second }.joinToString(", ") { it.first }
        append("true: $isTrue")
    }

    /** What [node] sits in, itself, and what is inside it, each with how far to indent it. */
    private fun around(node: ScreenNode): List<Pair<ScreenNode, Int>> {
        val parents = node.withParents.drop(1).filter { it.parent != null && it.isVisible }.take(MAX_PARENTS).toList().asReversed()
        return parents.mapIndexed { depth, parent -> parent to depth } +
            (node to parents.size) +
            node.children.filter { it.isVisible }.take(MAX_AROUND).map { it to parents.size + 1 }
    }

    private fun shorten(words: String): String {
        val line = words.trim().replace(Regex("\\s+"), " ")
        return if (line.length <= MAX_WORDS_SHOWN) line else line.take(MAX_WORDS_SHOWN).trimEnd() + "…"
    }

    private fun appName(packageName: String): String = try {
        val packages = service.packageManager
        packages.getApplicationLabel(packages.getApplicationInfo(packageName, 0)).toString()
    } catch (_: Exception) {
        packageName
    }

    // endregion

    private fun screenWidth() = service.resources.displayMetrics.widthPixels

    private fun copy(text: String) {
        val clipboard = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("script", text))
        // Newer Android versions say so themselves.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) toast(R.string.node_picker_copied)
    }

    private fun toast(@StringRes text: Int) {
        main.post { Toast.makeText(service, text, Toast.LENGTH_LONG).show() }
    }

    private fun onWorker(work: suspend () -> Unit) {
        launchSafely { work() }
    }

    /** A picker that fails must never take the accessibility service down with it. */
    private fun launchSafely(work: suspend CoroutineScope.() -> Unit): Job? = scope?.launch {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "The picker failed", t)
            CrashLogger(service).logNonFatalError(Exception(t))
        }
    }
}
