package neth.iecal.curbox.ads

import android.content.Context
import android.util.AttributeSet
import android.view.View

/** Builds without ads keep the slot in their layouts but give it no space, even when a screen shows it. */
class AdSlotView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    init {
        visibility = GONE
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(0, 0)
    }
}
