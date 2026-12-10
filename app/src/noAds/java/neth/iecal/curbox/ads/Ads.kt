package neth.iecal.curbox.ads

import android.app.Activity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Builds without ads. Matches the Play Store version so shared code calls it without checks. */
object Ads {
    val privacyOptionsRequired: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()

    fun start(activity: Activity) = Unit

    fun showPrivacyOptions(activity: Activity) = Unit

    fun showBreakAd(activity: Activity, then: () -> Unit = {}) = then()
}
