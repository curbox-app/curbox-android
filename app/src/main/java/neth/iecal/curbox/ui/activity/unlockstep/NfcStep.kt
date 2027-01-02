package neth.iecal.curbox.ui.activity.unlockstep

import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.UnlockTaskSetup
import neth.iecal.curbox.nfc.NfcUnlockUtils
import neth.iecal.curbox.ui.activity.WarningActivity

/** The user holds the phone to one of their saved tags. */
internal class NfcStep(setup: UnlockTaskSetup, screen: WarningActivity) : UnlockStep(setup, screen) {
    override val canBeLost = true

    private var isReaderOn = false
    private var isScanned = false
    private var tapDialog: AlertDialog? = null

    override fun show() {
        binding.btnProceed.setText(R.string.warning_scan_nfc_tag)
        setReady(true)
    }

    /**
     * After a scan the reader stays on until the screen pauses. Turning it off while the tag still
     * touches the phone lets Android read the tag again and show its own message.
     */
    override fun hide() = if (isScanned) closeTapDialog() else stopScan()

    override fun submit() {
        isReaderOn = NfcUnlockUtils.isNfcReady(screen) && NfcUnlockUtils.enableReader(screen) { tag ->
            if (isScanned) return@enableReader
            NfcUnlockUtils.feedback(screen)
            val unlockMs = NfcUnlockUtils.keysFromTag(tag).firstNotNullOfOrNull { setup.nfcKeys[it] }
            if (unlockMs != null) {
                isScanned = true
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
            .setOnDismissListener { if (!isScanned) stopScan() }
            .show()
    }

    private fun stopScan() {
        if (isReaderOn) {
            NfcUnlockUtils.disableReader(screen)
            isReaderOn = false
        }
        closeTapDialog()
    }

    private fun closeTapDialog() {
        tapDialog?.dismiss()
        tapDialog = null
    }

    override fun onPause() = stopScan()

    override fun onDestroy() = stopScan()
}
