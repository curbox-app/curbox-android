package neth.iecal.curbox.tipjar

import android.app.Activity
import android.content.Context
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/** Builds without Google Play take donations through the website. Matches the Play Store version so shared code calls it without checks. */
object TipJar {
    val prices: StateFlow<Map<TipTier, String>> = MutableStateFlow(emptyMap<TipTier, String>()).asStateFlow()

    val unavailable: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()

    val tipsGiven: StateFlow<Int> = MutableStateFlow(0).asStateFlow()

    val monthly: StateFlow<TipTier?> = MutableStateFlow<TipTier?>(null).asStateFlow()

    val thanks: SharedFlow<TipTier> = MutableSharedFlow<TipTier>().asSharedFlow()

    fun refresh(context: Context) = Unit

    fun buy(activity: Activity, tier: TipTier): Boolean = false

    fun manage(activity: Activity) = Unit
}
