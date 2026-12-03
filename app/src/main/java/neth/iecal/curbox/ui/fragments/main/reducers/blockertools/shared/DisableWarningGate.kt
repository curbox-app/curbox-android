package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared

import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.google.gson.Gson
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.ui.activity.WarningActivity

/**
 * Makes the user pass a blocker's warning screen before it can be turned off.
 * Create it as a fragment property so the result launcher is registered in time.
 */
class DisableWarningGate(private val fragment: Fragment) {

    private var onPassed: (() -> Unit)? = null

    private val launcher = fragment.registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val action = onPassed
        onPassed = null
        if (result.resultCode == AppCompatActivity.RESULT_OK) action?.invoke()
    }

    fun launch(
        mode: Int,
        targetId: String,
        config: AppBlockerWarningScreenConfig,
        onPassed: () -> Unit
    ) {
        this.onPassed = onPassed
        val intent = Intent(fragment.requireContext(), WarningActivity::class.java).apply {
            putExtra("mode", mode)
            putExtra("result_id", targetId)
            putExtra("warning_config", Gson().toJson(config))
            putExtra(WarningActivity.EXTRA_CONFIRM_ONLY, true)
        }
        launcher.launch(intent)
    }
}
