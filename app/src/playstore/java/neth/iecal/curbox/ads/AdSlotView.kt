package neth.iecal.curbox.ads

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R

/**
 * One banner inside a screen's content. It takes no space until an ad has loaded,
 * so a phone that is offline or gets no ad sees nothing at all. It empties itself the moment
 * the user buys [Premium].
 *
 * Keep it away from buttons, so nobody taps it by accident. One slot per screen.
 */
class AdSlotView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs), LifecycleEventObserver {

    private val label = TextView(context).apply {
        setText(R.string.ad_label)
        TextViewCompat.setTextAppearance(this, com.google.android.material.R.style.TextAppearance_Material3_LabelSmall)
        setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
        isVisible = false
    }
    private var adView: AdView? = null
    private var lifecycle: Lifecycle? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        // The gaps above and below keep the banner clear of the screen's own buttons.
        addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(32)
            bottomMargin = dp(8)
        })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // A list footer is attached again each time it scrolls back into view.
        if (lifecycle != null) return
        val owner = findViewTreeLifecycleOwner() ?: return
        if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED) return
        lifecycle = owner.lifecycle
        owner.lifecycle.addObserver(this)
        owner.lifecycleScope.launch {
            combine(Ads.ready, Premium.adFree) { ready, adFree -> ready && !adFree }.collect { show ->
                if (show) doOnLayout { load() } else clear()
            }
        }
    }

    override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
        when (event) {
            Lifecycle.Event.ON_RESUME -> adView?.resume()
            Lifecycle.Event.ON_PAUSE -> adView?.pause()
            Lifecycle.Event.ON_DESTROY -> {
                source.lifecycle.removeObserver(this)
                lifecycle = null
                clear()
            }
            else -> Unit
        }
    }

    private fun load() {
        if (adView != null || lifecycle == null) return
        val widthDp = ((width - paddingLeft - paddingRight) / resources.displayMetrics.density).toInt()
        if (widthDp <= 0) return
        try {
            val ad = AdView(context)
            ad.adUnitId = Ads.bannerUnitId
            ad.setAdSize(AdSize.getInlineAdaptiveBannerAdSize(widthDp, MAX_HEIGHT_DP))
            ad.adListener = object : AdListener() {
                override fun onAdLoaded() = reveal()
            }
            ad.isVisible = false
            addView(ad, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16)
            })
            adView = ad
            ad.loadAd(AdRequest.Builder().build())
        } catch (e: Exception) {
            CrashLogger(context).logNonFatalError(e)
        }
    }

    private fun reveal() {
        val ad = adView ?: return
        // A refreshed ad loads into the same view, which is already showing.
        if (ad.isVisible) return
        label.isVisible = true
        ad.isVisible = true
        alpha = 0f
        animate().alpha(1f).setDuration(250L).start()
    }

    private fun clear() {
        val ad = adView ?: return
        adView = null
        removeView(ad)
        ad.destroy()
        label.isVisible = false
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private companion object {
        // Small enough that the banner never takes over the screen.
        const val MAX_HEIGHT_DP = 150
    }
}
