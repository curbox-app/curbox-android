package neth.iecal.curbox.ui.fragments.main.reducers.anti_stimulants.mindful_messages

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Editable
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ReplacementSpan
import android.util.AttributeSet
import androidx.annotation.ColorInt
import com.google.android.material.color.MaterialColors
import com.google.android.material.textfield.TextInputEditText
import kotlin.math.ceil

/**
 * A message box that shows each piece of live info, like {screentime_today}, as one pill with
 * its plain name. The text underneath keeps the token, so what gets saved does not change.
 * A pill acts like a single letter: the cursor never lands inside it, and deleting any part
 * of it removes all of it.
 */
class MessageEditText : TextInputEditText {

    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) :
        super(context, attrs, defStyleAttr)

    private val brokenPills = mutableListOf<InfoPillSpan>()
    private var isFixing = false

    init {
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                if (isFixing || count == 0 || s !is Spanned) return
                val end = start + count
                s.getSpans(start, end, InfoPillSpan::class.java).filterTo(brokenPills) {
                    val pillStart = s.getSpanStart(it)
                    val pillEnd = s.getSpanEnd(it)
                    pillStart < end && pillEnd > start && (pillStart < start || pillEnd > end)
                }
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit

            override fun afterTextChanged(s: Editable?) {
                if (isFixing || s == null) return
                isFixing = true
                try {
                    for (pill in brokenPills) {
                        val pillStart = s.getSpanStart(pill)
                        val pillEnd = s.getSpanEnd(pill)
                        s.removeSpan(pill)
                        if (pillStart in 0 until pillEnd) s.delete(pillStart, pillEnd)
                    }
                    brokenPills.clear()
                    refreshPills(s)
                } finally {
                    isFixing = false
                }
            }
        })
        text?.let(::refreshPills)
    }

    /** Puts [token] at the cursor, or at the end when the box was never tapped. */
    fun insertToken(token: String) {
        val editable = text ?: return
        val atCursor = hasFocus() && selectionStart >= 0
        val start = if (atCursor) minOf(selectionStart, selectionEnd) else editable.length
        val end = if (atCursor) maxOf(selectionStart, selectionEnd) else editable.length
        val before = editable.getOrNull(start - 1)
        val insert = if (before == null || before.isWhitespace()) token else " $token"
        editable.replace(start, end, insert)
        setSelection((start + insert.length).coerceAtMost(editable.length))
    }

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        val current = text ?: return
        val start = offsetOutsidePill(current, selStart)
        val end = offsetOutsidePill(current, selEnd)
        if (start != selStart || end != selEnd) setSelection(start, end)
    }

    private fun offsetOutsidePill(text: Spanned, offset: Int): Int {
        if (offset < 0) return offset
        for (pill in text.getSpans(offset, offset, InfoPillSpan::class.java)) {
            if (offset > text.getSpanStart(pill) && offset < text.getSpanEnd(pill)) {
                return text.getSpanEnd(pill)
            }
        }
        return offset
    }

    private fun refreshPills(text: Editable) {
        text.getSpans(0, text.length, InfoPillSpan::class.java).forEach(text::removeSpan)
        val background = MaterialColors.getColor(
            this, com.google.android.material.R.attr.colorSecondaryContainer
        )
        val foreground = MaterialColors.getColor(
            this, com.google.android.material.R.attr.colorOnSecondaryContainer
        )
        val density = resources.displayMetrics.density
        MessageInfo.TOKEN_PATTERN.findAll(text).forEach { match ->
            val label = MessageInfo.label(context, match.value) ?: return@forEach
            text.setSpan(
                InfoPillSpan(label, background, foreground, 8 * density, 2 * density),
                match.range.first,
                match.range.last + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
    }

    private class InfoPillSpan(
        private val label: String,
        @ColorInt private val background: Int,
        @ColorInt private val foreground: Int,
        private val padding: Float,
        private val gap: Float
    ) : ReplacementSpan() {

        private val rect = RectF()

        override fun getSize(
            paint: Paint,
            text: CharSequence?,
            start: Int,
            end: Int,
            fm: Paint.FontMetricsInt?
        ): Int = ceil(paint.measureText(label) + padding * 2 + gap * 2).toInt()

        override fun draw(
            canvas: Canvas,
            text: CharSequence?,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            paint: Paint
        ) {
            val oldColor = paint.color
            val metrics = paint.fontMetrics
            val left = x + gap
            rect.set(left, y + metrics.ascent, left + paint.measureText(label) + padding * 2, y + metrics.descent)
            paint.color = background
            canvas.drawRoundRect(rect, rect.height() / 2, rect.height() / 2, paint)
            paint.color = foreground
            canvas.drawText(label, left + padding, y.toFloat(), paint)
            paint.color = oldColor
        }
    }
}
