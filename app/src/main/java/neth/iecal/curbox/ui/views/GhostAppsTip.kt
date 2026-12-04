package neth.iecal.curbox.ui.views

import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.utils.DataStoreManager

/** Explains ghost apps to people turning on a feature that ghost apps can disturb. */
object GhostAppsTip {

    fun showIfNeeded(fragment: Fragment, onDone: () -> Unit = {}) {
        val context = fragment.context ?: return onDone()
        val dataStore = DataStoreManager(context.applicationContext)
        fragment.lifecycleScope.launch {
            if (dataStore.settings.first().isGhostAppsTipHidden || !fragment.isAdded) {
                onDone()
                return@launch
            }
            MaterialAlertDialogBuilder(fragment.requireContext())
                .setTitle(R.string.ghost_apps_tip_title)
                .setMessage(R.string.ghost_apps_tip_message)
                .setPositiveButton(R.string.okay, null)
                .setNeutralButton(R.string.never_show_again) { _, _ ->
                    // Outlives the screen, which may close as soon as the dialog does.
                    CoroutineScope(Dispatchers.IO).launch { dataStore.updateGhostAppsTipHidden(true) }
                }
                .setOnDismissListener { onDone() }
                .show()
        }
    }
}
