package neth.iecal.curbox.blockers.uihider

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.transition.Fade
import android.transition.TransitionManager
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.annotation.StringRes
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.databinding.ItemNodePickerRowBinding
import neth.iecal.curbox.databinding.OverlayNodePickerButtonBinding
import neth.iecal.curbox.databinding.OverlayNodePickerPanelBinding
import neth.iecal.curbox.services.BaseBlockingService
import kotlin.math.abs
import kotlin.math.hypot

/** What the panel says about the thing the user picked. */
class PickedPanel(
    val title: String,
    val status: String,
    val canGoSmaller: Boolean,
    val canGoBigger: Boolean,
    /** How many places look like it, or 0 when there is nothing to choose between. */
    val likeItCount: Int,
    val isAllLikeIt: Boolean,
    val ways: List<Row>,
    val facts: String,
    val around: List<Row>
) {
    class Row(val text: String, val note: String?, val isChosen: Boolean, val indent: Int = 0)
}

/**
 * What the picker shows over other apps. There are three windows:
 *  - a button to drag around while the user gets the app ready,
 *  - a see through one over the whole screen, which marks what is picked and catches touches,
 *  - a panel to change the pick and make a rule from it.
 *
 * Can be called from any thread. The [Listener] is always called on the main thread.
 *
 * [themed] has the colors of the theme the user picked, which a service does not have by itself.
 */
class NodePickerOverlay(
    private val service: BaseBlockingService,
    private val themed: Context,
    private val listener: Listener
) {

    interface Listener {
        fun onStartPicking()
        fun onUseApp()
        fun onClose()
        /** The finger is down at this point, so show what it would pick. */
        fun onAim(x: Int, y: Int, isFirst: Boolean)
        /** [isTap] is false when the finger slid there. */
        fun onPick(x: Int, y: Int, isTap: Boolean)
        /** Android took the touch, for example to go back. */
        fun onAimCancelled()
        fun onScreenTurned()
        fun onSmaller()
        fun onBigger()
        fun onAllLikeIt(all: Boolean)
        fun onUseWay(index: Int)
        fun onCopyWay(index: Int)
        fun onCopyFacts()
        fun onPickAround(index: Int)
        fun onTry()
        fun onStopTrying()
        fun onMakeRule()
    }

    private companion object {
        /** Above where Android shows short messages, which the button would cover. */
        const val BUTTON_START_DP = 180
        const val PANEL_MAX_WIDTH_DP = 480
        /** Leaves an app's row of tabs free, since those are often what the user wants to hide. */
        const val PANEL_BOTTOM_DP = 80
        /** Shorter screens, such as a phone on its side, have no room to spare. */
        const val TALL_SCREEN_DP = 600
        const val DETAILS_PART = 0.35f
        const val DETAILS_MIN_DP = 96
        const val INDENT_DP = 10
        const val MAX_INDENT = 8
    }

    private val windowManager = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val main = Handler(Looper.getMainLooper())

    private var button: OverlayNodePickerButtonBinding? = null
    private var marks: Marks? = null
    private var panel: OverlayNodePickerPanelBinding? = null

    /** From the middle and from the bottom, kept so the button comes back where the user left it. */
    private var buttonX = 0
    private var buttonY = dp(BUTTON_START_DP)
    private var isPanelAtTop = false
    private var isShowingDetails = false
    private var canChooseHowMany = false

    fun showButton() = onMain {
        removePicker()
        if (button == null) addButton()
        button?.textLabel?.setText(R.string.node_picker_begin)
    }

    /** Says that the tap on the button worked, since a busy app can take seconds to answer. */
    fun showReading() = onMain { button?.textLabel?.setText(R.string.node_picker_reading) }

    /** Lets the user pick, starting with nothing picked. */
    fun showPicker() = onMain {
        removeButton()
        if (marks == null) addMarks()
        if (panel == null) addPanel()
        marks?.setTouchable(true)
        showHint(R.string.node_picker_hint_title, R.string.node_picker_hint)
    }

    /** Shows a rule at work. Touches reach the app, so the user can look around in it. */
    fun showTrying() = onMain {
        marks?.setTouchable(false)
        marks?.mark(null, emptyList())
        panel?.run {
            TransitionManager.beginDelayedTransition(card, Fade())
            textTitle.setText(R.string.node_picker_trying_title)
            textStatus.setText(R.string.node_picker_trying)
            groupPicked.isVisible = false
            groupMore.isVisible = false
            groupRule.isVisible = true
            btnTry.setText(R.string.node_picker_back)
            btnTry.setOnClickListener { listener.onStopTrying() }
        }
    }

    /** Goes back from [showTrying] to picking. Follow it with [show] or [showNothingPicked]. */
    fun stopTrying() = onMain {
        marks?.cover(emptyList())
        marks?.setTouchable(true)
    }

    fun cover(commands: List<DrawCommand>) = onMain { marks?.cover(commands) }

    /** Marks what is picked, or what would be, with everything else the rule would cover. */
    fun mark(picked: Rect?, others: List<Rect> = emptyList()) = onMain { marks?.mark(picked, others) }

    /** Moves the panel to the other side if it hides more of [bounds] than it would there. */
    fun keepClearOf(bounds: Rect) = onMain {
        val view = panel?.root ?: return@onMain
        // The panel gets its new height with the next layout.
        view.post {
            val screenHeight = service.resources.displayMetrics.heightPixels
            val bottom = screenHeight - panelBottom()
            val hiddenAtTop = minOf(bounds.bottom, view.height) - maxOf(bounds.top, 0)
            val hiddenAtBottom = minOf(bounds.bottom, bottom) - maxOf(bounds.top, bottom - view.height)
            val hiddenHere = if (isPanelAtTop) hiddenAtTop else hiddenAtBottom
            val hiddenThere = if (isPanelAtTop) hiddenAtBottom else hiddenAtTop
            if (hiddenHere > 0 && hiddenThere < hiddenHere) movePanel()
        }
    }

    fun showNothingPicked(@StringRes title: Int, @StringRes text: Int) = onMain {
        marks?.mark(null, emptyList())
        showHint(title, text)
    }

    fun show(picked: PickedPanel) = onMain {
        panel?.run {
            if (!groupPicked.isVisible) TransitionManager.beginDelayedTransition(card, Fade())
            textTitle.text = picked.title
            textStatus.text = picked.status
            groupPicked.isVisible = true
            btnSmaller.isEnabled = picked.canGoSmaller
            btnBigger.isEnabled = picked.canGoBigger

            canChooseHowMany = picked.likeItCount > 0
            btnAllLikeIt.text = service.getString(R.string.node_picker_all_like_it, picked.likeItCount)
            groupHowMany.check(if (picked.isAllLikeIt) R.id.btn_all_like_it else R.id.btn_only_this)

            groupRule.isVisible = picked.ways.isNotEmpty()
            btnTry.setText(R.string.node_picker_try)
            btnTry.setOnClickListener { listener.onTry() }

            groupMore.isVisible = true
            btnDetails.isVisible = true
            textWaysTitle.isVisible = picked.ways.isNotEmpty()
            fillRows(listWays, picked.ways, listener::onUseWay, listener::onCopyWay)
            textFacts.text = picked.facts
            fillRows(listAround, picked.around, listener::onPickAround)
            renderDetails()
        }
    }

    fun hide() = onMain {
        removeButton()
        removePicker()
    }

    private fun showHint(@StringRes title: Int, @StringRes text: Int) {
        panel?.run {
            TransitionManager.beginDelayedTransition(card, Fade())
            textTitle.setText(title)
            textStatus.setText(text)
            groupPicked.isVisible = false
            groupRule.isVisible = false
            groupMore.isVisible = true
            btnDetails.isVisible = false
        }
    }

    // region Windows

    @SuppressLint("ClickableViewAccessibility")
    private fun addButton() {
        val binding = OverlayNodePickerButtonBinding.inflate(LayoutInflater.from(themed))
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            x = buttonX
            y = buttonY
        }
        val slop = ViewConfiguration.get(service).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var isDragging = false
        binding.root.setOnClickListener { listener.onStartPicking() }
        binding.root.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    isDragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (!isDragging && hypot(dx, dy) > slop) isDragging = true
                    if (isDragging) {
                        val screen = service.resources.displayMetrics
                        val maxX = ((screen.widthPixels - view.width) / 2).coerceAtLeast(0)
                        val maxY = (screen.heightPixels - view.height).coerceAtLeast(0)
                        params.x = (buttonX + dx.toInt()).coerceIn(-maxX, maxX)
                        params.y = (buttonY - dy.toInt()).coerceIn(0, maxY)
                        updateWindow(view, params)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    buttonX = params.x
                    buttonY = params.y
                    if (!isDragging && event.actionMasked == MotionEvent.ACTION_UP) view.performClick()
                }
            }
            true
        }
        binding.btnClose.setOnClickListener { listener.onClose() }
        windowManager.addView(binding.root, params)
        button = binding
    }

    private fun addMarks() {
        val view = Marks()
        windowManager.addView(view, marksParams(isTouchable = true))
        marks = view
    }

    private fun marksParams(isTouchable: Boolean) = coverLayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        if (isTouchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
    )

    private fun addPanel() {
        val binding = OverlayNodePickerPanelBinding.inflate(LayoutInflater.from(themed))
        binding.btnMove.setOnClickListener { movePanel() }
        binding.btnClose.setOnClickListener { listener.onClose() }
        binding.btnSmaller.setOnClickListener { listener.onSmaller() }
        binding.btnBigger.setOnClickListener { listener.onBigger() }
        binding.btnOnlyThis.setOnClickListener { listener.onAllLikeIt(false) }
        binding.btnAllLikeIt.setOnClickListener { listener.onAllLikeIt(true) }
        binding.btnCopyFacts.setOnClickListener { listener.onCopyFacts() }
        binding.btnMakeRule.setOnClickListener { listener.onMakeRule() }
        binding.btnUseApp.setOnClickListener { listener.onUseApp() }
        binding.btnDetails.setOnClickListener {
            isShowingDetails = !isShowingDetails
            TransitionManager.beginDelayedTransition(binding.card, Fade())
            binding.renderDetails()
        }
        windowManager.addView(binding.root, panelParams())
        panel = binding
    }

    private fun panelParams() = WindowManager.LayoutParams(
        minOf(service.resources.displayMetrics.widthPixels, dp(PANEL_MAX_WIDTH_DP)),
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = (if (isPanelAtTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL
        y = if (isPanelAtTop) 0 else panelBottom()
    }

    private fun panelBottom(): Int = if (isTallScreen()) dp(PANEL_BOTTOM_DP) else 0

    private fun isTallScreen() = service.resources.configuration.screenHeightDp >= TALL_SCREEN_DP

    private fun movePanel() {
        isPanelAtTop = !isPanelAtTop
        panel?.root?.let { updateWindow(it, panelParams()) }
    }

    private fun removeButton() {
        button?.root?.let(::removeWindow)
        button = null
    }

    private fun removePicker() {
        panel?.root?.let(::removeWindow)
        panel = null
        marks?.let(::removeWindow)
        marks = null
    }

    private fun updateWindow(view: View, params: WindowManager.LayoutParams) {
        if (view.isAttachedToWindow) windowManager.updateViewLayout(view, params)
    }

    private fun removeWindow(view: View) {
        try {
            windowManager.removeViewImmediate(view)
        } catch (_: Exception) {}
    }

    // endregion

    private fun OverlayNodePickerPanelBinding.renderDetails() {
        btnDetails.setText(if (isShowingDetails) R.string.node_picker_hide_details else R.string.node_picker_details)
        scrollDetails.isVisible = isShowingDetails
        // A phone on its side has no room for both.
        val hasRoom = !isShowingDetails || isTallScreen()
        groupSize.isVisible = hasRoom
        groupHowMany.isVisible = hasRoom && canChooseHowMany
        if (!isShowingDetails) return
        scrollDetails.post {
            val screenHeight = service.resources.displayMetrics.heightPixels
            val restHeight = root.height - scrollDetails.height
            val height = minOf(screenHeight * DETAILS_PART, screenHeight * 0.9f - restHeight)
                .toInt().coerceAtLeast(dp(DETAILS_MIN_DP))
            if (scrollDetails.layoutParams.height != height) {
                scrollDetails.layoutParams = scrollDetails.layoutParams.also { it.height = height }
            }
        }
    }

    private fun fillRows(
        list: LinearLayout,
        rows: List<PickedPanel.Row>,
        onClick: (Int) -> Unit,
        onCopy: ((Int) -> Unit)? = null
    ) {
        list.removeAllViews()
        rows.forEachIndexed { index, row ->
            val item = ItemNodePickerRowBinding.inflate(LayoutInflater.from(themed), list, true)
            item.textCode.text = row.text
            item.textNote.text = row.note
            item.textNote.isVisible = row.note != null
            // Keeps its space, so the texts of all rows line up.
            item.iconChosen.visibility = if (row.isChosen) View.VISIBLE else View.INVISIBLE
            item.root.isSelected = row.isChosen
            item.root.setPaddingRelative(
                item.root.paddingStart + dp(INDENT_DP) * row.indent.coerceAtMost(MAX_INDENT), 0, 0, 0
            )
            item.root.setOnClickListener { onClick(index) }
            item.btnCopy.isVisible = onCopy != null
            item.btnCopy.setOnClickListener { onCopy?.invoke(index) }
        }
    }

    private fun onMain(work: () -> Unit) {
        val run = Runnable {
            try {
                work()
            } catch (e: Exception) {
                // Half a picker could block every touch with no way to close it.
                Log.e("NodePicker", "Failed to show the picker", e)
                CrashLogger(service).logNonFatalError(e)
                removeButton()
                removePicker()
                listener.onClose()
            }
        }
        if (Looper.myLooper() == main.looper) run.run() else main.post(run)
    }

    private fun dp(value: Int): Int = (value * service.resources.displayMetrics.density).toInt()

    /** Marks things at their place on the screen, and tells where the user touches. */
    @SuppressLint("ViewConstructor")
    private inner class Marks : View(themed) {

        private var picked: Rect? = null
        private var others: List<Rect> = emptyList()
        private var covers: List<DrawCommand> = emptyList()

        private val color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary)
        private val edgeColor = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val location = IntArray(2)

        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var isSliding = false

        init {
            hideFromAccessibility()
        }

        fun setTouchable(isTouchable: Boolean) = updateWindow(this, marksParams(isTouchable))

        fun mark(picked: Rect?, others: List<Rect>) {
            this.picked = picked
            this.others = others.filter { it != picked }
            invalidate()
        }

        fun cover(commands: List<DrawCommand>) {
            if (covers == commands) return
            covers = commands
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            // The window may start below the status bar or next to the navigation bar.
            getLocationOnScreen(location)
            canvas.translate(-location[0].toFloat(), -location[1].toFloat())
            paint.style = Paint.Style.FILL
            for (cover in covers) {
                paint.color = cover.color ?: context.defaultCoverColor()
                canvas.drawRect(cover.bounds, paint)
            }
            others.forEach { drawMark(canvas, it, fillAlpha = 40, lineWidth = dp(1)) }
            picked?.let { drawMark(canvas, it, fillAlpha = 70, lineWidth = dp(3)) }
        }

        private fun drawMark(canvas: Canvas, bounds: Rect, fillAlpha: Int, lineWidth: Int) {
            paint.style = Paint.Style.FILL
            paint.color = ColorUtils.setAlphaComponent(color, fillAlpha)
            canvas.drawRect(bounds, paint)
            // Two colors, so the line stands out in any app.
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = lineWidth + dp(2).toFloat()
            paint.color = edgeColor
            canvas.drawRect(bounds, paint)
            paint.strokeWidth = lineWidth.toFloat()
            paint.color = color
            canvas.drawRect(bounds, paint)
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            if (oldw == 0 || w == oldw) return
            panel?.root?.let { root -> root.post { onMain { updateWindow(root, panelParams()) } } }
            listener.onScreenTurned()
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.rawX.toInt()
            val y = event.rawY.toInt()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    isSliding = false
                    listener.onAim(x, y, isFirst = true)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(event.rawX - downX) > slop || abs(event.rawY - downY) > slop) isSliding = true
                    if (isSliding) listener.onAim(x, y, isFirst = false)
                }
                MotionEvent.ACTION_UP -> listener.onPick(x, y, isTap = !isSliding)
                MotionEvent.ACTION_CANCEL -> listener.onAimCancelled()
            }
            return true
        }
    }
}
