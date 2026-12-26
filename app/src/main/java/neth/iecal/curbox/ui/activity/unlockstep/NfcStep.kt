package neth.iecal.curbox.ui.activity.unlockstep

import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.UnlockTask
import neth.iecal.curbox.nfc.NfcUnlockUtils
import neth.iecal.curbox.ui.activity.WarningActivity

/** The user holds the phone to one of their saved tags. */
internal class NfcStep(screen: WarningActivity) : UnlockStep(UnlockTask.NFC, screen) {
    override val canBeLost = true

    private var isReaderOn = false
    private var tapDialog: AlertDialog? = null

    override fun show() {
        binding.btnProceed.setText(R.string.warning_scan_nfc_tag)
        setReady(true)
    }

    override fun hide() = stopScan()

    override fun submit() {
        isReaderOn = NfcUnlockUtils.isNfcReady(screen) && NfcUnlockUtils.enableReader(screen) { tag ->
            NfcUnlockUtils.feedback(screen)
            val unlockMs = NfcUnlockUtils.keysFromTag(tag).firstNotNullOfOrNull { config.nfcKeys[it] }
            if (unlockMs != null) {
                finish(unlockMs)
            } else {
                Toast.makeText(screen, R.string.warning_invalid_nfc, Toast.LENGTH_LONG).show()
            }
        }
        if (!isReaderOn) {
            Toast.makeText(screen, R.string.nfc_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        tapDialog = MaterialAlertDialogBuilder(screen)
            .setTitle(R.string.nfc_tap_title)
            .setMessage(R.string.nfc_tap_message)
            .setNegativeButton(R.string.cancel) { _, _ -> stopScan() }
            .setOnDismissListener { stopScan() }
            .show()
    }

    private fun stopScan() {
        if (isReaderOn) {
            NfcUnlockUtils.disableReader(screen)
            isReaderOn = false
        }
        tapDialog?.dismiss()
        tapDialog = null
    }

    override fun onPause() = stopScan()

    override fun onDestroy() = stopScan()
}
