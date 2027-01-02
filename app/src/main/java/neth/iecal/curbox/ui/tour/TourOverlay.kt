package neth.iecal.curbox.ui.tour

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import neth.iecal.curbox.R
import kotlin.math.max
import kotlin.math.min

/**
 * One card of a tour. [prepare] runs before the card shows, for example to switch tabs.
 * [target] finds the view to light up, or returns null for a card in the middle of the screen.
 */
class TourStep(
    @StringRes val title: Int,
    @StringRes val body: Int,
    val prepare: (() -> Unit)? = null,
    val target: (() -> View?)? = null,
)

/**
 * Dims the screen, lights up one view at a time, and explains it in a card. Every card has a
 * way out, and the back button ends the tour too. Nothing under the tour can be tapped while
 * it runs, so a stray tap can't change a rule.
 */
@SuppressLint("ViewConstructor")
class TourOverlay private constructor(
    private val activity: AppCompatActivity,
    private val steps: List<TourStep>,
    @StringRes private val startLabel: Int,
    private val onEnd: (finished: Boolean) -> Unit,
) : FrameLayout(activity) {

    companion object {
        /** How long a card waits for its view to appear and stop moving. */
        private const val MAX_WAIT_FRAMES = 90
        private const val STILL_FRAMES = 3
        /** A tab that was just picked takes a frame or two to add its screen. */
        private const val MIN_WAIT_FRAMES = 6

        /**
         * Shows [steps] over [activity]. The first step is a welcome with [startLabel] on its
         * button. Returns false when a tour is already showing.
         */
        fun show(
            activity: AppCompatActivity,
            steps: List<TourStep>,
            @StringRes startLabel: Int = R.string.tour_next,
            onEnd: (finished: Boolean) -> Unit = {},
        ): Boolean {
            val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return false
            if (root.findViewWithTag<View>(TAG) != null || steps.isEmpty()) return false
            val overlay = TourOverlay(activity, steps, startLabel, onEnd)
            root.addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            overlay.start(root)
            return true
        }

        private const val TAG = "curbox_tour"
    }

    private val density = resources.displayMetrics.density
    private val holePadding = 6 * density
    private val holeRadius = 16 * density
    private val margin = 16 * density

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ColorUtils.setAlphaComponent(Color.BLACK, 166)
    }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2 * density
        color = MaterialColors.getColor(this@TourOverlay, androidx.appcompat.R.attr.colorPrimary)
    }
    private val scrimPath = Path()

    /** The lit up area now, and where it is moving from and to. Empty means no hole. */
    private val hole = RectF()
    private val holeFrom = RectF()
    private val holeTo = RectF()
    private var holeAnimator: ValueAnimator? = null

    private val card: View = LayoutInflater.from(activity).inflate(R.layout.view_tour_card, this, false)
    private val counter: TextView = card.findViewById(R.id.tour_counter)
    private val titleView: TextView = card.findViewById(R.id.tour_title)
    private val bodyView: TextView = card.findViewById(R.id.tour_body)
    private val skipButton: Button = card.findViewById(R.id.tour_skip)
    private val backButton: Button = card.findViewById(R.id.tour_back)
    private val nextButton: Button = card.findViewById(R.id.tour_next)

    private var index = -1
    private var systemBars = Rect()
    private var ended = false
    /** Bumped on every move, so a card still waiting for its view gives up when another is asked for. */
    private var generation = 0
    private val hiddenSiblings = mutableListOf<Pair<View, Int>>()

    private val backCallback = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() = end(finished = false)
    }

    init {
        tag = TAG
        setWillNotDraw(false)
        addView(card, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        card.alpha = 0f

        skipButton.setOnClickListener { end(finished = false) }
        backButton.setOnClickListener { moveTo(index - 1) }
        nextButton.setOnClickListener {
            if (index >= steps.lastIndex) end(finished = true) else moveTo(index + 1)
        }

        ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            systemBars = Rect(bars.left, bars.top, bars.right, bars.bottom)
            requestLayout()
            insets
        }
    }

    private fun start(root: ViewGroup) {
        // Screen readers read only the tour while it runs.
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i)
            if (child === this) continue
            hiddenSiblings += child to child.importantForAccessibility
            child.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        activity.onBackPressedDispatcher.addCallback(activity, backCallback)
        alpha = 0f
        animate().alpha(1f).setDuration(200).start()
        ViewCompat.requestApplyInsets(this)
        moveTo(0)
    }

    private fun end(finished: Boolean) {
        if (ended) return
        ended = true
        generation++
        backCallback.remove()
        holeAnimator?.cancel()
        hiddenSiblings.forEach { (view, mode) -> view.importantForAccessibility = mode }
        hiddenSiblings.clear()
        animate().alpha(0f).setDuration(180).withEndAction {
            (parent as? ViewGroup)?.removeView(this)
        }.start()
        onEnd(finished)
    }

    private fun moveTo(newIndex: Int) {
        if (ended || newIndex !in steps.indices) return
        val step = steps[newIndex]
        index = newIndex
        val myGeneration = ++generation
        setButtonsEnabled(false)

        card.animate().cancel()
        card.animate().alpha(0f).setDuration(120).withEndAction {
            if (ended || myGeneration != generation) return@withEndAction
            runCatching { step.prepare?.invoke() }
            waitForTarget(step, myGeneration, frame = 0, lastRect = null, stillFrames = 0, scrolled = false)
        }.start()
    }

    /** Waits until the step's view is on screen and has stopped moving, such as after a tab slides in. */
    private fun waitForTarget(
        step: TourStep,
        myGeneration: Int,
        frame: Int,
        lastRect: RectF?,
        stillFrames: Int,
        scrolled: Boolean,
    ) {
        if (ended || myGeneration != generation) return
        val target = step.target?.let { runCatching(it).getOrNull() }
        if (target == null) {
            if (step.target == null || frame >= MAX_WAIT_FRAMES) return showStep(step, null)
            return postOnAnimation { waitForTarget(step, myGeneration, frame + 1, null, 0, scrolled) }
        }

        val rect = rectOf(target)
        if (rect == null) {
            if (frame >= MAX_WAIT_FRAMES) return showStep(step, null)
            return postOnAnimation { waitForTarget(step, myGeneration, frame + 1, null, 0, scrolled) }
        }

        var didScroll = scrolled
        if (!scrolled && !isFullyVisible(rect)) {
            didScroll = true
            target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height), false)
        }

        val still = if (lastRect != null && lastRect == rect) stillFrames + 1 else 0
        if ((still >= STILL_FRAMES && frame >= MIN_WAIT_FRAMES) || frame >= MAX_WAIT_FRAMES) return showStep(step, rect)
        postOnAnimation { waitForTarget(step, myGeneration, frame + 1, rect, still, didScroll) }
    }

    private fun rectOf(target: View): RectF? {
        if (!target.isAttachedToWindow || !target.isShown || target.width == 0 || target.height == 0) return null
        val mine = IntArray(2).also { getLocationInWindow(it) }
        val theirs = IntArray(2).also { target.getLocationInWindow(it) }
        val left = (theirs[0] - mine[0]).toFloat()
        val top = (theirs[1] - mine[1]).toFloat()
        return RectF(
            left - holePadding,
            top - holePadding,
            left + target.width + holePadding,
            top + target.height + holePadding
        )
    }

    private fun isFullyVisible(rect: RectF): Boolean =
        rect.top >= systemBars.top && rect.bottom <= height - systemBars.bottom

    private fun showStep(step: TourStep, target: RectF?) {
        if (ended) return
        val isFirst = index == 0
        val isLast = index == steps.lastIndex

        counter.isVisible = !isFirst
        counter.text = context.getString(R.string.tour_step_counter, index, steps.size - 1)
        titleView.setText(step.title)
        bodyView.setText(step.body)
        skipButton.isVisible = !isLast
        skipButton.setText(if (isFirst) R.string.tour_not_now else R.string.tour_skip)
        backButton.isVisible = index > 1
        nextButton.setText(
            when {
                isLast -> R.string.tour_done
                isFirst -> startLabel
                else -> R.string.tour_next
            }
        )

        moveHole(target ?: RectF())
        placeCard(target)
        card.animate().alpha(1f).setDuration(200).withEndAction { setButtonsEnabled(true) }.start()
        ViewCompat.setAccessibilityPaneTitle(this, titleView.text)
        titleView.post {
            titleView.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }
    }

    private fun setButtonsEnabled(enabled: Boolean) {
        skipButton.isEnabled = enabled
        backButton.isEnabled = enabled
        nextButton.isEnabled = enabled
    }

    private fun moveHole(to: RectF) {
        holeAnimator?.cancel()
        holeFrom.set(hole)
        holeTo.set(to)
        // From nothing, the hole grows out of the middle of its view.
        if (holeFrom.isEmpty) holeFrom.set(to.centerX(), to.centerY(), to.centerX(), to.centerY())
        if (holeTo.isEmpty) holeTo.set(holeFrom.centerX(), holeFrom.centerY(), holeFrom.centerX(), holeFrom.centerY())
        holeAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedFraction
                hole.set(
                    holeFrom.left + (holeTo.left - holeFrom.left) * t,
                    holeFrom.top + (holeTo.top - holeFrom.top) * t,
                    holeFrom.right + (holeTo.right - holeFrom.right) * t,
                    holeFrom.bottom + (holeTo.bottom - holeFrom.bottom) * t,
                )
                if (to.isEmpty && t >= 1f) hole.setEmpty()
                invalidate()
            }
            start()
        }
    }

    /** Puts the card below its view when it fits, else above it, else at the bottom. */
    private fun placeCard(target: RectF?) {
        val maxWidth = min(width - 2 * margin - systemBars.left - systemBars.right, 440 * density)
        card.measure(
            MeasureSpec.makeMeasureSpec(maxWidth.toInt(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.AT_MOST)
        )
        val cardHeight = card.measuredHeight
        val top = systemBars.top + margin
        val bottom = height - systemBars.bottom - margin

        val y = when {
            target == null -> (top + bottom - cardHeight) / 2f
            target.bottom + margin + cardHeight <= bottom -> target.bottom + margin
            target.top - margin - cardHeight >= top -> target.top - margin - cardHeight
            else -> bottom - cardHeight
        }
        val params = card.layoutParams as LayoutParams
        params.width = maxWidth.toInt()
        params.leftMargin = ((width - maxWidth) / 2f).toInt()
        params.topMargin = max(top, y).toInt()
        card.layoutParams = params
    }

    override fun onDraw(canvas: Canvas) {
        scrimPath.reset()
        scrimPath.fillType = Path.FillType.EVEN_ODD
        scrimPath.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        if (!hole.isEmpty) scrimPath.addRoundRect(hole, holeRadius, holeRadius, Path.Direction.CW)
        canvas.drawPath(scrimPath, scrimPaint)
        if (!hole.isEmpty) canvas.drawRoundRect(hole, holeRadius, holeRadius, outlinePaint)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // A rotation or window resize moves everything, so find the view again.
        if (oldw != 0 && index >= 0 && !ended) post { moveTo(index) }
    }

    // Swallows touches, so the screen under the tour stays still.
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = true

    override fun onDetachedFromWindow() {
        // The screen closed under the tour, for example when the activity finished.
        if (!ended) {
            ended = true
            generation++
            backCallback.remove()
            holeAnimator?.cancel()
        }
        super.onDetachedFromWindow()
    }
}
