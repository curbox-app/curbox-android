package neth.iecal.curbox.ads

import android.app.Activity
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Builds without ads have nothing to sell. Matches the Play Store version so shared code calls it without checks. */
object Premium {
    val adFree: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()

    val price: StateFlow<String?> = MutableStateFlow<String?>(null).asStateFlow()

    fun refresh(context: Context) = Unit

    fun buy(activity: Activity): Boolean = false
}
