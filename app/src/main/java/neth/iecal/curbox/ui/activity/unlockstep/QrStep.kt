package neth.iecal.curbox.ui.activity.unlockstep

import android.widget.Toast
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.UnlockTaskSetup
import neth.iecal.curbox.ui.PermissionDisclosure
import neth.iecal.curbox.ui.activity.PortraitCaptureActivity
import neth.iecal.curbox.ui.activity.WarningActivity

/** The user scans one of their saved codes. */
internal class QrStep(setup: UnlockTaskSetup, screen: WarningActivity) : UnlockStep(setup, screen) {
    override val canBeLost = true

    private val scanner = screen.registerForActivityResult(ScanContract()) { result ->
        val code = result.contents
        val unlockMs = code?.let { setup.qrKeys[it] }
        when {
            code == null -> toast(R.string.warning_cancelled)
            unlockMs == null -> toast(R.string.warning_invalid_qr)
            else -> finish(unlockMs)
        }
    }

    override fun show() {
        binding.btnProceed.setText(R.string.warning_scan_qr_code)
        setReady(true)
    }

    override fun submit() {
        val options = ScanOptions()
        options.setDesiredBarcodeFormats(ScanOptions.ALL_CODE_TYPES)
        options.setPrompt(screen.getString(R.string.warning_scan_qr_code_prompt))
        options.setCameraId(0) // Use a specific camera of the device
        options.setBeepEnabled(false)
        options.setBarcodeImageEnabled(true)
        options.setCaptureActivity(PortraitCaptureActivity::class.java)
        PermissionDisclosure.CAMERA_SCAN.showIfNeeded(screen) { scanner.launch(options) }
    }

    private fun toast(message: Int) = Toast.makeText(screen, message, Toast.LENGTH_LONG).show()
}
